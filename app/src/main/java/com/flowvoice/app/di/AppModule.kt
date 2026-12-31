package com.flowvoice.app.di

import android.content.Context
import androidx.room.Room
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.flowvoice.app.data.local.FlowVoiceDatabase
import com.flowvoice.app.data.local.TranscriptDao
import com.flowvoice.app.data.repository.DefaultTranscriptionRepository
import com.flowvoice.app.domain.repository.TranscriptionRepository
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit
import javax.inject.Singleton

private val MIGRATION_2_3 = object : Migration(2, 3) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE transcripts ADD COLUMN rawText TEXT")
        db.execSQL("ALTER TABLE transcripts ADD COLUMN sttModelLabel TEXT")
        db.execSQL("ALTER TABLE transcripts ADD COLUMN polishModelLabel TEXT")
        db.execSQL("ALTER TABLE transcripts ADD COLUMN avgLogProb REAL")
        db.execSQL("ALTER TABLE transcripts ADD COLUMN sttMillis INTEGER")
        db.execSQL("ALTER TABLE transcripts ADD COLUMN polishMillis INTEGER")
    }
}

private val MIGRATION_3_4 = object : Migration(3, 4) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE transcripts ADD COLUMN audioPath TEXT")
    }
}

@Module
@InstallIn(SingletonComponent::class)
object AppModule {

    @Provides
    @Singleton
    fun provideOkHttpClient(): OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .callTimeout(75, TimeUnit.SECONDS)
        // Intentionally no HTTP body/header logging interceptor to protect API keys and transcripts.
        .build()

    @Provides
    @Singleton
    fun provideDatabase(@ApplicationContext context: Context): FlowVoiceDatabase =
        Room.databaseBuilder(
            context,
            FlowVoiceDatabase::class.java,
            "flowvoice.db"
        ).addMigrations(MIGRATION_2_3, MIGRATION_3_4)
            .fallbackToDestructiveMigration()
            .build()

    @Provides
    fun provideTranscriptDao(database: FlowVoiceDatabase): TranscriptDao =
        database.transcriptDao()
}

@Module
@InstallIn(SingletonComponent::class)
abstract class RepositoryModule {
    @Binds
    @Singleton
    abstract fun bindTranscriptionRepository(
        impl: DefaultTranscriptionRepository
    ): TranscriptionRepository
}
