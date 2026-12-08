/*
 * Xena: Android music player for S3 and WebDAV.
 * Copyright (C) 2026 Elnath Project. GPL-3.0-or-later: see the LICENSE file.
 */
package com.ciccarelli.xena.eq

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * The chosen headphone correction and the cached AutoEq index.
 *
 * The choice is saved with the whole text of its ParametricEQ.txt, so the correction keeps working
 * offline and is applied by the playback service without any network access; it stays in use at
 * every start until another one is chosen or it is turned off. Favorites (for example the two
 * headphones one owns) are saved the same way, whole, and can be switched to without the network. The index (about
 * 9000 models, 850 kB) is checked at every start of the app with a conditional request (ETag): when
 * AutoEq has not changed, GitHub answers 304 and nothing is downloaded; when new profiles have been
 * added, the new index replaces the saved copy. Without network the saved copy is used.
 */
class EqStore(context: Context) {
    private val app = context.applicationContext
    val prefs: SharedPreferences = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val indexFile = File(app.filesDir, "autoeq_index.md")

    /** Label of the chosen model («Sennheiser HD 600 · oratory1990»), or null when off. */
    val label: String? get() = prefs.getString(KEY_LABEL, null)

    /** The correction to apply, or null when off or when the saved text cannot be read. */
    fun current(): AutoEq.Eq? {
        val text = prefs.getString(KEY_TEXT, null) ?: return null
        return AutoEq.parseParametric(text).takeIf { it.filters.isNotEmpty() }
    }

    /** Turns the correction off, remembering it for [turnOn]. */
    fun turnOff() {
        val text = prefs.getString(KEY_TEXT, null)
        val edit = prefs.edit().remove(KEY_LABEL).remove(KEY_TEXT)
        if (text != null) edit.putString(KEY_LAST_LABEL, label.orEmpty()).putString(KEY_LAST_TEXT, text)
        edit.apply()
    }

    /** Label of the correction turned off last, which [turnOn] brings back; null if there is none. */
    val lastLabel: String? get() = prefs.getString(KEY_LAST_LABEL, null)?.takeIf { prefs.contains(KEY_LAST_TEXT) }

    /** Brings back the correction turned off last (no network); false if there is none. */
    fun turnOn(): Boolean {
        val text = prefs.getString(KEY_LAST_TEXT, null) ?: return false
        use(prefs.getString(KEY_LAST_LABEL, null).orEmpty(), text)
        return true
    }

    /** Downloads and saves the profile. Network: call it off the main thread. */
    @Throws(IOException::class)
    fun choose(profile: AutoEq.Profile) {
        use(profile.label, fetch(profile))
    }

    /** A favorite: label and the whole ParametricEQ.txt, usable offline. */
    data class Favorite(val label: String, val text: String)

    fun favorites(): List<Favorite> {
        val raw = prefs.getString(KEY_FAVORITES, null) ?: return emptyList()
        val list = try {
            val a = JSONArray(raw)
            (0 until a.length()).map { a.getJSONObject(it).let { o -> Favorite(o.getString("label"), o.getString("text")) } }
        } catch (e: JSONException) {
            emptyList()
        }
        return list.sortedBy { it.label.lowercase() }
    }

    fun isFavorite(label: String) = favorites().any { it.label == label }

    /** Switches to a favorite: no network. */
    fun use(favorite: Favorite) = use(favorite.label, favorite.text)

    /** Adds the profile to the favorites, downloading it (network) unless it is the one in use. */
    @Throws(IOException::class)
    fun addFavorite(profile: AutoEq.Profile) {
        val text = if (label == profile.label) prefs.getString(KEY_TEXT, null) ?: fetch(profile) else fetch(profile)
        saveFavorites(favorites().filter { it.label != profile.label } + Favorite(profile.label, text))
    }

    fun removeFavorite(label: String) = saveFavorites(favorites().filter { it.label != label })

    private fun saveFavorites(list: List<Favorite>) {
        val a = JSONArray()
        list.forEach { a.put(JSONObject().put("label", it.label).put("text", it.text)) }
        prefs.edit().putString(KEY_FAVORITES, a.toString()).apply()
    }

    private fun use(label: String, text: String) {
        prefs.edit().putString(KEY_LABEL, label).putString(KEY_TEXT, text).apply()
    }

    private fun fetch(profile: AutoEq.Profile): String {
        val text = download(profile.parametricUrl)
        if (AutoEq.parseParametric(text).filters.isEmpty()) throw IOException("no filters in the profile")
        return text
    }

    /**
     * Brings the saved index up to date with AutoEq. Returns the number of models added since the
     * previous copy (0 when nothing changed). Network: call it off the main thread.
     */
    @Synchronized
    @Throws(IOException::class)
    fun sync(): Int {
        val etag = prefs.getString(KEY_ETAG, null)?.takeIf { indexFile.exists() }
        val conn = URL(AutoEq.INDEX_URL).openConnection() as HttpURLConnection
        try {
            setUp(conn)
            if (etag != null) conn.setRequestProperty("If-None-Match", etag)
            val code = conn.responseCode
            if (code == HttpURLConnection.HTTP_NOT_MODIFIED) return 0
            if (code != 200) throw IOException("HTTP $code")
            val text = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val parsed = AutoEq.parseIndex(text)
            if (parsed.isEmpty()) throw IOException("empty index")
            val before = if (indexFile.exists()) AutoEq.parseIndex(indexFile.readText()).size else parsed.size
            val tmp = File(indexFile.path + ".tmp")
            tmp.writeText(text)
            if (!tmp.renameTo(indexFile)) throw IOException("cannot save the index")
            prefs.edit().putString(KEY_ETAG, conn.getHeaderField("ETag")).apply()
            return (parsed.size - before).coerceAtLeast(0)
        } finally {
            conn.disconnect()
        }
    }

    /** The saved index; downloaded first if there is none yet. Network the first time. */
    @Throws(IOException::class)
    fun index(): List<AutoEq.Profile> {
        if (!indexFile.exists()) sync()
        return AutoEq.parseIndex(indexFile.readText())
    }

    private fun setUp(conn: HttpURLConnection) {
        conn.connectTimeout = 15_000
        conn.readTimeout = 30_000
        conn.setRequestProperty("User-Agent", "Xena")
    }

    private fun download(url: String): String {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            setUp(conn)
            val code = conn.responseCode
            if (code != 200) throw IOException("HTTP $code")
            return conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    companion object {
        const val PREFS = "xena_eq"
        const val KEY_LABEL = "label"
        const val KEY_TEXT = "text"
        private const val KEY_ETAG = "index_etag"
        private const val KEY_FAVORITES = "favorites"
        private const val KEY_LAST_LABEL = "last_label"
        private const val KEY_LAST_TEXT = "last_text"
    }
}
