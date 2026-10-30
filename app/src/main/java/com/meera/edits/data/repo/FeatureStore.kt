package com.meera.edits.data.repo

import android.content.Context
import com.meera.edits.domain.model.SourceFeatures
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Per-source feature series and thumbnails live as files under the app's private storage
 * (`files/projects/<id>/`), never in the database and never anywhere another app can read.
 */
@Singleton
class FeatureStore @Inject constructor(@ApplicationContext private val context: Context, private val json: Json) {

    fun projectDir(projectId: Long): File = File(context.filesDir, "projects/$projectId").apply { mkdirs() }

    fun featuresFile(projectId: Long, sourceIndex: Int): File = File(projectDir(projectId), "features-$sourceIndex.json")

    fun thumbnailFile(projectId: Long, sourceIndex: Int, tag: String): File = File(projectDir(projectId), "thumb-$sourceIndex-$tag.jpg")

    fun renderDir(projectId: Long): File = File(context.cacheDir, "render/$projectId").apply { mkdirs() }

    suspend fun save(projectId: Long, sourceIndex: Int, features: SourceFeatures) = withContext(Dispatchers.IO) {
        val tmp = File(featuresFile(projectId, sourceIndex).path + ".part")
        tmp.writeText(json.encodeToString(SourceFeatures.serializer(), features))
        if (!tmp.renameTo(featuresFile(projectId, sourceIndex))) {
            featuresFile(projectId, sourceIndex).writeText(tmp.readText())
            tmp.delete()
        }
    }

    suspend fun load(projectId: Long, sourceIndex: Int): SourceFeatures? = withContext(Dispatchers.IO) {
        val f = featuresFile(projectId, sourceIndex)
        if (!f.exists()) null else runCatching { json.decodeFromString(SourceFeatures.serializer(), f.readText()) }.getOrNull()
    }

    suspend fun deleteProject(projectId: Long) = withContext(Dispatchers.IO) {
        projectDir(projectId).deleteRecursively()
        renderDir(projectId).deleteRecursively()
    }
}
