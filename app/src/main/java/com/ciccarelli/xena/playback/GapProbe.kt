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

/**
 * Debug builds only, for the gapless test of tools/screenshots: passes the audio on unchanged and
 * logs every run of digital silence longer than [MIN_FRAMES] frames (about 3 ms). The test plays a
 * continuous tone split into several files, so any such run is a gap between two tracks: encoder
 * padding that was not trimmed, or a decoder that starts late. Silence from the output (an
 * underrun) is logged by ExoPlayer's EventLogger instead.
 */
@OptIn(UnstableApi::class)
class GapProbe : BaseAudioProcessor() {
    private var run = 0L
    private var frames = 0L

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat =
        if (inputAudioFormat.encoding == C.ENCODING_PCM_16BIT) inputAudioFormat else AudioProcessor.AudioFormat.NOT_SET

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining == 0) return
        val channels = inputAudioFormat.channelCount
        val view = inputBuffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        while (view.remaining() >= 2 * channels) {
            var silent = true
            for (c in 0 until channels) if (view.short.toInt() != 0) silent = false
            frames++
            if (silent) run++ else end("")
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
        const val MIN_FRAMES = 128L
    }
}
