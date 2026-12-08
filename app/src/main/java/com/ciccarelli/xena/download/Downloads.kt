/*
 * Xena: Android music player for S3 and WebDAV.
 * Copyright (C) 2026 Elnath Project. GPL-3.0-or-later: see the LICENSE file.
 */
package com.ciccarelli.xena.download

import android.content.Context
import android.net.Uri
import com.ciccarelli.xena.data.LocalPaths
import com.ciccarelli.xena.source.Folder
import com.ciccarelli.xena.source.PhoneSource
import java.util.Collections
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Tracks downloaded from the server: normal files in «<downloads folder>/Xena/<server>/<key>»,
 * visible to the other apps and kept if Xena is uninstalled. The downloads folder is chosen (or
 * confirmed) at the first download; until then it is the folder of the phone. The playback service
 * uses the local copy of a server track whenever there is one.
 */
object Downloads {
    /** The folder that holds «Xena/»: the one chosen for the downloads, or else the folder of the phone. */
    fun tree(context: Context): Uri? = Folder.DOWNLOADS.tree(context) ?: Folder.PHONE.tree(context)

    /** Its name, as Android shows it. */
    fun label(context: Context): String? = Folder.DOWNLOADS.label(context) ?: Folder.PHONE.label(context)

    /** True once the user has chosen or confirmed the downloads folder. */
    fun confirmed(context: Context) = Folder.DOWNLOADS.tree(context) != null

    /** The downloads folder, if Xena can write in it. */
    fun writable(context: Context): PhoneSource? =
        tree(context)?.takeIf { Folder.canWrite(context, it) }?.let { PhoneSource(context.applicationContext.contentResolver, it) }

    /** The downloads folder, to read it. */
    fun folder(context: Context): PhoneSource? =
        tree(context)?.let { PhoneSource(context.applicationContext.contentResolver, it) }

    /** Path inside the downloads folder of a server track («…/01.mp3») or folder («…/Album/»). */
    fun path(label: String, key: String): String =
        LocalPaths.of(label, key) + if (key.endsWith("/") || key.isEmpty()) "/" else ""

    /** Names (as written on the phone) of the tracks and folders of a server folder already downloaded. */
    fun names(context: Context, label: String, prefix: String): Set<String> =
        folder(context)?.names(path(label, prefix))?.filterNot { it.endsWith(LocalPaths.PART) }?.toSet() ?: emptySet()

    /** The local copy of a server track, or null. */
    fun local(context: Context, label: String, key: String): Uri? = folder(context)?.find(path(label, key))

    /** Server keys waiting to be downloaded or downloading now, for the «…» mark in the list. */
    val pending: MutableSet<String> = Collections.synchronizedSet(HashSet())

    /** Called (on any thread) when a download ends or a file is deleted. */
    val listeners = CopyOnWriteArrayList<() -> Unit>()

    fun changed() = listeners.forEach { it() }
}
