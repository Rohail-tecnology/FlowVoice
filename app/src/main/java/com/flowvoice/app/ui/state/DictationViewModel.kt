package com.flowvoice.app.ui.state

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.flowvoice.app.data.audio.LocalAudioVault
import com.flowvoice.app.data.audio.VoiceRecorder
import com.flowvoice.app.data.local.SecureKeyStore
import com.flowvoice.app.data.remote.GroqSttClient
import com.flowvoice.app.domain.model.BubbleMode
import com.flowvoice.app.domain.model.DictationSettings
import com.flowvoice.app.domain.model.PolishModel
import com.flowvoice.app.domain.model.SttModel
import com.flowvoice.app.domain.model.ThemeMode
import com.flowvoice.app.domain.model.ToneMode
import com.flowvoice.app.domain.model.Transcript
import com.flowvoice.app.domain.repository.TranscriptionRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject

data class DictationUiState(
    val isRecording: Boolean = false,
    val recordingSeconds: Int = 0,
    val isTranscribing: Boolean = false,
    val isTestingKey: Boolean = false,
    val keyTestOk: Boolean? = null,
    val keyTestMessage: String? = null,
    val latestTranscript: Transcript? = null,
    val history: List<Transcript> = emptyList(),
    val hasApiKey: Boolean = false,
    val hasPendingRetry: Boolean = false,
    val hasCompletedOnboarding: Boolean = true,
    val settings: DictationSettings = DictationSettings(),
    val errorMessage: String? = null
)

@HiltViewModel
class DictationViewModel @Inject constructor(
    private val voiceRecorder: VoiceRecorder,
    private val localAudioVault: LocalAudioVault,
    private val repository: TranscriptionRepository,
    private val groqSttClient: GroqSttClient,
    private val secureKeyStore: SecureKeyStore
) : ViewModel() {

    private val _uiState = MutableStateFlow(
        DictationUiState(
            hasApiKey = false,
            hasCompletedOnboarding = secureKeyStore.hasCompletedOnboarding(),
            settings = secureKeyStore.loadSettings()
        )
    )
    val uiState: StateFlow<DictationUiState> = _uiState.asStateFlow()
    val amplitude: StateFlow<Float> = voiceRecorder.amplitude

    private var timerJob: Job? = null
    private var limitJob: Job? = null
    private val isStarting = AtomicBoolean(false)
    @Volatile private var pendingRetryFile: File? = null
    @Volatile private var activeSessionId: Long? = null

    init {
        viewModelScope.launch(Dispatchers.IO) {
            voiceRecorder.pruneStaleFiles()
            localAudioVault.prune()
            val hasKey = secureKeyStore.hasApiKey()
            _uiState.update { state ->
                val onboardingDone = state.hasCompletedOnboarding ||
                    (hasKey && state.history.isNotEmpty())
                if (onboardingDone && !state.hasCompletedOnboarding) {
                    secureKeyStore.setOnboardingCompleted(true)
                }
                state.copy(hasApiKey = hasKey, hasCompletedOnboarding = onboardingDone)
            }
        }
        viewModelScope.launch {
            repository.observeHistory().collect { items ->
                _uiState.update { state ->
                    // Never ambush upgrading users who already have a working Groq key + history.
                    val onboardingDone = state.hasCompletedOnboarding ||
                        (state.hasApiKey && items.isNotEmpty())
                    if (onboardingDone && !state.hasCompletedOnboarding) {
                        secureKeyStore.setOnboardingCompleted(true)
                    }
                    val refreshedLatest = state.latestTranscript?.let { current ->
                        items.firstOrNull { it.id == current.id }
                    } ?: items.firstOrNull()
                    state.copy(
                        history = items,
                        latestTranscript = refreshedLatest,
                        hasCompletedOnboarding = onboardingDone
                    )
                }
            }
        }
    }

    fun toggleRecording() {
        val state = _uiState.value
        if (state.isTranscribing || isStarting.get()) return
        if (state.isRecording) {
            stopAndTranscribe()
        } else {
            startRecording()
        }
    }

    fun cancelRecording() {
        stopTimer()
        val sessionId = activeSessionId
        activeSessionId = null
        if (sessionId != null) {
            voiceRecorder.cancel(sessionId)
        }
        _uiState.update {
            it.copy(isRecording = false, recordingSeconds = 0, errorMessage = null)
        }
    }

    fun retryPendingTranscription() {
        val file = pendingRetryFile ?: return
        if (!file.exists()) {
            discardPendingRetry()
            return
        }
        uploadAudioFile(file)
    }

    fun discardPendingRetry() {
        pendingRetryFile?.delete()
        pendingRetryFile = null
        _uiState.update { it.copy(hasPendingRetry = false, errorMessage = null) }
    }

    private fun startRecording() {
        if (!isStarting.compareAndSet(false, true)) return
        viewModelScope.launch(Dispatchers.IO) {
            try {
                if (!secureKeyStore.hasApiKey()) {
                    _uiState.update { it.copy(hasApiKey = false, errorMessage = "Add your Groq API key in Studio before recording.") }
                    return@launch
                }
                voiceRecorder.start()
                    .onSuccess { sessionId ->
                        activeSessionId = sessionId
                        discardPendingRetry()
                        _uiState.update {
                            it.copy(isRecording = true, recordingSeconds = 0, errorMessage = null)
                        }
                        startTimerAndLimitWatcher()
                    }
                    .onFailure { error ->
                        _uiState.update {
                            it.copy(errorMessage = error.message ?: "Could not start recording.")
                        }
                    }
            } finally {
                isStarting.set(false)
            }
        }
    }

    private fun stopAndTranscribe() {
        stopTimer()
        val sessionId = activeSessionId
        activeSessionId = null
        _uiState.update { it.copy(isRecording = false, recordingSeconds = 0, isTranscribing = true, errorMessage = null) }

        viewModelScope.launch {
            val audioFile = voiceRecorder.stop(sessionId)
                .getOrElse { error ->
                    _uiState.update {
                        it.copy(
                            isTranscribing = false,
                            errorMessage = error.message ?: "Recording failed."
                        )
                    }
                    return@launch
                }
            uploadAudioFile(audioFile)
        }
    }

    private fun uploadAudioFile(audioFile: File) {
        pendingRetryFile = audioFile
        _uiState.update {
            it.copy(
                isRecording = false,
                recordingSeconds = 0,
                isTranscribing = true,
                hasPendingRetry = false,
                errorMessage = null
            )
        }

        val currentSettings = _uiState.value.settings
        viewModelScope.launch {
            repository.transcribeAndSave(
                audioFile = audioFile,
                settings = currentSettings,
                retainOnFailure = true
            )
                .onSuccess { transcript ->
                    pendingRetryFile = null
                    _uiState.update {
                        it.copy(
                            isTranscribing = false,
                            hasPendingRetry = false,
                            latestTranscript = transcript
                        )
                    }
                }
                .onFailure { error ->
                    val retryAvailable = audioFile.exists()
                    _uiState.update {
                        it.copy(
                            isTranscribing = false,
                            hasPendingRetry = retryAvailable,
                            errorMessage = error.message ?: "Transcription failed. Tap Retry to try again."
                        )
                    }
                }
        }
    }

    fun testApiKey(candidate: String) {
        _uiState.update { it.copy(isTestingKey = true, keyTestOk = null, keyTestMessage = null) }
        viewModelScope.launch(Dispatchers.IO) {
            val keyToTest = candidate.trim().ifEmpty { secureKeyStore.getApiKey().orEmpty() }
            if (keyToTest.isEmpty()) {
                _uiState.update { it.copy(isTestingKey = false, keyTestOk = false, keyTestMessage = "Enter a key first.") }
                return@launch
            }
            groqSttClient.verifyApiKey(keyToTest)
                .onSuccess {
                    _uiState.update {
                        it.copy(isTestingKey = false, keyTestOk = true, keyTestMessage = "Connected to Groq successfully.")
                    }
                }
                .onFailure { error ->
                    _uiState.update {
                        it.copy(isTestingKey = false, keyTestOk = false, keyTestMessage = error.message ?: "Key check failed.")
                    }
                }
        }
    }

    fun verifyAndSaveApiKey(rawKey: String, onDone: (Boolean, String) -> Unit) {
        val cleaned = rawKey.trim()
        if (cleaned.isEmpty()) {
            val msg = "Please enter a valid Groq API key."
            _uiState.update { it.copy(isTestingKey = false, keyTestOk = false, keyTestMessage = msg, errorMessage = null) }
            onDone(false, msg)
            return
        }
        _uiState.update { it.copy(isTestingKey = true, keyTestOk = null, keyTestMessage = null, errorMessage = null) }
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                groqSttClient.verifyApiKey(cleaned).mapCatching {
                    secureKeyStore.saveApiKey(cleaned).getOrThrow()
                }
            }
            result
                .onSuccess {
                    val msg = "Connected to Groq & key encrypted."
                    _uiState.update {
                        it.copy(
                            hasApiKey = true,
                            isTestingKey = false,
                            keyTestOk = true,
                            keyTestMessage = msg,
                            errorMessage = null
                        )
                    }
                    onDone(true, msg)
                }
                .onFailure { error ->
                    val msg = error.message ?: "Could not verify API key."
                    _uiState.update {
                        it.copy(
                            isTestingKey = false,
                            keyTestOk = false,
                            keyTestMessage = msg,
                            errorMessage = null
                        )
                    }
                    onDone(false, msg)
                }
        }
    }

    fun saveApiKey(rawKey: String, onDone: (Boolean, String) -> Unit) {
        val cleaned = rawKey.trim()
        if (cleaned.isEmpty()) {
            val msg = "Please enter a valid Groq API key."
            _uiState.update { it.copy(errorMessage = msg) }
            onDone(false, msg)
            return
        }
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) { secureKeyStore.saveApiKey(cleaned) }
            result
                .onSuccess {
                    _uiState.update {
                        it.copy(hasApiKey = true, errorMessage = null, keyTestOk = null, keyTestMessage = null)
                    }
                    onDone(true, "API key encrypted and saved.")
                }
                .onFailure { error ->
                    val msg = error.message ?: "Could not save API key."
                    _uiState.update { it.copy(errorMessage = msg) }
                    onDone(false, msg)
                }
        }
    }

    fun clearApiKey() {
        viewModelScope.launch(Dispatchers.IO) {
            secureKeyStore.clearApiKey()
            _uiState.update {
                it.copy(hasApiKey = false, keyTestOk = null, keyTestMessage = null)
            }
        }
    }

    fun repolishTranscript(transcript: Transcript, toneMode: ToneMode, onDone: (String) -> Unit) {
        viewModelScope.launch {
            repository.repolishTranscript(transcript, toneMode, _uiState.value.settings)
                .onSuccess { onDone("Re-polished to ${toneMode.label}.") }
                .onFailure { err -> onDone(err.message ?: "Could not re-polish note.") }
        }
    }

    fun updateTranscriptText(
        id: Long,
        newText: String,
        toneLabel: String,
        originalText: String? = null,
        onLearned: ((String) -> Unit)? = null
    ) {
        if (newText.isBlank()) return
        val current = _uiState.value.settings
        if (current.advancedLearningEnabled && !originalText.isNullOrBlank()) {
            val correction = com.flowvoice.app.domain.model.CorrectionLearner.extractCorrection(
                original = originalText,
                edited = newText,
                existingRules = current.learnedCorrectionRules()
            )
            if (correction != null) {
                val merged = current.mergingCorrections(listOf(correction))
                updateSettings { it.copy(learnedCorrections = merged) }
                onLearned?.invoke("${correction.trigger} → ${correction.replacement}")
            }
        }
        viewModelScope.launch {
            repository.updateTranscriptText(id, newText, toneLabel)
        }
    }

    fun updateLanguage(languageCode: String) = updateSettings { it.copy(languageCode = it.togglingLanguage(languageCode)) }
    fun updateRemoveFillers(removeFillers: Boolean) = updateSettings { it.copy(removeFillers = removeFillers) }
    fun updateToneMode(toneMode: ToneMode) = updateSettings { it.copy(toneMode = toneMode) }
    fun updateCustomPrompt(prompt: String) = updateSettings { it.copy(customPrompt = prompt.trim()) }
    fun updatePersonalDictionary(terms: String) = updateSettings { it.copy(personalDictionary = terms.trim()) }
    fun updateSnippets(snippets: String) = updateSettings { it.copy(snippetsText = snippets.trim()) }
    fun updateThemeMode(themeMode: ThemeMode) = updateSettings { it.copy(themeMode = themeMode) }
    fun updateBubbleMode(bubbleMode: BubbleMode) = updateSettings { it.copy(bubbleMode = bubbleMode) }
    fun updateSttModel(sttModel: SttModel) = updateSettings { it.copy(sttModel = sttModel) }
    fun updatePolishModel(polishModel: PolishModel) = updateSettings { it.copy(polishModel = polishModel) }
    fun updateAdaptiveAccuracyFallback(enabled: Boolean) = updateSettings { it.copy(adaptiveAccuracyFallback = enabled) }
    fun updateSmartPerAppTone(enabled: Boolean) = updateSettings { it.copy(smartPerAppTone = enabled) }
    fun updateCommandMode(enabled: Boolean) = updateSettings { it.copy(commandModeEnabled = enabled) }
    fun updateSoundCues(enabled: Boolean) = updateSettings { it.copy(soundCuesEnabled = enabled) }
    fun updateAdvancedLearning(enabled: Boolean) = updateSettings { it.copy(advancedLearningEnabled = enabled) }
    fun clearLearnedCorrections() = updateSettings { it.copy(learnedCorrections = "") }
    private val transcribingPendingIds = java.util.Collections.synchronizedSet(mutableSetOf<Long>())

    fun reloadSettings() {
        val latest = secureKeyStore.loadSettings()
        _uiState.update { state ->
            if (state.settings == latest) state else state.copy(settings = latest)
        }
    }

    fun cycleQuickLanguage() = updateSettings { it.copy(languageCode = it.nextQuickLanguageCode()) }
    fun savePendingRetryOffline(onDone: (String) -> Unit) {
        val file = pendingRetryFile ?: return
        if (!file.exists()) {
            pendingRetryFile = null
            _uiState.update { it.copy(hasPendingRetry = false) }
            onDone("No audio clip available.")
            return
        }
        val settings = _uiState.value.settings
        pendingRetryFile = null
        _uiState.update { it.copy(hasPendingRetry = false, errorMessage = null) }
        viewModelScope.launch {
            repository.savePendingOfflineClip(file, settings)
                .onSuccess { onDone("Saved offline in Journal.") }
                .onFailure { onDone("Could not save offline clip.") }
        }
    }
    fun transcribePending(transcript: Transcript, onDone: (String) -> Unit) {
        if (!transcribingPendingIds.add(transcript.id)) {
            onDone("Already transcribing this clip…")
            return
        }
        val settings = _uiState.value.settings
        viewModelScope.launch {
            try {
                repository.transcribePendingTranscript(transcript, settings)
                    .onSuccess { onDone("Transcribed & saved.") }
                    .onFailure { err -> onDone(err.message ?: "Still offline — clip kept safe.") }
            } finally {
                transcribingPendingIds.remove(transcript.id)
            }
        }
    }
    fun importVocabularyBackup(rawBackup: String, onDone: (String) -> Unit) {
        val before = _uiState.value.settings
        val after = before.mergingVocabularyBackup(rawBackup)
        val addedDict = (after.personalDictionaryList().size - before.personalDictionaryList().size).coerceAtLeast(0)
        val addedLearned = (after.learnedCorrectionRules().size - before.learnedCorrectionRules().size).coerceAtLeast(0)
        val addedSnippets = (after.snippetRules().size - before.snippetRules().size).coerceAtLeast(0)
        if (after == before) {
            onDone("No new entries found in backup.")
            return
        }
        updateSettings { after }
        onDone("Imported +$addedDict terms, +$addedLearned fixes, +$addedSnippets snippets.")
    }
    fun updateLocalAudioReplay(enabled: Boolean) {
        updateSettings { it.copy(localAudioReplayEnabled = enabled) }
        if (!enabled) {
            viewModelScope.launch(Dispatchers.IO) { localAudioVault.clearReplayClipsOnly() }
        }
    }

    fun addDictionaryTerm(term: String) {
        val clean = term.trim()
        if (clean.isEmpty()) return
        val existing = _uiState.value.settings.personalDictionaryList()
        if (existing.any { it.equals(clean, ignoreCase = true) }) return
        val merged = (existing + clean).joinToString(", ")
        updateSettings { it.copy(personalDictionary = merged) }
    }

    fun applyOnboardingPreset(languageCode: String, toneMode: ToneMode) {
        updateSettings { it.copy(languageCode = languageCode, toneMode = toneMode) }
    }

    fun completeOnboarding() {
        secureKeyStore.setOnboardingCompleted(true)
        _uiState.update { it.copy(hasCompletedOnboarding = true) }
    }

    fun replayOnboarding() {
        secureKeyStore.setOnboardingCompleted(false)
        _uiState.update { it.copy(hasCompletedOnboarding = false) }
    }

    private fun updateSettings(transform: (DictationSettings) -> DictationSettings) {
        val updated = transform(_uiState.value.settings)
        secureKeyStore.saveSettings(updated)
        _uiState.update { it.copy(settings = updated) }
    }

    fun deleteTranscript(id: Long) {
        viewModelScope.launch {
            repository.deleteTranscript(id)
            _uiState.update { state ->
                if (state.latestTranscript?.id == id) state.copy(latestTranscript = null) else state
            }
        }
    }

    fun deleteHistoryOlderThanDays(days: Int, onDone: (Int) -> Unit) {
        val cutoff = System.currentTimeMillis() - days * 24L * 60L * 60L * 1000L
        viewModelScope.launch {
            val count = repository.deleteOlderThan(cutoff)
            _uiState.update { state ->
                val latest = state.latestTranscript
                if (latest != null && latest.createdAtMillis < cutoff) state.copy(latestTranscript = null) else state
            }
            onDone(count)
        }
    }

    fun clearHistory() {
        viewModelScope.launch {
            repository.clearHistory()
            _uiState.update { it.copy(latestTranscript = null) }
        }
    }

    fun dismissError() {
        _uiState.update { it.copy(errorMessage = null) }
    }

    private fun startTimerAndLimitWatcher() {
        timerJob?.cancel()
        limitJob?.cancel()
        timerJob = viewModelScope.launch {
            while (true) {
                delay(1_000L)
                _uiState.update { it.copy(recordingSeconds = it.recordingSeconds + 1) }
            }
        }
        limitJob = viewModelScope.launch {
            voiceRecorder.reachedLimit.collect { hitLimit ->
                if (hitLimit && _uiState.value.isRecording && activeSessionId != null) {
                    stopAndTranscribe()
                }
            }
        }
    }

    private fun stopTimer() {
        timerJob?.cancel()
        timerJob = null
        limitJob?.cancel()
        limitJob = null
    }

    override fun onCleared() {
        stopTimer()
        activeSessionId?.let { voiceRecorder.cancel(it) }
        activeSessionId = null
        if (!_uiState.value.isTranscribing) {
            pendingRetryFile?.delete()
        }
        super.onCleared()
    }
}
