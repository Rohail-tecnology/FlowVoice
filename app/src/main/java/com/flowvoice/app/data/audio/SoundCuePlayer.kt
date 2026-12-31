package com.flowvoice.app.data.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import java.util.concurrent.Executors
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.PI
import kotlin.math.sin

/**
 * Zero-asset synthesized hardware clicks (~2 KB of code, zero APK bloat) serialized on a
 * single daemon worker so rapid toggles never overlap AudioTracks.
 * `playStartBlocking()` finishes before `AudioRecord.startRecording()` opens so the chime
 * never bleeds into the recorded WAV.
 */
@Singleton
class SoundCuePlayer @Inject constructor() {

    private val startPcm: ShortArray by lazy { synthesizeChime(startHz = 620.0, endHz = 880.0, durationMs = 42) }
    private val stopPcm: ShortArray by lazy { synthesizeChime(startHz = 760.0, endHz = 510.0, durationMs = 38) }
    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "flowvoice-chime").apply { isDaemon = true }
    }

    fun playStartAndWait() {
        runCatching { executor.submit { playNow(startPcm, waitMs = 110L) }.get() }
    }

    fun playStop() {
        runCatching { executor.execute { playNow(stopPcm, waitMs = 110L) } }
    }

    private fun playNow(samples: ShortArray, waitMs: Long) {
        var track: AudioTrack? = null
        try {
            val byteSize = samples.size * 2
            track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(byteSize)
                .setTransferMode(AudioTrack.MODE_STATIC)
                .build()
            track.write(samples, 0, samples.size)
            track.play()
            Thread.sleep(waitMs)
        } catch (_: Throwable) {
            // Non-critical feedback cue — never fail dictation on audio focus quirks.
        } finally {
            runCatching { track?.stop() }
            runCatching { track?.release() }
        }
    }

    private fun synthesizeChime(startHz: Double, endHz: Double, durationMs: Int): ShortArray {
        val count = (SAMPLE_RATE * durationMs) / 1000
        val out = ShortArray(count)
        var phase = 0.0
        for (i in 0 until count) {
            val t = i.toDouble() / count.coerceAtLeast(1)
            val freq = startHz + (endHz - startHz) * t
            phase += 2.0 * PI * freq / SAMPLE_RATE
            val attack = (i / (SAMPLE_RATE * 0.005)).coerceAtMost(1.0)
            val decay = (1.0 - t) * (1.0 - t)
            val env = attack * decay * PEAK_GAIN
            out[i] = (sin(phase) * env * Short.MAX_VALUE).toInt().toShort()
        }
        return out
    }

    private companion object {
        const val SAMPLE_RATE = 16_000
        const val PEAK_GAIN = 0.22
    }
}
