package com.ciccarelli.xena

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import com.ciccarelli.xena.eq.AutoEq
import com.ciccarelli.xena.eq.EqChain
import com.ciccarelli.xena.eq.EqProcessor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.log10
import kotlin.math.sin

/**
 * The correction on real samples: what comes out of the processor must be louder or quieter by the
 * gain of the AutoEq curve at that frequency, plus the preamp; each channel on its own.
 */
class EqProcessorTest {
    // Sennheiser HD 600 by oratory1990, as published by AutoEq.
    private val hd600 = AutoEq.parseParametric(
        """
        Preamp: -6.3 dB
        Filter 1: ON LSC Fc 105 Hz Gain 6.5 dB Q 0.70
        Filter 2: ON PK Fc 125 Hz Gain -2.7 dB Q 0.55
        Filter 3: ON PK Fc 8445 Hz Gain 3.3 dB Q 1.61
        Filter 4: ON PK Fc 522 Hz Gain 0.7 dB Q 1.02
        Filter 5: ON PK Fc 1298 Hz Gain -1.2 dB Q 2.14
        Filter 6: ON HSC Fc 10000 Hz Gain -3.1 dB Q 0.70
        Filter 7: ON PK Fc 3158 Hz Gain -1.8 dB Q 3.67
        Filter 8: ON PK Fc 2166 Hz Gain 0.9 dB Q 3.32
        Filter 9: ON PK Fc 6639 Hz Gain 2.2 dB Q 5.82
        Filter 10: ON PK Fc 5433 Hz Gain -1.2 dB Q 5.70
        """.trimIndent(),
    )

    private val rate = 48_000

    /** One second of a sine at [f] Hz, amplitude [a], on the left; silence on the right. */
    private fun tone(f: Double, a: Double): ByteBuffer {
        val b = ByteBuffer.allocateDirect(rate * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until rate) {
            b.putShort(Math.round(a * 32767 * sin(2 * PI * f * i / rate)).toShort())
            b.putShort(0)
        }
        b.flip()
        return b
    }

    private fun run(p: EqProcessor, input: ByteBuffer): ShortArray {
        p.queueInput(input)
        val out = p.output.order(ByteOrder.LITTLE_ENDIAN)
        return ShortArray(out.remaining() / 2) { out.short }
    }

    /** Level in dB of one channel of interleaved stereo, without the first 0.2 s (the filters settle). */
    private fun level(s: ShortArray, channel: Int): Double {
        var sum = 0.0
        var n = 0
        for (i in (rate / 5) until s.size / 2) {
            val v = s[2 * i + channel] / 32768.0
            sum += v * v
            n++
        }
        return 10 * log10(sum / n + 1e-30)
    }

    private fun configured(eq: AutoEq.Eq?) = EqProcessor().apply {
        setEq(eq)
        configure(AudioProcessor.AudioFormat(rate, 2, C.ENCODING_PCM_16BIT))
        flush()
    }

    @Test
    fun theCurveIsAppliedToTheSound() {
        for (f in listOf(60.0, 1000.0, 8445.0)) {
            val plain = run(configured(null), tone(f, 0.25))
            val corrected = run(configured(hd600), tone(f, 0.25))
            val expected = hd600.preampDb + hd600.filters.sumOf { AutoEq.biquad(it, rate.toDouble())!!.gainDb(f, rate.toDouble()) }
            assertEquals("gain at $f Hz", expected, level(corrected, 0) - level(plain, 0), 0.05)
            assertTrue("the right channel stays silent at $f Hz", level(corrected, 1) < -120)
        }
    }

    @Test
    fun withoutCorrectionTheSamplesPassUnchanged() {
        val input = tone(440.0, 0.5)
        val copy = ShortArray(input.remaining() / 2) { input.getShort(2 * it) }
        val p = configured(null)
        assertTrue(p.isActive)
        assertTrue(copy.contentEquals(run(p, input)))
    }

    @Test
    fun aNewChoiceIsHeardAtTheNextBuffer() {
        val p = configured(null)
        run(p, tone(60.0, 0.25))
        p.setEq(hd600)
        val corrected = run(p, tone(60.0, 0.25))
        val plain = run(configured(null), tone(60.0, 0.25))
        val expected = hd600.preampDb + hd600.filters.sumOf { AutoEq.biquad(it, rate.toDouble())!!.gainDb(60.0, rate.toDouble()) }
        assertEquals(expected, level(corrected, 0) - level(plain, 0), 0.05)
    }

    @Test
    fun otherEncodingsAreNotTouched() {
        // Media3 turns every other PCM format into 16 bits before this processor: it must say so
        val p = EqProcessor().apply { setEq(hd600) }
        val f = p.configure(AudioProcessor.AudioFormat(rate, 2, C.ENCODING_PCM_FLOAT))
        assertEquals(AudioProcessor.AudioFormat.NOT_SET, f)
        assertTrue(!p.isActive)
    }

    @Test
    fun theFloatingPointPathHasTheSameCurveWithoutSteps() {
        // the lossless files: double precision in, floating point out, no rounding to 16 bits
        for (f in listOf(60.0, 1000.0, 8445.0)) {
            val chain = EqChain().apply { eq = hd600 }
            assertTrue(chain.prepare(rate, 1))
            var inPower = 0.0
            var outPower = 0.0
            for (i in 0 until rate) {
                val x = 1e-4 * sin(2 * PI * f * i / rate) // −80 dBFS: below the last bits of 16-bit audio
                val y = chain.filter(x, 0).toFloat().toDouble()
                if (i >= rate / 5) {
                    inPower += x * x
                    outPower += y * y
                }
            }
            val expected = hd600.preampDb + hd600.filters.sumOf { AutoEq.biquad(it, rate.toDouble())!!.gainDb(f, rate.toDouble()) }
            assertEquals("gain at $f Hz", expected, 10 * log10(outPower / inPower), 0.01)
        }
        assertTrue(!EqChain().prepare(rate, 2)) // no correction chosen
    }

    @Test
    fun theDitherKeepsSilenceAndAddsNoOffset() {
        val p = configured(hd600)
        val silence = ByteBuffer.allocateDirect(rate * 4).order(ByteOrder.LITTLE_ENDIAN)
        silence.position(silence.capacity()).flip()
        assertTrue(run(p, silence).all { it.toInt() == 0 })
        // a quiet tone: on average the output is centred on zero, as the input
        val out = run(configured(hd600), tone(1000.0, 0.001))
        val mean = (rate / 5 until out.size / 2).sumOf { out[2 * it].toDouble() } / (out.size / 2 - rate / 5)
        assertTrue("mean $mean", kotlin.math.abs(mean) < 0.05)
    }
}
