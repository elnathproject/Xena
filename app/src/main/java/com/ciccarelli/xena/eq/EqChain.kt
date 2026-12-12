/*
 * Xena: Android music player for S3 and WebDAV.
 * Copyright (C) 2026 Elnath Project. GPL-3.0-or-later: see the LICENSE file.
 */
package com.ciccarelli.xena.eq

import kotlin.math.pow

/**
 * The AutoEq correction on samples as numbers (full scale ±1): the preamp, then the filters one after
 * the other, in double precision, each channel with its own memory. Pure Kotlin, used by the 16-bit
 * path ([EqProcessor]) and by the floating point path of the hi-res files (playback/SoundTap).
 *
 * [eq] can change at any moment from another thread; the audio thread takes it at the next [prepare].
 */
class EqChain {
    @Volatile var eq: AutoEq.Eq? = null

    // Audio thread only: the design in use and the filter memory, per filter and channel.
    private var designFor: AutoEq.Eq? = null
    private var designRate = 0
    private var designChannels = 0
    private var gain = 1.0
    private var coeffs: Array<AutoEq.Biquad> = emptyArray()
    private var state = DoubleArray(0) // x1, x2, y1, y2 for each filter and channel
    private var channels = 1

    /**
     * Ready for samples of this format, with the correction chosen now. A new correction or a new
     * format designs the filters again, with a clean memory; the same ones keep their memory, so two
     * tracks played without a gap join without a click. False when there is no correction.
     */
    fun prepare(rate: Int, channels: Int): Boolean {
        val current = eq
        if (current !== designFor || rate != designRate || channels != designChannels) {
            designFor = current
            designRate = rate
            designChannels = channels
            gain = if (current == null) 1.0 else 10.0.pow(current.preampDb / 20)
            coeffs = current?.filters?.mapNotNull { AutoEq.biquad(it, rate.toDouble()) }?.toTypedArray() ?: emptyArray()
            state = DoubleArray(coeffs.size * channels * 4)
        }
        this.channels = channels
        return current != null && (coeffs.isNotEmpty() || gain != 1.0)
    }

    /** One sample [x] of channel [ch], corrected. */
    fun filter(x: Double, ch: Int): Double {
        var v = x * gain
        for (i in coeffs.indices) {
            val c = coeffs[i]
            val s = (i * channels + ch) * 4
            val y = c.b0 * v + c.b1 * state[s] + c.b2 * state[s + 1] - c.a1 * state[s + 2] - c.a2 * state[s + 3]
            state[s + 1] = state[s]
            state[s] = v
            state[s + 3] = state[s + 2]
            state[s + 2] = y
            v = y
        }
        return v
    }

    /** Forgets the design and the memory: the next [prepare] starts clean. */
    fun reset() {
        designFor = null
        designRate = 0
        designChannels = 0
        coeffs = emptyArray()
        state = DoubleArray(0)
    }
}
