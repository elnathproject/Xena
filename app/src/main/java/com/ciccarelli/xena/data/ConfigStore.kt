/*
 * Xena: Android music player for S3 and WebDAV.
 * Copyright (C) 2026 Elnath Project. GPL-3.0-or-later: see the LICENSE file.
 */
package com.ciccarelli.xena.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.ciccarelli.xena.net.PersonalCert
import com.ciccarelli.xena.net.PinnedCert
import com.ciccarelli.xena.s3.S3Config
import com.ciccarelli.xena.source.SourceConfig
import com.ciccarelli.xena.webdav.WebDavConfig
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Settings stored on the phone: one S3 and one WebDAV configuration, plus which one is in use.
 * Access key, secret key and WebDAV password are encrypted with AES-GCM and an Android Keystore key
 * that never leaves the device; the rest is in clear text, the personal certificate of each source
 * included (a certificate is public).
 *
 * Written here instead of using androidx.security:security-crypto, which Google has deprecated.
 */
class ConfigStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("xena", Context.MODE_PRIVATE)

    /** The source in use, or null if none is configured yet. Without «type» (versions ≤ 0.2) it is S3. */
    fun load(): SourceConfig? = if (activeType() == TYPE_WEBDAV) loadWebDav() else loadS3()

    fun activeType(): String = prefs.getString("type", TYPE_S3) ?: TYPE_S3

    fun loadS3(): S3Config? {
        val bucket = prefs.getString("bucket", null) ?: return null
        val access = decrypt(prefs.getString("access", null)) ?: return null
        val secret = decrypt(prefs.getString("secret", null)) ?: return null
        return S3Config(
            endpoint = prefs.getString("endpoint", "").orEmpty(),
            region = prefs.getString("region", "").orEmpty(),
            bucket = bucket,
            rootPrefix = prefs.getString("root", "").orEmpty(),
            accessKey = access,
            secretKey = secret,
            virtualHost = prefs.getBoolean("virtualHost", false),
            personalCert = loadCert("s3"),
        )
    }

    fun loadWebDav(): WebDavConfig? {
        val url = prefs.getString("davUrl", null) ?: return null
        return WebDavConfig(
            url = url,
            user = prefs.getString("davUser", "").orEmpty(),
            password = decrypt(prefs.getString("davPass", null)) ?: return null,
            rootPrefix = prefs.getString("davRoot", "").orEmpty(),
            personalCert = loadCert("dav"),
        )
    }

    /** Switch and certificate of a source; a certificate that cannot be read counts as none. */
    private fun loadCert(p: String): PersonalCert {
        val cert = prefs.getString("${p}Cert", null)?.let { b64 ->
            runCatching { PinnedCert(Base64.decode(b64, Base64.NO_WRAP)) }.getOrNull()
        }
        return PersonalCert(prefs.getBoolean("${p}CertOn", false), cert, prefs.getString("${p}CertHost", "").orEmpty())
    }

    /**
     * Writes the switch; the certificate only if the switch is on and it belongs to the address of
     * the source. Otherwise it is deleted: switched off, removed, or the address has changed.
     */
    private fun putCert(e: android.content.SharedPreferences.Editor, p: String, c: SourceConfig) {
        val pc = c.personalCert
        val cert = if (pc.enabled) pc.certFor(c.certHosts) else null
        e.putBoolean("${p}CertOn", pc.enabled)
        if (cert != null) {
            e.putString("${p}Cert", Base64.encodeToString(cert.der, Base64.NO_WRAP)).putString("${p}CertHost", pc.host)
        } else {
            e.remove("${p}Cert").remove("${p}CertHost")
        }
    }

    /** Saves the configuration and makes it the one in use; the other one stays saved. */
    fun save(c: SourceConfig) {
        when (c) {
            is S3Config -> saveS3(c)
            is WebDavConfig -> saveWebDav(c)
            else -> throw IllegalArgumentException("Unknown source")
        }
    }

    private fun saveWebDav(c: WebDavConfig) {
        prefs.edit()
            .putString("type", TYPE_WEBDAV)
            .putString("davUrl", c.url.trim())
            .putString("davUser", c.user.trim())
            .putString("davPass", encrypt(c.password))
            .putString("davRoot", c.rootPrefix.trim())
            .also { putCert(it, "dav", c) }
            .apply()
    }

    private fun saveS3(c: S3Config) {
        prefs.edit()
            .putString("type", TYPE_S3)
            .putString("endpoint", c.endpoint.trim())
            .putString("region", c.region.trim())
            .putString("bucket", c.bucket.trim())
            .putString("root", c.rootPrefix.trim())
            .putString("access", encrypt(c.accessKey.trim()))
            .putString("secret", encrypt(c.secretKey.trim()))
            .putBoolean("virtualHost", c.virtualHost)
            .also { putCert(it, "s3", c) }
            .apply()
    }

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return gen.generateKey()
    }

    private fun encrypt(plain: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val out = cipher.iv + cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(out, Base64.NO_WRAP)
    }

    private fun decrypt(stored: String?): String? {
        if (stored == null) return null
        return try {
            val data = Base64.decode(stored, Base64.NO_WRAP)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, data, 0, IV_LENGTH))
            String(cipher.doFinal(data, IV_LENGTH, data.size - IV_LENGTH), Charsets.UTF_8)
        } catch (e: Exception) {
            null // Keystore key lost (for example after a restore): the credentials must be entered again
        }
    }

    companion object {
        const val TYPE_S3 = "s3"
        const val TYPE_WEBDAV = "webdav"
        private const val ALIAS = "xena-credenziali"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val IV_LENGTH = 12
    }
}
