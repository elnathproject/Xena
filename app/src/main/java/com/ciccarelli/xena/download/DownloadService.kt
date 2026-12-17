/*
 * Xena: Android music player for S3 and WebDAV.
 * Copyright (C) 2026 Elnath Project. GPL-3.0-or-later: see the LICENSE file.
 */
package com.ciccarelli.xena.download

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.DocumentsContract
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.ciccarelli.xena.BuildConfig
import com.ciccarelli.xena.R
import com.ciccarelli.xena.data.ConfigStore
import com.ciccarelli.xena.data.Library
import com.ciccarelli.xena.data.LocalPaths
import com.ciccarelli.xena.net.PinnedTrust
import com.ciccarelli.xena.source.MusicSource
import com.ciccarelli.xena.source.PhoneSource
import com.ciccarelli.xena.ui.MainActivity
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.ArrayDeque

/**
 * Downloads tracks and folders of the server in use into «<downloads folder>/Xena/<server>/…»,
 * one file at a time, with the progress in a notification that can cancel them. A foreground
 * service, so the download goes on with the screen off or with Xena closed. A folder includes its
 * subfolders. Each file is written as «….part» and renamed only when complete, so a broken
 * download never looks like a finished one.
 */
class DownloadService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private val lock = Any()
    private val queue = ArrayDeque<String>() // keys of tracks, and prefixes («…/») of folders to expand
    private var worker: Thread? = null
    private var lastStartId = 0

    @Volatile private var cancelled = false
    @Volatile private var total = 0
    @Volatile private var done = 0
    @Volatile private var failed = 0
    @Volatile private var current = ""

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        createChannel()
        if (intent?.action == ACTION_CANCEL) {
            synchronized(lock) {
                cancelled = true
                queue.clear()
            }
            Downloads.pending.clear()
            if (worker == null) stopSelf(startId)
            return START_NOT_STICKY
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, progress(0, 0), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        val keys = intent?.getStringArrayExtra(EXTRA_KEYS).orEmpty()
        synchronized(lock) {
            cancelled = false
            for (k in keys) {
                queue.addLast(k)
                if (!k.endsWith("/")) {
                    Downloads.pending += k
                    total++
                }
            }
            if (worker == null) worker = Thread(::work, "xena-download").also { it.start() }
        }
        return START_NOT_STICKY
    }

    private fun work() {
        val cfg = ConfigStore(this).load()
        val client = runCatching { cfg?.client() }.getOrNull()
        val phone = Downloads.writable(this)?.also { it.forget() } // the user may have changed files meanwhile
        while (true) {
            val key = synchronized(lock) {
                val k = if (cancelled) null else queue.pollFirst()
                if (k == null) worker = null
                k
            } ?: break
            try {
                if (cfg == null || client == null) throw IOException("no server")
                if (phone == null) throw IOException("no folder of the phone")
                if (key.endsWith("/")) expand(client, key) else fetch(cfg.label, PinnedTrust.of(cfg), client, phone, key)
            } catch (e: Exception) {
                if (!cancelled) failed++
            } finally {
                if (!key.endsWith("/")) Downloads.pending.remove(key)
                Downloads.changed()
            }
        }
        main.post(::finish)
    }

    /** A folder: its tracks first, in order, then its subfolders, ahead of the rest of the queue. */
    private fun expand(client: MusicSource, prefix: String) {
        val content = Library.content(prefix, client.list(prefix))
        synchronized(lock) {
            if (cancelled) return
            content.folders.asReversed().forEach { queue.addFirst(it.prefix) }
            content.tracks.asReversed().forEach { queue.addFirst(it.key) }
            content.tracks.forEach { Downloads.pending += it.key }
            total += content.tracks.size
        }
        post(progress(0, 0))
    }

    private fun fetch(label: String, trust: PinnedTrust, client: MusicSource, phone: PhoneSource, key: String) {
        current = Library.title(key.substringAfterLast('/'))
        val path = Downloads.path(label, key)
        if (phone.find(path) != null) {
            done++
            return
        }
        post(progress(0, 0))
        val name = path.substringAfterLast('/')
        val folder = phone.mkdirs(path.substringBeforeLast('/'))
        phone.find(path + LocalPaths.PART)?.let { phone.delete(it) } // left by a broken download
        val part = DocumentsContract.createDocument(contentResolver, phone.uriOf(folder), "application/octet-stream", name + LocalPaths.PART)
            ?: throw IOException("cannot create the file")
        val p = client.playable(key)
        val conn = URL(p.url).openConnection() as HttpURLConnection
        trust.apply(conn) // the personal certificate of the server, on this connection only
        try {
            conn.connectTimeout = 15_000
            conn.readTimeout = 30_000
            conn.setRequestProperty("User-Agent", "Xena")
            p.headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
            val code = conn.responseCode
            if (code != 200) throw IOException("HTTP $code")
            val length = conn.contentLengthLong
            var read = 0L
            conn.inputStream.use { input ->
                (contentResolver.openOutputStream(part, "w") ?: throw IOException("cannot write")).use { out ->
                    val buf = ByteArray(64 * 1024)
                    var shown = 0L
                    while (true) {
                        if (cancelled) throw IOException("cancelled")
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        read += n
                        val now = SystemClock.elapsedRealtime()
                        if (now - shown > 700) {
                            shown = now
                            post(progress(length, read))
                        }
                    }
                }
            }
            if (length > 0 && read != length) throw IOException("incomplete")
            DocumentsContract.renameDocument(contentResolver, part, name)
            phone.forget()
            done++
        } catch (e: Exception) {
            runCatching { DocumentsContract.deleteDocument(contentResolver, part) }
            phone.forget()
            throw e
        } finally {
            conn.disconnect()
        }
    }

    /** On the main thread, like onStartCommand: a new request arriving now starts a new worker. */
    private fun finish() {
        if (synchronized(lock) { worker != null }) return
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        if (done + failed > 0) {
            val text = if (failed == 0) {
                resources.getQuantityString(R.plurals.dl_done, done, done)
            } else {
                getString(R.string.dl_done_failed, done, failed)
            }
            post(
                NotificationCompat.Builder(this, CHANNEL)
                    .setSmallIcon(android.R.drawable.stat_sys_download_done)
                    .setContentTitle(getString(R.string.dl_finished))
                    .setContentText(text)
                    .setContentIntent(openApp())
                    .setAutoCancel(true)
                    .build(),
            )
        }
        total = 0
        done = 0
        failed = 0
        Downloads.pending.clear()
        Downloads.changed()
        stopSelf(lastStartId)
    }

    private fun progress(length: Long, read: Long): Notification {
        val position = (done + failed + 1).coerceAtMost(total.coerceAtLeast(1))
        val cancel = PendingIntent.getService(
            this, 1, Intent(this, DownloadService::class.java).setAction(ACTION_CANCEL),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(if (total == 0) getString(R.string.dl_preparing) else getString(R.string.dl_progress, position, total))
            .setContentText(current)
            .setProgress(1000, if (length > 0) (read * 1000 / length).toInt() else 0, length <= 0)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openApp())
            .addAction(0, getString(R.string.cancel), cancel)
            .build()
    }

    private fun openApp() = PendingIntent.getActivity(
        this, 0, Intent(this, MainActivity::class.java),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun post(n: Notification) {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, n)
    }

    private fun createChannel() {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.dl_channel), NotificationManager.IMPORTANCE_LOW),
        )
    }

    companion object {
        private const val CHANNEL = "downloads"
        private const val NOTIFICATION_ID = 7
        private const val ACTION_CANCEL = "${BuildConfig.APPLICATION_ID}.download.CANCEL"
        private const val EXTRA_KEYS = "keys"

        /** Keys of tracks, or prefixes («…/») of folders, of the server in use. */
        fun enqueue(context: Context, keys: List<String>) {
            if (keys.isEmpty()) return
            ContextCompat.startForegroundService(
                context,
                Intent(context, DownloadService::class.java).putExtra(EXTRA_KEYS, keys.toTypedArray()),
            )
        }
    }
}
