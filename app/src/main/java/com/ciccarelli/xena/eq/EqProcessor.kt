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
import kotlin.math.pow

/**
 * Applies the AutoEq correction to the decoded audio, between the decoder and the output.
 *
 * ExoPlayer delivers 16-bit PCM here (DefaultAudioSink converts every other integer format before
 * the custom processors), interleaved, little-endian. The processor is always active for that
 * format, so switching the correction on or off never needs a new audio configuration: without a
 * correction the samples pass through unchanged. The correction can change at any moment from the
 * main thread; the audio thread picks it up at the next buffer.
 */
@OptIn(UnstableApi::class)
class EqProcessor : BaseAudioProcessor() {
    @Volatile private var eq: AutoEq.Eq? = null

    /** Set by the playback service from the saved choice; null turns the correction off. */
    fun setEq(value: AutoEq.Eq?) {
        eq = value
    }

    // Audio thread only: the design in use and the filter memory, per filter and channel.
    private var designFor: AutoEq.Eq? = null
    private var designRate = 0
    private var gain = 1.0
    private var coeffs: Array<AutoEq.Biquad> = emptyArray()
    private var state = DoubleArray(0) // x1, x2, y1, y2 for each filter and channel

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat =
        if (inputAudioFormat.encoding == C.ENCODING_PCM_16BIT) inputAudioFormat else AudioProcessor.AudioFormat.NOT_SET

    private fun design(current: AutoEq.Eq?, rate: Int, channels: Int) {
        if (current === designFor && rate == designRate && state.size == coeffs.size * channels * 4) return
        designFor = current
        designRate = rate
        gain = if (current == null) 1.0 else 10.0.pow(current.preampDb / 20)
        coeffs = current?.filters?.mapNotNull { AutoEq.biquad(it, rate.toDouble()) }?.toTypedArray() ?: emptyArray()
        state = DoubleArray(coeffs.size * channels * 4)
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining == 0) return
        val channels = inputAudioFormat.channelCount
        val current = eq
        design(current, inputAudioFormat.sampleRate, channels)
        val out = replaceOutputBuffer(remaining)
        val input = inputBuffer.order(ByteOrder.LITTLE_ENDIAN)
        if (current == null || (coeffs.isEmpty() && gain == 1.0)) {
            out.put(input)
        } else {
            val n = coeffs.size
            var ch = 0
            while (input.remaining() >= 2) {
                var x = input.short / 32768.0 * gain
                for (i in 0 until n) {
                    val c = coeffs[i]
                    val s = (i * channels + ch) * 4
                    val y = c.b0 * x + c.b1 * state[s] + c.b2 * state[s + 1] - c.a1 * state[s + 2] - c.a2 * state[s + 3]
                    state[s + 1] = state[s]; state[s] = x
                    state[s + 3] = state[s + 2]; state[s + 2] = y
                    x = y
                }
                // rounded, not truncated: truncation would pull every sample towards zero
                val v = Math.round(x * 32768.0).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                out.putShort(v.toShort())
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

    override fun onReset() {
        designFor = null
        designRate = 0
        coeffs = emptyArray()
        state = DoubleArray(0)
    }
}
