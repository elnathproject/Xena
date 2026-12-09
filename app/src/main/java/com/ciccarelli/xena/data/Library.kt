/*
 * Xena: Android music player for S3 and WebDAV.
 * Copyright (C) 2026 Elnath Project. GPL-3.0-or-later: see the LICENSE file.
 */
package com.ciccarelli.xena.data

import com.ciccarelli.xena.source.Listing
import java.text.Normalizer

/**
 * «Natural» order: «2 - …» before «10 - …», ignoring case and accents
 * («è» compares as «e»).
 */
object NaturalOrder : Comparator<String> {
    private fun fold(c: Char): Char =
        Normalizer.normalize(c.toString(), Normalizer.Form.NFD)[0].lowercaseChar()

    private fun isDigit(c: Char) = c in '0'..'9'

    override fun compare(a: String, b: String): Int {
        var i = 0
        var j = 0
        while (i < a.length && j < b.length) {
            if (isDigit(a[i]) && isDigit(b[j])) {
                var ei = i
                while (ei < a.length && isDigit(a[ei])) ei++
                var ej = j
                while (ej < b.length && isDigit(b[ej])) ej++
                val na = a.substring(i, ei).trimStart('0')
                val nb = b.substring(j, ej).trimStart('0')
                if (na.length != nb.length) return na.length - nb.length
                val c = na.compareTo(nb)
                if (c != 0) return c
                i = ei
                j = ej
            } else {
                val c = fold(a[i]).compareTo(fold(b[j]))
                if (c != 0) return c
                i++
                j++
            }
        }
        val rest = (a.length - i) - (b.length - j)
        return if (rest != 0) rest else a.compareTo(b)
    }
}

/** Content of a folder of the source, already filtered and sorted. */
object Library {
    val AUDIO_EXTENSIONS = setOf("mp3", "flac", "m4a", "aac", "ogg", "opus", "wav", "aif", "aiff", "aifc", "wv")

    data class Folder(val prefix: String, val name: String)
    data class Track(val key: String, val name: String, val size: Long, val modified: String = "")
    data class Content(val folders: List<Folder>, val tracks: List<Track>, val otherFiles: Int)

    /** Hidden files and folders, including the «._*» files macOS writes on external drives. */
    fun isHidden(name: String) = name.startsWith(".")

    fun isAudio(name: String) = name.substringAfterLast('.', "").lowercase() in AUDIO_EXTENSIONS

    /** Title to show: the file name without its extension. */
    fun title(fileName: String) = fileName.substringBeforeLast('.', fileName)

    fun content(prefix: String, listing: Listing): Content {
        val folders = listing.folders
            .map { Folder(it, it.removePrefix(prefix).trimEnd('/')) }
            .filter { it.name.isNotEmpty() && !isHidden(it.name) }
            .sortedWith(compareBy(NaturalOrder) { it.name })
        var other = 0
        val tracks = mutableListOf<Track>()
        for (f in listing.files) {
            val name = f.key.removePrefix(prefix)
            if (name.isEmpty() || name.contains('/') || isHidden(name)) continue // folder placeholder
            if (isAudio(name)) tracks += Track(f.key, name, f.size, f.modified) else other++
        }
        return Content(folders, tracks.sortedWith(compareBy(NaturalOrder) { it.name }), other)
    }

    /** Text for searching: lower case, without accents («Café» → «cafe»). */
    fun fold(text: String): String =
        Normalizer.normalize(text, Normalizer.Form.NFD).replace(MARKS, "").lowercase()

    private val MARKS = Regex("\\p{Mn}+")

    /** True if every word of [query] appears in [name], ignoring case and accents. */
    fun matches(name: String, query: String): Boolean {
        val words = fold(query).split(' ').filter { it.isNotBlank() }
        if (words.isEmpty()) return true
        val n = fold(name)
        return words.all { n.contains(it) }
    }

    /** Folders and tracks of [content] whose names match [query]; the counts of other files stay. */
    fun filter(content: Content, query: String): Content =
        if (query.isBlank()) content else Content(
            content.folders.filter { matches(it.name, query) },
            content.tracks.filter { matches(title(it.name), query) },
            content.otherFiles,
        )

    /** Name of the last folder of a prefix («A/B/» → «B»), or «» for the root. */
    fun folderName(prefix: String) = prefix.trimEnd('/').substringAfterLast('/')

    /** Prefix of the parent folder («A/B/» → «A/», «A/» → «»). */
    fun parent(prefix: String): String {
        val p = prefix.trimEnd('/')
        val cut = p.lastIndexOf('/')
        return if (cut < 0) "" else p.substring(0, cut + 1)
    }
}
