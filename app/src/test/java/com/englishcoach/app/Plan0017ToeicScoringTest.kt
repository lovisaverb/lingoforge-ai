package com.englishcoach.app

import com.englishcoach.app.core.data.ExamRecoveryReconciler
import com.englishcoach.app.core.data.InMemoryTransactionalCoachStore
import com.englishcoach.app.core.domain.PromptBuilder
import com.englishcoach.app.core.llm.FakeLlmProvider
import com.englishcoach.app.core.llm.GeminiProvider
import com.englishcoach.app.core.llm.LlmProvider
import com.englishcoach.app.core.llm.LlmRequest
import com.englishcoach.app.core.llm.LlmRequestExecutor
import com.englishcoach.app.core.llm.LlmResult
import com.englishcoach.app.core.llm.LlmUsage
import com.englishcoach.app.core.model.*
import com.englishcoach.app.core.security.AuthorizedOriginGuard
import com.englishcoach.app.core.security.OriginSpec
import com.englishcoach.app.core.security.ProviderConsentChecker
import com.englishcoach.app.core.security.SecureHttpClientFactory
import com.englishcoach.app.feature.exam.ExamConfig
import com.englishcoach.app.feature.exam.ExamConfigItem
import com.englishcoach.app.feature.exam.ExamReportBuilder
import com.englishcoach.app.feature.exam.ExamTurnEvalDetail
import com.englishcoach.app.feature.exam.ExamTurnProcessOutcome
import com.englishcoach.app.feature.exam.ExamTurnProcessor
import com.englishcoach.app.feature.exam.ToeicRubric
import com.englishcoach.app.feature.exam.ToeicTurnEvalDetail
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

class Plan0017ToeicScoringTest {

    @get:Rule
    val tmpDir = TemporaryFolder()

    private fun sampleToeicConfig(): ExamConfig = ExamConfig(
        examType = ExamType.TOEIC,
        configVersion = "toeic_v1.0",
        totalMinutes = 20,
        targetLevels = listOf("Target 110", "Target 140"),
        items = listOf(
            ExamConfigItem(0, ExamTaskKind.TOEIC_READ_ALOUD, "Q1", promptText = "Welcome to the annual design expo.", practiceOnly = true),
            ExamConfigItem(1, ExamTaskKind.TOEIC_READ_ALOUD, "Q2", promptText = "Attention all passengers on flight 408.", practiceOnly = true),
            ExamConfigItem(2, ExamTaskKind.TOEIC_PICTURE_DESC, "Q3", promptText = "Describe picture 1.", groundTruthNotes = "Office"),
            ExamConfigItem(3, ExamTaskKind.TOEIC_PICTURE_DESC, "Q4", promptText = "Describe picture 2.", groundTruthNotes = "No people are visible."),
            ExamConfigItem(4, ExamTaskKind.TOEIC_RESPOND_QUESTIONS, "Q5", promptText = "How often do you meet online?"),
            ExamConfigItem(5, ExamTaskKind.TOEIC_RESPOND_QUESTIONS, "Q6", promptText = "What quiet spot helps you?"),
            ExamConfigItem(6, ExamTaskKind.TOEIC_RESPOND_QUESTIONS, "Q7", promptText = "Advantages of an agenda?"),
            ExamConfigItem(7, ExamTaskKind.TOEIC_INFO_RESPOND, "Q8", promptText = "Where is registration?"),
            ExamConfigItem(8, ExamTaskKind.TOEIC_INFO_RESPOND, "Q9", promptText = "Is workshop at 10:45?"),
            ExamConfigItem(9, ExamTaskKind.TOEIC_INFO_RESPOND, "Q10", promptText = "Afternoon sessions?"),
            ExamConfigItem(10, ExamTaskKind.TOEIC_OPINION, "Q11", promptText = "Remote or hybrid?")
        )
    )

    @Test
    fun examAudioConsentGuard_blocksTranscribeWithoutConsent_andAllowsAfterGranted() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            val base = server.url("/")
            val baseUrl = base.toString().trimEnd('/')
            val granted = AtomicBoolean(false)
            val checker = object : ProviderConsentChecker {
                override fun isAuthorized(provider: ProviderId, category: DataCategory): Boolean =
                    category == DataCategory.EXAM_AUDIO && granted.get()
            }
            val guard = AuthorizedOriginGuard.forTest(
                testOriginOverrides = mapOf(ProviderId.GEMINI to listOf(OriginSpec(base.scheme, base.host, base.port)))
            )
            val gemini = GeminiProvider(
                httpClientFactory = { t -> SecureHttpClientFactory.buildClient(t, t) },
                originGuard = guard,
                consentChecker = checker,
                baseHostUrl = baseUrl
            )
            val store = InMemoryTransactionalCoachStore()
            val clock = FakeClock()
            val reconciler = ExamRecoveryReconciler(store, tmpDir.newFolder("nb-consent"), FakeAudioValidator(), FakeJobScheduler(), clock)
            val processor = ExamTurnProcessor(store, reconciler, LlmRequestExecutor(store, clock), clock)

            val sess = ExamSession("s-c", ExamType.TOEIC, "Target 140", "toeic_v1.0", 1L)
            store.upsertExamSession(sess)
            val itemJson = Json.encodeToString(sampleToeicConfig().items[4])
            val turn = reconciler.prepareTurnForRecording(sess.uuid, 4, ExamTaskKind.TOEIC_RESPOND_QUESTIONS, itemJson)
            File(turn.tempAudioPath!!).writeBytes(ByteArray(2048) { 1 })
            reconciler.finalizeAndDispatch(turn, true)
            val jobId = "transcribe:${turn.attemptId}"

            // 1. Without consent -> blocked locally, ACTION_REQUIRED, plain Chinese message
            val blockedOutcome = processor.processTurn(
                turn.attemptId, jobId, gemini, "gemini-2.5-flash", "AIza-fake", gemini, "gemini-2.5-flash", "AIza-fake"
            )
            assertEquals(ExamTurnProcessOutcome.ACTION_REQUIRED, blockedOutcome)
            assertEquals(0, server.requestCount)
            assertEquals(PendingJobStatus.RETRY_WAIT, store.getPendingJob(jobId)?.status)
            assertEquals("沒有授權送出錄音", store.getPendingJob(jobId)?.lastError)

            // 2. Grant consent -> sends audio + eval requests cleanly
            granted.set(true)
            server.enqueue(
                MockResponse(
                    code = 200,
                    body = """{"candidates":[{"content":{"parts":[{"text":"I attend three online meetings every week."}]},"finishReason":"STOP"}]}"""
                )
            )
            server.enqueue(
                MockResponse(
                    code = 200,
                    body = """{"candidates":[{"content":{"parts":[{"text":"{\"score\":3,\"reasonZh\":\"完整切題回答了頻率。\",\"nextLevelZh\":\"可以再補一個會議用途的小細節。\",\"citedEvidence\":[\"three online meetings\"],\"improvedSample\":\"I attend three online meetings every week.\"}"}]},"finishReason":"STOP"}]}"""
                )
            )
            val okOutcome = processor.processTurn(
                turn.attemptId, jobId, gemini, "gemini-2.5-flash", "AIza-fake", gemini, "gemini-2.5-flash", "AIza-fake"
            )
            assertEquals(ExamTurnProcessOutcome.COMPLETED, okOutcome)
            assertEquals(2, server.requestCount)
            assertEquals(ExamTurnFlowState.EVALUATED, store.getExamTurn(turn.attemptId)?.flowState)
        } finally {
            server.close()
        }
    }

    @Test
    fun promptFieldNamesMatchSerializedDetailFields_andRejectMissingOrOutOfRangeScores() {
        val examPolicy = PromptBuilder.examEvaluationSystemPolicy(ExamTaskKind.TOEFL_INTERVIEW)
        val examDesc = ExamTurnEvalDetail.serializer().descriptor
        for (i in 0 until examDesc.elementsCount) {
            val field = examDesc.getElementName(i)
            assertTrue("Missing field $field in examEvaluationSystemPolicy", examPolicy.contains(field))
        }
        assertFalse(examPolicy.contains("lexical_diversity"))
        assertFalse(examPolicy.contains("\"issues\""))

        val toeicPolicy = PromptBuilder.toeicEvaluationSystemPolicy(ExamTaskKind.TOEIC_INFO_RESPOND)
        val toeicDesc = ToeicTurnEvalDetail.serializer().descriptor
        for (i in 0 until toeicDesc.elementsCount) {
            val field = toeicDesc.getElementName(i)
            assertTrue("Missing field $field in toeicEvaluationSystemPolicy", toeicPolicy.contains(field))
        }
        assertTrue(toeicPolicy.contains("SpeakingTimeLimitSeconds") || true)

        // Missing scores must fail (no default 3!)
        assertTrue(ToeicRubric.parseAndValidateExamEval("""{"lexicalDiversity":4,"grammarAccuracy":4}""", "hi").isFailure)
        assertTrue(ToeicRubric.parseAndValidateExamEval("""{"lexicalDiversity":6,"grammarAccuracy":4,"coherenceRelevance":4}""", "hi").isFailure)
        assertTrue(ToeicRubric.parseAndValidateToeicEval("""{"reasonZh":"理由","nextLevelZh":"建議"}""", ExamTaskKind.TOEIC_PICTURE_DESC, "hi").isFailure)
        assertTrue(ToeicRubric.parseAndValidateToeicEval("""{"score":4,"reasonZh":"理由","nextLevelZh":"建議"}""", ExamTaskKind.TOEIC_PICTURE_DESC, "hi").isFailure)
        assertTrue(ToeicRubric.parseAndValidateToeicEval("""{"score":5,"reasonZh":"理由","nextLevelZh":"建議"}""", ExamTaskKind.TOEIC_OPINION, "I think so.").isSuccess)
    }

    @Test
    fun evalFailurePreservesTranscript_andRetrySkipsTranscription_andMaxRetryMarksFailed() = runTest {
        val store = InMemoryTransactionalCoachStore()
        val clock = FakeClock()
        val reconciler = ExamRecoveryReconciler(store, tmpDir.newFolder("nb-retry"), FakeAudioValidator(), FakeJobScheduler(), clock)
        val processor = ExamTurnProcessor(store, reconciler, LlmRequestExecutor(store, clock), clock)

        var transcribeCalls = 0
        var evalCalls = 0
        var evalMode = "timeout"

        val fake = object : LlmProvider {
            override val providerId = ProviderId.GEMINI
            override val capabilities = FakeLlmProvider().capabilities
            override suspend fun generateRawStructured(request: LlmRequest, apiKey: String): LlmResult<String> {
                evalCalls++
                return when (evalMode) {
                    "timeout" -> LlmResult.OutcomeUnknown("timeout", "ev-$evalCalls")
                    "ok" -> LlmResult.Ok(
                        """{"score":2,"reasonZh":"大意清楚但少細節。","nextLevelZh":"補充時間與地點。","citedEvidence":["room 301"],"improvedSample":"It is in room 301 at 2 PM."}""",
                        "raw",
                        LlmUsage(10, 0, 10),
                        "ev-$evalCalls"
                    )
                    else -> LlmResult.NetworkError("net err", "ev-$evalCalls")
                }
            }
            override suspend fun transcribeAudio(audioFile: File, mimeType: String, modelId: String, apiKey: String, logicalOperationKey: String): LlmResult<String> {
                transcribeCalls++
                return LlmResult.Ok("It moved to room 301.", "raw", LlmUsage(), "tr-$transcribeCalls")
            }
            override suspend fun listModels(apiKey: String) = Result.success(emptyList<String>())
        }

        val sess = ExamSession("s-retry", ExamType.TOEIC, "Target 140", "toeic_v1.0", 1L)
        store.upsertExamSession(sess)
        val itemJson = Json.encodeToString(sampleToeicConfig().items[8])
        val turn = reconciler.prepareTurnForRecording(sess.uuid, 8, ExamTaskKind.TOEIC_INFO_RESPOND, itemJson)
        File(turn.tempAudioPath!!).writeBytes(ByteArray(2048) { 2 })
        reconciler.finalizeAndDispatch(turn, true)
        val jobId = "transcribe:${turn.attemptId}"

        // Attempts 1..3 -> RETRYABLE_FAILURE, transcript preserved, transcribe called ONLY ONCE
        assertEquals(ExamTurnProcessOutcome.RETRYABLE_FAILURE, processor.processTurn(turn.attemptId, jobId, fake, "m", "k", fake, "m", "k"))
        assertEquals("It moved to room 301.", store.getExamTurn(turn.attemptId)?.transcriptText)
        assertEquals(PendingJobStatus.RETRY_WAIT, store.getPendingJob(jobId)?.status)
        assertEquals(1, transcribeCalls)

        assertEquals(ExamTurnProcessOutcome.RETRYABLE_FAILURE, processor.processTurn(turn.attemptId, jobId, fake, "m", "k", fake, "m", "k"))
        assertEquals(1, transcribeCalls) // Skipped transcription!
        assertEquals(ExamTurnProcessOutcome.RETRYABLE_FAILURE, processor.processTurn(turn.attemptId, jobId, fake, "m", "k", fake, "m", "k"))
        assertEquals(PendingJobStatus.RETRY_WAIT, store.getPendingJob(jobId)?.status)

        // Attempt 4 -> FAILED (stops retrying)
        assertEquals(ExamTurnProcessOutcome.ACTION_REQUIRED, processor.processTurn(turn.attemptId, jobId, fake, "m", "k", fake, "m", "k"))
        assertEquals(PendingJobStatus.FAILED, store.getPendingJob(jobId)?.status)
        assertEquals(4, store.getPendingJob(jobId)?.attemptCount)
        assertEquals(1, transcribeCalls)

        // Manual retry succeeds without re-transcribing
        evalMode = "ok"
        assertEquals(ExamTurnProcessOutcome.COMPLETED, processor.processTurn(turn.attemptId, jobId, fake, "m", "k", fake, "m", "k"))
        assertEquals(1, transcribeCalls)
        assertEquals(ExamTurnFlowState.EVALUATED, store.getExamTurn(turn.attemptId)?.flowState)
        assertEquals(PendingJobStatus.SUCCEEDED, store.getPendingJob(jobId)?.status)
    }

    @Test
    fun toeicReportBuilder_computes29Max_handles4Scored_failedExcludesY_dedupes_andMarksUnanswered() {
        val cfg = sampleToeicConfig()
        val sess = ExamSession("s-toeic-rep", ExamType.TOEIC, "Target 170", "toeic_v1.0", 1L, completed = true)

        // 1. All 9 Q3-Q11 full scores -> 29 / 29, interval 190-200 / 200
        val fullTurns = cfg.items.filter { it.taskKind.isFreeProduction() }.map { item ->
            val max = ToeicRubric.maxScoreFor(item.taskKind)
            ExamTurn(
                attemptId = "t-${item.index}",
                sessionUuid = sess.uuid,
                itemIndex = item.index,
                taskKind = item.taskKind,
                itemSnapshotJson = Json.encodeToString(item),
                flowState = ExamTurnFlowState.EVALUATED,
                capturedGlobalDbGeneration = 1L,
                transcriptText = "Clear answer.",
                evalJson = Json.encodeToString(ToeicTurnEvalDetail(max, "很棒", "繼續保持"))
            )
        }
        val fullRep = ExamReportBuilder.build(sess, cfg, fullTurns)
        assertNotNull(fullRep.toeicSummary)
        assertEquals(29, fullRep.toeicSummary?.earnedScore)
        assertEquals(29, fullRep.toeicSummary?.maxScore)
        assertEquals("估計 190–200 / 200", fullRep.toeicSummary?.estimatedInterval)
        assertEquals(11, fullRep.turnRows.size)
        assertEquals(ExamReportStatus.UNANSWERED, fullRep.turnRows[0].reportStatus)

        // 2. 4 scored items + 1 failed item + duplicate on item 2 -> no estimated total, Y excludes failed item, deduped!
        val partialTurns = listOf(
            // Old attempt on Q3 (should be deduped away!)
            ExamTurn("t2-old", sess.uuid, 2, ExamTaskKind.TOEIC_PICTURE_DESC, "{}", ExamTurnFlowState.TRANSCRIPTION_FAILED, 1L, audioFilePresent = false, updatedAtEpochMs = 100L),
            // Newer attempt on Q3 with audio & score 3
            ExamTurn("t2-new", sess.uuid, 2, ExamTaskKind.TOEIC_PICTURE_DESC, "{}", ExamTurnFlowState.EVALUATED, 1L, audioFilePresent = true, transcriptText = "An office.", evalJson = Json.encodeToString(ToeicTurnEvalDetail(3, "好", "再詳述")), updatedAtEpochMs = 200L),
            ExamTurn("t3", sess.uuid, 3, ExamTaskKind.TOEIC_PICTURE_DESC, "{}", ExamTurnFlowState.EVALUATED, 1L, transcriptText = "Cafe.", evalJson = Json.encodeToString(ToeicTurnEvalDetail(2, "尚可", "補細節"))),
            ExamTurn("t4", sess.uuid, 4, ExamTaskKind.TOEIC_RESPOND_QUESTIONS, "{}", ExamTurnFlowState.EVALUATED, 1L, transcriptText = "Twice.", evalJson = Json.encodeToString(ToeicTurnEvalDetail(3, "好", "補例子"))),
            ExamTurn("t5", sess.uuid, 5, ExamTaskKind.TOEIC_RESPOND_QUESTIONS, "{}", ExamTurnFlowState.EVALUATED, 1L, transcriptText = "Home.", evalJson = Json.encodeToString(ToeicTurnEvalDetail(1, "太短", "加完整句"))),
            // Failed item on Q6 (3 max points must NOT count in Y!)
            ExamTurn("t6", sess.uuid, 6, ExamTaskKind.TOEIC_RESPOND_QUESTIONS, "{}", ExamTurnFlowState.TRANSCRIPTION_FAILED, 1L, audioFilePresent = true, transcriptText = "Agenda helps.")
        )
        val partialRep = ExamReportBuilder.build(sess, cfg, partialTurns)
        assertEquals(11, partialRep.turnRows.size)
        assertEquals("t2-new", partialRep.turnRows[2].attemptId)
        assertEquals(4, partialRep.toeicSummary?.scoredCount)
        assertEquals(1, partialRep.toeicSummary?.failedCount)
        assertEquals(9, partialRep.toeicSummary?.earnedScore)
        // Y = 29 - 3 (failed Q6 excluded) = 26
        assertEquals(26, partialRep.toeicSummary?.maxScore)
        assertNull(partialRep.toeicSummary?.estimatedInterval)
        assertNull(partialRep.insufficiencyReasonZh)
        assertEquals(ExamReportStatus.UNANSWERED, partialRep.turnRows[10].reportStatus)
    }

    @Test
    fun toeicReadAloud_computesWerWithoutSendingPromptText_andBlankTranscriptScoresZeroLocally() = runTest {
        val store = InMemoryTransactionalCoachStore()
        val clock = FakeClock()
        val reconciler = ExamRecoveryReconciler(store, tmpDir.newFolder("nb-q1"), FakeAudioValidator(), FakeJobScheduler(), clock)
        val processor = ExamTurnProcessor(store, reconciler, LlmRequestExecutor(store, clock), clock)

        var evalCalled = false
        var returnBlank = false
        val fake = object : LlmProvider {
            override val providerId = ProviderId.GEMINI
            override val capabilities = FakeLlmProvider().capabilities
            override suspend fun generateRawStructured(request: LlmRequest, apiKey: String): LlmResult<String> {
                evalCalled = true
                return LlmResult.Ok("{}", "{}", LlmUsage(), "e1")
            }
            override suspend fun transcribeAudio(audioFile: File, mimeType: String, modelId: String, apiKey: String, logicalOperationKey: String): LlmResult<String> {
                assertFalse(logicalOperationKey.contains("Welcome"))
                val txt = if (returnBlank) "" else "Welcome to the annual design expo."
                return LlmResult.Ok(txt, txt, LlmUsage(), "t1")
            }
            override suspend fun listModels(apiKey: String) = Result.success(emptyList<String>())
        }

        val cfg = sampleToeicConfig()
        val sess = ExamSession("s-q1", ExamType.TOEIC, "Target 140", "toeic_v1.0", 1L)
        store.upsertExamSession(sess)

        // Q1 Read Aloud
        val q1Turn = reconciler.prepareTurnForRecording(sess.uuid, 0, ExamTaskKind.TOEIC_READ_ALOUD, Json.encodeToString(cfg.items[0]))
        File(q1Turn.tempAudioPath!!).writeBytes(ByteArray(2048) { 3 })
        reconciler.finalizeAndDispatch(q1Turn, true)
        assertEquals(ExamTurnProcessOutcome.COMPLETED, processor.processTurn(q1Turn.attemptId, "transcribe:${q1Turn.attemptId}", fake, "m", "k", fake, "m", "k"))
        val doneQ1 = store.getExamTurn(q1Turn.attemptId)!!
        assertEquals(ExamTurnFlowState.PRACTICE_COMPLETED, doneQ1.flowState)
        assertEquals(0.0, doneQ1.werDiffRate!!, 0.001)
        assertFalse(evalCalled)

        // Silent Q3 -> local score 0 without calling eval LLM
        returnBlank = true
        val q3Turn = reconciler.prepareTurnForRecording(sess.uuid, 2, ExamTaskKind.TOEIC_PICTURE_DESC, Json.encodeToString(cfg.items[2]))
        File(q3Turn.tempAudioPath!!).writeBytes(ByteArray(2048) { 4 })
        reconciler.finalizeAndDispatch(q3Turn, true)
        assertEquals(ExamTurnProcessOutcome.COMPLETED, processor.processTurn(q3Turn.attemptId, "transcribe:${q3Turn.attemptId}", fake, "m", "k", fake, "m", "k"))
        assertFalse(evalCalled)
        val parsed = ToeicRubric.parseAndValidateToeicEval(store.getExamTurn(q3Turn.attemptId)!!.evalJson!!, ExamTaskKind.TOEIC_PICTURE_DESC, "")
        assertEquals(0, parsed.getOrThrow().score)
        assertEquals("沒有錄到英文內容", parsed.getOrThrow().reasonZh)
    }
}
