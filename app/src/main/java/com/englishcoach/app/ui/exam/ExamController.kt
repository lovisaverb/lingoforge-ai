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

internal fun isPracticeAudioEvent(attemptId: String): Boolean =
    attemptId.startsWith(AppContainer.PRACTICE_RECORDING_PREFIX)

enum class ExamConsentPurpose {
    START_EXAM,
    RETRY_SCORING,
    PRACTICE_SCORING
}

enum class PracticePhase {
    IDLE,
    RECORDING,
    TRANSCRIBING,
    EVALUATING,
    DONE,
    ERROR,
    INTERRUPTED
}

data class ToeicPracticeState(
    val sessionUuid: String,
    val item: ExamConfigItem,
    val originalScore: Int?,
    val originalMaxScore: Int,
    val originalMatchRate: Double?,
    val originalIeltsEval: IeltsTurnEvalDetail? = null,
    val originalStatus: ExamReportStatus,
    val phase: PracticePhase = PracticePhase.IDLE,
    val remainingSeconds: Int = item.speakSeconds,
    val recordingAttemptId: String? = null,
    val audioFilePath: String? = null,
    val transcript: String? = null,
    val transcriptSource: String? = null,
    val resultScore: Int? = null,
    val resultMatchRate: Double? = null,
    val resultEval: ToeicTurnEvalDetail? = null,
    val resultIeltsEval: IeltsTurnEvalDetail? = null,
    val errorMessage: String? = null,
    val referenceExpanded: Boolean = true
)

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
    val activePractice: ToeicPracticeState? = null,
    val playingAttemptId: String? = null,
    val playingReferenceIndex: Int? = null,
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
    private var practiceTickJob: Job? = null
    private var practiceEvalJob: Job? = null
    private var reportPollJob: Job? = null
    private var reportSessionGeneration: Long = 0L
    private var activeRecordingTurn: ExamTurn? = null
    private var lastHapticTriggeredForTurn: String? = null
    private var practiceHapticSentFor: String? = null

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
                when (sess.examType) {
                    ExamType.TOEIC -> {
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
                    ExamType.TOEFL_2026 -> {
                        val cfg = runCatching { ExamConfigLoader.loadFromAssets(container.context, ExamType.TOEFL_2026) }.getOrNull()
                        if (cfg != null) {
                            val rep = ExamReportBuilder.build(sess, cfg, allTurns[sess.uuid].orEmpty(), jobsMap)
                            val s = rep.toeicSummary
                            summaries[sess.uuid] = if (s != null && s.scoredCount > 0) {
                                "得分：${s.earnedScore} / ${s.maxScore}"
                            } else {
                                "尚未評分"
                            }
                        }
                    }
                    ExamType.IELTS -> {
                        val cfg = runCatching { ExamConfigLoader.loadFromAssets(container.context, ExamType.IELTS) }.getOrNull()
                        if (cfg != null) {
                            val rep = ExamReportBuilder.build(sess, cfg, allTurns[sess.uuid].orEmpty(), jobsMap)
                            val s = rep.ieltsSummary
                            summaries[sess.uuid] = when {
                                s?.estimatedBandInterval != null -> "估計 ${s.estimatedBandInterval}"
                                s != null && s.scoredCount > 0 -> "已評分 ${s.scoredCount} / ${s.totalItems} 題"
                                else -> "尚未評分"
                            }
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
                ExamConsentPurpose.PRACTICE_SCORING -> beginPracticeRecordingAuthorized()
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
        val ids = report.turnRows.filter { it.canRetry && !it.blankTranscriptWithAudio }.map { it.attemptId }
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
        closePractice()
        reportPollJob?.cancel()
        reportPollJob = null
        reportSessionGeneration++
        container.examSelfPlayer.stop()
        container.ttsManager.stopAllPlaybackAndDownloads()
        container.clearExamPracticeCache()
        _ui.update {
            it.copy(
                activeReport = null,
                activeSession = null,
                activeConfig = null,
                activePractice = null,
                flowState = ExamFlowState.Idle,
                playingAttemptId = null,
                playingReferenceIndex = null,
                statusBanner = null
            )
        }
        refreshSessions()
    }

    fun openPractice(row: ExamTurnReportRow) {
        val sess = _ui.value.activeSession ?: return
        val cfg = _ui.value.activeConfig ?: runCatching { ExamConfigLoader.loadFromAssets(container.context, sess.examType) }.getOrNull() ?: return
        val item = cfg.items.firstOrNull { it.index == row.itemIndex } ?: return
        practiceTickJob?.cancel()
        practiceEvalJob?.cancel()
        container.examSelfPlayer.stop()
        container.ttsManager.stopAllPlaybackAndDownloads()
        val origMatch = if ((row.taskKind == ExamTaskKind.TOEIC_READ_ALOUD || row.taskKind == ExamTaskKind.TOEFL_LISTEN_REPEAT) &&
            row.werDiffRate != null && !row.werUnassessable
        ) {
            (1.0 - row.werDiffRate).coerceAtLeast(0.0)
        } else null
        _ui.update {
            it.copy(
                playingAttemptId = null,
                playingReferenceIndex = null,
                activePractice = ToeicPracticeState(
                    sessionUuid = sess.uuid,
                    item = item,
                    originalScore = row.toeicEval?.score,
                    originalMaxScore = ToeicRubric.maxScoreFor(item.taskKind),
                    originalMatchRate = origMatch,
                    originalIeltsEval = row.ieltsEval,
                    originalStatus = row.reportStatus,
                    phase = PracticePhase.IDLE,
                    remainingSeconds = item.speakSeconds,
                    referenceExpanded = item.taskKind != ExamTaskKind.TOEFL_LISTEN_REPEAT
                )
            )
        }
    }

    fun closePractice() {
        practiceTickJob?.cancel()
        practiceTickJob = null
        practiceEvalJob?.cancel()
        practiceEvalJob = null
        val curRecId = _ui.value.activePractice?.takeIf { it.phase == PracticePhase.RECORDING }?.recordingAttemptId
        if (!curRecId.isNullOrBlank()) {
            container.interruptionMonitor.stopMonitoring()
            container.coordinator.dispatch(CoordinatorEvent.StopExamRecording(curRecId))
        }
        container.examSelfPlayer.stop()
        container.ttsManager.stopAllPlaybackAndDownloads()
        _ui.update { it.copy(activePractice = null, playingAttemptId = null, playingReferenceIndex = null) }
    }

    fun togglePracticeReferenceExpanded() {
        _ui.update { cur ->
            val p = cur.activePractice ?: return@update cur
            cur.copy(activePractice = p.copy(referenceExpanded = !p.referenceExpanded))
        }
    }

    fun playReferenceAnswer(itemIndex: Int, text: String) {
        if (text.isBlank()) return
        if (_ui.value.playingReferenceIndex == itemIndex) {
            container.ttsManager.stopAllPlaybackAndDownloads()
            _ui.update { it.copy(playingReferenceIndex = null) }
            return
        }
        container.examSelfPlayer.stop()
        _ui.update { it.copy(playingAttemptId = null, playingReferenceIndex = itemIndex) }
        container.appScope.launch {
            val prefs = container.preferences.current()
            container.ttsManager.speak(
                text = text,
                ttsProvider = prefs.defaultTtsProvider,
                voiceId = "",
                nativeAccentTag = prefs.defaultNativeAccentTag,
                speed = prefs.defaultTtsSpeed
            )
        }
    }

    fun togglePracticeSelfAudioReplay() {
        val path = _ui.value.activePractice?.audioFilePath ?: return
        val key = _ui.value.activePractice?.recordingAttemptId ?: "practice_play"
        if (_ui.value.playingAttemptId == key) {
            container.examSelfPlayer.stop()
            _ui.update { it.copy(playingAttemptId = null) }
            return
        }
        container.ttsManager.stopAllPlaybackAndDownloads()
        _ui.update { it.copy(playingReferenceIndex = null, playingAttemptId = key) }
        container.examSelfPlayer.play(
            file = File(path),
            onDone = { _ui.update { it.copy(playingAttemptId = null) } },
            onError = { err -> _ui.update { it.copy(playingAttemptId = null, statusBanner = err) } }
        )
    }

    fun startPracticeRecording() {
        val p = _ui.value.activePractice ?: return
        container.appScope.launch {
            val prefs = container.preferences.current()
            if (prefs.activeLlmModel.isBlank() || (prefs.examAudioProvider != ProviderId.OPENAI && prefs.examAudioModel.isBlank())) {
                _ui.update {
                    it.copy(activePractice = p.copy(phase = PracticePhase.ERROR, errorMessage = MISSING_MODEL_PROMPT_ZH))
                }
                return@launch
            }
            val trKey = (container.vault.getSlotState(prefs.examAudioProvider) as? CredentialSlotState.Valid)?.apiKey
            if (trKey == null) {
                _ui.update {
                    it.copy(
                        activePractice = p.copy(
                            phase = PracticePhase.ERROR,
                            errorMessage = "考試錄音轉文字需要 ${prefs.examAudioProvider.displayLabel()} 金鑰，請到設定頁儲存"
                        )
                    )
                }
                return@launch
            }
            val evalKey = (container.vault.getSlotState(prefs.activeLlmProvider) as? CredentialSlotState.Valid)?.apiKey
            if (evalKey == null) {
                _ui.update {
                    it.copy(
                        activePractice = p.copy(
                            phase = PracticePhase.ERROR,
                            errorMessage = "考試評分需要 ${prefs.activeLlmProvider.displayLabel()} 金鑰，請到設定頁儲存"
                        )
                    )
                }
                return@launch
            }
            if (!prefs.isDataAuthorized(prefs.examAudioProvider, DataCategory.EXAM_AUDIO) ||
                !prefs.isDataAuthorized(prefs.activeLlmProvider, DataCategory.EXAM_AUDIO)
            ) {
                _ui.update {
                    it.copy(
                        pendingExamConsent = PendingExamConsent(
                            purpose = ExamConsentPurpose.PRACTICE_SCORING,
                            transcriptionProvider = prefs.examAudioProvider,
                            evalProvider = prefs.activeLlmProvider
                        )
                    )
                }
                return@launch
            }
            beginPracticeRecordingAuthorized()
        }
    }

    private fun beginPracticeRecordingAuthorized() {
        val p = _ui.value.activePractice ?: return
        practiceTickJob?.cancel()
        practiceEvalJob?.cancel()
        container.examSelfPlayer.stop()
        container.ttsManager.stopAllPlaybackAndDownloads()

        val prefix = "${AppContainer.PRACTICE_RECORDING_PREFIX}${p.sessionUuid}_${p.item.index}_"
        // Keep only the latest recording per question
        runCatching {
            container.examPracticeDir.listFiles()?.filter { it.name.startsWith(prefix) }?.forEach { it.delete() }
        }
        val attemptId = "$prefix${newUuid().take(8)}"
        val filePath = File(container.examPracticeDir, "$attemptId.m4a").absolutePath
        practiceHapticSentFor = null

        _ui.update {
            it.copy(
                playingAttemptId = null,
                playingReferenceIndex = null,
                activePractice = p.copy(
                    phase = PracticePhase.RECORDING,
                    remainingSeconds = p.item.speakSeconds,
                    recordingAttemptId = attemptId,
                    audioFilePath = filePath,
                    transcript = null,
                    transcriptSource = null,
                    resultScore = null,
                    resultMatchRate = null,
                    resultEval = null,
                    errorMessage = null
                )
            )
        }
        container.interruptionMonitor.startMonitoring()
        container.coordinator.dispatch(CoordinatorEvent.StartExamRecording(attemptId))
        val deadline = container.clock.elapsedRealtimeMs() + p.item.speakSeconds * 1000L
        practiceTickJob = container.appScope.launch {
            while (true) {
                delay(200L)
                val curP = _ui.value.activePractice ?: break
                if (curP.phase != PracticePhase.RECORDING || curP.recordingAttemptId != attemptId) break
                val now = container.clock.elapsedRealtimeMs()
                val rem = ((deadline - now + 999L) / 1000L).toInt().coerceAtLeast(0)
                if (rem <= 5 && rem > 0 && practiceHapticSentFor != attemptId) {
                    practiceHapticSentFor = attemptId
                    vibrateFiveSecondsWarning()
                }
                _ui.update { st ->
                    if (st.activePractice?.recordingAttemptId == attemptId) {
                        st.copy(activePractice = st.activePractice.copy(remainingSeconds = rem))
                    } else st
                }
                if (now >= deadline) {
                    stopPracticeRecording()
                    break
                }
            }
        }
    }

    fun stopPracticeRecording() {
        practiceTickJob?.cancel()
        val p = _ui.value.activePractice ?: return
        val attemptId = p.recordingAttemptId ?: return
        if (p.phase == PracticePhase.RECORDING) {
            container.interruptionMonitor.stopMonitoring()
            container.coordinator.dispatch(CoordinatorEvent.StopExamRecording(attemptId))
        }
    }

    fun retryPracticeScoring() {
        val p = _ui.value.activePractice ?: return
        val hasTranscript = p.transcript != null && !p.transcriptSource.isNullOrBlank()
        runPracticeScoring(p, reuseTranscript = hasTranscript)
    }

    fun practiceNextItem() {
        val p = _ui.value.activePractice ?: return
        val report = _ui.value.activeReport ?: return
        val nextRow = report.turnRows.firstOrNull { it.itemIndex == p.item.index + 1 }
        if (nextRow != null) {
            openPractice(nextRow)
        } else {
            closePractice()
        }
    }

    private fun handlePracticeRecorderStarted(attemptId: String) {
        _ui.update { st ->
            val p = st.activePractice ?: return@update st
            if (p.recordingAttemptId == attemptId && p.phase == PracticePhase.RECORDING) st else st
        }
    }

    private fun handlePracticeRecordingSealed(attemptId: String, stopSucceeded: Boolean) {
        practiceTickJob?.cancel()
        container.interruptionMonitor.stopMonitoring()
        val p = _ui.value.activePractice ?: return
        if (p.recordingAttemptId != attemptId) return
        val f = p.audioFilePath?.let(::File)
        if (!stopSucceeded || f == null || !f.exists() || f.length() <= 1024L) {
            _ui.update {
                it.copy(
                    activePractice = p.copy(
                        phase = PracticePhase.INTERRUPTED,
                        errorMessage = "錄音中斷，請再說一次"
                    )
                )
            }
            return
        }
        runPracticeScoring(p, reuseTranscript = false)
    }

    private fun handlePracticeInterrupted(attemptId: String) {
        practiceTickJob?.cancel()
        container.interruptionMonitor.stopMonitoring()
        _ui.update { st ->
            val p = st.activePractice ?: return@update st
            if (p.recordingAttemptId != attemptId) return@update st
            st.copy(activePractice = p.copy(phase = PracticePhase.INTERRUPTED, errorMessage = "錄音中斷，請再說一次"))
        }
    }

    private fun runPracticeScoring(target: ToeicPracticeState, reuseTranscript: Boolean) {
        practiceEvalJob?.cancel()
        val attemptId = target.recordingAttemptId ?: return
        practiceEvalJob = container.appScope.launch {
            val prefs = container.preferences.current()
            val trId = prefs.examAudioProvider
            val evalId = prefs.activeLlmProvider
            val trKey = (container.vault.getSlotState(trId) as? CredentialSlotState.Valid)?.apiKey
            val evalKey = (container.vault.getSlotState(evalId) as? CredentialSlotState.Valid)?.apiKey
            if (trKey == null || evalKey == null) {
                _ui.update { st ->
                    val p = st.activePractice ?: return@update st
                    if (p.recordingAttemptId != attemptId) return@update st
                    st.copy(activePractice = p.copy(phase = PracticePhase.ERROR, errorMessage = "缺少 API 金鑰，請到設定頁檢查"))
                }
                return@launch
            }
            _ui.update { st ->
                val p = st.activePractice ?: return@update st
                if (p.recordingAttemptId != attemptId) return@update st
                st.copy(
                    activePractice = p.copy(
                        phase = if (reuseTranscript) PracticePhase.EVALUATING else PracticePhase.TRANSCRIBING,
                        errorMessage = null
                    )
                )
            }
            val part2Context = if (target.item.taskKind == ExamTaskKind.IELTS_PART2_ROUNDING) {
                _ui.value.activeConfig?.items?.firstOrNull { it.taskKind == ExamTaskKind.IELTS_PART2_LONG_TURN }?.let { p2 ->
                    "Part 2 Topic: ${p2.stimulusHeader}\nPrompt: ${p2.promptText}\n" +
                        p2.cueCardBullets.joinToString("\n- ", prefix = "- ")
                }
            } else null
            val result = evaluateExamTurnStateless(
                audioFile = target.audioFilePath?.let(::File),
                existingTranscript = if (reuseTranscript) target.transcript else null,
                existingTranscriptSource = if (reuseTranscript) target.transcriptSource else null,
                item = target.item,
                logicalKeyPrefix = attemptId,
                transcriptionProvider = container.providerFor(trId),
                transcriptionModel = prefs.examAudioModel,
                transcriptionKey = trKey,
                evalProvider = container.providerFor(evalId),
                evalModel = prefs.activeLlmModel,
                evalKey = evalKey,
                executor = container.executor,
                part2ContextPrompt = part2Context,
                onStageChanged = { stage ->
                    _ui.update { st ->
                        val p = st.activePractice ?: return@update st
                        if (p.recordingAttemptId != attemptId) return@update st
                        st.copy(
                            activePractice = p.copy(
                                phase = if (stage == "evaluating") PracticePhase.EVALUATING else PracticePhase.TRANSCRIBING
                            )
                        )
                    }
                }
            )
            when (result) {
                is ToeicGradingResult.Success -> {
                    val saved = ExamPracticeAttempt(
                        sessionUuid = target.sessionUuid,
                        itemIndex = target.item.index,
                        transcript = result.transcript,
                        score = result.score,
                        maxScore = result.maxScore,
                        wordMatchRate = result.wordMatchRate,
                        evalJson = result.evalJson,
                        createdAtEpochMs = container.clock.nowEpochMs()
                    )
                    container.store.insertPracticeAttempt(saved)
                    _ui.update { st ->
                        val p = st.activePractice ?: return@update st
                        if (p.recordingAttemptId != attemptId) return@update st
                        st.copy(
                            activePractice = p.copy(
                                phase = PracticePhase.DONE,
                                transcript = result.transcript,
                                transcriptSource = result.transcriptSource,
                                resultScore = result.score,
                                resultMatchRate = result.wordMatchRate,
                                resultEval = result.toeicEval,
                                resultIeltsEval = result.ieltsEval,
                                errorMessage = null
                            )
                        )
                    }
                    val sess = _ui.value.activeSession
                    val cfg = _ui.value.activeConfig
                    if (sess != null && cfg != null) {
                        val updatedReport = loadReport(sess, cfg)
                        _ui.update { st ->
                            if (st.activeReport?.sessionUuid == sess.uuid) st.copy(activeReport = updatedReport) else st
                        }
                    }
                }
                is ToeicGradingResult.Failure -> {
                    _ui.update { st ->
                        val p = st.activePractice ?: return@update st
                        if (p.recordingAttemptId != attemptId) return@update st
                        st.copy(
                            activePractice = p.copy(
                                phase = PracticePhase.ERROR,
                                transcript = result.transcript ?: p.transcript,
                                transcriptSource = result.transcriptSource ?: p.transcriptSource,
                                errorMessage = result.messageZh
                            )
                        )
                    }
                }
            }
        }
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
        val practice = container.store.listPracticeAttempts(sess.uuid)
        return ExamReportBuilder.build(sess, cfg, turns, jobsMap, practice)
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
                when (ev) {
                    is AudioUiEvent.PromptPlaybackDone -> {
                        if (_ui.value.playingReferenceIndex != null) {
                            _ui.update { it.copy(playingReferenceIndex = null) }
                        }
                        val r = reducer ?: return@collect
                        val cfg = _ui.value.activeConfig ?: return@collect
                        val sess = _ui.value.activeSession ?: return@collect
                        val cur = _ui.value.flowState as? ExamFlowState.PlayingPromptAudio ?: return@collect
                        val next = r.reduce(cur, ExamReducerAction.PromptPlaybackFinished(cur.playIndex))
                        _ui.update { it.copy(flowState = next) }
                        driveCurrentFlowState(next, cfg, sess)
                    }
                    is AudioUiEvent.ExamRecorderStarted -> {
                        if (isPracticeAudioEvent(ev.attemptId)) {
                            handlePracticeRecorderStarted(ev.attemptId)
                            return@collect
                        }
                        val r = reducer ?: return@collect
                        val cfg = _ui.value.activeConfig ?: return@collect
                        val sess = _ui.value.activeSession ?: return@collect
                        val next = r.reduce(_ui.value.flowState, ExamReducerAction.RecorderStarted(ev.attemptId))
                        _ui.update { it.copy(flowState = next) }
                    }
                    is AudioUiEvent.ExamRecordingSealed -> {
                        if (isPracticeAudioEvent(ev.attemptId)) {
                            handlePracticeRecordingSealed(ev.attemptId, ev.stopSucceeded)
                            return@collect
                        }
                        val r = reducer ?: return@collect
                        val cfg = _ui.value.activeConfig ?: return@collect
                        val sess = _ui.value.activeSession ?: return@collect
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
                        if (isPracticeAudioEvent(ev.attemptId)) {
                            handlePracticeInterrupted(ev.attemptId)
                            return@collect
                        }
                        val r = reducer ?: return@collect
                        val cfg = _ui.value.activeConfig ?: return@collect
                        val sess = _ui.value.activeSession ?: return@collect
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
