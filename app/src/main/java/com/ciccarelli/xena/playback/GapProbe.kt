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
import kotlin.math.log10

/**
 * Debug builds only, for the gapless test of tools/screenshots: passes the audio on unchanged and
 * logs every run of digital silence longer than [MIN_FRAMES] frames (about 3 ms). The test plays a
 * continuous tone split into several files, so any such run is a gap between two tracks: encoder
 * padding that was not trimmed, or a decoder that starts late. Silence from the output (an
 * underrun) is logged by ExoPlayer's EventLogger instead.
 *
 * It also logs the level of each channel every half second, as it leaves the headphone correction:
 * the test compares it with the correction on and off.
 */
@OptIn(UnstableApi::class)
class GapProbe : BaseAudioProcessor() {
    private var run = 0L
    private var frames = 0L
    private var power = DoubleArray(0)
    private var counted = 0

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat =
        if (inputAudioFormat.encoding == C.ENCODING_PCM_16BIT) inputAudioFormat else AudioProcessor.AudioFormat.NOT_SET

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining == 0) return
        val channels = inputAudioFormat.channelCount
        val view = inputBuffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        if (power.size != channels) {
            power = DoubleArray(channels)
            counted = 0
        }
        while (view.remaining() >= 2 * channels) {
            var silent = true
            for (c in 0 until channels) {
                val v = view.short.toInt()
                if (v != 0) silent = false
                power[c] += (v / 32768.0) * (v / 32768.0)
            }
            frames++
            if (silent) run++ else end("")
            if (++counted >= inputAudioFormat.sampleRate / 2) {
                Log.i(LEVEL, "level " + power.joinToString(" ") { "%.2f".format(java.util.Locale.ROOT, 10 * log10(it / counted + 1e-20)) })
                power.fill(0.0)
                counted = 0
            }
        }
        replaceOutputBuffer(remaining).put(inputBuffer).flip()
    }

    private fun end(where: String) {
        if (run >= MIN_FRAMES) Log.w(TAG, "silence of $run frames$where, ending at frame $frames")
        run = 0
    }

    override fun onQueueEndOfStream() = end(" at the end of a stream")

    override fun onFlush() = end(" before a flush")

    private companion object {
        const val TAG = "XenaGap"
        const val LEVEL = "XenaLevel"
        const val MIN_FRAMES = 128L
    }
}
