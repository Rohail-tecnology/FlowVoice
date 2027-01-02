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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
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
 * Clean 16 kHz mono 16-bit PCM WAV recorder tuned for faithful Whisper capture and concurrency safety:
 * - Session-owned lifecycle (`sessionId`) so a failed second `start()` or another surface's
 *   `onDestroy()` can never kill or delete an active recording.
 * - Uses [MediaRecorder.AudioSource.VOICE_RECOGNITION] directly (no OEM NoiseSuppressor).
 * - Never trims audio frames — preserves soft words and trailing audio via non-blocking tail drain.
 * - Streaming 2-pass peak normalization (-6 dBFS target, max 4× gain) using fixed 8 KB buffers on IO.
 * - Releases [AudioRecord] strictly inside the recording thread's `finally` block so native HAL
 *   `read()` and `release()` can never race.
 */
@Singleton
class VoiceRecorder @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val lock = Any()

    private var activeSession: ActiveSession? = null
    @Volatile private var lastReleasingThread: Thread? = null
    private var nextSessionId = 1L

    private val _amplitude = MutableStateFlow(0f)
    val amplitude: StateFlow<Float> = _amplitude.asStateFlow()

    private val _reachedLimit = MutableStateFlow(false)
    val reachedLimit: StateFlow<Boolean> = _reachedLimit.asStateFlow()

    private class ActiveSession(
        val id: Long,
        val recorder: AudioRecord,
        val file: File,
        val focusRequest: AudioFocusRequest?,
        val didPauseMedia: Boolean = false,
        val keepRunning: AtomicBoolean = AtomicBoolean(true),
        val canceled: AtomicBoolean = AtomicBoolean(false),
        @Volatile var writeFailed: Boolean = false,
        @Volatile var readError: Int = 0,
        @Volatile var rawPeakRms: Double = 0.0,
        @Volatile var thread: Thread? = null
    )

    @SuppressLint("MissingPermission")
    fun start(): Result<Long> {
        // Wait briefly for a just-canceled session's writer thread to release AudioRecord on OEM HALs.
        val prev = lastReleasingThread
        if (prev != null && prev.isAlive) {
            runCatching { prev.join(600L) }
        }
        return synchronized(lock) {
            if (activeSession != null) {
                return@synchronized Result.failure(IllegalStateException("Recording is already in progress."))
            }

            val minBuffer = AudioRecord.getMinBufferSize(SAMPLE_RATE, CHANNEL_CONFIG, AUDIO_FORMAT)
            if (minBuffer <= 0) {
                return@synchronized Result.failure(IllegalStateException("Microphone is unavailable on this device."))
            }

            val bufferSize = max(minBuffer * 2, MIN_BUFFER_BYTES)
            val file = File(context.cacheDir, "$TEMP_PREFIX${System.currentTimeMillis()}_${nextSessionId}.wav")
            var recorder: AudioRecord? = null
            var focusRequest: AudioFocusRequest? = null
            var pausedMedia = false

            runCatching {
                val rec = AudioRecord(
                    MediaRecorder.AudioSource.VOICE_RECOGNITION,
                    SAMPLE_RATE,
                    CHANNEL_CONFIG,
                    AUDIO_FORMAT,
                    bufferSize
                )
                recorder = rec
                check(rec.state == AudioRecord.STATE_INITIALIZED) {
                    "Could not initialize the microphone."
                }

                pausedMedia = pauseActiveMediaIfPlaying()
                focusRequest = requestTransientAudioFocus()
                rec.startRecording()
                check(rec.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                    "Microphone is currently in use by another app or call."
                }

                val sessionId = nextSessionId++
                val session = ActiveSession(
                    id = sessionId,
                    recorder = rec,
                    file = file,
                    focusRequest = focusRequest,
                    didPauseMedia = pausedMedia
                )
                activeSession = session
                _amplitude.value = 0f
                _reachedLimit.value = false

                val thread = Thread({ writeWavStream(session) }, "flowvoice-recorder-$sessionId").apply {
                    priority = Thread.MAX_PRIORITY - 1
                    start()
                }
                session.thread = thread
                sessionId
            }.onFailure {
                runCatching { recorder?.stop() }
                runCatching { recorder?.release() }
                abandonAudioFocus(focusRequest)
                if (pausedMedia) resumeMediaIfNeeded()
                file.delete()
            }
        }
    }

    suspend fun stop(sessionId: Long? = null): Result<File> = withContext(Dispatchers.IO) {
        val session = synchronized(lock) {
            val current = activeSession ?: return@withContext Result.failure(
                IllegalStateException("No active recording to stop.")
            )
            if (sessionId != null && current.id != sessionId) {
                return@withContext Result.failure(IllegalStateException("Recording session is no longer active."))
            }
            activeSession = null
            current.keepRunning.set(false)
            current
        }

        // Stop capture first so any buffered audio drains before writer exits and releases recorder.
        runCatching { session.recorder.stop() }
        val joined = runCatching {
            session.thread?.join(THREAD_JOIN_TIMEOUT_MS)
            session.thread?.isAlive != true
        }.getOrDefault(false)
        abandonAudioFocus(session.focusRequest)
        if (session.didPauseMedia) resumeMediaIfNeeded()
        _amplitude.value = 0f
        _reachedLimit.value = false

        if (!joined) {
            // Let writeWavStream's finally block delete the file once it unwinds (avoids concurrent I/O).
            session.canceled.set(true)
            lastReleasingThread = session.thread
            return@withContext Result.failure(IllegalStateException("Microphone did not stop cleanly. Try again."))
        }
        if (session.canceled.get()) {
            session.file.delete()
            return@withContext Result.failure(IllegalStateException("Recording was canceled."))
        }
        if (session.writeFailed) {
            session.file.delete()
            return@withContext Result.failure(IllegalStateException("Could not save audio. Check free storage."))
        }
        if (session.readError < 0 && session.file.length() - WAV_HEADER_BYTES < MIN_AUDIO_BYTES) {
            session.file.delete()
            return@withContext Result.failure(IllegalStateException("Microphone was interrupted. Please try again."))
        }

        val validFile = session.file
        val audioBytes = validFile.length() - WAV_HEADER_BYTES
        if (!validFile.exists() || audioBytes < MIN_AUDIO_BYTES) {
            validFile.delete()
            return@withContext Result.failure(
                IllegalStateException("Recording was too short. Speak for at least half a second.")
            )
        }
        if (session.rawPeakRms < SILENCE_RAW_RMS_THRESHOLD) {
            validFile.delete()
            return@withContext Result.failure(
                IllegalStateException("No voice detected — try speaking a little closer to the mic.")
            )
        }

        // Gently normalize quiet recordings without losing frames, then shrink long dead pauses
        // (>1.2s -> 0.35s) so Whisper stops hallucinating during silence while keeping punctuation rhythm.
        runCatching { normalizeWavStreaming(validFile) }
        runCatching { WavSilenceCompressor.compressFile(validFile) }
        Result.success(validFile)
    }

    fun cancel(sessionId: Long? = null) {
        val session = synchronized(lock) {
            val current = activeSession ?: return
            if (sessionId != null && current.id != sessionId) return
            activeSession = null
            current.canceled.set(true)
            current.keepRunning.set(false)
            lastReleasingThread = current.thread
            current
        }
        // Teardown off caller's thread so OEM AudioRecord HAL stalls never trigger main-thread ANR.
        Thread({
            runCatching { session.recorder.stop() }
            abandonAudioFocus(session.focusRequest)
            if (session.didPauseMedia) resumeMediaIfNeeded()
        }, "flowvoice-rec-cancel").apply { isDaemon = true; start() }
        _amplitude.value = 0f
        _reachedLimit.value = false
    }

    /** Removes any orphaned temp WAV/normalization files older than 30 minutes (privacy & disk hygiene). */
    fun pruneStaleFiles() {
        val cutoff = System.currentTimeMillis() - STALE_FILE_AGE_MS
        context.cacheDir.listFiles { file ->
            file.name.startsWith(TEMP_PREFIX) && file.lastModified() < cutoff
        }?.forEach { it.delete() }
    }

    private fun pauseActiveMediaIfPlaying(): Boolean = runCatching {
        if (!audioManager.isMusicActive) return@runCatching false
        val now = android.os.SystemClock.uptimeMillis()
        audioManager.dispatchMediaKeyEvent(
            android.view.KeyEvent(now, now, android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_MEDIA_PAUSE, 0)
        )
        audioManager.dispatchMediaKeyEvent(
            android.view.KeyEvent(now, now, android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_MEDIA_PAUSE, 0)
        )
        true
    }.getOrDefault(false)

    private fun resumeMediaIfNeeded() {
        runCatching {
            if (audioManager.mode != AudioManager.MODE_NORMAL) return@runCatching
            val now = android.os.SystemClock.uptimeMillis()
            audioManager.dispatchMediaKeyEvent(
                android.view.KeyEvent(now, now, android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_MEDIA_PLAY, 0)
            )
            audioManager.dispatchMediaKeyEvent(
                android.view.KeyEvent(now, now, android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_MEDIA_PLAY, 0)
            )
        }
    }

    private fun requestTransientAudioFocus(): AudioFocusRequest? {
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANT)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
            .setAudioAttributes(attrs)
            .build()
        val result = runCatching { audioManager.requestAudioFocus(request) }.getOrDefault(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
        return if (result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) request else null
    }

    private fun abandonAudioFocus(request: AudioFocusRequest?) {
        request?.let { req ->
            runCatching { audioManager.abandonAudioFocusRequest(req) }
        }
    }

    private fun writeWavStream(session: ActiveSession) {
        val recorder = session.recorder
        val file = session.file
        val pcmBuffer = ByteArray(READ_CHUNK_BYTES)
        var totalAudioBytes = 0L
        var smoothed = 0f
        var localRawPeak = 0.0
        var writeFailed = false

        try {
            file.outputStream().use { out ->
                out.write(ByteArray(WAV_HEADER_BYTES))

                while (session.keepRunning.get() && totalAudioBytes < MAX_AUDIO_BYTES) {
                    val read = recorder.read(pcmBuffer, 0, pcmBuffer.size)
                    if (read > 0) {
                        out.write(pcmBuffer, 0, read)
                        totalAudioBytes += read
                        val rms = computeRms(pcmBuffer, read)
                        if (rms > localRawPeak) localRawPeak = rms
                        session.rawPeakRms = localRawPeak
                        val amp = rmsToPerceptualAmplitude(rms)
                        smoothed = if (amp > smoothed) {
                            smoothed * 0.35f + amp * 0.65f
                        } else {
                            smoothed * 0.72f + amp * 0.28f
                        }
                        _amplitude.value = smoothed
                    } else if (read < 0) {
                        session.readError = read
                        break
                    }
                }

                if (totalAudioBytes >= MAX_AUDIO_BYTES && session.keepRunning.get()) {
                    _reachedLimit.value = true
                }

                if (!session.canceled.get()) {
                    // Drain any tail audio still sitting in AudioRecord's ring buffer after stop().
                    var drainReads = 0
                    while (drainReads < MAX_DRAIN_READS && totalAudioBytes < MAX_AUDIO_BYTES) {
                        val read = recorder.read(pcmBuffer, 0, pcmBuffer.size, AudioRecord.READ_NON_BLOCKING)
                        if (read > 0) {
                            out.write(pcmBuffer, 0, read)
                            totalAudioBytes += read
                            val rms = computeRms(pcmBuffer, read)
                            if (rms > localRawPeak) localRawPeak = rms
                            session.rawPeakRms = localRawPeak
                            drainReads++
                        } else {
                            break
                        }
                    }
                }
            }
            if (!session.canceled.get()) {
                patchWavHeader(file, totalAudioBytes)
            }
        } catch (_: Exception) {
            writeFailed = true
            session.writeFailed = true
        } finally {
            runCatching { recorder.release() }
            if (session.canceled.get() || writeFailed) {
                file.delete()
            }
            synchronized(lock) {
                if (activeSession?.id == session.id) {
                    _amplitude.value = 0f
                }
            }
        }
    }

    /**
     * Streaming two-pass 80 Hz high-pass filter + peak normalizer toward -6 dBFS (max 6× gain,
     * zero clipping, zero frame trim). Carries odd read bytes cleanly across chunks so 16-bit
     * PCM samples can never become byte-shifted into static.
     */
    private fun normalizeWavStreaming(file: File) {
        val totalSize = file.length()
        if (totalSize <= WAV_HEADER_BYTES + MIN_AUDIO_BYTES) return
        val pcmBytes = totalSize - WAV_HEADER_BYTES
        if (pcmBytes < 2L) return

        val buf = ByteArray(STREAM_BUFFER_BYTES + 1)
        var maxAbsSample = 0
        var prevX = 0f
        var prevY = 0f
        var carry = 0

        file.inputStream().use { input ->
            if (skipFully(input, WAV_HEADER_BYTES.toLong()) < WAV_HEADER_BYTES) return
            while (true) {
                val read = input.read(buf, carry, STREAM_BUFFER_BYTES)
                if (read <= 0) break
                val available = carry + read
                val evenLen = available and 1.inv()
                var i = 0
                while (i + 1 < evenLen) {
                    val x = ((buf[i + 1].toInt() shl 8) or (buf[i].toInt() and 0xFF)).toShort().toFloat()
                    val y = HPF_ALPHA * (prevY + x - prevX)
                    prevX = x
                    prevY = y
                    val a = abs(y.toInt())
                    if (a > maxAbsSample) maxAbsSample = a
                    i += 2
                }
                carry = available - evenLen
                if (carry == 1) buf[0] = buf[evenLen]
            }
        }

        if (maxAbsSample < NORMALIZE_MIN_PEAK) return
        val gain = if (maxAbsSample < TARGET_PEAK_INT) {
            min(MAX_NORMALIZE_GAIN, TARGET_PEAK_INT.toFloat() / maxAbsSample.toFloat())
        } else {
            1.0f
        }

        val tempFile = File(file.parentFile, "${file.name}.norm")
        try {
            var writtenPcmBytes = 0L
            prevX = 0f
            prevY = 0f
            carry = 0
            file.inputStream().use { input ->
                if (skipFully(input, WAV_HEADER_BYTES.toLong()) < WAV_HEADER_BYTES) return
                tempFile.outputStream().use { out ->
                    out.write(buildWavHeader(pcmBytes))
                    while (true) {
                        val read = input.read(buf, carry, STREAM_BUFFER_BYTES)
                        if (read <= 0) break
                        val available = carry + read
                        val evenLen = available and 1.inv()
                        var i = 0
                        while (i + 1 < evenLen) {
                            val x = ((buf[i + 1].toInt() shl 8) or (buf[i].toInt() and 0xFF)).toShort().toFloat()
                            val y = HPF_ALPHA * (prevY + x - prevX)
                            prevX = x
                            prevY = y
                            val scaled = (y * gain).toInt()
                                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                            buf[i] = (scaled and 0xFF).toByte()
                            buf[i + 1] = ((scaled shr 8) and 0xFF).toByte()
                            i += 2
                        }
                        if (evenLen > 0) {
                            out.write(buf, 0, evenLen)
                            writtenPcmBytes += evenLen
                        }
                        carry = available - evenLen
                        if (carry == 1) buf[0] = buf[evenLen]
                    }
                }
            }
            if (writtenPcmBytes > 0L) {
                patchWavHeader(tempFile, writtenPcmBytes)
                if (!tempFile.renameTo(file)) {
                    // Only discard tempFile; keep uncorrupted original if rename fails on low disk.
                    tempFile.delete()
                }
            } else {
                tempFile.delete()
            }
        } catch (_: Exception) {
            tempFile.delete()
        }
    }

    private fun skipFully(stream: java.io.InputStream, bytes: Long): Long {
        var remaining = bytes
        while (remaining > 0) {
            val skipped = stream.skip(remaining)
            if (skipped <= 0) {
                if (stream.read() == -1) break
                remaining--
            } else {
                remaining -= skipped
            }
        }
        return bytes - remaining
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
        const val READ_CHUNK_BYTES = 1_024
        const val STREAM_BUFFER_BYTES = 8_192
        const val MAX_DRAIN_READS = 32
        // ~0.35 seconds minimum speech so short commands like "Meet at 3:30" never get rejected.
        const val MIN_AUDIO_BYTES = 16_000L * 2 * 35 / 100
        // Reject only dead digital silence; quiet speakers still pass through cleanly.
        const val SILENCE_RAW_RMS_THRESHOLD = 50.0
        const val THREAD_JOIN_TIMEOUT_MS = 2_000L
        const val MAX_AUDIO_BYTES = 16_000L * 2 * 60 * 5
        const val STALE_FILE_AGE_MS = 30L * 60L * 1000L

        // 1st-order 80 Hz high-pass coefficient at 16 kHz: RC / (RC + dt) ≈ 0.9695
        const val HPF_ALPHA = 0.9695f
        const val NORMALIZE_MIN_PEAK = 250
        const val TARGET_PEAK_INT = 16_400 // ~ -6 dBFS headroom
        const val MAX_NORMALIZE_GAIN = 6.0f
    }
}

/**
 * Pure-Kotlin speech-structure-preserving silence compressor (20 ms frames, 16 kHz mono 16-bit PCM).
 * - Keeps all natural short pauses (<= 1.2s) intact so Whisper keeps accurate sentence punctuation.
 * - Shrinks long dead-air gaps (> 1.2s) down to ~0.36s with 160 ms hangover padding and a 10 ms fade
 *   so there are zero audible clicks and zero clipped word onsets/tails.
 * - Bails out untouched if fewer than 4 voiced frames exist or output would shrink below 0.36s.
 */
internal object WavSilenceCompressor {
    private const val WAV_HEADER_BYTES = 44
    private const val SAMPLE_RATE = 16_000
    private const val FRAME_SAMPLES = 320 // 20 ms
    private const val FRAME_BYTES = FRAME_SAMPLES * 2
    private const val MAX_KEEP_SILENCE_FRAMES = 60 // 1.20 s
    private const val TARGET_SILENCE_FRAMES = 18 // 0.36 s
    private const val HANGOVER_FRAMES = 8 // 160 ms before/after speech
    private const val FADE_SAMPLES = 160 // 10 ms linear crossfade at splice edges
    private const val MIN_VOICED_FRAMES = 4 // 80 ms
    private const val MIN_OUTPUT_FRAMES = 18 // 360 ms
    private const val MIN_THRESHOLD_RMS = 180.0
    private const val MAX_THRESHOLD_RMS = 1_400.0
    private const val NOISE_MULTIPLIER = 2.6

    fun compressFile(file: File): Boolean {
        val len = file.length()
        if (len <= WAV_HEADER_BYTES + FRAME_BYTES * MAX_KEEP_SILENCE_FRAMES) return false
        val pcmBytes = (len - WAV_HEADER_BYTES).toInt()
        if (pcmBytes <= 0 || pcmBytes.toLong() != len - WAV_HEADER_BYTES) return false
        val data = ByteArray(pcmBytes)
        file.inputStream().use { input ->
            var skipped = 0L
            while (skipped < WAV_HEADER_BYTES) {
                val s = input.skip(WAV_HEADER_BYTES - skipped)
                if (s <= 0) {
                    if (input.read() == -1) return false
                    skipped++
                } else {
                    skipped += s
                }
            }
            var offset = 0
            while (offset < pcmBytes) {
                val r = input.read(data, offset, pcmBytes - offset)
                if (r <= 0) break
                offset += r
            }
            if (offset < FRAME_BYTES) return false
        }
        val compressed = compressPcm(data) ?: return false
        if (compressed.size >= data.size) return false
        val temp = File(file.parentFile, "${file.name}.vad")
        return try {
            temp.outputStream().use { out ->
                out.write(buildHeader(compressed.size.toLong()))
                out.write(compressed)
            }
            if (temp.renameTo(file)) true else {
                temp.delete()
                false
            }
        } catch (_: Exception) {
            temp.delete()
            false
        }
    }

    /** Returns compressed 16-bit LE PCM bytes, or null when no long dead pause should be altered. */
    fun compressPcm(pcm: ByteArray): ByteArray? {
        val frameCount = pcm.size / FRAME_BYTES
        if (frameCount <= MAX_KEEP_SILENCE_FRAMES) return null

        val frameRms = DoubleArray(frameCount)
        for (f in 0 until frameCount) {
            var sum = 0.0
            val base = f * FRAME_BYTES
            var i = 0
            while (i < FRAME_BYTES) {
                val s = ((pcm[base + i + 1].toInt() shl 8) or (pcm[base + i].toInt() and 0xFF)).toShort()
                sum += s.toDouble() * s.toDouble()
                i += 2
            }
            frameRms[f] = sqrt(sum / FRAME_SAMPLES)
        }

        val sortedRms = frameRms.copyOf().also { it.sort() }
        val p10 = sortedRms[(frameCount / 10).coerceIn(0, frameCount - 1)]
        val threshold = (p10 * NOISE_MULTIPLIER).coerceIn(MIN_THRESHOLD_RMS, MAX_THRESHOLD_RMS)

        val voiced = BooleanArray(frameCount)
        var voicedCount = 0
        for (f in 0 until frameCount) {
            if (frameRms[f] >= threshold) {
                voicedCount++
                val lo = max(0, f - HANGOVER_FRAMES)
                val hi = min(frameCount - 1, f + HANGOVER_FRAMES)
                for (k in lo..hi) voiced[k] = true
            }
        }
        if (voicedCount < MIN_VOICED_FRAMES) return null

        val keptRanges = mutableListOf<IntRange>()
        var didCompress = false
        var f = 0
        while (f < frameCount) {
            if (voiced[f]) {
                val start = f
                while (f < frameCount && voiced[f]) f++
                keptRanges.add(start until f)
            } else {
                val start = f
                while (f < frameCount && !voiced[f]) f++
                val silenceLen = f - start
                if (silenceLen > MAX_KEEP_SILENCE_FRAMES) {
                    val isEdge = start == 0 || f == frameCount
                    val keepLen = if (isEdge) min(TARGET_SILENCE_FRAMES / 2, silenceLen) else TARGET_SILENCE_FRAMES
                    val half = keepLen / 2
                    if (isEdge) {
                        if (start == 0) keptRanges.add((f - keepLen) until f)
                        else keptRanges.add(start until (start + keepLen))
                    } else {
                        keptRanges.add(start until (start + half))
                        keptRanges.add((f - (keepLen - half)) until f)
                    }
                    didCompress = true
                } else {
                    keptRanges.add(start until f)
                }
            }
        }

        if (!didCompress) return null
        val totalFrames = keptRanges.sumOf { it.last - it.first + 1 }
        if (totalFrames < MIN_OUTPUT_FRAMES) return null

        val out = ByteArray(totalFrames * FRAME_BYTES)
        var outOffset = 0
        var prevEnd = -1
        for (range in keptRanges) {
            val byteStart = range.first * FRAME_BYTES
            val byteLen = (range.last - range.first + 1) * FRAME_BYTES
            System.arraycopy(pcm, byteStart, out, outOffset, byteLen)
            if (prevEnd != -1 && range.first != prevEnd + 1) {
                // Smooth splice seam to prevent clicks across shortened dead air.
                applyEdgeFade(out, max(0, outOffset - FADE_SAMPLES * 2), outOffset, fadeIn = false)
                applyEdgeFade(out, outOffset, min(out.size, outOffset + FADE_SAMPLES * 2), fadeIn = true)
            }
            outOffset += byteLen
            prevEnd = range.last
        }
        return out
    }

    private fun applyEdgeFade(buf: ByteArray, startByte: Int, endByte: Int, fadeIn: Boolean) {
        val sampleCount = (endByte - startByte) / 2
        if (sampleCount <= 1) return
        for (s in 0 until sampleCount) {
            val factor = if (fadeIn) s.toFloat() / sampleCount else (sampleCount - s).toFloat() / sampleCount
            val idx = startByte + s * 2
            val raw = ((buf[idx + 1].toInt() shl 8) or (buf[idx].toInt() and 0xFF)).toShort()
            val scaled = (raw * factor).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            buf[idx] = (scaled and 0xFF).toByte()
            buf[idx + 1] = ((scaled shr 8) and 0xFF).toByte()
        }
    }

    private fun buildHeader(pcmBytes: Long): ByteArray =
        ByteBuffer.allocate(WAV_HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt((pcmBytes + 36).toInt())
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16)
            putShort(1)
            putShort(1)
            putInt(SAMPLE_RATE)
            putInt(SAMPLE_RATE * 2)
            putShort(2)
            putShort(16)
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(pcmBytes.toInt())
        }.array()
}
