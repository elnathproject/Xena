/*
 * Xena: Android music player for S3 and WebDAV.
 * Copyright (C) 2026 Elnath Project. GPL-3.0-or-later: see the LICENSE file.
 */
package com.ciccarelli.xena.ui

import android.app.Activity
import android.app.AlertDialog
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.format.Formatter
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.TextView
import com.ciccarelli.xena.R
import com.ciccarelli.xena.data.Library
import com.ciccarelli.xena.info.Measured
import com.ciccarelli.xena.info.StatsCsv
import com.ciccarelli.xena.info.StatsStore
import com.ciccarelli.xena.info.TrackReader
import com.ciccarelli.xena.playback.TrackSource
import kotlin.concurrent.thread

/**
 * Statistics of the tracks of a folder, side by side: integrated loudness, true peak and loudness
 * range. The values already computed show at once; **Calculate** measures the missing ones, one
 * track at a time, and keeps each as soon as it is ready, so stopping or closing loses only the
 * track in progress. A tap on a track opens its info.
 */
class FolderStatsDialog(
    private val activity: Activity,
    private val folder: String,
    private val tracks: List<Library.Track>,
    private val store: StatsStore,
    private val mediaId: (Library.Track) -> String,
    private val openInfo: (Library.Track, onMeasured: () -> Unit) -> Unit,
    private val export: (fileName: String, csv: String) -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private val measured = HashMap<String, Measured>()
    private val failed = HashSet<String>()
    private var current: String? = null // key of the track being read
    private var percent = 0
    private val adapter = Adapter()
    private lateinit var dialog: AlertDialog
    private lateinit var summary: TextView
    private lateinit var status: TextView
    private lateinit var progress: ProgressBar
    private lateinit var calculate: Button
    private lateinit var csv: Button

    /** One run of the calculation; null when nothing is being read. */
    private var run: Run? = null

    private class Run {
        @Volatile var stopped = false
        @Volatile var reader: TrackReader? = null

        fun stop() {
            stopped = true
            reader?.cancel()
        }
    }

    fun show() {
        val view = View.inflate(activity, R.layout.dialog_folder_stats, null)
        summary = view.findViewById(R.id.folder_stats_summary)
        status = view.findViewById(R.id.folder_stats_status)
        progress = view.findViewById(R.id.folder_stats_progress)
        view.findViewById<ListView>(R.id.folder_stats_list).apply {
            adapter = this@FolderStatsDialog.adapter
            setOnItemClickListener { _, _, position, _ -> openInfo(tracks[position]) { if (dialog.isShowing) reload() } }
        }
        dialog = AlertDialog.Builder(activity)
            .setTitle(folder)
            .setView(view)
            .setNegativeButton(R.string.close, null)
            .setNeutralButton(R.string.stats_export, null)
            .setPositiveButton(R.string.stats_calculate_all, null)
            .create()
        dialog.setOnDismissListener { run?.stop() }
        dialog.window?.setBackgroundDrawableResource(R.drawable.bg_card)
        dialog.show()
        // set after show(), so that these two buttons do not close the popup
        calculate = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        csv = dialog.getButton(AlertDialog.BUTTON_NEUTRAL)
        calculate.setOnClickListener { if (run == null) start() else stop() }
        csv.setOnClickListener {
            val name = folder.replace(Regex("[\\p{Cntrl}\"*/:<>?\\\\|]"), "_")
            export("$name - loudness.csv", StatsCsv.of(tracks.map { it.name to measured[it.key] }))
        }
        reload()
    }

    fun dismiss() = dialog.dismiss()

    private fun missing() = tracks.filter { it.key !in measured && it.key !in failed }

    private fun reload() {
        for (t in tracks) store.get(t)?.let {
            measured[t.key] = it
            failed -= t.key
        }
        refresh()
    }

    private fun refresh() {
        adapter.notifyDataSetChanged()
        val lines = mutableListOf(activity.getString(R.string.stats_measured, measured.size, tracks.size))
        val loudness = measured.values.mapNotNull { it.stats.integrated }.filter { it.isFinite() }
        if (loudness.isNotEmpty()) lines += activity.getString(R.string.stats_loudness, tenths(loudness.min()), tenths(loudness.max()))
        measured.values.maxOfOrNull { it.stats.truePeak }?.let { lines += activity.getString(R.string.stats_peak, tenths(it)) }
        summary.text = lines.joinToString("\n")
        csv.isEnabled = measured.isNotEmpty()
        val left = missing()
        progress.visibility = if (run != null) View.VISIBLE else View.GONE
        calculate.text = activity.getString(if (run != null) R.string.stats_stop else R.string.stats_calculate_all)
        calculate.visibility = if (run != null || left.isNotEmpty()) View.VISIBLE else View.GONE
        if (run != null) {
            progress.progress = percent
        } else if (left.isNotEmpty() && status.text.isEmpty()) {
            // the whole files are read: on a mobile network it matters
            status.text = activity.getString(R.string.stats_to_read, left.size, Formatter.formatShortFileSize(activity, left.sumOf { it.size }))
        }
        status.visibility = if (status.text.isEmpty()) View.GONE else View.VISIBLE
        dialog.window?.run {
            val flag = WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
            if (run != null) addFlags(flag) else clearFlags(flag)
        }
    }

    private fun stop() {
        run?.stop()
        finished("")
    }

    private fun finished(message: String) {
        run = null
        current = null
        status.text = message
        refresh()
    }

    private fun start() {
        val todo = missing()
        val r = Run().also { run = it }
        status.text = ""
        thread(name = "folder statistics") {
            for (t in todo) {
                if (r.stopped) return@thread
                post(r) {
                    current = t.key
                    percent = 0
                }
                val reader = TrackReader(activity.applicationContext, TrackSource.uriFor(mediaId(t)))
                r.reader = reader
                if (r.stopped) return@thread // stopped before the reader could be told
                var last = 0L
                val result = runCatching {
                    reader.stats { part ->
                        val now = SystemClock.elapsedRealtime()
                        if (now - last >= 500 && part > 0) {
                            last = now
                            post(r) { percent = (part * 100).toInt() }
                        }
                    }
                }
                val e = result.exceptionOrNull()
                if (e == null) {
                    val (stats, durationUs) = result.getOrThrow()
                    val m = Measured(stats, durationUs)
                    store.put(t, m)
                    post(r) { measured[t.key] = m }
                } else if (isFormatProblem(e)) {
                    post(r) { failed += t.key }
                } else {
                    // the server or the connection: the other tracks would fail too
                    post(r) { finished(activity.describeTrack(e)) }
                    return@thread
                }
            }
            post(r) { finished("") }
        }
    }

    /** Changes the popup from the thread of [r], unless that run has been stopped meanwhile. */
    private fun post(r: Run, change: () -> Unit) {
        main.post {
            if (run !== r || r.stopped || !dialog.isShowing) return@post
            change()
            refresh()
        }
    }

    private inner class Adapter : BaseAdapter() {
        override fun getCount() = tracks.size
        override fun getItem(position: Int) = tracks[position]
        override fun getItemId(position: Int) = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val v = convertView ?: activity.layoutInflater.inflate(R.layout.row_folder_stats, parent, false)
            val t = tracks[position]
            val s = measured[t.key]?.stats
            fun cell(id: Int, text: String) {
                v.findViewById<TextView>(id).text = text
            }
            cell(R.id.stats_name, Library.title(t.name))
            cell(
                R.id.stats_loudness,
                when {
                    s != null -> s.integrated?.let { tenths(it) } ?: "–"
                    t.key == current -> "$percent%"
                    t.key in failed -> activity.getString(R.string.stats_failed)
                    else -> ""
                },
            )
            cell(R.id.stats_peak, s?.let { tenths(it.truePeak) }.orEmpty())
            cell(R.id.stats_range, if (s == null) "" else s.range?.let { tenths(it) } ?: "–")
            return v
        }
    }
}
