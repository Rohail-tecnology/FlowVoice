package com.flowvoice.app.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey
import com.flowvoice.app.domain.model.ToneMode
import com.flowvoice.app.domain.model.Transcript

@Entity(tableName = "transcripts")
data class TranscriptEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val text: String,
    val language: String?,
    val durationSeconds: Double?,
    val createdAtMillis: Long,
    val toneLabel: String = ToneMode.CLEAN.label
)

fun TranscriptEntity.toDomain(): Transcript = Transcript(
    id = id,
    text = text,
    language = language,
    durationSeconds = durationSeconds,
    createdAtMillis = createdAtMillis,
    toneLabel = toneLabel
)
