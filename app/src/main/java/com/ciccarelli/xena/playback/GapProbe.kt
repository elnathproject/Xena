/*
 * Xena: Android music player for S3 and WebDAV.
 * Copyright (C) 2026 Elnath Project. GPL-3.0-or-later: see the LICENSE file.
 */
package com.ciccarelli.xena.playback

import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import kotlin.math.log10

/**
 * Debug builds only, for the gapless test of tools/screenshots: passes the audio on unchanged and
 * logs every run of digital silence longer than [MIN_FRAMES] frames (about 3 ms). The test plays a
 * continuous tone split into several files, so any such run is a gap between two tracks: encoder
 * padding that was not trimmed, or a decoder that starts late. Silence from the output (an
 * underrun) is logged by ExoPlayer's EventLogger instead.
 *
 * It also logs the level of each channel every half second, as it leaves the headphone correction:
 * the test compares it with the correction on and off. The lossless files take a floating point
 * path that skips the processors: there SoundTap hands their samples to [look].
 */
@OptIn(UnstableApi::class)
class GapProbe : BaseAudioProcessor() {
    private var run = 0L
    private var frames = 0L
    private var power = DoubleArray(0)
    private var counted = 0
    private var silent = true

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat =
        if (inputAudioFormat.encoding == C.ENCODING_PCM_16BIT) inputAudioFormat else AudioProcessor.AudioFormat.NOT_SET

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining == 0) return
        val channels = inputAudioFormat.channelCount
        val view = inputBuffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        var c = 0
        while (view.remaining() >= 2) {
            look(view.short / 32768.0, c, channels, inputAudioFormat.sampleRate)
            c = if (c + 1 == channels) 0 else c + 1
        }
        replaceOutputBuffer(remaining).put(inputBuffer).flip()
    }

    /** The floating point path of the lossless files, which does not pass through the processors. */
    fun look(samples: ByteBuffer, channels: Int, rate: Int) {
        val view = samples.duplicate().order(ByteOrder.nativeOrder())
        var c = 0
        while (view.remaining() >= 4) {
            look(view.float.toDouble(), c, channels, rate)
            c = if (c + 1 == channels) 0 else c + 1
        }
    }

    /** One sample [v] of channel [c]; the frame is complete at the last channel. */
    private fun look(v: Double, c: Int, channels: Int, rate: Int) {
        if (power.size != channels) {
            power = DoubleArray(channels)
            counted = 0
        }
        if (v != 0.0) silent = false
        power[c] += v * v
        if (c < channels - 1) return
        frames++
        if (silent) run++ else end("")
        silent = true
        if (++counted >= rate / 2) {
            Log.i(LEVEL, "level " + power.joinToString(" ") { "%.2f".format(Locale.ROOT, 10 * log10(it / counted + 1e-20)) })
            power.fill(0.0)
            counted = 0
        }
    }

    /** Which path a track takes, for the test. */
    fun path(text: String) = Log.i(LEVEL, "path $text")

    private fun end(where: String) {
        if (run >= MIN_FRAMES) Log.w(TAG, "silence of $run frames$where, ending at frame $frames")
        run = 0
    }

    override fun onQueueEndOfStream() = end(" at the end of a stream")

    override fun onFlush() = end(" before a flush")

    fun flushed() = end(" before a flush")

    private companion object {
        const val TAG = "XenaGap"
        const val LEVEL = "XenaLevel"
        const val MIN_FRAMES = 128L
    }
}
