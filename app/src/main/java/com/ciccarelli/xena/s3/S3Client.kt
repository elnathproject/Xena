/*
 * Xena: Android music player for S3 and WebDAV.
 * Copyright (C) 2026 Elnath Project. GPL-3.0-or-later: see the LICENSE file.
 */
package com.ciccarelli.xena.s3

import com.ciccarelli.xena.net.PersonalCert
import com.ciccarelli.xena.net.PinnedTrust
import com.ciccarelli.xena.net.normHost
import com.ciccarelli.xena.net.tlsProblem
import com.ciccarelli.xena.source.Listing
import com.ciccarelli.xena.source.MusicSource
import com.ciccarelli.xena.source.Playable
import com.ciccarelli.xena.source.Problem
import com.ciccarelli.xena.source.RemoteFile
import com.ciccarelli.xena.source.SourceConfig
import com.ciccarelli.xena.source.SourceException
import com.ciccarelli.xena.source.Walked
import com.ciccarelli.xena.source.normalizePrefix
import java.io.ByteArrayInputStream
import java.io.IOException
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URL
import java.net.UnknownHostException
import java.time.Instant
import javax.net.ssl.SSLException
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element
import org.w3c.dom.Node

/** Access details of the bucket. toString() never shows the keys. */
data class S3Config(
    val endpoint: String,
    val region: String,
    val bucket: String,
    val rootPrefix: String,
    val accessKey: String,
    val secretKey: String,
    val virtualHost: Boolean = false,
    override val personalCert: PersonalCert = PersonalCert.OFF,
) : SourceConfig {
    /** Host without scheme or trailing slash: «https://s3.example.com/» becomes «s3.example.com». */
    val host: String
        get() = endpoint.trim().removePrefix("https://").removePrefix("http://").trimEnd('/')

    /** Host name of the endpoint, without the port. */
    val hostName: String
        get() = runCatching { URI("https://$host").host }.getOrNull() ?: host.substringBefore(':')

    /** Port of the endpoint, 443 when it has none. */
    val port: Int
        get() = runCatching { URI("https://$host").port }.getOrNull()?.takeIf { it > 0 } ?: 443

    /** Host of the requests for the objects: «bucket.endpoint» with virtual-host addresses. */
    val objectHost: String
        get() = if (virtualHost) "$bucket.$hostName" else hostName

    /** The endpoint (ListBuckets always goes there) and, with virtual-host addresses, «bucket.endpoint». */
    override val certHosts: Set<String>
        get() = if (hostName.isEmpty()) emptySet() else setOf(normHost(hostName), normHost(objectHost))

    /** Starting folder as an S3 prefix: empty or «folder/subfolder/». */
    override val root: String
        get() = normalizePrefix(rootPrefix)

    override val label: String
        get() = bucket

    override val id: String
        get() = "s3:$host/$bucket"

    override fun client() = S3Client(this)

    override fun toString() =
        "S3Config(endpoint=$endpoint, region=$region, bucket=$bucket, rootPrefix=$rootPrefix, virtualHost=$virtualHost, personalCert=$personalCert)"
}

/** S3 error, with the error code returned by the server (for example «AccessDenied»). */
class S3Exception(
    problem: Problem,
    vararg args: String,
    httpCode: Int = 0,
    val s3Code: String? = null,
) : SourceException(problem, *args, httpCode = httpCode)

/** One page of ListObjectsV2: subfolders (prefixes with the trailing slash) and files. */
data class ListPage(val folders: List<String>, val files: List<RemoteFile>, val nextToken: String?)

class S3Client(
    private val cfg: S3Config,
    private val clock: () -> Instant = { Instant.now() },
) : MusicSource {
    private val trust = PinnedTrust.of(cfg)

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
     * Presigned URL to read a track. It must be created at playback time (see PlaybackService):
     * a long folder lasts longer than the signature is valid.
     */
    fun presignedGet(key: String, expiresSeconds: Int = 3600): String =
        signedUrl(objectPath(key), emptyMap(), expiresSeconds)

    override fun playable(key: String) = Playable(presignedGet(key))

    /** A page of the listing of a folder; with [delimiter] false, of every file below it at any depth. */
    fun listPage(prefix: String, token: String? = null, maxKeys: Int? = null, delimiter: Boolean = true): ListPage {
        val params = linkedMapOf("list-type" to "2", "prefix" to prefix)
        if (delimiter) params["delimiter"] = "/"
        if (token != null) params["continuation-token"] = token
        if (maxKeys != null) params["max-keys"] = maxKeys.toString()
        return parseListPage(get(signedUrl(bucketPath(), params, 300)))
    }

    /**
     * Buckets visible with these keys (ListBuckets), in alphabetical order. Keys limited to a single
     * bucket usually lack this permission: in that case an S3Exception (403) is thrown.
     */
    fun listBuckets(): List<String> {
        val url = "https://${cfg.host}/?" + SigV4.presignQuery(
            "GET", cfg.host, "/", emptyMap(), cfg.accessKey, cfg.secretKey, cfg.region, "s3", clock(), 300,
        )
        return parseBuckets(get(url)).sortedWith(String.CASE_INSENSITIVE_ORDER)
    }

    /** Full listing of a folder: follows the pagination past 1000 items. */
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

    /** S3 has no real folders: the whole tree comes as one list of keys, a thousand at a time. */
    override fun walk(prefix: String, stop: () -> Boolean, piece: (Listing) -> Unit): Walked {
        var token: String? = null
        var pages = 0
        do {
            if (stop()) return Walked(0, true)
            val page = listPage(prefix, token, delimiter = false)
            piece(Listing(emptyList(), page.files))
            token = page.nextToken
            if (++pages > 10_000) return Walked(0, true)
        } while (token != null)
        return Walked(0, false)
    }

    private fun get(url: String): ByteArray {
        val conn = URL(url).openConnection() as HttpURLConnection
        trust.apply(conn)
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
            throw tlsProblem(e, cfg.hostName)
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
                // not every parser supports it: S3 responses have no DOCTYPE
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

        /** Reads a ListObjectsV2 response, looking only at the direct children of the root. */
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
                        files += RemoteFile(key, el.childText("Size")?.trim()?.toLongOrNull() ?: 0L, el.childText("LastModified")?.trim().orEmpty())
                    }
                    "IsTruncated" -> truncated = el.textContent.trim().equals("true", ignoreCase = true)
                    "NextContinuationToken" -> token = el.textContent
                }
            }
            return ListPage(folders, files, if (truncated) token else null)
        }

        /** Bucket names from a ListAllMyBucketsResult response. */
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
