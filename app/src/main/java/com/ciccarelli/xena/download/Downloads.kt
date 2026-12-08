/*
 * Xena: Android music player for S3 and WebDAV.
 * Copyright (C) 2026 Elnath Project. GPL-3.0-or-later: see the LICENSE file.
 */
package com.ciccarelli.xena.download

import android.content.Context
import com.ciccarelli.xena.data.LocalPaths
import java.io.File
import java.util.Collections
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Tracks downloaded from the server, in the app's own storage («files/downloads/<server>/<key>»):
 * they play without network and are deleted with the app. The playback service uses the local copy
 * of a server track whenever there is one.
 */
object Downloads {
    fun root(context: Context) = File(context.applicationContext.filesDir, "downloads")

    /** Local file of a server track, or folder of a server prefix. */
    fun file(context: Context, label: String, key: String) = File(root(context), LocalPaths.of(label, key))

    /** Names of the tracks of a server folder that are already downloaded. */
    fun names(context: Context, label: String, prefix: String): Set<String> =
        file(context, label, prefix).list()?.filterNot { it.endsWith(LocalPaths.PART) }?.toSet() ?: emptySet()

    /** Deletes a file or a whole folder, then the folders left empty above it. */
    fun delete(context: Context, f: File) {
        val root = root(context)
        if (!f.canonicalPath.startsWith(root.canonicalPath + File.separator)) return
        f.deleteRecursively()
        var parent = f.parentFile
        while (parent != null && parent != root && parent.list()?.isEmpty() == true) {
            parent.delete()
            parent = parent.parentFile
        }
        changed()
    }

    /** Server keys waiting to be downloaded or downloading now, for the «…» mark in the list. */
    val pending: MutableSet<String> = Collections.synchronizedSet(HashSet())

    /** Called (on any thread) when a download ends or a file is deleted. */
    val listeners = CopyOnWriteArrayList<() -> Unit>()

    fun changed() = listeners.forEach { it() }
}
