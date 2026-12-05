/*
 * Xena: lettore musicale Android per un bucket S3.
 * Copyright (C) 2026 Alessandro Ciccarelli. GPL-3.0-or-later: vedi il file LICENSE.
 */
package com.ciccarelli.xena.data

/** Una sezione di rclone.conf. toString() non mostra mai le chiavi. */
data class RcloneRemote(val name: String, val values: Map<String, String>) {
    val type get() = values["type"]
    val accessKey get() = values["access_key_id"].orEmpty()
    val secretKey get() = values["secret_access_key"].orEmpty()
    val region get() = values["region"].orEmpty()
    val endpoint get() = values["endpoint"].orEmpty()

    override fun toString() = "RcloneRemote(name=$name, type=$type, endpoint=$endpoint, region=$region)"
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
    fun s3Remotes(text: String) = parse(text).filter { it.type.equals("s3", ignoreCase = true) }
}
