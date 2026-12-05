/*
 * Xena: lettore musicale Android per S3 e WebDAV.
 * Copyright (C) 2026 Elnath Project. GPL-3.0-or-later: vedi il file LICENSE.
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

/**
 * Tipi di errore delle sorgenti. Il testo da mostrare sta nelle risorse dell'app (ui/Messages.kt),
 * nella lingua del telefono; qui restano solo il tipo e i dettagli, mai credenziali o URL firmati.
 */
enum class Problem {
    UNREACHABLE, // args: host
    TIMEOUT, // args: host
    TLS, // args: host
    NETWORK, // args: nome dell'eccezione
    UNREADABLE_RESPONSE,
    RESPONSE_TOO_LARGE,
    LISTING_TOO_LONG,
    S3_UNKNOWN_ACCESS_KEY, // args: dettaglio HTTP
    S3_WRONG_SECRET, // args: dettaglio HTTP
    S3_ACCESS_DENIED, // args: dettaglio HTTP
    S3_NO_SUCH_BUCKET, // args: bucket, dettaglio HTTP
    S3_CHECK_REGION, // args: dettaglio HTTP
    S3_OTHER_ENDPOINT, // args: dettaglio HTTP
    S3_FORBIDDEN, // args: dettaglio HTTP
    NOT_FOUND, // args: dettaglio HTTP
    SERVER_ERROR, // args: dettaglio HTTP
    DAV_AUTH,
    DAV_FORBIDDEN,
    DAV_NOT_FOUND,
    DAV_NOT_WEBDAV, // args: codice HTTP
    DAV_REDIRECT, // args: codice HTTP
    DAV_NOT_MULTISTATUS,
    DAV_HTTPS_ONLY,
    DAV_BAD_URL,
}

/** Errore di una sorgente; [message] (in inglese) serve solo ai log, l'interfaccia usa [problem]. */
open class SourceException(
    val problem: Problem,
    vararg val args: String,
    val httpCode: Int = 0,
) : IOException(problem.name + if (args.isEmpty()) "" else args.joinToString(", ", " (", ")"))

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
