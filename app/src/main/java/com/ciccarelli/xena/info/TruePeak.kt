/*
 * Xena: Android music player for S3 and WebDAV.
 * Copyright (C) 2026 Elnath Project. GPL-3.0-or-later: see the LICENSE file.
 */
package com.ciccarelli.xena.info

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * True peak of one channel (ITU-R BS.1770-4, annex 2): the highest level also between one sample
 * and the next, with a polyphase interpolator.
 */
class TruePeak(sampleRate: Int) {
    private val phases = phasesFor(sampleRate)
    private val history = FloatArray(TAPS * 2) // doubled, so that every read is contiguous
    private var at = 0

    /** The next sample; returns the highest absolute value around it. */
    fun push(s: Float): Float {
        history[at] = s
        history[at + TAPS] = s
        var peak = abs(s)
        for (phase in phases) {
            var sum = 0f
            var n = at + 1 // the oldest sample
            for (t in 0 until TAPS) sum += phase[t] * history[n++]
            val v = abs(sum)
            if (v > peak) peak = v
        }
        at = if (at + 1 == TAPS) 0 else at + 1
        return peak
    }

    companion object {
        /** Samples used for each interpolated value. */
        const val TAPS = 24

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
