package com.meera.edits.domain.project

/**
 * The journaled life of a project. Every transition is written to Room before the work it
 * names begins, so a process killed mid-stage resumes from the stage and the per-item
 * progress (sources analysed, variants rendered), never from the start.
 */
enum class ProjectStage {
    /** Sources chosen, brief not confirmed. */
    NEW,
    /** Metadata + features per source; `analysedCount` of `sourceCount` done. */
    ANALYSING,
    /** Timeline built; the user may edit. */
    REVIEW,
    /** One variant at a time; finished variants are recorded as they complete. */
    RENDERING,
    DONE,
    FAILED,
    /** Stopped by the user from ANALYSING or RENDERING; resumable. */
    CANCELLED;

    val isBusy: Boolean get() = this == ANALYSING || this == RENDERING
}

/** Pure state machine: which stage a project moves to on each event. Unit-tested; the runner obeys it. */
object ProjectStateMachine {
    sealed class Event {
        data object BriefConfirmed : Event()
        data object SourceAnalysed : Event()
        data object AnalysisComplete : Event()
        data object RenderRequested : Event()
        data object VariantRendered : Event()
        data object AllVariantsRendered : Event()
        data object Cancel : Event()
        data class Fail(val message: String) : Event()
        data object Resume : Event()
        data object BackToReview : Event()
    }

    data class State(
        val stage: ProjectStage,
        val sourceCount: Int = 0,
        val analysedCount: Int = 0,
        val variantCount: Int = 0,
        val renderedCount: Int = 0,
        val error: String? = null,
        /** The stage CANCELLED/FAILED came from, so Resume knows where to go back to. */
        val previousStage: ProjectStage? = null,
    )

    fun next(state: State, event: Event): State = when (event) {
        Event.BriefConfirmed -> if (state.stage == ProjectStage.NEW || state.stage == ProjectStage.REVIEW || state.stage == ProjectStage.DONE || state.stage == ProjectStage.CANCELLED || state.stage == ProjectStage.FAILED) {
            state.copy(stage = ProjectStage.ANALYSING, analysedCount = 0, renderedCount = 0, error = null, previousStage = null)
        } else state
        Event.SourceAnalysed -> if (state.stage == ProjectStage.ANALYSING) state.copy(analysedCount = minOf(state.sourceCount, state.analysedCount + 1)) else state
        Event.AnalysisComplete -> if (state.stage == ProjectStage.ANALYSING) state.copy(stage = ProjectStage.REVIEW, analysedCount = state.sourceCount) else state
        Event.RenderRequested -> if (state.stage == ProjectStage.REVIEW || state.stage == ProjectStage.DONE) state.copy(stage = ProjectStage.RENDERING, renderedCount = 0, error = null, previousStage = null) else state
        Event.VariantRendered -> if (state.stage == ProjectStage.RENDERING) state.copy(renderedCount = minOf(state.variantCount, state.renderedCount + 1)) else state
        Event.AllVariantsRendered -> if (state.stage == ProjectStage.RENDERING) state.copy(stage = ProjectStage.DONE, renderedCount = state.variantCount) else state
        Event.Cancel -> if (state.stage.isBusy) state.copy(stage = ProjectStage.CANCELLED, previousStage = state.stage) else state
        is Event.Fail -> if (state.stage.isBusy) state.copy(stage = ProjectStage.FAILED, error = event.message, previousStage = state.stage) else state
        Event.Resume -> when (state.stage) {
            ProjectStage.CANCELLED, ProjectStage.FAILED -> state.copy(stage = state.previousStage ?: ProjectStage.ANALYSING, error = null, previousStage = null)
            else -> state
        }
        Event.BackToReview -> if (state.stage == ProjectStage.DONE || state.stage == ProjectStage.FAILED || state.stage == ProjectStage.CANCELLED) state.copy(stage = ProjectStage.REVIEW, error = null, previousStage = null) else state
    }

    /** What a resumed run must still do, given the journal. */
    fun remainingWork(state: State): String = when (state.stage) {
        ProjectStage.ANALYSING -> "analyse sources ${state.analysedCount} to ${state.sourceCount}"
        ProjectStage.RENDERING -> "render variants ${state.renderedCount} to ${state.variantCount}"
        else -> "nothing"
    }
}
