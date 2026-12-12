/*
 * Xena: Android music player for S3 and WebDAV.
 * Copyright (C) 2026 Elnath Project. GPL-3.0-or-later: see the LICENSE file.
 */
package com.ciccarelli.xena.source

import com.ciccarelli.xena.net.PersonalCert
import java.io.IOException
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * A file of a remote folder: key relative to the root of the source («A/B/01.mp3»), size and date
 * of the last change as the source writes it (only compared, never read as a date; empty if unknown).
 */
data class RemoteFile(val key: String, val size: Long, val modified: String = "")

/**
 * Content of a folder: subfolders as prefixes with the trailing slash («A/B/») and files.
 * Keys are always relative to the root of the source, for S3 and WebDAV alike.
 */
data class Listing(val folders: List<String>, val files: List<RemoteFile>)

/** Address ExoPlayer reads a track from, with the headers to add to the request. */
class Playable(val url: String, val headers: Map<String, String> = emptyMap()) {
    override fun toString() = "Playable(…)" // the presigned URL and the headers contain credentials
}

/**
 * Kinds of source errors. The text to show is in the app resources (ui/Messages.kt), in the
 * phone's language; here there are only the kind and the details, never credentials or presigned URLs.
 */
enum class Problem {
    UNREACHABLE, // args: host
    TIMEOUT, // args: host
    TLS, // args: host
    CERT_NOT_SAVED, // args: host (switch on, no personal certificate saved for it)
    CERT_CHANGED, // args: host, SHA-256 of the certificate the server presents now
    CERT_EXPIRED, // args: host, last day of validity of the saved certificate
    CERT_NOT_YET_VALID, // args: host, first day of validity of the saved certificate
    NETWORK, // args: exception name
    UNREADABLE_RESPONSE,
    RESPONSE_TOO_LARGE,
    LISTING_TOO_LONG,
    S3_UNKNOWN_ACCESS_KEY, // args: HTTP detail
    S3_WRONG_SECRET, // args: HTTP detail
    S3_ACCESS_DENIED, // args: HTTP detail
    S3_NO_SUCH_BUCKET, // args: bucket, HTTP detail
    S3_CHECK_REGION, // args: HTTP detail
    S3_OTHER_ENDPOINT, // args: HTTP detail
    S3_FORBIDDEN, // args: HTTP detail
    NOT_FOUND, // args: HTTP detail
    SERVER_ERROR, // args: HTTP detail
    DAV_AUTH,
    DAV_FORBIDDEN,
    DAV_NOT_FOUND,
    DAV_NOT_WEBDAV, // args: HTTP code
    DAV_REDIRECT, // args: HTTP code
    DAV_NOT_MULTISTATUS,
    DAV_HTTPS_ONLY,
    DAV_BAD_URL,
    LOCAL_ACCESS,
    LOCAL_NOT_FOUND,
}

/** Source error; [message] is only for logs, the UI uses [problem]. */
open class SourceException(
    val problem: Problem,
    vararg val args: String,
    val httpCode: Int = 0,
) : IOException(problem.name + if (args.isEmpty()) "" else args.joinToString(", ", " (", ")"))

/** A music source: lists folders and tells how to read a track. */
interface MusicSource {
    fun list(prefix: String): Listing

    /** To be called at read time: for S3 it creates a presigned URL that expires. */
    fun playable(key: String): Playable

    /**
     * Everything under [prefix] at any depth, handed to [piece] a listing at a time as it arrives
     * ([piece] is never called by two threads at once). By default one folder after the other.
     */
    fun walk(prefix: String, stop: () -> Boolean, piece: (Listing) -> Unit): Walked = walkFolders(this, prefix, 1, stop, piece)
}

/** How a [MusicSource.walk] ended: folders that could not be read, and whether it was cut short. */
data class Walked(val unreadable: Int, val cut: Boolean)

/**
 * Visits [prefix] and its subfolders with [threads] listings at a time, for the sources that can
 * only list one folder at a time. A folder that cannot be read is counted and skipped, except the
 * first one, whose error is thrown. Hidden folders («.*») are skipped, as in the list on screen; the
 * walk stops past [MAX_DEPTH] levels or [MAX_FOLDERS] folders, against loops of links on a server.
 */
fun walkFolders(source: MusicSource, prefix: String, threads: Int, stop: () -> Boolean, piece: (Listing) -> Unit): Walked {
    val pool = Executors.newFixedThreadPool(threads)
    val pending = AtomicInteger()
    val visited = AtomicInteger()
    val unreadable = AtomicInteger()
    val cut = AtomicInteger()
    val done = CountDownLatch(1)
    val first = ConcurrentLinkedQueue<Exception>()
    val lock = Any()
    val depth0 = prefix.count { it == '/' }
    fun visit(p: String) {
        if (visited.incrementAndGet() > MAX_FOLDERS || p.count { it == '/' } - depth0 > MAX_DEPTH) {
            cut.set(1)
            return
        }
        pending.incrementAndGet() // before the task: the count reaches zero only after the last folder
        pool.execute {
            try {
                if (!stop()) {
                    val listing = source.list(p)
                    synchronized(lock) { piece(listing) }
                    for (f in listing.folders) {
                        val name = f.removePrefix(p).trimEnd('/')
                        if (f.startsWith(p) && name.isNotEmpty() && !name.contains('/') && !name.startsWith(".")) visit(f)
                    }
                }
            } catch (e: Exception) {
                if (p == prefix) first += e else unreadable.incrementAndGet()
            } finally {
                if (pending.decrementAndGet() == 0) done.countDown()
            }
        }
    }
    try {
        visit(prefix)
        done.await()
    } finally {
        pool.shutdownNow()
    }
    first.peek()?.let { throw it }
    return Walked(unreadable.get(), cut.get() == 1 || stop())
}

private const val MAX_DEPTH = 40
private const val MAX_FOLDERS = 50_000

/** Settings of a source. toString() never shows the credentials. */
interface SourceConfig {
    /** Starting folder as a prefix: empty or «folder/subfolder/». */
    val root: String

    /** Name of the root in the breadcrumb chips: the bucket or the server name. */
    val label: String

    /** Identity of the source, to remember the last folder opened. */
    val id: String

    /** The personal certificate of the source (switch and certificate); off for the phone folder. */
    val personalCert: PersonalCert get() = PersonalCert.OFF

    /** Hosts the personal certificate applies to, without port; empty for the phone folder. */
    val certHosts: Set<String> get() = emptySet()

    fun client(): MusicSource
}

/** «/A/B» or «A/B/» → «A/B/»; empty → «». */
fun normalizePrefix(folder: String): String =
    folder.trim().trim('/').let { if (it.isEmpty()) "" else "$it/" }
