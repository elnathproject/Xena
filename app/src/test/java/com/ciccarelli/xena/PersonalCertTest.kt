package com.ciccarelli.xena

import com.ciccarelli.xena.net.Certs
import com.ciccarelli.xena.net.PersonalCert
import com.ciccarelli.xena.net.PersonalCertException
import com.ciccarelli.xena.net.PinnedCert
import com.ciccarelli.xena.net.PinnedTrust
import com.ciccarelli.xena.net.tlsProblem
import com.ciccarelli.xena.s3.S3Config
import com.ciccarelli.xena.source.Problem
import com.ciccarelli.xena.webdav.WebDavConfig
import java.lang.reflect.Proxy
import java.security.cert.Certificate
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLSession
import javax.net.ssl.X509TrustManager
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * The personal certificate: reading PEM and DER, fingerprints, the trust rule and the host name check.
 * The certificates in resources/certs/ were made for these tests with openssl (no keys are kept):
 * «leaf» for pi.example and 192.168.1.10, signed by «ca»; «other», a different self-signed certificate
 * with the same names; «noname», self-signed with no name in the SAN field, like many made at home.
 */
class PersonalCertTest {
    private fun bytes(name: String) = javaClass.getResourceAsStream("/certs/$name")!!.use { it.readBytes() }
    private fun cert(name: String) = Certs.read(bytes(name))

    private val leaf = cert("leaf.pem")
    private val other = cert("other.pem")
    private val noname = cert("noname.pem")
    private val day = 24 * 3600 * 1000L
    private val validNow = leaf.notBefore.time + day

    /** The system verification of the phone, replaced: it accepts everything or nothing. */
    private fun system(accepts: Boolean) = object : X509TrustManager {
        override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
            if (!accepts) throw CertificateException("unknown authority")
        }

        override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = Unit
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    private fun trust(
        enabled: Boolean = true,
        pinned: X509Certificate? = leaf,
        systemAccepts: Boolean = false,
        now: Long = validNow,
        hosts: Set<String> = setOf("pi.example"),
    ) = PinnedTrust(hosts, enabled, pinned?.let { PinnedCert.of(it) }, { system(systemAccepts) }, { now })

    private fun refusal(t: PinnedTrust, chain: X509Certificate, host: String?): CertificateException? = try {
        t.checkServer(arrayOf(chain), "RSA", host)
        null
    } catch (e: CertificateException) {
        e
    }

    // --- reading

    @Test
    fun pemAndDerGiveTheSameCertificate() {
        assertArrayEquals(leaf.encoded, cert("leaf.der").encoded)
    }

    @Test
    fun aChainGivesItsFirstCertificate() {
        assertArrayEquals(leaf.encoded, cert("chain.pem").encoded)
    }

    @Test
    fun textAroundThePemBlockIsIgnored() {
        assertArrayEquals(leaf.encoded, cert("leaf_text.pem").encoded)
    }

    @Test
    fun aFileWithoutCertificateIsRefused() {
        for (b in listOf("hello".toByteArray(), "-----BEGIN CERTIFICATE-----\nAAAA".toByteArray(), ByteArray(0))) {
            try {
                Certs.read(b)
                fail("read: ${String(b)}")
            } catch (e: CertificateException) {
                // expected
            }
        }
    }

    // --- fingerprint

    @Test
    fun fingerprintIsTheSha256OfTheWholeDer() {
        // computed with «openssl x509 -noout -fingerprint -sha256»
        assertEquals(
            "39:63:75:D3:E6:1D:A6:0B:E2:C6:26:81:6B:5C:17:1A:95:E7:58:FB:64:EE:BA:9D:D5:9B:37:FA:55:7C:F6:90",
            PinnedCert.of(leaf).fingerprint,
        )
        assertEquals(
            "1A:E4:CF:09:E7:0E:B0:07:BE:78:55:23:2B:28:8C:57:6C:65:39:16:38:49:DA:43:EB:E2:16:98:2D:58:7F:A0",
            Certs.fingerprint(other.encoded),
        )
        assertEquals("0A:FF:00", Certs.format(byteArrayOf(0x0a, 0xff.toByte(), 0)))
    }

    @Test
    fun pinnedCertificatesCompareByContent() {
        assertEquals(PinnedCert.of(leaf), PinnedCert(bytes("leaf.der")))
        assertFalse(PinnedCert.of(leaf) == PinnedCert.of(other))
    }

    // --- trust rule

    @Test
    fun whenTheSystemAcceptsNothingElseIsNeeded() {
        assertNull(refusal(trust(systemAccepts = true, pinned = null), other, "pi.example"))
        assertNull(refusal(trust(enabled = false, systemAccepts = true), other, "pi.example"))
    }

    @Test
    fun theSavedCertificateIsAcceptedWhenTheSystemRefusesIt() {
        assertNull(refusal(trust(), leaf, "pi.example"))
        assertNull(refusal(trust(), leaf, "PI.Example.")) // case and final dot do not matter
    }

    @Test
    fun aDifferentCertificateIsRefusedWithItsFingerprint() {
        val e = refusal(trust(), other, "pi.example") as PersonalCertException
        assertEquals(Problem.CERT_CHANGED, e.problem)
        assertEquals(Certs.fingerprint(other.encoded), e.detail)
    }

    @Test
    fun anExpiredSavedCertificateIsRefused() {
        val e = refusal(trust(now = leaf.notAfter.time + day), leaf, "pi.example") as PersonalCertException
        assertEquals(Problem.CERT_EXPIRED, e.problem)
        assertEquals(Certs.day(leaf.notAfter), e.detail)
        val early = refusal(trust(now = leaf.notBefore.time - day), leaf, "pi.example") as PersonalCertException
        assertEquals(Problem.CERT_NOT_YET_VALID, early.problem)
    }

    @Test
    fun withTheSwitchOffOnlyTheSystemCounts() {
        val e = refusal(trust(enabled = false), leaf, "pi.example")
        assertTrue(e != null && e !is PersonalCertException)
    }

    @Test
    fun otherHostsKeepTheSystemTrustOnly() {
        for (host in listOf("evil.example", null)) {
            val e = refusal(trust(), leaf, host)
            assertTrue("$host", e != null && e !is PersonalCertException)
        }
    }

    @Test
    fun withNoCertificateSavedTheRefusalSaysSo() {
        val e = refusal(trust(pinned = null), leaf, "pi.example") as PersonalCertException
        assertEquals(Problem.CERT_NOT_SAVED, e.problem)
    }

    @Test
    fun tlsErrorsCarryTheReason() {
        val wrapped = SSLHandshakeException("handshake").apply {
            initCause(CertificateException("chain", PersonalCertException(Problem.CERT_CHANGED, "pi.example", "AB:CD")))
        }
        val s = tlsProblem(wrapped, "pi.example")
        assertEquals(Problem.CERT_CHANGED, s.problem)
        assertEquals(listOf("pi.example", "AB:CD"), s.args.toList())
        assertEquals(Problem.TLS, tlsProblem(SSLException("other"), "pi.example").problem)
    }

    // --- host name

    private fun session(c: X509Certificate): SSLSession = Proxy.newProxyInstance(
        javaClass.classLoader, arrayOf(SSLSession::class.java),
    ) { _, m, _ -> if (m.name == "getPeerCertificates") arrayOf<Certificate>(c) else null } as SSLSession

    @Test
    fun theStandardHostNameCheckComesFirst() {
        assertTrue(trust(enabled = false).verify("pi.example", session(leaf)))
        assertTrue(trust(enabled = false).verify("192.168.1.10", session(leaf)))
        assertFalse(trust(enabled = false).verify("192.168.1.20", session(leaf)))
    }

    @Test
    fun aNameMissingFromTheSavedCertificateIsAcceptedOnlyForThatCertificate() {
        val hosts = setOf("192.168.1.20")
        assertFalse(trust(enabled = false, pinned = noname, hosts = hosts).verify("192.168.1.20", session(noname)))
        assertTrue(trust(pinned = noname, hosts = hosts).verify("192.168.1.20", session(noname)))
        assertFalse(trust(pinned = leaf, hosts = hosts).verify("192.168.1.20", session(noname)))
        assertFalse(trust(pinned = noname, hosts = hosts).verify("192.168.1.21", session(noname)))
    }

    // --- settings of a source

    @Test
    fun aCertificateCountsOnlyForTheAddressItWasSavedFor() {
        val pc = PersonalCert(true, PinnedCert.of(leaf), "pi.example")
        val same = WebDavConfig("https://pi.example:8443/music/", "u", "p", "", pc)
        assertEquals(PinnedCert.of(leaf), PinnedTrust.of(same).cert)
        assertSame(PinnedTrust.of(same), PinnedTrust.of(same.copy(user = "v")))
        val moved = same.copy(url = "https://nas.example/music/")
        assertNull(PinnedTrust.of(moved).cert)
        assertTrue(PinnedTrust.of(moved).enabled)
        assertSame(PinnedTrust.OFF, PinnedTrust.of(same.copy(personalCert = pc.copy(enabled = false))))
    }

    @Test
    fun s3HostsAreTheEndpointAndTheVirtualHostWithoutPort() {
        val c = S3Config("https://Pi.Example:9000/", "eu-west-1", "musica", "", "AK", "SK", virtualHost = true)
        assertEquals(setOf("pi.example", "musica.pi.example"), c.certHosts)
        assertEquals(9000, c.port)
        assertEquals(setOf("pi.example"), c.copy(virtualHost = false).certHosts)
        assertEquals(443, c.copy(endpoint = "s3.example.com").port)
    }
}
