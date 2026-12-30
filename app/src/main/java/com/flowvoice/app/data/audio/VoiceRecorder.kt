package com.flowvoice.app.data.audio

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.sqrt

/**
 * Records 16 kHz mono 16-bit PCM audio as a standard RIFF/WAVE file in internal cacheDir
 * and emits real smoothed RMS mic levels ([amplitude]) for reactive waveforms.
 */
@Singleton
class VoiceRecorder @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private val isRecording = AtomicBoolean(false)
    private var audioRecord: AudioRecord? = null
    private var recordingThread: Thread? = null
    private var outputFile: File? = null

    private val _amplitude = MutableStateFlow(0f)
    val amplitude: StateFlow<Float> = _amplitude.asStateFlow()

    @SuppressLint("MissingPermission")
    fun start(): Result<Unit> = runCatching {
        check(isRecording.compareAndSet(false, true)) { "Recording is already in progress." }

        val minBuffer = AudioRecord.getMinBufferSize(SAMPLE_RATE, CHANNEL_CONFIG, AUDIO_FORMAT)
        check(minBuffer > 0) { "Microphone is unavailable on this device." }

        val file = File(context.cacheDir, "dictation_${System.currentTimeMillis()}.wav")
        val recorder = AudioRecord(
            MediaRecorder.AudioSource.MIC,
            SAMPLE_RATE,
            CHANNEL_CONFIG,
            AUDIO_FORMAT,
            minBuffer * 2
        )

        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            isRecording.set(false)
            error("Could not initialize the microphone.")
        }

        outputFile = file
        audioRecord = recorder
        _amplitude.value = 0f
        recorder.startRecording()

        recordingThread = Thread({ writeWavStream(recorder, file, minBuffer) }, "flowvoice-recorder").apply {
            start()
        }
    }.onFailure {
        isRecording.set(false)
        _amplitude.value = 0f
        audioRecord?.release()
        audioRecord = null
    }

    fun stop(): Result<File> = runCatching {
        check(isRecording.compareAndSet(true, false)) { "No active recording to stop." }

        runCatching { audioRecord?.stop() }
        recordingThread?.join(THREAD_JOIN_TIMEOUT_MS)
        audioRecord?.release()
        audioRecord = null
        recordingThread = null
        _amplitude.value = 0f

        val file = outputFile ?: error("Recording file missing.")
        outputFile = null
        check(file.exists() && file.length() > WAV_HEADER_BYTES) {
            file.delete()
            "Recording was empty. Please try speaking again."
        }
        file
    }

    fun cancel() {
        if (!isRecording.compareAndSet(true, false)) return
        runCatching { audioRecord?.stop() }
        recordingThread?.join(THREAD_JOIN_TIMEOUT_MS)
        audioRecord?.release()
        audioRecord = null
        recordingThread = null
        _amplitude.value = 0f
        outputFile?.delete()
        outputFile = null
    }

    private fun writeWavStream(recorder: AudioRecord, file: File, bufferSize: Int) {
        val pcmBuffer = ByteArray(bufferSize)
        var totalAudioBytes = 0L
        var smoothed = 0f

        try {
            file.outputStream().use { out ->
                out.write(ByteArray(WAV_HEADER_BYTES))
                while (isRecording.get() && totalAudioBytes < MAX_AUDIO_BYTES) {
                    val read = recorder.read(pcmBuffer, 0, pcmBuffer.size)
                    if (read > 0) {
                        out.write(pcmBuffer, 0, read)
                        totalAudioBytes += read
                        val rms = computeNormalizedRms(pcmBuffer, read)
                        smoothed = smoothed * 0.55f + rms * 0.45f
                        _amplitude.value = smoothed
                    }
                }
            }
            patchWavHeader(file, totalAudioBytes)
        } catch (_: Exception) {
            file.delete()
        } finally {
            _amplitude.value = 0f
        }
    }

    private fun computeNormalizedRms(buffer: ByteArray, length: Int): Float {
        var sum = 0.0
        var samples = 0
        var i = 0
        while (i + 1 < length) {
            val sample = ((buffer[i + 1].toInt() shl 8) or (buffer[i].toInt() and 0xFF)).toShort()
            sum += sample.toDouble() * sample.toDouble()
            samples++
            i += 2
        }
        if (samples == 0) return 0f
        val rms = sqrt(sum / samples)
        // Boost normal speech (~2500-9000 RMS) into a responsive 0..1 curve.
        return (rms / 8500.0).toFloat().coerceIn(0f, 1f)
    }

    private fun patchWavHeader(file: File, totalAudioBytes: Long) {
        val totalDataLen = totalAudioBytes + 36
        val byteRate = SAMPLE_RATE * CHANNELS * (BITS_PER_SAMPLE / 8)
        val header = ByteBuffer.allocate(WAV_HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(totalDataLen.toInt())
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16)
            putShort(1)
            putShort(CHANNELS.toShort())
            putInt(SAMPLE_RATE)
            putInt(byteRate)
            putShort((CHANNELS * (BITS_PER_SAMPLE / 8)).toShort())
            putShort(BITS_PER_SAMPLE.toShort())
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(totalAudioBytes.toInt())
        }
        RandomAccessFile(file, "rw").use { raf ->
            raf.seek(0)
            raf.write(header.array())
        }
    }

    private companion object {
        const val SAMPLE_RATE = 16_000
        const val CHANNELS = 1
        const val BITS_PER_SAMPLE = 16
        const val CHANNEL_CONFIG = AudioFormat.CHANNEL_IN_MONO
        const val AUDIO_FORMAT = AudioFormat.ENCODING_PCM_16BIT
        const val WAV_HEADER_BYTES = 44
        const val THREAD_JOIN_TIMEOUT_MS = 2_000L
        const val MAX_AUDIO_BYTES = 16_000L * 2 * 60 * 5
    }
}
