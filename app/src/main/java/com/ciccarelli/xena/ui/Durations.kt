/*
 * Xena: Android music player for S3 and WebDAV.
 * Copyright (C) 2026 Elnath Project. GPL-3.0-or-later: see the LICENSE file.
 */
package com.ciccarelli.xena.ui

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.ciccarelli.xena.data.Library
import com.ciccarelli.xena.info.DurationStore
import com.ciccarelli.xena.info.TrackReader
import com.ciccarelli.xena.playback.TrackSource
import java.util.concurrent.Executors

/**
 * Durations of the tracks in the list. A listing does not have them: they are in the files, so each
 * is read from the beginning of its file the first time its row appears, one file at a time, and then
 * kept. Rows never scrolled to cost nothing. To be used from the main thread; [changed] is
 * called there when a duration arrives.
 */
class Durations(context: Context, private val changed: () -> Unit) {
    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private var store: DurationStore? = null
    private var mediaId: (Library.Track) -> String = { it.key }
    private val known = HashMap<Library.Track, Long>()
    private val wanted = LinkedHashSet<Library.Track>()
    private var reader: TrackReader? = null

    /** Another folder, or the same one read again: what was still to be read is dropped. */
    fun open(source: String?, mediaId: (Library.Track) -> String) {
        pause()
        known.clear()
        store = source?.let { DurationStore(app, it) }
        this.mediaId = mediaId
    }

    /** Microseconds, 0 if the file does not say it; null while it is not known yet. */
    fun of(t: Library.Track): Long? {
        known[t]?.let { return it }
        val s = store ?: return null
        s.get(t)?.let {
            known[t] = it
            return it
        }
        wanted += t
        next()
        return null
    }

    private fun next() {
        if (reader != null || io.isShutdown) return
        val s = store ?: return
        val t = wanted.firstOrNull() ?: return
        wanted -= t
        val r = TrackReader(app, TrackSource.uriFor(mediaId(t))).also { reader = it }
        io.execute {
            val result = runCatching { r.durationUs() }
            main.post {
                if (reader !== r) return@post // another folder meanwhile
                reader = null
                val e = result.exceptionOrNull()
                if (e != null && !isFormatProblem(e)) {
                    // the server or the connection: no more attempts until the folder is read again
                    wanted.clear()
                    store = null
                    return@post
                }
                val us = result.getOrDefault(0)
                known[t] = us
                s.put(t, us)
                changed()
                next()
            }
        }
    }

    private fun pause() {
        reader?.cancel()
        reader = null
        wanted.clear()
    }

    fun close() {
        pause()
        store = null
        io.shutdown()
    }
}
