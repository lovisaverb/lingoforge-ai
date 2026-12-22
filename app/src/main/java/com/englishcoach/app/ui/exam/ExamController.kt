package com.englishcoach.app.ui.exam

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import com.englishcoach.app.AppContainer
import com.englishcoach.app.AudioUiEvent
import com.englishcoach.app.core.audio.CoordinatorEvent
import com.englishcoach.app.core.llm.MISSING_MODEL_PROMPT_ZH
import com.englishcoach.app.core.llm.displayLabel
import com.englishcoach.app.core.model.*
import com.englishcoach.app.core.security.CredentialSlotState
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

enum class ExamConsentPurpose {
    START_EXAM,
    RETRY_SCORING
}

data class PendingExamConsent(
    val purpose: ExamConsentPurpose,
    val transcriptionProvider: ProviderId,
    val evalProvider: ProviderId,
    val retryAttemptIds: List<String> = emptyList()
)

data class ExamUiState(
    val selectedExamType: ExamType = ExamType.TOEFL_2026,
    val availableTargetLevels: List<String> = emptyList(),
    val selectedTargetLevel: String = "",
    val pastSessions: List<ExamSession> = emptyList(),
    val pastSessionSummaries: Map<String, String> = emptyMap(),
    val activeConfig: ExamConfig? = null,
    val activeSession: ExamSession? = null,
    val flowState: ExamFlowState = ExamFlowState.Idle,
    val currentTurn: ExamTurn? = null,
    val remainingSeconds: Int = 0,
    val part2Notes: String = "",
    val part2CueCollapsed: Boolean = false,
    val showExitConfirm: Boolean = false,
    val pendingExamConsent: PendingExamConsent? = null,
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
    private var reportPollJob: Job? = null
    private var reportSessionGeneration: Long = 0L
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
            val allTurns = container.store.listAllExamTurns().groupBy { it.sessionUuid }
            val jobsMap = container.store.listPendingJobs().associateBy { it.attemptId }
            val summaries = mutableMapOf<String, String>()
            for (sess in list) {
                if (sess.examType == ExamType.TOEIC) {
                    val cfg = runCatching { ExamConfigLoader.loadFromAssets(container.context, ExamType.TOEIC) }.getOrNull()
                    if (cfg != null) {
                        val rep = ExamReportBuilder.build(sess, cfg, allTurns[sess.uuid].orEmpty(), jobsMap)
                        val s = rep.toeicSummary
                        summaries[sess.uuid] = if (s != null && s.scoredCount > 0) {
                            "Q3–Q11：${s.earnedScore} / ${s.maxScore}"
                        } else {
                            "尚未評分"
                        }
                    }
                }
            }
            _ui.update { it.copy(pastSessions = list, pastSessionSummaries = summaries) }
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
                _ui.update { it.copy(statusBanner = MISSING_MODEL_PROMPT_ZH) }
                return@launch
            }
            val trKey = (container.vault.getSlotState(prefs.examAudioProvider) as? CredentialSlotState.Valid)?.apiKey
            if (trKey == null) {
                _ui.update {
                    it.copy(statusBanner = "考試錄音轉文字需要 ${prefs.examAudioProvider.displayLabel()} 金鑰，請到設定頁儲存")
                }
                return@launch
            }
            val evalKey = (container.vault.getSlotState(prefs.activeLlmProvider) as? CredentialSlotState.Valid)?.apiKey
            if (evalKey == null) {
                _ui.update {
                    it.copy(statusBanner = "考試評分需要 ${prefs.activeLlmProvider.displayLabel()} 金鑰，請到設定頁儲存")
                }
                return@launch
            }
            if (!prefs.isDataAuthorized(prefs.examAudioProvider, DataCategory.EXAM_AUDIO) ||
                !prefs.isDataAuthorized(prefs.activeLlmProvider, DataCategory.EXAM_AUDIO)
            ) {
                _ui.update {
                    it.copy(
                        pendingExamConsent = PendingExamConsent(
                            purpose = ExamConsentPurpose.START_EXAM,
                            transcriptionProvider = prefs.examAudioProvider,
                            evalProvider = prefs.activeLlmProvider
                        )
                    )
                }
                return@launch
            }
            createAndLaunchExamSession(type, cfg, target)
        }
    }

    private suspend fun createAndLaunchExamSession(type: ExamType, cfg: ExamConfig, target: String) {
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
                pendingExamConsent = null,
                part2Notes = "",
                part2CueCollapsed = false,
                statusBanner = null
            )
        }
        container.interruptionMonitor.startMonitoring()
        startTickLoop()
        driveCurrentFlowState(initial, cfg, session)
    }

    fun confirmExamConsent() {
        val pending = _ui.value.pendingExamConsent ?: return
        container.appScope.launch {
            container.preferences.setDataCategoryConsent(pending.transcriptionProvider, DataCategory.EXAM_AUDIO, true)
            container.preferences.setDataCategoryConsent(pending.evalProvider, DataCategory.EXAM_AUDIO, true)
            _ui.update { it.copy(pendingExamConsent = null) }
            when (pending.purpose) {
                ExamConsentPurpose.START_EXAM -> startNewExam()
                ExamConsentPurpose.RETRY_SCORING -> executeRetryTurns(pending.retryAttemptIds)
            }
        }
    }

    fun cancelExamConsent() {
        _ui.update { it.copy(pendingExamConsent = null) }
    }

    fun retryTurnScoring(attemptId: String) {
        requestRetryTurns(listOf(attemptId))
    }

    fun retryAllFailedScoring() {
        val report = _ui.value.activeReport ?: return
        val ids = report.turnRows.filter { it.canRetry }.map { it.attemptId }
        if (ids.isEmpty()) return
        requestRetryTurns(ids)
    }

    private fun requestRetryTurns(attemptIds: List<String>) {
        if (attemptIds.isEmpty()) return
        container.appScope.launch {
            val prefs = container.preferences.current()
            if (prefs.activeLlmModel.isBlank() || (prefs.examAudioProvider != ProviderId.OPENAI && prefs.examAudioModel.isBlank())) {
                _ui.update { it.copy(statusBanner = MISSING_MODEL_PROMPT_ZH) }
                return@launch
            }
            val trKey = (container.vault.getSlotState(prefs.examAudioProvider) as? CredentialSlotState.Valid)?.apiKey
            if (trKey == null) {
                _ui.update {
                    it.copy(statusBanner = "考試錄音轉文字需要 ${prefs.examAudioProvider.displayLabel()} 金鑰，請到設定頁儲存")
                }
                return@launch
            }
            val evalKey = (container.vault.getSlotState(prefs.activeLlmProvider) as? CredentialSlotState.Valid)?.apiKey
            if (evalKey == null) {
                _ui.update {
                    it.copy(statusBanner = "考試評分需要 ${prefs.activeLlmProvider.displayLabel()} 金鑰，請到設定頁儲存")
                }
                return@launch
            }
            if (!prefs.isDataAuthorized(prefs.examAudioProvider, DataCategory.EXAM_AUDIO) ||
                !prefs.isDataAuthorized(prefs.activeLlmProvider, DataCategory.EXAM_AUDIO)
            ) {
                _ui.update {
                    it.copy(
                        pendingExamConsent = PendingExamConsent(
                            purpose = ExamConsentPurpose.RETRY_SCORING,
                            transcriptionProvider = prefs.examAudioProvider,
                            evalProvider = prefs.activeLlmProvider,
                            retryAttemptIds = attemptIds
                        )
                    )
                }
                return@launch
            }
            executeRetryTurns(attemptIds)
        }
    }

    private suspend fun executeRetryTurns(attemptIds: List<String>) {
        val now = container.clock.nowEpochMs()
        val currentGen = container.store.getGlobalDbGeneration()
        val enqueuedPairs = mutableListOf<Pair<String, String>>()
        container.store.runInTransaction {
            for (attemptId in attemptIds) {
                val turn = container.store.getExamTurn(attemptId) ?: continue
                if (!turn.audioFilePresent && turn.transcriptText.isNullOrBlank()) continue
                val jobId = "transcribe:$attemptId"
                val existingJob = container.store.getPendingJob(jobId)
                if (existingJob != null) {
                    container.store.upsertPendingJob(
                        existingJob.copy(
                            status = PendingJobStatus.QUEUED,
                            canceled = false,
                            attemptCount = 0,
                            lastError = null,
                            capturedGlobalDbGeneration = currentGen,
                            updatedAtEpochMs = now
                        )
                    )
                } else {
                    container.store.insertPendingJobIfAbsent(
                        PendingJob(
                            jobId = jobId,
                            attemptId = attemptId,
                            sessionUuid = turn.sessionUuid,
                            capturedGlobalDbGeneration = currentGen,
                            status = PendingJobStatus.QUEUED,
                            canceled = false,
                            attemptCount = 0,
                            lastError = null,
                            updatedAtEpochMs = now
                        )
                    )
                }
                container.store.upsertExamTurn(
                    turn.copy(
                        flowState = ExamTurnFlowState.AUDIO_READY,
                        updatedAtEpochMs = now
                    )
                )
                enqueuedPairs += attemptId to jobId
            }
        }
        enqueuedPairs.forEach { (attemptId, jobId) ->
            container.scheduler.cancelUniqueTurnWork(attemptId)
            container.scheduler.enqueueUniqueTurnWork(attemptId, jobId)
        }
        val sess = _ui.value.activeSession ?: return
        val cfg = _ui.value.activeConfig ?: ExamConfigLoader.loadFromAssets(container.context, sess.examType)
        val gen = ++reportSessionGeneration
        val report = loadReport(sess, cfg)
        if (reportSessionGeneration == gen) {
            _ui.update { it.copy(activeReport = report, statusBanner = null) }
            if (report.pendingItemCount > 0) {
                startReportPolling(sess, cfg, gen)
            }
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

    /**
     * Read-only report opener: NEVER writes or bumps updatedAtEpochMs on past sessions.
     */
    fun openSessionReport(session: ExamSession) {
        reportPollJob?.cancel()
        val gen = ++reportSessionGeneration
        val cfg = ExamConfigLoader.loadFromAssets(container.context, session.examType)
        container.appScope.launch {
            val report = loadReport(session, cfg)
            if (reportSessionGeneration != gen) return@launch
            _ui.update {
                it.copy(
                    activeSession = session,
                    activeConfig = cfg,
                    activeReport = report,
                    flowState = ExamFlowState.CompletedSession,
                    statusBanner = null
                )
            }
            if (report.pendingItemCount > 0) {
                startReportPolling(session, cfg, gen)
            }
        }
    }

    fun closeReport() {
        reportPollJob?.cancel()
        reportPollJob = null
        reportSessionGeneration++
        container.examSelfPlayer.stop()
        _ui.update {
            it.copy(
                activeReport = null,
                activeSession = null,
                activeConfig = null,
                flowState = ExamFlowState.Idle,
                playingAttemptId = null,
                statusBanner = null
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

    private suspend fun loadReport(sess: ExamSession, cfg: ExamConfig): DualTrackExamReport {
        val turns = container.store.listExamTurns(sess.uuid)
        val jobsMap = container.store.listPendingJobs().associateBy { it.attemptId }
        return ExamReportBuilder.build(sess, cfg, turns, jobsMap)
    }

    private fun startReportPolling(sess: ExamSession, cfg: ExamConfig, gen: Long) {
        reportPollJob?.cancel()
        reportPollJob = container.appScope.launch {
            while (reportSessionGeneration == gen) {
                delay(2000L)
                if (reportSessionGeneration != gen || _ui.value.activeReport == null) break
                val report = loadReport(sess, cfg)
                if (reportSessionGeneration != gen || _ui.value.activeReport == null) break
                _ui.update { cur ->
                    if (cur.activeReport?.sessionUuid == sess.uuid) cur.copy(activeReport = report) else cur
                }
                if (report.pendingItemCount == 0) break
            }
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
        reportPollJob?.cancel()
        val gen = ++reportSessionGeneration
        container.appScope.launch {
            val loadedCfg = cfg ?: ExamConfigLoader.loadFromAssets(container.context, sess.examType)
            val completedSess = sess.copy(completed = true, updatedAtEpochMs = container.clock.nowEpochMs())
            container.store.upsertExamSession(completedSess)
            val report = loadReport(completedSess, loadedCfg)
            if (reportSessionGeneration != gen) return@launch
            _ui.update {
                it.copy(
                    activeSession = completedSess,
                    activeConfig = loadedCfg,
                    activeReport = report,
                    flowState = ExamFlowState.CompletedSession
                )
            }
            if (report.pendingItemCount > 0) {
                startReportPolling(completedSess, loadedCfg, gen)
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
