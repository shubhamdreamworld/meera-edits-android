package com.meera.edits.di

import android.content.Context
import androidx.room.Room
import androidx.work.WorkManager
import com.meera.edits.data.db.AppDatabase
import com.meera.edits.data.db.OutputDao
import com.meera.edits.data.db.ProjectDao
import com.meera.edits.data.db.SourceDao
import com.meera.edits.domain.analysis.Scorer
import com.meera.edits.domain.analysis.TechnicalScorer
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.serialization.json.Json
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object AppModule {
    @Provides @Singleton
    fun db(@ApplicationContext ctx: Context): AppDatabase =
        Room.databaseBuilder(ctx, AppDatabase::class.java, "meera-edits.db").build()

    @Provides fun projectDao(db: AppDatabase): ProjectDao = db.projectDao()
    @Provides fun sourceDao(db: AppDatabase): SourceDao = db.sourceDao()
    @Provides fun outputDao(db: AppDatabase): OutputDao = db.outputDao()

    @Provides @Singleton
    fun json(): Json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    @Provides @Singleton
    fun workManager(@ApplicationContext ctx: Context): WorkManager = WorkManager.getInstance(ctx)

    /**
     * The scorers that run on every candidate. v0.1.0 ships only the technical one; an
     * on-device model is added here (see docs/ARCHITECTURE.md).
     */
    @Provides @Singleton
    fun scorers(): List<@JvmSuppressWildcards Scorer> = listOf(TechnicalScorer)
}
