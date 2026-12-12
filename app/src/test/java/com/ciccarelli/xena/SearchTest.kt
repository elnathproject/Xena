package com.ciccarelli.xena

import com.ciccarelli.xena.data.Library
import com.ciccarelli.xena.data.SearchIndex
import com.ciccarelli.xena.source.Listing
import com.ciccarelli.xena.source.MusicSource
import com.ciccarelli.xena.source.Playable
import com.ciccarelli.xena.source.Problem
import com.ciccarelli.xena.source.RemoteFile
import com.ciccarelli.xena.source.SourceException
import com.ciccarelli.xena.source.walkFolders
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

    private fun file(key: String) = RemoteFile(key, 1)

    @Test
    fun indexFindsAtAnyDepthAndTakesFoldersFromKeys() {
        // as S3 lists them: only files, the folders come from their keys
        val index = SearchIndex("Music/")
        index.add(
            Listing(
                emptyList(),
                listOf(
                    file("Music/Elm Quartet/Night Studies/03 - Glass Garden.flac"),
                    file("Music/Elm Quartet/Night Studies/cover.jpg"),
                    file("Music/Glass Harp/01 - Opening.mp3"),
                    file("Music/.trash/Glass Old.mp3"),
                    file("Music/Live/._03 - Glass Garden.flac"),
                    file("Other/Glass.mp3"),
                    file("Music/Empty Glass/"),
                ),
            ),
        )
        val found = index.search("glass")
        assertEquals(listOf("Music/Empty Glass/", "Music/Glass Harp/"), found.folders.map { it.prefix })
        assertEquals(listOf("Music/Elm Quartet/Night Studies/03 - Glass Garden.flac"), found.tracks.map { it.key })
        assertEquals(listOf("Night Studies"), index.search("night").folders.map { it.name })
        // only inside the folder on screen
        assertTrue(index.search("glass", "Music/Glass Harp/").tracks.isEmpty())
        assertEquals(listOf("01 - Opening.mp3"), index.search("opening", "Music/Glass Harp/").tracks.map { it.name })
        assertEquals(2, index.trackCount)
        assertTrue(index.search("  ").tracks.isEmpty())
    }

    @Test
    fun indexSaysWhenThereIsMore() {
        val index = SearchIndex("")
        index.add(Listing(emptyList(), (1..30).map { file("A/$it - Song.mp3") }))
        val found = index.search("song", limit = 10)
        assertEquals(10, found.tracks.size)
        assertTrue(found.more)
        // natural order of the paths: 2 before 10
        assertEquals("A/2 - Song.mp3", found.tracks[1].key)
        assertFalse(index.search("song", limit = 30).more)
    }

    /** A server with folders, one of which cannot be read, listed one folder at a time. */
    private class FakeTree(private val tree: Map<String, List<String>>, private val broken: Set<String> = emptySet()) : MusicSource {
        override fun list(prefix: String): Listing {
            if (prefix in broken) throw SourceException(Problem.DAV_FORBIDDEN)
            val items = tree[prefix] ?: throw SourceException(Problem.DAV_NOT_FOUND)
            return Listing(items.filter { it.endsWith("/") }, items.filterNot { it.endsWith("/") }.map { RemoteFile(it, 1) })
        }

        override fun playable(key: String) = Playable("")
    }

    @Test
    fun walkVisitsEveryFolderAndSkipsWhatCannotBeRead() {
        val source = FakeTree(
            mapOf(
                "" to listOf("A/", "B/", ".hidden/", "top.mp3"),
                "A/" to listOf("A/A1/", "A/a.mp3"),
                "A/A1/" to listOf("A/A1/deep.flac"),
                "B/" to listOf("B/b.mp3"),
                ".hidden/" to listOf(".hidden/x.mp3"),
            ),
            broken = setOf("B/"),
        )
        for (threads in listOf(1, 4)) {
            val index = SearchIndex("")
            val walked = walkFolders(source, "", threads, { false }) { index.add(it) }
            assertEquals(1, walked.unreadable)
            assertFalse(walked.cut)
            assertEquals(listOf("A/A1/deep.flac"), index.search("deep").tracks.map { it.key })
            assertTrue(index.search("x").tracks.isEmpty()) // inside a hidden folder
            assertEquals(3, index.trackCount)
            assertEquals(listOf("A/A1/"), index.search("a1").folders.map { it.prefix })
        }
        // the folder where the walk starts: its error is the walk's error
        val error = runCatching { walkFolders(FakeTree(emptyMap(), setOf("")), "", 2, { false }) {} }.exceptionOrNull()
        assertEquals(Problem.DAV_FORBIDDEN, (error as SourceException).problem)
        // stopped: nothing more is read
        var pieces = 0
        assertTrue(walkFolders(source, "", 1, { true }) { pieces++ }.cut)
        assertEquals(0, pieces)
    }
}
