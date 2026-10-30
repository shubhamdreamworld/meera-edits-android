package com.meera.edits.engine

import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.ServiceCompat
import androidx.media3.common.util.UnstableApi
import com.meera.edits.data.repo.ProjectRepository
import com.meera.edits.domain.project.ProjectStage
import com.meera.edits.domain.project.ProjectStateMachine.Event
import com.meera.edits.work.ResumeScheduler
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Foreground service that runs the analysis or render stage of one project with a progress
 * notification and a Cancel action. `mediaProcessing` type on Android 15+, `dataSync` before.
 * Started from user actions; the WorkManager job (ResumeWorker) covers restarts after a kill.
 */
@UnstableApi
@AndroidEntryPoint
class PipelineService : Service() {

    @Inject lateinit var runner: PipelineRunner
    @Inject lateinit var repo: ProjectRepository
    @Inject lateinit var notifier: PipelineNotifier
    @Inject lateinit var scheduler: ResumeScheduler

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null
    private var projectId: Long = -1
    private var inForeground = false
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onCreate() {
        super.onCreate()
        notifier.ensureChannels()
        startInForeground()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!inForeground) {
            // Foreground start refused: leave the journal as it is; ResumeWorker or the next launch picks it up.
            stopSelf()
            return START_NOT_STICKY
        }
        val id = intent?.getLongExtra(EXTRA_PROJECT_ID, -1) ?: -1
        if (intent?.action == ACTION_CANCEL) {
            cancel(id)
            return START_NOT_STICKY
        }
        if (id > 0 && (job?.isActive != true)) {
            projectId = id
            job = scope.launch { runProject(id) }
        }
        return START_NOT_STICKY
    }

    private fun startInForeground() {
        val notification = notifier.buildProgress(null, cancelIntent(-1), -1)
        try {
            val type = if (Build.VERSION.SDK_INT >= 35) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING else ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            ServiceCompat.startForeground(this, PipelineNotifier.PROGRESS_ID, notification, type)
            inForeground = true
            val pm = getSystemService(PowerManager::class.java)
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "meera:pipeline").apply { setReferenceCounted(false); acquire(6 * 60 * 60 * 1000L) }
        } catch (e: Exception) {
            inForeground = false
        }
    }

    private suspend fun runProject(id: Long) {
        val progressJob = scope.launch {
            runner.progress.collectLatest { p ->
                if (p != null && p.projectId == id) notifier.postProgress(notifier.buildProgress(p, cancelIntent(id), id))
            }
        }
        try {
            runner.run(id)
            val project = repo.get(id)
            when (project?.stage) {
                ProjectStage.DONE -> notifier.postDone(id)
                ProjectStage.FAILED -> notifier.postFailed(project.error ?: "", id)
                else -> Unit
            }
            if (project?.stage?.isBusy != true) scheduler.cancelResume()
        } catch (e: CancellationException) {
            // Stopped; the journal says where.
        } catch (e: Exception) {
            notifier.postFailed(e.message ?: "", id)
        } finally {
            progressJob.cancel()
            stopSelf()
        }
    }

    private fun cancel(id: Long) {
        scope.launch {
            job?.cancel()
            job?.join()
            if (id > 0) repo.apply(id, Event.Cancel) else if (projectId > 0) repo.apply(projectId, Event.Cancel)
            scheduler.cancelResume()
            stopSelf()
        }
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        // Android 15: the time budget is exhausted. The journal is already persisted per item; stop now
        // and let the user (or WorkManager) carry on from the recorded stage.
        scope.launch {
            job?.cancel()
            job?.join()
            if (projectId > 0) notifier.postTimeout(projectId)
            stopSelf()
        }
    }

    override fun onDestroy() {
        runCatching { wakeLock?.release() }
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun cancelIntent(id: Long): PendingIntent {
        val intent = Intent(this, PipelineService::class.java).apply {
            action = ACTION_CANCEL
            putExtra(EXTRA_PROJECT_ID, id)
        }
        return PendingIntent.getService(this, (id % Int.MAX_VALUE).toInt() + 10, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    companion object {
        const val ACTION_CANCEL = "com.meera.edits.action.CANCEL"
        const val EXTRA_PROJECT_ID = "project_id"
    }
}
