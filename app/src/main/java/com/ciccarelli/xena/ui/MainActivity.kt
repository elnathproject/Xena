/*
 * Xena: lettore musicale Android per un bucket S3.
 * Copyright (C) 2026 Alessandro Ciccarelli. GPL-3.0-or-later: vedi il file LICENSE.
 */
package com.ciccarelli.xena.ui

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.ciccarelli.xena.R
import com.ciccarelli.xena.data.ConfigStore
import com.ciccarelli.xena.data.Library
import com.ciccarelli.xena.playback.PlaybackService
import com.ciccarelli.xena.s3.S3Client
import com.ciccarelli.xena.s3.S3Config
import com.google.common.util.concurrent.ListenableFuture
import java.io.IOException
import java.util.concurrent.Executors

/** Navigazione per cartelle del bucket e controlli del lettore. */
class MainActivity : ComponentActivity() {
    private lateinit var pathView: TextView
    private lateinit var statusView: TextView
    private lateinit var listView: ListView
    private lateinit var playFolder: Button
    private lateinit var playerBar: View
    private lateinit var nowPlaying: TextView
    private lateinit var playPause: Button

    private val io = Executors.newSingleThreadExecutor()
    private var config: S3Config? = null
    private var prefix = ""
    private var content = Library.Content(emptyList(), emptyList(), 0)
    private var loadId = 0
    private var settingsOpened = false

    private var controllerFuture: ListenableFuture<MediaController>? = null
    private val controller: MediaController?
        get() = controllerFuture?.takeIf { it.isDone }?.let { runCatching { it.get() }.getOrNull() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        pathView = findViewById(R.id.path)
        statusView = findViewById(R.id.status)
        listView = findViewById(R.id.list)
        playFolder = findViewById(R.id.play_folder)
        playerBar = findViewById(R.id.player_bar)
        nowPlaying = findViewById(R.id.now_playing)
        playPause = findViewById(R.id.play_pause)
        prefix = savedInstanceState?.getString("prefix") ?: ""

        listView.setOnItemClickListener { _, _, position, _ ->
            val folders = content.folders
            if (position < folders.size) open(folders[position].prefix) else playFrom(position - folders.size)
        }
        playFolder.setOnClickListener { playFrom(0) }
        findViewById<Button>(R.id.previous).setOnClickListener { controller?.seekToPreviousMediaItem() }
        findViewById<Button>(R.id.next).setOnClickListener { controller?.seekToNextMediaItem() }
        playPause.setOnClickListener {
            controller?.let { c -> if (c.isPlaying) c.pause() else c.play() }
        }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                val root = config?.root ?: ""
                if (prefix.length > root.length) open(Library.parent(prefix)) else finish()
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
            pathView.text = ""
            statusView.text = "Inserisci i dati di accesso al bucket dal menu Impostazioni."
            statusView.visibility = View.VISIBLE
            if (!settingsOpened) {
                settingsOpened = true // solo al primo avvio: tornando indietro non si riapre in ciclo
                startActivity(Intent(this, SettingsActivity::class.java))
            }
            return
        }
        val changed = cfg != config
        config = cfg
        if (changed && !prefix.startsWith(cfg.root)) prefix = cfg.root
        if (changed || content.folders.isEmpty() && content.tracks.isEmpty()) load()
        connectController()
    }

    override fun onStop() {
        controllerFuture?.let { MediaController.releaseFuture(it) }
        controllerFuture = null
        super.onStop()
    }

    override fun onDestroy() {
        io.shutdownNow()
        super.onDestroy()
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.main, menu)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean = when (item.itemId) {
        R.id.action_refresh -> { load(); true }
        R.id.action_settings -> { startActivity(Intent(this, SettingsActivity::class.java)); true }
        else -> super.onOptionsItemSelected(item)
    }

    private fun open(newPrefix: String) {
        prefix = newPrefix
        load()
    }

    private fun load() {
        val cfg = config ?: return
        val id = ++loadId
        val current = prefix
        pathView.text = pathLabel(cfg, current)
        statusView.text = "Caricamento…"
        statusView.visibility = View.VISIBLE
        playFolder.isEnabled = false
        listView.adapter = null
        io.execute {
            val result = try {
                Result.success(Library.content(current, S3Client(cfg).list(current)))
            } catch (e: IOException) {
                Result.failure(e)
            }
            runOnUiThread { if (id == loadId) show(result) }
        }
    }

    private fun show(result: Result<Library.Content>) {
        result.onFailure {
            content = Library.Content(emptyList(), emptyList(), 0)
            statusView.text = it.message ?: "Errore."
            statusView.visibility = View.VISIBLE
            return
        }
        content = result.getOrThrow()
        val labels = content.folders.map { "📁  ${it.name}" } + content.tracks.map { "♪  ${it.name}" }
        listView.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, labels)
        playFolder.isEnabled = content.tracks.isNotEmpty()
        statusView.visibility = if (labels.isEmpty() || content.tracks.isEmpty()) View.VISIBLE else View.GONE
        statusView.text = when {
            labels.isEmpty() && content.otherFiles > 0 -> "Nessun brano in questa cartella (${content.otherFiles} file non audio)."
            labels.isEmpty() -> "Cartella vuota."
            content.tracks.isEmpty() -> "Nessun brano in questa cartella: apri una sottocartella."
            else -> ""
        }
    }

    private fun pathLabel(cfg: S3Config, p: String) = cfg.bucket + "/" + p

    private fun playFrom(index: Int) {
        val c = controller
        if (c == null) {
            Toast.makeText(this, "Il lettore non è ancora pronto: riprova tra un momento.", Toast.LENGTH_SHORT).show()
            connectController()
            return
        }
        askNotificationPermission()
        val album = Library.folderName(prefix).ifEmpty { config?.bucket.orEmpty() }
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
        if (controllerFuture != null) return
        val token = SessionToken(this, ComponentName(this, PlaybackService::class.java))
        val future = MediaController.Builder(this, token).buildAsync()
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
        val c = controller
        if (c == null || c.mediaItemCount == 0) {
            playerBar.visibility = View.GONE
            return
        }
        playerBar.visibility = View.VISIBLE
        nowPlaying.text = c.mediaMetadata.title ?: ""
        playPause.text = if (c.isPlaying) "⏸" else "▶"
    }

    private fun playbackError(e: PlaybackException) = when (e.errorCode) {
        PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS ->
            "Il server ha rifiutato il brano: controlla chiavi e permessi."
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ->
            "Rete non disponibile: il brano non si può caricare."
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
        PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES ->
            "Formato non riproducibile su questo telefono."
        else -> "Errore di riproduzione (${e.errorCodeName})."
    }

    private fun askNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
    }
}
