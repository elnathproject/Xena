/*
 * Xena: Android music player for S3 and WebDAV.
 * Copyright (C) 2026 Elnath Project. GPL-3.0-or-later: see the LICENSE file.
 */
package com.ciccarelli.xena.ui

import android.app.AlertDialog
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import android.text.format.Formatter
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import com.ciccarelli.xena.R
import com.ciccarelli.xena.data.LocalPaths
import com.ciccarelli.xena.download.Downloads
import com.ciccarelli.xena.info.MeasureDb
import com.ciccarelli.xena.source.Folder

/**
 * Settings of Xena itself, apart from the server connection (SettingsActivity): the folder of the
 * Phone view, the downloads folder and the measurements saved on the phone. MainActivity reads the
 * folders again when it comes back to the front.
 */
class PreferencesActivity : ComponentActivity() {

    private val pickLocal = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri == null) return@registerForActivityResult
        Folder.PHONE.save(this, uri)
        showFolders()
    }

    private val pickDownloads = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri == null) return@registerForActivityResult
        Folder.DOWNLOADS.save(this, uri) // chosen here: confirmed, as at the first download
        showFolders()
    }

    /** All the saved statistics, written where the system picker says. */
    private val saveMeasures = registerForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        if (uri == null) return@registerForActivityResult
        val phone = getString(R.string.tab_phone)
        Thread {
            val saved = runCatching {
                val csv = MeasureDb.of(this).statsCsv(phone)
                (contentResolver.openOutputStream(uri) ?: error("no stream")).use { it.write(csv.toByteArray()) }
            }.isSuccess
            runOnUiThread { Toast.makeText(this, if (saved) R.string.stats_saved else R.string.stats_not_saved, Toast.LENGTH_SHORT).show() }
        }.start()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_preferences)
        findViewById<Button>(R.id.local_change).setOnClickListener { pick(pickLocal, Folder.PHONE.tree(this) ?: MUSIC) }
        findViewById<Button>(R.id.downloads_change).setOnClickListener {
            pick(pickDownloads, Folder.DOWNLOADS.tree(this) ?: Folder.PHONE.tree(this) ?: MUSIC)
        }
        findViewById<Button>(R.id.export_measures).setOnClickListener { saveMeasures.launch(EXPORT_NAME) }
        findViewById<Button>(R.id.clear_measures).setOnClickListener { askClearMeasures() }
    }

    override fun onResume() {
        super.onResume()
        showFolders()
        showMeasures()
    }

    /** The folders in use, or «No folder chosen» with a Choose button. */
    private fun showFolders() {
        val local = Folder.PHONE.label(this)
        findViewById<TextView>(R.id.local_value).text = local ?: getString(R.string.prefs_no_folder)
        findViewById<Button>(R.id.local_change).setText(if (local != null) R.string.change else R.string.prefs_choose)
        val downloads = Downloads.tree(this)?.let { (Downloads.label(this) ?: "…") + "/" + LocalPaths.FOLDER }
        findViewById<TextView>(R.id.downloads_value).text = downloads ?: getString(R.string.prefs_no_folder)
        findViewById<Button>(R.id.downloads_change).setText(if (downloads != null) R.string.change else R.string.prefs_choose)
    }

    private fun pick(launcher: ActivityResultLauncher<Uri?>, start: Uri) {
        try {
            launcher.launch(start)
        } catch (e: android.content.ActivityNotFoundException) {
            Toast.makeText(this, R.string.err_generic, Toast.LENGTH_SHORT).show()
        }
    }

    /** Count and size of the saved measurements, read away from the main thread. */
    private fun showMeasures() {
        Thread {
            val (count, bytes) = MeasureDb.of(this).usage()
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                val n = count.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                findViewById<TextView>(R.id.measures_count).text = resources.getQuantityString(R.plurals.measures_count, n, n)
                findViewById<TextView>(R.id.measures_space).text = getString(R.string.measures_space, Formatter.formatShortFileSize(this, bytes))
                findViewById<Button>(R.id.export_measures).isEnabled = count > 0
            }
        }.start()
    }

    private fun askClearMeasures() {
        AlertDialog.Builder(this)
            .setMessage(R.string.measures_clear_ask)
            .setPositiveButton(R.string.measures_clear_ok) { _, _ ->
                Thread {
                    MeasureDb.of(this).clear()
                    runOnUiThread { if (!isDestroyed) showMeasures() }
                }.start()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private companion object {
        const val EXPORT_NAME = "Xena - statistics.csv"
        val MUSIC: Uri = DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:Music")
    }
}
