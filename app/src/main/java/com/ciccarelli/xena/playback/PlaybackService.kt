/*
 * Xena: lettore musicale Android per S3 e WebDAV.
 * Copyright (C) 2026 Alessandro Ciccarelli. GPL-3.0-or-later: vedi il file LICENSE.
 */
package com.ciccarelli.xena.playback

import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.ciccarelli.xena.data.ConfigStore
import com.ciccarelli.xena.ui.MainActivity
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import java.io.IOException

/**
 * Riproduzione in background con ExoPlayer e una MediaSession: notifica e schermata di blocco con
 * play/pausa, avanti e indietro vengono da Media3.
 *
 * I brani in coda hanno un indirizzo interno «xena://obj?k=<chiave>»: l'indirizzo vero viene
 * creato solo quando ExoPlayer apre il file (ResolvingDataSource). Per S3 è un URL firmato, così la
 * firma è sempre fresca anche dopo ore di ascolto e a ogni ricerca nel brano; per WebDAV è l'URL del
 * file con l'intestazione Authorization, che non finisce mai nell'URI del brano.
 */
@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {
    private var session: MediaSession? = null

    override fun onCreate() {
        super.onCreate()
        val http = DefaultHttpDataSource.Factory()
            .setUserAgent("Xena")
            .setConnectTimeoutMs(15_000)
            .setReadTimeoutMs(30_000)
        val resolving = ResolvingDataSource.Factory(http) { spec ->
            if (spec.uri.scheme == SCHEME) {
                val key = spec.uri.getQueryParameter("k") ?: throw IOException("Brano senza chiave.")
                val cfg = ConfigStore(this).load() ?: throw IOException("Impostazioni mancanti.")
                val p = cfg.client().playable(key)
                spec.withUri(Uri.parse(p.url)).withAdditionalHeaders(p.headers)
            } else {
                spec
            }
        }
        val player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(resolving))
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(),
                true, // pausa se un'altra app prende l'audio
            )
            .setHandleAudioBecomingNoisy(true) // pausa se si staccano le cuffie
            .setWakeMode(C.WAKE_MODE_NETWORK) // continua a schermo spento, Wi-Fi compreso
            .build()
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        session = MediaSession.Builder(this, player)
            .setSessionActivity(open)
            .setCallback(Callback())
            .build()
    }

    /**
     * I brani arrivano dall'interfaccia con la sola chiave come mediaId: l'indirizzo interno
     * viene ricostruito qui, perché Media3 non garantisce di passare l'URI tra controller e sessione.
     */
    private class Callback : MediaSession.Callback {
        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
        ): ListenableFuture<MutableList<MediaItem>> =
            Futures.immediateFuture(mediaItems.map { it.buildUpon().setUri(uriFor(it.mediaId)).build() }.toMutableList())
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo) = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        val p = session?.player
        if (p == null || !p.playWhenReady || p.mediaItemCount == 0) stopSelf()
    }

    override fun onDestroy() {
        session?.run {
            player.release()
            release()
        }
        session = null
        super.onDestroy()
    }

    companion object {
        const val SCHEME = "xena"

        fun uriFor(key: String): Uri =
            Uri.Builder().scheme(SCHEME).authority("obj").appendQueryParameter("k", key).build()
    }
}
