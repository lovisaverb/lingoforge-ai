package com.englishcoach.app

import com.englishcoach.app.core.data.ExamRecoveryReconciler
import com.englishcoach.app.core.data.InMemoryTransactionalCoachStore
import com.englishcoach.app.core.domain.PromptBuilder
import com.englishcoach.app.core.llm.FakeLlmProvider
import com.englishcoach.app.core.llm.LlmProvider
import com.englishcoach.app.core.llm.LlmRequest
import com.englishcoach.app.core.llm.LlmRequestExecutor
import com.englishcoach.app.core.llm.LlmResult
import com.englishcoach.app.core.llm.LlmUsage
import com.englishcoach.app.core.model.*
import com.englishcoach.app.feature.exam.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class Plan0019ScoringFollowupsTest {

    @get:Rule
    val tmpDir = TemporaryFolder()

    private fun toeicConfig(): ExamConfig = ExamConfig(
        examType = ExamType.TOEIC,
        configVersion = "toeic_v1.0",
        totalMinutes = 20,
        targetLevels = listOf("Target 140"),
        items = (0..10).map { idx ->
            val kind = when (idx) {
                0, 1 -> ExamTaskKind.TOEIC_READ_ALOUD
                2, 3 -> ExamTaskKind.TOEIC_PICTURE_DESC
                4, 5, 6 -> ExamTaskKind.TOEIC_RESPOND_QUESTIONS
                7, 8, 9 -> ExamTaskKind.TOEIC_INFO_RESPOND
                else -> ExamTaskKind.TOEIC_OPINION
            }
            ExamConfigItem(
                index = idx,
                taskKind = kind,
                titleZh = "Q${idx + 1}",
                promptText = "Prompt $idx",
                speakSeconds = 30
            )
        }
    )

    @Test
    fun retryWaitCountsAsPending_andFailedCountsAsFailed_acrossExams() {
        val cfg = toeicConfig()
        val sess = ExamSession("s-0019", ExamType.TOEIC, "Target 140", cfg.configVersion, 1L, completed = true)
        val turns = listOf(
            ExamTurn("t2", sess.uuid, 2, ExamTaskKind.TOEIC_PICTURE_DESC, "{}", ExamTurnFlowState.AUDIO_READY, 1L, audioFilePresent = true),
            ExamTurn("t3", sess.uuid, 3, ExamTaskKind.TOEIC_PICTURE_DESC, "{}", ExamTurnFlowState.TRANSCRIPTION_FAILED, 1L, audioFilePresent = true, transcriptText = "Hello there"),
            ExamTurn("t4", sess.uuid, 4, ExamTaskKind.TOEIC_RESPOND_QUESTIONS, "{}", ExamTurnFlowState.TRANSCRIPTION_FAILED, 1L, audioFilePresent = true, transcriptText = "Yes I do")
        )
        val jobs = mapOf(
            "t2" to PendingJob("transcribe:t2", "t2", sess.uuid, 1L, status = PendingJobStatus.RETRY_WAIT, lastError = "網路連線失敗"),
            "t3" to PendingJob("transcribe:t3", "t3", sess.uuid, 1L, status = PendingJobStatus.RETRY_WAIT, lastError = "逾時（Grok 回應太慢）"),
            "t4" to PendingJob("transcribe:t4", "t4", sess.uuid, 1L, status = PendingJobStatus.FAILED, lastError = "金鑰無效")
        )

        val report = ExamReportBuilder.build(sess, cfg, turns, jobs)
        assertEquals(2, report.pendingItemCount)
        assertEquals(1, report.failedItemCount)
        assertEquals(2, report.toeicSummary?.pendingCount)
        assertEquals(1, report.toeicSummary?.failedCount)

        val row2 = report.turnRows.first { it.itemIndex == 2 }
        assertEquals(ExamReportStatus.PENDING_TRANSCRIPTION, row2.reportStatus)
        assertTrue(row2.isAutoRetrying)
        assertTrue(row2.canRetry)
        assertEquals("網路連線失敗", row2.lastError)

        val row3 = report.turnRows.first { it.itemIndex == 3 }
        assertEquals(ExamReportStatus.PENDING_TRANSCRIPTION, row3.reportStatus)
        assertTrue(row3.isAutoRetrying)
        assertTrue(row3.canRetry)
        assertEquals("逾時（Grok 回應太慢）", row3.lastError)

        val row4 = report.turnRows.first { it.itemIndex == 4 }
        assertEquals(ExamReportStatus.TRANSCRIPTION_FAILED, row4.reportStatus)
        assertFalse(row4.isAutoRetrying)
        assertTrue(row4.canRetry)
        assertEquals("金鑰無效", row4.lastError)
    }

    @Test
    fun noConsent_marksJobFailed() = runTest {
        val store = InMemoryTransactionalCoachStore()
        val clock = FakeClock()
        val reconciler = ExamRecoveryReconciler(store, tmpDir.newFolder("nb-0019-c"), FakeAudioValidator(), FakeJobScheduler(), clock)
        val processor = ExamTurnProcessor(store, reconciler, LlmRequestExecutor(store, clock), clock)

        val fake = object : LlmProvider {
            override val providerId = ProviderId.GEMINI
            override val capabilities = FakeLlmProvider().capabilities
            override suspend fun generateRawStructured(request: LlmRequest, apiKey: String) =
                LlmResult.AuthError("未授權傳送考試錄音", "e")
            override suspend fun transcribeAudio(audioFile: File, mimeType: String, modelId: String, apiKey: String, logicalOperationKey: String) =
                LlmResult.AuthError("未授權傳送考試錄音", "t")
            override suspend fun listModels(apiKey: String) = Result.success(emptyList<String>())
        }

        val sess = ExamSession("s-c19", ExamType.TOEIC, "Target 140", "toeic_v1.0", 1L)
        store.upsertExamSession(sess)
        val turn = reconciler.prepareTurnForRecording(sess.uuid, 4, ExamTaskKind.TOEIC_RESPOND_QUESTIONS, Json.encodeToString(toeicConfig().items[4]))
        File(turn.tempAudioPath!!).writeBytes(ByteArray(2048) { 1 })
        reconciler.finalizeAndDispatch(turn, true)
        val jobId = "transcribe:${turn.attemptId}"

        val outcome = processor.processTurn(turn.attemptId, jobId, fake, "m", "k", fake, "m", "k")
        assertEquals(ExamTurnProcessOutcome.ACTION_REQUIRED, outcome)
        assertEquals(PendingJobStatus.FAILED, store.getPendingJob(jobId)?.status)
        assertEquals("沒有授權送出錄音", store.getPendingJob(jobId)?.lastError)
    }

    @Test
    fun chineseOnlyTranscript_scoresZeroLocally_withoutCallingEvalModel() = runTest {
        var evalCalls = 0
        val fake = object : LlmProvider {
            override val providerId = ProviderId.GEMINI
            override val capabilities = FakeLlmProvider().capabilities
            override suspend fun generateRawStructured(request: LlmRequest, apiKey: String): LlmResult<String> {
                evalCalls++
                return LlmResult.Ok("""{"score":3,"reasonZh":"x","nextLevelZh":"y"}""", "raw", LlmUsage(), "e")
            }
            override suspend fun transcribeAudio(audioFile: File, mimeType: String, modelId: String, apiKey: String, logicalOperationKey: String) =
                LlmResult.Ok("這題我不知道怎麼回答", "raw", LlmUsage(), "t")
            override suspend fun listModels(apiKey: String) = Result.success(emptyList<String>())
        }
        val store = InMemoryTransactionalCoachStore()
        val clock = FakeClock()
        val audio = tmpDir.newFile("zh.m4a").apply { writeBytes(ByteArray(2048) { 1 }) }

        val res = evaluateToeicTurnStateless(
            audioFile = audio,
            existingTranscript = null,
            existingTranscriptSource = null,
            item = toeicConfig().items[10],
            logicalKeyPrefix = "zh-test",
            transcriptionProvider = fake,
            transcriptionModel = "m",
            transcriptionKey = "k",
            evalProvider = fake,
            evalModel = "m",
            evalKey = "k",
            executor = LlmRequestExecutor(store, clock)
        )
        assertTrue(res is ToeicGradingResult.Success)
        val ok = res as ToeicGradingResult.Success
        assertEquals(0, ok.score)
        assertEquals("沒有說英文", ok.toeicEval?.reasonZh)
        assertEquals(0, evalCalls)
        assertFalse(hasEnglishWord("這題我不知道 A"))
        assertTrue(hasEnglishWord("I work remotely."))
    }

    @Test
    fun toeicPrompt_containsEnglishOnlyAndTwoPartRules() {
        val policy = PromptBuilder.toeicEvaluationSystemPolicy(ExamTaskKind.TOEIC_INFO_RESPOND)
        assertTrue(policy.contains("- Only English counts. Ignore any part spoken in another language; if nothing relevant is said in English, the score is 0."))
        assertTrue(policy.contains("- For schedule and two-part questions, decide in this order: (a) a yes/no confirmation answered the wrong way round scores 1; (b) all requested key facts correct scores 3; (c) at least one requested key fact correct while another is wrong or missing scores 2, for example the right place with a wrong start time, or only one of two sessions listed; (d) no requested key fact correct scores 1."))
    }

    @Test
    fun blankTranscriptRetry_retranscribes_whileNonBlankReusesTranscript() = runTest {
        val store = InMemoryTransactionalCoachStore()
        val clock = FakeClock()
        val reconciler = ExamRecoveryReconciler(store, tmpDir.newFolder("nb-0019-b"), FakeAudioValidator(), FakeJobScheduler(), clock)
        val processor = ExamTurnProcessor(store, reconciler, LlmRequestExecutor(store, clock), clock)

        var transcribeCalls = 0
        var evalCalls = 0
        val fake = object : LlmProvider {
            override val providerId = ProviderId.GEMINI
            override val capabilities = FakeLlmProvider().capabilities
            override suspend fun generateRawStructured(request: LlmRequest, apiKey: String): LlmResult<String> {
                evalCalls++
                return LlmResult.Ok(
                    """{"score":4,"reasonZh":"切題且清楚。","nextLevelZh":"可多補充細節。","citedEvidence":["Hello"],"improvedSample":"Hello world."}""",
                    "raw", LlmUsage(), "e-$evalCalls"
                )
            }
            override suspend fun transcribeAudio(audioFile: File, mimeType: String, modelId: String, apiKey: String, logicalOperationKey: String): LlmResult<String> {
                transcribeCalls++
                return LlmResult.Ok("Hello everyone, I like reading.", "raw", LlmUsage(), "t-$transcribeCalls")
            }
            override suspend fun listModels(apiKey: String) = Result.success(emptyList<String>())
        }

        val sess = ExamSession("s-blank", ExamType.TOEFL_2026, "Band 4.5", "toefl_v1.0", 1L)
        store.upsertExamSession(sess)

        // Blank transcript with audio -> must re-transcribe!
        val tBlank = reconciler.prepareTurnForRecording(sess.uuid, 8, ExamTaskKind.TOEFL_INTERVIEW, Json.encodeToString(ExamConfigItem(index = 8, taskKind = ExamTaskKind.TOEFL_INTERVIEW, titleZh = "Q9", promptText = "Prompt")))
        File(tBlank.tempAudioPath!!).writeBytes(ByteArray(2048) { 2 })
        reconciler.finalizeAndDispatch(tBlank, true)
        store.upsertExamTurn(store.getExamTurn(tBlank.attemptId)!!.copy(transcriptText = "", transcriptSource = "GEMINI"))

        val jobBlank = "transcribe:${tBlank.attemptId}"
        val out1 = processor.processTurn(tBlank.attemptId, jobBlank, fake, "m", "k", fake, "m", "k")
        assertEquals(ExamTurnProcessOutcome.COMPLETED, out1)
        assertEquals(1, transcribeCalls)
        assertEquals("Hello everyone, I like reading.", store.getExamTurn(tBlank.attemptId)?.transcriptText)

        // Check report marks blankTranscriptWithAudio = true for old blank turn
        val cfg = ExamConfig(ExamType.TOEFL_2026, "toefl_v1.0", 20, listOf("Band 4.5"), listOf(ExamConfigItem(index = 8, taskKind = ExamTaskKind.TOEFL_INTERVIEW, titleZh = "Q9", promptText = "Prompt")))
        val oldBlank = store.getExamTurn(tBlank.attemptId)!!.copy(transcriptText = "", audioFilePresent = true, flowState = ExamTurnFlowState.EVALUATED, evalJson = null)
        val blankReport = ExamReportBuilder.build(sess, cfg, listOf(oldBlank))
        assertTrue(blankReport.turnRows.first().blankTranscriptWithAudio)
        assertTrue(blankReport.turnRows.first().canRetry)

        // Non-blank transcript -> must NOT re-transcribe!
        val tNonBlank = reconciler.prepareTurnForRecording(sess.uuid, 9, ExamTaskKind.TOEFL_INTERVIEW, Json.encodeToString(ExamConfigItem(index = 9, taskKind = ExamTaskKind.TOEFL_INTERVIEW, titleZh = "Q10", promptText = "Prompt")))
        File(tNonBlank.tempAudioPath!!).writeBytes(ByteArray(2048) { 2 })
        reconciler.finalizeAndDispatch(tNonBlank, true)
        store.upsertExamTurn(store.getExamTurn(tNonBlank.attemptId)!!.copy(transcriptText = "Hello my name is Alex.", transcriptSource = "GEMINI"))

        val jobNonBlank = "transcribe:${tNonBlank.attemptId}"
        val out2 = processor.processTurn(tNonBlank.attemptId, jobNonBlank, fake, "m", "k", fake, "m", "k")
        assertEquals(ExamTurnProcessOutcome.COMPLETED, out2)
        assertEquals(1, transcribeCalls) // Still 1!
    }
}
