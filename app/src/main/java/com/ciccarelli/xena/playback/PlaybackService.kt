/*
 * Xena: Android music player for S3 and WebDAV.
 * Copyright (C) 2026 Elnath Project. GPL-3.0-or-later: see the LICENSE file.
 */
package com.ciccarelli.xena.playback

import android.app.PendingIntent
import android.content.Context
import android.content.SharedPreferences
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.media.AudioFormat
import android.media.MediaFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Format
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.Timeline
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.MediaCodecAudioRenderer
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.util.EventLogger
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.ciccarelli.xena.eq.EqChain
import com.ciccarelli.xena.eq.EqProcessor
import com.ciccarelli.xena.eq.EqStore
import com.ciccarelli.xena.ui.MainActivity
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * Background playback with ExoPlayer and a MediaSession: Media3 provides the notification and the
 * lock screen controls (play/pause, next, previous).
 *
 * Queued tracks have an internal address «xena://track?id=<r|p>:<key>»: the real address is
 * created only when ExoPlayer opens the file (TrackSource). For S3 it is a presigned URL, so
 * the signature is always fresh, even after hours of listening and on every seek; for WebDAV it is
 * the file URL with the Authorization header, which never ends up in the track URI. A server track
 * that has been downloaded plays from the local copy, without network; the tracks of the phone
 * folder are local documents («content://»).
 *
 * Besides the formats of ExoPlayer, AIFF and WavPack are read by extractors of Xena (formats/).
 * Repeat, shuffle, the queue, the track and the position are kept across restarts: Xena starts
 * paused on the last track that was playing.
 *
 * Gapless: ExoPlayer starts loading the next track as soon as the current one is loaded to the end,
 * and trims the encoder delay and padding that MP3 (LAME header), AAC (iTunSMPB, edit lists), Ogg
 * and Opus declare. The buffer here is larger than ExoPlayer's default (up to two minutes, 32 MB),
 * so over a slow or unsteady connection the next track is already on the phone when it starts,
 * also for uncompressed hi-res files.
 *
 * Quality: the lossless files (FLAC, ALAC, WAV, AIFF, WavPack) are decoded and corrected in floating
 * point and reach the output as floating point, at their full bit depth (SoundTap.Sink); MP3, AAC,
 * Ogg and Opus are decoded in 16 bits, the path where Media3 trims their encoder delay and padding.
 */
@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {
    private var session: MediaSession? = null
    private val eq = EqProcessor() // the 16-bit path
    private val lossless = EqChain() // the floating point path of the lossless files
    private lateinit var eqStore: EqStore

    // Kept in a field: SharedPreferences holds its listeners only weakly.
    // Only the profile in use matters here: favorites and the index cache do not touch the sound.
    private val eqListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == null || key == EqStore.KEY_TEXT) useEq()
    }

    private fun useEq() {
        val current = eqStore.current()
        eq.setEq(current)
        lossless.eq = current
    }

    override fun onCreate() {
        super.onCreate()
        val source = TrackSource(this)
        eqStore = EqStore(this)
        useEq()
        eqStore.prefs.registerOnSharedPreferenceChangeListener(eqListener)
        val debug = applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
        // Headphone correction (AutoEq): on the 16-bit path as an audio processor of the default
        // sink, on the floating point path in SoundTap.Sink. In debug builds the gap probe of the
        // gapless test after it, on both paths.
        val probe = if (debug) GapProbe() else null
        val processors = if (probe != null) arrayOf(eq, probe) else arrayOf(eq)
        val renderers = object : DefaultRenderersFactory(this) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean,
            ): AudioSink = SoundTap.Sink( // the spectrum reads the sound before the correction
                DefaultAudioSink.Builder(context)
                    .setEnableFloatOutput(true) // the lossless files, see SoundTap.Sink
                    .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                    .setAudioProcessors(processors)
                    .build(),
                lossless,
                probe,
            )

            override fun buildAudioRenderers(
                context: Context,
                extensionRendererMode: Int,
                mediaCodecSelector: MediaCodecSelector,
                enableDecoderFallback: Boolean,
                audioSink: AudioSink,
                eventHandler: Handler,
                eventListener: AudioRendererEventListener,
                out: ArrayList<Renderer>,
            ) {
                out.add(Decoders(context, mediaCodecSelector, enableDecoderFallback, eventHandler, eventListener, audioSink))
            }
        }
        val player = ExoPlayer.Builder(this, renderers)
            .setMediaSourceFactory(DefaultMediaSourceFactory(source.data, source.extractors))
            .setLoadControl(
                DefaultLoadControl.Builder()
                    .setBufferDurationsMs(50_000, 120_000, 2_500, 5_000)
                    .setTargetBufferBytes(32 * 1024 * 1024)
                    .build(),
            )
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(),
                true, // pause when another app takes the audio focus
            )
            .setHandleAudioBecomingNoisy(true) // pause when the headphones are unplugged
            .setWakeMode(C.WAKE_MODE_NETWORK) // keep playing with the screen off, Wi-Fi included
            .build()
        if (debug) player.addAnalyticsListener(EventLogger())
        player.repeatMode = playerPrefs.getInt("repeat", Player.REPEAT_MODE_OFF)
        player.shuffleModeEnabled = playerPrefs.getBoolean("shuffle", false)
        restoreQueue(player)
        player.addListener(object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) = saveQueue(player)

            override fun onTimelineChanged(timeline: Timeline, reason: Int) {
                // tracks added, moved or removed in the queue
                if (reason == Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) saveQueue(player)
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                // the position: at every pause, and every 15 s while playing, in case Android
                // closes Xena without notice
                main.removeCallbacks(saveWhilePlaying)
                if (isPlaying) main.postDelayed(saveWhilePlaying, SAVE_EVERY_MS) else saveQueue(player)
            }

            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo,
                newPosition: Player.PositionInfo,
                reason: Int,
            ) {
                if (reason == Player.DISCONTINUITY_REASON_SEEK) saveQueue(player)
            }

            override fun onRepeatModeChanged(repeatMode: Int) {
                playerPrefs.edit().putInt("repeat", repeatMode).apply()
            }

            override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
                playerPrefs.edit().putBoolean("shuffle", shuffleModeEnabled).apply()
            }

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

    private val playerPrefs by lazy { getSharedPreferences("xena_player", MODE_PRIVATE) }

    /** Queue (id, title, album of each track), current track and position. */
    private fun saveQueue(player: Player) {
        if (closing) return
        if (player.mediaItemCount == 0) {
            // emptied from the queue: nothing to bring back at the next start
            playerPrefs.edit().remove("queue").remove("index").remove("position").apply()
            return
        }
        val queue = JSONArray()
        for (i in 0 until player.mediaItemCount) {
            val item = player.getMediaItemAt(i)
            queue.put(
                JSONObject()
                    .put("id", item.mediaId)
                    .put("title", item.mediaMetadata.title?.toString().orEmpty())
                    .put("album", item.mediaMetadata.albumTitle?.toString().orEmpty()),
            )
        }
        playerPrefs.edit()
            .putString("queue", queue.toString())
            .putInt("index", player.currentMediaItemIndex)
            .putLong("position", player.currentPosition.coerceAtLeast(0))
            .apply()
    }

    /** The last queue, paused on the last track: nothing is loaded until play is pressed. */
    private fun restoreQueue(player: Player) {
        val raw = playerPrefs.getString("queue", null) ?: return
        val items = try {
            val a = JSONArray(raw)
            (0 until a.length()).map { i ->
                val o = a.getJSONObject(i)
                val id = o.getString("id")
                MediaItem.Builder()
                    .setMediaId(id)
                    .setUri(TrackSource.uriFor(id))
                    .setMediaMetadata(
                        MediaMetadata.Builder().setTitle(o.optString("title")).setAlbumTitle(o.optString("album")).build(),
                    )
                    .build()
            }
        } catch (e: JSONException) {
            return
        }
        if (items.isEmpty()) return
        val index = playerPrefs.getInt("index", 0).coerceIn(0, items.size - 1)
        player.setMediaItems(items, index, playerPrefs.getLong("position", 0L))
    }

    private val main = Handler(Looper.getMainLooper())

    private val saveWhilePlaying = object : Runnable {
        override fun run() {
            session?.player?.let { saveQueue(it) }
            main.postDelayed(this, SAVE_EVERY_MS)
        }
    }

    /** Set when Xena is closed on purpose: the cleared queue is not saved over the last one. */
    private var closing = false

    /**
     * Tracks arrive from the UI with only their id as mediaId: the internal address is rebuilt here,
     * because Media3 does not guarantee to pass the URI from the controller to the session.
     */
    private class Callback : MediaSession.Callback {
        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
        ): ListenableFuture<MutableList<MediaItem>> =
            Futures.immediateFuture(mediaItems.map { it.buildUpon().setUri(TrackSource.uriFor(it.mediaId)).build() }.toMutableList())
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo) = session

    /**
     * Removing Xena from the recent apps closes it completely, playback included, as Tidal does:
     * otherwise the notification and the media control would stay with nothing on screen to close.
     */
    override fun onTaskRemoved(rootIntent: Intent?) {
        session?.player?.run {
            saveQueue(this)
            closing = true
            stop()
            clearMediaItems()
        }
        stopSelf()
    }

    override fun onDestroy() {
        eqStore.prefs.unregisterOnSharedPreferenceChangeListener(eqListener)
        main.removeCallbacks(saveWhilePlaying)
        session?.player?.let { saveQueue(it) }
        session?.run {
            player.release()
            release()
        }
        session = null
        super.onDestroy()
    }

    companion object {
        private const val SAVE_EVERY_MS = 15_000L
    }
}

/**
 * The audio decoders of Android, which deliver floating point when the output takes it: that is kept
 * for FLAC and ALAC, so a 24-bit file is not cut to 16 bits; the lossy formats are asked for 16 bits,
 * the path where Media3 trims their encoder delay and padding.
 */
@OptIn(UnstableApi::class)
private class Decoders(
    context: Context,
    selector: MediaCodecSelector,
    fallback: Boolean,
    handler: Handler,
    listener: AudioRendererEventListener,
    sink: AudioSink,
) : MediaCodecAudioRenderer(context, selector, fallback, handler, listener, sink) {
    override fun getMediaFormat(format: Format, codecMimeType: String, codecMaxInputSize: Int, codecOperatingRate: Float): MediaFormat {
        val f = super.getMediaFormat(format, codecMimeType, codecMaxInputSize, codecOperatingRate)
        if (Build.VERSION.SDK_INT >= 24 && f.containsKey(MediaFormat.KEY_PCM_ENCODING) && format.sampleMimeType !in LOSSLESS) {
            f.setInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
        }
        return f
    }

    private companion object {
        val LOSSLESS = setOf(MimeTypes.AUDIO_FLAC, MimeTypes.AUDIO_ALAC)
    }
}
