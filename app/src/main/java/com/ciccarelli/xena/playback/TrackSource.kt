/*
 * Xena: Android music player for S3 and WebDAV.
 * Copyright (C) 2026 Elnath Project. GPL-3.0-or-later: see the LICENSE file.
 */
package com.ciccarelli.xena.playback

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.ExtractorsFactory
import com.ciccarelli.xena.data.ConfigStore
import com.ciccarelli.xena.data.MediaIds
import com.ciccarelli.xena.data.Where
import com.ciccarelli.xena.download.Downloads
import com.ciccarelli.xena.formats.AiffExtractor
import com.ciccarelli.xena.formats.WavPackExtractor
import com.ciccarelli.xena.net.Net
import com.ciccarelli.xena.net.PinnedTrust
import com.ciccarelli.xena.source.PhoneConfig
import com.ciccarelli.xena.source.Playable
import java.io.IOException
import okhttp3.Call

/**
 * How Xena opens a track, for playback and for the track info alike: from the internal address
 * ([uriFor]) to the bytes of the file, wherever it is, with the trust rule of its server.
 */
@OptIn(UnstableApi::class)
class TrackSource(private val context: Context) {
    /**
     * The trust rule of the server of the last track resolved (personal certificate, if switched on):
     * set by [playable] just before the address is opened, on the same loading thread.
     */
    @Volatile private var trust: PinnedTrust = PinnedTrust.OFF

    val data: DataSource.Factory = run {
        // OkHttp, with the client of the app: timeouts of 15 and 30 s, no redirects between https
        // and http; with a personal certificate the client applies its rule (net/PinnedTrust.kt).
        val http = OkHttpDataSource.Factory(Call.Factory { request -> Net.client(trust).newCall(request) })
            .setUserAgent("Xena")
        ResolvingDataSource.Factory(DefaultDataSource.Factory(context, http)) { spec ->
            if (spec.uri.scheme == SCHEME) {
                val id = spec.uri.getQueryParameter("id") ?: throw IOException("Track without id")
                val (where, key) = MediaIds.parse(id) ?: throw IOException("Unknown track")
                val p = playable(where, key)
                spec.withUri(Uri.parse(p.url)).let { if (p.headers.isEmpty()) it else it.withAdditionalHeaders(p.headers) }
            } else {
                spec
            }
        }
    }

    /** AIFF and WavPack first (they recognise their files at once), then those of ExoPlayer. */
    val extractors = ExtractorsFactory {
        arrayOf(AiffExtractor(), WavPackExtractor(), *DefaultExtractorsFactory().createExtractors())
    }

    /** Real address of a track; called on the loading thread. */
    private fun playable(where: Where, key: String): Playable = when (where) {
        Where.REMOTE -> {
            val cfg = ConfigStore(context).load() ?: throw IOException("No settings")
            Downloads.local(context, cfg.label, key)?.let { Playable(it.toString()) }
                ?: cfg.client().playable(key).also { trust = PinnedTrust.of(cfg) }
        }
        Where.PHONE -> (PhoneConfig.load(context) ?: throw IOException("No phone folder")).client().playable(key)
    }

    companion object {
        private const val SCHEME = "xena"

        /** [id]: the mediaId of the track, from [MediaIds]. */
        fun uriFor(id: String): Uri =
            Uri.Builder().scheme(SCHEME).authority("track").appendQueryParameter("id", id).build()
    }
}
