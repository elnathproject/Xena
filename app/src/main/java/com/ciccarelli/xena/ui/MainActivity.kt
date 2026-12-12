/*
 * Xena: Android music player for S3 and WebDAV.
 * Copyright (C) 2026 Elnath Project. GPL-3.0-or-later: see the LICENSE file.
 */
package com.ciccarelli.xena.ui

import android.Manifest
import android.app.AlertDialog
import android.content.ComponentName
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.net.Uri
import android.provider.DocumentsContract
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.PopupMenu
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.ciccarelli.xena.R
import com.ciccarelli.xena.data.ConfigStore
import com.ciccarelli.xena.data.Library
import com.ciccarelli.xena.data.LocalPaths
import com.ciccarelli.xena.data.MediaIds
import com.ciccarelli.xena.data.SearchIndex
import com.ciccarelli.xena.data.Where
import com.ciccarelli.xena.download.DownloadService
import com.ciccarelli.xena.download.Downloads
import com.ciccarelli.xena.eq.EqStore
import com.ciccarelli.xena.playback.PlaybackService
import com.ciccarelli.xena.source.Folder
import com.ciccarelli.xena.info.StatsStore
import com.ciccarelli.xena.source.PhoneConfig
import com.ciccarelli.xena.source.SourceConfig
import com.google.common.util.concurrent.ListenableFuture
import java.io.IOException
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Folder browsing and player controls (dark interface «B»). At the top, where the music comes from:
 * the server (S3 bucket or WebDAV) or a folder of the phone, where the downloads also go; then
 * tappable breadcrumb chips, large folder name, round play button, numbered tracks, and the player
 * at the bottom with a draggable progress bar, which expands to show time, shuffle and repeat.
 * Press and hold a track or a folder of the server to download it, or a track to queue it or to
 * read its info. Next to Server and Phone, the headphones switch the headphone correction on and
 * off; the magnifier searches the folder on screen and its subfolders.
 */
class MainActivity : ComponentActivity() {
    private lateinit var sources: LinearLayout
    private lateinit var crumbs: LinearLayout
    private lateinit var crumbsScroll: HorizontalScrollView
    private lateinit var titleView: TextView
    private lateinit var subtitleView: TextView
    private lateinit var statusView: TextView
    private lateinit var listView: ListView
    private lateinit var playFolder: ImageButton
    private lateinit var playerBar: View
    private lateinit var nowPlaying: TextView
    private lateinit var cover: ImageView
    private var coverHash: Int? = null // artwork currently shown, to decode it only when it changes
    private lateinit var playPause: ImageButton
    private lateinit var progress: SeekBar
    private lateinit var playerMore: View
    private lateinit var timePosition: TextView
    private lateinit var timeDuration: TextView
    private lateinit var shuffle: ImageButton
    private lateinit var repeat: ImageButton
    private var expanded = false
    private lateinit var eqToggle: ImageButton
    private lateinit var eqStore: EqStore
    private lateinit var searchBar: View
    private lateinit var searchField: EditText

    /** Words typed in the search bar: the list shows only the folders and tracks that match. */
    private var query = ""

    /** [content] filtered by [query], with what the search found in the subfolders: what the list shows. */
    private var shown = Library.Content(emptyList(), emptyList(), 0)

    /**
     * The folders and tracks below the folder where the search was first opened, gathered in the
     * background; kept for [INDEX_LIFE] while Xena is open, for the searches in that folder and in those
     * inside it. [indexOf] says of which view and source it is.
     */
    private var index: SearchIndex? = null
    private var indexOf = ""
    private var indexTime = 0L
    private var indexStop: AtomicBoolean? = null
    private var refreshPosted = false

    /** True once the folder on screen has been listed: only then the search can speak in the status line. */
    private var listed = false

    /** A track found by the search in another folder: played as soon as its folder is open. */
    private var playAfterLoad: String? = null

    // Kept in a field: SharedPreferences holds its listeners only weakly.
    private val eqListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> main.post { updateEqToggle() } }

    /** True while a finger drags the bar: the automatic update does not move it. */
    private var seeking = false

    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var where = Where.REMOTE
    private var config: SourceConfig? = null
    private var prefix = ""
    private var content = Library.Content(emptyList(), emptyList(), 0)

    /** Server view: names of the tracks of this folder already downloaded (✓). */
    private var local: Set<String> = emptySet()
    private var loadId = 0
    private var info: InfoDialog? = null
    private var folderStats: FolderStatsDialog? = null
    private val adapter = EntryAdapter()
    private val durations by lazy { Durations(this) { adapter.notifyDataSetChanged() } }
    private val tabs = mutableMapOf<Where, TextView>()

    /** Download asked before the downloads folder was chosen: it starts once the folder is chosen. */
    private var waitingDownload: List<String>? = null

    private val pickPhoneFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri == null) return@registerForActivityResult
        Folder.PHONE.save(this, uri)
        switchTo(Where.PHONE)
    }

    private val pickDownloadsFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        val waiting = waitingDownload
        waitingDownload = null
        if (uri == null) return@registerForActivityResult
        Folder.DOWNLOADS.save(this, uri)
        Toast.makeText(this, getString(R.string.dl_where, downloadsPath()), Toast.LENGTH_LONG).show()
        if (waiting != null) startDownload(waiting) else refreshLocal()
    }

    /** Table of a folder waiting for the place chosen in the system picker. */
    private var waitingCsv: String? = null

    private val saveCsv = registerForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        val csv = waitingCsv
        waitingCsv = null
        if (uri == null) return@registerForActivityResult
        val saved = csv != null && runCatching {
            (contentResolver.openOutputStream(uri) ?: error("no stream")).use { it.write(csv.toByteArray()) }
        }.isSuccess
        Toast.makeText(this, if (saved) R.string.stats_saved else R.string.stats_not_saved, Toast.LENGTH_SHORT).show()
    }

    private val downloadsChanged: () -> Unit = { main.post { refreshLocal() } }

    private companion object {
        /** «Parent folder» row at the top of the list. */
        val UP = Any()

        /** How long what the search gathered stays valid: then the subfolders are read again. */
        const val INDEX_LIFE = 10 * 60 * 1000L

        /** The most rows a search shows. */
        const val LIMIT = 500
    }

    private var controllerFuture: ListenableFuture<MediaController>? = null
    private val controller: MediaController?
        get() = controllerFuture?.takeIf { it.isDone }?.let { runCatching { it.get() }.getOrNull() }?.takeIf { it.isConnected }

    private val tick = object : Runnable {
        override fun run() {
            updateProgress()
            main.postDelayed(this, 500)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        if (savedInstanceState == null) syncAutoEq()
        sources = findViewById(R.id.sources)
        crumbs = findViewById(R.id.crumbs)
        crumbsScroll = findViewById(R.id.crumbs_scroll)
        titleView = findViewById(R.id.title)
        subtitleView = findViewById(R.id.subtitle)
        statusView = findViewById(R.id.status)
        listView = findViewById(R.id.list)
        playFolder = findViewById(R.id.play_folder)
        playerBar = findViewById(R.id.player_bar)
        nowPlaying = findViewById(R.id.now_playing)
        cover = findViewById(R.id.cover)
        cover.clipToOutline = true // rounded corners from bg_cover
        playPause = findViewById(R.id.play_pause)
        progress = findViewById(R.id.progress)
        playerMore = findViewById(R.id.player_more)
        timePosition = findViewById(R.id.time_position)
        timeDuration = findViewById(R.id.time_duration)
        shuffle = findViewById(R.id.shuffle)
        repeat = findViewById(R.id.repeat)
        eqToggle = findViewById(R.id.eq_toggle)
        eqStore = EqStore(this)
        searchBar = findViewById(R.id.search_bar)
        searchField = findViewById(R.id.search_field)
        where = uiPrefs.getString("where", null)?.let { w -> Where.values().firstOrNull { it.name == w } } ?: Where.REMOTE
        expanded = uiPrefs.getBoolean("expanded", false)

        for (w in Where.values()) {
            val chip = layoutInflater.inflate(R.layout.chip, sources, false) as TextView
            chip.text = getString(
                when (w) {
                    Where.REMOTE -> R.string.tab_remote
                    Where.PHONE -> R.string.tab_phone
                },
            )
            chip.setOnClickListener { onTab(w) }
            sources.addView(chip)
            tabs[w] = chip
        }
        updateTabs()

        listView.adapter = adapter
        listView.setOnItemClickListener { _, _, position, _ ->
            when (val item = adapter.getItem(position)) {
                UP -> open(Library.parent(prefix))
                is Library.Folder -> open(item.prefix)
                is Library.Track -> {
                    // the whole folder, also when searching; a track found in a subfolder opens its own
                    val i = content.tracks.indexOfFirst { it.key == item.key }
                    if (i >= 0) {
                        playFrom(i)
                    } else {
                        open(Library.parent(item.key))
                        playAfterLoad = item.key
                    }
                }
            }
        }
        listView.setOnItemLongClickListener { _, view, position, _ -> itemMenu(view, adapter.getItem(position)) }
        // tapping the track title opens the folder it is playing from, in its own view
        nowPlaying.setOnClickListener {
            val id = controller?.currentMediaItem?.mediaId ?: return@setOnClickListener
            val (w, key) = MediaIds.parse(id) ?: return@setOnClickListener
            val folder = Library.parent(key)
            if (w != where) {
                switchTo(w, folder)
            } else {
                val root = config?.root ?: return@setOnClickListener
                if (folder.startsWith(root) && folder != prefix) open(folder)
            }
        }
        // the handle, the cover art or the card itself show or hide time, shuffle and repeat
        val toggle = View.OnClickListener { setExpanded(!expanded) }
        findViewById<View>(R.id.expand).setOnClickListener(toggle)
        cover.setOnClickListener(toggle)
        playerBar.setOnClickListener(toggle)
        shuffle.setOnClickListener {
            val c = controller ?: return@setOnClickListener
            c.shuffleModeEnabled = !c.shuffleModeEnabled
            Toast.makeText(this, if (c.shuffleModeEnabled) R.string.shuffle_on else R.string.shuffle_off, Toast.LENGTH_SHORT).show()
        }
        repeat.setOnClickListener {
            val c = controller ?: return@setOnClickListener
            c.repeatMode = when (c.repeatMode) {
                Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
                Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
                else -> Player.REPEAT_MODE_OFF
            }
            val text = when (c.repeatMode) {
                Player.REPEAT_MODE_ALL -> R.string.repeat_all
                Player.REPEAT_MODE_ONE -> R.string.repeat_one
                else -> R.string.repeat_off
            }
            Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
        }
        progress.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, value: Int, fromUser: Boolean) {}
            override fun onStartTrackingTouch(bar: SeekBar) {
                seeking = true
            }
            override fun onStopTrackingTouch(bar: SeekBar) {
                seeking = false
                val c = controller ?: return
                val d = c.duration
                if (d != C.TIME_UNSET && d > 0) c.seekTo(d * bar.progress / 1000)
            }
        })
        playFolder.setOnClickListener { playFrom(0) }
        findViewById<ImageButton>(R.id.previous).setOnClickListener { controller?.seekToPreviousMediaItem() }
        findViewById<ImageButton>(R.id.next).setOnClickListener { controller?.seekToNextMediaItem() }
        playPause.setOnClickListener {
            controller?.let { c ->
                if (c.isPlaying) {
                    c.pause()
                } else {
                    if (c.playbackState == Player.STATE_IDLE) c.prepare() // stopped from the notification
                    c.play()
                }
            }
        }
        findViewById<View>(R.id.menu).setOnClickListener { showMenu(it) }
        findViewById<View>(R.id.queue).setOnClickListener { controller?.let { QueueDialog(this, it).show() } }
        findViewById<View>(R.id.open_analyzer).setOnClickListener { startActivity(Intent(this, AnalyzerActivity::class.java)) }
        // headphones: a tap switches the correction off, or back on with the last profile;
        // with no profile yet, and with a long press, the list of the models opens
        eqToggle.setOnClickListener {
            when {
                eqStore.label != null -> {
                    eqStore.turnOff()
                    Toast.makeText(this, R.string.eq_turned_off, Toast.LENGTH_SHORT).show()
                }
                eqStore.turnOn() -> Toast.makeText(this, getString(R.string.eq_set, eqStore.label.orEmpty()), Toast.LENGTH_SHORT).show()
                else -> EqDialog(this).show()
            }
        }
        eqToggle.setOnLongClickListener {
            EqDialog(this).show()
            true
        }
        findViewById<View>(R.id.search).setOnClickListener { if (searchBar.visibility == View.VISIBLE) closeSearch() else openSearch() }
        findViewById<View>(R.id.search_close).setOnClickListener { closeSearch() }
        searchField.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                query = s?.toString().orEmpty()
                applyFilter()
            }
        })
        searchField.setOnEditorActionListener { _, action, _ ->
            if (action == EditorInfo.IME_ACTION_SEARCH) hideKeyboard()
            action == EditorInfo.IME_ACTION_SEARCH
        }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    searchBar.visibility == View.VISIBLE -> closeSearch()
                    canGoUp() -> open(Library.parent(prefix))
                    else -> finish()
                }
            }
        })
        // first start with nothing set up: ask where the music is
        if (savedInstanceState == null && !uiPrefs.contains("where") && ConfigStore(this).load() == null) askWhere()
    }

    override fun onStart() {
        super.onStart()
        Downloads.listeners += downloadsChanged
        eqStore.prefs.registerOnSharedPreferenceChangeListener(eqListener)
        updateEqToggle()
        val cfg = configFor(where)
        if (cfg != config) {
            // settings changed, or first start: reopen the last folder opened in this view
            config = cfg
            prefix = cfg?.let { lastPrefix(it) } ?: ""
            load()
        } else if (content.folders.isEmpty() && content.tracks.isEmpty()) {
            load()
        }
        connectController()
        main.post(tick)
    }

    override fun onStop() {
        Downloads.listeners -= downloadsChanged
        eqStore.prefs.unregisterOnSharedPreferenceChangeListener(eqListener)
        main.removeCallbacks(tick)
        controllerFuture?.let { MediaController.releaseFuture(it) }
        controllerFuture = null
        super.onStop()
    }

    override fun onDestroy() {
        info?.dismiss()
        folderStats?.dismiss()
        durations.close()
        indexStop?.set(true)
        io.shutdownNow()
        super.onDestroy()
    }

    /**
     * At every start: checks whether AutoEq has new headphone profiles (one conditional request,
     * nothing downloaded when the list is unchanged). Silent without network.
     */
    private fun syncAutoEq() {
        val app = applicationContext
        Thread {
            val added = try {
                EqStore(app).sync()
            } catch (e: IOException) {
                0
            }
            if (added > 0) main.post {
                Toast.makeText(app, resources.getQuantityString(R.plurals.eq_new_profiles, added, added), Toast.LENGTH_SHORT).show()
            }
        }.start()
    }

    private fun showMenu(anchor: View) {
        PopupMenu(this, anchor).apply {
            menuInflater.inflate(R.menu.main, menu)
            menu.findItem(R.id.action_download_folder).isVisible =
                where == Where.REMOTE && (content.tracks.isNotEmpty() || content.folders.isNotEmpty())
            menu.findItem(R.id.action_folder_stats).isVisible = config != null && content.tracks.isNotEmpty()
            setOnMenuItemClickListener {
                when (it.itemId) {
                    R.id.action_refresh -> load()
                    R.id.action_download_folder ->
                        download(content.tracks.map { t -> t.key } + content.folders.map { f -> f.prefix })
                    R.id.action_folder_stats -> folderStats(titleView.text.toString(), content.tracks)
                    R.id.action_phone_folder -> folderDialog(Folder.PHONE)
                    R.id.action_downloads_folder -> folderDialog(Folder.DOWNLOADS)
                    R.id.action_eq -> EqDialog(this@MainActivity).show()
                    R.id.action_settings -> startActivity(Intent(this@MainActivity, SettingsActivity::class.java))
                    R.id.action_about -> about()
                }
                true
            }
            show()
        }
    }

    /** Headphones in amber while the correction is on, grey while it is off. */
    private fun updateEqToggle() {
        val on = eqStore.label != null
        eqToggle.setColorFilter(getColor(if (on) R.color.xena_accent else R.color.xena_muted))
        eqToggle.contentDescription = when {
            on -> getString(R.string.eq_toggle_on, eqStore.label)
            eqStore.lastLabel != null -> getString(R.string.eq_toggle_off, eqStore.lastLabel)
            else -> getString(R.string.eq_toggle)
        }
    }

    private fun openSearch() {
        startIndex()
        searchBar.visibility = View.VISIBLE
        searchField.requestFocus()
        getSystemService(InputMethodManager::class.java).showSoftInput(searchField, InputMethodManager.SHOW_IMPLICIT)
    }

    /** Hides the search bar and shows the whole folder again. */
    private fun closeSearch() {
        if (searchBar.visibility != View.VISIBLE && query.isEmpty()) return
        hideKeyboard()
        searchBar.visibility = View.GONE
        searchField.setText("") // through the watcher: query = "", whole list
    }

    private fun hideKeyboard() {
        getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(searchField.windowToken, 0)
    }

    private fun indexId() = where.name + "|" + config?.id

    /**
     * Starts gathering the folders and tracks below the folder on screen, unless what was gathered
     * already covers it: same source, a folder that contains this one, not older than [INDEX_LIFE].
     */
    private fun startIndex() {
        val cfg = config ?: return
        val old = index
        if (old != null && indexOf == indexId() && prefix.startsWith(old.root) && old.failure == null &&
            (!old.complete || SystemClock.elapsedRealtime() - indexTime < INDEX_LIFE)
        ) {
            return
        }
        indexStop?.set(true)
        val built = SearchIndex(prefix)
        val stop = AtomicBoolean(false)
        index = built
        indexOf = indexId()
        indexTime = SystemClock.elapsedRealtime()
        indexStop = stop
        Thread {
            try {
                val walked = cfg.client().walk(built.root, { stop.get() }) { piece ->
                    built.add(piece)
                    main.post { refreshSoon() }
                }
                built.unreadable = walked.unreadable
                built.cut = walked.cut && !stop.get()
            } catch (e: Exception) {
                built.failure = e
            }
            built.complete = true
            main.post { if (index === built) applyFilter() }
        }.apply {
            name = "xena-search"
            isDaemon = true
        }.start()
    }

    /** While the subfolders are read, the results grow: the list is redone at most a few times a second. */
    private fun refreshSoon() {
        if (refreshPosted) return
        refreshPosted = true
        main.postDelayed({
            refreshPosted = false
            if (query.isNotBlank()) applyFilter()
        }, 400)
    }

    /** Recomputes the rows after a new listing or a new search. */
    private fun applyFilter() {
        val here = Library.filter(content, query)
        val idx = index?.takeIf { query.isNotBlank() && indexOf == indexId() && prefix.startsWith(it.root) }
        val found = idx?.search(query, prefix)
        shown = if (found == null) here else Library.Content(
            (here.folders + found.folders).distinct(),
            (here.tracks + found.tracks).distinctBy { it.key },
            content.otherFiles,
        )
        adapter.notifyDataSetChanged()
        val status = when {
            query.isBlank() || !listed -> null
            idx == null -> if (shown.tracks.isEmpty() && shown.folders.isEmpty()) getString(R.string.search_none) else ""
            !idx.complete -> resources.getQuantityString(R.plurals.search_reading, idx.trackCount, idx.trackCount)
            else -> listOfNotNull(
                idx.failure?.let { getString(R.string.search_failed, describe(it)) },
                getString(R.string.search_none).takeIf { shown.tracks.isEmpty() && shown.folders.isEmpty() },
                getString(R.string.search_more, LIMIT).takeIf { found?.more == true },
                idx.unreadable.takeIf { it > 0 }?.let { resources.getQuantityString(R.plurals.search_unreadable, it, it) },
                getString(R.string.search_cut).takeIf { idx.cut },
            ).joinToString("\n")
        }
        if (status != null) {
            searchStatus = status
            showStatus(status)
        } else if (searchStatus.isNotEmpty() && statusView.text.toString() == searchStatus) {
            searchStatus = ""
            showStatus("")
        }
    }

    /** The last line the search wrote in the status line, to clear it when the search ends. */
    private var searchStatus = ""

    /** A row of the server view already downloaded: only rows of the folder on screen are known. */
    private fun isLocal(key: String, name: String) =
        Library.parent(key.trimEnd('/')) == prefix && LocalPaths.segment(name) in local

    /** ⋮ → About: what Xena is, version, credits, author and license, with links that open in the browser. */
    private fun about() {
        val version = runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull().orEmpty()
        val pad = (22 * resources.displayMetrics.density).toInt()
        val text = TextView(this).apply {
            text = android.text.Html.fromHtml(
                "<p>" + getString(R.string.about_version, version) + "</p>" + getString(R.string.about_text),
                android.text.Html.FROM_HTML_MODE_LEGACY, // a blank line between paragraphs
            )
            movementMethod = android.text.method.LinkMovementMethod.getInstance()
            setLinkTextColor(getColor(R.color.xena_accent))
            setTextColor(getColor(R.color.xena_text))
            textSize = 14f
            setLineSpacing(0f, 1.15f)
            setPadding(pad, pad / 2, pad, 0)
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.app_name)
            .setView(android.widget.ScrollView(this).apply { addView(text) })
            .setPositiveButton(R.string.close, null)
            .create()
        dialog.window?.setBackgroundDrawableResource(R.drawable.bg_card)
        dialog.show()
    }

    /** «Where is your music?» on the first start: the server settings, or a folder of the phone. */
    private fun askWhere() {
        AlertDialog.Builder(this)
            .setTitle(R.string.start_title)
            .setItems(arrayOf(getString(R.string.start_remote), getString(R.string.start_phone))) { _, which ->
                if (which == 0) {
                    switchTo(Where.REMOTE)
                    startActivity(Intent(this, SettingsActivity::class.java))
                } else {
                    switchTo(Where.PHONE)
                }
            }
            .show()
    }

    private fun configFor(w: Where): SourceConfig? = when (w) {
        Where.REMOTE -> ConfigStore(this).load()
        Where.PHONE -> PhoneConfig.load(this)
    }

    private fun onTab(w: Where) {
        if (w != where) {
            switchTo(w)
        } else if (config == null) {
            if (w == Where.PHONE) choosePhoneFolder() else if (w == Where.REMOTE) startActivity(Intent(this, SettingsActivity::class.java))
        }
    }

    /** Shows another view, in [folder] or in the last folder opened there. */
    private fun switchTo(w: Where, folder: String? = null) {
        closeSearch()
        where = w
        uiPrefs.edit().putString("where", w.name).apply()
        updateTabs()
        val cfg = configFor(w)
        config = cfg
        prefix = when {
            cfg == null -> ""
            folder != null && folder.startsWith(cfg.root) -> folder.also { rememberPrefix(cfg, it) }
            else -> lastPrefix(cfg)
        }
        load()
        if (cfg == null && w == Where.PHONE) choosePhoneFolder()
    }

    private fun updateTabs() {
        for ((w, chip) in tabs) {
            val on = w == where
            chip.background = getDrawable(if (on) R.drawable.bg_chip_selected else R.drawable.bg_chip)
            chip.setTextColor(getColor(if (on) R.color.xena_bg else R.color.xena_chip_text))
        }
    }

    private val music: Uri
        get() = DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:Music")

    /** The picker opens on the folder already chosen, or on Music. */
    private fun choosePhoneFolder() = pick(pickPhoneFolder, Folder.PHONE.tree(this) ?: music)

    /** The picker opens on the downloads folder, or on the folder shown in the Phone view, or on Music. */
    private fun chooseDownloadsFolder() {
        val phone = PhoneConfig.load(this)
        val shown = if (where == Where.PHONE && phone != null) phone.source().find(prefix) else null
        pick(pickDownloadsFolder, Folder.DOWNLOADS.tree(this) ?: shown ?: phone?.tree ?: music)
    }

    private fun pick(launcher: androidx.activity.result.ActivityResultLauncher<Uri?>, start: Uri) {
        try {
            launcher.launch(start)
        } catch (e: android.content.ActivityNotFoundException) {
            Toast.makeText(this, R.string.err_generic, Toast.LENGTH_SHORT).show()
        }
    }

    /** «mp3/Xena»: where the downloads go. */
    private fun downloadsPath() = (Downloads.label(this) ?: "…") + "/" + LocalPaths.FOLDER

    /** ⋮ → Phone folder or Downloads folder: the folder in use, and a button to change it. */
    private fun folderDialog(folder: Folder) {
        val message = when (folder) {
            Folder.PHONE -> Folder.PHONE.label(this)?.let { getString(R.string.folder_phone_current, it) }
                ?: getString(R.string.folder_phone_none)
            Folder.DOWNLOADS -> if (Downloads.tree(this) != null) {
                getString(R.string.folder_downloads_current, downloadsPath())
            } else {
                getString(R.string.folder_downloads_none)
            }
        }
        AlertDialog.Builder(this)
            .setTitle(if (folder == Folder.PHONE) R.string.menu_phone_folder else R.string.menu_downloads_folder)
            .setMessage(message)
            .setNegativeButton(R.string.close, null)
            .setPositiveButton(R.string.change) { _, _ ->
                if (folder == Folder.PHONE) choosePhoneFolder() else chooseDownloadsFolder()
            }
            .show()
    }

    /** The last folder opened in a view, if it is still inside its starting folder. */
    private fun lastPrefix(cfg: SourceConfig): String {
        val saved = uiPrefs.getString("last:${cfg.id}", null)
            ?: uiPrefs.getString("lastPrefix", null)?.takeIf { uiPrefs.getString("lastSource", null) == cfg.id } // ≤ 0.5
        return saved?.takeIf { it.startsWith(cfg.root) } ?: cfg.root
    }

    private fun rememberPrefix(cfg: SourceConfig, p: String) {
        uiPrefs.edit().putString("last:${cfg.id}", p).apply()
    }

    private fun open(newPrefix: String) {
        playAfterLoad = null
        closeSearch()
        prefix = newPrefix
        config?.let { rememberPrefix(it, newPrefix) }
        load()
    }

    /** Menu of a row: queue, download (or remove the download) and info of a track; download and
     * statistics of a folder. */
    private fun itemMenu(anchor: View, item: Any): Boolean {
        val cfg = config ?: return false
        val actions = mutableListOf<Pair<String, () -> Unit>>()
        when (where) {
            Where.REMOTE -> when (item) {
                is Library.Track -> if (isLocal(item.key, item.name)) {
                    actions += getString(R.string.dl_remove) to { removeDownload(Downloads.path(cfg.label, item.key), Library.title(item.name), Folder.DOWNLOADS) }
                } else {
                    actions += getString(R.string.dl_track) to { download(listOf(item.key)) }
                }
                is Library.Folder -> {
                    actions += getString(R.string.dl_folder) to { download(listOf(item.prefix)) }
                    if (isLocal(item.prefix, item.name)) {
                        actions += getString(R.string.dl_remove_folder) to { removeDownload(Downloads.path(cfg.label, item.prefix), item.name, Folder.DOWNLOADS) }
                    }
                }
            }
            // in the folder of the phone, only what Xena downloaded can be deleted from here
            Where.PHONE -> when (item) {
                is Library.Track -> if (item.key.startsWith(LocalPaths.FOLDER + "/")) {
                    actions += getString(R.string.dl_remove) to { removeDownload(item.key, Library.title(item.name), Folder.PHONE) }
                }
                is Library.Folder -> if (item.prefix.startsWith(LocalPaths.FOLDER + "/")) {
                    actions += getString(R.string.dl_remove_folder) to { removeDownload(item.prefix, item.name, Folder.PHONE) }
                }
            }
        }
        if (item is Library.Track) {
            actions.add(0, getString(R.string.queue_next) to { enqueue(item, next = true) })
            actions.add(1, getString(R.string.queue_add) to { enqueue(item, next = false) })
            actions += getString(R.string.info) to { showInfo(item) }
        }
        if (item is Library.Folder) actions += getString(R.string.stats_folder) to { folderStats(item) }
        if (actions.isEmpty()) return false
        PopupMenu(this, anchor).apply {
            actions.forEachIndexed { i, (title, _) -> menu.add(0, i, i, title) }
            setOnMenuItemClickListener {
                actions[it.itemId].second()
                true
            }
            show()
        }
        return true
    }

    /** Name, tags and format of a track, and its loudness on request. */
    private fun showInfo(track: Library.Track, onMeasured: () -> Unit = {}) {
        val cfg = config ?: return
        info?.dismiss()
        info = InfoDialog(this, track, MediaIds.of(where, track.key), StatsStore(this, cfg.id), onMeasured) { ms -> playAt(track, ms) }
            .also { it.show() }
    }

    /** Statistics of a folder of the list, which has to be read first. */
    private fun folderStats(folder: Library.Folder) {
        val cfg = config ?: return
        io.execute {
            val result = runCatching { Library.content(folder.prefix, cfg.client().list(folder.prefix)).tracks }
            runOnUiThread {
                if (isDestroyed || config != cfg) return@runOnUiThread
                result.onSuccess { folderStats(folder.name, it) }
                    .onFailure { Toast.makeText(this, describe(it), Toast.LENGTH_LONG).show() }
            }
        }
    }

    private fun folderStats(name: String, tracks: List<Library.Track>) {
        val cfg = config ?: return
        if (tracks.isEmpty()) {
            Toast.makeText(this, R.string.stats_no_tracks, Toast.LENGTH_SHORT).show()
            return
        }
        val w = where
        folderStats?.dismiss()
        folderStats = FolderStatsDialog(
            this, name, tracks, StatsStore(this, cfg.id),
            mediaId = { MediaIds.of(w, it.key) },
            openInfo = { track, onMeasured -> showInfo(track, onMeasured) },
            export = { fileName, csv ->
                waitingCsv = csv
                saveCsv.launch(fileName)
            },
        ).also { it.show() }
    }

    /** «Play next» (after the track playing) or «Add to queue» (at the end). */
    private fun enqueue(track: Library.Track, next: Boolean) {
        val c = controller
        if (c == null) {
            Toast.makeText(this, R.string.player_not_ready, Toast.LENGTH_SHORT).show()
            connectController()
            return
        }
        val item = mediaItem(track)
        if (c.mediaItemCount == 0) {
            c.setMediaItems(listOf(item))
            c.prepare()
        } else if (next) {
            // after the current track in the order of play; with shuffle, simply after it in the list
            c.addMediaItem(c.currentMediaItemIndex + 1, item)
        } else {
            c.addMediaItem(item)
        }
        Toast.makeText(this, getString(if (next) R.string.queue_added_next else R.string.queue_added, Library.title(track.name)), Toast.LENGTH_SHORT).show()
    }

    /**
     * Keys of tracks, or prefixes of folders, of the server. The files go into the «Xena» folder
     * inside the downloads folder. The first time Xena says where that is (the folder of the phone,
     * if there is one) and asks to confirm it or choose another; without a folder it asks to choose one.
     */
    private fun download(keys: List<String>) {
        if (keys.isEmpty()) return
        val tree = Downloads.tree(this)
        val other = android.content.DialogInterface.OnClickListener { _, _ ->
            waitingDownload = keys
            chooseDownloadsFolder()
        }
        when {
            tree == null || !Folder.canWrite(this, tree) -> AlertDialog.Builder(this)
                .setMessage(R.string.dl_choose_folder)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.choose_folder, other)
                .show()
            !Downloads.confirmed(this) -> AlertDialog.Builder(this)
                .setMessage(getString(R.string.dl_confirm, downloadsPath()))
                .setNeutralButton(R.string.cancel, null)
                .setNegativeButton(R.string.dl_other_folder, other)
                .setPositiveButton(R.string.dl_ok) { _, _ ->
                    Folder.DOWNLOADS.save(this, tree) // confirmed: it stays, even if the folder of the phone changes
                    startDownload(keys)
                }
                .show()
            else -> startDownload(keys)
        }
    }

    private fun startDownload(keys: List<String>) {
        askNotificationPermission()
        Downloads.pending += keys.filterNot { it.endsWith("/") }
        DownloadService.enqueue(this, keys)
        Toast.makeText(this, R.string.dl_started, Toast.LENGTH_SHORT).show()
        adapter.notifyDataSetChanged()
    }

    /** [path]: inside [folder] («Xena/bucket/Album/01.mp3», or a folder ending in «/»). */
    private fun removeDownload(path: String, name: String, folder: Folder) {
        AlertDialog.Builder(this)
            .setMessage(getString(R.string.dl_delete_confirm, name))
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.dl_delete) { _, _ ->
                io.execute {
                    val ok = runCatching {
                        val tree = (if (folder == Folder.PHONE) Folder.PHONE.tree(this) else Downloads.tree(this)) ?: error("no folder")
                        val phone = com.ciccarelli.xena.source.PhoneSource(contentResolver, tree)
                        phone.delete(phone.find(path) ?: error("not found"))
                    }.isSuccess
                    Downloads.changed()
                    runOnUiThread {
                        if (!ok) Toast.makeText(this, R.string.dl_delete_failed, Toast.LENGTH_SHORT).show()
                        if (where == Where.PHONE) load()
                    }
                }
            }
            .show()
    }

    /** Server view: the ✓ and «…» marks after a download or a deletion. */
    private fun refreshLocal() {
        val cfg = config
        if (where != Where.REMOTE || cfg == null) return
        val shown = prefix
        io.execute {
            val names = Downloads.names(this, cfg.label, shown)
            runOnUiThread {
                if (where == Where.REMOTE && prefix == shown) {
                    local = names
                    adapter.notifyDataSetChanged()
                }
            }
        }
    }

    private val uiPrefs by lazy { getSharedPreferences("xena_ui", MODE_PRIVATE) }

    /** Going up stops at the starting folder chosen in the settings. */
    private fun canGoUp() = prefix.length > (config?.root ?: "").length

    private fun load() {
        val cfg = config
        val id = ++loadId
        val current = prefix
        val w = where
        showHeader(cfg, current)
        subtitleView.text = ""
        playFolder.isEnabled = false
        content = Library.Content(emptyList(), emptyList(), 0)
        shown = content
        local = emptySet()
        listed = false
        adapter.notifyDataSetChanged()
        if (cfg == null) {
            showStatus(getString(if (w == Where.PHONE) R.string.phone_none else R.string.no_settings))
            return
        }
        showStatus(getString(R.string.loading))
        io.execute {
            val result = try {
                Result.success(Library.content(current, cfg.client().list(current)))
            } catch (e: Exception) {
                Result.failure(e)
            }
            val names = if (w == Where.REMOTE) Downloads.names(this, cfg.label, current) else emptySet()
            runOnUiThread {
                if (id == loadId) {
                    local = names
                    durations.open(cfg.id) { MediaIds.of(w, it.key) }
                    show(result)
                }
            }
        }
    }

    /** Breadcrumb chips (from the root of the source to the current folder) and folder name. */
    private fun showHeader(cfg: SourceConfig?, p: String) {
        crumbs.removeAllViews()
        if (cfg == null) {
            titleView.text = getString(R.string.app_name)
            return
        }
        val segments = p.trimEnd('/').split('/').filter { it.isNotEmpty() }
        val chips = mutableListOf(cfg.label to "")
        var acc = ""
        for (s in segments.dropLast(1)) {
            acc += "$s/"
            chips += s to acc
        }
        for ((label, target) in chips) {
            val chip = layoutInflater.inflate(R.layout.chip, crumbs, false) as TextView
            chip.text = label
            if (target.length >= cfg.root.length) { // ancestors of the current folder inside the starting folder
                chip.setOnClickListener { open(target) }
            } else {
                chip.alpha = 0.5f // above the starting folder: cannot go there
            }
            crumbs.addView(chip)
        }
        crumbsScroll.post { crumbsScroll.fullScroll(View.FOCUS_RIGHT) }
        titleView.text = segments.lastOrNull() ?: cfg.label
    }

    private fun showStatus(text: String) {
        statusView.text = text
        statusView.visibility = if (text.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun show(result: Result<Library.Content>) {
        result.onFailure {
            playAfterLoad = null
            content = Library.Content(emptyList(), emptyList(), 0)
            shown = content
            adapter.notifyDataSetChanged()
            showStatus(describe(it))
            return
        }
        content = result.getOrThrow()
        listed = true
        playFolder.isEnabled = content.tracks.isNotEmpty()
        subtitleView.text = listOfNotNull(
            count(R.plurals.count_tracks, content.tracks.size),
            count(R.plurals.count_folders, content.folders.size),
            count(R.plurals.count_other_files, content.otherFiles),
        ).joinToString(" · ")
        showStatus(
            when {
                content.folders.isEmpty() && content.tracks.isEmpty() && content.otherFiles > 0 ->
                    getString(R.string.no_tracks)
                content.folders.isEmpty() && content.tracks.isEmpty() -> getString(R.string.empty_folder)
                else -> ""
            },
        )
        applyFilter()
        playAfterLoad?.let { key ->
            playAfterLoad = null
            val i = content.tracks.indexOfFirst { it.key == key }
            if (i >= 0) playFrom(i)
        }
    }

    private fun count(plural: Int, n: Int) = if (n == 0) null else resources.getQuantityString(plural, n, n)

    private fun playFrom(index: Int, ms: Long = 0L, items: List<MediaItem> = content.tracks.map { mediaItem(it) }) {
        val c = controller
        if (c == null) {
            Toast.makeText(this, R.string.player_not_ready, Toast.LENGTH_SHORT).show()
            connectController()
            return
        }
        askNotificationPermission()
        c.setMediaItems(items, index, ms)
        c.prepare()
        c.play()
    }

    /** Plays [track] from a moment: where it is, if it is the one playing; otherwise as a tap on it does. */
    private fun playAt(track: Library.Track, ms: Long) {
        val c = controller
        if (c != null && c.currentMediaItem?.mediaId == MediaIds.of(where, track.key)) {
            c.seekTo(ms)
            if (c.playbackState == Player.STATE_IDLE) c.prepare()
            c.play()
            return
        }
        val index = content.tracks.indexOfFirst { it.key == track.key }
        // from the statistics of a folder that is not open, the track alone
        if (index >= 0) playFrom(index, ms) else playFrom(0, ms, listOf(mediaItem(track, Library.parent(track.key))))
    }

    /** A track as the player queues it; the album is the name of its [folder], by default the one on screen. */
    private fun mediaItem(track: Library.Track, folder: String = prefix): MediaItem {
        val album = Library.folderName(folder).ifEmpty { config?.label.orEmpty() }
        return MediaItem.Builder()
            .setMediaId(MediaIds.of(where, track.key))
            .setMediaMetadata(MediaMetadata.Builder().setTitle(Library.title(track.name)).setAlbumTitle(album).build())
            .build()
    }

    private fun connectController() {
        controllerFuture?.let { f ->
            // still connecting, or connected: nothing to do; disconnected (the service closed): reconnect
            if (!f.isDone || controller != null) return
            MediaController.releaseFuture(f)
            controllerFuture = null
        }
        val token = SessionToken(this, ComponentName(this, PlaybackService::class.java))
        val future = MediaController.Builder(this, token)
            .setListener(object : MediaController.Listener {
                override fun onDisconnected(controller: MediaController) = updateBar()
            })
            .buildAsync()
        controllerFuture = future
        future.addListener({
            val c = controller ?: return@addListener
            c.addListener(object : Player.Listener {
                override fun onEvents(player: Player, events: Player.Events) = updateBar()
                override fun onPlayerError(error: PlaybackException) {
                    Toast.makeText(this@MainActivity, playbackError(error), Toast.LENGTH_LONG).show()
                }
            })
            updateBar()
        }, ContextCompat.getMainExecutor(this))
    }

    private fun updateBar() {
        adapter.notifyDataSetChanged() // highlight the track that is playing
        val c = controller
        if (c == null || c.mediaItemCount == 0) {
            playerBar.visibility = View.GONE
            return
        }
        playerBar.visibility = View.VISIBLE
        val title = c.mediaMetadata.title?.toString().orEmpty()
        if (nowPlaying.text.toString() != title) nowPlaying.text = title // a new text restarts the scrolling
        nowPlaying.isSelected = c.isPlaying // a long title scrolls while the track plays
        showCover(c.mediaMetadata.artworkData)
        playPause.setImageResource(if (c.isPlaying) R.drawable.ic_pause else R.drawable.ic_play)
        playerMore.visibility = if (expanded) View.VISIBLE else View.GONE
        val accent = getColor(R.color.xena_accent)
        val muted = getColor(R.color.xena_muted)
        shuffle.setColorFilter(if (c.shuffleModeEnabled) accent else muted)
        repeat.setImageResource(if (c.repeatMode == Player.REPEAT_MODE_ONE) R.drawable.ic_repeat_one else R.drawable.ic_repeat)
        repeat.setColorFilter(if (c.repeatMode == Player.REPEAT_MODE_OFF) muted else accent)
        updateProgress()
    }

    private fun setExpanded(value: Boolean) {
        expanded = value
        uiPrefs.edit().putBoolean("expanded", value).apply()
        updateBar()
    }

    /** «3:07», or «1:02:45» past the hour. */
    private fun time(ms: Long): String {
        val s = (ms / 1000).coerceAtLeast(0)
        return if (s >= 3600) {
            String.format(Locale.ROOT, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60)
        } else {
            String.format(Locale.ROOT, "%d:%02d", s / 60, s % 60)
        }
    }

    /** Shows the cover art embedded in the track (the same one the media widget shows). */
    private fun showCover(data: ByteArray?) {
        val hash = data?.contentHashCode()
        if (hash == coverHash) return
        coverHash = hash
        val bitmap = data?.let { decodeCover(it) }
        cover.setImageBitmap(bitmap)
        cover.visibility = if (bitmap != null) View.VISIBLE else View.GONE
    }

    /** Decodes the image scaled down to about the size of the box, to keep memory low. */
    private fun decodeCover(data: ByteArray): android.graphics.Bitmap? {
        val target = (64 * resources.displayMetrics.density).toInt()
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (minOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= target) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        return BitmapFactory.decodeByteArray(data, 0, data.size, opts)
    }

    private fun updateProgress() {
        val c = controller ?: return
        val d = c.duration
        val known = d != C.TIME_UNSET && d > 0
        // draggable only when the duration is known and the track allows seeking
        progress.isEnabled = known && c.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)
        if (expanded) {
            timePosition.text = time(if (seeking && known) d * progress.progress / 1000 else c.currentPosition)
            timeDuration.text = if (known) time(d) else ""
        }
        if (seeking) return
        progress.progress = if (known) (c.currentPosition * 1000 / d).toInt().coerceIn(0, 1000) else 0
    }

    private fun playbackError(e: PlaybackException) = when (e.errorCode) {
        PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS ->
            getString(R.string.play_err_http)
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ->
            getString(R.string.play_err_network)
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
        PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES ->
            getString(R.string.play_err_format)
        else -> getString(R.string.play_err_other, e.errorCodeName)
    }

    private fun askNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
    }

    /** Rows: folders with an amber «▸», numbered tracks with the format on the right, current track highlighted. */
    private inner class EntryAdapter : BaseAdapter() {
        private fun up() = if (canGoUp() && query.isBlank()) 1 else 0 // also while loading or after an error
        override fun getCount() = up() + shown.folders.size + shown.tracks.size
        override fun getItem(position: Int): Any {
            val p = position - up()
            return when {
                p < 0 -> UP
                p < shown.folders.size -> shown.folders[p]
                else -> shown.tracks[p - shown.folders.size]
            }
        }
        override fun getItemId(position: Int) = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val v = convertView ?: layoutInflater.inflate(R.layout.row_entry, parent, false)
            val marker = v.findViewById<TextView>(R.id.marker)
            val name = v.findViewById<TextView>(R.id.name)
            val format = v.findViewById<TextView>(R.id.format)
            val path = v.findViewById<TextView>(R.id.path)
            // in the results of a search, where a row is, when it is not in the folder on screen
            val inside = when (val item = getItem(position)) {
                is Library.Folder -> Library.parent(item.prefix)
                is Library.Track -> Library.parent(item.key)
                else -> prefix
            }.removePrefix(prefix).trimEnd('/')
            path.text = inside.replace("/", " / ")
            path.visibility = if (inside.isEmpty()) View.GONE else View.VISIBLE
            val duration = v.findViewById<TextView>(R.id.duration)
            duration.visibility = if (getItem(position) is Library.Track) View.VISIBLE else View.GONE
            val text = getColor(R.color.xena_text)
            val faint = getColor(R.color.xena_faint)
            val accent = getColor(R.color.xena_accent)
            when (val item = getItem(position)) {
                UP -> {
                    marker.text = "⬆"
                    marker.setTextColor(accent)
                    name.text = getString(R.string.up)
                    name.setTextColor(getColor(R.color.xena_muted))
                    format.text = Library.folderName(Library.parent(prefix)).ifEmpty { config?.label.orEmpty() }
                    v.background = null
                }
                is Library.Folder -> {
                    marker.text = "▸"
                    marker.setTextColor(accent)
                    name.text = item.name
                    name.setTextColor(text)
                    format.text = ""
                    v.background = null
                }
                is Library.Track -> {
                    val playing = controller?.currentMediaItem?.mediaId == MediaIds.of(where, item.key)
                    val number = content.tracks.indexOf(item) + 1 // 0: found by the search in a subfolder
                    marker.text = if (playing) "♪" else if (number > 0) number.toString() else ""
                    marker.setTextColor(if (playing) accent else faint)
                    name.text = Library.title(item.name)
                    name.setTextColor(if (playing) getColor(R.color.xena_accent_light) else text)
                    duration.text = durations.of(item)?.takeIf { it > 0 }?.let { clock(it) }.orEmpty()
                    val ext = item.name.substringAfterLast('.', "").uppercase()
                    format.text = when {
                        where != Where.REMOTE -> ext
                        isLocal(item.key, item.name) -> "✓ $ext" // downloaded: plays without network
                        item.key in Downloads.pending -> "… $ext"
                        else -> ext
                    }
                    v.background = if (playing) getDrawable(R.drawable.bg_selected) else null
                }
            }
            return v
        }
    }
}
