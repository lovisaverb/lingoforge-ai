package com.englishcoach.app.core.data

import android.media.MediaMetadataRetriever
import com.englishcoach.app.core.model.*
import java.io.File
import java.io.RandomAccessFile

sealed interface AudioValidationResult {
    data class Valid(val durationMs: Long) : AudioValidationResult
    data class Invalid(val reason: String) : AudioValidationResult
}

interface AudioContainerValidator {
    fun validate(file: File): AudioValidationResult
}

class AndroidAudioContainerValidator : AudioContainerValidator {
    override fun validate(file: File): AudioValidationResult {
        if (!file.exists() || !file.isFile || file.length() <= 1024L) {
            return AudioValidationResult.Invalid("音檔大小不足或檔案不存在")
        }
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)
            val duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            if (duration > 0L) {
                AudioValidationResult.Valid(duration)
            } else {
                AudioValidationResult.Invalid("音訊容器長度為 0")
            }
        } catch (t: Throwable) {
            AudioValidationResult.Invalid("音訊容器無法讀取: ${t.message}")
        } finally {
            runCatching { retriever.release() }
        }
    }
}

interface BackgroundJobScheduler {
    fun enqueueUniqueTurnWork(attemptId: String, jobId: String)
    fun cancelUniqueTurnWork(attemptId: String)
    fun cancelAllJobs()
}

class PendingJobDispatcher(
    private val store: CoachStore,
    private val scheduler: BackgroundJobScheduler
) {
    suspend fun dispatchQueuedJobs(): Int {
        val jobs = store.listDispatchableJobs()
        jobs.forEach { job ->
            scheduler.enqueueUniqueTurnWork(job.attemptId, job.jobId)
        }
        return jobs.size
    }
}

enum class WorkerCommitOutcome {
    COMMITTED,
    DISCARDED_STALE
}

class ExamRecoveryReconciler(
    private val store: CoachStore,
    private val noBackupFilesDir: File,
    private val validator: AudioContainerValidator,
    private val scheduler: BackgroundJobScheduler,
    private val clock: MonotonicClock
) {
    private val dispatcher = PendingJobDispatcher(store, scheduler)

    fun examRecordingsRoot(): File = File(noBackupFilesDir, "exam_recordings")

    fun generationDir(generation: Long): File = File(examRecordingsRoot(), "gen_$generation")

    suspend fun prepareTurnForRecording(
        sessionUuid: String,
        itemIndex: Int,
        taskKind: ExamTaskKind,
        itemSnapshotJson: String,
        simulationModified: Boolean = false
    ): ExamTurn = store.runInTransaction {
        val gen = store.getGlobalDbGeneration()
        val dir = generationDir(gen).apply { mkdirs() }
        val attemptId = newUuid()
        val partFile = File(dir, "$attemptId.m4a.part")
        val turn = ExamTurn(
            attemptId = attemptId,
            sessionUuid = sessionUuid,
            itemIndex = itemIndex,
            taskKind = taskKind,
            itemSnapshotJson = itemSnapshotJson,
            flowState = ExamTurnFlowState.RECORDING_IN_PROGRESS,
            capturedGlobalDbGeneration = gen,
            tempAudioPath = partFile.absolutePath,
            finalAudioPath = null,
            audioFilePresent = false,
            simulationModified = simulationModified,
            updatedAtEpochMs = clock.nowEpochMs()
        )
        store.upsertExamTurn(turn)
        turn
    }

    /**
     * Seals `.part` into `.m4a` on disk without touching DB yet (testable crash boundary 1a).
     */
    fun sealTempFileToFinal(turn: ExamTurn, stopSucceeded: Boolean): AudioValidationResult {
        val partPath = turn.tempAudioPath ?: return AudioValidationResult.Invalid("缺少暫存路徑")
        val partFile = File(partPath)
        if (!stopSucceeded) {
            partFile.delete()
            return AudioValidationResult.Invalid("MediaRecorder stop 失敗")
        }
        val check = validator.validate(partFile)
        if (check !is AudioValidationResult.Valid) {
            partFile.delete()
            return check
        }
        runCatching {
            RandomAccessFile(partFile, "rw").use { it.fd.sync() }
        }
        val genDir = generationDir(turn.capturedGlobalDbGeneration).apply { mkdirs() }
        val finalFile = File(genDir, "${turn.attemptId}.m4a")
        if (finalFile.exists()) finalFile.delete()
        if (!partFile.renameTo(finalFile)) {
            partFile.copyTo(finalFile, overwrite = true)
            partFile.delete()
        }
        return check
    }

    /**
     * Commits sealed audio & pending job into Room/SQLite atomically (before WorkManager enqueue).
     */
    suspend fun commitSealedTurnInDb(turn: ExamTurn, validation: AudioValidationResult): Pair<ExamTurn, PendingJob?> {
        return store.runInTransaction {
            val now = clock.nowEpochMs()
            when (validation) {
                is AudioValidationResult.Invalid -> {
                    val failed = turn.copy(
                        flowState = ExamTurnFlowState.RECORDING_FAILED,
                        tempAudioPath = null,
                        finalAudioPath = null,
                        audioFilePresent = false,
                        interruptionReason = validation.reason,
                        updatedAtEpochMs = now
                    )
                    store.upsertExamTurn(failed)
                    failed to null
                }
                is AudioValidationResult.Valid -> {
                    val finalPath = File(generationDir(turn.capturedGlobalDbGeneration), "${turn.attemptId}.m4a").absolutePath
                    val ready = turn.copy(
                        flowState = ExamTurnFlowState.AUDIO_READY,
                        tempAudioPath = null,
                        finalAudioPath = finalPath,
                        audioFilePresent = true,
                        recordedDurationMs = validation.durationMs,
                        updatedAtEpochMs = now
                    )
                    store.upsertExamTurn(ready)
                    val job = PendingJob(
                        jobId = "transcribe:${turn.attemptId}",
                        attemptId = turn.attemptId,
                        sessionUuid = turn.sessionUuid,
                        capturedGlobalDbGeneration = turn.capturedGlobalDbGeneration,
                        status = PendingJobStatus.QUEUED,
                        canceled = false,
                        attemptCount = 0,
                        updatedAtEpochMs = now
                    )
                    store.insertPendingJobIfAbsent(job)
                    ready to job
                }
            }
        }
    }

    /**
     * Complete post-stop sequence: seal -> DB commit -> strictly post-commit WorkManager dispatch.
     */
    suspend fun finalizeAndDispatch(turn: ExamTurn, stopSucceeded: Boolean): ExamTurn {
        val validation = sealTempFileToFinal(turn, stopSucceeded)
        val (updatedTurn, job) = commitSealedTurnInDb(turn, validation)
        if (job != null) {
            scheduler.enqueueUniqueTurnWork(job.attemptId, job.jobId)
        }
        return updatedTurn
    }

    suspend fun markInterrupted(turn: ExamTurn, reason: String, deviceInterruption: Boolean): ExamTurn {
        turn.tempAudioPath?.let { File(it).delete() }
        val state = if (deviceInterruption) {
            ExamTurnFlowState.DEVICE_INTERRUPTED
        } else {
            ExamTurnFlowState.INTERRUPTED
        }
        return store.runInTransaction {
            val updated = turn.copy(
                flowState = state,
                tempAudioPath = null,
                finalAudioPath = null,
                audioFilePresent = false,
                interruptionReason = reason,
                updatedAtEpochMs = clock.nowEpochMs()
            )
            store.upsertExamTurn(updated)
            updated
        }
    }

    /**
     * Startup crash reconciliation:
     * 1) Delete all generation dirs != currentGlobalDbGeneration FIRST.
     * 2) Reconcile Cases A-D strictly within `gen_{currentGlobalDbGeneration}/`.
     * 3) Post-commit re-dispatch queued/retryable jobs.
     * 4) Enforce retention policy on completed sessions.
     */
    suspend fun reconcileOnStartup(): ReconcileReport {
        val root = examRecordingsRoot().apply { mkdirs() }
        val currentGen = store.getGlobalDbGeneration()
        val expectedDirName = "gen_$currentGen"
        var deletedStaleDirs = 0
        var rescuedCount = 0
        var interruptedCount = 0
        var orphansDeleted = 0
        var missingMarked = 0

        root.listFiles()?.forEach { child ->
            if (child.name != expectedDirName) {
                child.deleteRecursively()
                deletedStaleDirs++
            }
        }

        val currentDir = generationDir(currentGen).apply { mkdirs() }

        store.runInTransaction {
            val now = clock.nowEpochMs()
            val allTurns = store.listAllExamTurns()
            val knownAttemptIds = allTurns.map { it.attemptId }.toSet()

            // Case C: orphan files inside current generation directory
            currentDir.listFiles()?.forEach { file ->
                val attemptId = extractAttemptId(file.name)
                if (attemptId == null || attemptId !in knownAttemptIds) {
                    file.delete()
                    orphansDeleted++
                }
            }

            // Cases A, B, D
            allTurns.forEach { turn ->
                val expectedFinal = File(currentDir, "${turn.attemptId}.m4a")
                val expectedPart = File(currentDir, "${turn.attemptId}.m4a.part")

                when {
                    turn.flowState == ExamTurnFlowState.RECORDING_IN_PROGRESS -> {
                        val validSeal = if (turn.capturedGlobalDbGeneration == currentGen && expectedFinal.exists()) {
                            validator.validate(expectedFinal)
                        } else {
                            AudioValidationResult.Invalid("missing or stale generation")
                        }
                        if (validSeal is AudioValidationResult.Valid) {
                            // Case A: atomic rename finished before crash, DB commit was missed -> rescue!
                            if (expectedPart.exists()) expectedPart.delete()
                            val rescued = turn.copy(
                                flowState = ExamTurnFlowState.AUDIO_READY,
                                tempAudioPath = null,
                                finalAudioPath = expectedFinal.absolutePath,
                                audioFilePresent = true,
                                recordedDurationMs = validSeal.durationMs,
                                updatedAtEpochMs = now
                            )
                            store.upsertExamTurn(rescued)
                            store.insertPendingJobIfAbsent(
                                PendingJob(
                                    jobId = "transcribe:${turn.attemptId}",
                                    attemptId = turn.attemptId,
                                    sessionUuid = turn.sessionUuid,
                                    capturedGlobalDbGeneration = currentGen,
                                    status = PendingJobStatus.QUEUED,
                                    canceled = false,
                                    attemptCount = 0,
                                    updatedAtEpochMs = now
                                )
                            )
                            rescuedCount++
                        } else {
                            // Case B: mid-recording crash without sealed valid audio
                            if (expectedPart.exists()) expectedPart.delete()
                            if (expectedFinal.exists()) expectedFinal.delete()
                            val interrupted = turn.copy(
                                flowState = ExamTurnFlowState.INTERRUPTED,
                                tempAudioPath = null,
                                finalAudioPath = null,
                                audioFilePresent = false,
                                interruptionReason = "錄音未完成即中斷，可重錄本題",
                                updatedAtEpochMs = now
                            )
                            store.upsertExamTurn(interrupted)
                            interruptedCount++
                        }
                    }

                    turn.audioFilePresent -> {
                        val fileOnDisk = turn.finalAudioPath?.let(::File) ?: expectedFinal
                        val matchesGen = turn.capturedGlobalDbGeneration == currentGen
                        if (!matchesGen || !fileOnDisk.exists()) {
                            // Case D: audio missing on disk
                            val nextState = if (turn.flowState == ExamTurnFlowState.AUDIO_READY ||
                                turn.flowState == ExamTurnFlowState.TRANSCRIBING
                            ) {
                                store.cancelPendingJobForAttempt(turn.attemptId)
                                ExamTurnFlowState.TRANSCRIPTION_FAILED
                            } else {
                                turn.flowState
                            }
                            store.upsertExamTurn(
                                turn.copy(
                                    flowState = nextState,
                                    finalAudioPath = null,
                                    audioFilePresent = false,
                                    updatedAtEpochMs = now
                                )
                            )
                            missingMarked++
                        }
                    }
                }
            }
        }

        val dispatched = dispatcher.dispatchQueuedJobs()
        enforceRetentionPolicy(currentGen)

        return ReconcileReport(
            deletedStaleGenerationDirs = deletedStaleDirs,
            rescuedAudioTurns = rescuedCount,
            interruptedTurns = interruptedCount,
            orphansDeleted = orphansDeleted,
            missingAudioMarked = missingMarked,
            dispatchedJobs = dispatched
        )
    }

    suspend fun deleteSingleAttempt(attemptId: String) {
        val turn = store.getExamTurn(attemptId)
        store.runInTransaction {
            store.cancelPendingJobForAttempt(attemptId)
            store.deleteExamTurn(attemptId)
        }
        scheduler.cancelUniqueTurnWork(attemptId)
        turn?.finalAudioPath?.let { File(it).delete() }
        turn?.tempAudioPath?.let { File(it).delete() }
    }

    suspend fun deleteSingleSession(sessionUuid: String) {
        val turns = store.listExamTurns(sessionUuid)
        store.runInTransaction {
            store.cancelPendingJobsForSession(sessionUuid)
            store.deleteExamSession(sessionUuid)
        }
        turns.forEach { t ->
            scheduler.cancelUniqueTurnWork(t.attemptId)
            t.finalAudioPath?.let { File(it).delete() }
            t.tempAudioPath?.let { File(it).delete() }
        }
    }

    /**
     * Truth predicate inside atomic Room/SQLite transaction: discards stale/deleted/replaced work.
     */
    suspend fun commitWorkerResult(
        jobId: String,
        attemptId: String,
        capturedGeneration: Long,
        onCommit: suspend (ExamTurn) -> ExamTurn
    ): WorkerCommitOutcome = store.runInTransaction {
        val currentGen = store.getGlobalDbGeneration()
        val job = store.getPendingJob(jobId)
        val turn = store.getExamTurn(attemptId)
        if (currentGen != capturedGeneration ||
            job == null ||
            job.canceled ||
            turn == null ||
            turn.attemptId != attemptId ||
            turn.capturedGlobalDbGeneration != capturedGeneration
        ) {
            return@runInTransaction WorkerCommitOutcome.DISCARDED_STALE
        }
        val nextTurn = onCommit(turn)
        store.upsertExamTurn(nextTurn)
        store.upsertPendingJob(
            job.copy(
                status = PendingJobStatus.SUCCEEDED,
                updatedAtEpochMs = clock.nowEpochMs()
            )
        )
        WorkerCommitOutcome.COMMITTED
    }

    suspend fun enforceRetentionPolicy(
        currentGen: Long,
        maxCompletedSessions: Int = 20,
        maxBytes: Long = 500L * 1024L * 1024L
    ) {
        val sessions = store.listExamSessions().filter { it.completed }
        val activeJobs = store.listDispatchableJobs().map { it.sessionUuid }.toSet()
        val completedSafe = sessions.filter { it.uuid !in activeJobs }

        val toCleanAudioFor = mutableSetOf<String>()
        if (completedSafe.size > maxCompletedSessions) {
            completedSafe.drop(maxCompletedSessions).forEach { toCleanAudioFor += it.uuid }
        }

        val dir = generationDir(currentGen)
        var totalSize = dir.listFiles()?.sumOf { it.length() } ?: 0L
        if (totalSize > maxBytes) {
            val oldestFirst = completedSafe.asReversed()
            for (sess in oldestFirst) {
                if (totalSize <= maxBytes) break
                if (sess.uuid !in toCleanAudioFor) {
                    toCleanAudioFor += sess.uuid
                    val turns = store.listExamTurns(sess.uuid)
                    val bytesInSess = turns.sumOf { t ->
                        t.finalAudioPath?.let { File(it).takeIf(File::exists)?.length() ?: 0L } ?: 0L
                    }
                    totalSize -= bytesInSess
                }
            }
        }

        if (toCleanAudioFor.isNotEmpty()) {
            store.runInTransaction {
                for (sessUuid in toCleanAudioFor) {
                    store.listExamTurns(sessUuid).forEach { turn ->
                        turn.finalAudioPath?.let { File(it).delete() }
                        if (turn.audioFilePresent) {
                            store.upsertExamTurn(
                                turn.copy(
                                    finalAudioPath = null,
                                    audioFilePresent = false,
                                    updatedAtEpochMs = clock.nowEpochMs()
                                )
                            )
                        }
                    }
                }
            }
        }
    }

    private fun extractAttemptId(fileName: String): String? = when {
        fileName.endsWith(".m4a.part") -> fileName.removeSuffix(".m4a.part")
        fileName.endsWith(".m4a") -> fileName.removeSuffix(".m4a")
        else -> null
    }

    data class ReconcileReport(
        val deletedStaleGenerationDirs: Int,
        val rescuedAudioTurns: Int,
        val interruptedTurns: Int,
        val orphansDeleted: Int,
        val missingAudioMarked: Int,
        val dispatchedJobs: Int
    )
}
