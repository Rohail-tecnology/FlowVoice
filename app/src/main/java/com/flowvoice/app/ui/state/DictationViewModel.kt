package com.flowvoice.app.ui.state

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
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
import java.io.File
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
    val settings: DictationSettings = DictationSettings(),
    val errorMessage: String? = null
)

@HiltViewModel
class DictationViewModel @Inject constructor(
    private val voiceRecorder: VoiceRecorder,
    private val repository: TranscriptionRepository,
    private val groqSttClient: GroqSttClient,
    private val secureKeyStore: SecureKeyStore
) : ViewModel() {

    private val _uiState = MutableStateFlow(
        DictationUiState(
            hasApiKey = secureKeyStore.hasApiKey(),
            settings = secureKeyStore.loadSettings()
        )
    )
    val uiState: StateFlow<DictationUiState> = _uiState.asStateFlow()
    val amplitude: StateFlow<Float> = voiceRecorder.amplitude

    private var timerJob: Job? = null
    private var pendingRetryFile: File? = null

    init {
        viewModelScope.launch(Dispatchers.IO) {
            voiceRecorder.pruneStaleFiles()
        }
        viewModelScope.launch {
            repository.observeHistory().collect { items ->
                _uiState.update { state ->
                    val refreshedLatest = state.latestTranscript?.let { current ->
                        items.firstOrNull { it.id == current.id }
                    } ?: items.firstOrNull()
                    state.copy(history = items, latestTranscript = refreshedLatest)
                }
            }
        }
    }

    fun toggleRecording() {
        val state = _uiState.value
        if (state.isTranscribing) return
        if (state.isRecording) {
            stopAndTranscribe()
        } else {
            startRecording()
        }
    }

    fun cancelRecording() {
        stopTimer()
        voiceRecorder.cancel()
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
        if (!secureKeyStore.hasApiKey()) {
            _uiState.update { it.copy(errorMessage = "Add your Groq API key in Studio before recording.") }
            return
        }
        discardPendingRetry()
        voiceRecorder.start()
            .onSuccess {
                _uiState.update {
                    it.copy(isRecording = true, recordingSeconds = 0, errorMessage = null)
                }
                startTimer()
            }
            .onFailure { error ->
                _uiState.update {
                    it.copy(errorMessage = error.message ?: "Could not start recording.")
                }
            }
    }

    private fun stopAndTranscribe() {
        stopTimer()
        val audioFile = voiceRecorder.stop()
            .getOrElse { error ->
                _uiState.update {
                    it.copy(
                        isRecording = false,
                        recordingSeconds = 0,
                        errorMessage = error.message ?: "Recording failed."
                    )
                }
                return
            }
        uploadAudioFile(audioFile)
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
            repository.transcribeAndSave(audioFile, currentSettings)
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
        val keyToTest = candidate.trim().ifEmpty { secureKeyStore.getApiKey().orEmpty() }
        if (keyToTest.isEmpty()) {
            _uiState.update { it.copy(keyTestOk = false, keyTestMessage = "Enter a key first.") }
            return
        }
        _uiState.update { it.copy(isTestingKey = true, keyTestOk = null, keyTestMessage = null) }
        viewModelScope.launch {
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

    fun saveApiKey(rawKey: String) {
        val cleaned = rawKey.trim()
        if (cleaned.isEmpty()) {
            _uiState.update { it.copy(errorMessage = "Please enter a valid Groq API key.") }
            return
        }
        secureKeyStore.saveApiKey(cleaned)
        _uiState.update {
            it.copy(hasApiKey = true, errorMessage = null, keyTestOk = null, keyTestMessage = null)
        }
    }

    fun clearApiKey() {
        secureKeyStore.clearApiKey()
        _uiState.update {
            it.copy(hasApiKey = secureKeyStore.hasApiKey(), keyTestOk = null, keyTestMessage = null)
        }
    }

    fun repolishTranscript(transcript: Transcript, toneMode: ToneMode, onDone: (String) -> Unit) {
        viewModelScope.launch {
            repository.repolishTranscript(transcript, toneMode, _uiState.value.settings)
                .onSuccess { onDone("Re-polished to ${toneMode.label}.") }
                .onFailure { err -> onDone(err.message ?: "Could not re-polish note.") }
        }
    }

    fun updateTranscriptText(id: Long, newText: String, toneLabel: String) {
        if (newText.isBlank()) return
        viewModelScope.launch {
            repository.updateTranscriptText(id, newText, toneLabel)
        }
    }

    fun updateLanguage(languageCode: String) = updateSettings { it.copy(languageCode = languageCode) }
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

    fun clearHistory() {
        viewModelScope.launch {
            repository.clearHistory()
            _uiState.update { it.copy(latestTranscript = null) }
        }
    }

    fun dismissError() {
        _uiState.update { it.copy(errorMessage = null) }
    }

    private fun startTimer() {
        timerJob?.cancel()
        timerJob = viewModelScope.launch {
            while (true) {
                delay(1_000L)
                _uiState.update { it.copy(recordingSeconds = it.recordingSeconds + 1) }
            }
        }
    }

    private fun stopTimer() {
        timerJob?.cancel()
        timerJob = null
    }

    override fun onCleared() {
        stopTimer()
        if (_uiState.value.isRecording) {
            voiceRecorder.cancel()
        }
        pendingRetryFile?.delete()
        super.onCleared()
    }
}
