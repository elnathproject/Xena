package com.ciccarelli.xena

import com.ciccarelli.xena.formats.Pcm
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

/** AIFF header and sample conversions, WavPack sample conversions. */
class PcmTest {
    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

    @Test
    fun sampleRatesAsExtended80() {
        assertEquals(44100.0, Pcm.extended80(bytes(0x40, 0x0E, 0xAC, 0x44, 0, 0, 0, 0, 0, 0), 0), 0.0)
        assertEquals(48000.0, Pcm.extended80(bytes(0x40, 0x0E, 0xBB, 0x80, 0, 0, 0, 0, 0, 0), 0), 0.0)
        assertEquals(96000.0, Pcm.extended80(bytes(0x40, 0x0F, 0xBB, 0x80, 0, 0, 0, 0, 0, 0), 0), 0.0)
    }

    /** COMM: 2 channels, 1000 frames, [bits] bits, 44100 Hz, then the AIFF-C compression type. */
    private fun comm(bits: Int, type: String? = null): ByteArray {
        val base = bytes(0, 2, 0, 0, 0x03, 0xE8, 0, bits, 0x40, 0x0E, 0xAC, 0x44, 0, 0, 0, 0, 0, 0)
        return if (type == null) base else base + type.toByteArray(Charsets.ISO_8859_1) + bytes(0)
    }

    @Test
    fun commChunk() {
        assertEquals(Pcm.Aiff(2, 1000, 16, 44100, Pcm.Kind.INT_BE), Pcm.parseComm(comm(16), aifc = false))
        assertEquals(Pcm.Kind.INT_LE, Pcm.parseComm(comm(16, "sowt"), aifc = true).kind)
        assertEquals(Pcm.Kind.FLOAT_BE, Pcm.parseComm(comm(32, "fl32"), aifc = true).kind)
        val a24 = Pcm.parseComm(comm(24), aifc = false)
        assertEquals(6, a24.blockAlign)
        assertEquals(Pcm.Out(3, false), a24.out)
    }

    @Test(expected = Pcm.Unsupported::class)
    fun compressedAifcIsRefused() {
        Pcm.parseComm(comm(16, "ima4"), aifc = true)
    }

    @Test
    fun bigEndianBecomesLittleEndian() {
        val a16 = Pcm.Aiff(1, 2, 16, 44100, Pcm.Kind.INT_BE)
        val out = ByteArray(4)
        assertEquals(4, Pcm.convertAiff(a16, bytes(0x12, 0x34, 0xAB, 0xCD), 4, out))
        assertArrayEquals(bytes(0x34, 0x12, 0xCD, 0xAB), out)

        val a24 = Pcm.Aiff(1, 1, 24, 44100, Pcm.Kind.INT_BE)
        val out24 = ByteArray(3)
        Pcm.convertAiff(a24, bytes(0x01, 0x02, 0x03), 3, out24)
        assertArrayEquals(bytes(0x03, 0x02, 0x01), out24)
    }

    @Test
    fun eightBitsBecomeSixteen() {
        val signed = Pcm.Aiff(1, 2, 8, 44100, Pcm.Kind.INT_BE)
        val out = ByteArray(4)
        assertEquals(4, Pcm.convertAiff(signed, bytes(0x7F, 0x80), 2, out))
        assertArrayEquals(bytes(0, 0x7F, 0, 0x80), out)
        val unsigned = Pcm.Aiff(1, 1, 8, 44100, Pcm.Kind.UNSIGNED_8)
        val out2 = ByteArray(2)
        Pcm.convertAiff(unsigned, bytes(0x80), 1, out2) // silence
        assertArrayEquals(bytes(0, 0), out2)
    }

    @Test
    fun littleEndianIsCopied() {
        val a = Pcm.Aiff(1, 2, 16, 44100, Pcm.Kind.INT_LE)
        val out = ByteArray(4)
        Pcm.convertAiff(a, bytes(1, 2, 3, 4), 4, out)
        assertArrayEquals(bytes(1, 2, 3, 4), out)
    }

    @Test
    fun doubleBecomesFloat() {
        val a = Pcm.Aiff(1, 1, 64, 44100, Pcm.Kind.DOUBLE_BE)
        val src = java.nio.ByteBuffer.allocate(8).putDouble(0.5).array()
        val out = ByteArray(4)
        assertEquals(4, Pcm.convertAiff(a, src, 8, out))
        assertEquals(0.5f, java.nio.ByteBuffer.wrap(out).order(java.nio.ByteOrder.LITTLE_ENDIAN).float, 0f)
    }

    @Test
    fun wavPackIntsToBytes() {
        val out = ByteArray(8)
        assertEquals(4, Pcm.convertInts(intArrayOf(0x1234, -2), 2, 2, out))
        assertArrayEquals(bytes(0x34, 0x12, 0xFE, 0xFF), out.copyOf(4))
        assertEquals(6, Pcm.convertInts(intArrayOf(0x123456, -1), 2, 3, out))
        assertArrayEquals(bytes(0x56, 0x34, 0x12, 0xFF, 0xFF, 0xFF), out.copyOf(6))
        assertEquals(2, Pcm.convertInts(intArrayOf(-128), 1, 1, out)) // 8 bits become 16
        assertArrayEquals(bytes(0x00, 0x80), out.copyOf(2))
    }
}
