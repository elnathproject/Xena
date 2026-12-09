/*
 * Xena: Android music player for S3 and WebDAV.
 * Copyright (C) 2026 Elnath Project. GPL-3.0-or-later: see the LICENSE file.
 */
package com.ciccarelli.xena.net

import com.ciccarelli.xena.source.Problem
import com.ciccarelli.xena.source.SourceConfig
import com.ciccarelli.xena.source.SourceException
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URLConnection
import java.security.KeyStore
import java.security.cert.CertificateException
import java.security.cert.CertificateExpiredException
import java.security.cert.CertificateNotYetValidException
import java.security.cert.X509Certificate
import java.util.Date
import java.util.concurrent.TimeUnit
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSession
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509ExtendedTrustManager
import javax.net.ssl.X509TrustManager
import okhttp3.OkHttpClient
import okhttp3.internal.tls.OkHostnameVerifier

/**
 * The «personal certificate» setting of a source: the switch, and the certificate fixed for [host]
 * (the server it was read from or imported for). Off by default.
 */
data class PersonalCert(val enabled: Boolean = false, val cert: PinnedCert? = null, val host: String = "") {
    /** The certificate, if it belongs to one of [hosts]: after a change of address it no longer counts. */
    fun certFor(hosts: Set<String>): PinnedCert? = cert?.takeIf { normHost(host) in hosts }

    override fun toString() = "PersonalCert(enabled=$enabled, cert=$cert, host=$host)"

    companion object {
        val OFF = PersonalCert()
    }
}

/** Why a certificate was refused by the personal-certificate rule. */
class PersonalCertException(
    val problem: Problem,
    val host: String,
    /** The fingerprint of the certificate the server presented, or the date that makes it invalid. */
    val detail: String,
    cause: Throwable? = null,
) : CertificateException("$problem ($host)", cause)

/**
 * Trust rule for the connections of one source, the same for listing (OkHttp), playback (OkHttp)
 * and downloads and S3 requests (HttpsURLConnection):
 *
 * - the system verification first: if it passes, the connection is valid as for any other server;
 * - if it fails, and only with the switch on and only for the hosts of the source, the connection is
 *   accepted when the server's leaf certificate is the saved one, byte for byte (SHA-256 of the whole
 *   DER), and the saved certificate is valid today;
 * - host name: the standard verification; if it fails, accepted only for the hosts of the source when
 *   the leaf certificate is the saved one (certificates made at home often lack the right name).
 *
 * Any other host (a redirect, AutoEq) keeps the system trust only. With the switch off nothing is
 * changed: the system socket factory and host name verifier are used as before.
 */
class PinnedTrust internal constructor(
    hosts: Set<String>,
    val enabled: Boolean,
    val cert: PinnedCert?,
    private val system: () -> X509TrustManager = { systemTrustManager() },
    private val now: () -> Long = { System.currentTimeMillis() },
    private val standard: HostnameVerifier = OkHostnameVerifier,
) {
    val hosts: Set<String> = hosts.map(::normHost).toSet()

    /** True for the hosts the saved certificate may be used for. */
    fun covers(host: String?) = enabled && host != null && normHost(host) in hosts

    /**
     * The rule, given the chain and the host it came from; [systemCheck] runs the system verification.
     * Throws [PersonalCertException] when the switch is on, the host is the source's and the
     * certificate cannot be accepted.
     */
    internal fun check(chain: Array<X509Certificate>, host: String?, systemCheck: () -> Unit) {
        try {
            systemCheck()
            return
        } catch (e: CertificateException) {
            if (!covers(host) || chain.isEmpty()) throw e
            val h = host!!
            val leaf = chain[0]
            val pinned = cert ?: throw PersonalCertException(Problem.CERT_NOT_SAVED, h, Certs.fingerprint(leaf.encoded), e)
            if (!pinned.matches(leaf)) throw PersonalCertException(Problem.CERT_CHANGED, h, Certs.fingerprint(leaf.encoded), e)
            try {
                pinned.x509.checkValidity(Date(now()))
            } catch (x: CertificateExpiredException) {
                throw PersonalCertException(Problem.CERT_EXPIRED, h, Certs.day(pinned.x509.notAfter), x)
            } catch (x: CertificateNotYetValidException) {
                throw PersonalCertException(Problem.CERT_NOT_YET_VALID, h, Certs.day(pinned.x509.notBefore), x)
            }
        }
    }

    /** For the tests and for plain X509TrustManager callers: the system check without a socket. */
    internal fun checkServer(chain: Array<X509Certificate>, authType: String, host: String?) =
        check(chain, host) { system().checkServerTrusted(chain, authType) }

    val trustManager: X509ExtendedTrustManager = object : X509ExtendedTrustManager() {
        override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String, socket: Socket?) {
            val host = (socket as? SSLSocket)?.handshakeSession?.peerHost
            check(chain, host) {
                val s = system()
                if (s is X509ExtendedTrustManager) s.checkServerTrusted(chain, authType, socket)
                else s.checkServerTrusted(chain, authType)
            }
        }

        override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String, engine: SSLEngine?) {
            val host = engine?.handshakeSession?.peerHost ?: engine?.peerHost
            check(chain, host) {
                val s = system()
                if (s is X509ExtendedTrustManager) s.checkServerTrusted(chain, authType, engine)
                else s.checkServerTrusted(chain, authType)
            }
        }

        // without a socket the host is unknown: the system trust only
        override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) = checkServer(chain, authType, null)

        override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String, socket: Socket?) =
            throw CertificateException("client certificates are not accepted")

        override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String, engine: SSLEngine?) =
            throw CertificateException("client certificates are not accepted")

        override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) =
            throw CertificateException("client certificates are not accepted")

        override fun getAcceptedIssuers(): Array<X509Certificate> = system().acceptedIssuers
    }

    val hostnameVerifier = HostnameVerifier { host, session -> verify(host, session) }

    internal fun verify(host: String, session: SSLSession): Boolean {
        if (standard.verify(host, session)) return true
        val pinned = cert ?: return false
        if (!covers(host)) return false
        val leaf = try {
            session.peerCertificates.firstOrNull() as? X509Certificate
        } catch (e: SSLException) {
            null
        } ?: return false
        return pinned.matches(leaf)
    }

    val socketFactory: SSLSocketFactory by lazy {
        SSLContext.getInstance("TLS").apply { init(null, arrayOf(trustManager), null) }.socketFactory
    }

    /** On a single connection, never as the default of the app; with the switch off nothing changes. */
    fun apply(conn: URLConnection) {
        if (!enabled || conn !is HttpsURLConnection) return
        conn.sslSocketFactory = socketFactory
        conn.hostnameVerifier = hostnameVerifier
    }

    /** The OkHttp client with this rule, derived from [Net.base]: same pool, timeouts and redirects. */
    internal val okHttp: OkHttpClient by lazy {
        Net.base.newBuilder().sslSocketFactory(socketFactory, trustManager).hostnameVerifier(hostnameVerifier).build()
    }

    private data class Key(val hosts: Set<String>, val enabled: Boolean, val cert: PinnedCert?)

    companion object {
        /** The rule with the switch off: the system trust only. */
        val OFF = PinnedTrust(emptySet(), false, null)

        private val cache = object : LinkedHashMap<Key, PinnedTrust>(8, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Key, PinnedTrust>?) = size > 8
        }

        /** The rule of a source; the same object for equal settings, so OkHttp keeps reusing its connections. */
        fun of(cfg: SourceConfig): PinnedTrust {
            val p = cfg.personalCert
            if (!p.enabled) return OFF
            val hosts = cfg.certHosts.map(::normHost).toSet()
            val key = Key(hosts, true, p.certFor(hosts))
            return synchronized(cache) { cache.getOrPut(key) { PinnedTrust(key.hosts, true, key.cert) } }
        }

        fun systemTrustManager(): X509TrustManager = systemManager

        private val systemManager: X509TrustManager by lazy {
            TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
                .apply { init(null as KeyStore?) }
                .trustManagers.filterIsInstance<X509TrustManager>().first()
        }

        /**
         * The certificates [host] presents on [port], read with a TLS handshake that is then broken
         * off: no HTTP request is sent, so no credentials leave the phone. Only for «Test connection».
         */
        fun probe(host: String, port: Int): List<X509Certificate> {
            var seen: Array<X509Certificate>? = null
            val record = object : X509TrustManager {
                override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
                    seen = chain
                    throw CertificateException("read only")
                }

                override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) =
                    throw CertificateException("read only")

                override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            }
            val ctx = SSLContext.getInstance("TLS").apply { init(null, arrayOf(record), null) }
            Socket().use { raw ->
                raw.connect(InetSocketAddress(host, port), 15_000)
                raw.soTimeout = 15_000
                (ctx.socketFactory.createSocket(raw, host, port, true) as SSLSocket).use { s ->
                    try {
                        s.startHandshake()
                    } catch (e: IOException) {
                        // expected: the handshake is broken off by the trust manager above
                    }
                }
            }
            return seen?.toList()?.takeIf { it.isNotEmpty() } ?: throw IOException("no certificate from $host")
        }
    }
}

/** Host as compared by the rule: lower case, without the brackets of IPv6 and the final dot. */
fun normHost(h: String): String = h.trim().removePrefix("[").removeSuffix("]").trimEnd('.').lowercase()

/** The error of a failed TLS connection: the personal-certificate reason if there is one. */
fun tlsProblem(e: SSLException, host: String): SourceException {
    var c: Throwable? = e
    while (c != null) {
        if (c is PersonalCertException) {
            return if (c.problem == Problem.CERT_NOT_SAVED) SourceException(c.problem, c.host)
            else SourceException(c.problem, c.host, c.detail)
        }
        c = c.cause
    }
    return SourceException(Problem.TLS, host)
}

/** The OkHttp client of the app (WebDAV listing, playback), one per trust rule, sharing one pool. */
object Net {
    val base: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .followSslRedirects(false) // no redirects between https and http
            .build()
    }

    /**
     * With the switch off, the base client. Otherwise the client of the rule: OkHttp keeps the
     * connections of different rules apart, so a new certificate takes effect at the next connection.
     */
    fun client(trust: PinnedTrust): OkHttpClient = if (trust.enabled) trust.okHttp else base
}
