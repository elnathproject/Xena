/*
 * Xena: Android music player for S3 and WebDAV.
 * Copyright (C) 2026 Elnath Project. GPL-3.0-or-later: see the LICENSE file.
 */
package com.ciccarelli.xena.playback

import androidx.annotation.OptIn
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import com.ciccarelli.xena.info.Samples
import com.ciccarelli.xena.spectrum.SampleRing
import java.nio.ByteBuffer

/**
 * What is playing, for the spectrum: the samples as they come out of the decoder, at their full bit
 * depth and before the headphone correction, and the position being heard. The samples are kept
 * only while the spectrum is on screen.
 */
object SoundTap {
    @Volatile var ring: SampleRing? = null
        private set

    private class Heard(val positionUs: Long, val atNanos: Long)

    @Volatile private var heard: Heard? = null
    @Volatile private var playing = false

    fun open(): SampleRing = SampleRing(FRAMES).also { ring = it }

    fun close() {
        ring = null
    }

    /** The moment being heard now, on the clock of the samples; null if nothing is playing yet. */
    fun nowUs(): Long? {
        val h = heard ?: return null
        // the player reads the position every few hundredths of a second: in between, the time goes on
        val since = if (playing) ((System.nanoTime() - h.atNanos) / 1000).coerceIn(0, MAX_GUESS_US) else 0
        return h.positionUs + since
    }

    /** Between the player and its audio output: passes everything on unchanged. */
    @OptIn(UnstableApi::class)
    class Sink(output: AudioSink) : ForwardingAudioSink(output) {
        private var format: Format? = null // null: not PCM
        private var pending: ByteBuffer? = null // refused by the output for now: it will come again
        private var samples = FloatArray(0)

        override fun configure(inputFormat: Format, specifiedBufferSize: Int, outputChannels: IntArray?) {
            super.configure(inputFormat, specifiedBufferSize, outputChannels)
            format = inputFormat.takeIf { it.sampleMimeType == MimeTypes.AUDIO_RAW }
        }

        override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
            if (buffer !== pending) {
                pending = buffer
                keep(buffer, presentationTimeUs)
            }
            val done = super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
            if (done) pending = null
            return done
        }

        private fun keep(buffer: ByteBuffer, timeUs: Long) {
            val to = ring ?: return
            val f = format ?: return
            val count = buffer.remaining() / Samples.bytes(f.pcmEncoding)
            if (samples.size < count) samples = FloatArray(count)
            Samples.toFloat(buffer, f.pcmEncoding, samples)
            to.write(samples, count / f.channelCount, f.channelCount, f.sampleRate, timeUs)
        }

        override fun getCurrentPositionUs(sourceEnded: Boolean): Long {
            val position = super.getCurrentPositionUs(sourceEnded)
            if (position != AudioSink.CURRENT_POSITION_NOT_SET) heard = Heard(position, System.nanoTime())
            return position
        }

        override fun play() {
            super.play()
            playing = true
        }

        override fun pause() {
            super.pause()
            playing = false
        }

        override fun flush() {
            super.flush()
            forget()
        }

        override fun reset() {
            super.reset()
            playing = false
            forget()
        }

        private fun forget() {
            pending = null
            heard = null
            ring?.clear()
        }
    }

    private const val FRAMES = 1 shl 19 // 2.7 s at 192 kHz, 4 MB
    private const val MAX_GUESS_US = 200_000L
}
