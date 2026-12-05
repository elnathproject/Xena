/*
 * Xena: lettore musicale Android per S3 e WebDAV.
 * Copyright (C) 2026 Alessandro Ciccarelli. GPL-3.0-or-later: vedi il file LICENSE.
 */
package com.ciccarelli.xena.source

import java.io.IOException

/** Un file di una cartella remota: chiave relativa alla radice della sorgente («A/B/01.mp3») e dimensione. */
data class RemoteFile(val key: String, val size: Long)

/**
 * Contenuto di una cartella: sottocartelle come prefissi con la barra finale («A/B/») e file.
 * Le chiavi sono sempre relative alla radice della sorgente, sia per S3 sia per WebDAV.
 */
data class Listing(val folders: List<String>, val files: List<RemoteFile>)

/** Indirizzo da cui ExoPlayer legge un brano, con le intestazioni da aggiungere alla richiesta. */
class Playable(val url: String, val headers: Map<String, String> = emptyMap()) {
    override fun toString() = "Playable(…)" // l'URL firmato e le intestazioni contengono credenziali
}

/** Errore con un messaggio in italiano da mostrare all'utente, senza credenziali né URL firmati. */
open class SourceException(message: String, val httpCode: Int = 0) : IOException(message)

/** Una sorgente della musica: elenca le cartelle e dice come leggere un brano. */
interface MusicSource {
    fun list(prefix: String): Listing

    /** Va chiamato al momento della lettura: per S3 crea un URL firmato che scade. */
    fun playable(key: String): Playable
}

/** Impostazioni di una sorgente. toString() non mostra mai le credenziali. */
interface SourceConfig {
    /** Cartella iniziale come prefisso: vuota oppure «cartella/sottocartella/». */
    val root: String

    /** Nome della radice nel percorso a pillole: il bucket o il nome del server. */
    val label: String

    /** Identità della sorgente, per ricordare l'ultima cartella aperta. */
    val id: String

    fun client(): MusicSource
}

/** «/A/B» o «A/B/» → «A/B/»; vuoto → «». */
fun normalizePrefix(folder: String): String =
    folder.trim().trim('/').let { if (it.isEmpty()) "" else "$it/" }
