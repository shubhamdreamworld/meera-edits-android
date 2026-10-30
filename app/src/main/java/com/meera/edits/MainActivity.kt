package com.meera.edits

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.core.content.ContextCompat
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.media3.common.util.UnstableApi
import androidx.navigation.compose.rememberNavController
import com.meera.edits.data.prefs.UserPrefsRepository
import com.meera.edits.data.repo.ProjectRepository
import com.meera.edits.domain.project.ProjectStage
import com.meera.edits.ui.nav.AnalysisRoute
import com.meera.edits.ui.nav.AppNavHost
import com.meera.edits.ui.nav.DoneRoute
import com.meera.edits.ui.nav.RenderRoute
import com.meera.edits.ui.nav.ReviewRoute
import com.meera.edits.ui.theme.AppTheme
import com.meera.edits.work.ResumeScheduler
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import javax.inject.Inject

@UnstableApi
@HiltViewModel
class MainViewModel @Inject constructor(
    private val prefs: UserPrefsRepository,
    private val repo: ProjectRepository,
    private val scheduler: ResumeScheduler,
) : ViewModel() {
    val pendingProject = MutableStateFlow<Long?>(null)
    val ready = MutableStateFlow(false)
    val notificationAsked = MutableStateFlow(true)

    init {
        viewModelScope.launch {
            // Journal recovery: anything still ANALYSING/RENDERING from a killed process is resumed now.
            if (repo.busyProjects().isNotEmpty()) scheduler.armResume()
            notificationAsked.value = prefs.prefs.first().notificationAsked
            ready.value = true
        }
    }

    fun markNotificationAsked() { viewModelScope.launch { prefs.setNotificationAsked(true) } }

    fun onIntent(intent: Intent?) {
        if (intent?.action == MainActivity.ACTION_OPEN_PROJECT) {
            val id = intent.getLongExtra(MainActivity.EXTRA_PROJECT_ID, -1)
            if (id > 0) pendingProject.value = id
        }
    }

    suspend fun routeFor(projectId: Long): Any? {
        val p = repo.get(projectId) ?: return null
        return when (p.stage) {
            ProjectStage.ANALYSING, ProjectStage.CANCELLED, ProjectStage.FAILED -> if (p.previousStage == ProjectStage.RENDERING) RenderRoute(projectId) else AnalysisRoute(projectId)
            ProjectStage.REVIEW -> ReviewRoute(projectId)
            ProjectStage.RENDERING -> RenderRoute(projectId)
            ProjectStage.DONE -> DoneRoute(projectId)
            ProjectStage.NEW -> com.meera.edits.ui.nav.BriefRoute(projectId)
        }
    }
}

@UnstableApi
@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    private val vm: MainViewModel by viewModels()
    private val notificationLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        val splash = installSplashScreen()
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        splash.setKeepOnScreenCondition { !vm.ready.value }
        if (savedInstanceState == null) vm.onIntent(intent)
        setContent {
            AppTheme {
                val navController = rememberNavController()
                AppNavHost(navController)
                val pending by vm.pendingProject.collectAsStateWithLifecycle()
                LaunchedEffect(pending) {
                    val id = pending ?: return@LaunchedEffect
                    vm.routeFor(id)?.let { navController.navigate(it) }
                    vm.pendingProject.value = null
                }
                val asked by vm.notificationAsked.collectAsStateWithLifecycle()
                LaunchedEffect(asked) {
                    if (!asked) {
                        requestNotificationsIfNeeded()
                        vm.markNotificationAsked()
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        vm.onIntent(intent)
    }

    private fun requestNotificationsIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    companion object {
        const val ACTION_OPEN_PROJECT = "com.meera.edits.action.OPEN_PROJECT"
        const val EXTRA_PROJECT_ID = "project_id"
    }
}
