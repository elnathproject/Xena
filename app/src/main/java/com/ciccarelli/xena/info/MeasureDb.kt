/*
 * Xena: Android music player for S3 and WebDAV.
 * Copyright (C) 2026 Elnath Project. GPL-3.0-or-later: see the LICENSE file.
 */
package com.ciccarelli.xena.info

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/**
 * What Xena has measured, kept on the phone in a small SQLite database: the statistics and the
 * durations of the tracks, one row per track, so that saving one writes one row (the preferences
 * used before 0.13.0 rewrote the whole file every time; their content is moved here once).
 *
 * Every row has the source (SourceConfig.id), the key of the file and its size and date as
 * "size/modified": a value is used only while the file has not changed.
 */
class MeasureDb private constructor(private val app: Context) : SQLiteOpenHelper(app, NAME, null, 1) {
    init {
        setWriteAheadLoggingEnabled(true) // a row saved from the main thread costs little
    }

    override fun onCreate(db: SQLiteDatabase) {
        for (t in TABLES) {
            db.execSQL("CREATE TABLE $t (source TEXT NOT NULL, key TEXT NOT NULL, file TEXT NOT NULL, value TEXT NOT NULL, PRIMARY KEY (source, key)) WITHOUT ROWID")
        }
        moveOld(db, STATS, OLD_STATS)
        moveOld(db, DURATIONS, OLD_DURATIONS)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    /** The preferences of 0.11.0 and 0.12.0, moved into [table] and then deleted. */
    private fun moveOld(db: SQLiteDatabase, table: String, prefs: String) {
        val old = app.getSharedPreferences(prefs, Context.MODE_PRIVATE)
        db.beginTransaction()
        try {
            for ((name, value) in old.all) {
                val row = OldMeasures.row(name, value as? String ?: continue) ?: continue
                db.insertWithOnConflict(table, null, values(row), SQLiteDatabase.CONFLICT_REPLACE)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        app.deleteSharedPreferences(prefs)
    }

    fun get(table: String, source: String, key: String, file: String): String? =
        readableDatabase.query(table, arrayOf("value"), "source = ? AND key = ? AND file = ?", arrayOf(source, key, file), null, null, null).use {
            if (it.moveToFirst()) it.getString(0) else null
        }

    fun put(table: String, source: String, key: String, file: String, value: String) {
        writableDatabase.insertWithOnConflict(table, null, values(MeasureRow(source, key, file, value)), SQLiteDatabase.CONFLICT_REPLACE)
    }

    /** Every row of [table], read one at a time. */
    fun forEach(table: String, use: (MeasureRow) -> Unit) {
        readableDatabase.query(table, arrayOf("source", "key", "file", "value"), null, null, null, null, null).use {
            while (it.moveToNext()) use(MeasureRow(it.getString(0), it.getString(1), it.getString(2), it.getString(3)))
        }
    }

    /** The table of all the saved statistics (StatsCsv.all); the curves are left out. [phone]: name of the Phone view. */
    fun statsCsv(phone: String): String {
        val rows = ArrayList<Pair<MeasureRow, Measured>>()
        forEach(STATS) { r ->
            val m = Measured.decode(r.value) ?: return@forEach
            rows += r.copy(value = "") to m.copy(stats = m.stats.copy(curve = null))
        }
        return StatsCsv.all(rows, phone)
    }

    /** Tracks with saved statistics, and the bytes the database takes on the phone. */
    fun usage(): Pair<Long, Long> {
        val db = writableDatabase
        val count = db.compileStatement("SELECT COUNT(*) FROM $STATS").use { it.simpleQueryForLong() }
        checkpoint(db)
        val path = app.getDatabasePath(NAME)
        val bytes = listOf("", "-wal", "-journal").sumOf { java.io.File(path.path + it).length() }
        return count to bytes
    }

    /** Everything measured is forgotten (statistics and durations); the space goes back to the phone. */
    fun clear() {
        val db = writableDatabase
        for (t in TABLES) db.delete(t, null, null)
        db.execSQL("VACUUM")
        checkpoint(db)
    }

    /**
     * What the write-ahead log holds goes into the database and the log is emptied: without this
     * the log keeps its largest size (VACUUM itself passes through it) and the space shown grows
     * after a clearing. The "-shm" file is only an index of the log, a few kB while it is open.
     */
    private fun checkpoint(db: SQLiteDatabase) {
        db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { it.moveToFirst() }
    }

    private fun values(r: MeasureRow) = ContentValues().apply {
        put("source", r.source)
        put("key", r.key)
        put("file", r.file)
        put("value", r.value)
    }

    companion object {
        const val STATS = "stats"
        const val DURATIONS = "durations"
        private val TABLES = listOf(STATS, DURATIONS)
        private const val NAME = "xena_measures.db"
        private const val OLD_STATS = "xena_stats"
        private const val OLD_DURATIONS = "xena_durations"

        @Volatile private var instance: MeasureDb? = null

        fun of(context: Context): MeasureDb =
            instance ?: synchronized(this) { instance ?: MeasureDb(context.applicationContext).also { instance = it } }

        /** "size/modified" of a file: what [get] compares. */
        fun file(size: Long, modified: String) = "$size/$modified"
    }
}

/** One saved value: source (SourceConfig.id), key of the file, "size/modified" of the file, value. */
data class MeasureRow(val source: String, val key: String, val file: String, val value: String)

/** The statistics and durations saved in the preferences before 0.13.0. */
object OldMeasures {
    /**
     * Name "source|key", value "size/modified|value". The source has no "|" (s3:host/bucket,
     * webdav:user@url, phone:tree), the key may have; null for anything else.
     */
    fun row(name: String, value: String): MeasureRow? {
        val bar = name.indexOf('|')
        val split = value.indexOf('|')
        if (bar <= 0 || bar == name.length - 1 || split <= 0) return null
        return MeasureRow(name.substring(0, bar), name.substring(bar + 1), value.substring(0, split), value.substring(split + 1))
    }
}
