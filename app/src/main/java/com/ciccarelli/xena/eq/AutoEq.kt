/*
 * Xena: Android music player for S3 and WebDAV.
 * Copyright (C) 2026 Elnath Project. GPL-3.0-or-later: see the LICENSE file.
 */
package com.ciccarelli.xena.eq

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Headphone correction from AutoEq (https://github.com/jaakkopasanen/AutoEq, MIT license):
 * the list of models from results/INDEX.md and the parametric equalizer of each model
 * («… ParametricEQ.txt»: a preamp and up to ten peaking and shelf filters).
 * Pure Kotlin, without Android classes, so it is covered by the unit tests.
 */
object AutoEq {
    const val RESULTS = "https://raw.githubusercontent.com/jaakkopasanen/AutoEq/master/results"
    const val INDEX_URL = "$RESULTS/INDEX.md"

    /** A model in the index: name, who measured it (and on which rig), folder (URL-encoded). */
    data class Profile(val name: String, val source: String, val path: String) {
        val label: String get() = "$name · $source"

        /** The file has the name of its folder, so it can be built without decoding anything. */
        val parametricUrl: String get() = "$RESULTS/$path/${path.substringAfterLast('/')}%20ParametricEQ.txt"
    }

    private val indexLine = Regex("""^- \[(.*?)\]\(\./(.*)\) by (.*)$""")

    /** Lines like «- [Sennheiser HD 600](./oratory1990/over-ear/Sennheiser%20HD%20600) by oratory1990». */
    fun parseIndex(text: String): List<Profile> =
        text.lineSequence().mapNotNull { line ->
            indexLine.matchEntire(line.trim())?.destructured?.let { (name, path, source) ->
                Profile(name.trim(), source.trim(), path.trim())
            }
        }.toList()

    enum class Type { PEAK, LOW_SHELF, HIGH_SHELF }

    data class Filter(val type: Type, val fc: Double, val gainDb: Double, val q: Double)

    data class Eq(val preampDb: Double, val filters: List<Filter>)

    private val preampLine = Regex("""^Preamp:\s*(-?[\d.]+)\s*dB""", RegexOption.IGNORE_CASE)
    private val filterLine = Regex(
        """^Filter\s*\d*:\s*ON\s+(\w+)\s+Fc\s+([\d.]+)\s*Hz\s+Gain\s+(-?[\d.]+)\s*dB\s+Q\s+([\d.]+)""",
        RegexOption.IGNORE_CASE,
    )

    /** The ParametricEQ.txt format (Equalizer APO). Filters that are OFF or of other types are skipped. */
    fun parseParametric(text: String): Eq {
        var preamp = 0.0
        val filters = mutableListOf<Filter>()
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            preampLine.find(line)?.let { preamp = it.groupValues[1].toDouble() }
            val m = filterLine.find(line) ?: continue
            val type = when (m.groupValues[1].uppercase()) {
                "PK", "PEQ" -> Type.PEAK
                "LSC", "LS" -> Type.LOW_SHELF
                "HSC", "HS" -> Type.HIGH_SHELF
                else -> null
            } ?: continue
            val q = m.groupValues[4].toDouble()
            if (q <= 0.0) continue
            filters += Filter(type, m.groupValues[2].toDouble(), m.groupValues[3].toDouble(), q)
        }
        return Eq(preamp, filters)
    }

    /** Normalized biquad coefficients (a0 = 1): y = b0·x + b1·x1 + b2·x2 − a1·y1 − a2·y2. */
    data class Biquad(val b0: Double, val b1: Double, val b2: Double, val a1: Double, val a2: Double) {
        /** Gain in dB at frequency f, for the tests. */
        fun gainDb(f: Double, sampleRate: Double): Double {
            val w = 2 * PI * f / sampleRate
            val c1 = cos(w); val s1 = sin(w); val c2 = cos(2 * w); val s2 = sin(2 * w)
            val num = hypot(b0 + b1 * c1 + b2 * c2, -(b1 * s1 + b2 * s2))
            val den = hypot(1 + a1 * c1 + a2 * c2, -(a1 * s1 + a2 * s2))
            return 20 * log10(num / den)
        }
    }

    /**
     * Coefficients of the «Audio EQ Cookbook» by Robert Bristow-Johnson, the same formulas AutoEq
     * uses (Q also for the shelves). Null for filters at or above the Nyquist frequency.
     */
    fun biquad(f: Filter, sampleRate: Double): Biquad? {
        if (f.fc <= 0.0 || f.fc >= sampleRate / 2) return null
        val a = 10.0.pow(f.gainDb / 40)
        val w0 = 2 * PI * f.fc / sampleRate
        val cw = cos(w0)
        val alpha = sin(w0) / (2 * f.q)
        val b0: Double; val b1: Double; val b2: Double; val a0: Double; val a1: Double; val a2: Double
        when (f.type) {
            Type.PEAK -> {
                b0 = 1 + alpha * a; b1 = -2 * cw; b2 = 1 - alpha * a
                a0 = 1 + alpha / a; a1 = -2 * cw; a2 = 1 - alpha / a
            }
            Type.LOW_SHELF -> {
                val k = 2 * sqrt(a) * alpha
                b0 = a * ((a + 1) - (a - 1) * cw + k); b1 = 2 * a * ((a - 1) - (a + 1) * cw); b2 = a * ((a + 1) - (a - 1) * cw - k)
                a0 = (a + 1) + (a - 1) * cw + k; a1 = -2 * ((a - 1) + (a + 1) * cw); a2 = (a + 1) + (a - 1) * cw - k
            }
            Type.HIGH_SHELF -> {
                val k = 2 * sqrt(a) * alpha
                b0 = a * ((a + 1) + (a - 1) * cw + k); b1 = -2 * a * ((a - 1) + (a + 1) * cw); b2 = a * ((a + 1) + (a - 1) * cw - k)
                a0 = (a + 1) - (a - 1) * cw + k; a1 = 2 * ((a - 1) - (a + 1) * cw); a2 = (a + 1) - (a - 1) * cw - k
            }
        }
        return Biquad(b0 / a0, b1 / a0, b2 / a0, a1 / a0, a2 / a0)
    }
}
