/*
 * Xena: Android music player for S3 and WebDAV.
 * Copyright (C) 2026 Elnath Project. GPL-3.0-or-later: see the LICENSE file.
 */
package com.ciccarelli.xena.s3

import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * AWS Signature Version 4, written here instead of using the (heavy) AWS SDK.
 * Checked in the tests against the official AWS vectors (SigV4 test suite and S3 documentation).
 */
object SigV4 {
    const val ALGORITHM = "AWS4-HMAC-SHA256"
    private const val HEX = "0123456789abcdef"
    private const val HEX_UPPER = "0123456789ABCDEF"
    private val AMZ_DATE: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC)

    fun amzDate(time: Instant): String = AMZ_DATE.format(time)

    /**
     * S3 encoding: only A-Z a-z 0-9 - . _ ~ stay as they are (and the slash, for paths, when
     * encodeSlash is false); everything else becomes %XX on the UTF-8 bytes, in upper-case hex.
     * Spaces, accents and apostrophes in names go through here, both in the URL and in the signature.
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

    /** Parameters encoded and sorted by encoded name, as the canonical string requires. */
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
     * Query string of a presigned URL: signs only the host header, unsigned body
     * (UNSIGNED-PAYLOAD). The result contains X-Amz-Credential (with the access key) and the
     * signature: the full URL must never be written to logs or error messages.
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
     * Authorization header for a request signed in the headers. The app uses presigned URLs;
     * this function is here to check the computation against the AWS test vectors.
     * headers: lower-case names, values already normalised.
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
