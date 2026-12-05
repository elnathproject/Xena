package com.ciccarelli.xena

import com.ciccarelli.xena.data.Library
import com.ciccarelli.xena.source.SourceException
import com.ciccarelli.xena.webdav.WebDavClient
import com.ciccarelli.xena.webdav.WebDavConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WebDavTest {
    private val cfg = WebDavConfig("https://cloud.example.com/remote.php/dav/files/ascolto", "ascolto", "segretissima", "")

    /** Risposta nello stile di Nextcloud: prefisso «d:», href come percorsi assoluti codificati. */
    private val nextcloud = """<?xml version="1.0"?>
<d:multistatus xmlns:d="DAV:" xmlns:s="http://sabredav.org/ns" xmlns:oc="http://owncloud.org/ns">
 <d:response><d:href>/remote.php/dav/files/ascolto/Jazz%20%26%20Blues/</d:href>
  <d:propstat><d:prop><d:resourcetype><d:collection/></d:resourcetype></d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat>
  <d:propstat><d:prop><d:getcontentlength/></d:prop><d:status>HTTP/1.1 404 Not Found</d:status></d:propstat></d:response>
 <d:response><d:href>/remote.php/dav/files/ascolto/Jazz%20%26%20Blues/Miles%20Davis/</d:href>
  <d:propstat><d:prop><d:resourcetype><d:collection/></d:resourcetype></d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>
 <d:response><d:href>/remote.php/dav/files/ascolto/Jazz%20%26%20Blues/10%20-%20l%27ultimo%20%C3%A8.flac</d:href>
  <d:propstat><d:prop><d:resourcetype/><d:getcontentlength>12345</d:getcontentlength></d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>
 <d:response><d:href>/remote.php/dav/files/ascolto/Jazz%20%26%20Blues/2%20-%20secondo%2Bpiù.mp3</d:href>
  <d:propstat><d:prop><d:resourcetype/><d:getcontentlength>99</d:getcontentlength></d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>
 <d:response><d:href>/remote.php/dav/files/ascolto/Jazz%20%26%20Blues/cover.jpg</d:href>
  <d:propstat><d:prop><d:resourcetype/><d:getcontentlength>5</d:getcontentlength></d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>
 <d:response><d:href>/remote.php/dav/files/ascolto/Jazz%20%26%20Blues/._2%20-%20secondo.mp3</d:href>
  <d:propstat><d:prop><d:resourcetype/><d:getcontentlength>4096</d:getcontentlength></d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>
</d:multistatus>""".toByteArray()

    @Test
    fun parsesNextcloudResponse() {
        val l = WebDavClient.parseMultistatus(nextcloud, "/remote.php/dav/files/ascolto/Jazz%20%26%20Blues/", "Jazz & Blues/")
        assertEquals(listOf("Jazz & Blues/Miles Davis/"), l.folders)
        assertEquals(
            listOf("Jazz & Blues/10 - l'ultimo è.flac", "Jazz & Blues/2 - secondo+più.mp3", "Jazz & Blues/cover.jpg", "Jazz & Blues/._2 - secondo.mp3"),
            l.files.map { it.key },
        )
        assertEquals(12345L, l.files[0].size)
        val c = Library.content("Jazz & Blues/", l)
        assertEquals(listOf("2 - secondo+più.mp3", "10 - l'ultimo è.flac"), c.tracks.map { it.name })
        assertEquals(1, c.otherFiles)
    }

    /** Stile Apache mod_dav / NAS: prefisso «D:», href come URL completi, radice del server. */
    @Test
    fun parsesFullUrlHrefsAtRoot() {
        val xml = """<?xml version="1.0" encoding="utf-8"?>
<D:multistatus xmlns:D="DAV:">
<D:response><D:href>https://nas.example.com/musica/</D:href><D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop><D:status>HTTP/1.1 200 OK</D:status></D:propstat></D:response>
<D:response><D:href>https://nas.example.com/musica/Rock/</D:href><D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop><D:status>HTTP/1.1 200 OK</D:status></D:propstat></D:response>
<D:response><D:href>https://nas.example.com/musica/01%20intro.mp3</D:href><D:propstat><D:prop><D:resourcetype/><D:getcontentlength>7</D:getcontentlength></D:prop><D:status>HTTP/1.1 200 OK</D:status></D:propstat></D:response>
</D:multistatus>""".toByteArray()
        val l = WebDavClient.parseMultistatus(xml, "/musica/", "")
        assertEquals(listOf("Rock/"), l.folders)
        assertEquals(listOf("01 intro.mp3"), l.files.map { it.key })
    }

    /** Stile rclone serve webdav: nessun prefisso, href relativi o con caratteri non codificati. */
    @Test
    fun parsesDefaultNamespaceAndRelativeHrefs() {
        val xml = """<?xml version="1.0" encoding="UTF-8"?>
<multistatus xmlns="DAV:">
<response><href>/Album%20è/</href><propstat><prop><resourcetype><collection/></resourcetype></prop><status>HTTP/1.1 200 OK</status></propstat></response>
<response><href>01 àccènti.ogg</href><propstat><prop><resourcetype></resourcetype><getcontentlength>3</getcontentlength></prop><status>HTTP/1.1 200 OK</status></propstat></response>
<response><href>/Album%20%C3%A8/CD%202/</href><propstat><prop><resourcetype><collection/></resourcetype></prop><status>HTTP/1.1 200 OK</status></propstat></response>
</multistatus>""".toByteArray()
        val l = WebDavClient.parseMultistatus(xml, "/Album%20%C3%A8/", "Album è/")
        assertEquals(listOf("Album è/CD 2/"), l.folders)
        assertEquals(listOf("Album è/01 àccènti.ogg"), l.files.map { it.key })
    }

    @Test(expected = SourceException::class)
    fun htmlPageIsNotWebDav() {
        WebDavClient.parseMultistatus("<html><body>login</body></html>".toByteArray(), "/", "")
    }

    @Test
    fun percentDecodeKeepsPlusAndEmoji() {
        assertEquals("a+b è 🎵", WebDavClient.percentDecode("a+b%20%C3%A8 🎵"))
        assertEquals("100%", WebDavClient.percentDecode("100%"))
    }

    @Test
    fun urlsAreEncodedSegmentBySegment() {
        assertEquals("https://cloud.example.com/remote.php/dav/files/ascolto/", cfg.baseUrl)
        assertEquals(
            "https://cloud.example.com/remote.php/dav/files/ascolto/Album%20%C3%A8/01%20l%27inizio%20%23%201.mp3",
            WebDavClient(cfg).urlFor("Album è/01 l'inizio # 1.mp3"),
        )
        assertEquals("https://nas.example.com/", WebDavConfig("nas.example.com", "", "", "").baseUrl)
    }

    @Test
    fun playableCarriesBasicAuthInHeaderNotUrl() {
        val p = WebDavClient(cfg).playable("a.mp3")
        assertFalse(p.url.contains("segretissima") || p.url.contains("ascolto@"))
        assertTrue(p.headers["Authorization"]!!.startsWith("Basic "))
        assertFalse(p.toString().contains("Basic"))
    }

    @Test(expected = SourceException::class)
    fun plainHttpIsRefused() {
        WebDavClient(WebDavConfig("http://nas.example.com/", "u", "p", "")).playable("a.mp3")
    }

    @Test
    fun configHidesPasswordAndHasLabel() {
        assertFalse(cfg.toString().contains("segretissima"))
        assertEquals("cloud.example.com", cfg.label)
        assertEquals("Musica/", WebDavConfig("https://x.example/", "", "", "/Musica/").root)
    }
}
