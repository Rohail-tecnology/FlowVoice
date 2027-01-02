package com.flowvoice.app.data.local

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.util.Base64
import com.flowvoice.app.domain.model.BubbleMode
import com.flowvoice.app.domain.model.DictationSettings
import com.flowvoice.app.domain.model.PolishModel
import com.flowvoice.app.domain.model.SttModel
import com.flowvoice.app.domain.model.ThemeMode
import com.flowvoice.app.domain.model.ToneMode
import dagger.hilt.android.qualifiers.ApplicationContext
import java.security.InvalidKeyException
import java.security.KeyStore
import java.security.UnrecoverableKeyException
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Hardware-backed Android Keystore AES-256-GCM storage for the user's Groq API key,
 * plus preferences for tones, snippets, custom prompt, model selection, and smart bubble mode.
 */
@Singleton
class SecureKeyStore @Inject constructor(
    @ApplicationContext context: Context
) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val keyLock = Any()
    private var keyCacheLoaded = false
    private var cachedApiKey: String? = null

    fun hasApiKey(): Boolean = !getApiKey().isNullOrBlank()

    fun saveApiKey(rawKey: String): Result<Unit> = synchronized(keyLock) {
        val cleaned = rawKey.trim()
        if (cleaned.isEmpty()) {
            clearApiKey()
            return@synchronized Result.success(Unit)
        }
        runCatching {
            val cipher = encryptWithRetry(cleaned)
            val encrypted = cipher.doFinal(cleaned.toByteArray(Charsets.UTF_8))
            val saved = prefs.edit()
                .putString(KEY_API_KEY_IV, Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
                .putString(KEY_API_KEY_DATA, Base64.encodeToString(encrypted, Base64.NO_WRAP))
                .commit()
            check(saved) { "Could not persist encrypted API key." }
            cachedApiKey = cleaned
            keyCacheLoaded = true
        }.recoverCatching {
            throw IllegalStateException("Could not encrypt API key on this device. Please try again.")
        }
    }

    private fun encryptWithRetry(cleaned: String): Cipher {
        return try {
            Cipher.getInstance(TRANSFORMATION).apply {
                init(Cipher.ENCRYPT_MODE, getOrCreateSecretKey())
            }
        } catch (e: Exception) {
            if (!isPermanentKeyFailure(e)) throw e
            deleteKeyAlias()
            Cipher.getInstance(TRANSFORMATION).apply {
                init(Cipher.ENCRYPT_MODE, getOrCreateSecretKey())
            }
        }
    }

    fun getApiKey(): String? = synchronized(keyLock) {
        if (keyCacheLoaded) return@synchronized cachedApiKey

        val ivEncoded = prefs.getString(KEY_API_KEY_IV, null)
        val dataEncoded = prefs.getString(KEY_API_KEY_DATA, null)
        if (ivEncoded == null || dataEncoded == null) {
            cachedApiKey = null
            keyCacheLoaded = true
            return@synchronized null
        }

        return@synchronized try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            val iv = Base64.decode(ivEncoded, Base64.NO_WRAP)
            val encrypted = Base64.decode(dataEncoded, Base64.NO_WRAP)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateSecretKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
            val decrypted = String(cipher.doFinal(encrypted), Charsets.UTF_8).takeIf { it.isNotBlank() }
            cachedApiKey = decrypted
            keyCacheLoaded = true
            decrypted
        } catch (e: Exception) {
            // Only clear stored key on permanent Keystore invalidation or corrupted ciphertext —
            // never wipe the user's key on a transient post-boot ProviderException.
            if (isPermanentKeyFailure(e) || e is IllegalArgumentException) {
                deleteKeyAlias()
                clearApiKey()
            }
            null
        }
    }

    fun clearApiKey() = synchronized(keyLock) {
        cachedApiKey = null
        keyCacheLoaded = true
        prefs.edit().remove(KEY_API_KEY_IV).remove(KEY_API_KEY_DATA).apply()
    }

    fun loadSettings(): DictationSettings = DictationSettings(
        languageCode = prefs.getString(KEY_LANGUAGE, "").orEmpty(),
        removeFillers = prefs.getBoolean(KEY_REMOVE_FILLERS, true),
        toneMode = ToneMode.fromStorageKey(prefs.getString(KEY_TONE_MODE, null)),
        customPrompt = prefs.getString(KEY_CUSTOM_PROMPT, "").orEmpty(),
        personalDictionary = prefs.getString(KEY_DICTIONARY, "").orEmpty(),
        snippetsText = prefs.getString(KEY_SNIPPETS, "").orEmpty(),
        themeMode = ThemeMode.fromStorageKey(prefs.getString(KEY_THEME_MODE, null)),
        bubbleMode = BubbleMode.fromStorageKey(prefs.getString(KEY_BUBBLE_MODE, null)),
        sttModel = SttModel.fromId(prefs.getString(KEY_STT_MODEL, null)),
        polishModel = PolishModel.fromId(prefs.getString(KEY_POLISH_MODEL, null)),
        adaptiveAccuracyFallback = prefs.getBoolean(KEY_ADAPTIVE_FALLBACK, true),
        smartPerAppTone = prefs.getBoolean(KEY_SMART_PER_APP, true),
        commandModeEnabled = prefs.getBoolean(KEY_COMMAND_MODE, false),
        soundCuesEnabled = prefs.getBoolean(KEY_SOUND_CUES, false),
        localAudioReplayEnabled = prefs.getBoolean(KEY_LOCAL_AUDIO_REPLAY, false),
        advancedLearningEnabled = prefs.getBoolean(KEY_ADVANCED_LEARNING, true),
        learnedCorrections = prefs.getString(KEY_LEARNED_CORRECTIONS, "").orEmpty()
    )

    fun saveSettings(settings: DictationSettings) {
        prefs.edit()
            .putString(KEY_LANGUAGE, settings.languageCode)
            .putBoolean(KEY_REMOVE_FILLERS, settings.removeFillers)
            .putString(KEY_TONE_MODE, settings.toneMode.storageKey)
            .putString(KEY_CUSTOM_PROMPT, settings.customPrompt.trim())
            .putString(KEY_DICTIONARY, settings.personalDictionary.trim())
            .putString(KEY_SNIPPETS, settings.snippetsText.trim())
            .putString(KEY_THEME_MODE, settings.themeMode.storageKey)
            .putString(KEY_BUBBLE_MODE, settings.bubbleMode.storageKey)
            .putString(KEY_STT_MODEL, settings.sttModel.modelId)
            .putString(KEY_POLISH_MODEL, settings.polishModel.modelId)
            .putBoolean(KEY_ADAPTIVE_FALLBACK, settings.adaptiveAccuracyFallback)
            .putBoolean(KEY_SMART_PER_APP, settings.smartPerAppTone)
            .putBoolean(KEY_COMMAND_MODE, settings.commandModeEnabled)
            .putBoolean(KEY_SOUND_CUES, settings.soundCuesEnabled)
            .putBoolean(KEY_LOCAL_AUDIO_REPLAY, settings.localAudioReplayEnabled)
            .putBoolean(KEY_ADVANCED_LEARNING, settings.advancedLearningEnabled)
            .putString(KEY_LEARNED_CORRECTIONS, settings.learnedCorrections.trim())
            .apply()
    }

    fun hasCompletedOnboarding(): Boolean = prefs.getBoolean(KEY_ONBOARDING_DONE, false)

    fun setOnboardingCompleted(done: Boolean) {
        prefs.edit().putBoolean(KEY_ONBOARDING_DONE, done).apply()
    }

    fun hasInsertedOutsideApp(): Boolean = prefs.getBoolean(KEY_INSERTED_OUTSIDE_APP, false)

    fun markInsertedOutsideApp() {
        if (!prefs.getBoolean(KEY_INSERTED_OUTSIDE_APP, false)) {
            prefs.edit().putBoolean(KEY_INSERTED_OUTSIDE_APP, true).apply()
        }
    }

    private fun isPermanentKeyFailure(error: Throwable): Boolean =
        error is KeyPermanentlyInvalidatedException ||
            error is InvalidKeyException ||
            error is UnrecoverableKeyException ||
            error is AEADBadTagException

    private fun deleteKeyAlias() {
        runCatching {
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            if (keyStore.containsAlias(KEY_ALIAS)) {
                keyStore.deleteEntry(KEY_ALIAS)
            }
        }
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
        const val KEY_CUSTOM_PROMPT = "custom_prompt"
        const val KEY_DICTIONARY = "personal_dictionary"
        const val KEY_SNIPPETS = "snippets_text"
        const val KEY_THEME_MODE = "theme_mode"
        const val KEY_BUBBLE_MODE = "bubble_mode"
        const val KEY_STT_MODEL = "stt_model"
        const val KEY_POLISH_MODEL = "polish_model"
        const val KEY_ADAPTIVE_FALLBACK = "adaptive_accuracy_fallback"
        const val KEY_SMART_PER_APP = "smart_per_app_tone"
        const val KEY_COMMAND_MODE = "command_mode"
        const val KEY_SOUND_CUES = "sound_cues_enabled"
        const val KEY_LOCAL_AUDIO_REPLAY = "local_audio_replay_enabled"
        const val KEY_ADVANCED_LEARNING = "advanced_learning_enabled"
        const val KEY_LEARNED_CORRECTIONS = "learned_corrections_text"
        const val KEY_ONBOARDING_DONE = "onboarding_completed"
        const val KEY_INSERTED_OUTSIDE_APP = "inserted_outside_app"
    }
}
