package com.englishcoach.app.feature.exam

import com.englishcoach.app.core.model.MonotonicClock

sealed interface ExamFlowState {
    data object Idle : ExamFlowState
    data class PresentingStimulus(
        val itemIndex: Int,
        val remainingSharedReadMs: Long,
        val deadlineMs: Long
    ) : ExamFlowState

    data class PlayingPromptAudio(
        val itemIndex: Int,
        val playIndex: Int,
        val totalPlays: Int
    ) : ExamFlowState

    data class Preparing(
        val itemIndex: Int,
        val deadlineMs: Long
    ) : ExamFlowState

    data class Recording(
        val itemIndex: Int,
        val attemptId: String,
        val started: Boolean,
        val deadlineMs: Long,
        val hapticSentAt5s: Boolean = false
    ) : ExamFlowState

    data class FinalizingAudio(
        val itemIndex: Int,
        val attemptId: String
    ) : ExamFlowState

    data class Interrupted(
        val itemIndex: Int,
        val attemptId: String?,
        val reason: String
    ) : ExamFlowState

    data class NextItem(val nextIndex: Int) : ExamFlowState
    data object CompletedSession : ExamFlowState
    data class AbortedSession(val reason: String) : ExamFlowState
}

sealed interface ExamReducerAction {
    data object StartSession : ExamReducerAction
    data class BeginItem(val index: Int) : ExamReducerAction
    data object SharedReadExpiredOrSkipped : ExamReducerAction
    data class PromptPlaybackFinished(val playIndex: Int) : ExamReducerAction
    data object PrepFinished : ExamReducerAction
    data class RecorderStarted(val attemptId: String) : ExamReducerAction
    data class Tick(val nowElapsedMs: Long) : ExamReducerAction
    data object StopRecordingEarlyOrAtDeadline : ExamReducerAction
    data class AudioSealed(val succeeded: Boolean) : ExamReducerAction
    data class InterruptOccurred(val reason: String) : ExamReducerAction
    data object RetryInterruptedItem : ExamReducerAction
    data object SkipInterruptedItem : ExamReducerAction
    data object AbortExam : ExamReducerAction
}

class ExamStateReducer(
    private val items: List<com.englishcoach.app.feature.exam.ExamConfigItem>,
    private val clock: MonotonicClock
) {
    private var sharedInfoReadShownOnce = false

    fun reduce(state: ExamFlowState, action: ExamReducerAction): ExamFlowState {
        return when (action) {
            is ExamReducerAction.StartSession -> {
                if (items.isEmpty()) ExamFlowState.CompletedSession
                else startItemState(0)
            }

            is ExamReducerAction.BeginItem -> startItemState(action.index)

            is ExamReducerAction.SharedReadExpiredOrSkipped -> {
                val cur = state as? ExamFlowState.PresentingStimulus ?: return state
                val item = items.getOrNull(cur.itemIndex) ?: return ExamFlowState.CompletedSession
                startPromptOrPrepOrRecord(item)
            }

            is ExamReducerAction.PromptPlaybackFinished -> {
                val cur = state as? ExamFlowState.PlayingPromptAudio ?: return state
                val item = items.getOrNull(cur.itemIndex) ?: return ExamFlowState.CompletedSession
                if (cur.playIndex < cur.totalPlays) {
                    // e.g., TOEIC Q10 plays twice before 3s prep window!
                    ExamFlowState.PlayingPromptAudio(cur.itemIndex, cur.playIndex + 1, cur.totalPlays)
                } else if (item.prepSeconds > 0) {
                    ExamFlowState.Preparing(
                        itemIndex = cur.itemIndex,
                        deadlineMs = clock.elapsedRealtimeMs() + item.prepSeconds * 1000L
                    )
                } else {
                    // 0s prep: transition to Recording(started=false); countdown starts strictly upon RecorderStarted!
                    ExamFlowState.Recording(
                        itemIndex = cur.itemIndex,
                        attemptId = "",
                        started = false,
                        deadlineMs = Long.MAX_VALUE
                    )
                }
            }

            is ExamReducerAction.PrepFinished -> {
                val cur = state as? ExamFlowState.Preparing ?: return state
                ExamFlowState.Recording(
                    itemIndex = cur.itemIndex,
                    attemptId = "",
                    started = false,
                    deadlineMs = Long.MAX_VALUE
                )
            }

            is ExamReducerAction.RecorderStarted -> {
                val cur = state as? ExamFlowState.Recording ?: return state
                val item = items.getOrNull(cur.itemIndex) ?: return state
                cur.copy(
                    attemptId = action.attemptId,
                    started = true,
                    deadlineMs = clock.elapsedRealtimeMs() + item.speakSeconds * 1000L
                )
            }

            is ExamReducerAction.Tick -> when (state) {
                is ExamFlowState.PresentingStimulus ->
                    if (action.nowElapsedMs >= state.deadlineMs) reduce(state, ExamReducerAction.SharedReadExpiredOrSkipped)
                    else state.copy(remainingSharedReadMs = state.deadlineMs - action.nowElapsedMs)

                is ExamFlowState.Preparing ->
                    if (action.nowElapsedMs >= state.deadlineMs) reduce(state, ExamReducerAction.PrepFinished)
                    else state

                is ExamFlowState.Recording -> {
                    if (!state.started) return state
                    val rem = state.deadlineMs - action.nowElapsedMs
                    when {
                        rem <= 0L -> ExamFlowState.FinalizingAudio(state.itemIndex, state.attemptId)
                        rem <= 5000L && !state.hapticSentAt5s -> state.copy(hapticSentAt5s = true)
                        else -> state
                    }
                }
                else -> state
            }

            is ExamReducerAction.StopRecordingEarlyOrAtDeadline -> {
                val cur = state as? ExamFlowState.Recording ?: return state
                ExamFlowState.FinalizingAudio(cur.itemIndex, cur.attemptId)
            }

            is ExamReducerAction.AudioSealed -> {
                // Direct branch from FinalizingAudio -> NextItem or CompletedSession (NEVER routes through Interrupted!)
                val cur = state as? ExamFlowState.FinalizingAudio ?: return state
                val nextIdx = cur.itemIndex + 1
                if (nextIdx < items.size) ExamFlowState.NextItem(nextIdx)
                else ExamFlowState.CompletedSession
            }

            is ExamReducerAction.InterruptOccurred -> {
                when (state) {
                    is ExamFlowState.PresentingStimulus ->
                        ExamFlowState.Interrupted(state.itemIndex, null, action.reason)
                    is ExamFlowState.PlayingPromptAudio ->
                        ExamFlowState.Interrupted(state.itemIndex, null, action.reason)
                    is ExamFlowState.Preparing ->
                        ExamFlowState.Interrupted(state.itemIndex, null, action.reason)
                    is ExamFlowState.Recording ->
                        ExamFlowState.Interrupted(state.itemIndex, state.attemptId.ifBlank { null }, action.reason)
                    else -> state
                }
            }

            is ExamReducerAction.RetryInterruptedItem -> {
                val cur = state as? ExamFlowState.Interrupted ?: return state
                startItemState(cur.itemIndex)
            }

            is ExamReducerAction.SkipInterruptedItem -> {
                val cur = state as? ExamFlowState.Interrupted ?: return state
                val next = cur.itemIndex + 1
                if (next < items.size) ExamFlowState.NextItem(next)
                else ExamFlowState.CompletedSession
            }

            is ExamReducerAction.AbortExam -> ExamFlowState.AbortedSession("使用者提早結束模擬考")
        }
    }

    private fun startItemState(index: Int): ExamFlowState {
        val item = items.getOrNull(index) ?: return ExamFlowState.CompletedSession
        if (item.sharedInfoReadSeconds > 0 && !sharedInfoReadShownOnce) {
            sharedInfoReadShownOnce = true
            val ms = item.sharedInfoReadSeconds * 1000L
            return ExamFlowState.PresentingStimulus(
                itemIndex = index,
                remainingSharedReadMs = ms,
                deadlineMs = clock.elapsedRealtimeMs() + ms
            )
        }
        return startPromptOrPrepOrRecord(item)
    }

    private fun startPromptOrPrepOrRecord(item: com.englishcoach.app.feature.exam.ExamConfigItem): ExamFlowState {
        return when {
            item.audioPlayCount > 0 -> ExamFlowState.PlayingPromptAudio(
                itemIndex = item.index,
                playIndex = 1,
                totalPlays = item.audioPlayCount
            )
            item.prepSeconds > 0 -> ExamFlowState.Preparing(
                itemIndex = item.index,
                deadlineMs = clock.elapsedRealtimeMs() + item.prepSeconds * 1000L
            )
            else -> ExamFlowState.Recording(
                itemIndex = item.index,
                attemptId = "",
                started = false,
                deadlineMs = Long.MAX_VALUE
            )
        }
    }
}
