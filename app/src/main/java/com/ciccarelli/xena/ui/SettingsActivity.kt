/*
 * Xena: lettore musicale Android per S3 e WebDAV.
 * Copyright (C) 2026 Alessandro Ciccarelli. GPL-3.0-or-later: vedi il file LICENSE.
 */
package com.ciccarelli.xena.ui

import android.app.AlertDialog
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import android.view.View
import android.widget.ArrayAdapter
import android.widget.AutoCompleteTextView
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.RadioGroup
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import com.ciccarelli.xena.R
import com.ciccarelli.xena.data.ConfigStore
import com.ciccarelli.xena.data.Library
import com.ciccarelli.xena.data.RcloneConf
import com.ciccarelli.xena.data.RcloneRemote
import com.ciccarelli.xena.s3.S3Client
import com.ciccarelli.xena.s3.S3Config
import com.ciccarelli.xena.s3.S3Exception
import com.ciccarelli.xena.source.SourceConfig
import com.ciccarelli.xena.webdav.WebDavConfig
import java.io.IOException
import java.util.concurrent.Executors

/** Dati di accesso a S3 o WebDAV: inserimento a mano o importazione da rclone.conf. */
class SettingsActivity : ComponentActivity() {
    private lateinit var endpoint: EditText
    private lateinit var region: EditText
    private lateinit var bucket: AutoCompleteTextView
    private lateinit var root: EditText
    private lateinit var accessKey: EditText
    private lateinit var secretKey: EditText
    private lateinit var virtualHost: CheckBox
    private lateinit var davUrl: EditText
    private lateinit var davUser: EditText
    private lateinit var davPassword: EditText
    private lateinit var davRoot: EditText
    private lateinit var sourceType: RadioGroup
    private lateinit var result: TextView
    private val io = Executors.newSingleThreadExecutor()

    private val pickConf = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) importConf(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)
        endpoint = findViewById(R.id.endpoint)
        region = findViewById(R.id.region)
        bucket = findViewById(R.id.bucket)
        root = findViewById(R.id.root)
        accessKey = findViewById(R.id.access_key)
        secretKey = findViewById(R.id.secret_key)
        virtualHost = findViewById(R.id.virtual_host)
        davUrl = findViewById(R.id.dav_url)
        davUser = findViewById(R.id.dav_user)
        davPassword = findViewById(R.id.dav_password)
        davRoot = findViewById(R.id.dav_root)
        sourceType = findViewById(R.id.source_type)
        result = findViewById(R.id.result)
        sourceType.setOnCheckedChangeListener { _, _ -> showGroup() }

        if (savedInstanceState == null) {
            val store = ConfigStore(this)
            val c = store.loadS3()
            endpoint.setText(c?.endpoint.orEmpty())
            region.setText(c?.region.orEmpty())
            bucket.setText(c?.bucket.orEmpty())
            root.setText(c?.rootPrefix.orEmpty())
            accessKey.setText(c?.accessKey.orEmpty())
            secretKey.setText(c?.secretKey.orEmpty())
            virtualHost.isChecked = c?.virtualHost ?: false
            val d = store.loadWebDav()
            davUrl.setText(d?.url.orEmpty())
            davUser.setText(d?.user.orEmpty())
            davPassword.setText(d?.password.orEmpty())
            davRoot.setText(d?.rootPrefix.orEmpty())
            sourceType.check(if (store.activeType() == ConfigStore.TYPE_WEBDAV) R.id.type_webdav else R.id.type_s3)
        }
        showGroup()

        findViewById<Button>(R.id.import_conf).setOnClickListener { pickConf.launch(arrayOf("*/*")) }
        findViewById<Button>(R.id.fetch_buckets).setOnClickListener { fetchBuckets() }
        bucket.setOnClickListener { showBuckets() }
        findViewById<Button>(R.id.test).setOnClickListener { test() }
        findViewById<Button>(R.id.save).setOnClickListener { save() }
    }

    override fun onDestroy() {
        io.shutdownNow()
        super.onDestroy()
    }

    private val isWebDav get() = sourceType.checkedRadioButtonId == R.id.type_webdav

    private fun showGroup() {
        findViewById<View>(R.id.s3_group).visibility = if (isWebDav) View.GONE else View.VISIBLE
        findViewById<View>(R.id.dav_group).visibility = if (isWebDav) View.VISIBLE else View.GONE
    }

    private fun current(): SourceConfig = if (isWebDav) currentWebDav() else currentS3()

    private fun currentWebDav() = WebDavConfig(
        url = davUrl.text.toString().trim(),
        user = davUser.text.toString().trim(),
        password = davPassword.text.toString(),
        rootPrefix = davRoot.text.toString().trim(),
    )

    private fun currentS3() = S3Config(
        endpoint = endpoint.text.toString().trim(),
        region = region.text.toString().trim(),
        bucket = bucket.text.toString().trim(),
        rootPrefix = root.text.toString().trim(),
        accessKey = accessKey.text.toString().trim(),
        secretKey = secretKey.text.toString().trim(),
        virtualHost = virtualHost.isChecked,
    )

    /** Messaggio sul primo campo obbligatorio vuoto, oppure null. */
    private fun missing(c: SourceConfig): String? = when (c) {
        is S3Config -> when {
            c.host.isEmpty() -> "Manca l'endpoint."
            c.region.isEmpty() -> "Manca la regione."
            c.bucket.isEmpty() -> "Manca il bucket: sceglilo con «Elenco» o scrivilo a mano."
            c.accessKey.isEmpty() -> "Manca l'access key."
            c.secretKey.isEmpty() -> "Manca la secret key."
            else -> null
        }
        is WebDavConfig -> when {
            c.url.isEmpty() -> "Manca l'indirizzo WebDAV."
            !c.isHttps -> "Serve un indirizzo https://: Xena non manda la password in chiaro."
            c.host.isEmpty() -> "Indirizzo WebDAV non valido."
            else -> null
        }
        else -> "Sorgente sconosciuta."
    }

    private fun test() {
        val c = current()
        missing(c)?.let { result.text = it; return }
        result.text = "Prova in corso…"
        io.execute {
            val msg = try {
                if (c is S3Config) {
                    val page = S3Client(c).listPage(c.root, maxKeys = 20)
                    val n = page.folders.size + page.files.count { !Library.isHidden(it.key.removePrefix(c.root)) }
                    "Connessione riuscita: la cartella iniziale contiene " +
                        (if (page.nextToken != null) "più di $n elementi." else "$n elementi.")
                } else {
                    val l = c.client().list(c.root)
                    val n = l.folders.size + l.files.count { !Library.isHidden(it.key.removePrefix(c.root)) }
                    "Connessione riuscita: la cartella iniziale contiene $n elementi."
                }
            } catch (e: IOException) {
                e.message ?: "Errore."
            }
            runOnUiThread { result.text = msg }
        }
    }

    /** Chiede al server S3 i bucket visibili con queste chiavi e li mostra nel menu a tendina. */
    private fun fetchBuckets() {
        val c = currentS3()
        val miss = when {
            c.host.isEmpty() -> "Manca l'endpoint."
            c.region.isEmpty() -> "Manca la regione."
            c.accessKey.isEmpty() || c.secretKey.isEmpty() -> "Servono access key e secret key per elencare i bucket."
            else -> null
        }
        if (miss != null) { result.text = miss; return }
        result.text = "Cerco i bucket…"
        io.execute {
            val names = try {
                Result.success(S3Client(c).listBuckets())
            } catch (e: S3Exception) {
                Result.failure(
                    if (e.httpCode == 403 && e.s3Code != "InvalidAccessKeyId" && e.s3Code != "SignatureDoesNotMatch") {
                        S3Exception("Queste chiavi non hanno il permesso di elencare i bucket: scrivi il nome a mano.")
                    } else e,
                )
            } catch (e: IOException) {
                Result.failure(e)
            }
            runOnUiThread {
                names.onFailure { result.text = it.message }
                names.onSuccess { list ->
                    when {
                        list.isEmpty() -> result.text = "Nessun bucket visibile con queste chiavi."
                        list.size == 1 && bucket.text.isBlank() -> {
                            bucket.setText(list[0])
                            result.text = "Bucket trovato: «${list[0]}». Controlla i dati e salva."
                        }
                        else -> {
                            bucket.setAdapter(ArrayAdapter(this, android.R.layout.simple_dropdown_item_1line, list))
                            result.text = "${list.size} bucket trovati: sceglilo dal menu."
                            showBuckets()
                        }
                    }
                }
            }
        }
    }

    /** Menu a tendina con tutti i bucket, senza filtrarli sul testo già scritto. */
    private fun showBuckets() {
        val adapter = bucket.adapter as? ArrayAdapter<*> ?: return
        adapter.filter.filter(null) { bucket.showDropDown() }
    }

    private fun save() {
        val c = current()
        missing(c)?.let { result.text = it; return }
        ConfigStore(this).save(c)
        Toast.makeText(this, "Impostazioni salvate.", Toast.LENGTH_SHORT).show()
        finish()
    }

    private fun importConf(uri: Uri) {
        val remotes = try {
            val text = contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) }
                ?: throw IOException("File non leggibile.")
            RcloneConf.usableRemotes(text)
        } catch (e: RcloneConf.Encrypted) {
            result.text = e.message
            return
        } catch (e: Exception) {
            result.text = "Impossibile leggere il file (${e.javaClass.simpleName})."
            return
        }
        when (remotes.size) {
            0 -> result.text = "Nel file non c'è nessuna configurazione di tipo s3 o webdav."
            1 -> applyRemote(remotes[0], uri)
            else -> AlertDialog.Builder(this)
                .setTitle("Quale configurazione?")
                .setItems(remotes.map { "${it.name} (${it.type})" }.toTypedArray()) { _, which -> applyRemote(remotes[which], uri) }
                .setNegativeButton("Annulla", null)
                .show()
        }
    }

    private fun applyRemote(r: RcloneRemote, uri: Uri) {
        if (r.isWebDav) {
            if (r.hasBearerToken) {
                result.text = "La configurazione «${r.name}» usa un token: Xena accetta solo nome utente e password."
                return
            }
            val password = try {
                r.password
            } catch (e: RcloneConf.BadPassword) {
                result.text = e.message
                return
            }
            sourceType.check(R.id.type_webdav)
            davUrl.setText(r.url)
            davUser.setText(r.user)
            davPassword.setText(password)
            result.text = "Importata la configurazione «${r.name}». Controlla i dati e salva."
        } else {
            sourceType.check(R.id.type_s3)
            if (r.endpoint.isNotEmpty()) endpoint.setText(r.endpoint)
            if (r.region.isNotEmpty()) region.setText(r.region)
            accessKey.setText(r.accessKey)
            secretKey.setText(r.secretKey)
            result.text = "Importata la configurazione «${r.name}». " +
                (if (bucket.text.isBlank()) "Cerco i bucket…" else "Controlla i dati e salva.")
            if (bucket.text.isBlank()) fetchBuckets()
        }
        AlertDialog.Builder(this)
            .setTitle("Eliminare il file?")
            .setMessage("Il file rclone.conf contiene le credenziali quasi in chiaro. Ora che sono nell'app conviene eliminarlo dal telefono.")
            .setPositiveButton("Elimina") { _, _ -> deleteConf(uri) }
            .setNegativeButton("Lascialo", null)
            .show()
    }

    private fun deleteConf(uri: Uri) {
        val ok = try {
            DocumentsContract.deleteDocument(contentResolver, uri)
        } catch (e: Exception) {
            false
        }
        Toast.makeText(
            this,
            if (ok) "File eliminato." else "Non posso eliminarlo da qui: cancellalo con il gestore dei file.",
            Toast.LENGTH_LONG,
        ).show()
    }
}
