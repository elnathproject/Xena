/*
 * Xena: Android music player for S3 and WebDAV.
 * Copyright (C) 2026 Elnath Project. GPL-3.0-or-later: see the LICENSE file.
 */
package com.ciccarelli.xena.info

import android.content.Context
import com.ciccarelli.xena.data.Library
import com.ciccarelli.xena.data.NaturalOrder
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
 * Statistics already computed, kept on the phone ([MeasureDb]) so that a track is read only once.
 * They are valid while size and date of the file stay the same: a mix exported again under the
 * same name is measured again. [source]: the identity of the source (SourceConfig.id).
 */
class StatsStore(context: Context, private val source: String) {
    private val db = MeasureDb.of(context)

    fun get(t: Library.Track): Measured? =
        db.get(MeasureDb.STATS, source, t.key, MeasureDb.file(t.size, t.modified))?.let { Measured.decode(it) }

    fun put(t: Library.Track, m: Measured) = db.put(MeasureDb.STATS, source, t.key, MeasureDb.file(t.size, t.modified), m.encode())
}

/** Durations already read, kept on the phone with the same rule as [StatsStore]. 0: the file does not say it. */
class DurationStore(context: Context, private val source: String) {
    private val db = MeasureDb.of(context)

    fun get(t: Library.Track): Long? =
        db.get(MeasureDb.DURATIONS, source, t.key, MeasureDb.file(t.size, t.modified))?.toLongOrNull()

    fun put(t: Library.Track, us: Long) = db.put(MeasureDb.DURATIONS, source, t.key, MeasureDb.file(t.size, t.modified), us.toString())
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

    /**
     * Everything saved, from every source: one row per track, with the source ([sourceName]), the
     * folder and the name of the file before the values, ordered by source and path.
     */
    fun all(rows: List<Pair<MeasureRow, Measured>>, phone: String): String {
        val sorted = rows.map { (r, m) -> r.copy(source = sourceName(r.source, phone)) to m }
            .sortedWith(compareBy<Pair<MeasureRow, Measured>> { it.first.source }.thenBy(NaturalOrder) { it.first.key })
        val header = listOf("source", "folder") + HEADER
        return (listOf(header) + sorted.map { (r, m) ->
            listOf(text(r.source), text(r.key.substringBeforeLast('/', ""))) + line(r.key.substringAfterLast('/'), m)
        }).joinToString("", prefix = "\ufeff") { it.joinToString(",", postfix = "\r\n") }
    }

    /**
     * The source as a person reads it: «Phone · Music» (with the name of the Phone view, [phone]),
     * «WebDAV · cloud.example.com», «S3 · host/bucket». Anything else is left as it is.
     */
    fun sourceName(id: String, phone: String): String = when {
        id.startsWith("phone:") -> {
            val tree = id.removePrefix("phone:").substringAfter("/tree/", "")
            val doc = runCatching { java.net.URLDecoder.decode(tree.replace("+", "%2B"), "UTF-8") }.getOrDefault(tree)
            val folder = doc.substringAfter(':', doc).trim('/')
            if (folder.isEmpty()) phone else "$phone · $folder"
        }
        id.startsWith("webdav:") -> {
            val url = id.removePrefix("webdav:").let { u -> u.indexOf("@http").let { if (it >= 0) u.substring(it + 1) else u } }
            val host = runCatching { java.net.URI(url).host }.getOrNull()
            "WebDAV · " + (host ?: url)
        }
        id.startsWith("s3:") -> "S3 · " + id.removePrefix("s3:")
        else -> id
    }

    private fun text(v: String) = "\"" + v.replace("\"", "\"\"") + "\""

    private fun line(name: String, m: Measured?): List<String> {
        val s = m?.stats
        return listOf(
            text(name), number(m?.let { it.durationUs / 1e6 }), number(s?.truePeak), number(s?.rms),
            number(s?.momentary), number(s?.shortTerm), number(s?.integrated), number(s?.range), number(s?.let { Streaming.offset(it) }),
        )
    }

    private fun number(v: Double?) = when {
        v == null -> ""
        v == Double.NEGATIVE_INFINITY -> "-inf"
        else -> String.format(Locale.ROOT, "%.1f", Math.round(v * 10) / 10.0 + 0.0)
    }
}
