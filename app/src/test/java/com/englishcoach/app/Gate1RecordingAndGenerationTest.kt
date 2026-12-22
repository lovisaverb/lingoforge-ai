package com.englishcoach.app

import com.englishcoach.app.core.data.*
import com.englishcoach.app.core.domain.PromptBuilder
import com.englishcoach.app.core.llm.FakeLlmProvider
import com.englishcoach.app.core.llm.LlmRequestExecutor
import com.englishcoach.app.core.model.*
import com.englishcoach.app.feature.exam.ExamTurnProcessOutcome
import com.englishcoach.app.feature.exam.ExamTurnProcessor
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class FakeClock(private var elapsed: Long = 1_000L, private var epoch: Long = 1_700_000_000_000L) : MonotonicClock {
    override fun elapsedRealtimeMs(): Long = elapsed
    override fun nowEpochMs(): Long = epoch
    fun advanceMs(ms: Long) {
        elapsed += ms
        epoch += ms
    }
}

class FakeJobScheduler : BackgroundJobScheduler {
    val enqueued = mutableListOf<Pair<String, String>>()
    val canceledAttempts = mutableListOf<String>()
    var cancelAllCount = 0

    override fun enqueueUniqueTurnWork(attemptId: String, jobId: String) {
        enqueued += attemptId to jobId
    }

    override fun cancelUniqueTurnWork(attemptId: String) {
        canceledAttempts += attemptId
    }

    override fun cancelAllJobs() {
        cancelAllCount++
    }
}

class FakeAudioValidator(private val durationMs: Long = 5_000L) : AudioContainerValidator {
    override fun validate(file: File): AudioValidationResult {
        return if (file.exists() && file.length() > 1024L) {
            AudioValidationResult.Valid(durationMs)
        } else {
            AudioValidationResult.Invalid("invalid fake container")
        }
    }
}

class Gate1RecordingAndGenerationTest {

    @get:Rule
    val tmpDir = TemporaryFolder()

    private lateinit var store: InMemoryTransactionalCoachStore
    private lateinit var scheduler: FakeJobScheduler
    private lateinit var clock: FakeClock
    private lateinit var reconciler: ExamRecoveryReconciler
    private lateinit var noBackupDir: File

    @Before
    fun setup() {
        store = InMemoryTransactionalCoachStore()
        scheduler = FakeJobScheduler()
        clock = FakeClock()
        noBackupDir = tmpDir.newFolder("no_backup")
        reconciler = ExamRecoveryReconciler(store, noBackupDir, FakeAudioValidator(), scheduler, clock)
    }

    @Test
    fun gate1a_crashAfterRenameBeforeDbCommit_rescuesAudioAndDispatchesOnce() = runTest {
        val sess = ExamSession(
            uuid = "sess-1a",
            examType = ExamType.TOEFL_2026,
            targetLevelLabel = "Band 5.0",
            examConfigVersion = "toefl_2026_v1.0",
            capturedGlobalDbGeneration = 1L
        )
        store.upsertExamSession(sess)
        val turn = reconciler.prepareTurnForRecording(sess.uuid, 7, ExamTaskKind.TOEFL_INTERVIEW, "{}")
        File(turn.tempAudioPath!!).writeBytes(ByteArray(2048) { 1 })

        // Seal on disk (.part -> .m4a), then simulate FORCE KILL before DB commit!
        val validation = reconciler.sealTempFileToFinal(turn, stopSucceeded = true)
        assertTrue(validation is AudioValidationResult.Valid)
        assertEquals(ExamTurnFlowState.RECORDING_IN_PROGRESS, store.getExamTurn(turn.attemptId)!!.flowState)
        assertEquals(0, scheduler.enqueued.size)

        // App restarts -> ExamRecoveryReconciler runs Case A
        val report = reconciler.reconcileOnStartup()
        assertEquals(1, report.rescuedAudioTurns)
        assertEquals(1, scheduler.enqueued.size)

        val rescued = store.getExamTurn(turn.attemptId)!!
        assertEquals(ExamTurnFlowState.AUDIO_READY, rescued.flowState)
        assertTrue(rescued.audioFilePresent)
        assertTrue(File(rescued.finalAudioPath!!).exists())

        // Execute worker once -> exactly 1 transcription & evaluation
        val fakeLlm = FakeLlmProvider()
        val processor = ExamTurnProcessor(store, reconciler, LlmRequestExecutor(store, clock), clock)
        val outcome = processor.processTurn(
            turn.attemptId, "transcribe:${turn.attemptId}", fakeLlm, "m", "k", fakeLlm, "m", "k"
        )
        assertEquals(ExamTurnProcessOutcome.COMPLETED, outcome)
        assertEquals(ExamTurnFlowState.EVALUATED, store.getExamTurn(turn.attemptId)!!.flowState)
    }

    @Test
    fun gate1b_crashAfterDbCommitBeforeEnqueue_redispachesOnRestart() = runTest {
        val sess = ExamSession(
            uuid = "sess-1b",
            examType = ExamType.IELTS,
            targetLevelLabel = "Band 6.5",
            examConfigVersion = "ielts_v1.0",
            capturedGlobalDbGeneration = 1L
        )
        store.upsertExamSession(sess)
        val turn = reconciler.prepareTurnForRecording(sess.uuid, 0, ExamTaskKind.IELTS_PART1, "{}")
        File(turn.tempAudioPath!!).writeBytes(ByteArray(2048) { 2 })

        val validation = reconciler.sealTempFileToFinal(turn, stopSucceeded = true)
        val (readyTurn, job) = reconciler.commitSealedTurnInDb(turn, validation)
        assertNotNull(job)
        assertEquals(ExamTurnFlowState.AUDIO_READY, readyTurn.flowState)
        // Simulate FORCE KILL BEFORE scheduler.enqueueUniqueTurnWork()!
        assertEquals(0, scheduler.enqueued.size)

        // Restart -> reconciler + PendingJobDispatcher re-dispatches exactly 1 job
        val report = reconciler.reconcileOnStartup()
        assertEquals(1, report.dispatchedJobs)
        assertEquals(listOf(turn.attemptId to "transcribe:${turn.attemptId}"), scheduler.enqueued)
    }

    @Test
    fun gate1c_replaceKillBeforeFileCleanup_wipesOldGenerationAndLeavesNoAudioOrJobs() = runTest {
        val sess = ExamSession(
            uuid = "sess-1c",
            examType = ExamType.TOEIC,
            targetLevelLabel = "Target 170",
            examConfigVersion = "toeic_v1.0",
            capturedGlobalDbGeneration = 1L
        )
        store.upsertExamSession(sess)
        val turn = reconciler.prepareTurnForRecording(sess.uuid, 2, ExamTaskKind.TOEIC_PICTURE_DESC, "{}")
        File(turn.tempAudioPath!!).writeBytes(ByteArray(2048) { 3 })
        reconciler.finalizeAndDispatch(turn, stopSucceeded = true)
        val oldAudio = File(store.getExamTurn(turn.attemptId)!!.finalAudioPath!!)
        assertTrue(oldAudio.exists())

        // Craft backup containing SAME attemptId and even malicious RECORDING_IN_PROGRESS transient state
        val backupPayload = CoachBackupPayload(
            schemaVersion = 1,
            includesAudioFiles = false,
            examSessions = listOf(sess),
            examTurns = listOf(
                turn.copy(
                    flowState = ExamTurnFlowState.RECORDING_IN_PROGRESS,
                    finalAudioPath = null,
                    audioFilePresent = false
                )
            )
        )
        // Simulate Replace commit incrementing globalDbGeneration -> 2 WITHOUT deleting old gen_1 files (kill window)
        store.runInTransaction {
            val newGen = store.incrementGlobalDbGeneration()
            assertEquals(2L, newGen)
            store.clearAllUserContentForReplace()
            store.upsertExamSession(sess.copy(capturedGlobalDbGeneration = newGen))
            // Import normalizes RECORDING_IN_PROGRESS -> INTERRUPTED via BackupManager rules
            val mgr = BackupManager(store, noBackupDir, scheduler, clock)
            mgr.parseAndValidate(kotlinx.serialization.json.Json.encodeToString(CoachBackupPayload.serializer(), backupPayload))
            store.upsertExamTurn(
                turn.copy(
                    flowState = ExamTurnFlowState.INTERRUPTED,
                    capturedGlobalDbGeneration = newGen,
                    tempAudioPath = null,
                    finalAudioPath = null,
                    audioFilePresent = false
                )
            )
        }
        // Old gen_1 file STILL sits on disk before cleanup!
        assertTrue(oldAudio.exists())

        // Restart reconciler -> deletes stale gen_1/ directory, keeps new row with audioFilePresent = false and 0 jobs!
        scheduler.enqueued.clear()
        val report = reconciler.reconcileOnStartup()
        assertFalse(oldAudio.exists())
        assertEquals(1, report.deletedStaleGenerationDirs)
        assertEquals(0, report.rescuedAudioTurns)
        assertEquals(0, scheduler.enqueued.size)
        val restoredTurn = store.getExamTurn(turn.attemptId)!!
        assertFalse(restoredTurn.audioFilePresent)
        assertNull(restoredTurn.finalAudioPath)
        assertEquals(0, store.listDispatchableJobs().size)
    }

    @Test
    fun concurrentExamAandB_deleteExamA_discardsAAndCompletesB() = runTest {
        val sessA = ExamSession("sess-A", ExamType.IELTS, "Band 7.0", "ielts_v1.0", 1L)
        val sessB = ExamSession("sess-B", ExamType.IELTS, "Band 7.0", "ielts_v1.0", 1L)
        store.upsertExamSession(sessA)
        store.upsertExamSession(sessB)

        val turnA = reconciler.prepareTurnForRecording("sess-A", 0, ExamTaskKind.IELTS_PART1, "{}")
        val turnB = reconciler.prepareTurnForRecording("sess-B", 0, ExamTaskKind.IELTS_PART1, "{}")
        File(turnA.tempAudioPath!!).writeBytes(ByteArray(2048) { 4 })
        File(turnB.tempAudioPath!!).writeBytes(ByteArray(2048) { 5 })
        reconciler.finalizeAndDispatch(turnA, true)
        reconciler.finalizeAndDispatch(turnB, true)

        // Delete A while both jobs are in flight
        reconciler.deleteSingleAttempt(turnA.attemptId)

        val fakeLlm = FakeLlmProvider()
        val processor = ExamTurnProcessor(store, reconciler, LlmRequestExecutor(store, clock), clock)

        val outcomeA = processor.processTurn(turnA.attemptId, "transcribe:${turnA.attemptId}", fakeLlm, "m", "k", fakeLlm, "m", "k")
        val outcomeB = processor.processTurn(turnB.attemptId, "transcribe:${turnB.attemptId}", fakeLlm, "m", "k", fakeLlm, "m", "k")

        assertEquals(ExamTurnProcessOutcome.DISCARDED_STALE, outcomeA)
        assertNull(store.getExamTurn(turnA.attemptId))
        assertEquals(ExamTurnProcessOutcome.COMPLETED, outcomeB)
        assertEquals(ExamTurnFlowState.EVALUATED, store.getExamTurn(turnB.attemptId)!!.flowState)
        assertEquals(0, scheduler.cancelAllCount) // global tag NOT canceled!
    }

    @Test
    fun backupMergePreservesLocalAudio_replaceClearsAndNormalizesTransientState() = runTest {
        val backupMgr = BackupManager(store, noBackupDir, scheduler, clock)
        val sess = ExamSession("sess-M", ExamType.TOEFL_2026, "Band 5.0", "toefl_2026_v1.0", 1L)
        store.upsertExamSession(sess)
        val turn = reconciler.prepareTurnForRecording("sess-M", 7, ExamTaskKind.TOEFL_INTERVIEW, "{}")
        File(turn.tempAudioPath!!).writeBytes(ByteArray(2048) { 7 })
        reconciler.finalizeAndDispatch(turn, true)

        val jsonStr = backupMgr.exportPureJson()
        val (_, parsed) = backupMgr.parseAndValidate(jsonStr)
        // Inject transient RECORDING_IN_PROGRESS into JSON payload to test normalization
        val dirtyPayload = parsed.copy(
            examTurns = parsed.examTurns.map { it.copy(flowState = ExamTurnFlowState.RECORDING_IN_PROGRESS) }
        )

        // Test 1: MERGE preserves existing local .m4a file on disk!
        backupMgr.importValidated(dirtyPayload, BackupRestoreMode.MERGE)
        val afterMerge = store.getExamTurn(turn.attemptId)!!
        assertTrue(afterMerge.audioFilePresent)
        assertTrue(File(afterMerge.finalAudioPath!!).exists())

        // Test 2: REPLACE removes old gen_1 audio, normalizes RECORDING_IN_PROGRESS -> INTERRUPTED, sets audioFilePresent=false
        backupMgr.importValidated(dirtyPayload, BackupRestoreMode.REPLACE)
        val afterReplace = store.getExamTurn(turn.attemptId)!!
        assertFalse(afterReplace.audioFilePresent)
        assertNull(afterReplace.finalAudioPath)
        assertEquals(ExamTurnFlowState.INTERRUPTED, afterReplace.flowState)
        assertEquals(0, reconciler.generationDir(1L).listFiles()?.size ?: 0)
    }
}
