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

/**
 * AIFF and AIFF-C files (ExoPlayer does not read them): uncompressed PCM, big-endian or
 * little-endian («sowt»), integer from 8 to 32 bits or float. The samples are passed on as
 * little-endian PCM (Pcm.convertAiff). Seeking is exact: every frame has the same size.
 */
@OptIn(UnstableApi::class)
class AiffExtractor : Extractor, SourceDepth {
    private lateinit var output: ExtractorOutput
    private lateinit var track: TrackOutput
    private var aifc = false
    private var aiff: Pcm.Aiff? = null
    override val sourceBits get() = aiff?.let { if (it.kind == Pcm.Kind.DOUBLE_BE) 64 else it.bits } ?: 0
    override val sourceFloat get() = aiff?.out?.float == true
    private var ssndStart = -1L // first byte of the samples
    private var ssndEnd = -1L
    private var dataStart = -1L // set when the header has been read
    private var dataEnd = -1L
    private var src = ByteArray(0)
    private var dst = ByteArray(0)

    override fun sniff(input: ExtractorInput): Boolean {
        val h = ByteArray(12)
        if (!input.peekFully(h, 0, 12, true)) return false
        val form = String(h, 0, 4, Charsets.ISO_8859_1)
        val type = String(h, 8, 4, Charsets.ISO_8859_1)
        return form == "FORM" && (type == "AIFF" || type == "AIFC")
    }

    override fun init(output: ExtractorOutput) {
        this.output = output
        track = output.track(0, C.TRACK_TYPE_AUDIO)
        output.endTracks()
    }

    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int {
        if (dataStart < 0) return readHeader(input, seekPosition)
        val a = aiff!!
        val pos = input.position
        if (pos < dataStart) {
            seekPosition.position = dataStart
            return Extractor.RESULT_SEEK
        }
        val frame = a.blockAlign
        val misaligned = ((pos - dataStart) % frame).toInt()
        if (misaligned != 0) {
            input.skipFully(frame - misaligned)
            return Extractor.RESULT_CONTINUE
        }
        val remaining = dataEnd - pos
        val want = (minOf(remaining, (a.sampleRate / 10L).coerceAtLeast(1) * frame) / frame * frame).toInt()
        if (want <= 0) return Extractor.RESULT_END_OF_INPUT
        if (src.size < want) src = ByteArray(want)
        var got = 0
        while (got < want) {
            val n = input.read(src, got, want - got)
            if (n == C.RESULT_END_OF_INPUT) break
            got += n
        }
        val whole = got / frame * frame
        if (whole == 0) return Extractor.RESULT_END_OF_INPUT
        val outSize = whole / a.bytesIn * a.out.bytes
        if (dst.size < outSize) dst = ByteArray(outSize)
        val written = Pcm.convertAiff(a, src, whole, dst)
        track.sampleData(ParsableByteArray(dst, written), written)
        val timeUs = (pos - dataStart) / frame * C.MICROS_PER_SECOND / a.sampleRate
        track.sampleMetadata(timeUs, C.BUFFER_FLAG_KEY_FRAME, written, 0, null)
        return if (got < want) Extractor.RESULT_END_OF_INPUT else Extractor.RESULT_CONTINUE
    }

    /** The chunks before the samples: COMM (the format) and SSND (where the samples are), in either order. */
    private fun readHeader(input: ExtractorInput, seekPosition: PositionHolder): Int {
        if (input.position == 0L) {
            val h = ByteArray(12)
            input.readFully(h, 0, 12)
            aifc = String(h, 8, 4, Charsets.ISO_8859_1) == "AIFC"
        }
        val ch = ByteArray(8)
        if (!input.readFully(ch, 0, 8, true)) throw ParserException.createForMalformedContainer("AIFF without audio", null)
        val id = String(ch, 0, 4, Charsets.ISO_8859_1)
        val size = Pcm.u32be(ch, 4)
        val bodyStart = input.position
        val next = bodyStart + size + (size and 1L)
        when (id) {
            "COMM" -> {
                if (size > 4096) throw ParserException.createForMalformedContainer("AIFF COMM too large", null)
                val b = ByteArray(size.toInt())
                input.readFully(b, 0, b.size)
                aiff = try {
                    Pcm.parseComm(b, aifc)
                } catch (e: Pcm.Unsupported) {
                    throw ParserException.createForUnsupportedContainerFeature(e.message)
                }
            }
            "SSND" -> {
                val b = ByteArray(8)
                input.readFully(b, 0, 8)
                ssndStart = bodyStart + 8 + Pcm.u32be(b, 0)
                ssndEnd = bodyStart + size
            }
        }
        val a = aiff
        val target = if (a != null && ssndStart >= 0) {
            start(a, input.length)
            dataStart
        } else {
            next
        }
        // short gaps are read through; long ones (the samples, when COMM comes after them) are a
        // new request from the right position
        val gap = target - input.position
        if (gap in 0..SKIP_LIMIT) {
            input.skipFully(gap.toInt())
            return Extractor.RESULT_CONTINUE
        }
        seekPosition.position = target
        return Extractor.RESULT_SEEK
    }

    private companion object {
        const val SKIP_LIMIT = 1L shl 20
    }

    private fun start(a: Pcm.Aiff, length: Long) {
        dataStart = ssndStart
        var end = minOf(ssndEnd, ssndStart + a.frames * a.blockAlign)
        if (length != C.LENGTH_UNSET.toLong()) end = minOf(end, length)
        dataEnd = end
        val frames = (dataEnd - dataStart) / a.blockAlign
        val encoding = when {
            a.out.float -> C.ENCODING_PCM_FLOAT
            a.out.bytes == 2 -> C.ENCODING_PCM_16BIT
            a.out.bytes == 3 -> C.ENCODING_PCM_24BIT
            else -> C.ENCODING_PCM_32BIT
        }
        track.format(
            Format.Builder()
                .setSampleMimeType(MimeTypes.AUDIO_RAW)
                .setChannelCount(a.channels)
                .setSampleRate(a.sampleRate)
                .setPcmEncoding(encoding)
                .build(),
        )
        val durationUs = frames * C.MICROS_PER_SECOND / a.sampleRate
        output.seekMap(object : SeekMap {
            override fun isSeekable() = true
            override fun getDurationUs() = durationUs
            override fun getSeekPoints(timeUs: Long): SeekMap.SeekPoints {
                val frame = (timeUs * a.sampleRate / C.MICROS_PER_SECOND).coerceIn(0, (frames - 1).coerceAtLeast(0))
                return SeekMap.SeekPoints(SeekPoint(frame * C.MICROS_PER_SECOND / a.sampleRate, dataStart + frame * a.blockAlign))
            }
        })
    }

    override fun seek(position: Long, timeUs: Long) = Unit // the position alone says where to read

    override fun release() = Unit
}
