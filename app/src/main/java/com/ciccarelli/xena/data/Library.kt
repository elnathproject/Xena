/*
 * Xena: lettore musicale Android per S3 e WebDAV.
 * Copyright (C) 2026 Alessandro Ciccarelli. GPL-3.0-or-later: vedi il file LICENSE.
 */
package com.ciccarelli.xena.data

import com.ciccarelli.xena.source.Listing
import java.text.Normalizer

/**
 * Ordinamento «naturale»: «2 - …» prima di «10 - …», senza distinguere maiuscole e minuscole
 * né lettere accentate («è» si confronta come «e»).
 */
object NaturalOrder : Comparator<String> {
    private fun fold(c: Char): Char =
        Normalizer.normalize(c.toString(), Normalizer.Form.NFD)[0].lowercaseChar()

    private fun isDigit(c: Char) = c in '0'..'9'

    override fun compare(a: String, b: String): Int {
        var i = 0
        var j = 0
        while (i < a.length && j < b.length) {
            if (isDigit(a[i]) && isDigit(b[j])) {
                var ei = i
                while (ei < a.length && isDigit(a[ei])) ei++
                var ej = j
                while (ej < b.length && isDigit(b[ej])) ej++
                val na = a.substring(i, ei).trimStart('0')
                val nb = b.substring(j, ej).trimStart('0')
                if (na.length != nb.length) return na.length - nb.length
                val c = na.compareTo(nb)
                if (c != 0) return c
                i = ei
                j = ej
            } else {
                val c = fold(a[i]).compareTo(fold(b[j]))
                if (c != 0) return c
                i++
                j++
            }
        }
        val rest = (a.length - i) - (b.length - j)
        return if (rest != 0) rest else a.compareTo(b)
    }
}

/** Contenuto di una cartella della sorgente, già filtrato e ordinato. */
object Library {
    val AUDIO_EXTENSIONS = setOf("mp3", "flac", "m4a", "ogg", "opus", "wav")

    data class Folder(val prefix: String, val name: String)
    data class Track(val key: String, val name: String, val size: Long)
    data class Content(val folders: List<Folder>, val tracks: List<Track>, val otherFiles: Int)

    /** File e cartelle nascosti, compresi i «._*» che macOS crea sui dischi esterni. */
    fun isHidden(name: String) = name.startsWith(".")

    fun isAudio(name: String) = name.substringAfterLast('.', "").lowercase() in AUDIO_EXTENSIONS

    /** Titolo da mostrare: il nome del file senza estensione. */
    fun title(fileName: String) = fileName.substringBeforeLast('.', fileName)

    fun content(prefix: String, listing: Listing): Content {
        val folders = listing.folders
            .map { Folder(it, it.removePrefix(prefix).trimEnd('/')) }
            .filter { it.name.isNotEmpty() && !isHidden(it.name) }
            .sortedWith(compareBy(NaturalOrder) { it.name })
        var other = 0
        val tracks = mutableListOf<Track>()
        for (f in listing.files) {
            val name = f.key.removePrefix(prefix)
            if (name.isEmpty() || name.contains('/') || isHidden(name)) continue // segnaposto della cartella
            if (isAudio(name)) tracks += Track(f.key, name, f.size) else other++
        }
        return Content(folders, tracks.sortedWith(compareBy(NaturalOrder) { it.name }), other)
    }

    /** Nome dell'ultima cartella di un prefisso («A/B/» → «B»), o «» per la radice. */
    fun folderName(prefix: String) = prefix.trimEnd('/').substringAfterLast('/')

    /** Prefisso della cartella superiore («A/B/» → «A/», «A/» → «»). */
    fun parent(prefix: String): String {
        val p = prefix.trimEnd('/')
        val cut = p.lastIndexOf('/')
        return if (cut < 0) "" else p.substring(0, cut + 1)
    }
}
