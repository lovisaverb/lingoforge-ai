package com.englishcoach.app.feature.exam

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.englishcoach.app.core.data.BackgroundJobScheduler
import com.englishcoach.app.core.data.CoachStore
import com.englishcoach.app.core.data.ExamRecoveryReconciler
import com.englishcoach.app.core.data.WorkerCommitOutcome
import com.englishcoach.app.core.domain.PromptBuilder
import com.englishcoach.app.core.llm.LlmProvider
import com.englishcoach.app.core.llm.LlmRequest
import com.englishcoach.app.core.llm.LlmRequestExecutor
import com.englishcoach.app.core.llm.LlmResult
import com.englishcoach.app.core.llm.MISSING_MODEL_PROMPT_ZH
import com.englishcoach.app.core.llm.SchemaKind
import com.englishcoach.app.core.llm.displayLabel
import com.englishcoach.app.core.llm.extractHttpStatusCode
import com.englishcoach.app.core.model.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.concurrent.TimeUnit

class WorkManagerBackgroundJobScheduler(
    private val context: Context
) : BackgroundJobScheduler {
    override fun enqueueUniqueTurnWork(attemptId: String, jobId: String) {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()
        val req = OneTimeWorkRequestBuilder<ExamTurnWorker>()
            .setConstraints(constraints)
            .addTag(TAG_ALL_BG_JOBS)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 10, TimeUnit.SECONDS)
            .setInputData(workDataOf("attemptId" to attemptId, "jobId" to jobId))
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            "turn_$attemptId",
            ExistingWorkPolicy.KEEP,
            req
        )
    }

    override fun cancelUniqueTurnWork(attemptId: String) {
        WorkManager.getInstance(context).cancelUniqueWork("turn_$attemptId")
    }

    override fun cancelAllJobs() {
        WorkManager.getInstance(context).cancelAllWorkByTag(TAG_ALL_BG_JOBS)
    }

    companion object {
        const val TAG_ALL_BG_JOBS = "all_bg_jobs"
    }
}

enum class ExamTurnProcessOutcome {
    COMPLETED,
    DISCARDED_STALE,
    RETRYABLE_FAILURE,
    ACTION_REQUIRED
}

sealed interface ToeicGradingResult {
    data class Success(
        val transcript: String,
        val transcriptSource: String,
        val score: Int?,
        val maxScore: Int,
        val werDiffRate: Double?,
        val werUnassessable: Boolean,
        val toeicEval: ToeicTurnEvalDetail?,
        val evalJson: String?
    ) : ToeicGradingResult {
        val wordMatchRate: Double?
            get() = if (werUnassessable || werDiffRate == null) null else (1.0 - werDiffRate).coerceAtLeast(0.0)
    }

    data class Failure(
        val messageZh: String,
        val retryable: Boolean,
        val transcript: String?,
        val transcriptSource: String?
    ) : ToeicGradingResult
}

private val ENGLISH_WORD_REGEX = Regex("[A-Za-z]{2,}")

internal fun hasEnglishWord(text: String): Boolean = ENGLISH_WORD_REGEX.containsMatchIn(text)

/**
 * Pure (DB-free) TOEIC transcribe + score pipeline shared by exam scoring and report practice.
 */
suspend fun evaluateToeicTurnStateless(
    audioFile: File?,
    existingTranscript: String?,
    existingTranscriptSource: String?,
    item: ExamConfigItem,
    logicalKeyPrefix: String,
    transcriptionProvider: LlmProvider,
    transcriptionModel: String,
    transcriptionKey: String,
    evalProvider: LlmProvider,
    evalModel: String,
    evalKey: String,
    executor: LlmRequestExecutor,
    onStageChanged: (String) -> Unit = {}
): ToeicGradingResult {
    val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    val canReuse = !existingTranscript.isNullOrBlank() && !existingTranscriptSource.isNullOrBlank()
    val transcript: String
    val transcriptSource: String
    if (canReuse) {
        transcript = existingTranscript.orEmpty().trim()
        transcriptSource = existingTranscriptSource.orEmpty()
    } else {
        if (audioFile == null || !audioFile.exists()) {
            return ToeicGradingResult.Failure("錄音已不在，無法評分", retryable = false, transcript = null, transcriptSource = null)
        }
        onStageChanged("transcribing")
        val trRes = transcriptionProvider.transcribeAudio(
            audioFile = audioFile,
            mimeType = "audio/mp4",
            modelId = transcriptionModel,
            apiKey = transcriptionKey,
            logicalOperationKey = "transcribe:$logicalKeyPrefix"
        )
        if (trRes !is LlmResult.Ok) {
            return ToeicGradingResult.Failure(
                messageZh = ExamTurnProcessor.formatExamErrorZh(transcriptionProvider.providerId, trRes),
                retryable = ExamTurnProcessor.isRetryableResult(trRes),
                transcript = null,
                transcriptSource = null
            )
        }
        transcript = trRes.value.trim()
        transcriptSource = transcriptionProvider.providerId.name
    }

    if (item.taskKind == ExamTaskKind.TOEIC_READ_ALOUD) {
        val werRes = WordDiffAligner.computeWer(item.promptText, transcript)
        return ToeicGradingResult.Success(
            transcript = transcript,
            transcriptSource = transcriptSource,
            score = null,
            maxScore = 0,
            werDiffRate = werRes.werDiffRate,
            werUnassessable = werRes.unassessable,
            toeicEval = null,
            evalJson = null
        )
    }

    val maxScore = ToeicRubric.maxScoreFor(item.taskKind)
    if (transcript.isBlank()) {
        val local = ToeicTurnEvalDetail(
            score = 0,
            reasonZh = "沒有錄到英文內容",
            nextLevelZh = "請在安靜環境靠近麥克風，用英文回答題目。",
            citedEvidence = emptyList(),
            improvedSample = ""
        )
        return ToeicGradingResult.Success(
            transcript = "",
            transcriptSource = transcriptSource,
            score = 0,
            maxScore = maxScore,
            werDiffRate = null,
            werUnassessable = false,
            toeicEval = local,
            evalJson = json.encodeToString(local)
        )
    }
    if (!hasEnglishWord(transcript)) {
        val local = ToeicTurnEvalDetail(
            score = 0,
            reasonZh = "沒有說英文",
            nextLevelZh = "請用英文回答題目。",
            citedEvidence = emptyList(),
            improvedSample = ""
        )
        return ToeicGradingResult.Success(
            transcript = transcript,
            transcriptSource = transcriptSource,
            score = 0,
            maxScore = maxScore,
            werDiffRate = null,
            werUnassessable = false,
            toeicEval = local,
            evalJson = json.encodeToString(local)
        )
    }

    onStageChanged("evaluating")
    val evalReq = LlmRequest(
        providerId = evalProvider.providerId,
        modelId = evalModel,
        systemPolicy = PromptBuilder.toeicEvaluationSystemPolicy(item.taskKind),
        userPayload = """
            PromptQuestion: ${item.promptText}
            VisualOrScheduleContext: ${item.groundTruthNotes.orEmpty()} ${item.sharedScheduleJson.orEmpty()}
            SpeakingTimeLimitSeconds: ${item.speakSeconds}
            LearnerTranscript: $transcript
        """.trimIndent(),
        schemaKind = SchemaKind.TOEIC_TURN_EVAL,
        logicalOperationKey = "exam_eval:$logicalKeyPrefix",
        operationType = "TOEIC_TURN_EVAL",
        isBackground = true
    )

    var lastErrorMsg = "AI 回傳的評分格式不正確"
    var lastRetryable = true
    for (attemptIdx in 0..1) {
        val req = if (attemptIdx == 0) evalReq else evalReq.copy(
            logicalOperationKey = "exam_eval_retry:$logicalKeyPrefix:$attemptIdx"
        )
        val evalRes = executor.executeWithLedger(evalProvider, req, evalKey)
        if (evalRes !is LlmResult.Ok) {
            lastErrorMsg = ExamTurnProcessor.formatExamErrorZh(evalProvider.providerId, evalRes)
            lastRetryable = ExamTurnProcessor.isRetryableResult(evalRes)
            break
        }
        val parsed = ToeicRubric.parseAndValidateToeicEval(evalRes.value, item.taskKind, transcript)
        if (parsed.isSuccess) {
            val detail = parsed.getOrThrow()
            return ToeicGradingResult.Success(
                transcript = transcript,
                transcriptSource = transcriptSource,
                score = detail.score,
                maxScore = maxScore,
                werDiffRate = null,
                werUnassessable = false,
                toeicEval = detail,
                evalJson = json.encodeToString(detail)
            )
        }
    }
    return ToeicGradingResult.Failure(lastErrorMsg, lastRetryable, transcript, transcriptSource)
}

class ExamTurnProcessor(
    private val store: CoachStore,
    private val reconciler: ExamRecoveryReconciler,
    private val executor: LlmRequestExecutor,
    private val clock: MonotonicClock,
    private val currentConfigProvider: (ExamType) -> ExamConfig? = { null }
) {
    private val json = Json { ignoreUnknownKeys = true }

    companion object {
        const val MAX_RETRY_ATTEMPTS = 4

        fun formatExamErrorZh(providerId: ProviderId, res: LlmResult<*>): String = when (res) {
            is LlmResult.OutcomeUnknown -> "逾時（${providerId.displayLabel()} 回應太慢）"
            is LlmResult.RateLimited -> {
                val code = res.extractHttpStatusCode()
                if (code == 503 || code == 529) {
                    "${providerId.displayLabel()} 忙碌中（${code}）"
                } else {
                    "額度用完或請求太頻繁（${code ?: 429}）"
                }
            }
            is LlmResult.NetworkError -> "網路連線失敗"
            is LlmResult.Truncated -> "AI 回應被截斷"
            is LlmResult.SchemaInvalid -> "AI 回傳的評分格式不正確"
            is LlmResult.Blocked -> "內容觸發安全過濾，無法評分"
            is LlmResult.RedirectBlocked -> "連線被安全規則攔截"
            is LlmResult.AuthError -> {
                val msg = res.message
                when {
                    msg == MISSING_MODEL_PROMPT_ZH -> msg
                    msg.contains("未授權") || msg.contains("授權") || msg.contains("consent", ignoreCase = true) ->
                        "沒有授權送出錄音"
                    else -> "${providerId.displayLabel()} 金鑰無效或沒有權限"
                }
            }
            is LlmResult.Ok -> ""
        }

        fun isRetryableResult(res: LlmResult<*>): Boolean = when (res) {
            is LlmResult.OutcomeUnknown,
            is LlmResult.RateLimited,
            is LlmResult.NetworkError,
            is LlmResult.Truncated,
            is LlmResult.SchemaInvalid -> true
            is LlmResult.AuthError,
            is LlmResult.Blocked,
            is LlmResult.RedirectBlocked,
            is LlmResult.Ok -> false
        }

        private fun isRetryable(res: LlmResult<*>): Boolean = isRetryableResult(res)
    }

    suspend fun processTurn(
        attemptId: String,
        jobId: String,
        transcriptionProvider: LlmProvider,
        transcriptionModel: String,
        transcriptionKey: String,
        evalProvider: LlmProvider,
        evalModel: String,
        evalKey: String
    ): ExamTurnProcessOutcome {
        val job = store.getPendingJob(jobId) ?: return ExamTurnProcessOutcome.DISCARDED_STALE
        val turn = store.getExamTurn(attemptId) ?: return ExamTurnProcessOutcome.DISCARDED_STALE
        val currentGen = store.getGlobalDbGeneration()
        if (job.canceled || job.capturedGlobalDbGeneration != currentGen || turn.capturedGlobalDbGeneration != currentGen) {
            return ExamTurnProcessOutcome.DISCARDED_STALE
        }

        val canReuseTranscript = !turn.transcriptText.isNullOrBlank() && turn.transcriptSource.isNotBlank()
        val audioFile = turn.finalAudioPath?.let(::File)
        val hasAudio = audioFile != null && audioFile.exists()

        if (!canReuseTranscript && !hasAudio) {
            store.runInTransaction {
                val curTurn = store.getExamTurn(attemptId)
                val curJob = store.getPendingJob(jobId)
                if (curTurn != null && curJob != null && !curJob.canceled && store.getGlobalDbGeneration() == currentGen) {
                    store.upsertExamTurn(
                        curTurn.copy(
                            flowState = ExamTurnFlowState.TRANSCRIPTION_FAILED,
                            audioFilePresent = false,
                            updatedAtEpochMs = clock.nowEpochMs()
                        )
                    )
                    store.upsertPendingJob(
                        curJob.copy(
                            status = PendingJobStatus.FAILED,
                            lastError = "錄音已不在，無法評分",
                            updatedAtEpochMs = clock.nowEpochMs()
                        )
                    )
                }
            }
            return ExamTurnProcessOutcome.ACTION_REQUIRED
        }

        val needsEval = turn.taskKind.isFreeProduction()
        if ((!canReuseTranscript && transcriptionProvider.providerId != ProviderId.OPENAI && transcriptionModel.isBlank()) ||
            (needsEval && evalModel.isBlank())
        ) {
            markJobOutcome(jobId, currentGen, MISSING_MODEL_PROMPT_ZH, retryable = false)
            return ExamTurnProcessOutcome.ACTION_REQUIRED
        }

        val snapshotItem = runCatching { json.decodeFromString<ExamConfigItem>(turn.itemSnapshotJson) }.getOrNull()
        val liveItem = examTypeFor(turn.taskKind)?.let { currentConfigProvider(it) }?.items?.firstOrNull { it.index == turn.itemIndex }
        if (examTypeFor(turn.taskKind) == ExamType.TOEIC) {
            val effectiveItem = ExamConfigItem(
                index = turn.itemIndex,
                taskKind = turn.taskKind,
                titleZh = liveItem?.titleZh ?: snapshotItem?.titleZh.orEmpty(),
                promptText = (liveItem?.promptText ?: snapshotItem?.promptText).orEmpty(),
                referenceText = liveItem?.referenceText ?: snapshotItem?.referenceText,
                groundTruthNotes = liveItem?.groundTruthNotes ?: snapshotItem?.groundTruthNotes,
                sharedScheduleJson = liveItem?.sharedScheduleJson ?: snapshotItem?.sharedScheduleJson,
                speakSeconds = liveItem?.speakSeconds ?: snapshotItem?.speakSeconds ?: 30
            )
            val result = evaluateToeicTurnStateless(
                audioFile = audioFile,
                existingTranscript = if (canReuseTranscript) turn.transcriptText else null,
                existingTranscriptSource = if (canReuseTranscript) turn.transcriptSource else null,
                item = effectiveItem,
                logicalKeyPrefix = attemptId,
                transcriptionProvider = transcriptionProvider,
                transcriptionModel = transcriptionModel,
                transcriptionKey = transcriptionKey,
                evalProvider = evalProvider,
                evalModel = evalModel,
                evalKey = evalKey,
                executor = executor
            )
            return when (result) {
                is ToeicGradingResult.Success -> {
                    val committed = reconciler.commitWorkerResult(jobId, attemptId, currentGen) { t ->
                        t.copy(
                            flowState = if (turn.taskKind == ExamTaskKind.TOEIC_READ_ALOUD) {
                                ExamTurnFlowState.PRACTICE_COMPLETED
                            } else {
                                ExamTurnFlowState.EVALUATED
                            },
                            transcriptText = result.transcript,
                            transcriptSource = result.transcriptSource,
                            werDiffRate = result.werDiffRate,
                            werUnassessable = result.werUnassessable,
                            evalJson = result.evalJson,
                            updatedAtEpochMs = clock.nowEpochMs()
                        )
                    }
                    if (committed == WorkerCommitOutcome.COMMITTED) ExamTurnProcessOutcome.COMPLETED else ExamTurnProcessOutcome.DISCARDED_STALE
                }
                is ToeicGradingResult.Failure -> {
                    if (result.transcript != null && result.transcriptSource != null) {
                        markEvalFailedKeepingTranscript(attemptId, jobId, currentGen, result.transcript, result.transcriptSource)
                    }
                    val reachedMax = markJobOutcome(jobId, currentGen, result.messageZh, retryable = result.retryable)
                    if (result.retryable && !reachedMax) ExamTurnProcessOutcome.RETRYABLE_FAILURE else ExamTurnProcessOutcome.ACTION_REQUIRED
                }
            }
        }

        // Pure audio-only transcription (skipped if transcript already saved from a previous attempt)
        val transcript: String
        val transcriptSource: String
        if (canReuseTranscript) {
            transcript = turn.transcriptText.orEmpty().trim()
            transcriptSource = turn.transcriptSource
        } else {
            val trRes = transcriptionProvider.transcribeAudio(
                audioFile = audioFile!!,
                mimeType = "audio/mp4",
                modelId = transcriptionModel,
                apiKey = transcriptionKey,
                logicalOperationKey = "transcribe:$attemptId"
            )
            if (trRes !is LlmResult.Ok) {
                val errMsg = formatExamErrorZh(transcriptionProvider.providerId, trRes)
                val retryable = isRetryable(trRes)
                val reachedMax = markJobOutcome(jobId, currentGen, errMsg, retryable = retryable)
                return if (retryable && !reachedMax) ExamTurnProcessOutcome.RETRYABLE_FAILURE else ExamTurnProcessOutcome.ACTION_REQUIRED
            }
            transcript = trRes.value.trim()
            transcriptSource = transcriptionProvider.providerId.name
        }

        // TOEIC Q1-Q2 Read Aloud: transcribe and compare WER against promptText (NEVER pass promptText to transcribeAudio!)
        if (turn.taskKind == ExamTaskKind.TOEIC_READ_ALOUD) {
            val targetText = (liveItem?.promptText ?: snapshotItem?.promptText).orEmpty()
            val werRes = WordDiffAligner.computeWer(targetText, transcript)
            val committed = reconciler.commitWorkerResult(jobId, attemptId, currentGen) { t ->
                t.copy(
                    flowState = ExamTurnFlowState.PRACTICE_COMPLETED,
                    transcriptText = transcript,
                    transcriptSource = transcriptSource,
                    werDiffRate = werRes.werDiffRate,
                    werUnassessable = werRes.unassessable,
                    updatedAtEpochMs = clock.nowEpochMs()
                )
            }
            return if (committed == WorkerCommitOutcome.COMMITTED) ExamTurnProcessOutcome.COMPLETED else ExamTurnProcessOutcome.DISCARDED_STALE
        }

        // TOEFL Listen & Repeat: compute local WER against reference sentence; NEVER include in lexical eval!
        if (turn.taskKind == ExamTaskKind.TOEFL_LISTEN_REPEAT) {
            val refText = (liveItem?.referenceText ?: snapshotItem?.referenceText).orEmpty()
            val werRes = WordDiffAligner.computeWer(refText, transcript)
            val committed = reconciler.commitWorkerResult(jobId, attemptId, currentGen) { t ->
                t.copy(
                    flowState = ExamTurnFlowState.EVALUATED,
                    transcriptText = transcript,
                    transcriptSource = transcriptSource,
                    werDiffRate = werRes.werDiffRate,
                    werUnassessable = werRes.unassessable,
                    updatedAtEpochMs = clock.nowEpochMs()
                )
            }
            return if (committed == WorkerCommitOutcome.COMMITTED) ExamTurnProcessOutcome.COMPLETED else ExamTurnProcessOutcome.DISCARDED_STALE
        }

        val isToeicFree = turn.taskKind in setOf(
            ExamTaskKind.TOEIC_PICTURE_DESC,
            ExamTaskKind.TOEIC_RESPOND_QUESTIONS,
            ExamTaskKind.TOEIC_INFO_RESPOND,
            ExamTaskKind.TOEIC_OPINION
        )

        // Blank transcript: score 0 locally for TOEIC without calling eval LLM; skip infinite retry for TOEFL/IELTS
        if (transcript.isBlank()) {
            val localEvalJson = if (isToeicFree) {
                json.encodeToString(
                    ToeicTurnEvalDetail(
                        score = 0,
                        reasonZh = "沒有錄到英文內容",
                        nextLevelZh = "請在安靜環境靠近麥克風，用英文回答題目。",
                        citedEvidence = emptyList(),
                        improvedSample = ""
                    )
                )
            } else null
            val committed = reconciler.commitWorkerResult(jobId, attemptId, currentGen) { t ->
                t.copy(
                    flowState = ExamTurnFlowState.EVALUATED,
                    transcriptText = "",
                    transcriptSource = transcriptSource,
                    evalJson = localEvalJson,
                    updatedAtEpochMs = clock.nowEpochMs()
                )
            }
            return if (committed == WorkerCommitOutcome.COMMITTED) ExamTurnProcessOutcome.COMPLETED else ExamTurnProcessOutcome.DISCARDED_STALE
        }

        // Persist transcript before calling eval so retries never re-transcribe!
        persistTranscriptIfNeeded(attemptId, jobId, currentGen, transcript, transcriptSource)

        val promptQuestion = (liveItem?.promptText ?: snapshotItem?.promptText).orEmpty()
        val groundTruth = (liveItem?.groundTruthNotes ?: snapshotItem?.groundTruthNotes).orEmpty()
        val scheduleJson = (liveItem?.sharedScheduleJson ?: snapshotItem?.sharedScheduleJson).orEmpty()
        val speakSeconds = liveItem?.speakSeconds ?: snapshotItem?.speakSeconds ?: 30

        val evalReq = if (isToeicFree) {
            LlmRequest(
                providerId = evalProvider.providerId,
                modelId = evalModel,
                systemPolicy = PromptBuilder.toeicEvaluationSystemPolicy(turn.taskKind),
                userPayload = """
                    PromptQuestion: $promptQuestion
                    VisualOrScheduleContext: $groundTruth $scheduleJson
                    SpeakingTimeLimitSeconds: $speakSeconds
                    LearnerTranscript: $transcript
                """.trimIndent(),
                schemaKind = SchemaKind.TOEIC_TURN_EVAL,
                logicalOperationKey = "exam_eval:$attemptId",
                operationType = "TOEIC_TURN_EVAL",
                isBackground = true
            )
        } else {
            LlmRequest(
                providerId = evalProvider.providerId,
                modelId = evalModel,
                systemPolicy = PromptBuilder.examEvaluationSystemPolicy(turn.taskKind),
                userPayload = """
                    PromptQuestion: $promptQuestion
                    VisualOrScheduleContext: $groundTruth $scheduleJson
                    LearnerTranscript: $transcript
                """.trimIndent(),
                schemaKind = SchemaKind.EXAM_TURN_EVAL,
                logicalOperationKey = "exam_eval:$attemptId",
                operationType = "EXAM_TURN_EVAL",
                isBackground = true
            )
        }

        // Eval call + up to 1 automatic retry if JSON parsing/validation fails
        var validatedEvalJson: String? = null
        var lastErrorMsg = "AI 回傳的評分格式不正確"
        var lastRetryable = true

        for (attemptIdx in 0..1) {
            val req = if (attemptIdx == 0) evalReq else evalReq.copy(
                logicalOperationKey = "exam_eval_retry:$attemptId:$attemptIdx"
            )
            val evalRes = executor.executeWithLedger(evalProvider, req, evalKey)
            if (evalRes !is LlmResult.Ok) {
                lastErrorMsg = formatExamErrorZh(evalProvider.providerId, evalRes)
                lastRetryable = isRetryable(evalRes)
                break
            }
            val parsedResult = if (isToeicFree) {
                ToeicRubric.parseAndValidateToeicEval(evalRes.value, turn.taskKind, transcript)
                    .map { json.encodeToString(it) }
            } else {
                ToeicRubric.parseAndValidateExamEval(evalRes.value, transcript)
                    .map { json.encodeToString(it) }
            }
            if (parsedResult.isSuccess) {
                validatedEvalJson = parsedResult.getOrThrow()
                break
            } else {
                lastErrorMsg = "AI 回傳的評分格式不正確"
                lastRetryable = true
            }
        }

        if (validatedEvalJson == null) {
            markEvalFailedKeepingTranscript(attemptId, jobId, currentGen, transcript, transcriptSource)
            val reachedMax = markJobOutcome(jobId, currentGen, lastErrorMsg, retryable = lastRetryable)
            return if (lastRetryable && !reachedMax) ExamTurnProcessOutcome.RETRYABLE_FAILURE else ExamTurnProcessOutcome.ACTION_REQUIRED
        }

        val committed = reconciler.commitWorkerResult(jobId, attemptId, currentGen) { t ->
            t.copy(
                flowState = ExamTurnFlowState.EVALUATED,
                transcriptText = transcript,
                transcriptSource = transcriptSource,
                evalJson = validatedEvalJson,
                updatedAtEpochMs = clock.nowEpochMs()
            )
        }
        return if (committed == WorkerCommitOutcome.COMMITTED) ExamTurnProcessOutcome.COMPLETED else ExamTurnProcessOutcome.DISCARDED_STALE
    }

    private fun examTypeFor(taskKind: ExamTaskKind): ExamType? = when (taskKind) {
        ExamTaskKind.TOEIC_READ_ALOUD,
        ExamTaskKind.TOEIC_PICTURE_DESC,
        ExamTaskKind.TOEIC_RESPOND_QUESTIONS,
        ExamTaskKind.TOEIC_INFO_RESPOND,
        ExamTaskKind.TOEIC_OPINION -> ExamType.TOEIC
        ExamTaskKind.TOEFL_LISTEN_REPEAT,
        ExamTaskKind.TOEFL_INTERVIEW -> ExamType.TOEFL_2026
        ExamTaskKind.IELTS_PART1,
        ExamTaskKind.IELTS_PART2_LONG_TURN,
        ExamTaskKind.IELTS_PART2_ROUNDING,
        ExamTaskKind.IELTS_PART3 -> ExamType.IELTS
    }

    private suspend fun persistTranscriptIfNeeded(
        attemptId: String,
        jobId: String,
        currentGen: Long,
        transcript: String,
        transcriptSource: String
    ) {
        store.runInTransaction {
            val curTurn = store.getExamTurn(attemptId)
            val curJob = store.getPendingJob(jobId)
            if (curTurn != null && curJob != null && !curJob.canceled && store.getGlobalDbGeneration() == currentGen) {
                if (curTurn.transcriptText != transcript || curTurn.transcriptSource != transcriptSource) {
                    store.upsertExamTurn(
                        curTurn.copy(
                            transcriptText = transcript,
                            transcriptSource = transcriptSource,
                            updatedAtEpochMs = clock.nowEpochMs()
                        )
                    )
                }
            }
        }
    }

    private suspend fun markEvalFailedKeepingTranscript(
        attemptId: String,
        jobId: String,
        currentGen: Long,
        transcript: String,
        transcriptSource: String
    ) {
        store.runInTransaction {
            val curTurn = store.getExamTurn(attemptId)
            val curJob = store.getPendingJob(jobId)
            if (curTurn != null && curJob != null && !curJob.canceled && store.getGlobalDbGeneration() == currentGen) {
                store.upsertExamTurn(
                    curTurn.copy(
                        flowState = ExamTurnFlowState.TRANSCRIPTION_FAILED,
                        transcriptText = transcript,
                        transcriptSource = transcriptSource,
                        updatedAtEpochMs = clock.nowEpochMs()
                    )
                )
            }
        }
    }

    /**
     * Updates job status & attempt count. Returns true if max retries were reached (status set to FAILED).
     */
    private suspend fun markJobOutcome(
        jobId: String,
        currentGen: Long,
        error: String,
        retryable: Boolean
    ): Boolean {
        var reachedMax = false
        store.runInTransaction {
            val cur = store.getPendingJob(jobId)
            if (cur != null && !cur.canceled && store.getGlobalDbGeneration() == currentGen) {
                val nextCount = cur.attemptCount + 1
                reachedMax = retryable && nextCount >= MAX_RETRY_ATTEMPTS
                val willAutoRetry = retryable && !reachedMax
                store.upsertPendingJob(
                    cur.copy(
                        status = if (willAutoRetry) PendingJobStatus.RETRY_WAIT else PendingJobStatus.FAILED,
                        attemptCount = nextCount,
                        lastError = error,
                        updatedAtEpochMs = clock.nowEpochMs()
                    )
                )
            }
        }
        return reachedMax
    }
}

class ExamTurnWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        val attemptId = inputData.getString("attemptId") ?: return Result.failure()
        val jobId = inputData.getString("jobId") ?: return Result.failure()
        val app = applicationContext as? com.englishcoach.app.EnglishCoachApplication
            ?: return Result.failure()
        return app.container.executeBackgroundExamTurn(attemptId, jobId)
    }
}
