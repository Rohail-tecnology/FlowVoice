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
            val dest = File(vaultDir, "$REPLAY_PREFIX${System.currentTimeMillis()}.wav")
            sourceWav.copyTo(dest, overwrite = true)
            enforceReplaySizeCapLocked()
            dest.absolutePath.takeIf { dest.exists() }
        }.getOrNull()
    }

    /** Saves an untranscribed offline recording protected from normal 24h replay cleanup. */
    fun savePendingClip(sourceWav: File): String? = synchronized(lock) {
        if (!sourceWav.exists() || sourceWav.length() <= 44L) return null
        return@synchronized runCatching {
            if (!vaultDir.exists()) vaultDir.mkdirs()
            prunePendingLocked()
            val dest = File(vaultDir, "$PENDING_PREFIX${System.currentTimeMillis()}.wav")
            sourceWav.copyTo(dest, overwrite = true)
            enforcePendingSizeCapLocked()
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

    /** Clears opt-in replay clips while keeping untranscribed pending offline recordings safe. */
    fun clearReplayClipsOnly() {
        synchronized(lock) {
            runCatching {
                vaultDir.listFiles { f -> f.name.startsWith(REPLAY_PREFIX) }?.forEach { it.delete() }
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
        prunePendingLocked()
    }

    private fun pruneLocked() {
        runCatching {
            val files = vaultDir.listFiles { f -> f.name.startsWith(REPLAY_PREFIX) } ?: return
            val cutoff = System.currentTimeMillis() - TTL_MS
            files.forEach { file ->
                if (!file.isFile || file.lastModified() < cutoff) {
                    file.delete()
                }
            }
            enforceReplaySizeCapLocked()
        }
    }

    private fun prunePendingLocked() {
        runCatching {
            val files = vaultDir.listFiles { f -> f.name.startsWith(PENDING_PREFIX) } ?: return
            val cutoff = System.currentTimeMillis() - PENDING_TTL_MS
            files.forEach { file ->
                if (!file.isFile || file.lastModified() < cutoff) {
                    file.delete()
                }
            }
            enforcePendingSizeCapLocked()
        }
    }

    private fun enforceReplaySizeCapLocked() {
        val files = vaultDir.listFiles { f -> f.isFile && f.name.startsWith(REPLAY_PREFIX) }
            ?.sortedBy { it.lastModified() } ?: return
        var totalBytes = files.sumOf { it.length() }
        for (file in files) {
            if (totalBytes <= MAX_TOTAL_BYTES) break
            val len = file.length()
            if (file.delete()) totalBytes -= len
        }
    }

    private fun enforcePendingSizeCapLocked() {
        val files = vaultDir.listFiles { f -> f.isFile && f.name.startsWith(PENDING_PREFIX) }
            ?.sortedBy { it.lastModified() } ?: return
        var totalBytes = files.sumOf { it.length() }
        for (file in files) {
            if (totalBytes <= MAX_PENDING_BYTES) break
            val len = file.length()
            if (file.delete()) totalBytes -= len
        }
    }

    private companion object {
        const val DIR_NAME = "audio_replay"
        const val REPLAY_PREFIX = "clip_"
        const val PENDING_PREFIX = "pending_"
        const val TTL_MS = 24L * 60L * 60L * 1000L
        const val PENDING_TTL_MS = 30L * 24L * 60L * 60L * 1000L
        const val MAX_TOTAL_BYTES = 20L * 1024L * 1024L
        const val MAX_PENDING_BYTES = 30L * 1024L * 1024L
    }
}
