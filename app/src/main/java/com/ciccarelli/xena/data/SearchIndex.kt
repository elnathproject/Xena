/*
 * Xena: Android music player for S3 and WebDAV.
 * Copyright (C) 2026 Elnath Project. GPL-3.0-or-later: see the LICENSE file.
 */
package com.ciccarelli.xena.data

import com.ciccarelli.xena.source.Listing

/**
 * The folders and tracks below [root] at any depth, gathered while a source is walked, to search them
 * by name. Folders are also taken from the keys of the files, as S3 lists only files. Names are kept
 * already folded (lower case, without accents), so a search over many thousands takes little time.
 * Hidden files and folders, and those inside hidden folders, are left out as in the list on screen.
 * [add] and [search] may be called from different threads.
 */
class SearchIndex(val root: String) {
    private class Entry(val folded: String, val sortKey: String)

    private val folders = HashMap<String, Entry>()
    private val tracks = HashMap<String, Pair<Library.Track, Entry>>()

    /** The walk is over: what is here is all there is (or all that could be read). */
    @Volatile var complete = false

    /** Folders that could not be read, and whether the walk was cut short. */
    @Volatile var unreadable = 0

    @Volatile var cut = false

    /** Why the folder where the walk started could not be read; then nothing was found. */
    @Volatile var failure: Exception? = null

    @get:Synchronized val trackCount get() = tracks.size

    @Synchronized
    fun add(listing: Listing) {
        for (f in listing.folders) addFolder(f)
        for (f in listing.files) {
            if (!f.key.startsWith(root) || f.key.endsWith("/")) {
                if (f.key.endsWith("/")) addFolder(f.key) // the empty object S3 consoles make for a folder
                continue
            }
            val rest = f.key.removePrefix(root)
            if (rest.split('/').any { it.isEmpty() || Library.isHidden(it) }) continue
            addFolder(Library.parent(f.key))
            val name = rest.substringAfterLast('/')
            if (Library.isAudio(name) && f.key !in tracks) {
                tracks[f.key] = Library.Track(f.key, name, f.size, f.modified) to Entry(Library.fold(Library.title(name)), f.key)
            }
        }
    }

    /** [prefix] and the folders between it and [root]. */
    private fun addFolder(prefix: String) {
        var p = prefix
        while (p.length > root.length && p.startsWith(root) && p !in folders) {
            val rest = p.removePrefix(root).trimEnd('/')
            if (rest.split('/').any { it.isEmpty() || Library.isHidden(it) }) return
            folders[p] = Entry(Library.fold(Library.folderName(p)), p)
            p = Library.parent(p)
        }
    }

    /** What a search found: at most [limit] folders and tracks, and whether there were more. */
    data class Found(val folders: List<Library.Folder>, val tracks: List<Library.Track>, val more: Boolean)

    /**
     * Folders and tracks inside [under] (which must be [root] or inside it) whose name contains every
     * word of [query]; tracks by their title, folders by their own name. In the order of their paths.
     */
    @Synchronized
    fun search(query: String, under: String = root, limit: Int = 500): Found {
        val words = Library.fold(query).split(' ').filter { it.isNotBlank() }
        if (words.isEmpty()) return Found(emptyList(), emptyList(), false)
        fun hit(e: Entry) = words.all { e.folded.contains(it) }
        val fs = folders.filter { (p, e) -> p.length > under.length && p.startsWith(under) && hit(e) }.keys
            .sortedWith(NaturalOrder)
        val ts = tracks.values.filter { (t, e) -> t.key.startsWith(under) && hit(e) }
            .sortedWith(compareBy(NaturalOrder) { it.second.sortKey })
        val more = fs.size + ts.size > limit
        val keepFolders = fs.take(limit)
        return Found(
            keepFolders.map { Library.Folder(it, Library.folderName(it)) },
            ts.take(limit - keepFolders.size).map { it.first },
            more,
        )
    }
}
