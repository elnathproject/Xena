package com.ciccarelli.xena

import com.beatofthedrum.wvdecoder.WavPackUtils
import com.ciccarelli.xena.formats.Pcm
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.DataInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The WavPack decoder gives back exactly the samples that were encoded, at their own resolution.
 * The files in resources/wavpack were made with ffmpeg from the raw little-endian samples next to
 * them (stereo, 44.1 kHz, 3000 frames): float with values above full scale, very quiet passages,
 * zeros and negative zeros; 32-bit integers with all 32 bits in use; 16-bit integers. The float and
 * 32-bit files carry the extra bitstream that the decoder must read to be lossless.
 */
class WavPackDecoderTest {
    private fun resource(name: String) = javaClass.classLoader!!.getResourceAsStream("wavpack/$name")!!

    private class Decoded(val samples: IntArray, val float: Boolean, val normExp: Int, val bytesPerSample: Int)

    private fun decode(name: String): Decoded {
        val wpc = WavPackUtils.WavpackOpenFileInput(DataInputStream(resource(name)))
        assertFalse(wpc.error_message, wpc.error)
        assertEquals(2, WavPackUtils.WavpackGetReducedChannels(wpc))
        val out = ArrayList<Int>()
        val buffer = IntArray(1024 * 2)
        while (true) {
            val frames = WavPackUtils.WavpackUnpackSamples(wpc, buffer, 1024).toInt()
            if (frames <= 0) break
            for (i in 0 until frames * 2) out.add(buffer[i])
        }
        return Decoded(out.toIntArray(), WavPackUtils.WavpackIsFloat(wpc), WavPackUtils.WavpackGetFloatNormExp(wpc), WavPackUtils.WavpackGetBytesPerSample(wpc))
    }

    private fun raw(name: String, bytes: Int): IntArray {
        val b = ByteBuffer.wrap(resource(name).readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        return IntArray(b.remaining() / bytes) { if (bytes == 2) b.short.toInt() else b.int }
    }

    @Test
    fun floatComesBackBitExact() {
        val d = decode("float.wv")
        assertTrue(d.float)
        assertEquals(127, d.normExp)
        val expected = raw("float.f32", 4)
        assertEquals(expected.size, d.samples.size)
        assertArrayEquals(expected, d.samples)
        // through the extractor's conversion, the bytes are those of the source
        val bytes = ByteArray(expected.size * 4)
        assertEquals(bytes.size, Pcm.convertFloats(d.samples, d.samples.size, 1f, bytes))
        assertArrayEquals(resource("float.f32").readBytes(), bytes)
        // and the test file really has what it says
        val values = expected.map { java.lang.Float.intBitsToFloat(it) }
        assertTrue(values.any { it > 1f })
        assertTrue(values.any { it != 0f && Math.abs(it) < 1e-15f })
        assertTrue(expected.any { it == Integer.MIN_VALUE }) // -0.0
    }

    @Test
    fun int32ComesBackBitExact() {
        val d = decode("int32.wv")
        assertFalse(d.float)
        assertEquals(4, d.bytesPerSample)
        val expected = raw("int32.s32", 4)
        assertArrayEquals(expected, d.samples)
        assertTrue(expected.any { it and 0xff != 0 && Math.abs(it.toLong()) > 1L shl 30 })
    }

    @Test
    fun int16StillComesBackBitExact() {
        val d = decode("int16.wv")
        assertFalse(d.float)
        assertEquals(2, d.bytesPerSample)
        assertArrayEquals(raw("int16.s16", 2), d.samples)
    }

    @Test
    fun floatScaleIsExact() {
        val src = intArrayOf(java.lang.Float.floatToRawIntBits(0.3f), java.lang.Float.floatToRawIntBits(-1.5f))
        val bytes = ByteArray(8)
        Pcm.convertFloats(src, 2, 0.5f, bytes)
        val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(0.15f, b.float, 0f)
        assertEquals(-0.75f, b.float, 0f)
    }
}
