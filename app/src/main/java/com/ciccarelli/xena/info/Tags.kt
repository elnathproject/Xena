/*
 * Xena: Android music player for S3 and WebDAV.
 * Copyright (C) 2026 Elnath Project. GPL-3.0-or-later: see the LICENSE file.
 */
package com.ciccarelli.xena.info

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset

/** A tag: [key] is one of the names of [Tags.ORDER] or, for the others, the name in the file. */
data class Tag(val key: String, val value: String)

/** The names of the tags, the same for every format. Without Android classes, for the unit tests. */
object Tags {
    const val COVER = "COVER"

    /** The tags shown first, in this order, with a name in the language of the phone. */
    val ORDER = listOf(
        "TITLE", "ARTIST", "ALBUM", "ALBUMARTIST", "TRACKNUMBER", "DISCNUMBER", "DATE", "GENRE", "COMPOSER", "COMMENT", COVER,
    )

    private val NAMES = mapOf(
        // ID3v2.3 and 2.4 (mp3, aiff, wav), which ExoPlayer also uses for the tags of m4a
        "TIT2" to "TITLE", "TPE1" to "ARTIST", "TALB" to "ALBUM", "TPE2" to "ALBUMARTIST", "TRCK" to "TRACKNUMBER",
        "TPOS" to "DISCNUMBER", "TYER" to "DATE", "TDRC" to "DATE", "TCON" to "GENRE", "TCOM" to "COMPOSER", "COMM" to "COMMENT",
        "TSSE" to "ENCODER", "TENC" to "ENCODED BY", "TBPM" to "BPM", "TKEY" to "KEY", "TPUB" to "LABEL", "TCOP" to "COPYRIGHT",
        "TSRC" to "ISRC", "TEXT" to "LYRICIST", "TPE3" to "CONDUCTOR", "TPE4" to "REMIXER", "TIT1" to "GROUPING", "TIT3" to "SUBTITLE",
        "TLAN" to "LANGUAGE", "TDOR" to "ORIGINALDATE", "TORY" to "ORIGINALDATE", "TCMP" to "COMPILATION", "TSOP" to "ARTISTSORT",
        "TSOA" to "ALBUMSORT", "TSOT" to "TITLESORT", "TSO2" to "ALBUMARTISTSORT",
        // ID3v2.2
        "TT2" to "TITLE", "TP1" to "ARTIST", "TAL" to "ALBUM", "TP2" to "ALBUMARTIST", "TRK" to "TRACKNUMBER", "TPA" to "DISCNUMBER",
        "TYE" to "DATE", "TCO" to "GENRE", "TCM" to "COMPOSER", "COM" to "COMMENT", "TEN" to "ENCODED BY", "TSS" to "ENCODER",
        // RIFF INFO (wav)
        "INAM" to "TITLE", "IART" to "ARTIST", "IPRD" to "ALBUM", "ITRK" to "TRACKNUMBER", "IPRT" to "TRACKNUMBER", "ICRD" to "DATE",
        "IGNR" to "GENRE", "IMUS" to "COMPOSER", "ICMT" to "COMMENT", "ISFT" to "ENCODER", "ICOP" to "COPYRIGHT",
        // Vorbis comments and APEv2 (flac, ogg, opus, WavPack)
        "ALBUM ARTIST" to "ALBUMARTIST", "ALBUM_ARTIST" to "ALBUMARTIST", "TRACK" to "TRACKNUMBER", "DISC" to "DISCNUMBER",
        "YEAR" to "DATE", "DESCRIPTION" to "COMMENT", "COVER ART (FRONT)" to COVER,
    )

    /** Technical entries, of no use to a reader. */
    private val HIDDEN = setOf("ITUNSMPB", "ITUNNORM", "METADATA_BLOCK_PICTURE", "WAVEFORMATEXTENSIBLE_CHANNEL_MASK", "TLEN")

    private const val LONGEST = 400

    /** Common names, empty and repeated values away, several values of a tag joined, in order. */
    fun tidy(raw: List<Tag>): List<Tag> {
        val found = LinkedHashMap<String, LinkedHashSet<String>>()
        for ((k, v) in raw) {
            val key = k.trim().uppercase()
            if (key.isEmpty() || key in HIDDEN) continue
            val value = v.trim { it.isWhitespace() || it == '\u0000' }
            if (value.isEmpty()) continue
            found.getOrPut(NAMES[key] ?: key) { LinkedHashSet() } += value
        }
        return found
            .map { (key, values) -> Tag(key, values.joinToString("; ").let { if (it.length > LONGEST) it.take(LONGEST).trimEnd() + "…" else it }) }
            .sortedBy { t -> ORDER.indexOf(t.key).let { if (it < 0) ORDER.size else it } } // stable: the others as in the file
    }
}

/**
 * Tags that the extractors do not pass on: the ID3 and LIST INFO chunks of WAV, the ID3 chunk of
 * AIFF, the APEv2 (or ID3v1) tag at the end of WavPack and of some mp3 files, the ID3 tag at the
 * start of an .aac file. Only these parts of the file are read. [read] returns the bytes from a
 * position, fewer (or none) at the end of the file.
 */
class FileTags(private val size: Long, private val read: (position: Long, length: Int) -> ByteArray) {
    /** The tags found, an ID3v2 tag still to be decoded, and the size of the pictures in [tags]. */
    class Found(val tags: List<Tag> = emptyList(), val id3: ByteArray? = null, val pictureBytes: Long = 0)

    private var pictureBytes = 0L

    private var window = ByteArray(0)
    private var windowStart = 0L

    fun find(): Found {
        val h = bytes(0, 12)
        if (h.size < 12) return Found()
        val id = latin(h, 0, 4)
        val type = latin(h, 8, 4)
        return when {
            id == "RIFF" && type == "WAVE" -> chunks(bigEndian = false)
            id == "FORM" && (type == "AIFF" || type == "AIFC") -> chunks(bigEndian = true)
            id.startsWith("ID3") -> Found(id3 = id3(0, Int.MAX_VALUE))
            else -> ape().ifEmpty { id3v1() }.let { Found(it, pictureBytes = pictureBytes) }
        }
    }

    /**
     * True for an mp3 with a variable bitrate, false with a constant one, null if it does not say:
     * encoders write «Xing» (or «VBRI») or «Info» in the first frame, right after the ID3 tag.
     */
    fun variableBitrate(): Boolean? {
        val h = bytes(0, 10)
        val start = id3Size(h).toLong()
        val frame = String(bytes(start, 2048), Charsets.ISO_8859_1)
        return listOf("Xing" to true, "VBRI" to true, "Info" to false)
            .map { (mark, variable) -> frame.indexOf(mark) to variable }
            .filter { it.first >= 0 }
            .minByOrNull { it.first }?.second
    }

    private fun chunks(bigEndian: Boolean): Found {
        val tags = mutableListOf<Tag>()
        var id3: ByteArray? = null
        var at = 12L
        for (n in 0 until MAX_CHUNKS) {
            val h = bytes(at, 8)
            if (h.size < 8) break
            val id = latin(h, 0, 4)
            val length = if (bigEndian) int32(h, 7, 6, 5, 4) else int32(h, 4, 5, 6, 7)
            val body = at + 8
            when {
                id.equals("ID3 ", ignoreCase = true) -> id3 = id3(body, length.coerceAtMost(MAX_TAG.toLong()).toInt())
                id == "LIST" && length in 4..MAX_TAG.toLong() -> {
                    val b = bytes(body, length.toInt())
                    if (b.size >= 4 && latin(b, 0, 4) == "INFO") tags += info(b)
                }
                id == "NAME" && bigEndian -> tags += Tag("TITLE", text(bytes(body, length.coerceAtMost(4096).toInt())))
                id == "AUTH" && bigEndian -> tags += Tag("ARTIST", text(bytes(body, length.coerceAtMost(4096).toInt())))
                id == "ANNO" && bigEndian -> tags += Tag("COMMENT", text(bytes(body, length.coerceAtMost(4096).toInt())))
            }
            at = body + length + (length and 1L)
            if (at >= size) break
        }
        return Found(tags, id3)
    }

    private fun info(b: ByteArray): List<Tag> {
        val tags = mutableListOf<Tag>()
        var at = 4
        while (at + 8 <= b.size) {
            val length = int32(b, at + 4, at + 5, at + 6, at + 7)
            val end = at + 8 + length
            if (end > b.size) break
            tags += Tag(latin(b, at, 4), text(b.copyOfRange(at + 8, end.toInt())))
            at = (end + (length and 1L)).toInt()
        }
        return tags
    }

    private fun id3(at: Long, limit: Int): ByteArray? {
        val h = bytes(at, 10)
        val length = id3Size(h)
        if (length == 0 || length > limit || length > MAX_TAG) return null
        return bytes(at, length).takeIf { it.size == length }
    }

    private fun ape(): List<Tag> {
        for (end in longArrayOf(size, size - 128)) { // the ID3v1 tag, if any, comes after it
            if (end < 32) continue
            val f = bytes(end - 32, 32)
            if (f.size < 32 || latin(f, 0, 8) != "APETAGEX") continue
            val length = int32(f, 12, 13, 14, 15) // the items and this footer
            val items = int32(f, 16, 17, 18, 19)
            if (length < 32 || length > MAX_TAG || length > end) continue
            val b = bytes(end - length, (length - 32).toInt())
            val tags = mutableListOf<Tag>()
            var at = 0
            for (n in 0 until items) {
                if (at + 9 > b.size) break
                val valueLength = int32(b, at, at + 1, at + 2, at + 3)
                val kind = b[at + 4].toInt() shr 1 and 3 // 0: text, 1: binary, 2: link
                var nul = at + 8
                while (nul < b.size && b[nul].toInt() != 0) nul++
                val valueEnd = nul + 1 + valueLength
                if (valueEnd > b.size) break
                val key = latin(b, at + 8, nul - at - 8)
                if (kind == 1) {
                    if (key.startsWith("Cover Art", ignoreCase = true)) {
                        tags += Tag(Tags.COVER, picture(b, nul + 1, valueLength.toInt()))
                        pictureBytes += valueLength
                    }
                } else {
                    String(b, nul + 1, valueLength.toInt(), Charsets.UTF_8).split('\u0000').forEach { tags += Tag(key, it) }
                }
                at = valueEnd.toInt()
            }
            return tags
        }
        return emptyList()
    }

    /** The binary value is «file name», a zero byte, the picture. */
    private fun picture(b: ByteArray, at: Int, length: Int): String {
        for (i in at until at + length) {
            if (b[i].toInt() == 0) return kind(b, i + 1, at + length)
        }
        return kind(b, at, at + length)
    }

    private fun id3v1(): List<Tag> {
        if (size < 128) return emptyList()
        val b = bytes(size - 128, 128)
        if (b.size < 128 || latin(b, 0, 3) != "TAG") return emptyList()
        fun field(at: Int, length: Int) = latin(b, at, length).substringBefore('\u0000')
        val tags = mutableListOf(
            Tag("TITLE", field(3, 30)), Tag("ARTIST", field(33, 30)), Tag("ALBUM", field(63, 30)),
            Tag("DATE", field(93, 4)), Tag("COMMENT", field(97, 28)),
        )
        if (b[125].toInt() == 0 && b[126].toInt() != 0) tags += Tag("TRACKNUMBER", (b[126].toInt() and 0xff).toString())
        return tags
    }

    /** Reads at least 16 KB at a time: small chunks next to one another take a single request. */
    private fun bytes(at: Long, length: Int): ByteArray {
        val end = minOf(at + length, size)
        if (at < 0 || end <= at) return ByteArray(0)
        if (at < windowStart || end > windowStart + window.size) {
            val start = minOf(at, maxOf(0, size - BLOCK)) // near the end: the whole last block
            window = read(start, maxOf(end - start, minOf(BLOCK.toLong(), size - start)).toInt())
            windowStart = start
        }
        val from = (at - windowStart).toInt()
        return window.copyOfRange(minOf(from, window.size), minOf((end - windowStart).toInt(), window.size))
    }

    companion object {
        private const val MAX_CHUNKS = 64
        private const val MAX_TAG = 16 shl 20
        private const val BLOCK = 16 shl 10

        /** Bytes taken by the ID3v2 tag that starts with [h] (its first 10 bytes at least); 0 if there is none. */
        fun id3Size(h: ByteArray): Int {
            if (h.size < 10 || latin(h, 0, 3) != "ID3") return 0
            return 10 + ((h[6].toInt() and 0x7f shl 21) or (h[7].toInt() and 0x7f shl 14) or (h[8].toInt() and 0x7f shl 7) or (h[9].toInt() and 0x7f))
        }

        private fun latin(b: ByteArray, at: Int, length: Int) = String(b, at, length, Charsets.ISO_8859_1)

        private fun int32(b: ByteArray, b0: Int, b1: Int, b2: Int, b3: Int): Long =
            (b[b0].toLong() and 0xff) or ((b[b1].toLong() and 0xff) shl 8) or ((b[b2].toLong() and 0xff) shl 16) or ((b[b3].toLong() and 0xff) shl 24)

        /** UTF-8 if it is valid, otherwise the Windows alphabet of most WAV editors. */
        private fun text(b: ByteArray): String = try {
            Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(b)).toString()
        } catch (e: CharacterCodingException) {
            String(b, Charset.forName("windows-1252"))
        }.substringBefore('\u0000')

        /** «JPEG, 120 kB», from the first bytes of a picture. */
        fun kind(b: ByteArray, from: Int = 0, to: Int = b.size): String {
            fun at(i: Int) = if (from + i < to) b[from + i].toInt() and 0xff else -1
            val name = when {
                at(0) == 0xff && at(1) == 0xd8 -> "JPEG, "
                at(0) == 0x89 && at(1) == 0x50 -> "PNG, "
                at(0) == 0x52 && at(8) == 0x57 -> "WebP, "
                else -> ""
            }
            return name + "${(to - from + 999) / 1000} kB"
        }
    }
}
