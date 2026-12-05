/*
 * Xena: lettore musicale Android per S3 e WebDAV.
 * Copyright (C) 2026 Alessandro Ciccarelli. GPL-3.0-or-later: vedi il file LICENSE.
 */
package com.ciccarelli.xena.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.ciccarelli.xena.s3.S3Config
import com.ciccarelli.xena.source.SourceConfig
import com.ciccarelli.xena.webdav.WebDavConfig
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Impostazioni salvate sul telefono: una configurazione S3 e una WebDAV, più la scelta di quella in
 * uso. Access key, secret key e password WebDAV sono cifrate con AES-GCM e una chiave dell'Android
 * Keystore, che non lascia mai il dispositivo; il resto è in chiaro.
 * Scritto qui invece di usare androidx.security:security-crypto, che Google ha deprecato.
 */
class ConfigStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("xena", Context.MODE_PRIVATE)

    /** La sorgente in uso, o null se non è ancora configurata. Senza «type» (versioni ≤ 0.2) è S3. */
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
        )
    }

    fun loadWebDav(): WebDavConfig? {
        val url = prefs.getString("davUrl", null) ?: return null
        return WebDavConfig(
            url = url,
            user = prefs.getString("davUser", "").orEmpty(),
            password = decrypt(prefs.getString("davPass", null)) ?: return null,
            rootPrefix = prefs.getString("davRoot", "").orEmpty(),
        )
    }

    /** Salva la configurazione e la rende quella in uso; l'altra resta salvata. */
    fun save(c: SourceConfig) {
        when (c) {
            is S3Config -> saveS3(c)
            is WebDavConfig -> saveWebDav(c)
            else -> throw IllegalArgumentException("Sorgente sconosciuta.")
        }
    }

    private fun saveWebDav(c: WebDavConfig) {
        prefs.edit()
            .putString("type", TYPE_WEBDAV)
            .putString("davUrl", c.url.trim())
            .putString("davUser", c.user.trim())
            .putString("davPass", encrypt(c.password))
            .putString("davRoot", c.rootPrefix.trim())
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
            null // chiave del Keystore persa (per esempio dopo un ripristino): vanno reinserite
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
