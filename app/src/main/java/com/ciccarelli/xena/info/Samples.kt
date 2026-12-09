/*
 * Xena: Android music player for S3 and WebDAV.
 * Copyright (C) 2026 Elnath Project. GPL-3.0-or-later: see the LICENSE file.
 */
package com.ciccarelli.xena.info

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Pure helpers on decoded samples, covered by the unit tests. */
@OptIn(UnstableApi::class)
object Samples {
    /** Bytes of one sample of a PCM encoding of Media3 (C.ENCODING_PCM_…). */
    fun bytes(encoding: Int): Int = when (encoding) {
        C.ENCODING_PCM_8BIT -> 1
        C.ENCODING_PCM_16BIT, C.ENCODING_PCM_16BIT_BIG_ENDIAN -> 2
        C.ENCODING_PCM_24BIT, C.ENCODING_PCM_24BIT_BIG_ENDIAN -> 3
        C.ENCODING_PCM_32BIT, C.ENCODING_PCM_32BIT_BIG_ENDIAN, C.ENCODING_PCM_FLOAT -> 4
        else -> throw IOException("PCM encoding $encoding")
    }

    /** The whole samples left in [src] as numbers (full scale ±1) into [dst]; returns how many. */
    fun toFloat(src: ByteBuffer, encoding: Int, dst: FloatArray): Int {
        val count = src.remaining() / bytes(encoding)
        val b = src.slice().order(ByteOrder.LITTLE_ENDIAN)
        when (encoding) {
            C.ENCODING_PCM_8BIT -> for (i in 0 until count) dst[i] = ((b.get(i).toInt() and 0xff) - 128) / 128f
            C.ENCODING_PCM_16BIT -> for (i in 0 until count) dst[i] = b.getShort(i * 2) / 32768f
            C.ENCODING_PCM_16BIT_BIG_ENDIAN -> {
                b.order(ByteOrder.BIG_ENDIAN)
                for (i in 0 until count) dst[i] = b.getShort(i * 2) / 32768f
            }
            C.ENCODING_PCM_24BIT -> for (i in 0 until count) dst[i] = int24(b, i * 3, 2, 1, 0)
            C.ENCODING_PCM_24BIT_BIG_ENDIAN -> for (i in 0 until count) dst[i] = int24(b, i * 3, 0, 1, 2)
            C.ENCODING_PCM_32BIT -> for (i in 0 until count) dst[i] = b.getInt(i * 4) / 2147483648f
            C.ENCODING_PCM_32BIT_BIG_ENDIAN -> {
                b.order(ByteOrder.BIG_ENDIAN)
                for (i in 0 until count) dst[i] = b.getInt(i * 4) / 2147483648f
            }
            C.ENCODING_PCM_FLOAT -> for (i in 0 until count) dst[i] = b.getFloat(i * 4)
        }
        return count
    }

    private fun int24(b: ByteBuffer, at: Int, high: Int, mid: Int, low: Int): Float =
        ((b.get(at + high).toInt() shl 16) or ((b.get(at + mid).toInt() and 0xff) shl 8) or (b.get(at + low).toInt() and 0xff)) / 8388608f
}

/**
 * Takes away the silence that a lossy encoder adds at the two ends of a track (the delay and the
 * padding declared in the file), as the player does: [skip] frames at the start, [drop] at the end.
 */
class Trim(private val channels: Int, skip: Int, drop: Int, private val out: (FloatArray, Int) -> Unit) {
    private var toSkip = skip.coerceAtLeast(0).toLong() * channels
    private val held = FloatArray(drop.coerceAtLeast(0) * channels) // the last samples: the end is not known yet
    private var heldCount = 0
    private var joined = FloatArray(0)

    /** [frames] frames of interleaved samples; [samples] is not kept. */
    fun add(samples: FloatArray, frames: Int) {
        val count = frames * channels
        val from = minOf(toSkip, count.toLong()).toInt()
        toSkip -= from
        val fresh = count - from
        if (fresh == 0) return
        val total = heldCount + fresh
        if (joined.size < total) joined = FloatArray(total)
        System.arraycopy(held, 0, joined, 0, heldCount)
        System.arraycopy(samples, from, joined, heldCount, fresh)
        val ready = (total - held.size).coerceAtLeast(0)
        heldCount = total - ready
        System.arraycopy(joined, ready, held, 0, heldCount)
        if (ready > 0) out(joined, ready / channels)
    }
}

/** Bits per sample of the file, for the formats that have them. */
@OptIn(UnstableApi::class)
object BitDepth {
    /** [setup]: the first initialization data of the track. 0: lossy, or unknown. */
    fun of(mimeType: String?, encoding: Int, setup: ByteArray?): Int = when (mimeType) {
        // «fLaC», block header (4 bytes), then STREAMINFO: 5 bits across its bytes 12 and 13, minus one
        "audio/flac" -> if (setup != null && setup.size >= 22) {
            ((setup[20].toInt() and 1 shl 4) or (setup[21].toInt() and 0xf0 shr 4)) + 1
        } else {
            pcm(encoding)
        }
        // ALACSpecificConfig: frame length (4 bytes), version, bit depth
        "audio/alac" -> if (setup != null && setup.size >= 6) setup[5].toInt() and 0xff else 0
        "audio/raw" -> pcm(encoding)
        else -> 0
    }

    private fun pcm(encoding: Int) = try {
        Samples.bytes(encoding) * 8
    } catch (e: IOException) {
        0
    }
}

/** Duration from the first bytes of a FLAC file, without reading its tags and cover art. */
object FlacHeader {
    /** [head]: at least the first 26 bytes. 0 if it is not FLAC, or the file does not say it. */
    fun durationUs(head: ByteArray): Long {
        if (head.size < 26 || String(head, 0, 4, Charsets.ISO_8859_1) != "fLaC" || head[4].toInt() and 0x7f != 0) return 0
        fun at(i: Int) = head[8 + i].toLong() and 0xff // STREAMINFO
        val rate = (at(10) shl 12) or (at(11) shl 4) or (at(12) shr 4)
        val frames = (at(13) and 0x0f shl 32) or (at(14) shl 24) or (at(15) shl 16) or (at(16) shl 8) or at(17)
        return if (rate == 0L) 0 else frames * 1_000_000 / rate
    }
}
