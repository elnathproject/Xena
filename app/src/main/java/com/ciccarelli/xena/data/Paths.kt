/*
 * Xena: Android music player for S3 and WebDAV.
 * Copyright (C) 2026 Elnath Project. GPL-3.0-or-later: see the LICENSE file.
 */
package com.ciccarelli.xena.data

/** Where the tracks of a view come from: the server, the tracks downloaded from it, a folder of the phone. */
enum class Where(val tag: String) {
    REMOTE("r"),
    DOWNLOADS("d"),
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

/** Paths of the downloaded tracks, relative to the downloads folder of the app. */
object LocalPaths {
    /** Suffix of a file still being downloaded. */
    const val PART = ".part"

    /**
     * «<server>/<key>»: one folder for each server (named after the bucket or the host), then the
     * same folders as on the server. Empty segments are dropped and «.» or «..» replaced, so a key
     * can never point outside the downloads folder.
     */
    fun of(label: String, key: String): String =
        (listOf(label.replace('/', '_')) + key.split('/'))
            .filter { it.isNotEmpty() }
            .joinToString("/") { if (it == "." || it == "..") "_" else it }
}
