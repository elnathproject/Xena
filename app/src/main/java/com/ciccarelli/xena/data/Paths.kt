/*
 * Xena: Android music player for S3 and WebDAV.
 * Copyright (C) 2026 Elnath Project. GPL-3.0-or-later: see the LICENSE file.
 */
package com.ciccarelli.xena.data

/** Where the tracks of a view come from: the server, or a folder of the phone. */
enum class Where(val tag: String) {
    REMOTE("r"),
    PHONE("p"),
}

/**
 * Identity of a queued track: where it comes from and its key («r:A/B/01.mp3»). The playback
 * service rebuilds the address from it, and the list highlights the track that is playing.
 */
object MediaIds {
    fun of(where: Where, key: String) = "${where.tag}:$key"

    fun parse(id: String): Pair<Where, String>? {
        val tag = id.substringBefore(':', "")
        val where = Where.values().firstOrNull { it.tag == tag } ?: return null
        return where to id.substring(tag.length + 1)
    }
}

/** Paths of the downloaded tracks, inside the folder of the phone. */
object LocalPaths {
    /** Folder of the downloads, inside the folder of the phone chosen in Xena. */
    const val FOLDER = "Xena"

    /** Suffix of a file still being downloaded. */
    const val PART = ".part"

    /** Characters Android's storage replaces in file names (FAT rules). */
    private const val INVALID = "\"*:<>?\\|/"

    /**
     * A file or folder name as it is written on the phone: the characters the storage does not
     * accept become «_», as Android itself would do, and «.» or «..» become «_».
     */
    fun segment(name: String): String {
        if (name == "." || name == "..") return "_"
        val out = StringBuilder(name.length)
        for (c in name) out.append(if (c < ' ' || c == '\u007f' || c in INVALID) '_' else c)
        return out.toString()
    }

    /**
     * «Xena/<server>/<key>»: one folder for each server (named after the bucket or the host), then
     * the same folders as on the server. Empty segments are dropped, so a key can never point
     * outside the downloads folder.
     */
    fun of(label: String, key: String): String =
        (listOf(FOLDER, label) + key.split('/'))
            .filter { it.isNotEmpty() }
            .joinToString("/") { segment(it) }
}
