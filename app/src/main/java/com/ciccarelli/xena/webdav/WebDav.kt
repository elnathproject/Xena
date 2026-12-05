/*
 * Xena: lettore musicale Android per S3 e WebDAV.
 * Copyright (C) 2026 Alessandro Ciccarelli. GPL-3.0-or-later: vedi il file LICENSE.
 */
package com.ciccarelli.xena.webdav

import com.ciccarelli.xena.s3.SigV4
import com.ciccarelli.xena.source.Listing
import com.ciccarelli.xena.source.MusicSource
import com.ciccarelli.xena.source.Playable
import com.ciccarelli.xena.source.RemoteFile
import com.ciccarelli.xena.source.SourceConfig
import com.ciccarelli.xena.source.SourceException
import com.ciccarelli.xena.source.normalizePrefix
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.URI
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException
import javax.xml.parsers.DocumentBuilderFactory
import okhttp3.Credentials
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.w3c.dom.Element
import org.w3c.dom.Node

/**
 * Server WebDAV (Nextcloud, ownCloud, NAS, «rclone serve webdav»…), con autenticazione Basic e
 * solo su HTTPS. toString() non mostra mai la password.
 */
data class WebDavConfig(
    /** Indirizzo della cartella WebDAV, per esempio «https://cloud.example.com/remote.php/dav/files/nome/». */
    val url: String,
    val user: String,
    val password: String,
    val rootPrefix: String,
) : SourceConfig {
    /** Indirizzo con lo schema e la barra finale; senza schema si intende https. */
    val baseUrl: String
        get() = url.trim().let { if (it.contains("://")) it else "https://$it" }.trimEnd('/') + "/"

    val host: String
        get() = runCatching { URI(baseUrl).host }.getOrNull().orEmpty()

    val isHttps: Boolean
        get() = baseUrl.startsWith("https://", ignoreCase = true)

    override val root: String
        get() = normalizePrefix(rootPrefix)

    override val label: String
        get() = host.ifEmpty { "WebDAV" }

    override val id: String
        get() = "webdav:$user@$baseUrl"

    override fun client() = WebDavClient(this)

    override fun toString() = "WebDavConfig(url=$url, user=$user, rootPrefix=$rootPrefix)"
}

class WebDavClient(private val cfg: WebDavConfig) : MusicSource {
    private val auth = if (cfg.user.isEmpty() && cfg.password.isEmpty()) null
    else Credentials.basic(cfg.user, cfg.password, Charsets.UTF_8)

    /** URL di una chiave: ogni segmento codificato in UTF-8, le «/» intatte. */
    fun urlFor(key: String): String = cfg.baseUrl + SigV4.uriEncode(key, encodeSlash = false)

    override fun playable(key: String): Playable {
        requireHttps()
        return Playable(urlFor(key), auth?.let { mapOf("Authorization" to it) } ?: emptyMap())
    }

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
                    // limite di 64 MB: una cartella enorme o una risposta sbagliata non esaurisce la memoria
                    val out = ByteArrayOutputStream()
                    b.byteStream().use { input ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            if (out.size() > MAX_RESPONSE) throw SourceException("Risposta del server troppo grande.")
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
            throw SourceException("Server irraggiungibile: ${cfg.host}. Controlla l'indirizzo e la connessione.")
        } catch (e: ConnectException) {
            throw SourceException("Server irraggiungibile: ${cfg.host}. Controlla l'indirizzo e la connessione.")
        } catch (e: SocketTimeoutException) {
            throw SourceException("Il server ${cfg.host} non risponde (tempo scaduto).")
        } catch (e: SSLException) {
            throw SourceException("Connessione sicura con ${cfg.host} non riuscita.")
        } catch (e: IOException) {
            throw SourceException("Errore di rete (${e.javaClass.simpleName}).")
        } catch (e: IllegalArgumentException) {
            throw SourceException("Indirizzo del server non valido.")
        }
    }

    private fun requireHttps() {
        if (!cfg.isHttps) throw SourceException("Serve un indirizzo https://: Xena non manda la password in chiaro.")
    }

    private fun errorFor(code: Int): SourceException {
        val msg = when (code) {
            401 -> "Nome utente o password non validi (HTTP 401)."
            403 -> "Accesso negato a questa cartella (HTTP 403)."
            404 -> "Cartella non trovata: controlla l'indirizzo e la cartella iniziale (HTTP 404)."
            200, 405, 501 -> "L'indirizzo non risponde come un server WebDAV (HTTP $code): controlla l'URL."
            301, 302, 307, 308 -> "Il server rimanda a un altro indirizzo (HTTP $code): controlla l'URL."
            else -> "Errore del server (HTTP $code)."
        }
        return SourceException(msg, code)
    }

    companion object {
        private const val MAX_RESPONSE = 64 * 1024 * 1024

        private const val PROPFIND_BODY = """<?xml version="1.0" encoding="utf-8"?>
<d:propfind xmlns:d="DAV:"><d:prop><d:resourcetype/><d:getcontentlength/></d:prop></d:propfind>"""

        /** Un solo client per tutta l'app: connessioni riusate. Segue i rimandi tenendo PROPFIND. */
        private val http: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
                .followSslRedirects(false) // niente rimandi da https a http
                .build()
        }

        /** Decodifica «%xx» come UTF-8, lasciando «+» com'è (nei percorsi non è uno spazio). */
        fun percentDecode(s: String): String {
            if (!s.contains('%')) return s
            val out = ByteArrayOutputStream()
            var i = 0
            while (i < s.length) {
                if (s[i] == '%' && i + 2 < s.length && s[i + 1].isHex() && s[i + 2].isHex()) {
                    out.write(s.substring(i + 1, i + 3).toInt(16))
                    i += 3
                } else {
                    // tratto senza «%» scritto in blocco: le coppie surrogate (emoji) restano intere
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
         * Percorso decodificato di un href: URL completo, percorso assoluto oppure (raro) relativo
         * alla cartella chiesta, che ha il percorso [base] con la barra finale.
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
         * Legge una risposta 207 Multi-Status di PROPFIND con Depth: 1. [requestPath] è il percorso
         * (ancora codificato) della cartella chiesta, [prefix] la sua chiave. La cartella stessa compare
         * tra le risposte e viene saltata; le altre risposte sono i suoi figli diretti, di cui conta
         * solo l'ultimo segmento: così non importa come il server scrive il resto dell'href.
         */
        fun parseMultistatus(xml: ByteArray, requestPath: String, prefix: String): Listing {
            val root = try {
                parse(xml)
            } catch (e: Exception) {
                throw SourceException("Risposta del server non leggibile: l'indirizzo è davvero WebDAV?")
            }
            if (root.name() != "multistatus") throw SourceException("Risposta del server non WebDAV.")
            val base = requestPath.trimEnd('/') + "/"
            val self = percentDecode(requestPath).trimEnd('/')
            val folders = mutableListOf<String>()
            val files = mutableListOf<RemoteFile>()
            for (resp in root.children().filter { it.name() == "response" }) {
                val href = resp.childText("href") ?: continue
                val path = hrefPath(href, base).trimEnd('/')
                if (path.length <= self.length) continue // la cartella chiesta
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
                    files += RemoteFile(prefix + name, size)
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
                // non tutti i parser lo supportano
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
