package com.englishcoach.app

import com.englishcoach.app.core.data.InMemoryTransactionalCoachStore
import com.englishcoach.app.core.domain.PromptBuilder
import com.englishcoach.app.core.llm.FakeLlmProvider
import com.englishcoach.app.core.llm.LlmProvider
import com.englishcoach.app.core.llm.LlmRequest
import com.englishcoach.app.core.llm.LlmRequestExecutor
import com.englishcoach.app.core.llm.LlmResult
import com.englishcoach.app.core.llm.LlmUsage
import com.englishcoach.app.core.model.ExamSession
import com.englishcoach.app.core.model.ExamTaskKind
import com.englishcoach.app.core.model.ExamTurn
import com.englishcoach.app.core.model.ExamTurnFlowState
import com.englishcoach.app.core.model.ExamType
import com.englishcoach.app.core.model.ProviderId
import com.englishcoach.app.feature.exam.ExamConfig
import com.englishcoach.app.feature.exam.ExamConfigItem
import com.englishcoach.app.feature.exam.ExamReportBuilder
import com.englishcoach.app.feature.exam.ToeicGradingResult
import com.englishcoach.app.feature.exam.ToeicRubric
import com.englishcoach.app.feature.exam.WordDiffAligner
import com.englishcoach.app.feature.exam.evaluateExamTurnStateless
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class Plan0022ScoringSmallFixesTest {

    @get:Rule
    val tmpDir = TemporaryFolder()

    @Test
    fun wordDiffAligner_normalizesAccentsAndEnglishNumbers_withoutMergingArabicDigits() {
        assertEquals(0.0, WordDiffAligner.computeWer("café", "cafe").werDiffRate!!, 0.0)
        assertEquals(0.0, WordDiffAligner.computeWer("four", "4").werDiffRate!!, 0.0)
        assertEquals(0.0, WordDiffAligner.computeWer("forty-five", "45").werDiffRate!!, 0.0)
        assertEquals(0.0, WordDiffAligner.computeWer("forty five", "45").werDiffRate!!, 0.0)
        assertEquals(0.0, WordDiffAligner.computeWer("10:45", "ten forty-five").werDiffRate!!, 0.0)
        assertEquals(0.0, WordDiffAligner.computeWer("zero twenty ninety-nine", "0 20 99").werDiffRate!!, 0.0)
        assertEquals(0.0, WordDiffAligner.computeWer("The student help desk is right across from the main café.", "the student help desk is right across from the main cafe").werDiffRate!!, 0.0)

        // Real word mismatch must have WER > 0
        assertTrue(WordDiffAligner.computeWer("main", "many").werDiffRate!! > 0.0)

        // Arabic digits must NOT be merged into a single number
        assertTrue(WordDiffAligner.computeWer("45", "4 5").werDiffRate!! > 0.0)
        assertTrue(WordDiffAligner.computeWer("45", "40 5").werDiffRate!! > 0.0)
        assertTrue(WordDiffAligner.computeWer("45", "forty 5").werDiffRate!! > 0.0)

        // Hundreds and ordinals are left untouched
        assertTrue(WordDiffAligner.computeWer("100", "hundred").werDiffRate!! > 0.0)
        assertTrue(WordDiffAligner.computeWer("1st", "first").werDiffRate!! > 0.0)
        assertTrue(WordDiffAligner.computeWer("2nd", "second").werDiffRate!! > 0.0)
    }

    @Test
    fun toeflQ2ListenRepeat_withCafeWithoutAccent_scores5LocallyWithoutEvalCall() = runTest {
        var evalCalls = 0
        val ref = "The student help desk is right across from the main café."
        val fake = object : LlmProvider {
            override val providerId = ProviderId.GEMINI
            override val capabilities = FakeLlmProvider().capabilities
            override suspend fun generateRawStructured(request: LlmRequest, apiKey: String): LlmResult<String> {
                evalCalls++
                return LlmResult.Ok("""{"score":4,"reasonZh":"x","nextLevelZh":"y"}""", "raw", LlmUsage(), "e")
            }
            override suspend fun transcribeAudio(
                audioFile: File,
                mimeType: String,
                modelId: String,
                apiKey: String,
                logicalOperationKey: String
            ): LlmResult<String> {
                return LlmResult.Ok("The student help desk is right across from the main cafe.", "raw", LlmUsage(), "t")
            }
            override suspend fun listModels(apiKey: String) = Result.success(emptyList<String>())
        }

        val store = InMemoryTransactionalCoachStore()
        val clock = FakeClock()
        val audio = tmpDir.newFile("q2-lr.m4a").apply { writeBytes(ByteArray(2048) { 1 }) }
        val item = ExamConfigItem(
            index = 1,
            taskKind = ExamTaskKind.TOEFL_LISTEN_REPEAT,
            titleZh = "Q2",
            promptText = ref,
            referenceText = ref,
            speakSeconds = 10
        )

        val res = evaluateExamTurnStateless(
            audioFile = audio,
            existingTranscript = null,
            existingTranscriptSource = null,
            item = item,
            logicalKeyPrefix = "toefl-q2-cafe",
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
        assertEquals(5, ok.score)
        assertEquals(0.0, ok.werDiffRate!!, 0.0)
        assertEquals(0, evalCalls)
    }

    @Test
    fun promptsAndRubric_matchPlan0022_andLeaveOtherPromptsUnchanged() {
        val toeicPolicy = PromptBuilder.toeicEvaluationSystemPolicy(ExamTaskKind.TOEIC_INFO_RESPOND)
        val expectedToeicLine = "- For schedule and two-part questions, decide in this order: (a) a yes/no confirmation answered the wrong way round scores 1; (b) all requested key facts correct scores 3; (c) at least one requested key fact correct while another is wrong or missing scores 2, for example the right place with a wrong start time, or only one of two sessions listed; (d) no requested key fact correct scores 1."
        val oldToeicLine = "- For schedule and two-part questions: if at least one requested key fact is correct and clear but another is missing or wrong, the score is 2, not 1. If the main answer to a yes/no confirmation question is wrong, the score is 1."
        assertTrue(toeicPolicy.contains(expectedToeicLine))
        assertFalse(toeicPolicy.contains(oldToeicLine))

        val lrPolicy = PromptBuilder.toeflListenRepeatEvaluationSystemPolicy(ExamTaskKind.TOEFL_LISTEN_REPEAT)
        val expectedLrLine = "- nextLevelZh may only advise on words, grammar, or how to remember the sentence. Never mention intonation, stress, pauses, pace or pronunciation."
        assertTrue(lrPolicy.contains(expectedLrLine))

        // TOEFL interview and IELTS prompts must remain untouched (not contain the new 0022 rules)
        val interviewPolicy = PromptBuilder.toeflInterviewEvaluationSystemPolicy(ExamTaskKind.TOEFL_INTERVIEW)
        assertTrue(interviewPolicy.contains("You rate one TOEFL iBT Speaking \"Take an Interview\" practice response from its transcript only."))
        assertFalse(interviewPolicy.contains(expectedToeicLine))
        assertFalse(interviewPolicy.contains(expectedLrLine))

        val ieltsPolicy = PromptBuilder.ieltsEvaluationSystemPolicy(ExamTaskKind.IELTS_PART1)
        assertTrue(ieltsPolicy.contains("You rate one IELTS Speaking practice response (Part 1) from its transcript only."))
        assertFalse(ieltsPolicy.contains(expectedToeicLine))
        assertFalse(ieltsPolicy.contains(expectedLrLine))

        // TOEIC respondLevels (Q5–Q10) score 1 Chinese description
        val respondLevel1 = ToeicRubric.levelsFor(ExamTaskKind.TOEIC_INFO_RESPOND).first { it.score == 1 }
        assertEquals("有用英文回答這一題，但答錯了，或沒說出需要的資訊", respondLevel1.zh)
    }

    @Test
    fun legacyFormatEvalJson_stillMarksPendingReevalWithoutCrashing() {
        val legacyJson = """{"lexicalDiversity":4,"grammarAccuracy":4,"coherenceRelevance":4,"citedEvidence":[],"topImprovementZh":"可以多加一個具體例子。","improvedSample":"I prefer studying in a library."}"""
        assertTrue(ToeicRubric.isLegacyFormatEval(legacyJson))

        val config = ExamConfig(
            examType = ExamType.TOEFL_2026,
            configVersion = "toefl_2026_v1.0",
            totalMinutes = 8,
            targetLevels = listOf("Band 4.5"),
            items = listOf(
                ExamConfigItem(
                    index = 7,
                    taskKind = ExamTaskKind.TOEFL_INTERVIEW,
                    titleZh = "Q8",
                    promptText = "Do you prefer studying in a café or a library?",
                    speakSeconds = 45
                )
            )
        )
        val session = ExamSession(
            uuid = "legacy-sess",
            examType = ExamType.TOEFL_2026,
            targetLevelLabel = "Band 4.5",
            examConfigVersion = config.configVersion,
            capturedGlobalDbGeneration = 1L,
            completed = true
        )
        val legacyTurn = ExamTurn(
            attemptId = "legacy-turn",
            sessionUuid = session.uuid,
            itemIndex = 7,
            taskKind = ExamTaskKind.TOEFL_INTERVIEW,
            itemSnapshotJson = "{}",
            flowState = ExamTurnFlowState.EVALUATED,
            capturedGlobalDbGeneration = 1L,
            audioFilePresent = true,
            transcriptText = "I prefer studying in a library.",
            evalJson = legacyJson
        )

        val report = ExamReportBuilder.build(session, config, listOf(legacyTurn))
        assertEquals(1, report.turnRows.size)
        val row = report.turnRows.first()
        assertTrue(row.isLegacyFormat)
        assertNotNull(report.toeicSummary)
        assertEquals(1, report.toeicSummary?.legacyCount)
    }
}
