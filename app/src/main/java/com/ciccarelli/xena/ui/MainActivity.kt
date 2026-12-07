/*
 * Xena: Android music player for S3 and WebDAV.
 * Copyright (C) 2026 Elnath Project. GPL-3.0-or-later: see the LICENSE file.
 */
package com.ciccarelli.xena.ui

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.PopupMenu
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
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
import com.ciccarelli.xena.eq.EqStore
import com.ciccarelli.xena.playback.PlaybackService
import com.ciccarelli.xena.source.SourceConfig
import com.google.common.util.concurrent.ListenableFuture
import java.io.IOException
import java.util.concurrent.Executors

/**
 * Folder browsing of the source (S3 bucket or WebDAV server) and player controls (dark interface «B»):
 * tappable breadcrumb chips, large folder name, round play button, numbered tracks,
 * player at the bottom with a draggable progress bar.
 */
class MainActivity : ComponentActivity() {
    private lateinit var crumbs: LinearLayout
    private lateinit var crumbsScroll: HorizontalScrollView
    private lateinit var titleView: TextView
    private lateinit var subtitleView: TextView
    private lateinit var statusView: TextView
    private lateinit var listView: ListView
    private lateinit var playFolder: Button
    private lateinit var playerBar: View
    private lateinit var nowPlaying: TextView
    private lateinit var cover: ImageView
    private var coverHash: Int? = null // artwork currently shown, to decode it only when it changes
    private lateinit var playPause: Button
    private lateinit var progress: SeekBar

    /** True while a finger drags the bar: the automatic update does not move it. */
    private var seeking = false

    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var config: SourceConfig? = null
    private var prefix = ""
    private var content = Library.Content(emptyList(), emptyList(), 0)
    private var loadId = 0
    private var settingsOpened = false
    private val adapter = EntryAdapter()

    private companion object {
        /** «Parent folder» row at the top of the list. */
        val UP = Any()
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
        prefix = savedInstanceState?.getString("prefix") ?: ""

        listView.adapter = adapter
        listView.setOnItemClickListener { _, _, position, _ ->
            when (val item = adapter.getItem(position)) {
                UP -> open(Library.parent(prefix))
                is Library.Folder -> open(item.prefix)
                is Library.Track -> playFrom(content.tracks.indexOf(item))
            }
        }
        // tapping the track title opens the folder it is playing from
        nowPlaying.setOnClickListener {
            val key = controller?.currentMediaItem?.mediaId ?: return@setOnClickListener
            val folder = Library.parent(key)
            val root = config?.root ?: ""
            if (folder.startsWith(root) && folder != prefix) open(folder)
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
        findViewById<Button>(R.id.previous).setOnClickListener { controller?.seekToPreviousMediaItem() }
        findViewById<Button>(R.id.next).setOnClickListener { controller?.seekToNextMediaItem() }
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
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                val root = config?.root ?: ""
                if (canGoUp()) open(Library.parent(prefix)) else finish()
            }
        })
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("prefix", prefix)
    }

    override fun onStart() {
        super.onStart()
        val cfg = ConfigStore(this).load()
        if (cfg == null) {
            showHeader(null, "")
            showStatus(getString(R.string.no_settings))
            if (!settingsOpened) {
                settingsOpened = true // only on first start: going back does not reopen it in a loop
                startActivity(Intent(this, SettingsActivity::class.java))
            }
            return
        }
        val changed = cfg != config
        config = cfg
        if (changed && prefix.isEmpty()) {
            // reopen the last folder opened with this source, if it is still inside the starting folder
            val last = uiPrefs.getString("lastPrefix", null)
            if (last != null && uiPrefs.getString("lastSource", null) == cfg.id) prefix = last
        }
        if (changed && !prefix.startsWith(cfg.root)) prefix = cfg.root
        if (changed || content.folders.isEmpty() && content.tracks.isEmpty()) load()
        connectController()
        main.post(tick)
    }

    override fun onStop() {
        main.removeCallbacks(tick)
        controllerFuture?.let { MediaController.releaseFuture(it) }
        controllerFuture = null
        super.onStop()
    }

    override fun onDestroy() {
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
            setOnMenuItemClickListener {
                when (it.itemId) {
                    R.id.action_refresh -> load()
                    R.id.action_eq -> EqDialog(this@MainActivity).show()
                    R.id.action_settings -> startActivity(Intent(this@MainActivity, SettingsActivity::class.java))
                }
                true
            }
            show()
        }
    }

    private fun open(newPrefix: String) {
        prefix = newPrefix
        config?.let { uiPrefs.edit().putString("lastPrefix", newPrefix).putString("lastSource", it.id).apply() }
        load()
    }

    private val uiPrefs by lazy { getSharedPreferences("xena_ui", MODE_PRIVATE) }

    /** Going up stops at the starting folder chosen in the settings. */
    private fun canGoUp() = prefix.length > (config?.root ?: "").length

    private fun load() {
        val cfg = config ?: return
        val id = ++loadId
        val current = prefix
        showHeader(cfg, current)
        subtitleView.text = ""
        showStatus(getString(R.string.loading))
        playFolder.isEnabled = false
        content = Library.Content(emptyList(), emptyList(), 0)
        adapter.notifyDataSetChanged()
        io.execute {
            val result = try {
                Result.success(Library.content(current, cfg.client().list(current)))
            } catch (e: IOException) {
                Result.failure(e)
            }
            runOnUiThread { if (id == loadId) show(result) }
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
            content = Library.Content(emptyList(), emptyList(), 0)
            adapter.notifyDataSetChanged()
            showStatus(describe(it))
            return
        }
        content = result.getOrThrow()
        adapter.notifyDataSetChanged()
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
    }

    private fun count(plural: Int, n: Int) = if (n == 0) null else resources.getQuantityString(plural, n, n)

    private fun playFrom(index: Int) {
        val c = controller
        if (c == null) {
            Toast.makeText(this, R.string.player_not_ready, Toast.LENGTH_SHORT).show()
            connectController()
            return
        }
        askNotificationPermission()
        val album = Library.folderName(prefix).ifEmpty { config?.label.orEmpty() }
        val items = content.tracks.map {
            MediaItem.Builder()
                .setMediaId(it.key)
                .setMediaMetadata(
                    MediaMetadata.Builder().setTitle(Library.title(it.name)).setAlbumTitle(album).build(),
                )
                .build()
        }
        c.setMediaItems(items, index, 0L)
        c.prepare()
        c.play()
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
        nowPlaying.text = c.mediaMetadata.title ?: ""
        showCover(c.mediaMetadata.artworkData)
        playPause.text = if (c.isPlaying) "⏸" else "▶"
        updateProgress()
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
        private fun up() = if (canGoUp()) 1 else 0 // also while loading or after an error
        override fun getCount() = up() + content.folders.size + content.tracks.size
        override fun getItem(position: Int): Any {
            val p = position - up()
            return when {
                p < 0 -> UP
                p < content.folders.size -> content.folders[p]
                else -> content.tracks[p - content.folders.size]
            }
        }
        override fun getItemId(position: Int) = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val v = convertView ?: layoutInflater.inflate(R.layout.row_entry, parent, false)
            val marker = v.findViewById<TextView>(R.id.marker)
            val name = v.findViewById<TextView>(R.id.name)
            val format = v.findViewById<TextView>(R.id.format)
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
                    val playing = controller?.currentMediaItem?.mediaId == item.key
                    marker.text = if (playing) "♪" else (content.tracks.indexOf(item) + 1).toString()
                    marker.setTextColor(if (playing) accent else faint)
                    name.text = Library.title(item.name)
                    name.setTextColor(if (playing) getColor(R.color.xena_accent_light) else text)
                    format.text = item.name.substringAfterLast('.', "").uppercase()
                    v.background = if (playing) getDrawable(R.drawable.bg_selected) else null
                }
            }
            return v
        }
    }
}
