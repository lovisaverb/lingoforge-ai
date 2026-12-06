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
import com.englishcoach.app.core.llm.SchemaKind
import com.englishcoach.app.core.model.*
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

class ExamTurnProcessor(
    private val store: CoachStore,
    private val reconciler: ExamRecoveryReconciler,
    private val executor: LlmRequestExecutor,
    private val clock: MonotonicClock
) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun processTurn(
        attemptId: String,
        jobId: String,
        transcriptionProvider: LlmProvider,
        transcriptionModel: String,
        transcriptionKey: String,
        evalProvider: LlmProvider,
        evalModel: String,
        evalKey: String
    ): WorkerCommitOutcome {
        val job = store.getPendingJob(jobId) ?: return WorkerCommitOutcome.DISCARDED_STALE
        val turn = store.getExamTurn(attemptId) ?: return WorkerCommitOutcome.DISCARDED_STALE
        val currentGen = store.getGlobalDbGeneration()
        if (job.canceled || job.capturedGlobalDbGeneration != currentGen || turn.capturedGlobalDbGeneration != currentGen) {
            return WorkerCommitOutcome.DISCARDED_STALE
        }

        val audioFile = turn.finalAudioPath?.let(::File)
        if (audioFile == null || !audioFile.exists()) {
            return reconciler.commitWorkerResult(jobId, attemptId, currentGen) {
                it.copy(
                    flowState = ExamTurnFlowState.TRANSCRIPTION_FAILED,
                    audioFilePresent = false,
                    updatedAtEpochMs = clock.nowEpochMs()
                )
            }
        }

        // Handle TOEIC Q1-2 Read Aloud practice-only turns without requiring text scoring
        if (turn.taskKind == ExamTaskKind.TOEIC_READ_ALOUD) {
            return reconciler.commitWorkerResult(jobId, attemptId, currentGen) {
                it.copy(
                    flowState = ExamTurnFlowState.PRACTICE_COMPLETED,
                    updatedAtEpochMs = clock.nowEpochMs()
                )
            }
        }

        if ((transcriptionProvider.providerId != ProviderId.OPENAI && transcriptionModel.isBlank()) ||
            (turn.taskKind != ExamTaskKind.TOEFL_LISTEN_REPEAT && evalModel.isBlank())
        ) {
            markJobRetryWait(jobId, currentGen, com.englishcoach.app.core.llm.MISSING_MODEL_PROMPT_ZH)
            return WorkerCommitOutcome.DISCARDED_STALE
        }

        // Pure audio-only transcription: NEVER pass reference text!
        val trRes = transcriptionProvider.transcribeAudio(
            audioFile = audioFile,
            mimeType = "audio/mp4",
            modelId = transcriptionModel,
            apiKey = transcriptionKey,
            logicalOperationKey = "transcribe:$attemptId"
        )

        if (trRes !is LlmResult.Ok) {
            markJobRetryWait(jobId, currentGen, trRes.toString())
            return WorkerCommitOutcome.DISCARDED_STALE
        }

        val transcript = trRes.value.trim()

        // TOEFL Listen & Repeat: compute local WER against reference sentence; NEVER include in lexical eval!
        if (turn.taskKind == ExamTaskKind.TOEFL_LISTEN_REPEAT) {
            val itemConfig = runCatching { json.decodeFromString<ExamConfigItem>(turn.itemSnapshotJson) }.getOrNull()
            val werRes = WordDiffAligner.computeWer(itemConfig?.referenceText.orEmpty(), transcript)
            return reconciler.commitWorkerResult(jobId, attemptId, currentGen) { t ->
                t.copy(
                    flowState = ExamTurnFlowState.EVALUATED,
                    transcriptText = transcript,
                    transcriptSource = transcriptionProvider.providerId.name,
                    werDiffRate = werRes.werDiffRate,
                    werUnassessable = werRes.unassessable,
                    updatedAtEpochMs = clock.nowEpochMs()
                )
            }
        }

        // Free-production observable text evaluation (WITHOUT targetLevel in prompt!)
        val itemConfig = runCatching { json.decodeFromString<ExamConfigItem>(turn.itemSnapshotJson) }.getOrNull()
        val evalReq = LlmRequest(
            providerId = evalProvider.providerId,
            modelId = evalModel,
            systemPolicy = PromptBuilder.examEvaluationSystemPolicy(turn.taskKind),
            userPayload = """
                PromptQuestion: ${itemConfig?.promptText.orEmpty()}
                VisualOrScheduleContext: ${itemConfig?.groundTruthNotes.orEmpty()} ${itemConfig?.sharedScheduleJson.orEmpty()}
                LearnerTranscript: $transcript
            """.trimIndent(),
            schemaKind = SchemaKind.EXAM_TURN_EVAL,
            logicalOperationKey = "exam_eval:$attemptId",
            operationType = "EXAM_TURN_EVAL",
            isBackground = true
        )
        val evalRes = executor.executeWithLedger(evalProvider, evalReq, evalKey)
        val evalJson = (evalRes as? LlmResult.Ok)?.value

        return reconciler.commitWorkerResult(jobId, attemptId, currentGen) { t ->
            t.copy(
                flowState = if (evalJson != null) ExamTurnFlowState.EVALUATED else ExamTurnFlowState.TRANSCRIPTION_FAILED,
                transcriptText = transcript,
                transcriptSource = transcriptionProvider.providerId.name,
                evalJson = evalJson,
                updatedAtEpochMs = clock.nowEpochMs()
            )
        }
    }

    private suspend fun markJobRetryWait(jobId: String, currentGen: Long, error: String) {
        store.runInTransaction {
            val cur = store.getPendingJob(jobId)
            if (cur != null && !cur.canceled && store.getGlobalDbGeneration() == currentGen) {
                store.upsertPendingJob(
                    cur.copy(
                        status = PendingJobStatus.RETRY_WAIT,
                        attemptCount = cur.attemptCount + 1,
                        lastError = error,
                        updatedAtEpochMs = clock.nowEpochMs()
                    )
                )
            }
        }
    }
}

class ExamTurnWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        // Delegates to application container when wired in EnglishCoachApplication
        val attemptId = inputData.getString("attemptId") ?: return Result.failure()
        val jobId = inputData.getString("jobId") ?: return Result.failure()
        val app = applicationContext as? com.englishcoach.app.EnglishCoachApplication
            ?: return Result.failure()
        return app.container.executeBackgroundExamTurn(attemptId, jobId)
    }
}
