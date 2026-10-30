package com.meera.edits.data.repo

import com.meera.edits.data.db.OutputDao
import com.meera.edits.data.db.OutputEntity
import com.meera.edits.data.db.ProjectDao
import com.meera.edits.data.db.ProjectEntity
import com.meera.edits.data.db.SourceDao
import com.meera.edits.data.db.SourceEntity
import com.meera.edits.domain.model.Brief
import com.meera.edits.domain.model.Clip
import com.meera.edits.domain.model.SourceVideo
import com.meera.edits.domain.project.ProjectStage
import com.meera.edits.domain.project.ProjectStateMachine
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

/** All reads and journal writes for projects. The state machine decides every stage change. */
@Singleton
class ProjectRepository @Inject constructor(
    private val projects: ProjectDao,
    private val sources: SourceDao,
    private val outputs: OutputDao,
    private val features: FeatureStore,
    private val json: Json,
) {
    private val clipList = ListSerializer(Clip.serializer())
    private val stringList = ListSerializer(String.serializer())

    val all: Flow<List<ProjectEntity>> = projects.observeAll()
    fun observe(id: Long): Flow<ProjectEntity?> = projects.observe(id)
    fun observeSources(id: Long): Flow<List<SourceEntity>> = sources.observeForProject(id)
    fun observeOutputs(id: Long): Flow<List<OutputEntity>> = outputs.observeForProject(id)

    suspend fun get(id: Long): ProjectEntity? = projects.get(id)
    suspend fun sourcesOf(id: Long): List<SourceEntity> = sources.forProject(id)
    suspend fun outputsOf(id: Long): List<OutputEntity> = outputs.forProject(id)

    fun brief(p: ProjectEntity): Brief = runCatching { json.decodeFromString(Brief.serializer(), p.briefJson) }.getOrDefault(Brief())
    fun timeline(p: ProjectEntity): List<Clip> = runCatching { json.decodeFromString(clipList, p.timelineJson) }.getOrDefault(emptyList())
    fun rejected(p: ProjectEntity): List<Clip> = runCatching { json.decodeFromString(clipList, p.rejectedJson) }.getOrDefault(emptyList())
    fun removedIds(p: ProjectEntity): Set<String> = runCatching { json.decodeFromString(stringList, p.removedIdsJson) }.getOrDefault(emptyList()).toSet()
    fun metadata(s: SourceEntity): SourceVideo? = s.metadataJson?.let { runCatching { json.decodeFromString(SourceVideo.serializer(), it) }.getOrNull() }
    fun candidates(s: SourceEntity): List<Clip> = runCatching { json.decodeFromString(clipList, s.candidatesJson) }.getOrDefault(emptyList())

    fun state(p: ProjectEntity) = ProjectStateMachine.State(p.stage, p.sourceCount, p.analysedCount, p.variantCount, p.renderedCount, p.error, p.previousStage)

    private fun ProjectEntity.with(s: ProjectStateMachine.State) = copy(
        stage = s.stage, sourceCount = s.sourceCount, analysedCount = s.analysedCount, variantCount = s.variantCount,
        renderedCount = s.renderedCount, error = s.error, previousStage = s.previousStage, updatedAt = System.currentTimeMillis(),
    )

    suspend fun create(name: String, picked: List<Pair<String, String>>, sizes: List<Long>): Long {
        val now = System.currentTimeMillis()
        val id = projects.insert(ProjectEntity(name = name, createdAt = now, updatedAt = now, sourceCount = picked.size))
        sources.insertAll(picked.mapIndexed { i, (uri, displayName) -> SourceEntity(projectId = id, sourceIndex = i, uri = uri, name = displayName, sizeBytes = sizes.getOrElse(i) { 0L }) })
        return id
    }

    suspend fun apply(id: Long, event: ProjectStateMachine.Event): ProjectEntity? {
        val p = projects.get(id) ?: return null
        val next = ProjectStateMachine.next(state(p), event)
        val updated = p.with(next)
        projects.update(updated)
        return updated
    }

    suspend fun confirmBrief(id: Long, brief: Brief) {
        val p = projects.get(id) ?: return
        val next = ProjectStateMachine.next(state(p), ProjectStateMachine.Event.BriefConfirmed)
        projects.update(p.with(next).copy(briefJson = json.encodeToString(Brief.serializer(), brief), name = brief.name.ifBlank { p.name }, timelineJson = "[]", rejectedJson = "[]", removedIdsJson = "[]", currentItem = "", itemProgress = 0))
        // A new analysis invalidates old candidates but keeps metadata where already read.
        sources.forProject(id).forEach { s -> sources.update(s.copy(analysed = false, candidatesJson = "[]", error = null)) }
        outputs.deleteForProject(id)
    }

    suspend fun saveMetadata(source: SourceEntity, video: SourceVideo?, error: String?) {
        sources.update(source.copy(metadataJson = video?.let { json.encodeToString(SourceVideo.serializer(), it) }, error = error))
    }

    suspend fun saveAnalysed(source: SourceEntity, candidates: List<Clip>, thumbnailPath: String?) {
        sources.update(source.copy(analysed = true, candidatesJson = json.encodeToString(clipList, candidates), thumbnailPath = thumbnailPath, error = null))
    }

    suspend fun saveSourceError(source: SourceEntity, error: String) {
        sources.update(source.copy(analysed = true, candidatesJson = "[]", error = error))
    }

    suspend fun setProgress(id: Long, item: String, progress: Int) = projects.setProgress(id, item, progress, System.currentTimeMillis())

    suspend fun saveTimeline(id: Long, kept: List<Clip>, rejected: List<Clip>, removedIds: Set<String>, totalFootage: Double? = null) {
        val p = projects.get(id) ?: return
        projects.update(
            p.copy(
                timelineJson = json.encodeToString(clipList, kept),
                rejectedJson = json.encodeToString(clipList, rejected),
                removedIdsJson = json.encodeToString(stringList, removedIds.toList()),
                totalFootageSeconds = totalFootage ?: p.totalFootageSeconds,
                updatedAt = System.currentTimeMillis(),
            ),
        )
    }

    suspend fun resetOutputs(id: Long, variants: List<String>) {
        outputs.deleteForProject(id)
        variants.forEach { outputs.insert(OutputEntity(projectId = id, variant = it)) }
        val p = projects.get(id) ?: return
        projects.update(p.copy(variantCount = variants.size, renderedCount = 0, updatedAt = System.currentTimeMillis()))
    }

    suspend fun updateOutput(output: OutputEntity) = outputs.update(output)

    suspend fun busyProjects(): List<ProjectEntity> = projects.inStages(listOf(ProjectStage.ANALYSING, ProjectStage.RENDERING))

    suspend fun delete(id: Long) {
        outputs.deleteForProject(id)
        sources.deleteForProject(id)
        projects.delete(id)
        features.deleteProject(id)
    }
}
