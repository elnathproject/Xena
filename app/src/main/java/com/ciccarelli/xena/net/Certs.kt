/*
 * Xena: Android music player for S3 and WebDAV.
 * Copyright (C) 2026 Elnath Project. GPL-3.0-or-later: see the LICENSE file.
 */
package com.ciccarelli.xena.net

import java.io.ByteArrayInputStream
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.text.SimpleDateFormat
import java.util.Base64
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** Reading certificates and their fingerprints. No Android classes, so the unit tests run on the JVM. */
object Certs {
    private const val BEGIN = "-----BEGIN CERTIFICATE-----"
    private const val END = "-----END CERTIFICATE-----"

    /**
     * The first certificate of a file in PEM or DER. A PEM file may hold a chain (the server's
     * certificate first, as servers send it) and text around the blocks, such as the output of
     * «openssl x509 -text». Throws [CertificateException] when there is no certificate.
     */
    fun read(bytes: ByteArray): X509Certificate {
        val text = String(bytes, Charsets.ISO_8859_1)
        val begin = text.indexOf(BEGIN)
        val der = if (begin >= 0) {
            val end = text.indexOf(END, begin)
            if (end < 0) throw CertificateException("PEM block not closed")
            try {
                Base64.getMimeDecoder().decode(text.substring(begin + BEGIN.length, end))
            } catch (e: IllegalArgumentException) {
                throw CertificateException("PEM block not readable", e)
            }
        } else {
            bytes
        }
        return parse(der)
    }

    /** One certificate in DER. */
    fun parse(der: ByteArray): X509Certificate = try {
        CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(der)) as X509Certificate
    } catch (e: CertificateException) {
        throw e
    } catch (e: Exception) {
        throw CertificateException("not a certificate", e)
    }

    /** SHA-256 of the whole certificate in DER. */
    fun sha256(der: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(der)

    /** «AB:CD:…»: upper-case hexadecimal, two characters at a time, separated by colons. */
    fun format(digest: ByteArray): String = digest.joinToString(":") { "%02X".format(it.toInt() and 0xff) }

    fun fingerprint(der: ByteArray): String = format(sha256(der))

    /** A date of a certificate, as «2026-12-09» (UTC). */
    fun day(d: Date): String = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT)
        .apply { timeZone = TimeZone.getTimeZone("UTC") }
        .format(d)
}

/** A certificate fixed for a server: kept and compared as the whole certificate in DER. */
class PinnedCert(der: ByteArray) {
    private val bytes = der.copyOf()
    val der: ByteArray get() = bytes.copyOf()
    val x509: X509Certificate = Certs.parse(bytes)
    val sha256: ByteArray = Certs.sha256(bytes)
    val fingerprint: String get() = Certs.format(sha256)

    fun matches(c: X509Certificate) = Certs.sha256(c.encoded).contentEquals(sha256)

    override fun equals(other: Any?) = other is PinnedCert && other.sha256.contentEquals(sha256)
    override fun hashCode() = sha256.contentHashCode()
    override fun toString() = "PinnedCert($fingerprint)"

    companion object {
        fun of(c: X509Certificate) = PinnedCert(c.encoded)
    }
}
