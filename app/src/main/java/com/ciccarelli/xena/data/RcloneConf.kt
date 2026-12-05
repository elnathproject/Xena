/*
 * Xena: lettore musicale Android per S3 e WebDAV.
 * Copyright (C) 2026 Alessandro Ciccarelli. GPL-3.0-or-later: vedi il file LICENSE.
 */
package com.ciccarelli.xena.data

import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Una sezione di rclone.conf. toString() non mostra mai le chiavi. */
data class RcloneRemote(val name: String, val values: Map<String, String>) {
    val type get() = values["type"]
    val accessKey get() = values["access_key_id"].orEmpty()
    val secretKey get() = values["secret_access_key"].orEmpty()
    val region get() = values["region"].orEmpty()
    val endpoint get() = values["endpoint"].orEmpty()

    // WebDAV
    val url get() = values["url"].orEmpty()
    val user get() = values["user"].orEmpty()

    /** Password WebDAV in chiaro: rclone la salva «mascherata» (vedi [RcloneConf.reveal]). */
    val password get() = values["pass"]?.let { RcloneConf.reveal(it) }.orEmpty()

    val hasBearerToken get() = !values["bearer_token"].isNullOrEmpty() || !values["bearer_token_command"].isNullOrEmpty()

    val isS3 get() = type.equals("s3", ignoreCase = true)
    val isWebDav get() = type.equals("webdav", ignoreCase = true)

    override fun toString() = "RcloneRemote(name=$name, type=$type, endpoint=$endpoint, region=$region, url=$url)"
}

object RcloneConf {
    class Encrypted : IllegalArgumentException(
        "Il file rclone.conf è cifrato con una password: Xena non può leggerlo. " +
            "Usa una configurazione non cifrata oppure inserisci i dati a mano.",
    )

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

    /** Solo le sezioni con type = s3. */
    fun s3Remotes(text: String) = parse(text).filter { it.isS3 }

    /** Le sezioni che Xena sa usare: type = s3 e type = webdav. */
    fun usableRemotes(text: String) = parse(text).filter { it.isS3 || it.isWebDav }

    class BadPassword : IllegalArgumentException("La password WebDAV nel file rclone.conf non è leggibile.")

    /**
     * Toglie la «mascheratura» con cui rclone salva le password (rclone obscure): AES-256-CTR con una
     * chiave fissa e pubblica, vettore iniziale di 16 byte in testa, tutto in base64 URL senza «=».
     * Non è una cifratura: serve solo a non mostrare la password a colpo d'occhio.
     * Algoritmo e chiave da fs/config/obscure/obscure.go di rclone.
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
