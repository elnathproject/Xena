/*
 * Xena: Android music player for S3 and WebDAV.
 * Copyright (C) 2026 Elnath Project. GPL-3.0-or-later: see the LICENSE file.
 */
package com.ciccarelli.xena.ui

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.ParserException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import com.ciccarelli.xena.R
import com.ciccarelli.xena.info.UnsupportedTrack
import com.ciccarelli.xena.source.SourceException
import java.io.IOException
import java.util.Locale

/** One decimal, with a proper minus sign; never «−0.0». */
fun tenths(v: Double): String = when (v) {
    Double.NEGATIVE_INFINITY -> "−∞"
    else -> String.format(Locale.getDefault(), "%.1f", Math.round(v * 10) / 10.0 + 0.0).replace('-', '−')
}

/** True if the trouble is in the file or in the decoder: the other tracks can still be read. */
@OptIn(UnstableApi::class)
fun isFormatProblem(e: Throwable): Boolean {
    val causes = generateSequence(e) { it.cause }
    if (causes.any { it is SourceException || it is HttpDataSource.HttpDataSourceException }) return false
    return e !is IOException || causes.any { it is UnsupportedTrack || it is ParserException }
}

/** The source errors say what is wrong with the server; the rest is the connection or the format. */
@OptIn(UnstableApi::class)
fun Context.describeTrack(e: Throwable): String {
    val causes = generateSequence(e) { it.cause }
    causes.firstOrNull { it is SourceException }?.let { return describe(it) }
    return getString(
        when {
            causes.any { it is HttpDataSource.InvalidResponseCodeException } -> R.string.play_err_http
            isFormatProblem(e) -> R.string.play_err_format
            causes.any { it is HttpDataSource.HttpDataSourceException } -> R.string.play_err_network
            else -> R.string.info_unreadable
        },
    )
}

/** «3:07», or «1:02:45» past the hour, to the nearest second. */
fun clock(us: Long): String {
    val s = Math.round(us / 1e6)
    return if (s >= 3600) {
        String.format(Locale.ROOT, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60)
    } else {
        String.format(Locale.ROOT, "%d:%02d", s / 60, s % 60)
    }
}
