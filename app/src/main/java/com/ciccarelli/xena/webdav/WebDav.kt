/*
 * Xena: Android music player for S3 and WebDAV.
 * Copyright (C) 2026 Elnath Project. GPL-3.0-or-later: see the LICENSE file.
 */
package com.ciccarelli.xena.webdav

import com.ciccarelli.xena.net.Net
import com.ciccarelli.xena.net.PersonalCert
import com.ciccarelli.xena.net.PinnedTrust
import com.ciccarelli.xena.net.normHost
import com.ciccarelli.xena.net.tlsProblem
import com.ciccarelli.xena.s3.SigV4
import com.ciccarelli.xena.source.Listing
import com.ciccarelli.xena.source.MusicSource
import com.ciccarelli.xena.source.Playable
import com.ciccarelli.xena.source.Problem
import com.ciccarelli.xena.source.RemoteFile
import com.ciccarelli.xena.source.SourceConfig
import com.ciccarelli.xena.source.SourceException
import com.ciccarelli.xena.source.normalizePrefix
import com.ciccarelli.xena.source.walkFolders
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.URI
import java.net.UnknownHostException
import javax.net.ssl.SSLException
import javax.xml.parsers.DocumentBuilderFactory
import okhttp3.Credentials
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.w3c.dom.Element
import org.w3c.dom.Node

/**
 * WebDAV server (Nextcloud, ownCloud, NAS, «rclone serve webdav»…), with Basic authentication over
 * HTTPS only. toString() never shows the password.
 */
data class WebDavConfig(
    /** Address of the WebDAV folder, for example «https://cloud.example.com/remote.php/dav/files/name/». */
    val url: String,
    val user: String,
    val password: String,
    val rootPrefix: String,
    override val personalCert: PersonalCert = PersonalCert.OFF,
) : SourceConfig {
    /** Address with scheme and trailing slash; without a scheme, https is assumed. */
    val baseUrl: String
        get() = url.trim().let { if (it.contains("://")) it else "https://$it" }.trimEnd('/') + "/"

    val host: String
        get() = runCatching { URI(baseUrl).host }.getOrNull().orEmpty()

    /** Port of the address, 443 when it has none. */
    val port: Int
        get() = runCatching { URI(baseUrl).port }.getOrNull()?.takeIf { it > 0 } ?: 443

    override val certHosts: Set<String>
        get() = if (host.isEmpty()) emptySet() else setOf(normHost(host))

    val isHttps: Boolean
        get() = baseUrl.startsWith("https://", ignoreCase = true)

    override val root: String
        get() = normalizePrefix(rootPrefix)

    override val label: String
        get() = host.ifEmpty { "WebDAV" }

    override val id: String
        get() = "webdav:$user@$baseUrl"

    override fun client() = WebDavClient(this)

    override fun toString() = "WebDavConfig(url=$url, user=$user, rootPrefix=$rootPrefix, personalCert=$personalCert)"
}

class WebDavClient(private val cfg: WebDavConfig) : MusicSource {
    /** The client with the trust rule of this source (the shared client when the switch is off). */
    private val http = Net.client(PinnedTrust.of(cfg))

    private val auth = if (cfg.user.isEmpty() && cfg.password.isEmpty()) null
    else Credentials.basic(cfg.user, cfg.password, Charsets.UTF_8)

    /** URL of a key: each segment encoded in UTF-8, the «/» left as they are. */
    fun urlFor(key: String): String = cfg.baseUrl + SigV4.uriEncode(key, encodeSlash = false)

    override fun playable(key: String): Playable {
        requireHttps()
        return Playable(urlFor(key), auth?.let { mapOf("Authorization" to it) } ?: emptyMap())
    }

    /** Many servers refuse «Depth: infinity»: one folder at a time, four at once. */
    override fun walk(prefix: String, stop: () -> Boolean, piece: (Listing) -> Unit) = walkFolders(this, prefix, 4, stop, piece)

    override fun list(prefix: String): Listing {
        requireHttps()
        val url = urlFor(prefix)
        val request = Request.Builder()
            .url(url)
            .method("PROPFIND", PROPFIND_BODY.toRequestBody("application/xml; charset=utf-8".toMediaType()))
            .header("Depth", "1")
            .header("User-Agent", "Xena")
            .apply { auth?.let { header("Authorization", it) } }
            .build()
        try {
            http.newCall(request).execute().use { r ->
                val body = r.body?.let { b ->
                    // 64 MB limit: a huge folder or a wrong response cannot exhaust the memory
                    val out = ByteArrayOutputStream()
                    b.byteStream().use { input ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            if (out.size() > MAX_RESPONSE) throw SourceException(Problem.RESPONSE_TOO_LARGE)
                        }
                    }
                    out.toByteArray()
                } ?: ByteArray(0)
                if (r.code != 207) throw errorFor(r.code)
                return parseMultistatus(body, URI(r.request.url.toString()).rawPath, prefix)
            }
        } catch (e: SourceException) {
            throw e
        } catch (e: UnknownHostException) {
            throw SourceException(Problem.UNREACHABLE, cfg.host)
        } catch (e: ConnectException) {
            throw SourceException(Problem.UNREACHABLE, cfg.host)
        } catch (e: SocketTimeoutException) {
            throw SourceException(Problem.TIMEOUT, cfg.host)
        } catch (e: SSLException) {
            throw tlsProblem(e, cfg.host)
        } catch (e: IOException) {
            throw SourceException(Problem.NETWORK, e.javaClass.simpleName)
        } catch (e: IllegalArgumentException) {
            throw SourceException(Problem.DAV_BAD_URL)
        }
    }

    private fun requireHttps() {
        if (!cfg.isHttps) throw SourceException(Problem.DAV_HTTPS_ONLY)
    }

    private fun errorFor(code: Int): SourceException {
        return when (code) {
            401 -> SourceException(Problem.DAV_AUTH, httpCode = code)
            403 -> SourceException(Problem.DAV_FORBIDDEN, httpCode = code)
            404 -> SourceException(Problem.DAV_NOT_FOUND, httpCode = code)
            200, 405, 501 -> SourceException(Problem.DAV_NOT_WEBDAV, code.toString(), httpCode = code)
            301, 302, 307, 308 -> SourceException(Problem.DAV_REDIRECT, code.toString(), httpCode = code)
            else -> SourceException(Problem.SERVER_ERROR, "HTTP $code", httpCode = code)
        }
    }

    companion object {
        private const val MAX_RESPONSE = 64 * 1024 * 1024

        private const val PROPFIND_BODY = """<?xml version="1.0" encoding="utf-8"?>
<d:propfind xmlns:d="DAV:"><d:prop><d:resourcetype/><d:getcontentlength/><d:getlastmodified/></d:prop></d:propfind>"""

        /** Decodes «%xx» as UTF-8, leaving «+» as it is (in paths it is not a space). */
        fun percentDecode(s: String): String {
            if (!s.contains('%')) return s
            val out = ByteArrayOutputStream()
            var i = 0
            while (i < s.length) {
                if (s[i] == '%' && i + 2 < s.length && s[i + 1].isHex() && s[i + 2].isHex()) {
                    out.write(s.substring(i + 1, i + 3).toInt(16))
                    i += 3
                } else {
                    // a run without «%» is written in one go, so surrogate pairs (emoji) stay whole
                    var j = s.indexOf('%', i + 1)
                    if (j < 0) j = s.length
                    out.write(s.substring(i, j).toByteArray(Charsets.UTF_8))
                    i = j
                }
            }
            return out.toString("UTF-8")
        }

        private fun Char.isHex() = this in '0'..'9' || this in 'a'..'f' || this in 'A'..'F'

        /**
         * Decoded path of an href: full URL, absolute path or (rarely) relative to the requested
         * folder, whose path is [base], with the trailing slash.
         */
        private fun hrefPath(href: String, base: String): String {
            val h = href.trim()
            val raw = when {
                h.contains("://") ->
                    runCatching { URI(h.replace(" ", "%20")).rawPath }.getOrNull()
                        ?: h.substringAfter("://").let { r -> r.indexOf('/').let { if (it < 0) "/" else r.substring(it) } }
                h.startsWith("/") -> h
                else -> base + h
            }
            return percentDecode(raw.substringBefore('?'))
        }

        /**
         * Reads a 207 Multi-Status response to PROPFIND with Depth: 1. [requestPath] is the (still
         * encoded) path of the requested folder, [prefix] its key. The folder itself is among the
         * responses and is skipped; the other responses are its direct children, of which only the
         * last segment counts, so it does not matter how the server writes the rest of the href.
         */
        fun parseMultistatus(xml: ByteArray, requestPath: String, prefix: String): Listing {
            val root = try {
                parse(xml)
            } catch (e: Exception) {
                throw SourceException(Problem.DAV_NOT_MULTISTATUS)
            }
            if (root.name() != "multistatus") throw SourceException(Problem.DAV_NOT_MULTISTATUS)
            val base = requestPath.trimEnd('/') + "/"
            val self = percentDecode(requestPath).trimEnd('/')
            val folders = mutableListOf<String>()
            val files = mutableListOf<RemoteFile>()
            for (resp in root.children().filter { it.name() == "response" }) {
                val href = resp.childText("href") ?: continue
                val path = hrefPath(href, base).trimEnd('/')
                if (path.length <= self.length) continue // the requested folder
                val name = path.substringAfterLast('/')
                if (name.isEmpty() || name == "." || name == "..") continue
                val props = resp.children()
                    .filter { it.name() == "propstat" && (it.childText("status")?.contains(" 200") ?: true) }
                    .flatMap { ps -> ps.children().filter { it.name() == "prop" } }
                val isFolder = props.any { p ->
                    p.children().any { it.name() == "resourcetype" && it.children().any { c -> c.name() == "collection" } }
                }
                if (isFolder) {
                    folders += "$prefix$name/"
                } else {
                    val size = props.firstNotNullOfOrNull { it.childText("getcontentlength")?.trim()?.toLongOrNull() } ?: 0L
                    val modified = props.firstNotNullOfOrNull { it.childText("getlastmodified")?.trim() }.orEmpty()
                    files += RemoteFile(prefix + name, size, modified)
                }
            }
            return Listing(folders, files)
        }

        private fun parse(xml: ByteArray): Element {
            val factory = DocumentBuilderFactory.newInstance()
            factory.isNamespaceAware = true
            try {
                factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            } catch (e: Exception) {
                // not every parser supports it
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
    }
}
