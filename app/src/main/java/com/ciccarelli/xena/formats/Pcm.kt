/*
 * Xena: Android music player for S3 and WebDAV.
 * Copyright (C) 2026 Elnath Project. GPL-3.0-or-later: see the LICENSE file.
 */
package com.ciccarelli.xena.formats

import kotlin.math.pow

/**
 * Bit depth of the samples in the file, which an extractor of Xena may pass on in another size:
 * 0 until the header has been read.
 */
interface SourceDepth {
    val sourceBits: Int
    val sourceFloat: Boolean
}

/**
 * Pure helpers for the AIFF and WavPack extractors, without Android or Media3 classes, so they are
 * covered by the unit tests. Every format is turned into little-endian PCM of 16, 24 or 32 bits,
 * or 32-bit float: the encodings ExoPlayer's audio output accepts.
 */
object Pcm {
    /** How the samples of an AIFF file are stored. */
    enum class Kind { INT_BE, INT_LE, UNSIGNED_8, FLOAT_BE, DOUBLE_BE }

    /** Output encoding: bytes per sample, and whether they are float. */
    data class Out(val bytes: Int, val float: Boolean)

    /** The COMM chunk of an AIFF or AIFF-C file. */
    data class Aiff(val channels: Int, val frames: Long, val bits: Int, val sampleRate: Int, val kind: Kind) {
        /** Bytes of one sample in the file. */
        val bytesIn: Int
            get() = when (kind) {
                Kind.FLOAT_BE -> 4
                Kind.DOUBLE_BE -> 8
                else -> (bits + 7) / 8
            }

        val blockAlign: Int get() = channels * bytesIn

        val out: Out
            get() = when (kind) {
                Kind.FLOAT_BE, Kind.DOUBLE_BE -> Out(4, true)
                else -> Out(if (bytesIn == 1) 2 else bytesIn, false)
            }
    }

    class Unsupported(message: String) : Exception(message)

    fun u16be(b: ByteArray, off: Int) = ((b[off].toInt() and 0xff) shl 8) or (b[off + 1].toInt() and 0xff)

    fun u32be(b: ByteArray, off: Int): Long =
        ((b[off].toLong() and 0xff) shl 24) or ((b[off + 1].toLong() and 0xff) shl 16) or
            ((b[off + 2].toLong() and 0xff) shl 8) or (b[off + 3].toLong() and 0xff)

    /** IEEE 754 80-bit extended number, big-endian: the sample rate of AIFF. */
    fun extended80(b: ByteArray, off: Int): Double {
        val exponent = u16be(b, off) and 0x7fff
        var mantissa = 0L
        for (i in 0 until 8) mantissa = (mantissa shl 8) or (b[off + 2 + i].toLong() and 0xff)
        if (exponent == 0 && mantissa == 0L) return 0.0
        val unsigned = (mantissa ushr 1).toDouble() * 2.0 + (mantissa and 1L).toDouble()
        val value = unsigned * 2.0.pow(exponent - 16383 - 63)
        return if (b[off].toInt() and 0x80 != 0) -value else value
    }

    /** COMM chunk content (after its 8-byte header). [aifc]: the file is AIFF-C, with a compression type. */
    fun parseComm(b: ByteArray, aifc: Boolean): Aiff {
        if (b.size < 18) throw Unsupported("short COMM chunk")
        val channels = u16be(b, 0)
        val frames = u32be(b, 2)
        val bits = u16be(b, 6)
        val rate = extended80(b, 8).let { Math.round(it).toInt() }
        val kind = if (!aifc || b.size < 22) {
            Kind.INT_BE
        } else {
            when (val type = String(b, 18, 4, Charsets.ISO_8859_1)) {
                "NONE", "twos", "in24", "in32" -> Kind.INT_BE
                "sowt", "23ni", "42ni" -> Kind.INT_LE
                "raw " -> Kind.UNSIGNED_8
                "fl32", "FL32" -> Kind.FLOAT_BE
                "fl64", "FL64" -> Kind.DOUBLE_BE
                else -> throw Unsupported("AIFF-C compression «$type»")
            }
        }
        val aiff = Aiff(channels, frames, bits, rate, kind)
        if (channels < 1 || rate <= 0 || aiff.bytesIn !in 1..8 || (kind != Kind.FLOAT_BE && kind != Kind.DOUBLE_BE && bits !in 1..32)) {
            throw Unsupported("AIFF with $channels channels, $bits bits, $rate Hz")
        }
        return aiff
    }

    /**
     * Converts [len] bytes of AIFF samples (whole frames) into [dst], little-endian in the encoding
     * [Aiff.out]; returns the bytes written.
     */
    fun convertAiff(a: Aiff, src: ByteArray, len: Int, dst: ByteArray): Int {
        val n = a.bytesIn
        var o = 0
        var i = 0
        while (i + n <= len) {
            when {
                a.kind == Kind.DOUBLE_BE -> {
                    var bits = 0L
                    for (k in 0 until 8) bits = (bits shl 8) or (src[i + k].toLong() and 0xff)
                    val f = java.lang.Float.floatToRawIntBits(java.lang.Double.longBitsToDouble(bits).toFloat())
                    dst[o] = f.toByte(); dst[o + 1] = (f shr 8).toByte(); dst[o + 2] = (f shr 16).toByte(); dst[o + 3] = (f shr 24).toByte()
                    o += 4
                }
                n == 1 -> { // 8 bits become 16
                    dst[o] = 0
                    dst[o + 1] = if (a.kind == Kind.UNSIGNED_8) (src[i].toInt() xor 0x80).toByte() else src[i]
                    o += 2
                }
                a.kind == Kind.INT_LE -> {
                    System.arraycopy(src, i, dst, o, n)
                    o += n
                }
                else -> { // big-endian integers and floats: reverse the bytes
                    for (k in 0 until n) dst[o + k] = src[i + n - 1 - k]
                    o += n
                }
            }
            i += n
        }
        return o
    }

    /** Output bytes for WavPack samples of [bytesPerSample] bytes (the decoder gives ints). */
    fun wavPackOut(bytesPerSample: Int) = if (bytesPerSample <= 2) 2 else bytesPerSample

    /**
     * Decoded WavPack float samples (the bits of IEEE floats in ints) to little-endian 32-bit float
     * PCM, multiplied by scale (a power of two, so exact) when the file's full scale is not ±1.0;
     * returns the bytes written.
     */
    fun convertFloats(src: IntArray, count: Int, scale: Float, dst: ByteArray): Int {
        var o = 0
        for (i in 0 until count) {
            val v = if (scale == 1f) src[i] else java.lang.Float.floatToRawIntBits(java.lang.Float.intBitsToFloat(src[i]) * scale)
            dst[o] = v.toByte(); dst[o + 1] = (v shr 8).toByte(); dst[o + 2] = (v shr 16).toByte(); dst[o + 3] = (v shr 24).toByte()
            o += 4
        }
        return o
    }

    /** Decoded WavPack samples (ints) to little-endian PCM; returns the bytes written. */
    fun convertInts(src: IntArray, count: Int, bytesPerSample: Int, dst: ByteArray): Int {
        var o = 0
        for (i in 0 until count) {
            val v = if (bytesPerSample == 1) src[i] shl 8 else src[i]
            when (wavPackOut(bytesPerSample)) {
                2 -> {
                    dst[o] = v.toByte(); dst[o + 1] = (v shr 8).toByte()
                    o += 2
                }
                3 -> {
                    dst[o] = v.toByte(); dst[o + 1] = (v shr 8).toByte(); dst[o + 2] = (v shr 16).toByte()
                    o += 3
                }
                else -> {
                    dst[o] = v.toByte(); dst[o + 1] = (v shr 8).toByte(); dst[o + 2] = (v shr 16).toByte(); dst[o + 3] = (v shr 24).toByte()
                    o += 4
                }
            }
        }
        return o
    }
}
