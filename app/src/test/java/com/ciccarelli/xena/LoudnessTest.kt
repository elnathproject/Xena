/*
 * Xena: Android music player for S3 and WebDAV.
 * Copyright (C) 2026 Elnath Project. GPL-3.0-or-later: see the LICENSE file.
 */
package com.ciccarelli.xena

import com.ciccarelli.xena.info.Loudness
import com.ciccarelli.xena.info.Stats
import kotlin.math.PI
import kotlin.math.pow
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Test signals of EBU Tech 3341 (loudness, true peak) and EBU Tech 3342 (loudness range). */
class LoudnessTest {
    /** A 1 kHz sine in phase on all the channels: pairs of peak level (dBFS) and seconds. */
    private fun tone(vararg parts: Pair<Double, Double>, rate: Int = 48000, channels: Int = 2, hz: Double = 1000.0): Stats {
        val meter = Loudness(rate, channels)
        var n = 0L
        for ((level, seconds) in parts) {
            val amplitude = 10.0.pow(level / 20)
            var left = (seconds * rate).toInt()
            while (left > 0) {
                val frames = minOf(left, 1000)
                val b = FloatArray(frames * channels)
                for (f in 0 until frames) {
                    val v = (amplitude * sin(2 * PI * hz * n++ / rate)).toFloat()
                    for (c in 0 until channels) b[f * channels + c] = v
                }
                meter.add(b, frames)
                left -= frames
            }
        }
        return meter.result()
    }

    @Test
    fun steadyToneAtEverySampleRate() {
        for (rate in intArrayOf(22050, 32000, 44100, 48000, 88200, 96000, 176400, 192000)) {
            val s = tone(-23.0 to 20.0, rate = rate)
            assertEquals("I at $rate", -23.0, s.integrated!!, 0.1)
            assertEquals("M at $rate", -23.0, s.momentary!!, 0.1)
            assertEquals("S at $rate", -23.0, s.shortTerm!!, 0.1)
            assertEquals("LRA at $rate", 0.0, s.range!!, 0.1)
            assertEquals("true peak at $rate", -23.0, s.truePeak, 0.1)
            assertEquals("RMS at $rate", -26.01, s.rms, 0.01)
        }
    }

    @Test
    fun gates() {
        // EBU Tech 3341, cases 3, 4 and 5
        assertEquals(-23.0, tone(-36.0 to 10.0, -23.0 to 60.0, -36.0 to 10.0).integrated!!, 0.1)
        assertEquals(-23.0, tone(-72.0 to 10.0, -36.0 to 10.0, -23.0 to 60.0, -36.0 to 10.0, -72.0 to 10.0).integrated!!, 0.1)
        assertEquals(-23.0, tone(-26.0 to 20.0, -20.0 to 20.1, -26.0 to 20.0).integrated!!, 0.1)
    }

    @Test
    fun loudnessRange() {
        // EBU Tech 3342, cases 1 to 4
        assertEquals(10.0, tone(-20.0 to 20.0, -30.0 to 20.0).range!!, 1.0)
        assertEquals(5.0, tone(-20.0 to 20.0, -15.0 to 20.0).range!!, 1.0)
        assertEquals(20.0, tone(-40.0 to 20.0, -20.0 to 20.0).range!!, 1.0)
        assertEquals(15.0, tone(-50.0 to 20.0, -35.0 to 20.0, -20.0 to 20.0, -35.0 to 20.0, -50.0 to 20.0).range!!, 1.0)
    }

    @Test
    fun loudestMoments() {
        val s = tone(-30.0 to 5.0, -20.0 to 0.5, -30.0 to 5.0)
        assertEquals(-20.0, s.momentary!!, 0.1)
        assertTrue(s.shortTerm!! < -25 && s.shortTerm!! > -30)
    }

    @Test
    fun truePeakBetweenSamples() {
        // a sine at a quarter of the sample rate, sampled 45° away from its peaks: the samples
        // reach −3 dB of the real peak (EBU Tech 3341, tolerance +0.2 and −0.4 dB)
        for (rate in intArrayOf(44100, 48000, 96000)) {
            val meter = Loudness(rate, 1)
            val b = FloatArray(rate) { (0.5 * sin(PI / 2 * it + PI / 4)).toFloat() }
            // faded in, so that the start is not a click with peaks of its own
            for (i in 0 until 2000) b[i] *= i / 2000f
            for (i in 0 until 2000) b[b.size - 1 - i] *= i / 2000f
            meter.add(b, b.size)
            assertEquals("at $rate", -6.02, meter.result().truePeak, 0.1)
        }
    }

    @Test
    fun channels() {
        // one channel counts half of two; the LFE (fourth of six) does not count at all
        assertEquals(-26.0, tone(-23.0 to 5.0, channels = 1).integrated!!, 0.1)
        val meter = Loudness(48000, 6)
        val b = FloatArray(48000 * 6)
        for (f in 0 until 48000) b[f * 6 + 3] = (0.5 * sin(2 * PI * 1000 * f / 48000)).toFloat()
        meter.add(b, 48000)
        val s = meter.result()
        assertEquals(Double.NEGATIVE_INFINITY, s.integrated!!, 0.0)
        assertEquals(-6.02, s.truePeak, 0.1)
    }

    @Test
    fun shortAndSilentTracks() {
        val short = tone(-23.0 to 1.0)
        assertNotNull(short.momentary)
        assertNotNull(short.integrated)
        assertNull(short.shortTerm)
        assertNull(short.range)
        val click = tone(-23.0 to 0.2)
        assertNull(click.momentary)
        assertNull(click.integrated)
        val meter = Loudness(44100, 2)
        meter.add(FloatArray(44100 * 2 * 4), 44100 * 4)
        val silence = meter.result()
        assertEquals(Double.NEGATIVE_INFINITY, silence.rms, 0.0)
        assertEquals(Double.NEGATIVE_INFINITY, silence.truePeak, 0.0)
        assertEquals(Double.NEGATIVE_INFINITY, silence.integrated!!, 0.0)
        assertEquals(0.0, silence.range!!, 0.0)
    }

    @Test
    fun curveFollowsTheTrack() {
        // the loudest part from 60 to 80 s of 100
        val c = tone(-30.0 to 60.0, -10.0 to 20.0, -30.0 to 20.0).curve!!
        assertEquals(240, c.levels.size)
        fun at(seconds: Double) = c.levels[(seconds / 100 * 240).toInt()]
        assertEquals(-30.0, at(0.0), 0.1)
        assertEquals(-30.0, at(55.0), 0.1)
        assertEquals(-10.0, at(70.0), 0.1)
        assertEquals(-30.0, at(85.0), 0.1)
        assertEquals(-30.0, c.levels.last(), 0.1)
        assertTrue("peak at ${c.peakAt}", c.peakAt in 0.599..0.801)
        // short ones: no more points than steps, and none below 3 s
        assertEquals(50, tone(-20.0 to 5.0).curve!!.levels.size)
        assertNull(tone(-20.0 to 2.0).curve)
    }

    @Test
    fun liveValues() {
        val meter = Loudness(48000, 2, truePeak = false)
        assertNull(meter.momentary)
        fun play(level: Double, seconds: Double) {
            val a = 10.0.pow(level / 20)
            repeat((seconds * 100).toInt()) { k ->
                val b = FloatArray(960) { (a * sin(2 * PI * 1000 * (k * 480 + it / 2) / 48000)).toFloat() }
                meter.add(b, 480)
            }
        }
        play(-20.0, 1.0)
        assertEquals(-20.0, meter.momentary!!, 0.1)
        assertNull(meter.shortTerm)
        play(-20.0, 4.0)
        play(-35.0, 4.0)
        assertEquals(-35.0, meter.momentary!!, 0.1)
        assertEquals(-35.0, meter.shortTerm!!, 0.1)
        assertEquals(-20.0, meter.topMomentary!!, 0.1)
        assertEquals(-20.0, meter.topShortTerm!!, 0.1)
        val (integrated, range) = meter.soFar()
        val whole = meter.result()
        assertEquals(whole.integrated!!, integrated!!, 1e-9)
        assertEquals(whole.range!!, range!!, 1e-9)
    }
}
