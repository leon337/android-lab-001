package br.com.laboratorio.android.proactive

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class ProactiveConfigStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun load(): ProactiveConfig {
        val deviceId = prefs.getString(KEY_DEVICE_ID, null)
            ?.takeIf { it.isNotBlank() }
            ?: UUID.randomUUID().toString().also {
                prefs.edit().putString(KEY_DEVICE_ID, it).apply()
            }

        return ProactiveConfig(
            baseUrl = prefs.getString(KEY_BASE_URL, ProactiveConfig.DEFAULT_BACKEND_URL)
                ?.trim()
                ?.ifBlank { ProactiveConfig.DEFAULT_BACKEND_URL }
                ?: ProactiveConfig.DEFAULT_BACKEND_URL,
            pairingCode = decrypt(prefs.getString(KEY_PAIRING_ENC, null)).orEmpty(),
            deviceId = deviceId,
            deviceToken = decrypt(prefs.getString(KEY_TOKEN_ENC, null)).orEmpty(),
            enabled = prefs.getBoolean(KEY_ENABLED, false),
        )
    }

    fun save(config: ProactiveConfig) {
        val normalizedUrl = config.baseUrl.trim().trimEnd('/')
            .ifBlank { ProactiveConfig.DEFAULT_BACKEND_URL }
        val deviceId = config.deviceId.ifBlank { UUID.randomUUID().toString() }

        prefs.edit()
            .putString(KEY_BASE_URL, normalizedUrl)
            .putString(KEY_DEVICE_ID, deviceId)
            .putString(KEY_PAIRING_ENC, encrypt(config.pairingCode.trim()))
            .putString(KEY_TOKEN_ENC, encrypt(config.deviceToken.trim()))
            .putBoolean(KEY_ENABLED, config.enabled)
            .apply()
    }

    fun hasNotified(eventId: String): Boolean {
        val existing = prefs.getStringSet(KEY_NOTIFIED_IDS, emptySet()).orEmpty()
        return eventId in existing
    }

    fun markNotified(eventId: String) {
        val updated = prefs.getStringSet(KEY_NOTIFIED_IDS, emptySet()).orEmpty().toMutableSet()
        updated.add(eventId)
        val trimmed = if (updated.size > 60) updated.toList().takeLast(60).toSet() else updated
        prefs.edit().putStringSet(KEY_NOTIFIED_IDS, trimmed).apply()
    }

    private fun getOrCreateSecretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    private fun encrypt(plain: String): String {
        if (plain.isBlank()) return ""
        return runCatching {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateSecretKey())
            val iv = cipher.iv
            val encrypted = cipher.doFinal(plain.toByteArray(StandardCharsets.UTF_8))
            val combined = ByteArray(iv.size + encrypted.size)
            System.arraycopy(iv, 0, combined, 0, iv.size)
            System.arraycopy(encrypted, 0, combined, iv.size, encrypted.size)
            Base64.encodeToString(combined, Base64.NO_WRAP)
        }.getOrDefault("")
    }

    private fun decrypt(encoded: String?): String? {
        if (encoded.isNullOrBlank()) return null
        return runCatching {
            val combined = Base64.decode(encoded, Base64.NO_WRAP)
            if (combined.size <= IV_LENGTH) return null
            val iv = combined.copyOfRange(0, IV_LENGTH)
            val ciphertext = combined.copyOfRange(IV_LENGTH, combined.size)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateSecretKey(), GCMParameterSpec(128, iv))
            String(cipher.doFinal(ciphertext), StandardCharsets.UTF_8)
        }.getOrNull()
    }

    private companion object {
        const val PREFS_NAME = "proactive_radar_prefs"
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val KEY_ALIAS = "gemini_live_proactive_radar_key"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_LENGTH = 12

        const val KEY_BASE_URL = "base_url"
        const val KEY_DEVICE_ID = "device_id"
        const val KEY_PAIRING_ENC = "pairing_code_enc"
        const val KEY_TOKEN_ENC = "device_token_enc"
        const val KEY_ENABLED = "radar_enabled"
        const val KEY_NOTIFIED_IDS = "notified_event_ids"
    }
}
