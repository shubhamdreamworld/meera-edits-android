package com.meera.edits.ui.nav

import androidx.compose.runtime.Composable
import androidx.media3.common.util.UnstableApi
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.toRoute
import com.meera.edits.ui.analysis.AnalysisScreen
import com.meera.edits.ui.brief.BriefScreen
import com.meera.edits.ui.done.DoneScreen
import com.meera.edits.ui.home.HomeScreen
import com.meera.edits.ui.render.RenderScreen
import com.meera.edits.ui.review.ReviewScreen
import com.meera.edits.ui.selftest.SelfTestScreen

@UnstableApi
@Composable
fun AppNavHost(navController: NavHostController) {
    NavHost(navController = navController, startDestination = HomeRoute) {
        composable<HomeRoute> {
            HomeScreen(
                onOpenBrief = { navController.navigate(BriefRoute(it)) },
                onOpenAnalysis = { navController.navigate(AnalysisRoute(it)) },
                onOpenReview = { navController.navigate(ReviewRoute(it)) },
                onOpenRender = { navController.navigate(RenderRoute(it)) },
                onOpenDone = { navController.navigate(DoneRoute(it)) },
                onSelfTest = { navController.navigate(SelfTestRoute) },
            )
        }
        composable<BriefRoute> { entry ->
            val route = entry.toRoute<BriefRoute>()
            BriefScreen(onBack = { navController.popBackStack() }, onStarted = {
                navController.navigate(AnalysisRoute(route.projectId)) { popUpTo(HomeRoute) }
            })
        }
        composable<AnalysisRoute> { entry ->
            val route = entry.toRoute<AnalysisRoute>()
            AnalysisScreen(onBack = { navController.popBackStack() }, onReview = {
                navController.navigate(ReviewRoute(route.projectId)) { popUpTo(HomeRoute) }
            })
        }
        composable<ReviewRoute> { entry ->
            val route = entry.toRoute<ReviewRoute>()
            ReviewScreen(onBack = { navController.popBackStack() }, onRender = {
                navController.navigate(RenderRoute(route.projectId)) { popUpTo(HomeRoute) }
            })
        }
        composable<RenderRoute> { entry ->
            val route = entry.toRoute<RenderRoute>()
            RenderScreen(
                onBack = { navController.popBackStack() },
                onDone = { navController.navigate(DoneRoute(route.projectId)) { popUpTo(HomeRoute) } },
                onReview = { navController.navigate(ReviewRoute(route.projectId)) { popUpTo(HomeRoute) } },
            )
        }
        composable<DoneRoute> { entry ->
            val route = entry.toRoute<DoneRoute>()
            DoneScreen(
                onHome = { navController.popBackStack(HomeRoute, inclusive = false) },
                onReview = { navController.navigate(ReviewRoute(route.projectId)) { popUpTo(HomeRoute) } },
                onRender = { navController.navigate(RenderRoute(route.projectId)) { popUpTo(HomeRoute) } },
            )
        }
        composable<SelfTestRoute> { SelfTestScreen(onBack = { navController.popBackStack() }) }
    }
}
