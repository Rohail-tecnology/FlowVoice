package com.flowvoice.app.data.local

import androidx.room.Database
import androidx.room.RoomDatabase

@Database(
    entities = [TranscriptEntity::class],
    version = 2,
    exportSchema = false
)
abstract class FlowVoiceDatabase : RoomDatabase() {
    abstract fun transcriptDao(): TranscriptDao
}
