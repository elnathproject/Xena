package com.ciccarelli.xena

import com.ciccarelli.xena.data.LocalPaths
import com.ciccarelli.xena.data.MediaIds
import com.ciccarelli.xena.data.Where
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Identity of queued tracks and paths of the downloaded tracks. */
class PathsTest {
    @Test
    fun mediaIdsRoundTrip() {
        for (w in Where.values()) {
            val id = MediaIds.of(w, "Jazz/Miles: Live/01 - So What.flac")
            assertEquals(w to "Jazz/Miles: Live/01 - So What.flac", MediaIds.parse(id))
        }
        assertEquals("r:A/01.mp3", MediaIds.of(Where.REMOTE, "A/01.mp3"))
    }

    @Test
    fun oldOrUnknownIdsAreRejected() {
        assertNull(MediaIds.parse("A/01.mp3")) // ≤ 0.5: the bare key
        assertNull(MediaIds.parse("d:A/01.mp3"))
    }

    @Test
    fun downloadPaths() {
        assertEquals("Xena/musica/Jazz/01.mp3", LocalPaths.of("musica", "Jazz/01.mp3"))
        assertEquals("Xena/musica/Jazz", LocalPaths.of("musica", "Jazz/"))
        assertEquals("Xena/musica", LocalPaths.of("musica", ""))
        assertEquals("Xena/cloud.example.com/A/b.flac", LocalPaths.of("cloud.example.com", "A//b.flac"))
    }

    @Test
    fun downloadPathsStayInsideTheFolder() {
        assertEquals("Xena/musica/_/_/etc/x.mp3", LocalPaths.of("musica", "../../etc/x.mp3"))
        assertEquals("Xena/a_b/_/x.mp3", LocalPaths.of("a/b", "./x.mp3"))
    }

    @Test
    fun namesAsAndroidWritesThem() {
        assertEquals("AC_DC_ Live_", LocalPaths.segment("AC/DC: Live?"))
        assertEquals("a_b_c_d_e_f", LocalPaths.segment("a*b\"c<d>e|f"))
        assertEquals("tab_x", LocalPaths.segment("tab\tx"))
        assertEquals("Così è (1999)", LocalPaths.segment("Così è (1999)"))
    }
}
