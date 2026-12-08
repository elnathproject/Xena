/*
 * Xena: Android music player for S3 and WebDAV.
 * Copyright (C) 2026 Elnath Project. GPL-3.0-or-later: see the LICENSE file.
 */
package com.ciccarelli.xena.source

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import com.ciccarelli.xena.data.Library
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * A folder of the phone (or of an SD card) chosen with the system picker. Xena gets access to that
 * folder only, kept across restarts, without asking for access to all the files of the phone.
 * The downloads from the server go into its «Xena» subfolder.
 */
class PhoneConfig(private val app: Context, val tree: Uri, override val label: String) : SourceConfig {
    override val root: String get() = ""
    override val id: String get() = "phone:$tree"
    override fun client(): MusicSource = source()
    fun source() = PhoneSource(app.contentResolver, tree)

    /** True if Xena may also write in the folder (needed for the downloads). */
    val canWrite: Boolean
        get() = app.contentResolver.persistedUriPermissions.any { it.uri == tree && it.isWritePermission }

    override fun equals(other: Any?) = other is PhoneConfig && other.tree == tree && other.label == label
    override fun hashCode() = tree.hashCode()
    override fun toString() = "PhoneConfig($label)"

    companion object {
        private const val PREFS = "xena_ui"
        private const val KEY_TREE = "phoneTree"
        private const val KEY_LABEL = "phoneLabel"
        private const val READ_WRITE = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION

        /** The chosen folder, or null if none was chosen or the access has been lost. */
        fun load(context: Context): PhoneConfig? {
            val app = context.applicationContext
            val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val tree = prefs.getString(KEY_TREE, null)?.let(Uri::parse) ?: return null
            if (app.contentResolver.persistedUriPermissions.none { it.uri == tree && it.isReadPermission }) return null
            return PhoneConfig(app, tree, prefs.getString(KEY_LABEL, null) ?: tree.lastPathSegment.orEmpty())
        }

        /** Keeps the access to the folder returned by the picker (read and write) and forgets the previous one. */
        fun save(context: Context, tree: Uri) {
            val app = context.applicationContext
            val resolver = app.contentResolver
            val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            runCatching { resolver.takePersistableUriPermission(tree, READ_WRITE) }.onFailure {
                runCatching { resolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            }
            prefs.getString(KEY_TREE, null)?.let(Uri::parse)?.takeIf { it != tree }?.let { old ->
                runCatching { resolver.releasePersistableUriPermission(old, READ_WRITE) }
                runCatching { resolver.releasePersistableUriPermission(old, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            }
            val label = runCatching {
                val doc = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
                resolver.query(doc, arrayOf(Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) c.getString(0) else null
                }
            }.getOrNull() ?: tree.lastPathSegment?.substringAfterLast(':').orEmpty()
            prefs.edit().putString(KEY_TREE, tree.toString()).putString(KEY_LABEL, label).apply()
        }
    }
}

/**
 * The folder of the phone through the Storage Access Framework. Keys are paths of names
 * («A/B/01.mp3»), as for the other sources; the document id of each path is remembered while
 * listing, so opening a track of the folder on screen needs no further query.
 */
class PhoneSource(private val resolver: ContentResolver, private val tree: Uri) : MusicSource {
    private val rootId: String = DocumentsContract.getTreeDocumentId(tree)

    override fun list(prefix: String): Listing = children(documentId(prefix), prefix)

    override fun playable(key: String) = Playable(uriOf(documentId(key)).toString())

    fun uriOf(documentId: String): Uri = DocumentsContract.buildDocumentUriUsingTree(tree, documentId)

    /** Address of a file or folder that exists now, or null. */
    fun find(path: String): Uri? {
        for (attempt in 0..1) {
            val id = try {
                documentId(path)
            } catch (e: SourceException) {
                return null
            }
            if (exists(id)) return uriOf(id)
            forget() // deleted or renamed meanwhile: list again
        }
        return null
    }

    /** Names in a folder («A/B/»), or none if the folder does not exist. */
    fun names(prefix: String): Set<String> = try {
        val l = list(prefix)
        (l.folders.map { it.removePrefix(prefix).trimEnd('/') } + l.files.map { it.key.removePrefix(prefix) }).toSet()
    } catch (e: SourceException) {
        emptySet()
    }

    /** Creates the folders of a path («Xena/bucket/A/B») that are missing; returns the id of the last one. */
    fun mkdirs(path: String): String {
        var id = rootId
        var current = ""
        for (segment in path.split('/').filter { it.isNotEmpty() }) {
            current += "$segment/"
            val existing = find(current)
            id = if (existing != null) {
                DocumentsContract.getDocumentId(existing)
            } else {
                val made = DocumentsContract.createDocument(resolver, uriOf(id), Document.MIME_TYPE_DIR, segment)
                    ?: throw IOException("cannot create the folder $segment")
                DocumentsContract.getDocumentId(made).also { ids[cacheKey(current)] = it }
            }
        }
        return id
    }

    /** Deletes a file or a folder with all it contains. */
    fun delete(uri: Uri) {
        DocumentsContract.deleteDocument(resolver, uri)
        forget()
    }

    /** Forgets the remembered document ids of this folder (after changes made by others). */
    fun forget() {
        val start = "$tree|"
        ids.keys.removeAll { it.startsWith(start) }
    }

    private fun exists(id: String): Boolean = try {
        resolver.query(uriOf(id), arrayOf(Document.COLUMN_DOCUMENT_ID), null, null, null)?.use { it.moveToFirst() } ?: false
    } catch (e: Exception) {
        false
    }

    private fun cacheKey(path: String) = "$tree|$path"

    /** Document id of a folder («A/B/») or a file («A/B/01.mp3»), listing the parents if needed. */
    private fun documentId(path: String): String {
        if (path.isEmpty()) return rootId
        ids[cacheKey(path)]?.let { return it }
        val parent = Library.parent(path.trimEnd('/'))
        children(documentId(parent), parent)
        return ids[cacheKey(path)] ?: throw SourceException(Problem.LOCAL_NOT_FOUND)
    }

    private fun children(parentId: String, prefix: String): Listing {
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentId)
        val columns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE)
        val folders = mutableListOf<String>()
        val files = mutableListOf<RemoteFile>()
        try {
            resolver.query(uri, columns, null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    val id = c.getString(0) ?: continue
                    val name = c.getString(1) ?: continue
                    if (name.isEmpty() || name.contains('/')) continue
                    if (c.getString(2) == Document.MIME_TYPE_DIR) {
                        val p = "$prefix$name/"
                        ids[cacheKey(p)] = id
                        folders += p
                    } else {
                        val k = prefix + name
                        ids[cacheKey(k)] = id
                        files += RemoteFile(k, if (c.isNull(3)) 0L else c.getLong(3))
                    }
                }
            } ?: throw SourceException(Problem.LOCAL_ACCESS)
        } catch (e: SecurityException) {
            throw SourceException(Problem.LOCAL_ACCESS)
        } catch (e: IllegalArgumentException) {
            throw SourceException(Problem.LOCAL_NOT_FOUND)
        }
        return Listing(folders, files)
    }

    private companion object {
        /** Path → document id, shared by the screen and the services (same process). */
        val ids = ConcurrentHashMap<String, String>()
    }
}
