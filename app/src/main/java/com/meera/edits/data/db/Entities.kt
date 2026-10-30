package com.meera.edits.data.db

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.meera.edits.domain.project.ProjectStage

/**
 * The project journal. JSON columns hold the domain lists (kotlinx.serialization) so the
 * schema stays small; `stage`, counts and per-item rows are what a resumed run reads first.
 */
@Entity(tableName = "projects")
data class ProjectEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val createdAt: Long,
    val updatedAt: Long,
    val stage: ProjectStage = ProjectStage.NEW,
    val previousStage: ProjectStage? = null,
    val briefJson: String = "{}",
    val sourceCount: Int = 0,
    val analysedCount: Int = 0,
    val variantCount: Int = 0,
    val renderedCount: Int = 0,
    val currentItem: String = "",
    /** 0..1000 progress inside the current item (a render variant). */
    val itemProgress: Int = 0,
    val error: String? = null,
    /** Reviewed film timeline (List<Clip>). */
    val timelineJson: String = "[]",
    /** Skipped clips with skipReason (List<Clip>). */
    val rejectedJson: String = "[]",
    /** Ids the user removed in review; the Reel cut avoids them. */
    val removedIdsJson: String = "[]",
    val totalFootageSeconds: Double = 0.0,
)

@Entity(
    tableName = "sources",
    indices = [Index("projectId")],
)
data class SourceEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val projectId: Long,
    val sourceIndex: Int,
    val uri: String,
    val name: String,
    val sizeBytes: Long = 0,
    /** SourceVideo JSON once metadata has been read; null before. */
    val metadataJson: String? = null,
    /** True once features + candidates were written to disk. */
    val analysed: Boolean = false,
    /** Scored candidates (List<Clip>) for this source; built during analysis. */
    val candidatesJson: String = "[]",
    val thumbnailPath: String? = null,
    val error: String? = null,
)

@Entity(
    tableName = "outputs",
    indices = [Index("projectId")],
)
data class OutputEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val projectId: Long,
    val variant: String,
    val state: OutputState = OutputState.PENDING,
    val contentUri: String? = null,
    val displayName: String = "",
    val durationMs: Long = 0,
    val width: Int = 0,
    val height: Int = 0,
    val sizeBytes: Long = 0,
    val hasVideo: Boolean = false,
    val hasAudio: Boolean = false,
    val verified: Boolean = false,
    val bpm: Double = 0.0,
    val error: String? = null,
    val finishedAt: Long = 0,
)

enum class OutputState { PENDING, RENDERING, DONE, FAILED }
