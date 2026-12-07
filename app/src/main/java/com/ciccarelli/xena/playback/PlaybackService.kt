/*
 * Xena: Android music player for S3 and WebDAV.
 * Copyright (C) 2026 Elnath Project. GPL-3.0-or-later: see the LICENSE file.
 */
package com.ciccarelli.xena.playback

import android.app.PendingIntent
import android.content.Context
import android.content.SharedPreferences
import android.content.Intent
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.ciccarelli.xena.data.ConfigStore
import com.ciccarelli.xena.eq.EqProcessor
import com.ciccarelli.xena.eq.EqStore
import com.ciccarelli.xena.ui.MainActivity
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import java.io.IOException

/**
 * Background playback with ExoPlayer and a MediaSession: Media3 provides the notification and the
 * lock screen controls (play/pause, next, previous).
 *
 * Queued tracks have an internal address «xena://obj?k=<key>»: the real address is created only
 * when ExoPlayer opens the file (ResolvingDataSource). For S3 it is a presigned URL, so the signature
 * is always fresh, even after hours of listening and on every seek; for WebDAV it is the file URL
 * with the Authorization header, which never ends up in the track URI.
 */
@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {
    private var session: MediaSession? = null
    private val eq = EqProcessor()
    private lateinit var eqStore: EqStore

    // Kept in a field: SharedPreferences holds its listeners only weakly.
    // Only the profile in use matters here: favorites and the index cache do not touch the sound.
    private val eqListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == null || key == EqStore.KEY_TEXT) eq.setEq(eqStore.current())
    }

    override fun onCreate() {
        super.onCreate()
        val http = DefaultHttpDataSource.Factory()
            .setUserAgent("Xena")
            .setConnectTimeoutMs(15_000)
            .setReadTimeoutMs(30_000)
        val resolving = ResolvingDataSource.Factory(http) { spec ->
            if (spec.uri.scheme == SCHEME) {
                val key = spec.uri.getQueryParameter("k") ?: throw IOException("Track without key")
                val cfg = ConfigStore(this).load() ?: throw IOException("No settings")
                val p = cfg.client().playable(key)
                spec.withUri(Uri.parse(p.url)).withAdditionalHeaders(p.headers)
            } else {
                spec
            }
        }
        eqStore = EqStore(this)
        eq.setEq(eqStore.current())
        eqStore.prefs.registerOnSharedPreferenceChangeListener(eqListener)
        // Headphone correction (AutoEq) as an audio processor of the default sink.
        val renderers = object : DefaultRenderersFactory(this) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean,
            ): AudioSink = DefaultAudioSink.Builder(context)
                .setEnableFloatOutput(enableFloatOutput)
                .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                .setAudioProcessors(arrayOf(eq))
                .build()
        }
        val player = ExoPlayer.Builder(this, renderers)
            .setMediaSourceFactory(DefaultMediaSourceFactory(resolving))
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(),
                true, // pause when another app takes the audio focus
            )
            .setHandleAudioBecomingNoisy(true) // pause when the headphones are unplugged
            .setWakeMode(C.WAKE_MODE_NETWORK) // keep playing with the screen off, Wi-Fi included
            .build()
        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                // Swiping away the paused notification (or the media control in the quick settings)
                // sends STOP: then the service closes too, so the session and its controls disappear.
                // An error also leaves the player idle, but then the service stays for a retry.
                if (state == Player.STATE_IDLE && player.playerError == null) stopSelf()
            }
        })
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
     * Tracks arrive from the UI with only the key as mediaId: the internal address is rebuilt here,
     * because Media3 does not guarantee to pass the URI from the controller to the session.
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

    /**
     * Removing Xena from the recent apps closes it completely, playback included, as Tidal does:
     * otherwise the notification and the media control would stay with nothing on screen to close.
     */
    override fun onTaskRemoved(rootIntent: Intent?) {
        session?.player?.run {
            stop()
            clearMediaItems()
        }
        stopSelf()
    }

    override fun onDestroy() {
        eqStore.prefs.unregisterOnSharedPreferenceChangeListener(eqListener)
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
