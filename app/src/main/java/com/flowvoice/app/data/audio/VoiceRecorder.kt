package com.flowvoice.app.data.audio

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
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
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Clean 16 kHz mono 16-bit PCM WAV recorder tuned for faithful Whisper capture:
 * - Uses [MediaRecorder.AudioSource.VOICE_RECOGNITION] directly with NO OEM NoiseSuppressor
 *   (hardware NS on many ROMs mutes the opening 1–2s and soft consonants).
 * - Never trims audio frames — preserves every soft word and breath boundary intact.
 * - Uses a generous ring buffer with 32 ms reads and a non-blocking drain on stop so trailing
 *   words are never clipped.
 * - Applies gentle peak normalization (-6 dBFS target, max 4× gain) only for quiet recordings.
 * - Tracks raw RMS peak for silence validation separately from the perceptual UI waveform curve.
 */
@Singleton
class VoiceRecorder @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val isRecording = AtomicBoolean(false)

    @Volatile private var audioRecord: AudioRecord? = null
    @Volatile private var recordingThread: Thread? = null
    @Volatile private var outputFile: File? = null
    @Volatile private var rawPeakRms: Double = 0.0
    private var focusRequest: AudioFocusRequest? = null

    private val _amplitude = MutableStateFlow(0f)
    val amplitude: StateFlow<Float> = _amplitude.asStateFlow()

    @SuppressLint("MissingPermission")
    fun start(): Result<Unit> = runCatching {
        check(isRecording.compareAndSet(false, true)) { "Recording is already in progress." }

        val minBuffer = AudioRecord.getMinBufferSize(SAMPLE_RATE, CHANNEL_CONFIG, AUDIO_FORMAT)
        check(minBuffer > 0) { "Microphone is unavailable on this device." }

        val bufferSize = max(minBuffer * 2, MIN_BUFFER_BYTES)
        val file = File(context.cacheDir, "$TEMP_PREFIX${System.currentTimeMillis()}.wav")

        val recorder = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            SAMPLE_RATE,
            CHANNEL_CONFIG,
            AUDIO_FORMAT,
            bufferSize
        )

        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            error("Could not initialize the microphone.")
        }

        requestTransientAudioFocus()
        outputFile = file
        audioRecord = recorder
        rawPeakRms = 0.0
        _amplitude.value = 0f

        recorder.startRecording()
        check(recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
            "Microphone is currently in use by another app or call."
        }

        recordingThread = Thread({ writeWavStream(recorder, file) }, "flowvoice-recorder").apply {
            priority = Thread.MAX_PRIORITY - 1
            start()
        }
    }.onFailure {
        isRecording.set(false)
        releaseRecorder()
        outputFile?.delete()
        outputFile = null
    }

    fun stop(): Result<File> = runCatching {
        check(isRecording.compareAndSet(true, false)) { "No active recording to stop." }

        val file = outputFile
        outputFile = null
        releaseRecorder()
        val peakRms = rawPeakRms

        val validFile = file ?: error("Recording file missing.")
        val audioBytes = validFile.length() - WAV_HEADER_BYTES
        if (!validFile.exists() || audioBytes < MIN_AUDIO_BYTES) {
            validFile.delete()
            error("Recording was too short. Speak for at least half a second.")
        }
        if (peakRms < SILENCE_RAW_RMS_THRESHOLD) {
            validFile.delete()
            error("No voice detected — try speaking a little closer to the mic.")
        }

        // Gently normalize quiet recordings without ever trimming a single frame.
        runCatching { normalizeWavForWhisper(validFile) }
        validFile
    }

    fun cancel() {
        if (!isRecording.compareAndSet(true, false)) return
        val file = outputFile
        outputFile = null
        releaseRecorder()
        file?.delete()
    }

    /** Removes any orphaned temp WAV files older than 30 minutes (privacy & disk hygiene). */
    fun pruneStaleFiles() {
        val cutoff = System.currentTimeMillis() - STALE_FILE_AGE_MS
        context.cacheDir.listFiles { file ->
            file.name.startsWith(TEMP_PREFIX) && file.lastModified() < cutoff
        }?.forEach { it.delete() }
    }

    private fun releaseRecorder() {
        val rec = audioRecord
        val thread = recordingThread
        audioRecord = null
        recordingThread = null

        // Stop capture first so any buffered audio can be drained by writeWavStream before exit.
        runCatching { rec?.stop() }
        thread?.join(THREAD_JOIN_TIMEOUT_MS)
        runCatching { rec?.release() }
        abandonAudioFocus()
        _amplitude.value = 0f
    }

    private fun requestTransientAudioFocus() {
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANT)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
            .setAudioAttributes(attrs)
            .build()
        focusRequest = request
        runCatching { audioManager.requestAudioFocus(request) }
    }

    private fun abandonAudioFocus() {
        focusRequest?.let { req ->
            runCatching { audioManager.abandonAudioFocusRequest(req) }
        }
        focusRequest = null
    }

    private fun writeWavStream(recorder: AudioRecord, file: File) {
        val pcmBuffer = ByteArray(READ_CHUNK_BYTES)
        var totalAudioBytes = 0L
        var smoothed = 0f
        var localRawPeak = 0.0

        try {
            file.outputStream().use { out ->
                out.write(ByteArray(WAV_HEADER_BYTES))

                while (isRecording.get() && totalAudioBytes < MAX_AUDIO_BYTES) {
                    val read = recorder.read(pcmBuffer, 0, pcmBuffer.size)
                    if (read > 0) {
                        out.write(pcmBuffer, 0, read)
                        totalAudioBytes += read
                        val rms = computeRms(pcmBuffer, read)
                        if (rms > localRawPeak) localRawPeak = rms
                        rawPeakRms = localRawPeak
                        val amp = rmsToPerceptualAmplitude(rms)
                        smoothed = if (amp > smoothed) {
                            smoothed * 0.35f + amp * 0.65f
                        } else {
                            smoothed * 0.72f + amp * 0.28f
                        }
                        _amplitude.value = smoothed
                    } else if (read < 0) {
                        break
                    }
                }

                // Drain any tail audio still sitting in AudioRecord's ring buffer after stop().
                var drainReads = 0
                while (drainReads < MAX_DRAIN_READS && totalAudioBytes < MAX_AUDIO_BYTES) {
                    val read = recorder.read(pcmBuffer, 0, pcmBuffer.size, AudioRecord.READ_NON_BLOCKING)
                    if (read > 0) {
                        out.write(pcmBuffer, 0, read)
                        totalAudioBytes += read
                        val rms = computeRms(pcmBuffer, read)
                        if (rms > localRawPeak) localRawPeak = rms
                        rawPeakRms = localRawPeak
                        drainReads++
                    } else {
                        break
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

    /**
     * Gentle peak normalizer toward -6 dBFS (max 4× gain, zero clipping, zero frame trimming).
     * Leaves normally-loud recordings untouched on disk.
     */
    private fun normalizeWavForWhisper(file: File) {
        val raw = file.readBytes()
        if (raw.size <= WAV_HEADER_BYTES + MIN_AUDIO_BYTES) return
        val pcmLength = raw.size - WAV_HEADER_BYTES
        val sampleCount = pcmLength / 2
        if (sampleCount <= 0) return

        val bb = ByteBuffer.wrap(raw, WAV_HEADER_BYTES, sampleCount * 2).order(ByteOrder.LITTLE_ENDIAN)
        val samples = ShortArray(sampleCount)
        bb.asShortBuffer().get(samples)

        var maxAbsSample = 0
        for (i in 0 until sampleCount) {
            val a = abs(samples[i].toInt())
            if (a > maxAbsSample) maxAbsSample = a
        }

        if (maxAbsSample !in NORMALIZE_MIN_PEAK until TARGET_PEAK_INT) return
        val gain = min(MAX_NORMALIZE_GAIN, TARGET_PEAK_INT.toFloat() / maxAbsSample.toFloat())
        if (gain <= 1.02f) return

        val outBytes = sampleCount * 2
        val outBuf = ByteBuffer.allocate(WAV_HEADER_BYTES + outBytes).order(ByteOrder.LITTLE_ENDIAN)
        outBuf.put(buildWavHeader(outBytes.toLong()))
        for (i in 0 until sampleCount) {
            val scaled = (samples[i] * gain).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            outBuf.putShort(scaled)
        }
        file.writeBytes(outBuf.array())
    }

    private fun computeRms(buffer: ByteArray, length: Int): Double {
        var sum = 0.0
        var samples = 0
        var i = 0
        while (i + 1 < length) {
            val sample = ((buffer[i + 1].toInt() shl 8) or (buffer[i].toInt() and 0xFF)).toShort()
            sum += sample.toDouble() * sample.toDouble()
            samples++
            i += 2
        }
        return if (samples == 0) 0.0 else sqrt(sum / samples)
    }

    private fun rmsToPerceptualAmplitude(rms: Double): Float {
        // VOICE_RECOGNITION disables AGC, so gently boost speech perceptually for the live equalizer.
        val normalized = ((rms - 100.0) / 2400.0).coerceIn(0.0, 1.0)
        return normalized.pow(0.6).toFloat().coerceIn(0f, 1f)
    }

    private fun buildWavHeader(totalAudioBytes: Long): ByteArray {
        val totalDataLen = totalAudioBytes + 36
        val byteRate = SAMPLE_RATE * CHANNELS * (BITS_PER_SAMPLE / 8)
        return ByteBuffer.allocate(WAV_HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN).apply {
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
        }.array()
    }

    private fun patchWavHeader(file: File, totalAudioBytes: Long) {
        RandomAccessFile(file, "rw").use { raf ->
            raf.seek(0)
            raf.write(buildWavHeader(totalAudioBytes))
        }
    }

    private companion object {
        const val TEMP_PREFIX = "dictation_"
        const val SAMPLE_RATE = 16_000
        const val CHANNELS = 1
        const val BITS_PER_SAMPLE = 16
        const val CHANNEL_CONFIG = AudioFormat.CHANNEL_IN_MONO
        const val AUDIO_FORMAT = AudioFormat.ENCODING_PCM_16BIT
        const val WAV_HEADER_BYTES = 44
        const val MIN_BUFFER_BYTES = 16_384
        // 32 ms read chunks (512 samples × 2 bytes) for crisp stop timing & responsive waveform.
        const val READ_CHUNK_BYTES = 1_024
        const val MAX_DRAIN_READS = 32
        // ~0.35 seconds minimum speech so short commands like "Meet at 3:30" never get rejected.
        const val MIN_AUDIO_BYTES = 16_000L * 2 * 35 / 100
        // Reject only dead digital silence; quiet speakers still pass through cleanly.
        const val SILENCE_RAW_RMS_THRESHOLD = 50.0
        const val THREAD_JOIN_TIMEOUT_MS = 2_000L
        const val MAX_AUDIO_BYTES = 16_000L * 2 * 60 * 5
        const val STALE_FILE_AGE_MS = 30L * 60L * 1000L

        const val NORMALIZE_MIN_PEAK = 400
        const val TARGET_PEAK_INT = 16_400 // ~ -6 dBFS headroom
        const val MAX_NORMALIZE_GAIN = 4.0f
    }
}
