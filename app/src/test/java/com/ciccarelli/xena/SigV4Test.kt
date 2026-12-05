package com.ciccarelli.xena

import com.ciccarelli.xena.s3.S3Client
import com.ciccarelli.xena.s3.S3Config
import com.ciccarelli.xena.s3.SigV4
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Vettori di prova ufficiali di AWS: se uno di questi fallisce, la firma è sbagliata. */
class SigV4Test {
    private val emptyHash = SigV4.sha256Hex(ByteArray(0))

    @Test
    fun hashOfEmptyPayload() =
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", emptyHash)

    /** AWS Signature Version 4 Test Suite, «get-vanilla». */
    @Test
    fun getVanilla() {
        val auth = SigV4.authorizationHeader(
            method = "GET", canonicalUri = "/", canonicalQuery = "",
            headers = mapOf("host" to "example.amazonaws.com", "x-amz-date" to "20150830T123600Z"),
            payloadHash = emptyHash,
            accessKey = "AKIDEXAMPLE", secretKey = "wJalrXUtnFEMI/K7MDENG+bPxRfiCYEXAMPLEKEY",
            region = "us-east-1", service = "service", amzDate = "20150830T123600Z",
        )
        assertEquals(
            "AWS4-HMAC-SHA256 Credential=AKIDEXAMPLE/20150830/us-east-1/service/aws4_request, " +
                "SignedHeaders=host;x-amz-date, " +
                "Signature=5fa00fa31553b73ebf1942676e86291e8372ff2a2260956d9b8aae1d763fbf31",
            auth,
        )
    }

    /** Documentazione S3, «Example: GET Object» (firma nelle intestazioni, con Range). */
    @Test
    fun s3GetObjectWithRange() {
        val auth = SigV4.authorizationHeader(
            method = "GET", canonicalUri = "/test.txt", canonicalQuery = "",
            headers = mapOf(
                "host" to "examplebucket.s3.amazonaws.com",
                "range" to "bytes=0-9",
                "x-amz-content-sha256" to emptyHash,
                "x-amz-date" to "20130524T000000Z",
            ),
            payloadHash = emptyHash,
            accessKey = "AKIAIOSFODNN7EXAMPLE", secretKey = "wJalrXUtnFEMI/K7MDENG/bPxRfiCYEXAMPLEKEY",
            region = "us-east-1", service = "s3", amzDate = "20130524T000000Z",
        )
        assertTrue(auth.endsWith("Signature=f0e8bdb87c964420e857bd35b5d6ed310bd44f0170aba48dd91039c6036bdb41"))
    }

    /** Documentazione S3, «Example: presigned URL» (firma nella query string, come usa l'app). */
    @Test
    fun s3PresignedUrl() {
        val query = SigV4.presignQuery(
            method = "GET", host = "examplebucket.s3.amazonaws.com", canonicalUri = "/test.txt",
            params = emptyMap(),
            accessKey = "AKIAIOSFODNN7EXAMPLE", secretKey = "wJalrXUtnFEMI/K7MDENG/bPxRfiCYEXAMPLEKEY",
            region = "us-east-1", service = "s3",
            time = Instant.parse("2013-05-24T00:00:00Z"), expiresSeconds = 86400,
        )
        assertEquals(
            "X-Amz-Algorithm=AWS4-HMAC-SHA256" +
                "&X-Amz-Credential=AKIAIOSFODNN7EXAMPLE%2F20130524%2Fus-east-1%2Fs3%2Faws4_request" +
                "&X-Amz-Date=20130524T000000Z&X-Amz-Expires=86400&X-Amz-SignedHeaders=host" +
                "&X-Amz-Signature=aeeed9bbccd4d02ee5c0109b86d86835f995330da4c265957d157751f604d404",
            query,
        )
    }

    /** Lo stesso vettore passando dal client, in stile virtual-host. */
    @Test
    fun clientPresignedUrlMatchesAwsExample() {
        val cfg = S3Config(
            endpoint = "https://s3.amazonaws.com/", region = "us-east-1", bucket = "examplebucket",
            rootPrefix = "", accessKey = "AKIAIOSFODNN7EXAMPLE",
            secretKey = "wJalrXUtnFEMI/K7MDENG/bPxRfiCYEXAMPLEKEY", virtualHost = true,
        )
        val url = S3Client(cfg) { Instant.parse("2013-05-24T00:00:00Z") }.presignedGet("test.txt", 86400)
        assertTrue(url.startsWith("https://examplebucket.s3.amazonaws.com/test.txt?"))
        assertTrue(url.endsWith("X-Amz-Signature=aeeed9bbccd4d02ee5c0109b86d86835f995330da4c265957d157751f604d404"))
    }

    @Test
    fun configToStringHidesKeys() {
        val cfg = S3Config("s3.example.com", "eu-west-1", "musica", "", "TESTACCESSKEYSEGRETA", "segretissima")
        assertTrue(!cfg.toString().contains("TESTACCESSKEYSEGRETA") && !cfg.toString().contains("segretissima"))
    }
}
