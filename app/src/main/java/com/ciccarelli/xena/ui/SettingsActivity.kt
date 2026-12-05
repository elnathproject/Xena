/*
 * Xena: lettore musicale Android per un bucket S3.
 * Copyright (C) 2026 Alessandro Ciccarelli. GPL-3.0-or-later: vedi il file LICENSE.
 */
package com.ciccarelli.xena.ui

import android.app.AlertDialog
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import android.widget.ArrayAdapter
import android.widget.AutoCompleteTextView
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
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
import java.io.IOException
import java.util.concurrent.Executors

/** Dati di accesso: inserimento a mano o importazione da rclone.conf. */
class SettingsActivity : ComponentActivity() {
    private lateinit var endpoint: EditText
    private lateinit var region: EditText
    private lateinit var bucket: AutoCompleteTextView
    private lateinit var root: EditText
    private lateinit var accessKey: EditText
    private lateinit var secretKey: EditText
    private lateinit var virtualHost: CheckBox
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
        result = findViewById(R.id.result)

        if (savedInstanceState == null) {
            val c = ConfigStore(this).load()
            endpoint.setText(c?.endpoint ?: "s3.cubbit.eu")
            region.setText(c?.region ?: "eu-west-1")
            bucket.setText(c?.bucket.orEmpty())
            root.setText(c?.rootPrefix.orEmpty())
            accessKey.setText(c?.accessKey.orEmpty())
            secretKey.setText(c?.secretKey.orEmpty())
            virtualHost.isChecked = c?.virtualHost ?: false
        }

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

    private fun current() = S3Config(
        endpoint = endpoint.text.toString().trim(),
        region = region.text.toString().trim(),
        bucket = bucket.text.toString().trim(),
        rootPrefix = root.text.toString().trim(),
        accessKey = accessKey.text.toString().trim(),
        secretKey = secretKey.text.toString().trim(),
        virtualHost = virtualHost.isChecked,
    )

    /** Messaggio sul primo campo obbligatorio vuoto, oppure null. */
    private fun missing(c: S3Config) = when {
        c.host.isEmpty() -> "Manca l'endpoint."
        c.region.isEmpty() -> "Manca la regione."
        c.bucket.isEmpty() -> "Manca il bucket: sceglilo con «Elenco» o scrivilo a mano."
        c.accessKey.isEmpty() -> "Manca l'access key."
        c.secretKey.isEmpty() -> "Manca la secret key."
        else -> null
    }

    private fun test() {
        val c = current()
        missing(c)?.let { result.text = it; return }
        result.text = "Prova in corso…"
        io.execute {
            val msg = try {
                val page = S3Client(c).listPage(c.root, maxKeys = 20)
                val n = page.folders.size + page.files.count { !Library.isHidden(it.key.removePrefix(c.root)) }
                "Connessione riuscita: la cartella iniziale contiene " +
                    (if (page.nextToken != null) "più di $n elementi." else "$n elementi.")
            } catch (e: IOException) {
                e.message ?: "Errore."
            }
            runOnUiThread { result.text = msg }
        }
    }

    /** Chiede a Cubbit i bucket visibili con queste chiavi e li mostra nel menu a tendina. */
    private fun fetchBuckets() {
        val c = current()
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
            RcloneConf.s3Remotes(text)
        } catch (e: RcloneConf.Encrypted) {
            result.text = e.message
            return
        } catch (e: Exception) {
            result.text = "Impossibile leggere il file (${e.javaClass.simpleName})."
            return
        }
        when (remotes.size) {
            0 -> result.text = "Nel file non c'è nessuna configurazione di tipo s3."
            1 -> apply(remotes[0], uri)
            else -> AlertDialog.Builder(this)
                .setTitle("Quale configurazione?")
                .setItems(remotes.map { it.name }.toTypedArray()) { _, which -> apply(remotes[which], uri) }
                .setNegativeButton("Annulla", null)
                .show()
        }
    }

    private fun apply(r: RcloneRemote, uri: Uri) {
        if (r.endpoint.isNotEmpty()) endpoint.setText(r.endpoint)
        if (r.region.isNotEmpty()) region.setText(r.region)
        accessKey.setText(r.accessKey)
        secretKey.setText(r.secretKey)
        result.text = "Importata la configurazione «${r.name}». " +
            (if (bucket.text.isBlank()) "Cerco i bucket…" else "Controlla i dati e salva.")
        if (bucket.text.isBlank()) fetchBuckets()
        AlertDialog.Builder(this)
            .setTitle("Eliminare il file?")
            .setMessage("Il file rclone.conf contiene le chiavi in chiaro. Ora che sono nell'app conviene eliminarlo dal telefono.")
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
