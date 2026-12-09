/*
 * Xena: Android music player for S3 and WebDAV.
 * Copyright (C) 2026 Elnath Project. GPL-3.0-or-later: see the LICENSE file.
 */
package com.ciccarelli.xena

import com.ciccarelli.xena.spectrum.Channel
import com.ciccarelli.xena.spectrum.Note
import com.ciccarelli.xena.spectrum.SampleRing
import com.ciccarelli.xena.spectrum.Smoothing
import com.ciccarelli.xena.spectrum.SpectrumAnalyzer
import com.ciccarelli.xena.spectrum.SpectrumPoints
import com.ciccarelli.xena.spectrum.Speed
import com.ciccarelli.xena.spectrum.StereoMeter
import com.ciccarelli.xena.spectrum.Weighting
import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpectrumTest {
    private val points = SpectrumPoints(600)

    private fun sine(n: Int, hz: Double, amplitude: Double, rate: Int, phase: Double = 0.0) =
        FloatArray(n) { (amplitude * sin(2 * PI * hz * it / rate + phase)).toFloat() }

    private fun db(power: Float) = 10 * log10(power.toDouble())

    private fun measure(l: FloatArray, r: FloatArray, channel: Channel, rate: Int = 48000) =
        SpectrumAnalyzer(rate).also { it.add(l, r, channel, Speed.DEFAULT, 1 / 60.0) }

    @Test
    fun sizes() {
        assertEquals(8192, SpectrumAnalyzer.sizeFor(44100))
        assertEquals(8192, SpectrumAnalyzer.sizeFor(48000))
        assertEquals(16384, SpectrumAnalyzer.sizeFor(96000))
        assertEquals(32768, SpectrumAnalyzer.sizeFor(192000))
    }

    @Test
    fun fullScaleSineIsZeroDbAtItsFrequency() {
        for (rate in intArrayOf(44100, 48000, 96000, 192000)) {
            val n = SpectrumAnalyzer.sizeFor(rate)
            val hz = 171.0 * rate / n
            val s = sine(n, hz, 1.0, rate)
            val a = measure(s, s, Channel.STEREO, rate)
            val top = a.peak.indices.maxByOrNull { a.peak[it] }!!
            assertEquals(171, top)
            assertEquals(0.0, db(a.peak[top]), 0.01)
            assertEquals(0.0, db(a.rms[top]), 0.01)
            assertTrue("far from the tone", db(a.peak[1000]) < -100)
        }
    }

    @Test
    fun channels() {
        val n = 8192
        val hz = 171.0 * 48000 / n
        val tone = sine(n, hz, 0.5, 48000)
        val silence = FloatArray(n)
        val opposite = FloatArray(n) { -tone[it] }
        fun level(l: FloatArray, r: FloatArray, c: Channel) = db(measure(l, r, c).peak[171].coerceAtLeast(1e-12f))
        assertEquals(-6.02, level(tone, silence, Channel.LEFT), 0.01)
        assertTrue(level(tone, silence, Channel.RIGHT) < -100)
        assertEquals(-9.03, level(tone, silence, Channel.STEREO), 0.01)
        assertEquals(-12.04, level(tone, silence, Channel.MID), 0.01)
        assertEquals(-12.04, level(tone, silence, Channel.SIDE), 0.01)
        assertEquals(-6.02, level(tone, tone, Channel.MID), 0.01)
        assertTrue(level(tone, tone, Channel.SIDE) < -100)
        assertTrue(level(tone, opposite, Channel.MID) < -100)
        assertEquals(-6.02, level(tone, opposite, Channel.SIDE), 0.01)
    }

    @Test
    fun speeds() {
        val n = 8192
        val tone = sine(n, 171.0 * 48000 / n, 1.0, 48000)
        val silence = FloatArray(n)
        for (speed in Speed.values()) {
            val a = SpectrumAnalyzer(48000)
            a.add(tone, tone, Channel.STEREO, speed, 1 / 60.0)
            repeat(60) { a.add(silence, silence, Channel.STEREO, speed, 1 / 60.0) }
            // after one second: the fall of the peak, or that of the average where it is slower
            val average = if (speed == Speed.INFINITE) -100.0 else -10 / Math.log(10.0) / speed.averageSeconds
            assertEquals("$speed", maxOf(-speed.fallDb, average), db(a.peak[171]), 0.05)
            for (k in a.peak.indices) assertTrue("$speed, bin $k", a.peak[k] >= a.rms[k])
            if (speed == Speed.INFINITE) assertEquals(10 * log10(1 / 61.0), db(a.rms[171]), 0.05)
            a.reset()
            a.add(silence, silence, Channel.STEREO, speed, 1 / 60.0)
            assertTrue(a.peak[171] < 1e-12)
        }
    }

    /** White noise has the same power in every bin: the smoothing must not tilt or shift it. */
    @Test
    fun smoothingKeepsTheLevel() {
        val flat = FloatArray(4097) { 0.001f }
        for (s in Smoothing.values()) {
            val levels = points.levels(flat, 48000.0 / 8192, s, Weighting.NONE)
            for (i in levels.indices) assertEquals("$s at ${points.hz[i]}", -30f, levels[i], 0.02f)
        }
    }

    @Test
    fun smoothingWidensATone() {
        val power = FloatArray(4097)
        power[171] = 1f // 1002 Hz
        fun width(s: Smoothing): Double { // in octaves, half power
            val l = points.levels(power, 48000.0 / 8192, s, Weighting.NONE)
            val top = l.max()
            return l.count { it > top - 3.01f } * (Math.log(1000.0) / Math.log(2.0)) / 599
        }
        assertEquals(1.0, width(Smoothing.OCTAVE), 0.15)
        assertEquals(1 / 3.0, width(Smoothing.THIRD), 0.06)
        assertEquals(1 / 6.0, width(Smoothing.SIXTH), 0.04)
        assertEquals(0f, points.levels(power, 48000.0 / 8192, Smoothing.RAW, Weighting.NONE).max(), 0.01f)
    }

    @Test
    fun humanWidthIsTheErb() {
        // 24.7 × (4.37 × 1 + 1) = 132.6 Hz at 1 kHz
        assertEquals(Math.log(1066.3 / 933.7) / Math.log(2.0), Smoothing.HUMAN.width(1000.0), 0.001)
        assertTrue(Smoothing.HUMAN.width(50.0) > Smoothing.HUMAN.width(5000.0))
    }

    @Test
    fun weightings() {
        assertEquals(0.0, Weighting.SLOPE_4_5.db(1000.0), 1e-9)
        assertEquals(4.5, Weighting.SLOPE_4_5.db(2000.0), 1e-9)
        assertEquals(-3.0, Weighting.SLOPE_3.db(500.0), 1e-9)
        assertEquals(0.0, Weighting.K.db(1000.0), 0.02)
        assertEquals(3.3, Weighting.K.db(10000.0), 0.15)
        assertTrue(Weighting.K.db(20.0) < -12)
    }

    @Test
    fun nothingBeyondHalfTheSampleRate() {
        val levels = points.levels(FloatArray(1025) { 1f }, 22050.0 / 2048, Smoothing.SIXTH, Weighting.NONE)
        assertEquals(SpectrumPoints.FLOOR_DB, levels.last(), 0f)
        assertEquals(0f, levels.first(), 0.01f)
    }

    @Test
    fun correlationByFrequency() {
        val n = 8192
        val random = Random(1)
        val noise = FloatArray(n) { (random.nextGaussian() * 0.1).toFloat() }
        val other = FloatArray(n) { (random.nextGaussian() * 0.1).toFloat() }
        fun at(l: FloatArray, r: FloatArray) = points.correlation(measure(l, r, Channel.STEREO), Smoothing.OCTAVE)
        at(noise, noise).forEach { assertEquals(1f, it, 1e-3f) }
        at(noise, FloatArray(n) { -0.3f * noise[it] }).forEach { assertEquals(-1f, it, 1e-3f) }
        assertEquals(0f, at(noise, other)[500], 0.15f)
        at(noise, FloatArray(n)).forEach { assertEquals(0f, it, 1e-3f) }
        at(FloatArray(n), FloatArray(n)).forEach { assertTrue(it.isNaN()) }
    }

    private fun meter(l: FloatArray, r: FloatArray, rate: Int = 48000): StereoMeter {
        val m = StereoMeter(rate)
        for (from in l.indices step 800) {
            val to = minOf(from + 800, l.size)
            m.add(l.copyOfRange(from, to), r.copyOfRange(from, to), to - from)
        }
        return m
    }

    @Test
    fun meterLevels() {
        // the samples of this tone are 3 dB below its real peak
        val tone = sine(96000, 12000.0, 0.5, 48000, PI / 4)
        val m = meter(tone, FloatArray(96000) { tone[it] / 2 })
        assertEquals(-6.0f, m.left.peak, 0.2f)
        assertEquals(-12.0f, m.right.peak, 0.2f)
        assertEquals(-9.0f, m.left.rms, 0.1f)
        assertTrue(m.left.top >= m.left.held && m.left.held >= m.left.peak)
        assertEquals(1f, m.correlation, 1e-3f)
        // two seconds of silence: the peak falls by 40 dB, the highest one stays until the reset
        val top = m.left.top
        repeat(120) { m.add(FloatArray(800), FloatArray(800), 800) }
        assertEquals(-46.0f, m.left.peak, 1f)
        assertEquals(top, m.left.top, 0f)
        m.resetTop()
        assertTrue(m.left.top < -100)
    }

    @Test
    fun directions() {
        fun loudest(l: Double, r: Double): Int {
            val tone = sine(24000, 440.0, 0.5, 48000)
            val s = meter(FloatArray(24000) { (l * tone[it]).toFloat() }, FloatArray(24000) { (r * tone[it]).toFloat() }).spread()
            assertEquals(1f, s.max(), 1e-6f)
            return s.indices.maxByOrNull { s[it] }!! * 3 - 90
        }
        assertEquals(0, loudest(1.0, 1.0))
        assertEquals(-45, loudest(1.0, 0.0))
        assertEquals(45, loudest(0.0, 1.0))
        assertEquals(-90, loudest(1.0, -1.0))
        assertEquals(0f, StereoMeter(48000).spread().max(), 0f)
        assertTrue(StereoMeter(48000).correlation.isNaN())
    }

    /** The value of every sample is its own time, so a window says where it was read. */
    @Test
    fun ringReadsByTime() {
        val ring = SampleRing(48000)
        fun write(from: Int, frames: Int, timeUs: Long, rate: Int = 48000) =
            ring.write(FloatArray(frames * 2) { (from + it / 2) * if (it % 2 == 0) 1f else -1f }, frames, 2, rate, timeUs)
        assertNull(ring.find(0))
        var at = 1_000_000L
        for (i in 0 until 30) {
            write(i * 480, 480, at + if (i % 2 == 0) 3 else 0) // the times of a decoder are rounded
            at += 10_000
        }
        val m = ring.find(1_100_000)!!
        assertEquals(48000, m.rate)
        val l = FloatArray(100)
        val r = FloatArray(100)
        assertTrue(ring.read(m, m.frame - 50, 100, l, r))
        assertEquals(4750f, l[0], 1f)
        assertEquals(-l[99], r[99], 0f)
        assertNull("before the first sample", ring.find(999_000))
        assertNull("not given to the output yet", ring.find(1_400_000))
        // a track with another sample rate: the two sounds do not mix
        write(0, 4410, 1_300_000, 44100)
        val next = ring.find(1_300_100)!!
        assertEquals(44100, next.rate)
        assertTrue(ring.read(next, next.frame - 50, 100, l, r))
        assertEquals(0f, l[0], 0f)
        assertTrue(l[99] > 0f)
        assertEquals(48000, ring.find(1_299_000)!!.rate)
        // a full turn: what was overwritten is gone
        for (i in 0 until 12) write(0, 4410, 1_400_000L + i * 100_000, 44100)
        assertNull(ring.find(1_100_000))
        assertFalse(ring.read(m, m.frame, 100, l, r))
        assertNotNull(ring.find(2_500_000))
        ring.clear()
        assertNull(ring.find(2_500_000))
    }

    @Test
    fun notes() {
        assertEquals(Note("A4", 0), Note.of(440.0))
        assertEquals(Note("C4", 0), Note.of(261.6256))
        assertEquals("E1", Note.of(41.2).name)
        assertEquals("B5", Note.of(1000.0).name)
        assertTrue(abs(Note.of(1000.0).cents - 21) <= 1)
    }
}
