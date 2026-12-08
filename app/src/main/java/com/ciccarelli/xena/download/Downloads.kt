/*
 * Xena: Android music player for S3 and WebDAV.
 * Copyright (C) 2026 Elnath Project. GPL-3.0-or-later: see the LICENSE file.
 */
package com.ciccarelli.xena.download

import android.content.Context
import android.net.Uri
import com.ciccarelli.xena.data.LocalPaths
import com.ciccarelli.xena.source.PhoneConfig
import com.ciccarelli.xena.source.PhoneSource
import java.util.Collections
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Tracks downloaded from the server: normal files in «<folder of the phone>/Xena/<server>/<key>»,
 * visible to the other apps and kept if Xena is uninstalled. The playback service uses the local
 * copy of a server track whenever there is one.
 */
object Downloads {
    /** The folder of the phone, if Xena can write in it. */
    fun phone(context: Context): PhoneSource? = PhoneConfig.load(context)?.takeIf { it.canWrite }?.source()

    /** Path inside the folder of the phone of a server track («…/01.mp3») or folder («…/Album/»). */
    fun path(label: String, key: String): String =
        LocalPaths.of(label, key) + if (key.endsWith("/") || key.isEmpty()) "/" else ""

    /** Names (as written on the phone) of the tracks and folders of a server folder already downloaded. */
    fun names(context: Context, label: String, prefix: String): Set<String> =
        PhoneConfig.load(context)?.source()?.names(path(label, prefix))
            ?.filterNot { it.endsWith(LocalPaths.PART) }?.toSet() ?: emptySet()

    /** The local copy of a server track, or null. */
    fun local(context: Context, label: String, key: String): Uri? =
        PhoneConfig.load(context)?.source()?.find(path(label, key))

    /** Server keys waiting to be downloaded or downloading now, for the «…» mark in the list. */
    val pending: MutableSet<String> = Collections.synchronizedSet(HashSet())

    /** Called (on any thread) when a download ends or a file is deleted. */
    val listeners = CopyOnWriteArrayList<() -> Unit>()

    fun changed() = listeners.forEach { it() }
}
