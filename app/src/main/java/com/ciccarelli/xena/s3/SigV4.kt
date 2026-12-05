/*
 * Xena: lettore musicale Android per un bucket S3.
 * Copyright (C) 2026 Alessandro Ciccarelli. GPL-3.0-or-later: vedi il file LICENSE.
 */
package com.ciccarelli.xena.s3

import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Firma AWS Signature Version 4, scritta qui invece di usare l'SDK AWS (pesante).
 * Verificata nei test con i vettori ufficiali di AWS (SigV4TestSuite e documentazione S3).
 */
object SigV4 {
    const val ALGORITHM = "AWS4-HMAC-SHA256"
    private const val HEX = "0123456789abcdef"
    private const val HEX_UPPER = "0123456789ABCDEF"
    private val AMZ_DATE: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC)

    fun amzDate(time: Instant): String = AMZ_DATE.format(time)

    /**
     * Codifica di S3: restano invariati solo A-Z a-z 0-9 - . _ ~ (e la barra, se encodeSlash è
     * false, per i percorsi); tutto il resto diventa %XX sui byte UTF-8, con esadecimale maiuscolo.
     * Spazi, accenti e apostrofi nei nomi passano da qui, sia nell'URL sia nella firma.
     */
    fun uriEncode(s: String, encodeSlash: Boolean = true): String {
        val sb = StringBuilder(s.length + 16)
        for (b in s.toByteArray(Charsets.UTF_8)) {
            val c = b.toInt() and 0xFF
            val ch = c.toChar()
            if (ch in 'A'..'Z' || ch in 'a'..'z' || ch in '0'..'9' || ch == '-' || ch == '.' ||
                ch == '_' || ch == '~' || (ch == '/' && !encodeSlash)
            ) {
                sb.append(ch)
            } else {
                sb.append('%').append(HEX_UPPER[c shr 4]).append(HEX_UPPER[c and 0xF])
            }
        }
        return sb.toString()
    }

    fun hex(bytes: ByteArray): String {
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            val c = b.toInt() and 0xFF
            sb.append(HEX[c shr 4]).append(HEX[c and 0xF])
        }
        return sb.toString()
    }

    fun sha256Hex(data: ByteArray): String = hex(MessageDigest.getInstance("SHA-256").digest(data))

    private fun hmac(key: ByteArray, msg: String): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(msg.toByteArray(Charsets.UTF_8))
    }

    fun signingKey(secretKey: String, date: String, region: String, service: String): ByteArray {
        val kDate = hmac("AWS4$secretKey".toByteArray(Charsets.UTF_8), date)
        val kRegion = hmac(kDate, region)
        val kService = hmac(kRegion, service)
        return hmac(kService, "aws4_request")
    }

    /** Parametri codificati e ordinati per nome codificato, come vuole la stringa canonica. */
    fun canonicalQuery(params: Map<String, String>): String =
        params.entries
            .map { uriEncode(it.key) to uriEncode(it.value) }
            .sortedWith(compareBy({ it.first }, { it.second }))
            .joinToString("&") { "${it.first}=${it.second}" }

    private fun signature(
        canonicalRequest: String, amzDate: String, secretKey: String, region: String, service: String,
    ): String {
        val date = amzDate.substring(0, 8)
        val scope = "$date/$region/$service/aws4_request"
        val stringToSign = listOf(
            ALGORITHM, amzDate, scope, sha256Hex(canonicalRequest.toByteArray(Charsets.UTF_8)),
        ).joinToString("\n")
        return hex(hmacBytes(signingKey(secretKey, date, region, service), stringToSign))
    }

    private fun hmacBytes(key: ByteArray, msg: String) = hmac(key, msg)

    /**
     * Query string di un URL firmato (presigned): firma solo l'intestazione host, corpo non firmato
     * (UNSIGNED-PAYLOAD). Il risultato contiene X-Amz-Credential (con l'access key) e la firma:
     * l'URL completo non va mai scritto nei log né nei messaggi di errore.
     */
    fun presignQuery(
        method: String,
        host: String,
        canonicalUri: String,
        params: Map<String, String>,
        accessKey: String,
        secretKey: String,
        region: String,
        service: String,
        time: Instant,
        expiresSeconds: Int,
    ): String {
        val amz = amzDate(time)
        val scope = "${amz.substring(0, 8)}/$region/$service/aws4_request"
        val all = LinkedHashMap(params)
        all["X-Amz-Algorithm"] = ALGORITHM
        all["X-Amz-Credential"] = "$accessKey/$scope"
        all["X-Amz-Date"] = amz
        all["X-Amz-Expires"] = expiresSeconds.toString()
        all["X-Amz-SignedHeaders"] = "host"
        val query = canonicalQuery(all)
        val canonicalRequest = listOf(
            method, canonicalUri, query, "host:$host\n", "host", "UNSIGNED-PAYLOAD",
        ).joinToString("\n")
        return "$query&X-Amz-Signature=${signature(canonicalRequest, amz, secretKey, region, service)}"
    }

    /**
     * Intestazione Authorization per una richiesta firmata nelle intestazioni. L'app usa gli URL
     * firmati; questa funzione serve a verificare il calcolo con i vettori di prova di AWS.
     * headers: nomi in minuscolo, valori già normalizzati.
     */
    fun authorizationHeader(
        method: String,
        canonicalUri: String,
        canonicalQuery: String,
        headers: Map<String, String>,
        payloadHash: String,
        accessKey: String,
        secretKey: String,
        region: String,
        service: String,
        amzDate: String,
    ): String {
        val names = headers.keys.sorted()
        val canonicalHeaders = names.joinToString("") { "$it:${headers.getValue(it)}\n" }
        val signedHeaders = names.joinToString(";")
        val canonicalRequest = listOf(
            method, canonicalUri, canonicalQuery, canonicalHeaders, signedHeaders, payloadHash,
        ).joinToString("\n")
        val scope = "${amzDate.substring(0, 8)}/$region/$service/aws4_request"
        val sig = signature(canonicalRequest, amzDate, secretKey, region, service)
        return "$ALGORITHM Credential=$accessKey/$scope, SignedHeaders=$signedHeaders, Signature=$sig"
    }
}
