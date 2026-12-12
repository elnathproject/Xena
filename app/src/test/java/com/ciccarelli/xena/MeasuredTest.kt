/*
 * Xena: Android music player for S3 and WebDAV.
 * Copyright (C) 2026 Elnath Project. GPL-3.0-or-later: see the LICENSE file.
 */
package com.ciccarelli.xena

import com.ciccarelli.xena.info.Curve
import com.ciccarelli.xena.info.MeasureRow
import com.ciccarelli.xena.info.Measured
import com.ciccarelli.xena.info.OldMeasures
import com.ciccarelli.xena.info.Stats
import com.ciccarelli.xena.info.StatsCsv
import com.ciccarelli.xena.info.Streaming
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Saved statistics, the level on streaming services and the CSV table. */
class MeasuredTest {
    private val silence = Double.NEGATIVE_INFINITY
    private val track = Measured(Stats(-0.31, -14.62, -8.04, -9.56, -11.96, 6.9), 219_000_000)
    private val click = Measured(Stats(-3.0, -20.0, null, null, null, null), 200_000)
    private val empty = Measured(Stats(silence, silence, silence, silence, silence, 0.0), 4_000_000)

    /** The preferences of 0.11.0 and 0.12.0 become rows of the database, exactly. */
    @Test
    fun oldPreferencesBecomeRows() {
        val value = track.encode()
        assertEquals(
            MeasureRow("webdav:demo@https://cloud.example.com/dav/", "Music/A|B/01 - Lantern.flac", "31457280/2026-11-02T10:00:00Z", value),
            OldMeasures.row("webdav:demo@https://cloud.example.com/dav/|Music/A|B/01 - Lantern.flac", "31457280/2026-11-02T10:00:00Z|$value"),
        )
        assertEquals(MeasureRow("s3:host/bucket", "x.wav", "12/", "219000000"), OldMeasures.row("s3:host/bucket|x.wav", "12/|219000000"))
        for ((name, v) in listOf("no-bar" to "1/|x", "|key" to "1/|x", "source|" to "1/|x", "s|k" to "no-bar", "s|k" to "|x")) {
            assertNull("$name $v", OldMeasures.row(name, v))
        }
        assertEquals(track, Measured.decode(OldMeasures.row("s|k", "1/d|$value")!!.value))
    }

    @Test
    fun savedAndReadBack() {
        for (m in listOf(track, click, empty)) assertEquals(m, Measured.decode(m.encode()))
        for (bad in listOf("", "1", "2 " + track.encode().substringAfter(' '), track.encode() + " 3", "1 a b c d e f g")) {
            assertNull(bad, Measured.decode(bad))
        }
    }

    @Test
    fun curveSavedAndReadBack() {
        val levels = listOf(-70.0, -33.3, -14.0, -0.1, 4.2)
        val m = track.copy(stats = track.stats.copy(curve = Curve(levels, 0.625)))
        val back = Measured.decode(m.encode())!!
        assertEquals(m.copy(stats = track.stats), back.copy(stats = back.stats.copy(curve = null)))
        assertEquals(0.625, back.stats.curve!!.peakAt, 0.0)
        assertEquals(levels.size, back.stats.curve!!.levels.size)
        levels.forEachIndexed { i, v -> assertEquals(v, back.stats.curve!!.levels[i], 1e-9) }
        // the results of the versions before 0.12.0
        assertNull(Measured.decode(track.encode())!!.stats.curve)
    }

    @Test
    fun levelOnStreaming() {
        fun at(lufs: Double?) = Streaming.offset(track.stats.copy(integrated = lufs))
        // from the value as shown, with one decimal
        assertEquals(-2.0, at(-11.96)!!, 1e-9)
        assertEquals(3.2, at(-17.2)!!, 1e-9)
        assertEquals("0.0", at(-13.96).toString())
        assertNull(at(null))
        assertNull(at(silence))
    }

    @Test
    fun csvTable() {
        val csv = StatsCsv.of(listOf("01 - \"Caf\u00e9\", live.flac" to track, "click.wav" to click, "silence.wav" to empty, "new.mp3" to null))
        assertEquals(
            listOf(
                "\ufefffile,duration_s,true_peak_dbtp,rms_dbfs,lufs_m_max,lufs_s_max,lufs_i,lra_lu,offset_to_-14_lufs_db",
                "\"01 - \"\"Caf\u00e9\"\", live.flac\",219.0,-0.3,-14.6,-8.0,-9.6,-12.0,6.9,-2.0",
                "\"click.wav\",0.2,-3.0,-20.0,,,,,",
                "\"silence.wav\",4.0,-inf,-inf,-inf,-inf,-inf,0.0,",
                "\"new.mp3\",,,,,,,,",
                "",
            ),
            csv.split("\r\n"),
        )
    }

    /** All the saved statistics: source, folder and file before the values, by source and path. */
    @Test
    fun csvOfEverything() {
        fun row(source: String, key: String) = MeasureRow(source, key, "1/", "")
        val csv = StatsCsv.all(
            listOf(
                row("webdav:demo@https://cloud.example.com/", "Mixes/Track 10.wav") to click,
                row("s3:host/bucket", "loose.flac") to empty,
                row("webdav:demo@https://cloud.example.com/", "Mixes/Track 9.wav") to track,
            ),
            "Phone",
        )
        assertEquals(
            listOf(
                "\ufeffsource,folder,file,duration_s,true_peak_dbtp,rms_dbfs,lufs_m_max,lufs_s_max,lufs_i,lra_lu,offset_to_-14_lufs_db",
                "\"S3 · host/bucket\",\"\",\"loose.flac\",4.0,-inf,-inf,-inf,-inf,-inf,0.0,",
                "\"WebDAV · cloud.example.com\",\"Mixes\",\"Track 9.wav\",219.0,-0.3,-14.6,-8.0,-9.6,-12.0,6.9,-2.0",
                "\"WebDAV · cloud.example.com\",\"Mixes\",\"Track 10.wav\",0.2,-3.0,-20.0,,,,,",
                "",
            ),
            csv.split("\r\n"),
        )
    }

    /** The source of each row, as a person reads it. */
    @Test
    fun sourceNames() {
        val tree = "phone:content://com.android.externalstorage.documents/tree/primary%3AMusic%2FMixes%20%2B%20Masters"
        assertEquals("Telefono · Music/Mixes + Masters", StatsCsv.sourceName(tree, "Telefono"))
        assertEquals("Phone", StatsCsv.sourceName("phone:content://com.android.externalstorage.documents/tree/primary%3A", "Phone"))
        assertEquals("WebDAV · cloud.example.com", StatsCsv.sourceName("webdav:me@home@https://cloud.example.com:8443/dav/", "Phone"))
        assertEquals("S3 · s3.example.com/music", StatsCsv.sourceName("s3:s3.example.com/music", "Phone"))
        assertEquals("other", StatsCsv.sourceName("other", "Phone"))
    }
}
