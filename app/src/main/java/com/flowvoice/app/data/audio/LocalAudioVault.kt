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
    private val lock = Any()

    fun saveClip(sourceWav: File): String? = synchronized(lock) {
        if (!sourceWav.exists() || sourceWav.length() <= 44L) return null
        return@synchronized runCatching {
            if (!vaultDir.exists()) vaultDir.mkdirs()
            pruneLocked()
            val dest = File(vaultDir, "clip_${System.currentTimeMillis()}.wav")
            sourceWav.copyTo(dest, overwrite = true)
            enforceSizeCapLocked()
            dest.absolutePath.takeIf { dest.exists() }
        }.getOrNull()
    }

    fun deleteClip(path: String?) {
        synchronized(lock) {
            if (path.isNullOrBlank()) return@synchronized
            runCatching {
                val file = File(path)
                val basePrefix = vaultDir.canonicalPath + File.separator
                if (file.isFile && file.canonicalPath.startsWith(basePrefix)) {
                    file.delete()
                }
            }
        }
    }

    fun clearAll() {
        synchronized(lock) {
            runCatching {
                vaultDir.listFiles()?.forEach { it.delete() }
            }
        }
    }

    fun prune() = synchronized(lock) {
        pruneLocked()
    }

    private fun pruneLocked() {
        runCatching {
            val files = vaultDir.listFiles() ?: return
            val cutoff = System.currentTimeMillis() - TTL_MS
            files.forEach { file ->
                if (!file.isFile || file.lastModified() < cutoff) {
                    file.delete()
                }
            }
            enforceSizeCapLocked()
        }
    }

    private fun enforceSizeCapLocked() {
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
