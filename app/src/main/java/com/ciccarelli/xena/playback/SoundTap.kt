/*
 * Xena: Android music player for S3 and WebDAV.
 * Copyright (C) 2026 Elnath Project. GPL-3.0-or-later: see the LICENSE file.
 */
package com.ciccarelli.xena.playback

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import com.ciccarelli.xena.eq.EqChain
import com.ciccarelli.xena.info.Samples
import com.ciccarelli.xena.spectrum.SampleRing
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * What is playing, for the spectrum: the samples as they come out of the decoder, at their full bit
 * depth and before the headphone correction, and the position being heard. The samples are kept
 * only while the spectrum is on screen.
 *
 * Its [Sink] is also where the lossless files keep their quality: see there.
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

    /**
     * Between the player and its audio output (a DefaultAudioSink with floating point output).
     *
     * Two paths. The sound that has a silence to take away at the start and at the end (the delay and
     * the padding of MP3 and AAC, declared in the file) goes on unchanged: the output turns it into
     * 16 bits, trims it and applies the headphone correction there (EqProcessor), as only its 16-bit
     * path can trim. Everything else, that is the lossless files (FLAC, ALAC, WAV, AIFF, WavPack) at
     * any bit depth and Vorbis and Opus (trimmed by their decoders), has no such silence left: here
     * it becomes floating point, gets the
     * [correction] in double precision and goes on as floating point, so its quality reaches the
     * output whole. [probe] watches that path in debug builds.
     */
    @OptIn(UnstableApi::class)
    class Sink(output: AudioSink, private val correction: EqChain, private val probe: GapProbe? = null) : ForwardingAudioSink(output) {
        private var format: Format? = null // null: not PCM
        private var lossless = false // the floating point path
        private var pending: ByteBuffer? = null // refused by the output for now: it will come again
        private var samples = FloatArray(0)
        private var out: ByteBuffer = ByteBuffer.allocateDirect(0)

        override fun configure(inputFormat: Format, specifiedBufferSize: Int, outputChannels: IntArray?) {
            format = inputFormat.takeIf { it.sampleMimeType == MimeTypes.AUDIO_RAW }
            lossless = format != null && inputFormat.encoderDelay == 0 && inputFormat.encoderPadding == 0
            if (lossless) {
                val bytes = Samples.bytes(inputFormat.pcmEncoding)
                super.configure(
                    inputFormat.buildUpon().setPcmEncoding(C.ENCODING_PCM_FLOAT).build(),
                    specifiedBufferSize / bytes * 4,
                    outputChannels,
                )
            } else {
                super.configure(inputFormat, specifiedBufferSize, outputChannels)
            }
            probe?.path(
                (if (lossless) "float" else "16-bit") + " from encoding ${inputFormat.pcmEncoding}, " +
                    "${inputFormat.sampleRate} Hz, delay ${inputFormat.encoderDelay}, padding ${inputFormat.encoderPadding}",
            )
        }

        override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
            if (buffer !== pending) {
                pending = buffer
                take(buffer, presentationTimeUs)
            }
            // the output must get the same buffer again until it has taken all of it
            val done = super.handleBuffer(if (lossless) out else buffer, presentationTimeUs, encodedAccessUnitCount)
            if (done) {
                pending = null
                if (lossless) buffer.position(buffer.limit())
            }
            return done
        }

        /** A new buffer: for the spectrum, and on the lossless path in floating point, corrected. */
        private fun take(buffer: ByteBuffer, timeUs: Long) {
            val f = format ?: return
            val to = ring
            if (to == null && !lossless) return
            val channels = f.channelCount
            val count = buffer.remaining() / Samples.bytes(f.pcmEncoding)
            if (samples.size < count) samples = FloatArray(count)
            Samples.toFloat(buffer, f.pcmEncoding, samples)
            to?.write(samples, count / channels, channels, f.sampleRate, timeUs)
            if (!lossless) return
            if (out.capacity() < count * 4) out = ByteBuffer.allocateDirect(count * 4).order(ByteOrder.nativeOrder())
            out.clear()
            if (correction.prepare(f.sampleRate, channels)) {
                var ch = 0
                for (i in 0 until count) {
                    out.putFloat(correction.filter(samples[i].toDouble(), ch).toFloat())
                    ch = if (ch + 1 == channels) 0 else ch + 1
                }
            } else {
                for (i in 0 until count) out.putFloat(samples[i])
            }
            out.flip()
            probe?.look(out, channels, f.sampleRate)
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
            probe?.flushed()
            forget()
        }

        override fun reset() {
            super.reset()
            playing = false
            correction.reset()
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
