/*
 * Xena: Android music player for S3 and WebDAV.
 * Copyright (C) 2026 Elnath Project. GPL-3.0-or-later: see the LICENSE file.
 */
package com.ciccarelli.xena.ui

import android.app.AlertDialog
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import android.text.Editable
import android.text.TextWatcher
import android.text.format.Formatter
import android.view.View
import android.widget.ArrayAdapter
import android.widget.AutoCompleteTextView
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.RadioGroup
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import com.ciccarelli.xena.R
import com.ciccarelli.xena.data.ConfigStore
import com.ciccarelli.xena.data.Library
import com.ciccarelli.xena.data.RcloneConf
import com.ciccarelli.xena.data.RcloneRemote
import com.ciccarelli.xena.info.MeasureDb
import com.ciccarelli.xena.net.Certs
import com.ciccarelli.xena.net.PersonalCert
import com.ciccarelli.xena.net.PinnedCert
import com.ciccarelli.xena.net.PinnedTrust
import com.ciccarelli.xena.s3.S3Client
import com.ciccarelli.xena.s3.S3Config
import com.ciccarelli.xena.s3.S3Exception
import com.ciccarelli.xena.source.Problem
import com.ciccarelli.xena.source.SourceConfig
import com.ciccarelli.xena.source.SourceException
import com.ciccarelli.xena.webdav.WebDavConfig
import java.io.IOException
import java.security.cert.X509Certificate
import java.util.concurrent.Executors

/** Access details for S3 or WebDAV: typed in or imported from rclone.conf. */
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

    /** The personal-certificate box of a group (layout cert_box.xml). */
    private class CertBox(root: View) {
        val toggle: Switch = root.findViewById(R.id.cert_switch)
        val details: View = root.findViewById(R.id.cert_details)
        val status: TextView = root.findViewById(R.id.cert_status)
        val importButton: Button = root.findViewById(R.id.cert_import)
        val remove: Button = root.findViewById(R.id.cert_remove)
    }

    private lateinit var s3Box: CertBox
    private lateinit var davBox: CertBox

    // The certificate of each source as edited here (with the host it belongs to), and as saved.
    // The one edited here is written only by Save: leaving the settings without saving drops it.
    private var s3Cert = PersonalCert.OFF
    private var davCert = PersonalCert.OFF
    private var s3Saved = PersonalCert.OFF
    private var davSaved = PersonalCert.OFF
    private var importForWebDav = false

    /** All the saved statistics, written where the system picker says. */
    private val saveMeasures = registerForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        if (uri == null) return@registerForActivityResult
        Thread {
            val saved = runCatching {
                val csv = MeasureDb.of(this).statsCsv()
                (contentResolver.openOutputStream(uri) ?: error("no stream")).use { it.write(csv.toByteArray()) }
            }.isSuccess
            runOnUiThread { Toast.makeText(this, if (saved) R.string.stats_saved else R.string.stats_not_saved, Toast.LENGTH_SHORT).show() }
        }.start()
    }

    private val pickConf = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) importConf(uri)
    }

    private val pickCert = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) importCert(uri)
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
        s3Box = CertBox(findViewById(R.id.s3_cert))
        davBox = CertBox(findViewById(R.id.dav_cert))
        sourceType.setOnCheckedChangeListener { _, _ -> showGroup() }

        val store = ConfigStore(this)
        s3Saved = store.loadS3()?.personalCert ?: PersonalCert.OFF
        davSaved = store.loadWebDav()?.personalCert ?: PersonalCert.OFF
        if (savedInstanceState == null) {
            s3Cert = s3Saved
            davCert = davSaved
            s3Box.toggle.isChecked = s3Saved.enabled
            davBox.toggle.isChecked = davSaved.enabled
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
        } else {
            s3Cert = restoreCert(savedInstanceState, "s3")
            davCert = restoreCert(savedInstanceState, "dav")
        }
        showGroup()
        setUpCertBoxes()

        findViewById<Button>(R.id.import_conf).setOnClickListener { pickConf.launch(arrayOf("*/*")) }
        findViewById<Button>(R.id.fetch_buckets).setOnClickListener { fetchBuckets() }
        bucket.setOnClickListener { showBuckets() }
        findViewById<Button>(R.id.test).setOnClickListener { test() }
        findViewById<Button>(R.id.save).setOnClickListener { save() }
        findViewById<Button>(R.id.clear_measures).setOnClickListener { askClearMeasures() }
        findViewById<Button>(R.id.export_measures).setOnClickListener { saveMeasures.launch(EXPORT_NAME) }
        showMeasures()
    }

    /** Count and size of the saved measurements, read away from the main thread. */
    private fun showMeasures() {
        val view = findViewById<TextView>(R.id.measures_usage)
        Thread {
            val (count, bytes) = MeasureDb.of(this).usage()
            runOnUiThread {
                if (!isDestroyed) {
                    findViewById<Button>(R.id.export_measures).isEnabled = count > 0
                    view.text = resources.getQuantityString(
                        R.plurals.measures_usage, count.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
                        count, Formatter.formatShortFileSize(this, bytes),
                    )
                }
            }
        }.start()
    }

    private fun askClearMeasures() {
        AlertDialog.Builder(this)
            .setMessage(R.string.measures_clear_ask)
            .setPositiveButton(R.string.measures_clear_ok) { _, _ ->
                Thread {
                    MeasureDb.of(this).clear()
                    runOnUiThread { if (!isDestroyed) showMeasures() }
                }.start()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    override fun onDestroy() {
        io.shutdownNow()
        super.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        saveCert(outState, "s3", s3Cert.copy(enabled = s3Box.toggle.isChecked))
        saveCert(outState, "dav", davCert.copy(enabled = davBox.toggle.isChecked))
    }

    private fun saveCert(b: Bundle, p: String, c: PersonalCert) {
        b.putBoolean("${p}CertOn", c.enabled)
        c.cert?.let { b.putByteArray("${p}Cert", it.der) }
        b.putString("${p}CertHost", c.host)
    }

    private fun restoreCert(b: Bundle, p: String): PersonalCert {
        val cert = b.getByteArray("${p}Cert")?.let { runCatching { PinnedCert(it) }.getOrNull() }
        val c = PersonalCert(b.getBoolean("${p}CertOn"), cert, b.getString("${p}CertHost").orEmpty())
        (if (p == "s3") s3Box else davBox).toggle.isChecked = c.enabled
        return c
    }

    /**
     * The two boxes of the personal certificate. The two switches have the same id (one layout
     * included twice), so Android does not save their state: onSaveInstanceState does.
     */
    private fun setUpCertBoxes() {
        for (box in listOf(s3Box, davBox)) {
            box.toggle.isSaveEnabled = false
            box.toggle.setOnCheckedChangeListener { _, _ -> showCerts() }
        }
        s3Box.importButton.setOnClickListener { pickCertFor(webDav = false) }
        davBox.importButton.setOnClickListener { pickCertFor(webDav = true) }
        s3Box.remove.setOnClickListener { s3Cert = s3Cert.copy(cert = null, host = ""); showCerts() }
        davBox.remove.setOnClickListener { davCert = davCert.copy(cert = null, host = ""); showCerts() }
        // a certificate belongs to an address: changing it shows that none is saved for the new one
        val watcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) = showCerts()
        }
        endpoint.addTextChangedListener(watcher)
        bucket.addTextChangedListener(watcher)
        davUrl.addTextChangedListener(watcher)
        virtualHost.setOnCheckedChangeListener { _, _ -> showCerts() }
        showCerts()
    }

    private fun showCerts() {
        showCert(s3Box, currentS3(), s3Saved)
        showCert(davBox, currentWebDav(), davSaved)
    }

    private fun showCert(box: CertBox, c: SourceConfig, saved: PersonalCert) {
        box.details.visibility = if (box.toggle.isChecked) View.VISIBLE else View.GONE
        val pc = c.personalCert
        val cert = pc.certFor(c.certHosts)
        box.remove.isEnabled = cert != null
        box.status.text = if (cert == null) {
            getString(R.string.cert_none)
        } else {
            val text = getString(R.string.cert_in_use, pc.host, cert.fingerprint)
            if (saved.enabled && saved.certFor(c.certHosts) == cert) text else text + "\n" + getString(R.string.cert_not_saved_yet)
        }
    }

    private fun pickCertFor(webDav: Boolean) {
        val c = if (webDav) currentWebDav() else currentS3()
        if (c.certHosts.isEmpty()) {
            result.text = getString(R.string.cert_need_address)
            return
        }
        importForWebDav = webDav
        pickCert.launch(arrayOf("*/*")) // .crt, .pem and .der have no reliable MIME type
    }

    /** A certificate file chosen by the user: PEM or DER, the first certificate of a chain. */
    private fun importCert(uri: Uri) {
        val cert = try {
            val bytes = contentResolver.openInputStream(uri)?.use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(16 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    if (out.size() > 1024 * 1024) throw IOException("too large") // no certificate is this big
                }
                out.toByteArray()
            } ?: throw IOException("No input stream")
            PinnedCert.of(Certs.read(bytes))
        } catch (e: Exception) {
            result.text = getString(R.string.cert_unreadable)
            return
        }
        if (importForWebDav) {
            davCert = PersonalCert(true, cert, currentWebDav().host)
        } else {
            s3Cert = PersonalCert(true, cert, currentS3().hostName)
        }
        result.text = getString(R.string.cert_imported)
        showCerts()
    }

    /**
     * «Trust on first connection»: the server presented a certificate the phone does not recognise
     * (or a different one from the saved certificate). Its certificate is read with a handshake only,
     * then shown; it is kept, until Save, only if the user confirms.
     */
    private fun offerCert(c: SourceConfig, e: SourceException) {
        val host = e.args.firstOrNull() ?: return
        val port = when (c) {
            is S3Config -> c.port
            is WebDavConfig -> c.port
            else -> return
        }
        io.execute {
            val leaf = try {
                PinnedTrust.probe(host, port).first()
            } catch (x: Exception) {
                null
            }
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                if (leaf == null) {
                    result.text = describe(e) + "\n" + getString(R.string.cert_probe_failed, host)
                } else {
                    showCertDialog(c, e, host, leaf)
                }
            }
        }
    }

    private fun showCertDialog(c: SourceConfig, e: SourceException, host: String, leaf: X509Certificate) {
        val pinned = PinnedCert.of(leaf)
        val changed = e.problem == Problem.CERT_CHANGED
        AlertDialog.Builder(this)
            .setTitle(if (changed) getString(R.string.cert_title_changed, host) else getString(R.string.cert_title_new))
            .setMessage(
                getString(
                    R.string.cert_details, host, leaf.subjectX500Principal.name, leaf.issuerX500Principal.name,
                    Certs.day(leaf.notBefore), Certs.day(leaf.notAfter), pinned.fingerprint,
                ),
            )
            .setPositiveButton(R.string.cert_trust) { _, _ ->
                val pc = PersonalCert(true, pinned, host)
                if (c is WebDavConfig) davCert = pc else s3Cert = pc
                showCerts()
                result.text = getString(R.string.cert_trusted)
                test()
            }
            .setNegativeButton(R.string.cancel) { _, _ -> result.text = describe(e) }
            .setOnCancelListener { result.text = describe(e) }
            .show()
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
        personalCert = davCert.copy(enabled = davBox.toggle.isChecked),
    )

    private fun currentS3() = S3Config(
        endpoint = endpoint.text.toString().trim(),
        region = region.text.toString().trim(),
        bucket = bucket.text.toString().trim(),
        rootPrefix = root.text.toString().trim(),
        accessKey = accessKey.text.toString().trim(),
        secretKey = secretKey.text.toString().trim(),
        virtualHost = virtualHost.isChecked,
        personalCert = s3Cert.copy(enabled = s3Box.toggle.isChecked),
    )

    /** Message about the first empty required field, or null. */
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
                // with the switch on, a certificate not saved yet or changed can be seen and trusted here
                if (e is SourceException && (e.problem == Problem.CERT_NOT_SAVED || e.problem == Problem.CERT_CHANGED)) {
                    runOnUiThread { offerCert(c, e) }
                    return@execute
                }
                describe(e)
            }
            runOnUiThread { result.text = msg }
        }
    }

    /** Asks the S3 server for the buckets visible with these keys and shows them in the drop-down list. */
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
            // the list, or the error turned into text here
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

    /** Drop-down list with all the buckets, not filtered by the text already typed. */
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

    private companion object {
        const val EXPORT_NAME = "Xena - statistics.csv"
    }
}
