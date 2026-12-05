/*
 * Xena: lettore musicale Android per S3 e WebDAV.
 * Copyright (C) 2026 Elnath Project. GPL-3.0-or-later: vedi il file LICENSE.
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
            c.host.isEmpty() -> getString(R.string.missing_endpoint)
            c.region.isEmpty() -> getString(R.string.missing_region)
            c.bucket.isEmpty() -> getString(R.string.missing_bucket)
            c.accessKey.isEmpty() -> getString(R.string.missing_access_key)
            c.secretKey.isEmpty() -> getString(R.string.missing_secret_key)
            else -> null
        }
        is WebDavConfig -> when {
            c.url.isEmpty() -> getString(R.string.missing_dav_url)
            !c.isHttps -> getString(R.string.err_dav_https_only)
            c.host.isEmpty() -> getString(R.string.invalid_dav_url)
            else -> null
        }
        else -> getString(R.string.err_generic)
    }

    private fun test() {
        val c = current()
        missing(c)?.let { result.text = it; return }
        result.text = getString(R.string.testing)
        io.execute {
            val msg = try {
                if (c is S3Config) {
                    val page = S3Client(c).listPage(c.root, maxKeys = 20)
                    val n = page.folders.size + page.files.count { !Library.isHidden(it.key.removePrefix(c.root)) }
                    if (page.nextToken != null) getString(R.string.test_ok_more, n)
                    else resources.getQuantityString(R.plurals.test_ok, n, n)
                } else {
                    val l = c.client().list(c.root)
                    val n = l.folders.size + l.files.count { !Library.isHidden(it.key.removePrefix(c.root)) }
                    resources.getQuantityString(R.plurals.test_ok, n, n)
                }
            } catch (e: IOException) {
                describe(e)
            }
            runOnUiThread { result.text = msg }
        }
    }

    /** Chiede al server S3 i bucket visibili con queste chiavi e li mostra nel menu a tendina. */
    private fun fetchBuckets() {
        val c = currentS3()
        val miss = when {
            c.host.isEmpty() -> getString(R.string.missing_endpoint)
            c.region.isEmpty() -> getString(R.string.missing_region)
            c.accessKey.isEmpty() || c.secretKey.isEmpty() -> getString(R.string.missing_keys_for_buckets)
            else -> null
        }
        if (miss != null) { result.text = miss; return }
        result.text = getString(R.string.fetching_buckets)
        io.execute {
            // Result<lista> oppure il testo dell'errore già pronto
            val names: Result<List<String>> = try {
                Result.success(S3Client(c).listBuckets())
            } catch (e: IOException) {
                Result.failure(e)
            }
            val error = names.exceptionOrNull()?.let { e ->
                if (e is S3Exception && e.httpCode == 403 && e.s3Code != "InvalidAccessKeyId" && e.s3Code != "SignatureDoesNotMatch") {
                    getString(R.string.no_bucket_permission)
                } else describe(e)
            }
            runOnUiThread {
                if (error != null) result.text = error
                names.onSuccess { list ->
                    when {
                        list.isEmpty() -> result.text = getString(R.string.no_buckets)
                        list.size == 1 && bucket.text.isBlank() -> {
                            bucket.setText(list[0])
                            result.text = getString(R.string.bucket_found, list[0])
                        }
                        else -> {
                            bucket.setAdapter(ArrayAdapter(this, android.R.layout.simple_dropdown_item_1line, list))
                            result.text = resources.getQuantityString(R.plurals.buckets_found, list.size, list.size)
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
        Toast.makeText(this, R.string.saved, Toast.LENGTH_SHORT).show()
        finish()
    }

    private fun importConf(uri: Uri) {
        val remotes = try {
            val text = contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) }
                ?: throw IOException("No input stream")
            RcloneConf.usableRemotes(text)
        } catch (e: RcloneConf.Encrypted) {
            result.text = getString(R.string.conf_encrypted)
            return
        } catch (e: Exception) {
            result.text = getString(R.string.file_unreadable, e.javaClass.simpleName)
            return
        }
        when (remotes.size) {
            0 -> result.text = getString(R.string.conf_none)
            1 -> applyRemote(remotes[0], uri)
            else -> AlertDialog.Builder(this)
                .setTitle(R.string.conf_which)
                .setItems(remotes.map { "${it.name} (${it.type})" }.toTypedArray()) { _, which -> applyRemote(remotes[which], uri) }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }
    }

    private fun applyRemote(r: RcloneRemote, uri: Uri) {
        if (r.isWebDav) {
            if (r.hasBearerToken) {
                result.text = getString(R.string.conf_token, r.name)
                return
            }
            val password = try {
                r.password
            } catch (e: RcloneConf.BadPassword) {
                result.text = getString(R.string.conf_bad_password)
                return
            }
            sourceType.check(R.id.type_webdav)
            davUrl.setText(r.url)
            davUser.setText(r.user)
            davPassword.setText(password)
            result.text = getString(R.string.conf_imported, r.name)
        } else {
            sourceType.check(R.id.type_s3)
            if (r.endpoint.isNotEmpty()) endpoint.setText(r.endpoint)
            if (r.region.isNotEmpty()) region.setText(r.region)
            accessKey.setText(r.accessKey)
            secretKey.setText(r.secretKey)
            result.text = getString(if (bucket.text.isBlank()) R.string.conf_imported_fetching else R.string.conf_imported, r.name)
            if (bucket.text.isBlank()) fetchBuckets()
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.conf_delete_title)
            .setMessage(R.string.conf_delete_message)
            .setPositiveButton(R.string.conf_delete) { _, _ -> deleteConf(uri) }
            .setNegativeButton(R.string.conf_keep, null)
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
            if (ok) R.string.conf_deleted else R.string.conf_not_deleted,
            Toast.LENGTH_LONG,
        ).show()
    }
}
