package com.flowvoice.app.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface TranscriptDao {
    @Query("SELECT * FROM transcripts ORDER BY createdAtMillis DESC")
    fun observeAll(): Flow<List<TranscriptEntity>>

    @Insert
    suspend fun insert(entity: TranscriptEntity): Long

    @Query("UPDATE transcripts SET text = :text, toneLabel = :toneLabel WHERE id = :id")
    suspend fun updateText(id: Long, text: String, toneLabel: String)

    @Query("SELECT audioPath FROM transcripts WHERE id = :id")
    suspend fun getAudioPath(id: Long): String?

    @Query("DELETE FROM transcripts WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM transcripts")
    suspend fun deleteAll()
}
