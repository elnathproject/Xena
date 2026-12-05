/*
 * Xena: Android music player for S3 and WebDAV.
 * Copyright (C) 2026 Elnath Project. GPL-3.0-or-later: see the LICENSE file.
 */
package com.ciccarelli.xena.data

import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/** A section of rclone.conf. toString() never shows the keys. */
data class RcloneRemote(val name: String, val values: Map<String, String>) {
    val type get() = values["type"]
    val accessKey get() = values["access_key_id"].orEmpty()
    val secretKey get() = values["secret_access_key"].orEmpty()
    val region get() = values["region"].orEmpty()
    val endpoint get() = values["endpoint"].orEmpty()

    // WebDAV
    val url get() = values["url"].orEmpty()
    val user get() = values["user"].orEmpty()

    /** WebDAV password in clear text: rclone stores it «obscured» (see [RcloneConf.reveal]). */
    val password get() = values["pass"]?.let { RcloneConf.reveal(it) }.orEmpty()

    val hasBearerToken get() = !values["bearer_token"].isNullOrEmpty() || !values["bearer_token_command"].isNullOrEmpty()

    val isS3 get() = type.equals("s3", ignoreCase = true)
    val isWebDav get() = type.equals("webdav", ignoreCase = true)

    override fun toString() = "RcloneRemote(name=$name, type=$type, endpoint=$endpoint, region=$region, url=$url)"
}

object RcloneConf {
    /** File encrypted with a password: Xena cannot read it (user-facing text in the resources). */
    class Encrypted : IllegalArgumentException("Encrypted rclone.conf")

    fun parse(text: String): List<RcloneRemote> {
        if (text.contains("RCLONE_ENCRYPT_V0:")) throw Encrypted()
        val remotes = mutableListOf<RcloneRemote>()
        var name: String? = null
        var values = linkedMapOf<String, String>()
        fun close() {
            name?.let { remotes += RcloneRemote(it, values) }
        }
        for (raw in text.lines()) {
            val line = raw.trim().removePrefix("﻿")
            if (line.isEmpty() || line.startsWith("#") || line.startsWith(";")) continue
            if (line.startsWith("[") && line.endsWith("]")) {
                close()
                name = line.substring(1, line.length - 1).trim()
                values = linkedMapOf()
                continue
            }
            val eq = line.indexOf('=')
            if (eq > 0 && name != null) {
                values[line.substring(0, eq).trim().lowercase()] = line.substring(eq + 1).trim()
            }
        }
        close()
        return remotes
    }

    /** Only the sections with type = s3. */
    fun s3Remotes(text: String) = parse(text).filter { it.isS3 }

    /** The sections Xena can use: type = s3 and type = webdav. */
    fun usableRemotes(text: String) = parse(text).filter { it.isS3 || it.isWebDav }

    /** Unreadable WebDAV password (user-facing text in the resources). */
    class BadPassword : IllegalArgumentException("Unreadable obscured password")

    /**
     * Undoes the «obscuring» rclone applies to passwords (rclone obscure): AES-256-CTR with a fixed,
     * public key and a 16-byte IV in front, all in URL-safe base64 without «=».
     * It is not encryption: it only keeps the password from being read at a glance.
     * Algorithm and key from rclone's fs/config/obscure/obscure.go.
     */
    fun reveal(obscured: String): String {
        val data = try {
            Base64.getUrlDecoder().decode(obscured.trim().trimEnd('='))
        } catch (e: IllegalArgumentException) {
            throw BadPassword()
        }
        if (data.size < 16) throw BadPassword()
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(OBSCURE_KEY, "AES"), IvParameterSpec(data, 0, 16))
        return String(cipher.doFinal(data, 16, data.size - 16), Charsets.UTF_8)
    }

    private val OBSCURE_KEY = byteArrayOf(
        0x9c.toByte(), 0x93.toByte(), 0x5b, 0x48, 0x73, 0x0a, 0x55, 0x4d,
        0x6b, 0xfd.toByte(), 0x7c, 0x63, 0xc8.toByte(), 0x86.toByte(), 0xa9.toByte(), 0x2b,
        0xd3.toByte(), 0x90.toByte(), 0x19, 0x8e.toByte(), 0xb8.toByte(), 0x12, 0x8a.toByte(), 0xfb.toByte(),
        0xf4.toByte(), 0xde.toByte(), 0x16, 0x2b, 0x8b.toByte(), 0x95.toByte(), 0xf6.toByte(), 0x38,
    )
}
