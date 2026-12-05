/*
 * Xena: lettore musicale Android per S3 e WebDAV.
 * Copyright (C) 2026 Elnath Project. GPL-3.0-or-later: vedi il file LICENSE.
 */
package com.ciccarelli.xena.s3

import com.ciccarelli.xena.source.Listing
import com.ciccarelli.xena.source.MusicSource
import com.ciccarelli.xena.source.Playable
import com.ciccarelli.xena.source.Problem
import com.ciccarelli.xena.source.RemoteFile
import com.ciccarelli.xena.source.SourceConfig
import com.ciccarelli.xena.source.SourceException
import com.ciccarelli.xena.source.normalizePrefix
import java.io.ByteArrayInputStream
import java.io.IOException
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import java.time.Instant
import javax.net.ssl.SSLException
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element
import org.w3c.dom.Node

/** Dati di accesso al bucket. toString() non mostra mai le chiavi. */
data class S3Config(
    val endpoint: String,
    val region: String,
    val bucket: String,
    val rootPrefix: String,
    val accessKey: String,
    val secretKey: String,
    val virtualHost: Boolean = false,
) : SourceConfig {
    /** Host senza schema né barra finale: «https://s3.example.com/» diventa «s3.example.com». */
    val host: String
        get() = endpoint.trim().removePrefix("https://").removePrefix("http://").trimEnd('/')

    /** Cartella iniziale come prefisso S3: vuota oppure «cartella/sottocartella/». */
    override val root: String
        get() = normalizePrefix(rootPrefix)

    override val label: String
        get() = bucket

    override val id: String
        get() = "s3:$host/$bucket"

    override fun client() = S3Client(this)

    override fun toString() =
        "S3Config(endpoint=$endpoint, region=$region, bucket=$bucket, rootPrefix=$rootPrefix, virtualHost=$virtualHost)"
}

/** Errore S3, con il codice d'errore restituito dal server (per esempio «AccessDenied»). */
class S3Exception(
    problem: Problem,
    vararg args: String,
    httpCode: Int = 0,
    val s3Code: String? = null,
) : SourceException(problem, *args, httpCode = httpCode)

/** Una pagina di ListObjectsV2: sottocartelle (prefissi con la barra finale) e file. */
data class ListPage(val folders: List<String>, val files: List<RemoteFile>, val nextToken: String?)

class S3Client(
    private val cfg: S3Config,
    private val clock: () -> Instant = { Instant.now() },
) : MusicSource {
    private val host = if (cfg.virtualHost) "${cfg.bucket}.${cfg.host}" else cfg.host

    private fun bucketPath() = if (cfg.virtualHost) "/" else "/" + SigV4.uriEncode(cfg.bucket)

    private fun objectPath(key: String) =
        (if (cfg.virtualHost) "/" else "/" + SigV4.uriEncode(cfg.bucket) + "/") +
            SigV4.uriEncode(key, encodeSlash = false)

    private fun signedUrl(path: String, params: Map<String, String>, expiresSeconds: Int): String =
        "https://$host$path?" + SigV4.presignQuery(
            "GET", host, path, params, cfg.accessKey, cfg.secretKey, cfg.region, "s3", clock(), expiresSeconds,
        )

    /**
     * URL firmato per leggere un brano. Va generato al momento della riproduzione (vedi
     * PlaybackService): una cartella lunga dura più della validità della firma.
     */
    fun presignedGet(key: String, expiresSeconds: Int = 3600): String =
        signedUrl(objectPath(key), emptyMap(), expiresSeconds)

    override fun playable(key: String) = Playable(presignedGet(key))

    fun listPage(prefix: String, token: String? = null, maxKeys: Int? = null): ListPage {
        val params = linkedMapOf("list-type" to "2", "delimiter" to "/", "prefix" to prefix)
        if (token != null) params["continuation-token"] = token
        if (maxKeys != null) params["max-keys"] = maxKeys.toString()
        return parseListPage(get(signedUrl(bucketPath(), params, 300)))
    }

    /**
     * Bucket visibili con queste chiavi (ListBuckets), in ordine alfabetico. Le chiavi limitate a un
     * solo bucket di solito non hanno questo permesso: in quel caso arriva un S3Exception (403).
     */
    fun listBuckets(): List<String> {
        val url = "https://${cfg.host}/?" + SigV4.presignQuery(
            "GET", cfg.host, "/", emptyMap(), cfg.accessKey, cfg.secretKey, cfg.region, "s3", clock(), 300,
        )
        return parseBuckets(get(url)).sortedWith(String.CASE_INSENSITIVE_ORDER)
    }

    /** Elenco completo di una cartella: segue la paginazione oltre i 1000 elementi. */
    override fun list(prefix: String): Listing {
        val folders = mutableListOf<String>()
        val files = mutableListOf<RemoteFile>()
        var token: String? = null
        var pages = 0
        do {
            val page = listPage(prefix, token)
            folders += page.folders
            files += page.files
            token = page.nextToken
            if (++pages > 10_000) throw S3Exception(Problem.LISTING_TOO_LONG)
        } while (token != null)
        return Listing(folders, files)
    }

    private fun get(url: String): ByteArray {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 15_000
        conn.readTimeout = 30_000
        try {
            val code = conn.responseCode
            if (code == 200) return conn.inputStream.use { it.readBytes() }
            val body = try {
                conn.errorStream?.use { it.readBytes() } ?: ByteArray(0)
            } catch (e: IOException) {
                ByteArray(0)
            }
            throw errorFor(code, parseErrorCode(body))
        } catch (e: S3Exception) {
            throw e
        } catch (e: UnknownHostException) {
            throw S3Exception(Problem.UNREACHABLE, cfg.host)
        } catch (e: ConnectException) {
            throw S3Exception(Problem.UNREACHABLE, cfg.host)
        } catch (e: SocketTimeoutException) {
            throw S3Exception(Problem.TIMEOUT, cfg.host)
        } catch (e: SSLException) {
            throw S3Exception(Problem.TLS, cfg.host)
        } catch (e: IOException) {
            throw S3Exception(Problem.NETWORK, e.javaClass.simpleName)
        } finally {
            conn.disconnect()
        }
    }

    private fun errorFor(code: Int, s3Code: String?): S3Exception {
        val detail = if (s3Code != null) "HTTP $code, $s3Code" else "HTTP $code"
        val args = arrayOf(detail)
        return when {
            s3Code == "InvalidAccessKeyId" -> S3Exception(Problem.S3_UNKNOWN_ACCESS_KEY, *args, httpCode = code, s3Code = s3Code)
            s3Code == "SignatureDoesNotMatch" -> S3Exception(Problem.S3_WRONG_SECRET, *args, httpCode = code, s3Code = s3Code)
            s3Code == "AccessDenied" -> S3Exception(Problem.S3_ACCESS_DENIED, *args, httpCode = code, s3Code = s3Code)
            s3Code == "NoSuchBucket" -> S3Exception(Problem.S3_NO_SUCH_BUCKET, cfg.bucket, detail, httpCode = code, s3Code = s3Code)
            s3Code == "AuthorizationHeaderMalformed" || s3Code == "AuthorizationQueryParametersError" ->
                S3Exception(Problem.S3_CHECK_REGION, *args, httpCode = code, s3Code = s3Code)
            s3Code == "PermanentRedirect" || code == 301 || code == 307 ->
                S3Exception(Problem.S3_OTHER_ENDPOINT, *args, httpCode = code, s3Code = s3Code)
            code == 403 -> S3Exception(Problem.S3_FORBIDDEN, *args, httpCode = code, s3Code = s3Code)
            code == 404 -> S3Exception(Problem.NOT_FOUND, *args, httpCode = code, s3Code = s3Code)
            else -> S3Exception(Problem.SERVER_ERROR, *args, httpCode = code, s3Code = s3Code)
        }
    }

    companion object {
        private fun parse(xml: ByteArray): Element {
            val factory = DocumentBuilderFactory.newInstance()
            factory.isNamespaceAware = false
            try {
                factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            } catch (e: Exception) {
                // non tutti i parser lo supportano: le risposte S3 non hanno DOCTYPE
            }
            return factory.newDocumentBuilder().parse(ByteArrayInputStream(xml)).documentElement
        }

        private fun Node.name() = (localName ?: nodeName).substringAfter(':')

        private fun Element.children(): List<Element> {
            val out = mutableListOf<Element>()
            val nodes = childNodes
            for (i in 0 until nodes.length) {
                val n = nodes.item(i)
                if (n is Element) out += n
            }
            return out
        }

        private fun Element.childText(name: String): String? =
            children().firstOrNull { it.name() == name }?.textContent

        /** Legge una risposta di ListObjectsV2 guardando solo i figli diretti della radice. */
        fun parseListPage(xml: ByteArray): ListPage {
            val root = try {
                parse(xml)
            } catch (e: Exception) {
                throw S3Exception(Problem.UNREADABLE_RESPONSE)
            }
            val folders = mutableListOf<String>()
            val files = mutableListOf<RemoteFile>()
            var truncated = false
            var token: String? = null
            for (el in root.children()) {
                when (el.name()) {
                    "CommonPrefixes" -> el.childText("Prefix")?.let { folders += it }
                    "Contents" -> el.childText("Key")?.let { key ->
                        files += RemoteFile(key, el.childText("Size")?.trim()?.toLongOrNull() ?: 0L)
                    }
                    "IsTruncated" -> truncated = el.textContent.trim().equals("true", ignoreCase = true)
                    "NextContinuationToken" -> token = el.textContent
                }
            }
            return ListPage(folders, files, if (truncated) token else null)
        }

        /** Nomi dei bucket da una risposta ListAllMyBucketsResult. */
        fun parseBuckets(xml: ByteArray): List<String> {
            val root = try {
                parse(xml)
            } catch (e: Exception) {
                throw S3Exception(Problem.UNREADABLE_RESPONSE)
            }
            return root.children().filter { it.name() == "Buckets" }
                .flatMap { it.children() }
                .filter { it.name() == "Bucket" }
                .mapNotNull { it.childText("Name")?.trim()?.takeIf { n -> n.isNotEmpty() } }
        }

        fun parseErrorCode(xml: ByteArray): String? = try {
            if (xml.isEmpty()) null else parse(xml).let { r -> r.childText("Code") ?: r.takeIf { it.name() == "Code" }?.textContent }
        } catch (e: Exception) {
            null
        }
    }
}
