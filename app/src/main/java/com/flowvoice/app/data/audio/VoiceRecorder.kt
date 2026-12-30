package com.flowvoice.app.data.audio

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Records 16 kHz mono 16-bit PCM audio and writes a standard RIFF/WAVE file in internal cacheDir
 * so Groq Whisper auto-detects the container format cleanly.
 */
@Singleton
class VoiceRecorder @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private val isRecording = AtomicBoolean(false)
    private var audioRecord: AudioRecord? = null
    private var recordingThread: Thread? = null
    private var outputFile: File? = null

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
        recorder.startRecording()

        recordingThread = Thread({ writeWavStream(recorder, file, minBuffer) }, "flowvoice-recorder").apply {
            start()
        }
    }.onFailure {
        isRecording.set(false)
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
        outputFile?.delete()
        outputFile = null
    }

    private fun writeWavStream(recorder: AudioRecord, file: File, bufferSize: Int) {
        val pcmBuffer = ByteArray(bufferSize)
        var totalAudioBytes = 0L

        try {
            file.outputStream().use { out ->
                out.write(ByteArray(WAV_HEADER_BYTES)) // placeholder patched once recording stops
                while (isRecording.get() && totalAudioBytes < MAX_AUDIO_BYTES) {
                    val read = recorder.read(pcmBuffer, 0, pcmBuffer.size)
                    if (read > 0) {
                        out.write(pcmBuffer, 0, read)
                        totalAudioBytes += read
                    }
                }
            }
            patchWavHeader(file, totalAudioBytes)
        } catch (_: Exception) {
            file.delete()
        }
    }

    private fun patchWavHeader(file: File, totalAudioBytes: Long) {
        val totalDataLen = totalAudioBytes + 36
        val byteRate = SAMPLE_RATE * CHANNELS * (BITS_PER_SAMPLE / 8)
        val header = ByteBuffer.allocate(WAV_HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(totalDataLen.toInt())
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16) // PCM subchunk size
            putShort(1) // PCM format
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
        // Hard cap (~5 minutes of 16 kHz mono PCM16) to bound local storage and API usage.
        const val MAX_AUDIO_BYTES = 16_000L * 2 * 60 * 5
    }
}
