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
import com.englishcoach.app.core.llm.SchemaKind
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

class Plan0021IeltsScoringTest {

    @get:Rule
    val tmpDir = TemporaryFolder()

    private fun ieltsConfig(): ExamConfig = ExamConfig(
        examType = ExamType.IELTS,
        configVersion = "ielts_v1.0",
        totalMinutes = 13,
        targetLevels = listOf("Band 5.5", "Band 6.5", "Band 7.5", "Band 8.5"),
        items = listOf(
            ExamConfigItem(index = 0, taskKind = ExamTaskKind.IELTS_PART1, titleZh = "P1-1", promptText = "Where you live?", speakSeconds = 35),
            ExamConfigItem(index = 1, taskKind = ExamTaskKind.IELTS_PART1, titleZh = "P1-2", promptText = "Screen breaks?", speakSeconds = 35),
            ExamConfigItem(index = 2, taskKind = ExamTaskKind.IELTS_PART1, titleZh = "P1-3", promptText = "Public transport?", speakSeconds = 35),
            ExamConfigItem(
                index = 3, taskKind = ExamTaskKind.IELTS_PART2_LONG_TURN, titleZh = "P2",
                stimulusHeader = "Describe a practical skill you learned outside school.",
                promptText = "Talk about a practical skill.",
                cueCardBullets = listOf("What the skill is", "How you learned it"),
                prepSeconds = 60, speakSeconds = 120
            ),
            ExamConfigItem(index = 4, taskKind = ExamTaskKind.IELTS_PART2_ROUNDING, titleZh = "P2R", promptText = "Would you recommend this skill?", speakSeconds = 25),
            ExamConfigItem(index = 5, taskKind = ExamTaskKind.IELTS_PART3, titleZh = "P3-1", promptText = "Practical skills vs AI?", speakSeconds = 55),
            ExamConfigItem(index = 6, taskKind = ExamTaskKind.IELTS_PART3, titleZh = "P3-2", promptText = "Schools teaching life skills?", speakSeconds = 55),
            ExamConfigItem(index = 7, taskKind = ExamTaskKind.IELTS_PART3, titleZh = "P3-3", promptText = "Lifelong learning?", speakSeconds = 55)
        )
    )

    @Test
    fun overallBandRounding_andStorageConversion() {
        assertEquals(5.5, IeltsTurnEvalDetail(6, 6, 5, "r", "n").overallBand, 0.0001)
        assertEquals(6.0, IeltsTurnEvalDetail(6, 6, 6, "r", "n").overallBand, 0.0001)
        assertEquals(5.5, IeltsTurnEvalDetail(5, 5, 6, "r", "n").overallBand, 0.0001)

        assertEquals(13, IeltsRubric.bandToStoredInt(6.5))
        assertEquals(6.5, IeltsRubric.storedIntToBand(13), 0.0001)
        assertEquals(18, IeltsRubric.bandToStoredInt(9.0))
        assertEquals(9.0, IeltsRubric.storedIntToBand(18), 0.0001)
        assertEquals(0, IeltsRubric.bandToStoredInt(0.0))
    }

    @Test
    fun weightedSummary_andMissingPart3BlocksEstimate() {
        val cfg = ieltsConfig()
        val sess = ExamSession("s-ielts", ExamType.IELTS, "Band 6.5", cfg.configVersion, 1L, completed = true)

        // All 3 parts present, Part 2 (120s) has higher band 8, Part 1 (35s*3) has band 5, Part 3 (55s*3) has band 6
        val turns = cfg.items.map { item ->
            val b = when (item.taskKind) {
                ExamTaskKind.IELTS_PART1 -> 5
                ExamTaskKind.IELTS_PART2_LONG_TURN -> 8
                ExamTaskKind.IELTS_PART2_ROUNDING -> 6
                ExamTaskKind.IELTS_PART3 -> 6
                else -> 6
            }
            val ev = IeltsTurnEvalDetail(b, b, b, "r", "n")
            ExamTurn("t-${item.index}", sess.uuid, item.index, item.taskKind, "{}", ExamTurnFlowState.EVALUATED, 1L, updatedAtEpochMs = 1L, transcriptText = "sample", evalJson = Json.encodeToString(ev))
        }
        val report = ExamReportBuilder.build(sess, cfg, turns)
        val s = report.ieltsSummary!!
        // Total weight = 35*3 + 120 + 25 + 55*3 = 105 + 120 + 25 + 165 = 415
        // Sum = 5*105 + 8*120 + 6*25 + 6*165 = 525 + 960 + 150 + 990 = 2625 -> 6.325 -> rounded 6.5
        assertEquals(6.5, s.overallBandAvg, 0.0001)
        assertEquals("6.0–7.0", s.estimatedBandInterval)
        assertNull(s.missingRequirementZh)

        // Missing Part 3 -> NO estimate!
        val noP3Turns = turns.take(5)
        val noP3Report = ExamReportBuilder.build(sess, cfg, noP3Turns)
        assertNull(noP3Report.ieltsSummary?.estimatedBandInterval)
        assertTrue(noP3Report.ieltsSummary?.missingRequirementZh?.contains("Part 3") == true)
    }

    @Test
    fun missingBandField_failsValidation() {
        assertTrue(
            IeltsRubric.parseAndValidateIeltsEval(
                """{"coherence":6,"lexical":6,"reasonZh":"ok","nextLevelZh":"tip"}""",
                "hi"
            ).isFailure
        )
        assertTrue(
            IeltsRubric.parseAndValidateIeltsEval(
                """{"coherence":10,"lexical":6,"grammar":6,"reasonZh":"ok","nextLevelZh":"tip"}""",
                "hi"
            ).isFailure
        )
        assertTrue(
            IeltsRubric.parseAndValidateIeltsEval(
                """{"coherence":6,"lexical":6,"grammar":5,"reasonZh":"ok","nextLevelZh":"tip","citedEvidence":["library"]}""",
                "I like the library."
            ).isSuccess
        )
    }

    @Test
    fun roundingOffTurn_includesPart2ContextInPayload() = runTest {
        val cfg = ieltsConfig()
        val store = InMemoryTransactionalCoachStore()
        val clock = FakeClock()
        val reconciler = ExamRecoveryReconciler(store, tmpDir.newFolder("nb-0021"), FakeAudioValidator(), FakeJobScheduler(), clock)
        val processor = ExamTurnProcessor(store, reconciler, LlmRequestExecutor(store, clock), clock) { cfg }

        var capturedPayload = ""
        val fake = object : LlmProvider {
            override val providerId = ProviderId.GEMINI
            override val capabilities = FakeLlmProvider().capabilities
            override suspend fun generateRawStructured(request: LlmRequest, apiKey: String): LlmResult<String> {
                capturedPayload = request.userPayload
                assertEquals(SchemaKind.IELTS_TURN_EVAL, request.schemaKind)
                return LlmResult.Ok(
                    """{"coherence":7,"lexical":6,"grammar":6,"reasonZh":"清楚。","nextLevelZh":"再展開一點。","citedEvidence":["cooking"],"improvedSample":"Yes, I would recommend cooking."}""",
                    "raw", LlmUsage(), "e-1"
                )
            }
            override suspend fun transcribeAudio(audioFile: File, mimeType: String, modelId: String, apiKey: String, logicalOperationKey: String) =
                LlmResult.Ok("Yes, I would recommend cooking to young people.", "raw", LlmUsage(), "t-1")
            override suspend fun listModels(apiKey: String) = Result.success(emptyList<String>())
        }

        val sess = ExamSession("s-p2r", ExamType.IELTS, "Band 6.5", cfg.configVersion, 1L)
        store.upsertExamSession(sess)
        val turn = reconciler.prepareTurnForRecording(sess.uuid, 4, ExamTaskKind.IELTS_PART2_ROUNDING, Json.encodeToString(cfg.items[4]))
        File(turn.tempAudioPath!!).writeBytes(ByteArray(2048) { 1 })
        reconciler.finalizeAndDispatch(turn, true)

        val outcome = processor.processTurn(turn.attemptId, "transcribe:${turn.attemptId}", fake, "m", "k", fake, "m", "k")
        assertEquals(ExamTurnProcessOutcome.COMPLETED, outcome)
        assertTrue("Expected Part 2 topic in rounding-off payload", capturedPayload.contains("Describe a practical skill"))
        assertTrue("Expected Part 2 cue bullet in rounding-off payload", capturedPayload.contains("What the skill is"))
    }

    @Test
    fun toeicAndToeflPrompts_remainUnchanged() {
        assertTrue(PromptBuilder.toeicEvaluationSystemPolicy(ExamTaskKind.TOEIC_OPINION).contains("You rate one TOEIC Speaking practice response"))
        assertTrue(PromptBuilder.toeflInterviewEvaluationSystemPolicy(ExamTaskKind.TOEFL_INTERVIEW).contains("Fillers such as \"uh\" or \"um\""))
        assertTrue(PromptBuilder.toeflListenRepeatEvaluationSystemPolicy(ExamTaskKind.TOEFL_LISTEN_REPEAT).contains("Compare LearnerTranscript with OriginalSentence."))
    }
}
