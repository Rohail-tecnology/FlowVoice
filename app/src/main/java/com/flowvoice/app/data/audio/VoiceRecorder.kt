package com.flowvoice.app.data.audio

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.NoiseSuppressor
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
 * Studio-grade 16 kHz mono 16-bit PCM WAV recorder tuned for Whisper accuracy:
 * - Uses [MediaRecorder.AudioSource.VOICE_RECOGNITION] + hardware [NoiseSuppressor] when available.
 * - Requests transient audio focus so background media doesn't pollute speech.
 * - Trims leading/trailing silence (with 220 ms consonant safety pad) to cut Whisper hallucinations.
 * - Applies gentle peak normalization (-6 dBFS target, max 3.5× gain) for quiet/far-field voices.
 * - Uses a noise-gated perceptual amplitude curve for lively, responsive UI waveforms.
 */
@Singleton
class VoiceRecorder @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val isRecording = AtomicBoolean(false)

    @Volatile private var audioRecord: AudioRecord? = null
    @Volatile private var noiseSuppressor: NoiseSuppressor? = null
    @Volatile private var recordingThread: Thread? = null
    @Volatile private var outputFile: File? = null
    @Volatile private var peakAmplitude: Float = 0f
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

        noiseSuppressor = runCatching {
            if (NoiseSuppressor.isAvailable()) {
                NoiseSuppressor.create(recorder.audioSessionId)?.apply { enabled = true }
            } else {
                null
            }
        }.getOrNull()

        requestTransientAudioFocus()
        outputFile = file
        audioRecord = recorder
        peakAmplitude = 0f
        _amplitude.value = 0f

        recorder.startRecording()
        check(recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
            "Microphone is currently in use by another app or call."
        }

        recordingThread = Thread({ writeWavStream(recorder, file, bufferSize) }, "flowvoice-recorder").apply {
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

        val peak = peakAmplitude
        val file = outputFile
        outputFile = null
        releaseRecorder()

        val validFile = file ?: error("Recording file missing.")
        val audioBytes = validFile.length() - WAV_HEADER_BYTES
        if (!validFile.exists() || audioBytes < MIN_AUDIO_BYTES) {
            validFile.delete()
            error("Recording was too short. Speak for at least half a second.")
        }
        if (peak < SILENCE_PEAK_THRESHOLD) {
            validFile.delete()
            error("No voice detected — try speaking a little closer to the mic.")
        }

        // Trim dead air & gently normalize quiet recordings (best-effort, never loses raw audio).
        runCatching { optimizeWavForWhisper(validFile) }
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
        val ns = noiseSuppressor
        audioRecord = null
        recordingThread = null
        noiseSuppressor = null

        runCatching { rec?.stop() }
        thread?.join(THREAD_JOIN_TIMEOUT_MS)
        runCatching { ns?.release() }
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

    private fun writeWavStream(recorder: AudioRecord, file: File, bufferSize: Int) {
        val pcmBuffer = ByteArray(bufferSize)
        var totalAudioBytes = 0L
        var smoothed = 0f
        var localPeak = 0f

        try {
            file.outputStream().use { out ->
                out.write(ByteArray(WAV_HEADER_BYTES))
                while (isRecording.get() && totalAudioBytes < MAX_AUDIO_BYTES) {
                    val read = recorder.read(pcmBuffer, 0, pcmBuffer.size)
                    if (read > 0) {
                        out.write(pcmBuffer, 0, read)
                        totalAudioBytes += read
                        val amp = computePerceptualAmplitude(pcmBuffer, read)
                        if (amp > localPeak) localPeak = amp
                        peakAmplitude = localPeak
                        // Fast attack, gentle release for smooth, organic waveform motion.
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
            }
            patchWavHeader(file, totalAudioBytes)
        } catch (_: Exception) {
            file.delete()
        } finally {
            _amplitude.value = 0f
        }
    }

    /**
     * In-place single-pass PCM optimizer:
     * 1) Trims leading/trailing silence outside active 20 ms frames (+220 ms consonant safety pad).
     * 2) Gently normalizes quiet speech toward -6 dBFS (max 3.5× gain, zero clipping).
     */
    private fun optimizeWavForWhisper(file: File) {
        val raw = file.readBytes()
        if (raw.size <= WAV_HEADER_BYTES + MIN_AUDIO_BYTES) return
        val pcmLength = raw.size - WAV_HEADER_BYTES
        val sampleCount = pcmLength / 2
        if (sampleCount < FRAME_SAMPLES * 4) return

        val bb = ByteBuffer.wrap(raw, WAV_HEADER_BYTES, sampleCount * 2).order(ByteOrder.LITTLE_ENDIAN)
        val samples = ShortArray(sampleCount)
        bb.asShortBuffer().get(samples)

        var maxAbsSample = 0
        var firstActiveFrame = -1
        var lastActiveFrame = -1
        val frameCount = sampleCount / FRAME_SAMPLES

        for (f in 0 until frameCount) {
            val start = f * FRAME_SAMPLES
            val end = start + FRAME_SAMPLES
            var sumSq = 0.0
            for (i in start until end) {
                val s = samples[i].toInt()
                val a = abs(s)
                if (a > maxAbsSample) maxAbsSample = a
                sumSq += s.toDouble() * s.toDouble()
            }
            val frameRms = sqrt(sumSq / FRAME_SAMPLES)
            if (frameRms >= TRIM_RMS_THRESHOLD) {
                if (firstActiveFrame == -1) firstActiveFrame = f
                lastActiveFrame = f
            }
        }

        if (firstActiveFrame == -1 || lastActiveFrame == -1) return

        val startSample = max(0, (firstActiveFrame - PAD_FRAMES) * FRAME_SAMPLES)
        val endSample = min(sampleCount, (lastActiveFrame + 1 + PAD_FRAMES) * FRAME_SAMPLES)
        val trimmedCount = endSample - startSample
        // Guard against over-trimming short utterances.
        if (trimmedCount < MIN_AUDIO_BYTES / 2) return

        val gain = if (maxAbsSample in NORMALIZE_MIN_PEAK until TARGET_PEAK_INT) {
            min(MAX_NORMALIZE_GAIN, TARGET_PEAK_INT.toFloat() / maxAbsSample.toFloat())
        } else {
            1f
        }

        val outBytes = trimmedCount * 2
        val outBuf = ByteBuffer.allocate(WAV_HEADER_BYTES + outBytes).order(ByteOrder.LITTLE_ENDIAN)
        outBuf.put(buildWavHeader(outBytes.toLong()))
        for (i in startSample until endSample) {
            val scaled = if (gain > 1.02f) {
                (samples[i] * gain).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            } else {
                samples[i]
            }
            outBuf.putShort(scaled)
        }
        file.writeBytes(outBuf.array())
    }

    private fun computePerceptualAmplitude(buffer: ByteArray, length: Int): Float {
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
        // VOICE_RECOGNITION disables AGC, so boost conversational speech perceptually while keeping quiet rooms flat.
        val normalized = ((rms - 160.0) / 2600.0).coerceIn(0.0, 1.0)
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
        const val MIN_BUFFER_BYTES = 4_096
        // ~0.4 seconds minimum speech to prevent accidental tap uploads.
        const val MIN_AUDIO_BYTES = 16_000L * 2 * 4 / 10
        const val SILENCE_PEAK_THRESHOLD = 0.015f
        const val THREAD_JOIN_TIMEOUT_MS = 2_000L
        const val MAX_AUDIO_BYTES = 16_000L * 2 * 60 * 5
        const val STALE_FILE_AGE_MS = 30L * 60L * 1000L

        // Silence trimmer & normalizer (20 ms frames @ 16 kHz = 320 samples/frame)
        const val FRAME_SAMPLES = 320
        const val PAD_FRAMES = 11 // 220 ms safety pad before & after active speech
        const val TRIM_RMS_THRESHOLD = 220.0
        const val NORMALIZE_MIN_PEAK = 800
        const val TARGET_PEAK_INT = 16_400 // ~ -6 dBFS headroom
        const val MAX_NORMALIZE_GAIN = 3.5f
    }
}
