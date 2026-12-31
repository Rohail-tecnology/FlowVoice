package com.flowvoice.app.data.audio

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Opt-in local-only audio replay cache (off by default).
 * Copies finished dictation WAVs into app-private storage with a strict 24-hour TTL
 * and 20 MB ceiling so users can verify mic noise vs. AI edits with zero cloud storage.
 */
@Singleton
class LocalAudioVault @Inject constructor(
    @ApplicationContext context: Context
) {
    private val vaultDir = File(context.filesDir, DIR_NAME)

    fun saveClip(sourceWav: File): String? {
        if (!sourceWav.exists() || sourceWav.length() <= 44L) return null
        return runCatching {
            if (!vaultDir.exists()) vaultDir.mkdirs()
            prune()
            val dest = File(vaultDir, "clip_${System.currentTimeMillis()}.wav")
            sourceWav.copyTo(dest, overwrite = true)
            enforceSizeCap()
            dest.absolutePath
        }.getOrNull()
    }

    fun deleteClip(path: String?) {
        if (path.isNullOrBlank()) return
        runCatching {
            val file = File(path)
            if (file.canonicalPath.startsWith(vaultDir.canonicalPath) && file.exists()) {
                file.delete()
            }
        }
    }

    fun clearAll() {
        runCatching {
            vaultDir.listFiles()?.forEach { it.delete() }
        }
    }

    fun prune() {
        runCatching {
            val files = vaultDir.listFiles() ?: return
            val cutoff = System.currentTimeMillis() - TTL_MS
            files.forEach { file ->
                if (!file.isFile || file.lastModified() < cutoff) {
                    file.delete()
                }
            }
            enforceSizeCap()
        }
    }

    private fun enforceSizeCap() {
        val files = vaultDir.listFiles()?.filter { it.isFile }?.sortedBy { it.lastModified() } ?: return
        var totalBytes = files.sumOf { it.length() }
        for (file in files) {
            if (totalBytes <= MAX_TOTAL_BYTES) break
            val len = file.length()
            if (file.delete()) totalBytes -= len
        }
    }

    private companion object {
        const val DIR_NAME = "audio_replay"
        const val TTL_MS = 24L * 60L * 60L * 1000L
        const val MAX_TOTAL_BYTES = 20L * 1024L * 1024L
    }
}
