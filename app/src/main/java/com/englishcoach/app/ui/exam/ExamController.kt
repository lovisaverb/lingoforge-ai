package com.englishcoach.app.ui.exam

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import com.englishcoach.app.AppContainer
import com.englishcoach.app.AudioUiEvent
import com.englishcoach.app.core.audio.CoordinatorEvent
import com.englishcoach.app.core.model.*
import com.englishcoach.app.feature.exam.*
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

internal suspend fun speakExamPromptAtFixedSpeed(
    speaker: com.englishcoach.app.core.audio.CoachTtsSpeaker,
    promptText: String,
    prefs: com.englishcoach.app.core.security.AppPreferencesState
) {
    speaker.speak(
        text = promptText,
        ttsProvider = TtsProvider.ANDROID_NATIVE,
        voiceId = "",
        nativeAccentTag = prefs.defaultNativeAccentTag,
        speed = 1.0f
    )
}

internal fun computeExamSelectionState(config: ExamConfig): Pair<List<String>, String> {
    val defaultLevel = config.targetLevels.getOrElse(1) { config.targetLevels.firstOrNull().orEmpty() }
    return config.targetLevels to defaultLevel
}

data class ExamUiState(
    val selectedExamType: ExamType = ExamType.TOEFL_2026,
    val availableTargetLevels: List<String> = emptyList(),
    val selectedTargetLevel: String = "",
    val pastSessions: List<ExamSession> = emptyList(),
    val activeConfig: ExamConfig? = null,
    val activeSession: ExamSession? = null,
    val flowState: ExamFlowState = ExamFlowState.Idle,
    val currentTurn: ExamTurn? = null,
    val remainingSeconds: Int = 0,
    val part2Notes: String = "",
    val part2CueCollapsed: Boolean = false,
    val showExitConfirm: Boolean = false,
    val activeReport: DualTrackExamReport? = null,
    val playingAttemptId: String? = null,
    val statusBanner: String? = null
) {
    val isExamInProgress: Boolean
        get() = activeSession != null && activeReport == null &&
            flowState != ExamFlowState.Idle &&
            flowState != ExamFlowState.CompletedSession &&
            flowState !is ExamFlowState.AbortedSession
}

class ExamController(private val container: AppContainer) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val _ui = MutableStateFlow(ExamUiState())
    val ui: StateFlow<ExamUiState> = _ui.asStateFlow()

    private var reducer: ExamStateReducer? = null
    private var tickJob: Job? = null
    private var activeRecordingTurn: ExamTurn? = null
    private var lastHapticTriggeredForTurn: String? = null

    init {
        val initialCfg = runCatching { ExamConfigLoader.loadFromAssets(container.context, ExamType.TOEFL_2026) }.getOrNull()
        if (initialCfg != null) {
            val (levels, defaultLevel) = computeExamSelectionState(initialCfg)
            _ui.update {
                it.copy(
                    selectedExamType = ExamType.TOEFL_2026,
                    availableTargetLevels = levels,
                    selectedTargetLevel = defaultLevel
                )
            }
        }
        refreshSessions()
        observeAudioEvents()
    }

    fun refreshSessions() {
        container.appScope.launch {
            val list = container.store.listExamSessions()
            _ui.update { it.copy(pastSessions = list) }
        }
    }

    fun selectExamType(type: ExamType) {
        val cfg = ExamConfigLoader.loadFromAssets(container.context, type)
        val (levels, defaultLevel) = computeExamSelectionState(cfg)
        _ui.update {
            it.copy(
                selectedExamType = type,
                availableTargetLevels = levels,
                selectedTargetLevel = defaultLevel
            )
        }
    }

    fun selectTargetLevel(level: String) {
        _ui.update { it.copy(selectedTargetLevel = level) }
    }

    fun updatePart2Notes(notes: String) {
        _ui.update { it.copy(part2Notes = notes) }
    }

    fun togglePart2CueCollapsed() {
        _ui.update { it.copy(part2CueCollapsed = !it.part2CueCollapsed) }
    }

    fun startNewExam() {
        val type = _ui.value.selectedExamType
        val cfg = ExamConfigLoader.loadFromAssets(container.context, type)
        val (_, defaultLevel) = computeExamSelectionState(cfg)
        val target = _ui.value.selectedTargetLevel.takeIf { it in cfg.targetLevels } ?: defaultLevel
        container.appScope.launch {
            val prefs = container.preferences.current()
            if (prefs.activeLlmModel.isBlank() || (prefs.examAudioProvider != ProviderId.OPENAI && prefs.examAudioModel.isBlank())) {
                _ui.update { it.copy(statusBanner = com.englishcoach.app.core.llm.MISSING_MODEL_PROMPT_ZH) }
                return@launch
            }
            val gen = container.store.getGlobalDbGeneration()
            val session = ExamSession(
                examType = type,
                targetLevelLabel = target,
                examConfigVersion = cfg.configVersion,
                capturedGlobalDbGeneration = gen,
                createdAtEpochMs = container.clock.nowEpochMs(),
                updatedAtEpochMs = container.clock.nowEpochMs()
            )
            container.store.upsertExamSession(session)
            val r = ExamStateReducer(cfg.items, container.clock)
            reducer = r
            val initial = r.reduce(ExamFlowState.Idle, ExamReducerAction.StartSession)
            _ui.update {
                it.copy(
                    activeConfig = cfg,
                    activeSession = session,
                    flowState = initial,
                    activeReport = null,
                    part2Notes = "",
                    part2CueCollapsed = false,
                    statusBanner = null
                )
            }
            container.interruptionMonitor.startMonitoring()
            startTickLoop()
            driveCurrentFlowState(initial, cfg, session)
        }
    }

    fun skipSharedReading() {
        val r = reducer ?: return
        val cfg = _ui.value.activeConfig ?: return
        val sess = _ui.value.activeSession ?: return
        val next = r.reduce(_ui.value.flowState, ExamReducerAction.SharedReadExpiredOrSkipped)
        _ui.update { it.copy(flowState = next) }
        driveCurrentFlowState(next, cfg, sess)
    }

    fun stopCurrentRecordingManually() {
        val cur = _ui.value.flowState as? ExamFlowState.Recording ?: return
        val r = reducer ?: return
        val next = r.reduce(cur, ExamReducerAction.StopRecordingEarlyOrAtDeadline)
        _ui.update { it.copy(flowState = next) }
        container.coordinator.dispatch(CoordinatorEvent.StopExamRecording(cur.attemptId))
    }

    fun retryInterruptedTurn() {
        val r = reducer ?: return
        val cfg = _ui.value.activeConfig ?: return
        val sess = _ui.value.activeSession ?: return
        container.appScope.launch {
            val modSess = sess.copy(simulationModified = true, updatedAtEpochMs = container.clock.nowEpochMs())
            container.store.upsertExamSession(modSess)
            val next = r.reduce(_ui.value.flowState, ExamReducerAction.RetryInterruptedItem)
            _ui.update { it.copy(activeSession = modSess, flowState = next) }
            driveCurrentFlowState(next, cfg, modSess)
        }
    }

    fun skipInterruptedTurn() {
        val r = reducer ?: return
        val cfg = _ui.value.activeConfig ?: return
        val sess = _ui.value.activeSession ?: return
        val next = r.reduce(_ui.value.flowState, ExamReducerAction.SkipInterruptedItem)
        _ui.update { it.copy(flowState = next) }
        driveCurrentFlowState(next, cfg, sess)
    }

    fun requestExitConfirm(show: Boolean) {
        _ui.update { it.copy(showExitConfirm = show) }
    }

    fun confirmAbortExam() {
        tickJob?.cancel()
        container.interruptionMonitor.stopMonitoring()
        container.coordinator.dispatch(CoordinatorEvent.StopPlaybackOnly)
        val curRec = _ui.value.flowState as? ExamFlowState.Recording
        if (curRec != null && curRec.attemptId.isNotBlank()) {
            container.coordinator.dispatch(CoordinatorEvent.StopExamRecording(curRec.attemptId))
        }
        val sess = _ui.value.activeSession
        _ui.update {
            it.copy(
                showExitConfirm = false,
                flowState = ExamFlowState.AbortedSession("已中斷並結算目前作答")
            )
        }
        if (sess != null) {
            finishAndShowReport(sess, _ui.value.activeConfig)
        }
    }

    fun openSessionReport(session: ExamSession) {
        val cfg = ExamConfigLoader.loadFromAssets(container.context, session.examType)
        finishAndShowReport(session, cfg)
    }

    fun closeReport() {
        container.examSelfPlayer.stop()
        _ui.update {
            it.copy(
                activeReport = null,
                activeSession = null,
                activeConfig = null,
                flowState = ExamFlowState.Idle,
                playingAttemptId = null
            )
        }
        refreshSessions()
    }

    fun toggleSelfAudioReplay(row: ExamTurnReportRow) {
        val path = row.finalAudioPath
        if (!row.audioFilePresent || path == null) return
        if (_ui.value.playingAttemptId == row.attemptId) {
            container.examSelfPlayer.stop()
            _ui.update { it.copy(playingAttemptId = null) }
            return
        }
        _ui.update { it.copy(playingAttemptId = row.attemptId) }
        container.examSelfPlayer.play(
            file = File(path),
            onDone = { _ui.update { it.copy(playingAttemptId = null) } },
            onError = { err -> _ui.update { it.copy(playingAttemptId = null, statusBanner = err) } }
        )
    }

    fun clearBanner() {
        _ui.update { it.copy(statusBanner = null) }
    }

    fun deleteSession(sessionUuid: String) {
        container.appScope.launch {
            container.reconciler.deleteSingleSession(sessionUuid)
            refreshSessions()
        }
    }

    private fun startTickLoop() {
        tickJob?.cancel()
        tickJob = container.appScope.launch {
            while (true) {
                delay(200L)
                val r = reducer ?: break
                val cfg = _ui.value.activeConfig ?: break
                val sess = _ui.value.activeSession ?: break
                val cur = _ui.value.flowState
                val now = container.clock.elapsedRealtimeMs()
                val next = r.reduce(cur, ExamReducerAction.Tick(now))

                val remSec = when (next) {
                    is ExamFlowState.PresentingStimulus -> ((next.deadlineMs - now + 999L) / 1000L).toInt().coerceAtLeast(0)
                    is ExamFlowState.Preparing -> ((next.deadlineMs - now + 999L) / 1000L).toInt().coerceAtLeast(0)
                    is ExamFlowState.Recording -> if (next.started) ((next.deadlineMs - now + 999L) / 1000L).toInt().coerceAtLeast(0) else 0
                    else -> 0
                }
                if (next is ExamFlowState.Recording && next.hapticSentAt5s && lastHapticTriggeredForTurn != next.attemptId) {
                    lastHapticTriggeredForTurn = next.attemptId
                    vibrateFiveSecondsWarning()
                }
                _ui.update { it.copy(flowState = next, remainingSeconds = remSec) }
                if (next !== cur && (next is ExamFlowState.Preparing || next is ExamFlowState.Recording || next is ExamFlowState.FinalizingAudio || next is ExamFlowState.PlayingPromptAudio)) {
                    driveCurrentFlowState(next, cfg, sess)
                }
            }
        }
    }

    private fun driveCurrentFlowState(state: ExamFlowState, cfg: ExamConfig, sess: ExamSession) {
        when (state) {
            is ExamFlowState.PlayingPromptAudio -> {
                val item = cfg.items.getOrNull(state.itemIndex) ?: return
                container.appScope.launch {
                    val prefs = container.preferences.current()
                    speakExamPromptAtFixedSpeed(container.ttsManager, item.promptText, prefs)
                }
            }
            is ExamFlowState.Recording -> {
                if (!state.started) {
                    val item = cfg.items.getOrNull(state.itemIndex) ?: return
                    container.appScope.launch {
                        if (container.interruptionMonitor.isMicrophoneMuted()) {
                            val r = reducer ?: return@launch
                            val interrupted = r.reduce(_ui.value.flowState, ExamReducerAction.InterruptOccurred("系統麥克風已靜音"))
                            _ui.update { it.copy(flowState = interrupted) }
                            return@launch
                        }
                        val turn = container.reconciler.prepareTurnForRecording(
                            sessionUuid = sess.uuid,
                            itemIndex = item.index,
                            taskKind = item.taskKind,
                            itemSnapshotJson = json.encodeToString(item),
                            simulationModified = sess.simulationModified
                        )
                        activeRecordingTurn = turn
                        _ui.update { it.copy(currentTurn = turn) }
                        container.coordinator.dispatch(CoordinatorEvent.StartExamRecording(turn.attemptId))
                    }
                }
            }
            is ExamFlowState.FinalizingAudio -> {
                container.coordinator.dispatch(CoordinatorEvent.StopExamRecording(state.attemptId))
            }
            is ExamFlowState.NextItem -> {
                val r = reducer ?: return
                val next = r.reduce(state, ExamReducerAction.BeginItem(state.nextIndex))
                _ui.update { it.copy(flowState = next) }
                driveCurrentFlowState(next, cfg, sess)
            }
            is ExamFlowState.CompletedSession -> {
                tickJob?.cancel()
                container.interruptionMonitor.stopMonitoring()
                finishAndShowReport(sess, cfg)
            }
            else -> Unit
        }
    }

    private fun observeAudioEvents() {
        container.appScope.launch {
            container.audioEvents.collect { ev ->
                val r = reducer ?: return@collect
                val cfg = _ui.value.activeConfig ?: return@collect
                val sess = _ui.value.activeSession ?: return@collect
                when (ev) {
                    is AudioUiEvent.PromptPlaybackDone -> {
                        val cur = _ui.value.flowState as? ExamFlowState.PlayingPromptAudio ?: return@collect
                        val next = r.reduce(cur, ExamReducerAction.PromptPlaybackFinished(cur.playIndex))
                        _ui.update { it.copy(flowState = next) }
                        driveCurrentFlowState(next, cfg, sess)
                    }
                    is AudioUiEvent.ExamRecorderStarted -> {
                        val next = r.reduce(_ui.value.flowState, ExamReducerAction.RecorderStarted(ev.attemptId))
                        _ui.update { it.copy(flowState = next) }
                    }
                    is AudioUiEvent.ExamRecordingSealed -> {
                        val turn = activeRecordingTurn
                        if (turn != null && turn.attemptId == ev.attemptId) {
                            container.reconciler.finalizeAndDispatch(turn, ev.stopSucceeded)
                            activeRecordingTurn = null
                        }
                        val next = r.reduce(_ui.value.flowState, ExamReducerAction.AudioSealed(ev.stopSucceeded))
                        _ui.update { it.copy(flowState = next) }
                        driveCurrentFlowState(next, cfg, sess)
                    }
                    is AudioUiEvent.ExamDeviceInterrupted -> {
                        val turn = activeRecordingTurn
                        if (turn != null && turn.attemptId == ev.attemptId) {
                            container.reconciler.markInterrupted(turn, ev.reason, deviceInterruption = true)
                            activeRecordingTurn = null
                        }
                        val next = r.reduce(_ui.value.flowState, ExamReducerAction.InterruptOccurred(ev.reason))
                        _ui.update { it.copy(flowState = next) }
                    }
                    else -> Unit
                }
            }
        }
    }

    private fun finishAndShowReport(sess: ExamSession, cfg: ExamConfig?) {
        container.appScope.launch {
            val loadedCfg = cfg ?: ExamConfigLoader.loadFromAssets(container.context, sess.examType)
            val completedSess = sess.copy(completed = true, updatedAtEpochMs = container.clock.nowEpochMs())
            container.store.upsertExamSession(completedSess)
            val turns = container.store.listExamTurns(sess.uuid)
            val report = ExamReportBuilder.build(completedSess, loadedCfg, turns)
            _ui.update {
                it.copy(
                    activeSession = completedSess,
                    activeReport = report,
                    flowState = ExamFlowState.CompletedSession
                )
            }
        }
    }

    private fun vibrateFiveSecondsWarning() {
        runCatching {
            val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                (container.context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager).defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                container.context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
            }
            vibrator.vibrate(VibrationEffect.createOneShot(180L, VibrationEffect.DEFAULT_AMPLITUDE))
        }
    }
}
