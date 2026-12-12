/*
 * Xena: Android music player for S3 and WebDAV.
 * Copyright (C) 2026 Elnath Project. GPL-3.0-or-later: see the LICENSE file.
 */
package com.ciccarelli.xena.formats

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.ParserException
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.SeekPoint
import androidx.media3.extractor.TrackOutput
import com.beatofthedrum.wvdecoder.WavPackUtils
import com.beatofthedrum.wvdecoder.WavpackContext
import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream

/**
 * WavPack files (.wv, ExoPlayer does not read them), decoded with the Java WavPack decoder by
 * Peter McQuillan (BSD license, com/beatofthedrum/wvdecoder): lossless and lossy WavPack 4 and 5,
 * integer up to 32 bits and 32-bit float, the first two channels of multichannel files. The decoded
 * samples are passed on as little-endian PCM at their own resolution: integer as 16, 24 or 32-bit,
 * float as 32-bit float (the decoder was extended for this, see its README).
 *
 * Every WavPack block can be decoded on its own and carries the index of its first sample: a seek
 * jumps to the proportional byte position, the decoder resynchronises on the next block, and the
 * timestamps come from that block, so the position stays right.
 */
@OptIn(UnstableApi::class)
class WavPackExtractor : Extractor, SourceDepth {
    private lateinit var output: ExtractorOutput
    private lateinit var track: TrackOutput
    private val bridge = Bridge()
    private var context: WavpackContext? = null
    private var formatSent = false
    private var channels = 2
    private var bytesPerSample = 2
    private var sampleRate = 44100
    private var float = false
    private var floatScale = 1f
    override var sourceBits = 0
        private set
    override var sourceFloat = false
        private set
    private var ints = IntArray(0)
    private var bytes = ByteArray(0)

    override fun sniff(input: ExtractorInput): Boolean {
        val h = ByteArray(4)
        if (!input.peekFully(h, 0, 4, true)) return false
        if (String(h, Charsets.ISO_8859_1) != "wvpk") return false
        val block = ByteArray(28)
        input.resetPeekPosition()
        input.peekFully(block, 0, 28)
        val flags = Pcm.u32be(byteArrayOf(block[27], block[26], block[25], block[24]), 0).toInt()
        sourceFloat = flags and 0x80 != 0
        sourceBits = if (sourceFloat) 32 else ((flags and 3) + 1) * 8 - (flags shr 13 and 0x1f)
        return true
    }

    override fun init(output: ExtractorOutput) {
        this.output = output
        track = output.track(0, C.TRACK_TYPE_AUDIO)
        output.endTracks()
    }

    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int {
        bridge.input = input
        bridge.error = null
        val wpc = context ?: open(input) ?: return Extractor.RESULT_END_OF_INPUT
        val first = WavPackUtils.WavpackGetSampleIndex(wpc)
        val frames = WavPackUtils.WavpackUnpackSamples(wpc, ints, FRAMES.toLong()).toInt()
        bridge.error?.let {
            context = null // the decoder has read garbage: start again from the next block
            throw it
        }
        if (frames <= 0) return Extractor.RESULT_END_OF_INPUT
        val written = if (float) {
            Pcm.convertFloats(ints, frames * channels, floatScale, bytes)
        } else {
            Pcm.convertInts(ints, frames * channels, bytesPerSample, bytes)
        }
        track.sampleData(ParsableByteArray(bytes, written), written)
        track.sampleMetadata(first * C.MICROS_PER_SECOND / sampleRate, C.BUFFER_FLAG_KEY_FRAME, written, 0, null)
        return Extractor.RESULT_CONTINUE
    }

    /** Opens the decoder at the next block; the format and the seek map the first time. Null at the end of the file. */
    private fun open(input: ExtractorInput): WavpackContext? {
        val wpc = WavPackUtils.WavpackOpenFileInput(DataInputStream(bridge))
        bridge.error?.let { throw it }
        if (wpc.error) {
            if (!formatSent) throw ParserException.createForMalformedContainer("WavPack: ${wpc.error_message}", null)
            return null // after a seek near the end: no further block
        }
        context = wpc
        if (!formatSent) {
            formatSent = true
            channels = WavPackUtils.WavpackGetReducedChannels(wpc).coerceIn(1, 2)
            bytesPerSample = WavPackUtils.WavpackGetBytesPerSample(wpc).coerceIn(1, 4)
            sampleRate = WavPackUtils.WavpackGetSampleRate(wpc).toInt().coerceAtLeast(1)
            float = WavPackUtils.WavpackIsFloat(wpc)
            floatScale = Math.scalb(1f, (127 - WavPackUtils.WavpackGetFloatNormExp(wpc)).coerceIn(-100, 100))
            ints = IntArray(FRAMES * channels)
            bytes = ByteArray(FRAMES * channels * (if (float) 4 else Pcm.wavPackOut(bytesPerSample)))
            val encoding = if (float) C.ENCODING_PCM_FLOAT else when (Pcm.wavPackOut(bytesPerSample)) {
                2 -> C.ENCODING_PCM_16BIT
                3 -> C.ENCODING_PCM_24BIT
                else -> C.ENCODING_PCM_32BIT
            }
            track.format(
                Format.Builder()
                    .setSampleMimeType(MimeTypes.AUDIO_RAW)
                    .setChannelCount(channels)
                    .setSampleRate(sampleRate)
                    .setPcmEncoding(encoding)
                    .build(),
            )
            val total = WavPackUtils.WavpackGetNumSamples(wpc)
            val durationUs = if (total > 0) total * C.MICROS_PER_SECOND / sampleRate else C.TIME_UNSET
            val length = input.length
            output.seekMap(
                if (durationUs == C.TIME_UNSET || length == C.LENGTH_UNSET.toLong()) {
                    SeekMap.Unseekable(durationUs)
                } else {
                    object : SeekMap {
                        override fun isSeekable() = true
                        override fun getDurationUs() = durationUs
                        override fun getSeekPoints(timeUs: Long): SeekMap.SeekPoints {
                            val position = if (timeUs <= 0) 0L else (length.toDouble() * timeUs / durationUs).toLong().coerceIn(0, length - 1)
                            return SeekMap.SeekPoints(SeekPoint(timeUs.coerceAtLeast(0), position))
                        }
                    }
                },
            )
        }
        return wpc
    }

    override fun seek(position: Long, timeUs: Long) {
        context = null // reopened at the next block after the new position
    }

    override fun release() = Unit

    /**
     * The decoder reads a java.io stream and expects every read to be complete: this one keeps
     * reading the ExtractorInput until the request is filled or the file ends. Errors (a broken
     * connection, a cancelled load) are kept aside and thrown after the decoder returns, because
     * the decoder would otherwise take them for the end of the file.
     */
    private class Bridge : InputStream() {
        var input: ExtractorInput? = null
        var error: IOException? = null

        override fun read(): Int {
            val b = ByteArray(1)
            return if (read(b, 0, 1) <= 0) -1 else b[0].toInt() and 0xff
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            val i = input ?: return -1
            if (error != null) return -1
            var total = 0
            try {
                while (total < len) {
                    val n = i.read(b, off + total, len - total)
                    if (n == C.RESULT_END_OF_INPUT) break
                    total += n
                }
            } catch (e: IOException) {
                error = e
                return -1
            }
            return if (total == 0) -1 else total
        }
    }

    private companion object {
        const val FRAMES = 4096
    }
}
