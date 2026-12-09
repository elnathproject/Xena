/*
 * Xena: Android music player for S3 and WebDAV.
 * Copyright (C) 2026 Elnath Project. GPL-3.0-or-later: see the LICENSE file.
 */
package com.ciccarelli.xena.spectrum

import com.ciccarelli.xena.info.Loudness
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** Which curves are drawn. */
enum class Curves { BOTH, PEAK, RMS }

/**
 * How fast the curves move: how many dB per second the peaks fall, and over how many seconds the
 * RMS is averaged. INFINITE keeps the highest peaks and the average since the last reset.
 */
enum class Speed(val fallDb: Double, val averageSeconds: Double) {
    FAST(40.0, 0.1),
    DEFAULT(20.0, 0.3),
    GENTLE(10.0, 1.0),
    SLOW(4.0, 3.0),
    INFINITE(0.0, 0.0),
}

/**
 * Width of the band averaged around each frequency. HUMAN is the resolution of the ear: the
 * equivalent rectangular bandwidth (ERB) of Glasberg and Moore, 1990.
 */
enum class Smoothing(val octaves: Double) {
    RAW(0.0),
    OCTAVE(1.0),
    THIRD(1 / 3.0),
    SIXTH(1 / 6.0),
    TWELFTH(1 / 12.0),
    HUMAN(0.0),
    ;

    /** The width at [hz], in octaves; 0: no smoothing. */
    fun width(hz: Double): Double = when (this) {
        HUMAN -> {
            val half = 24.7 * (4.37 * hz / 1000 + 1) / 2
            log2((hz + half) / max(hz - half, hz / 4))
        }
        else -> octaves
    }
}

/** Tilt of the graph, 0 dB at 1 kHz: dB per octave, or the K weighting of the LUFS. */
enum class Weighting(val slope: Double) {
    NONE(0.0),
    SLOPE_3(3.0),
    SLOPE_4_5(4.5),
    K(0.0),
    ;

    fun db(hz: Double): Double = if (this == K) Loudness.kWeightingDb(hz) else slope * log2(hz / 1000)
}

enum class Channel { STEREO, LEFT, RIGHT, MID, SIDE }

/**
 * Spectrum of a stereo signal, a window of samples at a time: 0 dB (power 1) is a full-scale sine.
 *
 * The size of the FFT (about 170 ms of sound) and the Hann window follow Open Spectrum Analyzer
 * (https://github.com/hamelatoire-plugins/open-spectrum-analyzer, GPL-3.0-or-later). Without Android
 * classes, so it is covered by the unit tests; used by one thread.
 */
class SpectrumAnalyzer(val sampleRate: Int) {
    val size = sizeFor(sampleRate)
    val bins = size / 2 + 1
    val binHz = sampleRate.toDouble() / size

    /** Power of each bin: the held peaks and the average. */
    val peak = FloatArray(bins)
    val rms = FloatArray(bins)

    /** Average power of the two channels and of what they have in common, for the correlation. */
    val leftPower = FloatArray(bins)
    val rightPower = FloatArray(bins)
    val common = FloatArray(bins)

    private val fft = Fft(size)
    private val re = FloatArray(size)
    private val im = FloatArray(size)
    private val window = FloatArray(size) { (0.5 - 0.5 * cos(2 * PI * it / size)).toFloat() }
    private var seconds = 0.0 // averaged so far, for INFINITE
    private var empty = true

    fun reset() {
        empty = true
        seconds = 0.0
        peak.fill(0f)
        rms.fill(0f)
        leftPower.fill(0f)
        rightPower.fill(0f)
        common.fill(0f)
    }

    /** The [size] samples of each channel now playing, [dt] seconds after the previous ones. */
    fun add(left: FloatArray, right: FloatArray, channel: Channel, speed: Speed, dt: Double) {
        // the two channels in a single complex FFT: left as the real part, right as the imaginary one
        for (i in 0 until size) {
            re[i] = left[i] * window[i]
            im[i] = right[i] * window[i]
        }
        fft.run(re, im)
        val norm = 4f / size // a Hann window halves the amplitude, half of which is in the negative bins
        val scale = norm * norm
        val fall = 10.0.pow(-speed.fallDb * dt / 10).toFloat()
        val fresh = when {
            empty -> 1f
            speed == Speed.INFINITE -> (dt / (seconds + dt)).toFloat()
            else -> (1 - exp(-dt / speed.averageSeconds)).toFloat()
        }
        for (k in 0 until bins) {
            val n = if (k == 0) 0 else size - k
            val lr = (re[k] + re[n]) / 2
            val li = (im[k] - im[n]) / 2
            val rr = (im[k] + im[n]) / 2
            val ri = (re[n] - re[k]) / 2
            val l = scale * (lr * lr + li * li)
            val r = scale * (rr * rr + ri * ri)
            val both = scale * (lr * rr + li * ri)
            val p = when (channel) {
                Channel.STEREO -> (l + r) / 2
                Channel.LEFT -> l
                Channel.RIGHT -> r
                Channel.MID -> max(0f, l + r + 2 * both) / 4
                Channel.SIDE -> max(0f, l + r - 2 * both) / 4
            }
            leftPower[k] += (l - leftPower[k]) * fresh
            rightPower[k] += (r - rightPower[k]) * fresh
            common[k] += (both - common[k]) * fresh
            rms[k] += (p - rms[k]) * fresh
            // a peak that falls faster than the average stops on it: it is never the lower of the two
            peak[k] = max(max(p, peak[k] * fall), rms[k])
        }
        seconds += dt
        empty = false
    }

    companion object {
        /** 8192 at 44.1 and 48 kHz, 16384 at 96 kHz: bins about 6 Hz wide. */
        fun sizeFor(sampleRate: Int): Int {
            var n = 1024
            while (n < sampleRate * 0.17 && n < MAX_SIZE) n *= 2
            return n
        }

        const val MAX_SIZE = 65536
    }
}

/** From the power of the bins to the points of the graph, evenly spaced on the scale of the octaves. */
class SpectrumPoints(val count: Int) {
    private val step = log2(MAX_HZ / MIN_HZ) / (count - 1) // octaves from one point to the next
    val hz = DoubleArray(count) { MIN_HZ * 2.0.pow(step * it) }
    private val sums = DoubleArray(SpectrumAnalyzer.MAX_SIZE / 2 + 2)
    private val pointSums = DoubleArray(count + 1)
    private val means = DoubleArray(count)

    /** Level in dB of each point. */
    fun levels(power: FloatArray, binHz: Double, smoothing: Smoothing, weighting: Weighting): FloatArray {
        if (smoothing == Smoothing.RAW) raw(power, binHz) else smooth(power, binHz, smoothing)
        return FloatArray(count) { i ->
            // beyond half the sample rate there is nothing to measure
            if (hz[i] / binHz > power.size - 1) FLOOR_DB else (db(means[i]) + weighting.db(hz[i])).toFloat()
        }
    }

    /**
     * Correlation of the two channels around each point: 1 the same signal, 0 nothing in common, −1
     * opposite phase; NaN where there is no sound. One bin alone says little, so RAW is read as 1/12
     * of an octave.
     */
    fun correlation(a: SpectrumAnalyzer, smoothing: Smoothing): FloatArray {
        val s = if (smoothing == Smoothing.RAW) Smoothing.TWELFTH else smoothing
        fun band(power: FloatArray): DoubleArray {
            smooth(power, a.binHz, s)
            return means.copyOf()
        }
        val left = band(a.leftPower)
        val right = band(a.rightPower)
        val common = band(a.common)
        return FloatArray(count) { i ->
            val top = max(left[i], right[i])
            when {
                hz[i] / a.binHz > a.bins - 1 || top < SILENCE -> Float.NaN
                // one channel only: nothing in common
                minOf(left[i], right[i]) < top * 1e-9 -> 0f
                else -> (common[i] / sqrt(left[i] * right[i])).toFloat().coerceIn(-1f, 1f)
            }
        }
    }

    /** The highest bin of each point or, where the bins are farther apart than the points, a line between them. */
    private fun raw(power: FloatArray, binHz: Double) {
        val half = 2.0.pow(step / 2)
        for (i in 0 until count) {
            val from = ceil(hz[i] / half / binHz).toInt()
            val to = minOf(ceil(hz[i] * half / binHz).toInt(), power.size) // not included
            if (from < to) {
                var top = 0f
                for (k in from until to) top = max(top, power[k])
                means[i] = top.toDouble()
            } else {
                val x = hz[i] / binHz
                val k = x.toInt().coerceIn(0, power.size - 2)
                val t = (x - k).coerceIn(0.0, 1.0)
                means[i] = 10.0.pow((db(power[k].toDouble()) * (1 - t) + db(power[k + 1].toDouble()) * t) / 10)
            }
        }
    }

    /** The mean power of the band around each point, twice: over the bins, then over the points. */
    private fun smooth(power: FloatArray, binHz: Double, smoothing: Smoothing) {
        val n = power.size
        for (k in 0 until n) sums[k + 1] = sums[k] + power[k]
        for (i in 0 until count) {
            val half = 2.0.pow(smoothing.width(hz[i]) / 2)
            // edges counted in bins; the bin k goes from k to k + 1, its centre is its frequency
            var from = hz[i] / half / binHz + 0.5
            var to = hz[i] * half / binHz + 0.5
            if (to - from < 1) {
                from = hz[i] / binHz
                to = from + 1
            }
            means[i] = mean(sums, n, from, to)
        }
        for (i in 0 until count) pointSums[i + 1] = pointSums[i] + means[i]
        for (i in 0 until count) {
            val half = max(smoothing.width(hz[i]) / step, 1.0) / 2
            // the same distance on the two sides, also near the ends
            val reach = minOf(half, i + 0.5, count - i - 0.5)
            means[i] = mean(pointSums, count, i + 0.5 - reach, i + 0.5 + reach)
        }
    }

    private fun mean(sums: DoubleArray, n: Int, from: Double, to: Double): Double {
        val a = from.coerceIn(0.0, n.toDouble())
        val b = to.coerceIn(0.0, n.toDouble())
        return if (b - a < 1e-9) 0.0 else (sum(sums, n, b) - sum(sums, n, a)) / (b - a)
    }

    private fun sum(sums: DoubleArray, n: Int, x: Double): Double {
        val k = minOf(x.toInt(), n - 1)
        return sums[k] + (sums[k + 1] - sums[k]) * (x - k)
    }

    private fun db(power: Double) = 10 * log10(max(power, 1e-15))

    companion object {
        const val MIN_HZ = 20.0
        const val MAX_HZ = 20_000.0
        const val FLOOR_DB = -200f
        private const val SILENCE = 1e-11 // −110 dB
    }
}

/** In-place complex FFT, radix 2; [size] is a power of two. */
class Fft(private val size: Int) {
    private val cosines = FloatArray(size / 2) { cos(2 * PI * it / size).toFloat() }
    private val sines = FloatArray(size / 2) { -sin(2 * PI * it / size).toFloat() }
    private val bits = Integer.numberOfTrailingZeros(size)

    fun run(re: FloatArray, im: FloatArray) {
        for (i in 0 until size) {
            val j = Integer.reverse(i) ushr (32 - bits)
            if (j > i) {
                var t = re[i]; re[i] = re[j]; re[j] = t
                t = im[i]; im[i] = im[j]; im[j] = t
            }
        }
        var half = 1
        while (half < size) {
            val stride = size / (2 * half)
            var start = 0
            while (start < size) {
                var w = 0
                for (a in start until start + half) {
                    val b = a + half
                    val x = re[b] * cosines[w] - im[b] * sines[w]
                    val y = re[b] * sines[w] + im[b] * cosines[w]
                    re[b] = re[a] - x
                    im[b] = im[a] - y
                    re[a] += x
                    im[a] += y
                    w += stride
                }
                start += 2 * half
            }
            half *= 2
        }
    }
}

/** The nearest note (A4 = 440 Hz) and how far it is, in hundredths of a semitone. */
data class Note(val name: String, val cents: Int) {
    companion object {
        private val NAMES = arrayOf("C", "C♯", "D", "D♯", "E", "F", "F♯", "G", "G♯", "A", "A♯", "B")

        fun of(hz: Double): Note {
            val exact = 69 + 12 * log2(hz / 440)
            val n = Math.round(exact).toInt()
            return Note(NAMES[Math.floorMod(n, 12)] + (Math.floorDiv(n, 12) - 1), Math.round((exact - n) * 100).toInt())
        }
    }
}
