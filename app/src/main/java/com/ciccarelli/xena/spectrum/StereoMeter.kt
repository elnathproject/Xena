/*
 * Xena: Android music player for S3 and WebDAV.
 * Copyright (C) 2026 Elnath Project. GPL-3.0-or-later: see the LICENSE file.
 */
package com.ciccarelli.xena.spectrum

import com.ciccarelli.xena.info.TruePeak
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Levels of the two channels and their relation, from all the samples played, one after the other:
 * true peak and RMS of each channel, correlation, and how the sound is spread between left and
 * right. Without Android classes, so it is covered by the unit tests; used by one thread.
 */
class StereoMeter(val sampleRate: Int) {
    /** One channel of the peak meter, levels in dB. */
    class Level(
        /** True peak, falling [FALL_DB] dB per second. */
        val peak: Float,
        /** The highest true peak of the last [HOLD_SECONDS] seconds. */
        val held: Float,
        /** The highest true peak since the last reset. */
        val top: Float,
        /** Average of about 0.3 s; a full-scale sine is −3. */
        val rms: Float,
    )

    private inner class Side {
        private val interpolator = TruePeak(sampleRate)
        private var peak = 0f
        private var held = 0f
        private var heldFor = 0.0
        private var top = 0f
        var power = 0.0

        fun add(samples: FloatArray, count: Int, dt: Double, fresh: Double) {
            var block = 0f
            var sum = 0.0
            for (i in 0 until count) {
                block = max(block, interpolator.push(samples[i]))
                sum += samples[i].toDouble() * samples[i]
            }
            peak = max(block, peak * 10.0.pow(-FALL_DB * dt / 20).toFloat())
            heldFor += dt
            if (block >= held || heldFor > HOLD_SECONDS) {
                held = peak
                heldFor = 0.0
            }
            top = max(top, block)
            power += (sum / count - power) * fresh
        }

        fun forgetTop() {
            top = 0f
        }

        fun level() = Level(db(peak), db(held), db(top), (10 * log10(max(power, 1e-20))).toFloat())

        private fun db(v: Float) = (20 * log10(max(v, 1e-10f)))
    }

    private val leftSide = Side()
    private val rightSide = Side()
    private var common = 0.0
    private val directions = DoubleArray(DIRECTIONS)

    val left: Level get() = leftSide.level()
    val right: Level get() = rightSide.level()

    /** 1: the same signal on the two channels; 0: nothing in common; −1: opposite phase. NaN in silence. */
    val correlation: Float
        get() {
            val top = max(leftSide.power, rightSide.power)
            return when {
                top < 1e-11 -> Float.NaN
                minOf(leftSide.power, rightSide.power) < top * 1e-9 -> 0f
                else -> (common / sqrt(leftSide.power * rightSide.power)).toFloat().coerceIn(-1f, 1f)
            }
        }

    fun resetTop() {
        leftSide.forgetTop()
        rightSide.forgetTop()
    }

    /** The next [count] samples of each channel. */
    fun add(left: FloatArray, right: FloatArray, count: Int) {
        if (count == 0) return
        val dt = count.toDouble() / sampleRate
        val fresh = 1 - exp(-dt / AVERAGE_SECONDS)
        leftSide.add(left, count, dt, fresh)
        rightSide.add(right, count, dt, fresh)
        var both = 0.0
        for (d in directions.indices) directions[d] *= 1 - fresh
        for (i in 0 until count) {
            val l = left[i].toDouble()
            val r = right[i].toDouble()
            both += l * r
            val energy = l * l + r * r
            if (energy > 1e-12) directions[directionOf(l, r)] += energy / count * fresh
        }
        common += (both / count - common) * fresh
    }

    /**
     * How loud each direction is, from −[RANGE_DB] dB (0) to the loudest one (1); all zeros in
     * silence. They go from −90° (the first) towards +90°, which is the first again: −45° is the
     * left channel alone, 0° the centre, 45° the right one alone, and beyond them the two channels
     * are in opposite phase.
     */
    fun spread(): FloatArray {
        // the edges meet: −90° and +90° are the same sound, equal and opposite on the two channels
        val n = DIRECTIONS
        val soft = DoubleArray(n) { (directions[(it + n - 1) % n] + 2 * directions[it] + directions[(it + 1) % n]) / 4 }
        val top = soft.max()
        if (top < 1e-10) return FloatArray(n)
        return FloatArray(n) { (1 + 10 * log10(max(soft[it] / top, 1e-12)) / RANGE_DB).toFloat().coerceAtLeast(0f) }
    }

    companion object {
        const val DIRECTIONS = 60 // one every 3°
        const val RANGE_DB = 36.0
        const val FALL_DB = 20.0
        const val HOLD_SECONDS = 1.5
        private const val AVERAGE_SECONDS = 0.3

        /** Which of the [DIRECTIONS] a pair of samples belongs to. */
        fun directionOf(left: Double, right: Double): Int {
            var mid = left + right
            var side = right - left
            if (mid < 0) {
                mid = -mid
                side = -side
            }
            val degrees = atan2(side, mid) * 180 / PI
            return Math.round((degrees + 90) / 180 * DIRECTIONS).toInt() % DIRECTIONS
        }
    }
}
