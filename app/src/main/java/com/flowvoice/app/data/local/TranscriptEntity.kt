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
    val toneLabel: String = ToneMode.CLEAN.label,
    val rawText: String? = null,
    val sttModelLabel: String? = null,
    val polishModelLabel: String? = null,
    val avgLogProb: Double? = null,
    val sttMillis: Long? = null,
    val polishMillis: Long? = null,
    val audioPath: String? = null
)

fun TranscriptEntity.toDomain(): Transcript = Transcript(
    id = id,
    text = text,
    language = language,
    durationSeconds = durationSeconds,
    createdAtMillis = createdAtMillis,
    toneLabel = toneLabel,
    rawText = rawText,
    sttModelLabel = sttModelLabel,
    polishModelLabel = polishModelLabel,
    avgLogProb = avgLogProb,
    sttMillis = sttMillis,
    polishMillis = polishMillis,
    audioPath = audioPath
)
