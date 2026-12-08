package com.ciccarelli.xena

import com.ciccarelli.xena.data.Library
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchTest {
    @Test
    fun caseAndAccentsAreIgnored() {
        assertTrue(Library.matches("03 - Café Société", "societe"))
        assertTrue(Library.matches("Perché no", "PERCHE"))
        assertTrue(Library.matches("perche", "perché"))
        assertFalse(Library.matches("Lantern", "glass"))
    }

    @Test
    fun everyWordMustAppearInAnyOrder() {
        assertTrue(Library.matches("Miles Davis - Kind of Blue", "blue miles"))
        assertFalse(Library.matches("Miles Davis - Kind of Blue", "blue coltrane"))
        assertTrue(Library.matches("anything", "   "))
    }

    @Test
    fun filterKeepsFoldersAndTracksThatMatch() {
        val content = Library.Content(
            listOf(Library.Folder("A/Glass/", "Glass"), Library.Folder("A/Wood/", "Wood")),
            listOf(Library.Track("A/01 - Glass Garden.mp3", "01 - Glass Garden.mp3", 1), Library.Track("A/02 - Lantern.mp3", "02 - Lantern.mp3", 1)),
            3,
        )
        val f = Library.filter(content, "glass")
        assertEquals(listOf("Glass"), f.folders.map { it.name })
        assertEquals(listOf("01 - Glass Garden.mp3"), f.tracks.map { it.name })
        assertEquals(3, f.otherFiles)
        // the extension is not searched: «mp3» does not match every track
        assertTrue(Library.filter(content, "mp3").tracks.isEmpty())
        assertEquals(content, Library.filter(content, ""))
    }
}
