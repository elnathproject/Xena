/*
 * Xena: Android music player for S3 and WebDAV.
 * Copyright (C) 2026 Elnath Project. GPL-3.0-or-later: see the LICENSE file.
 */
package com.ciccarelli.xena.info

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * Measurements of a whole track. Null where the track is too short for that measurement;
 * negative infinity for digital silence.
 */
data class Stats(
    /** Highest true peak of the channels, dBTP. */
    val truePeak: Double,
    /** Root mean square of all the samples, dBFS: a full-scale sine is −3.01. */
    val rms: Double,
    /** Highest momentary loudness (400 ms), LUFS. */
    val momentary: Double?,
    /** Highest short-term loudness (3 s), LUFS. */
    val shortTerm: Double?,
    /** Integrated loudness of the track, LUFS. */
    val integrated: Double?,
    /** Loudness range, LU. */
    val range: Double?,
)

/**
 * Loudness meter: ITU-R BS.1770-4 (K weighting, two gates, true peak), EBU Tech 3341 (momentary and
 * short-term) and EBU Tech 3342 (loudness range). Without Android classes, so it is covered by the
 * unit tests.
 *
 * The track is cut into steps of 100 ms: for each one only the weighted power is kept, and every
 * window (400 ms, 3 s) is the mean of its steps. An hour of music is 36,000 numbers.
 */
class Loudness(private val sampleRate: Int, private val channels: Int) {
    private val shelf = shelfFor(sampleRate)
    private val highPass = highPassFor(sampleRate)
    private val weights = weightsFor(channels)

    // two filter stages in series, two memories each, per channel
    private val z = DoubleArray(channels * 4)
    private val stepFrames = max(1, Math.round(sampleRate / 10.0).toInt())
    private var stepFill = 0
    private var stepSum = 0.0
    private var steps = DoubleArray(4096)
    private var stepCount = 0

    private var squares = 0.0
    private var frames = 0L

    // true peak: polyphase interpolator, its history doubled so that every read is contiguous
    private val phases = phasesFor(sampleRate)
    private val history = Array(channels) { FloatArray(TAPS * 2) }
    private var at = 0
    private var peak = 0f

    /** Frames measured so far. */
    val measuredFrames: Long get() = frames

    /** [count] frames of interleaved samples, full scale ±1. */
    fun add(samples: FloatArray, count: Int) {
        var i = 0
        for (f in 0 until count) {
            var weighted = 0.0
            for (c in 0 until channels) {
                val s = samples[i++]
                val x = s.toDouble()
                squares += x * x
                val k = c * 4
                val a = shelf.b0 * x + z[k]
                z[k] = shelf.b1 * x - shelf.a1 * a + z[k + 1]
                z[k + 1] = shelf.b2 * x - shelf.a2 * a
                val b = highPass.b0 * a + z[k + 2]
                z[k + 2] = highPass.b1 * a - highPass.a1 * b + z[k + 3]
                z[k + 3] = highPass.b2 * a - highPass.a2 * b
                weighted += weights[c] * b * b
                push(c, s)
            }
            at = if (at + 1 == TAPS) 0 else at + 1
            stepSum += weighted
            if (++stepFill == stepFrames) endStep()
        }
        frames += count
        // after the music the filters would go on with ever smaller numbers, very slow to compute
        for (n in z.indices) if (abs(z[n]) < 1e-30) z[n] = 0.0
    }

    private fun push(channel: Int, s: Float) {
        val h = history[channel]
        h[at] = s
        h[at + TAPS] = s
        val direct = abs(s)
        if (direct > peak) peak = direct
        for (phase in phases) {
            var sum = 0f
            var n = at + 1 // the oldest sample
            for (t in 0 until TAPS) sum += phase[t] * h[n++]
            val v = abs(sum)
            if (v > peak) peak = v
        }
    }

    private fun endStep() {
        if (stepCount == steps.size) steps = steps.copyOf(steps.size * 2)
        steps[stepCount++] = stepSum / stepFrames
        stepSum = 0.0
        stepFill = 0
    }

    /** To be called once, after the last samples. */
    fun result(): Stats {
        // the last samples are still in the interpolator
        repeat(TAPS) {
            for (c in 0 until channels) push(c, 0f)
            at = if (at + 1 == TAPS) 0 else at + 1
        }
        val momentary = windows(4)
        val shortTerm = windows(30)
        val total = frames * channels
        return Stats(
            truePeak = 20 * log10(peak.toDouble()),
            rms = if (total == 0L) Double.NEGATIVE_INFINITY else 10 * log10(squares / total),
            momentary = momentary.maxOrNull()?.let { lufs(it) },
            shortTerm = shortTerm.maxOrNull()?.let { lufs(it) },
            integrated = if (momentary.isEmpty()) null else integrated(momentary),
            range = if (shortTerm.isEmpty()) null else range(shortTerm),
        )
    }

    /** Mean power of every window of [size] steps, one every 100 ms. */
    private fun windows(size: Int): DoubleArray {
        if (stepCount < size) return DoubleArray(0)
        return DoubleArray(stepCount - size + 1) { start ->
            var sum = 0.0
            for (i in start until start + size) sum += steps[i]
            sum / size
        }
    }

    companion object {
        /** Samples used for each interpolated value. */
        private const val TAPS = 24

        private const val ABSOLUTE_GATE = -70.0

        private class Biquad(val b0: Double, val b1: Double, val b2: Double, val a1: Double, val a2: Double)

        private fun lufs(power: Double) = -0.691 + 10 * log10(power)

        private fun power(lufs: Double) = 10.0.pow((lufs + 0.691) / 10)

        /** Mean of the 400 ms windows above −70 LUFS and above 10 LU below their own mean. */
        private fun integrated(windows: DoubleArray): Double {
            val heard = windows.filter { it > power(ABSOLUTE_GATE) }
            if (heard.isEmpty()) return Double.NEGATIVE_INFINITY
            val gate = heard.average() * 0.1 // −10 LU
            return lufs(heard.filter { it > gate }.average())
        }

        /** From the 10th to the 95th percentile of the 3 s windows, above −70 LUFS and −20 LU. */
        private fun range(windows: DoubleArray): Double {
            val heard = windows.filter { it >= power(ABSOLUTE_GATE) }
            if (heard.isEmpty()) return 0.0
            val gate = heard.average() * 0.01 // −20 LU
            val sorted = heard.filter { it >= gate }.sorted()
            fun percentile(p: Double) = sorted[Math.round((sorted.size - 1) * p).toInt()]
            return lufs(percentile(0.95)) - lufs(percentile(0.10))
        }

        /*
         * The two K-weighting filters. BS.1770 gives their coefficients at 48 kHz only: these are
         * the analogue parameters behind them, which give the same filters at any sample rate.
         */
        private fun shelfFor(rate: Int): Biquad {
            val k = tan(PI * 1681.974450955533 / rate)
            val q = 0.7071752369554196
            val vh = 10.0.pow(3.999843853973347 / 20)
            val vb = vh.pow(0.4996667741545416)
            val a0 = 1 + k / q + k * k
            return Biquad(
                (vh + vb * k / q + k * k) / a0, 2 * (k * k - vh) / a0, (vh - vb * k / q + k * k) / a0,
                2 * (k * k - 1) / a0, (1 - k / q + k * k) / a0,
            )
        }

        private fun highPassFor(rate: Int): Biquad {
            val k = tan(PI * 38.13547087602444 / rate)
            val q = 0.5003270373238773
            val a0 = 1 + k / q + k * k
            return Biquad(1.0, -2.0, 1.0, 2 * (k * k - 1) / a0, (1 - k / q + k * k) / a0)
        }

        /**
         * Weight of each channel in the order of Android and WAV (front left and right, centre,
         * LFE, back, side): the LFE does not count, the surround channels count 1.41 times.
         */
        private fun weightsFor(channels: Int): DoubleArray = when (channels) {
            4 -> doubleArrayOf(1.0, 1.0, SURROUND, SURROUND)
            5 -> doubleArrayOf(1.0, 1.0, 1.0, SURROUND, SURROUND)
            6 -> doubleArrayOf(1.0, 1.0, 1.0, 0.0, SURROUND, SURROUND)
            7 -> doubleArrayOf(1.0, 1.0, 1.0, 0.0, 1.0, SURROUND, SURROUND)
            8 -> doubleArrayOf(1.0, 1.0, 1.0, 0.0, 1.0, 1.0, SURROUND, SURROUND)
            else -> DoubleArray(channels) { 1.0 }
        }

        private const val SURROUND = 1.41

        /**
         * Interpolation filters (windowed sinc) for the values between two samples: three up to
         * 48 kHz (4 times oversampling), one at 96 kHz, none from 176.4 kHz on, where the samples
         * are already close enough. The samples themselves are the remaining phase.
         */
        private fun phasesFor(rate: Int): Array<FloatArray> {
            val factor = if (rate < 80_000) 4 else if (rate < 160_000) 2 else 1
            return Array(factor - 1) { p ->
                val shift = (p + 1).toDouble() / factor
                val taps = DoubleArray(TAPS) { t ->
                    val x = t - (TAPS / 2 - 1) - shift // distance from the value wanted, in samples
                    val window = bessel(8.0 * sqrt(max(0.0, 1 - (x / (TAPS / 2)).pow(2)))) / bessel(8.0)
                    sinc(x) * window
                }
                val sum = taps.sum()
                FloatArray(TAPS) { (taps[it] / sum).toFloat() }
            }
        }

        private fun sinc(x: Double) = if (x == 0.0) 1.0 else sin(PI * x) / (PI * x)

        /** Modified Bessel function of order zero, for the Kaiser window. */
        private fun bessel(x: Double): Double {
            var sum = 1.0
            var term = 1.0
            for (k in 1..40) {
                term *= (x / 2 / k).pow(2)
                sum += term
            }
            return sum
        }
    }
}
