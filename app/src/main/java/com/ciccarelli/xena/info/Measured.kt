/*
 * Xena: Android music player for S3 and WebDAV.
 * Copyright (C) 2026 Elnath Project. GPL-3.0-or-later: see the LICENSE file.
 */
package com.ciccarelli.xena.info

import android.content.Context
import com.ciccarelli.xena.data.Library
import java.util.Locale

/** The statistics of a track with its exact duration: what Xena keeps. */
data class Measured(val stats: Stats, val durationUs: Long) {
    /** One line of text; [decode] reads it back. */
    fun encode(): String = with(stats) {
        (listOf(truePeak, rms, momentary, shortTerm, integrated, range).map { it?.toString().orEmpty() } + durationUs.toString())
            .joinToString(" ", prefix = "$VERSION ") + curve?.let { " " + encode(it) }.orEmpty()
    }

    /** The levels in tenths above −70 LUFS, two digits in base 36 each, then the place of the peak. */
    private fun encode(c: Curve) = c.levels.joinToString("") {
        Math.round((it - CURVE_ZERO) * 10).coerceIn(0, 1295).toString(36).padStart(2, '0')
    } + " " + c.peakAt

    companion object {
        /** To be raised when the measurements change: the values saved before are no longer used. */
        private const val VERSION = 1

        private const val CURVE_ZERO = -70.0

        /** The results saved before 0.12.0 have no curve: they are still good, without it. */
        fun decode(text: String): Measured? {
            val p = text.split(' ')
            if ((p.size != 8 && p.size != 10) || p[0] != VERSION.toString()) return null
            fun number(i: Int): Double? = p[i].toDoubleOrNull()
            return Measured(
                Stats(number(1) ?: return null, number(2) ?: return null, number(3), number(4), number(5), number(6), if (p.size == 10) curve(p[8], p[9]) ?: return null else null),
                p[7].toLongOrNull() ?: return null,
            )
        }

        private fun curve(levels: String, peakAt: String): Curve? {
            val values = levels.chunked(2).map { (it.toIntOrNull(36) ?: return null) / 10.0 + CURVE_ZERO }
            return Curve(values, peakAt.toDoubleOrNull() ?: return null)
        }
    }
}

/**
 * Statistics already computed, kept on the phone so that a track is read only once. They are valid
 * while size and date of the file stay the same: a mix exported again under the same name is
 * measured again. [source]: the identity of the source (SourceConfig.id).
 */
class StatsStore(context: Context, private val source: String) {
    private val prefs = context.applicationContext.getSharedPreferences("xena_stats", Context.MODE_PRIVATE)

    private fun name(t: Library.Track) = "$source|${t.key}"
    private fun file(t: Library.Track) = "${t.size}/${t.modified}|"

    fun get(t: Library.Track): Measured? =
        prefs.getString(name(t), null)?.takeIf { it.startsWith(file(t)) }?.let { Measured.decode(it.removePrefix(file(t))) }

    fun put(t: Library.Track, m: Measured) = prefs.edit().putString(name(t), file(t) + m.encode()).apply()
}

/** Durations already read, kept on the phone with the same rule as [StatsStore]. 0: the file does not say it. */
class DurationStore(context: Context, private val source: String) {
    private val prefs = context.applicationContext.getSharedPreferences("xena_durations", Context.MODE_PRIVATE)

    private fun name(t: Library.Track) = "$source|${t.key}"
    private fun file(t: Library.Track) = "${t.size}/${t.modified}|"

    fun get(t: Library.Track): Long? =
        prefs.getString(name(t), null)?.takeIf { it.startsWith(file(t)) }?.removePrefix(file(t))?.toLongOrNull()

    fun put(t: Library.Track, us: Long) = prefs.edit().putString(name(t), file(t) + us).apply()
}

/** What streaming services do to a track: they bring its integrated loudness to a common level. */
object Streaming {
    /** The level of Spotify, YouTube, Tidal and Amazon Music; Apple Music uses −16. */
    const val TARGET = -14.0

    /** dB to the common level, in tenths: negative if the track is turned down. Null without a loudness. */
    fun offset(s: Stats): Double? =
        s.integrated?.takeIf { it.isFinite() }?.let { Math.round((TARGET - Math.round(it * 10) / 10.0) * 10) / 10.0 + 0.0 }
}

/** The table of a folder as a CSV file: comma, decimal point, UTF-8 (with the mark Excel looks for). */
object StatsCsv {
    private val HEADER = listOf(
        "file", "duration_s", "true_peak_dbtp", "rms_dbfs", "lufs_m_max", "lufs_s_max", "lufs_i", "lra_lu", "offset_to_-14_lufs_db",
    )

    /** Tracks not measured have only their name. */
    fun of(rows: List<Pair<String, Measured?>>): String =
        (listOf(HEADER) + rows.map { (name, m) -> line(name, m) }).joinToString("", prefix = "\ufeff") { it.joinToString(",", postfix = "\r\n") }

    private fun line(name: String, m: Measured?): List<String> {
        val s = m?.stats
        return listOf(
            "\"" + name.replace("\"", "\"\"") + "\"", number(m?.let { it.durationUs / 1e6 }), number(s?.truePeak), number(s?.rms),
            number(s?.momentary), number(s?.shortTerm), number(s?.integrated), number(s?.range), number(s?.let { Streaming.offset(it) }),
        )
    }

    private fun number(v: Double?) = when {
        v == null -> ""
        v == Double.NEGATIVE_INFINITY -> "-inf"
        else -> String.format(Locale.ROOT, "%.1f", Math.round(v * 10) / 10.0 + 0.0)
    }
}
