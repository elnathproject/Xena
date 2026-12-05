package com.ciccarelli.xena

import com.ciccarelli.xena.s3.S3Client
import com.ciccarelli.xena.s3.S3Config
import com.ciccarelli.xena.s3.SigV4
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Names with spaces, accents, apostrophes and symbols: the most likely source of errors. */
class EncodingTest {
    @Test
    fun pathKeepsSlashesAndEncodesEverythingElse() {
        assertEquals(
            "Musica/Lucio%20Dalla/2%20-%20L%27anno%20che%20verr%C3%A0.flac",
            SigV4.uriEncode("Musica/Lucio Dalla/2 - L'anno che verrà.flac", encodeSlash = false),
        )
    }

    @Test
    fun reservedCharacters() {
        assertEquals("a%2Bb%26c%3Dd%28e%29%5Bf%5D~g_h.i-j", SigV4.uriEncode("a+b&c=d(e)[f]~g_h.i-j"))
        assertEquals("a%2Fb", SigV4.uriEncode("a/b"))
        assertEquals("%E2%99%AA%20%C3%B1", SigV4.uriEncode("♪ ñ"))
    }

    @Test
    fun queryParametersAreSortedAfterEncoding() {
        assertEquals(
            "delimiter=%2F&list-type=2&prefix=Jazz%20%26%20Blues%2F",
            SigV4.canonicalQuery(linkedMapOf("prefix" to "Jazz & Blues/", "list-type" to "2", "delimiter" to "/")),
        )
    }

    @Test
    fun pathStyleObjectUrl() {
        val cfg = S3Config("s3.example.com", "eu-west-1", "musica", "", "AK", "SK")
        val url = S3Client(cfg) { Instant.parse("2026-12-05T10:00:00Z") }.presignedGet("Album è/01 l'inizio.mp3")
        assertTrue(url, url.startsWith("https://s3.example.com/musica/Album%20%C3%A8/01%20l%27inizio.mp3?X-Amz-Algorithm="))
        assertTrue(url.contains("X-Amz-Credential=AK%2F20261205%2Feu-west-1%2Fs3%2Faws4_request"))
    }
}
