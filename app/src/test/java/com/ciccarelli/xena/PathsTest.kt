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
        assertNull(MediaIds.parse("x:A/01.mp3"))
    }

    @Test
    fun downloadPaths() {
        assertEquals("musica/Jazz/01.mp3", LocalPaths.of("musica", "Jazz/01.mp3"))
        assertEquals("musica/Jazz", LocalPaths.of("musica", "Jazz/"))
        assertEquals("musica", LocalPaths.of("musica", ""))
        assertEquals("cloud.example.com/A/b.flac", LocalPaths.of("cloud.example.com", "A//b.flac"))
    }

    @Test
    fun downloadPathsStayInsideTheFolder() {
        assertEquals("musica/_/_/etc/x.mp3", LocalPaths.of("musica", "../../etc/x.mp3"))
        assertEquals("a_b/_/x.mp3", LocalPaths.of("a/b", "./x.mp3"))
        assertEquals("_/x.mp3", LocalPaths.of("..", "x.mp3"))
    }
}
