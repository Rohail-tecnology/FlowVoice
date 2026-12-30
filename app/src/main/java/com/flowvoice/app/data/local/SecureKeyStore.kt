package com.flowvoice.app.data.local

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.flowvoice.app.BuildConfig
import com.flowvoice.app.domain.model.DictationSettings
import dagger.hilt.android.qualifiers.ApplicationContext
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Stores the user's Groq API key encrypted with hardware-backed AES-256-GCM via Android Keystore,
 * alongside non-sensitive dictation preferences in private SharedPreferences.
 * In debug builds only, falls back to GROQ_API_KEY from local.properties if no key is saved yet.
 */
@Singleton
class SecureKeyStore @Inject constructor(
    @ApplicationContext context: Context
) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun hasApiKey(): Boolean = !getApiKey().isNullOrBlank()

    fun saveApiKey(rawKey: String) {
        val cleaned = rawKey.trim()
        if (cleaned.isEmpty()) {
            clearApiKey()
            return
        }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateSecretKey())
        val encrypted = cipher.doFinal(cleaned.toByteArray(Charsets.UTF_8))
        val ivEncoded = Base64.encodeToString(cipher.iv, Base64.NO_WRAP)
        val dataEncoded = Base64.encodeToString(encrypted, Base64.NO_WRAP)
        prefs.edit()
            .putString(KEY_API_KEY_IV, ivEncoded)
            .putString(KEY_API_KEY_DATA, dataEncoded)
            .apply()
    }

    fun getApiKey(): String? {
        val ivEncoded = prefs.getString(KEY_API_KEY_IV, null)
        val dataEncoded = prefs.getString(KEY_API_KEY_DATA, null)
        if (ivEncoded != null && dataEncoded != null) {
            val decrypted = runCatching {
                val cipher = Cipher.getInstance(TRANSFORMATION)
                val iv = Base64.decode(ivEncoded, Base64.NO_WRAP)
                val encrypted = Base64.decode(dataEncoded, Base64.NO_WRAP)
                cipher.init(Cipher.DECRYPT_MODE, getOrCreateSecretKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
                String(cipher.doFinal(encrypted), Charsets.UTF_8)
            }.getOrElse {
                clearApiKey()
                null
            }
            if (!decrypted.isNullOrBlank()) return decrypted
        }
        return BuildConfig.DEFAULT_GROQ_API_KEY.takeIf { it.isNotBlank() }
    }

    fun clearApiKey() {
        prefs.edit()
            .remove(KEY_API_KEY_IV)
            .remove(KEY_API_KEY_DATA)
            .apply()
    }

    fun loadSettings(): DictationSettings = DictationSettings(
        languageCode = prefs.getString(KEY_LANGUAGE, "").orEmpty(),
        removeFillers = prefs.getBoolean(KEY_REMOVE_FILLERS, true),
        toneMode = com.flowvoice.app.domain.model.ToneMode.fromStorageKey(
            prefs.getString(KEY_TONE_MODE, null)
        ),
        personalDictionary = prefs.getString(KEY_DICTIONARY, "").orEmpty(),
        themeMode = com.flowvoice.app.domain.model.ThemeMode.fromStorageKey(
            prefs.getString(KEY_THEME_MODE, null)
        ),
        bubbleMode = com.flowvoice.app.domain.model.BubbleMode.fromStorageKey(
            prefs.getString(KEY_BUBBLE_MODE, null)
        )
    )

    fun saveSettings(settings: DictationSettings) {
        prefs.edit()
            .putString(KEY_LANGUAGE, settings.languageCode)
            .putBoolean(KEY_REMOVE_FILLERS, settings.removeFillers)
            .putString(KEY_TONE_MODE, settings.toneMode.storageKey)
            .putString(KEY_DICTIONARY, settings.personalDictionary.trim())
            .putString(KEY_THEME_MODE, settings.themeMode.storageKey)
            .putString(KEY_BUBBLE_MODE, settings.bubbleMode.storageKey)
            .apply()
    }

    private fun getOrCreateSecretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry
        if (existing != null) return existing.secretKey

        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(AES_KEY_BITS)
            .build()

        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE).run {
            init(spec)
            generateKey()
        }
    }

    private companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val KEY_ALIAS = "flowvoice_api_key"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val AES_KEY_BITS = 256
        const val GCM_TAG_BITS = 128
        const val PREFS_NAME = "flowvoice_secure_prefs"
        const val KEY_API_KEY_IV = "api_key_iv"
        const val KEY_API_KEY_DATA = "api_key_data"
        const val KEY_LANGUAGE = "language_code"
        const val KEY_REMOVE_FILLERS = "remove_fillers"
        const val KEY_TONE_MODE = "tone_mode"
        const val KEY_DICTIONARY = "personal_dictionary"
        const val KEY_THEME_MODE = "theme_mode"
        const val KEY_BUBBLE_MODE = "bubble_mode"
    }
}
