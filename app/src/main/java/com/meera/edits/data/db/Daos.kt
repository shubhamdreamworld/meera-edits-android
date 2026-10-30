package com.meera.edits.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import com.meera.edits.domain.project.ProjectStage
import kotlinx.coroutines.flow.Flow

@Dao
interface ProjectDao {
    @Insert suspend fun insert(project: ProjectEntity): Long
    @Update suspend fun update(project: ProjectEntity)
    @Query("SELECT * FROM projects WHERE id = :id") suspend fun get(id: Long): ProjectEntity?
    @Query("SELECT * FROM projects WHERE id = :id") fun observe(id: Long): Flow<ProjectEntity?>
    @Query("SELECT * FROM projects ORDER BY updatedAt DESC") fun observeAll(): Flow<List<ProjectEntity>>
    @Query("SELECT * FROM projects WHERE stage IN (:stages) ORDER BY updatedAt DESC") suspend fun inStages(stages: List<ProjectStage>): List<ProjectEntity>
    @Query("DELETE FROM projects WHERE id = :id") suspend fun delete(id: Long)
    @Query("UPDATE projects SET currentItem = :item, itemProgress = :progress, updatedAt = :now WHERE id = :id")
    suspend fun setProgress(id: Long, item: String, progress: Int, now: Long)
}

@Dao
interface SourceDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun insertAll(sources: List<SourceEntity>)
    @Update suspend fun update(source: SourceEntity)
    @Query("SELECT * FROM sources WHERE projectId = :projectId ORDER BY sourceIndex") suspend fun forProject(projectId: Long): List<SourceEntity>
    @Query("SELECT * FROM sources WHERE projectId = :projectId ORDER BY sourceIndex") fun observeForProject(projectId: Long): Flow<List<SourceEntity>>
    @Query("DELETE FROM sources WHERE projectId = :projectId") suspend fun deleteForProject(projectId: Long)
}

@Dao
interface OutputDao {
    @Insert suspend fun insert(output: OutputEntity): Long
    @Update suspend fun update(output: OutputEntity)
    @Query("SELECT * FROM outputs WHERE projectId = :projectId ORDER BY id") suspend fun forProject(projectId: Long): List<OutputEntity>
    @Query("SELECT * FROM outputs WHERE projectId = :projectId ORDER BY id") fun observeForProject(projectId: Long): Flow<List<OutputEntity>>
    @Query("DELETE FROM outputs WHERE projectId = :projectId") suspend fun deleteForProject(projectId: Long)
}
