/*
 * Xena: Android music player for S3 and WebDAV.
 * Copyright (C) 2026 Elnath Project. GPL-3.0-or-later: see the LICENSE file.
 */
package com.ciccarelli.xena.ui

import android.app.Activity
import android.app.AlertDialog
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.util.TypedValue
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import com.ciccarelli.xena.R
import com.ciccarelli.xena.eq.AutoEq
import com.ciccarelli.xena.eq.EqStore
import java.io.IOException
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Choice of the headphone correction: the favorites at the top (★), then the AutoEq models, a
 * search field over both, and a button to turn the correction off. A tap uses a model, a long
 * press adds it to the favorites or removes it. Favorites are saved whole, so they work offline and
 * appear before the AutoEq list has loaded. The playback service picks up the choice at once.
 * Downloads run on their own thread, so they never hold up the loading of folders.
 */
class EqDialog(private val activity: Activity) {
    private val store = EqStore(activity)
    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var all: List<AutoEq.Profile> = emptyList()
    private var loaded = false

    /** A row of the list: a saved favorite, or a model of the AutoEq index. */
    private sealed class Row {
        abstract val label: String
        data class Fav(val favorite: EqStore.Favorite) : Row() {
            override val label get() = favorite.label
        }
        data class Model(val profile: AutoEq.Profile) : Row() {
            override val label get() = profile.label
        }
    }

    private var rows: List<Row> = emptyList()

    fun show() {
        val pad = dp(20)
        val current = TextView(activity)
        val search = EditText(activity).apply {
            hint = activity.getString(R.string.eq_search)
            isSingleLine = true
        }
        val status = TextView(activity).apply { text = activity.getString(R.string.eq_loading) }
        val adapter = ArrayAdapter<String>(activity, android.R.layout.simple_list_item_1, mutableListOf())
        val list = ListView(activity).apply { this.adapter = adapter }
        val credit = TextView(activity).apply {
            text = activity.getString(R.string.eq_credit)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            alpha = 0.7f
        }
        val layout = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, dp(8), pad, 0)
            addView(current)
            addView(search)
            addView(status)
            addView(list, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, activity.resources.displayMetrics.heightPixels / 2))
            addView(credit)
        }
        val dialog = AlertDialog.Builder(activity)
            .setTitle(R.string.eq_title)
            .setView(layout)
            .setNegativeButton(android.R.string.cancel, null)
            .setNeutralButton(R.string.eq_off) { _, _ ->
                store.turnOff()
                Toast.makeText(activity, R.string.eq_turned_off, Toast.LENGTH_SHORT).show()
            }
            .create()
        dialog.setOnDismissListener { io.shutdown() }

        fun showCurrent() {
            current.text = store.label?.let { activity.getString(R.string.eq_current, it) } ?: activity.getString(R.string.eq_none)
        }

        fun refresh() {
            val words = search.text.toString().lowercase(Locale.ROOT).split(' ').filter { it.isNotBlank() }
            fun matches(label: String) = label.lowercase(Locale.ROOT).let { l -> words.all { l.contains(it) } }
            val favorites = store.favorites()
            val favLabels = favorites.map { it.label }.toSet()
            rows = favorites.filter { matches(it.label) }.map { Row.Fav(it) } +
                all.filter { it.label !in favLabels && matches(it.label) }.map { Row.Model(it) }
            adapter.clear()
            adapter.addAll(rows.map { if (it is Row.Fav) "★ ${it.label}" else it.label })
            val models = rows.count { it is Row.Model }
            status.text = when {
                loaded -> activity.resources.getQuantityString(R.plurals.eq_matches, models, models) +
                    " · " + activity.getString(R.string.eq_long_press)
                else -> activity.getString(R.string.eq_loading)
            }
        }

        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) = refresh()
        })

        /** Runs a download off the main thread; on success [done], on failure the error in the status line. */
        fun network(waiting: String, work: () -> Unit, done: () -> Unit) {
            status.text = waiting
            list.isEnabled = false
            io.execute {
                val error = try {
                    work()
                    null
                } catch (e: IOException) {
                    e.message ?: e.javaClass.simpleName
                }
                main.post {
                    list.isEnabled = true
                    if (error == null) done() else status.text = activity.getString(R.string.eq_error, error)
                }
            }
        }

        list.setOnItemClickListener { _, _, position, _ ->
            when (val row = rows.getOrNull(position)) {
                is Row.Fav -> {
                    store.use(row.favorite)
                    Toast.makeText(activity, activity.getString(R.string.eq_set, row.label), Toast.LENGTH_SHORT).show()
                    dialog.dismiss()
                }
                is Row.Model -> network(activity.getString(R.string.eq_downloading, row.label), { store.choose(row.profile) }) {
                    Toast.makeText(activity, activity.getString(R.string.eq_set, row.label), Toast.LENGTH_SHORT).show()
                    dialog.dismiss()
                }
                null -> Unit
            }
        }

        list.setOnItemLongClickListener { _, _, position, _ ->
            when (val row = rows.getOrNull(position)) {
                is Row.Fav -> {
                    store.removeFavorite(row.label)
                    Toast.makeText(activity, activity.getString(R.string.eq_fav_removed, row.label), Toast.LENGTH_SHORT).show()
                    refresh()
                }
                is Row.Model -> network(activity.getString(R.string.eq_downloading, row.label), { store.addFavorite(row.profile) }) {
                    Toast.makeText(activity, activity.getString(R.string.eq_fav_added, row.label), Toast.LENGTH_SHORT).show()
                    refresh()
                }
                null -> Unit
            }
            true
        }

        showCurrent()
        refresh() // favorites at once, before the AutoEq list
        dialog.show()
        io.execute {
            val result = try {
                Result.success(store.index())
            } catch (e: IOException) {
                Result.failure(e)
            }
            main.post {
                if (!dialog.isShowing) return@post
                result.onSuccess {
                    all = it.sortedBy { p -> p.label.lowercase(Locale.ROOT) }
                    loaded = true
                    refresh()
                }.onFailure {
                    status.text = activity.getString(R.string.eq_error, it.message ?: it.javaClass.simpleName)
                }
            }
        }
    }

    private fun dp(v: Int) = (v * activity.resources.displayMetrics.density).toInt()
}
