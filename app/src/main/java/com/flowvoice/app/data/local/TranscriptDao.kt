package com.flowvoice.app.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface TranscriptDao {
    @Query("SELECT * FROM transcripts ORDER BY createdAtMillis DESC")
    fun observeAll(): Flow<List<TranscriptEntity>>

    @Insert
    suspend fun insert(entity: TranscriptEntity): Long

    @Update
    suspend fun updateEntity(entity: TranscriptEntity)

    @Query("UPDATE transcripts SET text = :text, toneLabel = :toneLabel WHERE id = :id")
    suspend fun updateText(id: Long, text: String, toneLabel: String)

    @Query("SELECT audioPath FROM transcripts WHERE id = :id")
    suspend fun getAudioPath(id: Long): String?

    @Query("DELETE FROM transcripts WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("SELECT audioPath FROM transcripts WHERE createdAtMillis < :cutoffMillis AND audioPath IS NOT NULL")
    suspend fun getAudioPathsOlderThan(cutoffMillis: Long): List<String>

    @Query("DELETE FROM transcripts WHERE createdAtMillis < :cutoffMillis")
    suspend fun deleteOlderThan(cutoffMillis: Long): Int

    @Query("DELETE FROM transcripts")
    suspend fun deleteAll()
}
