package com.flowvoice.app.ui.state

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.flowvoice.app.data.audio.VoiceRecorder
import com.flowvoice.app.data.local.SecureKeyStore
import com.flowvoice.app.domain.model.DictationSettings
import com.flowvoice.app.domain.model.Transcript
import com.flowvoice.app.domain.repository.TranscriptionRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class DictationUiState(
    val isRecording: Boolean = false,
    val recordingSeconds: Int = 0,
    val isTranscribing: Boolean = false,
    val latestTranscript: Transcript? = null,
    val history: List<Transcript> = emptyList(),
    val hasApiKey: Boolean = false,
    val settings: DictationSettings = DictationSettings(),
    val errorMessage: String? = null
)

@HiltViewModel
class DictationViewModel @Inject constructor(
    private val voiceRecorder: VoiceRecorder,
    private val repository: TranscriptionRepository,
    private val secureKeyStore: SecureKeyStore
) : ViewModel() {

    private val _uiState = MutableStateFlow(
        DictationUiState(
            hasApiKey = secureKeyStore.hasApiKey(),
            settings = secureKeyStore.loadSettings()
        )
    )
    val uiState: StateFlow<DictationUiState> = _uiState.asStateFlow()

    private var timerJob: Job? = null

    init {
        viewModelScope.launch {
            repository.observeHistory().collect { items ->
                _uiState.update { state ->
                    state.copy(
                        history = items,
                        latestTranscript = state.latestTranscript ?: items.firstOrNull()
                    )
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

    private fun startRecording() {
        if (!secureKeyStore.hasApiKey()) {
            _uiState.update { it.copy(errorMessage = "Add your Groq API key in Settings before recording.") }
            return
        }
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

        _uiState.update {
            it.copy(isRecording = false, recordingSeconds = 0, isTranscribing = true, errorMessage = null)
        }

        val currentSettings = _uiState.value.settings
        viewModelScope.launch {
            repository.transcribeAndSave(audioFile, currentSettings)
                .onSuccess { transcript ->
                    _uiState.update {
                        it.copy(isTranscribing = false, latestTranscript = transcript)
                    }
                }
                .onFailure { error ->
                    _uiState.update {
                        it.copy(
                            isTranscribing = false,
                            errorMessage = error.message ?: "Transcription failed. Please try again."
                        )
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
        _uiState.update { it.copy(hasApiKey = true, errorMessage = null) }
    }

    fun clearApiKey() {
        secureKeyStore.clearApiKey()
        _uiState.update { it.copy(hasApiKey = false) }
    }

    fun updateLanguage(languageCode: String) {
        updateSettings { it.copy(languageCode = languageCode) }
    }

    fun updateRemoveFillers(removeFillers: Boolean) {
        updateSettings { it.copy(removeFillers = removeFillers) }
    }

    fun updateToneMode(toneMode: com.flowvoice.app.domain.model.ToneMode) {
        updateSettings { it.copy(toneMode = toneMode) }
    }

    fun updatePersonalDictionary(terms: String) {
        updateSettings { it.copy(personalDictionary = terms.trim()) }
    }

    fun updateThemeMode(themeMode: com.flowvoice.app.domain.model.ThemeMode) {
        updateSettings { it.copy(themeMode = themeMode) }
    }

    fun updateBubbleMode(bubbleMode: com.flowvoice.app.domain.model.BubbleMode) {
        updateSettings { it.copy(bubbleMode = bubbleMode) }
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
        voiceRecorder.cancel()
        super.onCleared()
    }
}
