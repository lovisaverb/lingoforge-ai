package com.englishcoach.app

import com.englishcoach.app.core.data.InMemoryTransactionalCoachStore
import com.englishcoach.app.core.domain.PromptBuilder
import com.englishcoach.app.core.llm.FakeLlmProvider
import com.englishcoach.app.core.llm.LlmProvider
import com.englishcoach.app.core.llm.LlmRequest
import com.englishcoach.app.core.llm.LlmRequestExecutor
import com.englishcoach.app.core.llm.LlmResult
import com.englishcoach.app.core.llm.LlmUsage
import com.englishcoach.app.core.llm.SchemaKind
import com.englishcoach.app.core.model.*
import com.englishcoach.app.feature.exam.ExamConfig
import com.englishcoach.app.feature.exam.ExamReportBuilder
import com.englishcoach.app.feature.exam.ToeicGradingResult
import com.englishcoach.app.feature.exam.ToeicTurnEvalDetail
import com.englishcoach.app.feature.exam.evaluateToeicTurnStateless
import com.englishcoach.app.ui.exam.isPracticeAudioEvent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class Plan0018ToeicPracticeTest {

    @get:Rule
    val tmpDir = TemporaryFolder()

    private fun loadToeicConfigFromAssetsFile(): ExamConfig {
        val candidates = listOf(
            File("src/main/assets/exam_configs/toeic_v1.json"),
            File("app/src/main/assets/exam_configs/toeic_v1.json")
        )
        val file = candidates.firstOrNull { it.exists() }
            ?: error("Could not locate toeic_v1.json from ${File(".").absolutePath}")
        return Json { ignoreUnknownKeys = true }.decodeFromString(file.readText())
    }

    @Test
    fun toeicConfig_hasSampleAnswersForQ3ToQ11_andOldSnapshotsReadFromCurrentConfig() {
        val cfg = loadToeicConfigFromAssetsFile()
        assertEquals("toeic_v1.0", cfg.configVersion)
        assertEquals(11, cfg.items.size)
        for (i in 0..1) {
            assertNull(cfg.items[i].sampleAnswer)
            assertTrue(cfg.items[i].promptText.isNotBlank())
        }
        for (i in 2..10) {
            assertTrue("Missing sampleAnswer for Q${i + 1}", !cfg.items[i].sampleAnswer.isNullOrBlank())
        }
        assertTrue(cfg.items[3].groundTruthNotes!!.contains("No people are visible."))

        // Old snapshot without sampleAnswer field still displays current config's reference answer!
        val sess = ExamSession("s-old", ExamType.TOEIC, "Target 140", "toeic_v1.0", 1L, completed = true)
        val oldTurns = listOf(
            ExamTurn("t0", sess.uuid, 0, ExamTaskKind.TOEIC_READ_ALOUD, "{}", ExamTurnFlowState.PRACTICE_COMPLETED, 1L),
            ExamTurn("t2", sess.uuid, 2, ExamTaskKind.TOEIC_PICTURE_DESC, "{}", ExamTurnFlowState.EVALUATED, 1L, transcriptText = "Office.", evalJson = Json.encodeToString(ToeicTurnEvalDetail(1, "太短", "補細節")))
        )
        val report = ExamReportBuilder.build(sess, cfg, oldTurns)
        assertEquals(cfg.items[0].promptText, report.turnRows[0].sampleAnswer)
        assertEquals(cfg.items[2].sampleAnswer, report.turnRows[2].sampleAnswer)
        assertEquals(cfg.items[10].sampleAnswer, report.turnRows[10].sampleAnswer) // unanswered Q11 also shows reference answer
    }

    @Test
    fun practiceGrading_usesExactExamPrompt_doesNotMutateExamScore_andRetrySkipsTranscribe() = runTest {
        val cfg = loadToeicConfigFromAssetsFile()
        val store = InMemoryTransactionalCoachStore()
        val clock = FakeClock()
        val executor = LlmRequestExecutor(store, clock)
        val sess = ExamSession("s-prac", ExamType.TOEIC, "Target 140", "toeic_v1.0", 1L, completed = true)
        store.upsertExamSession(sess)

        val q5Turn = ExamTurn(
            attemptId = "t4-orig",
            sessionUuid = sess.uuid,
            itemIndex = 4,
            taskKind = ExamTaskKind.TOEIC_RESPOND_QUESTIONS,
            itemSnapshotJson = "{}",
            flowState = ExamTurnFlowState.EVALUATED,
            capturedGlobalDbGeneration = 1L,
            transcriptText = "Once.",
            evalJson = Json.encodeToString(ToeicTurnEvalDetail(1, "太簡略", "補上完整句子"))
        )
        store.upsertExamTurn(q5Turn)

        var transcribeCount = 0
        var lastReq: LlmRequest? = null
        var failEval = true

        val fake = object : LlmProvider {
            override val providerId = ProviderId.GEMINI
            override val capabilities = FakeLlmProvider().capabilities
            override suspend fun generateRawStructured(request: LlmRequest, apiKey: String): LlmResult<String> {
                lastReq = request
                return if (failEval) {
                    LlmResult.OutcomeUnknown("timeout", "e-${System.nanoTime()}")
                } else {
                    LlmResult.Ok(
                        """{"score":3,"reasonZh":"完整切題。","nextLevelZh":"已達滿分，保持語氣自然。","citedEvidence":["three times a week"],"improvedSample":"I attend online meetings three times a week."}""",
                        "raw",
                        LlmUsage(10, 0, 10),
                        "e-ok"
                    )
                }
            }
            override suspend fun transcribeAudio(audioFile: File, mimeType: String, modelId: String, apiKey: String, logicalOperationKey: String): LlmResult<String> {
                transcribeCount++
                return LlmResult.Ok("I attend online meetings about three times a week.", "raw", LlmUsage(), "tr-1")
            }
            override suspend fun listModels(apiKey: String) = Result.success(emptyList<String>())
        }

        val audioFile = tmpDir.newFile("practice_q5.m4a").apply { writeBytes(ByteArray(2048) { 1 }) }

        // 1. Fail during eval -> keeps transcript, does NOT write practice attempt
        val failRes = evaluateToeicTurnStateless(
            audioFile = audioFile,
            existingTranscript = null,
            existingTranscriptSource = null,
            item = cfg.items[4],
            logicalKeyPrefix = "practice_s-prac_4_1",
            transcriptionProvider = fake,
            transcriptionModel = "gemini-2.5-flash",
            transcriptionKey = "k",
            evalProvider = fake,
            evalModel = "gemini-2.5-flash",
            evalKey = "k",
            executor = executor
        )
        assertTrue(failRes is ToeicGradingResult.Failure)
        val failure = failRes as ToeicGradingResult.Failure
        assertEquals(1, transcribeCount)
        assertNotNull(failure.transcript)
        assertTrue(store.listPracticeAttempts(sess.uuid).isEmpty())

        // 2. Retry reusing transcript -> skips transcribeAudio, uses exact same system policy & schema!
        failEval = false
        val okRes = evaluateToeicTurnStateless(
            audioFile = audioFile,
            existingTranscript = failure.transcript,
            existingTranscriptSource = failure.transcriptSource,
            item = cfg.items[4],
            logicalKeyPrefix = "practice_s-prac_4_1",
            transcriptionProvider = fake,
            transcriptionModel = "gemini-2.5-flash",
            transcriptionKey = "k",
            evalProvider = fake,
            evalModel = "gemini-2.5-flash",
            evalKey = "k",
            executor = executor
        )
        assertTrue(okRes is ToeicGradingResult.Success)
        val success = okRes as ToeicGradingResult.Success
        assertEquals(1, transcribeCount) // Did NOT re-transcribe!
        assertEquals(SchemaKind.TOEIC_TURN_EVAL, lastReq?.schemaKind)
        assertEquals(PromptBuilder.toeicEvaluationSystemPolicy(ExamTaskKind.TOEIC_RESPOND_QUESTIONS), lastReq?.systemPolicy)
        assertEquals(3, success.score)

        store.insertPracticeAttempt(
            ExamPracticeAttempt(
                sessionUuid = sess.uuid,
                itemIndex = 4,
                transcript = success.transcript,
                score = success.score,
                maxScore = success.maxScore,
                evalJson = success.evalJson,
                createdAtEpochMs = clock.nowEpochMs()
            )
        )

        // Original exam turn & report score remain UNCHANGED (1 / 29), while practiceBestScore shows 3 (1 attempt)!
        assertEquals(1, Json { ignoreUnknownKeys = true }.decodeFromString<ToeicTurnEvalDetail>(store.getExamTurn(q5Turn.attemptId)!!.evalJson!!).score)
        val report = ExamReportBuilder.build(sess, cfg, store.listExamTurns(sess.uuid), emptyMap(), store.listPracticeAttempts(sess.uuid))
        assertEquals(1, report.toeicSummary?.earnedScore)
        assertEquals(29, report.toeicSummary?.maxScore)
        assertNull(report.toeicSummary?.estimatedInterval)
        assertEquals(1, report.turnRows[4].practiceAttemptCount)
        assertEquals(3, report.turnRows[4].practiceBestScore)
    }

    @Test
    fun practiceAudioEventGuard_separatesPracticeFromExamReducer() {
        assertTrue(isPracticeAudioEvent("${AppContainer.PRACTICE_RECORDING_PREFIX}sess_0_abcd"))
        assertFalse(isPracticeAudioEvent("a1b2c3d4-e5f6-7890-abcd-ef1234567890"))
    }
}
