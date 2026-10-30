package com.meera.edits.work

import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.hilt.work.HiltWorker
import androidx.media3.common.util.UnstableApi
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.meera.edits.data.repo.ProjectRepository
import com.meera.edits.engine.PipelineNotifier
import com.meera.edits.engine.PipelineRunner
import com.meera.edits.engine.PipelineService
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Picks an interrupted project up again. Enqueued (unique, KEEP) whenever a stage starts and
 * re-run by WorkManager after process death. It waits while the service is working; when the
 * service is gone and the journal still says ANALYSING or RENDERING, it runs the remaining
 * work itself as a long-running foreground worker.
 */
@UnstableApi
@HiltWorker
class ResumeWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val runner: PipelineRunner,
    private val repo: ProjectRepository,
    private val notifier: PipelineNotifier,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        try {
            // Give a live service time to finish; poll the journal.
            var waited = 0
            while (runner.isRunning && waited < 12 * 60 * 60) {
                delay(5_000)
                waited += 5
            }
            val busy = repo.busyProjects()
            if (busy.isEmpty()) return Result.success()
            notifier.ensureChannels()
            for (project in busy) {
                runCatching { setForeground(foregroundInfo(project.id)) }
                runner.run(project.id)
                val after = repo.get(project.id)
                if (after?.stage == com.meera.edits.domain.project.ProjectStage.DONE) notifier.postDone(project.id)
                if (after?.stage == com.meera.edits.domain.project.ProjectStage.FAILED) notifier.postFailed(after.error ?: "", project.id)
            }
            return Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return if (runAttemptCount < 3) Result.retry() else Result.failure()
        }
    }

    private fun foregroundInfo(projectId: Long): ForegroundInfo {
        val cancel = Intent(applicationContext, PipelineService::class.java).apply {
            action = PipelineService.ACTION_CANCEL
            putExtra(PipelineService.EXTRA_PROJECT_ID, projectId)
        }
        val pending = android.app.PendingIntent.getService(applicationContext, 77, cancel, android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE)
        val n = notifier.buildProgress(null, pending, projectId)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val type = if (Build.VERSION.SDK_INT >= 35) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING else ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            ForegroundInfo(PipelineNotifier.PROGRESS_ID, n, type)
        } else ForegroundInfo(PipelineNotifier.PROGRESS_ID, n)
    }
}

/** Starts the stage service from the UI and keeps the resume job armed. */
@UnstableApi
@Singleton
class ResumeScheduler @Inject constructor(private val workManager: WorkManager) {

    fun startStage(context: Context, projectId: Long) {
        try {
            val intent = Intent(context, PipelineService::class.java).apply { putExtra(PipelineService.EXTRA_PROJECT_ID, projectId) }
            ContextCompat.startForegroundService(context, intent)
        } catch (e: Exception) {
            // Background start restriction: the resume job below will run it as a foreground worker.
        }
        armResume()
    }

    fun armResume() {
        workManager.enqueueUniqueWork(
            RESUME, ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<ResumeWorker>().setInitialDelay(20, TimeUnit.SECONDS).build(),
        )
    }

    fun cancelResume() = workManager.cancelUniqueWork(RESUME)

    fun cancelStage(context: Context, projectId: Long) {
        val intent = Intent(context, PipelineService::class.java).apply {
            action = PipelineService.ACTION_CANCEL
            putExtra(PipelineService.EXTRA_PROJECT_ID, projectId)
        }
        try {
            ContextCompat.startForegroundService(context, intent)
        } catch (e: Exception) {
            // Service not running; nothing to cancel.
        }
        cancelResume()
    }

    companion object {
        const val RESUME = "resume_project"
    }
}
