/*
 * Xena: Android music player for S3 and WebDAV.
 * Copyright (C) 2026 Elnath Project. GPL-3.0-or-later: see the LICENSE file.
 */
package com.ciccarelli.xena.eq

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

/**
 * Applies the AutoEq correction to 16-bit audio, between the decoder and the output: MP3, AAC, Ogg and
 * Opus, whose samples Media3 delivers in 16 bits. The lossless files take another path, in floating
 * point, without this processor (playback/SoundTap).
 *
 * The samples are interleaved, little-endian. The processor is always active for that format, so
 * switching the correction on or off never needs a new audio configuration: without a correction the
 * samples pass through unchanged. With it, the result goes back to 16 bits with a triangular dither
 * of one step, which turns the rounding into a steady hiss 98 dB down instead of a distortion that
 * follows the music; digital silence stays silent, so the gaps between tracks can still be seen.
 */
@OptIn(UnstableApi::class)
class EqProcessor : BaseAudioProcessor() {
    private val chain = EqChain()

    /** Set by the playback service from the saved choice; null turns the correction off. */
    fun setEq(value: AutoEq.Eq?) {
        chain.eq = value
    }

    private var seed = 0x2545F4914F6CDD1DL

    /** A number between 0 and 1 (xorshift: fast, and good enough for a dither). */
    private fun random(): Double {
        seed = seed xor (seed shl 13)
        seed = seed xor (seed ushr 7)
        seed = seed xor (seed shl 17)
        return (seed ushr 11) * (1.0 / (1L shl 53))
    }

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat =
        if (inputAudioFormat.encoding == C.ENCODING_PCM_16BIT) inputAudioFormat else AudioProcessor.AudioFormat.NOT_SET

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining == 0) return
        val channels = inputAudioFormat.channelCount
        val on = chain.prepare(inputAudioFormat.sampleRate, channels)
        val out = replaceOutputBuffer(remaining)
        val input = inputBuffer.order(ByteOrder.LITTLE_ENDIAN)
        if (!on) {
            out.put(input)
        } else {
            var ch = 0
            while (input.remaining() >= 2) {
                val y = chain.filter(input.short / 32768.0, ch) * 32768.0
                // below half a step there is nothing to keep: silence stays silence
                val v = if (abs(y) < 0.5) 0L else Math.round(y + random() - random())
                out.putShort(v.coerceIn(Short.MIN_VALUE.toLong(), Short.MAX_VALUE.toLong()).toShort())
                ch = if (ch + 1 == channels) 0 else ch + 1
            }
        }
        out.flip()
    }

    override fun onFlush() {
        // The filter memory is kept: ExoPlayer flushes the processors also between two tracks
        // played without a gap, and clearing it there would add a click to a continuous recording
        // (a live album). After a seek the audio jumps anyway, so the old memory does no harm.
        // A new sample rate or channel count designs the filters again, with a clean memory.
    }

    override fun onReset() = chain.reset()
}
