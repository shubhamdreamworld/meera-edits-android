package com.meera.edits.ui.nav

import kotlinx.serialization.Serializable

@Serializable object HomeRoute
@Serializable data class BriefRoute(val projectId: Long)
@Serializable data class AnalysisRoute(val projectId: Long)
@Serializable data class ReviewRoute(val projectId: Long)
@Serializable data class RenderRoute(val projectId: Long)
@Serializable data class DoneRoute(val projectId: Long)
@Serializable object SelfTestRoute
