package com.flowvoice.app.di

import android.content.Context
import androidx.room.Room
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
        ).fallbackToDestructiveMigration()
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
