/*
 * Xena: Android music player for S3 and WebDAV.
 * Copyright (C) 2026 Elnath Project. GPL-3.0-or-later: see the LICENSE file.
 */
package com.ciccarelli.xena

import androidx.media3.common.C
import com.ciccarelli.xena.info.BitDepth
import com.ciccarelli.xena.info.FileTags
import com.ciccarelli.xena.info.FlacHeader
import com.ciccarelli.xena.info.Samples
import com.ciccarelli.xena.info.Tag
import com.ciccarelli.xena.info.Tags
import com.ciccarelli.xena.info.TrackInfo
import com.ciccarelli.xena.info.Trim
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The parts of the track info that do not need Android: samples, bit depth, tags. */
class TrackInfoTest {
    private fun bytes(vararg b: Int) = ByteArray(b.size) { b[it].toByte() }

    private fun floats(encoding: Int, vararg b: Int): List<Float> {
        val out = FloatArray(16)
        val n = Samples.toFloat(ByteBuffer.wrap(bytes(*b)), encoding, out)
        return out.take(n)
    }

    @Test
    fun samplesToFloat() {
        assertEquals(listOf(-1f, 0f, 0.5f), floats(C.ENCODING_PCM_8BIT, 0, 128, 192))
        assertEquals(listOf(-1f, 0.5f), floats(C.ENCODING_PCM_16BIT, 0, 0x80, 0, 0x40))
        assertEquals(listOf(-1f, 0.5f), floats(C.ENCODING_PCM_16BIT_BIG_ENDIAN, 0x80, 0, 0x40, 0))
        assertEquals(listOf(-1f, 0.5f, -1 / 8388608f), floats(C.ENCODING_PCM_24BIT, 0, 0, 0x80, 0, 0, 0x40, 0xff, 0xff, 0xff))
        assertEquals(listOf(0.5f), floats(C.ENCODING_PCM_24BIT_BIG_ENDIAN, 0x40, 0, 0))
        assertEquals(listOf(-1f, 0.5f), floats(C.ENCODING_PCM_32BIT, 0, 0, 0, 0x80, 0, 0, 0, 0x40))
        assertEquals(listOf(1f), floats(C.ENCODING_PCM_FLOAT, 0, 0, 0x80, 0x3f))
    }

    @Test
    fun samplesFromTheMiddleOfABuffer() {
        val b = ByteBuffer.wrap(bytes(9, 9, 0, 0x40, 9, 9))
        b.position(2).limit(4)
        val out = FloatArray(1)
        assertEquals(1, Samples.toFloat(b, C.ENCODING_PCM_16BIT, out))
        assertEquals(0.5f, out[0], 0f)
    }

    @Test
    fun encoderDelayAndPaddingAreTrimmed() {
        for (block in intArrayOf(1, 3, 7, 100)) {
            val got = mutableListOf<Float>()
            val trim = Trim(2, 5, 4) { s, frames -> for (i in 0 until frames * 2) got += s[i] }
            val all = FloatArray(40) { it.toFloat() } // 20 frames
            var f = 0
            while (f < 20) {
                val n = minOf(block, 20 - f)
                trim.add(all.copyOfRange(f * 2, (f + n) * 2), n)
                f += n
            }
            assertArrayEquals("blocks of $block", FloatArray(22) { 10f + it }, got.toFloatArray(), 0f)
        }
    }

    @Test
    fun bitDepth() {
        // STREAMINFO of a 20-bit stereo file at 96 kHz: rate (20 bits), channels − 1 (3), bits − 1 (5)
        val flac = ByteArray(42)
        val packed = (96000 shl 12) or (1 shl 9) or (19 shl 4)
        for (i in 0 until 4) flac[18 + i] = (packed shr (24 - 8 * i)).toByte()
        assertEquals(20, BitDepth.of("audio/flac", C.ENCODING_INVALID, flac))
        assertEquals(24, BitDepth.of("audio/flac", C.ENCODING_PCM_24BIT, null))
        assertEquals(24, BitDepth.of("audio/alac", -1, ByteArray(24).also { it[5] = 24 }))
        assertEquals(16, BitDepth.of("audio/raw", C.ENCODING_PCM_16BIT, null))
        assertEquals(0, BitDepth.of("audio/mpeg", -1, null))
    }

    @Test
    fun flacDuration() {
        val flac = join("fLaC", bytes(0, 0, 0, 34), ByteArray(34), ByteArray(22))
        val frames = 96000L * 60 * 60 * 15 // more than 32 bits
        val packed = (96000L shl 44) or (1L shl 41) or (23L shl 36) or frames
        for (i in 0 until 8) flac[18 + i] = (packed shr (56 - 8 * i)).toByte()
        assertEquals(54_000_000_000L, FlacHeader.durationUs(flac))
        assertEquals(0L, FlacHeader.durationUs(ByteArray(64)))
        assertEquals(0L, FlacHeader.durationUs(join("fLaC")))
    }

    @Test
    fun tagNames() {
        val tags = Tags.tidy(
            listOf(
                Tag("TSSE", "LAME"), Tag("iTunSMPB", "00 00"), Tag("TPE1", "Elm Quartet"), Tag("artist", "Mara Ollen"),
                Tag("ARTIST", "Elm Quartet"), Tag("TIT2", " Lantern\u0000"), Tag("TALB", ""), Tag("mood", "calm"),
            ),
        )
        assertEquals(
            listOf(Tag("TITLE", "Lantern"), Tag("ARTIST", "Elm Quartet; Mara Ollen"), Tag("ENCODER", "LAME"), Tag("MOOD", "calm")),
            tags,
        )
        assertTrue(Tags.tidy(listOf(Tag("LYRICS", "la ".repeat(1000)))).single().value.length <= 401)
    }

    private fun find(file: ByteArray) = FileTags(file.size.toLong()) { at, n ->
        file.copyOfRange(at.toInt(), minOf(at.toInt() + n, file.size))
    }.find()

    private fun le(v: Int) = bytes(v, v shr 8, v shr 16, v shr 24)
    private fun be(v: Int) = bytes(v shr 24, v shr 16, v shr 8, v)

    private fun join(vararg parts: Any) = ByteArrayOutputStream().apply {
        parts.forEach { write(if (it is String) it.toByteArray(Charsets.ISO_8859_1) else it as ByteArray) }
    }.toByteArray()

    private val id3 = join("ID3", bytes(3, 0, 0, 0, 0, 0, 20), ByteArray(20))

    @Test
    fun wavTags() {
        val info = join("INFO", "INAM", le(8), "Lantern\u0000", "IART", le(3), "Caf", bytes(0), "ICMT", le(4), "caf\u00e9")
        val wav = join("RIFF", le(0), "WAVE", "fmt ", le(16), ByteArray(16), "data", le(100_001), ByteArray(100_002), "LIST", le(info.size), info, "id3 ", le(30), id3)
        val found = find(wav)
        assertEquals(listOf(Tag("INAM", "Lantern"), Tag("IART", "Caf"), Tag("ICMT", "café")), found.tags)
        assertArrayEquals(id3, found.id3)
    }

    @Test
    fun aiffTags() {
        val aiff = join("FORM", be(0), "AIFF", "NAME", be(3), "abc", bytes(0), "SSND", be(50_000), ByteArray(50_000), "ID3 ", be(30), id3)
        val found = find(aiff)
        assertEquals(listOf(Tag("NAME", "abc").copy(key = "TITLE")), found.tags)
        assertArrayEquals(id3, found.id3)
    }

    private fun ape(): ByteArray {
        val cover = join("cover.jpg", bytes(0, 0xff, 0xd8), ByteArray(2998))
        val items = join(
            le(7), le(0), "Title", bytes(0), "Lantern",
            le(5), le(0), "Artist", bytes(0), "A", bytes(0), "\u00c3\u00a9", "B",
            le(cover.size), le(2), "Cover Art (Front)", bytes(0), cover,
        )
        return join(items, "APETAGEX", le(2000), le(items.size + 32), le(3), le(0), ByteArray(8))
    }

    @Test
    fun wavPackTags() {
        val expected = listOf(Tag("TITLE", "Lantern"), Tag("ARTIST", "A; éB"), Tag(Tags.COVER, "JPEG, 3 kB"))
        assertEquals(expected, Tags.tidy(find(join("wvpk", ByteArray(90_000), ape())).tags))
        val v1 = join("TAG", ByteArray(125))
        assertEquals(expected, Tags.tidy(find(join("wvpk", ByteArray(90_000), ape(), v1)).tags))
    }

    @Test
    fun bitrate() {
        fun variable(file: ByteArray) = FileTags(file.size.toLong()) { at, n ->
            file.copyOfRange(at.toInt(), minOf(at.toInt() + n, file.size))
        }.variableBitrate()
        // after an ID3 tag of 30,000 bytes (7 bits per byte) that mentions the other kind
        val tag = join("ID3", bytes(3, 0, 0, 0, 1, 0x6a, 0x30), "Info", ByteArray(29_996))
        assertEquals(true, variable(join(tag, bytes(0xff, 0xfb, 0x90, 0), ByteArray(32), "Xing", ByteArray(5000))))
        assertEquals(false, variable(join(bytes(0xff, 0xfb, 0x90, 0), ByteArray(32), "Info", ByteArray(5000))))
        assertEquals(null, variable(ByteArray(5000)))
        assertEquals(null, variable(ByteArray(3)))

        fun info(audio: Long, constant: Int) = TrackInfo("audio/mpeg", 44100, 2, 0, false, 0, audio + 1_000_000, audio, constant, false, emptyList())
        assertEquals(245_000L, info(7_350_000, 0).bitrate(240_000_000))
        assertEquals(320_000L, info(9_700_000, 320_000).bitrate(240_000_000))
        assertEquals(0L, info(9_700_000, 0).bitrate(0))
        assertEquals(3010L, find(join("wvpk", ByteArray(90_000), ape())).pictureBytes) // «cover.jpg», zero, 3000 bytes
    }

    @Test
    fun id3v1AndDamagedFiles() {
        val v1 = join("TAG", "Lantern".padEnd(30, '\u0000'), "Elm Quartet".padEnd(30, '\u0000'), ByteArray(30), "2025", ByteArray(28), bytes(0, 7, 0))
        val mp3 = ByteArray(1000)
        assertEquals(
            listOf(Tag("TITLE", "Lantern"), Tag("ARTIST", "Elm Quartet"), Tag("TRACKNUMBER", "7"), Tag("DATE", "2025")),
            Tags.tidy(find(join(mp3, v1)).tags),
        )
        assertEquals(emptyList<Tag>(), find(ByteArray(5)).tags)
        // sizes that point outside the file
        assertEquals(emptyList<Tag>(), find(join("RIFF", le(0), "WAVE", "LIST", le(-1), "INFO")).tags)
        assertEquals(emptyList<Tag>(), find(join(mp3, "APETAGEX", le(2000), le(Int.MAX_VALUE), le(3), le(0), ByteArray(8))).tags)
        val lying = join(le(Int.MAX_VALUE), le(0), "Title", bytes(0), "x")
        assertEquals(emptyList<Tag>(), find(join(mp3, lying, "APETAGEX", le(2000), le(lying.size + 32), le(9), le(0), ByteArray(8))).tags)
    }
}
