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
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import com.ciccarelli.xena.R
import com.ciccarelli.xena.data.Library
import com.ciccarelli.xena.info.Measured
import com.ciccarelli.xena.info.StatsStore
import com.ciccarelli.xena.info.Streaming
import com.ciccarelli.xena.info.Tag
import com.ciccarelli.xena.info.Tags
import com.ciccarelli.xena.info.TrackInfo
import com.ciccarelli.xena.info.TrackReader
import com.ciccarelli.xena.playback.TrackSource
import java.text.NumberFormat
import kotlin.concurrent.thread

/**
 * Info of a track: file name, format, duration, sample rate, bit depth and tags, read from the
 * beginning of the file. **Calculate statistics** reads and decodes the whole track, to measure true
 * peak, RMS and loudness; closing the popup stops it. The results are kept ([store]) and shown at
 * once the next time. [id]: the mediaId of the track.
 */
@OptIn(UnstableApi::class)
class InfoDialog(
    private val activity: Activity,
    private val track: Library.Track,
    id: String,
    private val store: StatsStore,
    private val onMeasured: () -> Unit = {},
    private val playAt: (ms: Long) -> Unit = {},
) {
    private val reader = TrackReader(activity.applicationContext, TrackSource.uriFor(id))
    private val main = Handler(Looper.getMainLooper())
    private lateinit var dialog: AlertDialog
    private lateinit var rows: LinearLayout
    private lateinit var stats: LinearLayout
    private lateinit var status: TextView
    private lateinit var progress: ProgressBar
    private lateinit var calculate: Button

    /** Corrects the lines that depend on the duration, once the whole track has been read. */
    private var exactDuration: (Long) -> Unit = {}
    private var open = true

    fun show() {
        val view = View.inflate(activity, R.layout.dialog_info, null)
        rows = view.findViewById(R.id.info_rows)
        stats = view.findViewById(R.id.info_stats)
        status = view.findViewById(R.id.info_status)
        progress = view.findViewById(R.id.info_progress)
        calculate = view.findViewById(R.id.info_calculate)
        row(rows, getString(R.string.info_file), track.name)
        status.text = getString(R.string.info_reading)
        calculate.setOnClickListener { calculate() }
        dialog = AlertDialog.Builder(activity)
            .setTitle(R.string.info)
            .setView(view)
            .setNegativeButton(R.string.close, null)
            .create()
        dialog.setOnDismissListener {
            open = false
            reader.cancel()
        }
        dialog.window?.setBackgroundDrawableResource(R.drawable.bg_card)
        dialog.show()
        work({ reader.info() }, done = ::showInfo)
    }

    fun dismiss() = dialog.dismiss()

    /** Runs [read] on a thread of its own, then [done] here, unless the popup has been closed. */
    private fun <T> work(read: () -> T, failed: () -> Unit = {}, done: (T) -> Unit) {
        thread(name = "track info") {
            val result = runCatching(read)
            main.post {
                if (!open) return@post
                progress.visibility = View.GONE
                result.fold(done) { e ->
                    status.visibility = View.VISIBLE
                    status.text = activity.describeTrack(e)
                    failed()
                }
            }
        }
    }

    private fun showInfo(i: TrackInfo) {
        status.visibility = View.GONE
        val formatRow = row(rows, getString(R.string.info_format), format(i, i.durationUs))
        val durationRow = row(rows, getString(R.string.info_duration), if (i.durationUs > 0) clock(i.durationUs) else getString(R.string.info_unknown))
        exactDuration = { us ->
            durationRow.text = clock(us)
            formatRow.text = format(i, us)
        }
        val rate = if (i.sampleRate > 0) "${number(i.sampleRate / 1000.0, 3)} kHz" else getString(R.string.info_unknown)
        row(rows, getString(R.string.info_sample_rate), rate)
        row(
            rows, getString(R.string.info_bit_depth),
            when {
                i.bits > 0 && i.float -> getString(R.string.info_bits_float, i.bits)
                i.bits > 0 -> getString(R.string.info_bits, i.bits)
                i.mimeType in LOSSLESS -> getString(R.string.info_unknown)
                else -> getString(R.string.info_bits_lossy)
            },
        )
        header(rows, R.string.info_tags)
        for (t in i.tags) row(rows, label(t), t.value)
        if (i.tags.isEmpty()) row(rows, getString(R.string.info_no_tags), "")
        calculate.visibility = View.VISIBLE
        store.get(track)?.let { showStats(it) }
    }

    private fun calculate() {
        calculate.visibility = View.GONE
        status.visibility = View.VISIBLE
        status.text = getString(R.string.info_calculating)
        progress.isIndeterminate = true
        progress.visibility = View.VISIBLE
        awake(true)
        scrollToEnd()
        var last = 0L
        val read = {
            reader.stats { part ->
                val now = SystemClock.elapsedRealtime()
                if (now - last >= 250 && part > 0) {
                    last = now
                    main.post {
                        progress.isIndeterminate = false
                        progress.progress = (part * 100).toInt()
                    }
                }
            }
        }
        work(read, failed = {
            awake(false)
            calculate.visibility = View.VISIBLE // to try again
            scrollToEnd()
        }) { (s, durationUs) ->
            val measured = Measured(s, durationUs)
            store.put(track, measured)
            onMeasured()
            awake(false)
            status.visibility = View.GONE
            showStats(measured)
            scrollToEnd()
        }
    }

    /** The screen stays on while the track is measured. */
    private fun awake(on: Boolean) {
        val flag = WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        dialog.window?.run { if (on) addFlags(flag) else clearFlags(flag) }
    }

    private fun showStats(m: Measured) {
        val s = m.stats
        exactDuration(m.durationUs)
        calculate.setText(R.string.info_calculate_again)
        calculate.visibility = View.VISIBLE
        stats.removeAllViews()
        header(stats, R.string.info_stats)
        row(stats, getString(R.string.info_true_peak), level(s.truePeak, "dBTP"))
        row(stats, getString(R.string.info_rms), level(s.rms, "dBFS"))
        row(stats, getString(R.string.info_lufs_m), level(s.momentary, "LUFS"))
        row(stats, getString(R.string.info_lufs_s), level(s.shortTerm, "LUFS"))
        row(stats, getString(R.string.info_lufs_i), level(s.integrated, "LUFS"))
        row(stats, getString(R.string.info_lra), level(s.range, "LU"))
        val offset = Streaming.offset(s)
        if (offset != null) row(
            stats, getString(R.string.info_streaming),
            when {
                offset < 0 -> getString(R.string.info_streaming_down, tenths(-offset))
                offset > 0 -> getString(R.string.info_streaming_up, tenths(offset))
                else -> getString(R.string.info_streaming_same)
            },
        )
        showCurve(m)
    }

    /** The loudness along the track; a tap plays from there. */
    private fun showCurve(m: Measured) {
        val curve = m.stats.curve
        // a track shorter than 3 s has no curve; the results saved by the old versions do not have it yet
        if (curve == null && m.stats.shortTerm == null) return
        header(stats, R.string.curve_title)
        val note = TextView(activity).apply {
            setTextColor(activity.getColor(R.color.xena_muted))
            textSize = 12f
            id = R.id.curve_note
        }
        if (curve == null) {
            note.setText(R.string.curve_missing)
        } else {
            note.setText(R.string.curve_hint)
            val view = LoudnessCurveView(activity, curve, m.stats.integrated, m.durationUs)
            view.id = R.id.curve
            view.contentDescription = getString(R.string.curve_title)
            view.onRead = { part, level ->
                note.text = if (part == null) {
                    getString(R.string.curve_hint)
                } else {
                    clock((part * m.durationUs).toLong()) + " · " + (if (level <= -70) "−∞" else tenths(level)) + " LUFS"
                }
            }
            view.onPick = { part -> playAt((part * m.durationUs / 1000).toLong()) }
            stats.addView(view, ViewGroup.LayoutParams.MATCH_PARENT, (130 * activity.resources.displayMetrics.density).toInt())
        }
        // two lines kept free: the text under the finger is shorter than the hint
        note.setLines(if (curve == null) 2 else 3)
        stats.addView(note, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    private fun level(v: Double?, unit: String) = if (v == null) getString(R.string.info_too_short) else "${tenths(v)} $unit"

    /** «FLAC · stereo · 921 kbps · 34.5 MB». */
    private fun format(i: TrackInfo, durationUs: Long): String {
        val extension = track.name.substringAfterLast('.', "").uppercase()
        val codec = when (i.mimeType) {
            "audio/raw" -> if (extension == "WV") "WavPack" else if (extension.startsWith("AIF")) "AIFF (PCM)" else "$extension (PCM)"
            "audio/mpeg" -> "MP3"
            "audio/mpeg-L2" -> "MP2"
            "audio/mp4a-latm" -> "AAC"
            else -> i.mimeType.removePrefix("audio/").uppercase()
        }
        // the container too, when it says something more: «AAC (M4A)», «VORBIS (OGG)»
        val name = if (extension == "M4A" || extension == "OGG") "$codec ($extension)" else codec
        val parts = mutableListOf(name)
        when (i.channels) {
            0 -> Unit
            1 -> parts += getString(R.string.info_mono)
            2 -> parts += getString(R.string.info_stereo)
            else -> parts += getString(R.string.info_channels, i.channels)
        }
        val size = if (i.size > 0) i.size else track.size
        val bitrate = i.bitrate(durationUs)
        if (bitrate > 0) parts += "${(bitrate + 500) / 1000} kbps" + if (i.variableBitrate) " (VBR)" else ""
        if (size > 0) parts += Formatter.formatShortFileSize(activity, size)
        // no line break between a number and its unit
        return parts.joinToString(" · ") { it.replace(' ', '\u00a0') }
    }

    private fun label(t: Tag): String {
        val id = when (t.key) {
            "TITLE" -> R.string.tag_title
            "ARTIST" -> R.string.tag_artist
            "ALBUM" -> R.string.tag_album
            "ALBUMARTIST" -> R.string.tag_album_artist
            "TRACKNUMBER" -> R.string.tag_track
            "DISCNUMBER" -> R.string.tag_disc
            "DATE" -> R.string.tag_date
            "GENRE" -> R.string.tag_genre
            "COMPOSER" -> R.string.tag_composer
            "COMMENT" -> R.string.tag_comment
            Tags.COVER -> R.string.tag_cover
            else -> return t.key.lowercase().replaceFirstChar { it.uppercase() }
        }
        return getString(id)
    }

    private fun row(into: LinearLayout, label: String, value: String): TextView {
        val v = LayoutInflater.from(activity).inflate(R.layout.row_info, into, false)
        v.findViewById<TextView>(R.id.info_label).text = label
        into.addView(v)
        return v.findViewById<TextView>(R.id.info_value).apply { text = value }
    }

    private fun header(into: LinearLayout, text: Int) {
        into.addView(
            TextView(activity).apply {
                setText(text)
                setTextColor(activity.getColor(R.color.xena_accent))
                textSize = 13f
                setPadding(0, (12 * resources.displayMetrics.density).toInt(), 0, (4 * resources.displayMetrics.density).toInt())
            },
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
        )
    }

    private fun scrollToEnd() {
        val scroll = rows.parent.parent as ScrollView
        scroll.post { scroll.smoothScrollTo(0, scroll.getChildAt(0).height) }
    }

    private fun getString(id: Int, vararg args: Any) = activity.getString(id, *args)

    private fun number(v: Double, decimals: Int): String =
        NumberFormat.getInstance().apply { maximumFractionDigits = decimals }.format(v)

    private companion object {
        val LOSSLESS = setOf("audio/raw", "audio/flac", "audio/alac")
    }
}
