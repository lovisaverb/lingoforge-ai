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

class Plan0020ToeflScoringTest {

    @get:Rule
    val tmpDir = TemporaryFolder()

    private fun toeflConfig(): ExamConfig = ExamConfig(
        examType = ExamType.TOEFL_2026,
        configVersion = "toefl_2026_v1.0",
        totalMinutes = 8,
        targetLevels = listOf("Band 3.5", "Band 4.5", "Band 5.5", "Band 6.0"),
        items = (0..10).map { idx ->
            val kind = if (idx < 7) ExamTaskKind.TOEFL_LISTEN_REPEAT else ExamTaskKind.TOEFL_INTERVIEW
            val prompt = if (idx < 7) "Welcome to the university science library." else "Interview question $idx"
            ExamConfigItem(
                index = idx,
                taskKind = kind,
                titleZh = "Q${idx + 1}",
                promptText = prompt,
                referenceText = if (idx < 7) prompt else null,
                speakSeconds = if (idx < 7) 10 else 45
            )
        }
    )

    @Test
    fun listenRepeatExactMatch_ignoringCaseAndPunctuation_scores5WithoutEvalCall_andNeverSendsPromptToAsr() = runTest {
        var evalCalls = 0
        var lastAsrKey = ""
        val ref = "Welcome to the university science library."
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
                lastAsrKey = logicalOperationKey
                assertFalse("ASR key must not contain prompt", logicalOperationKey.contains("science library"))
                return LlmResult.Ok("welcome to the university science library!", "raw", LlmUsage(), "t")
            }
            override suspend fun listModels(apiKey: String) = Result.success(emptyList<String>())
        }

        val store = InMemoryTransactionalCoachStore()
        val clock = FakeClock()
        val audio = tmpDir.newFile("lr.m4a").apply { writeBytes(ByteArray(2048) { 1 }) }
        val item = ExamConfigItem(
            index = 0,
            taskKind = ExamTaskKind.TOEFL_LISTEN_REPEAT,
            titleZh = "Q1",
            promptText = ref,
            referenceText = ref,
            speakSeconds = 8
        )
        val res = evaluateExamTurnStateless(
            audioFile = audio,
            existingTranscript = null,
            existingTranscriptSource = null,
            item = item,
            logicalKeyPrefix = "lr-exact",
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
        assertEquals(5, ok.maxScore)
        assertEquals(0.0, ok.werDiffRate ?: -1.0, 0.0001)
        assertEquals("跟原句完全一樣", ok.toeicEval?.reasonZh)
        assertEquals(0, evalCalls)
        assertEquals("transcribe:lr-exact", lastAsrKey)
    }

    @Test
    fun legacyToeflEvalJson_showsNeedsRescore_andRetrySkipsTranscription() = runTest {
        val cfg = toeflConfig()
        val sess = ExamSession("s-old-toefl", ExamType.TOEFL_2026, "Band 4.5", cfg.configVersion, 1L, completed = true)
        val legacyJson = """{"lexicalDiversity":4,"grammarAccuracy":3,"coherenceRelevance":4,"citedEvidence":["library"],"topImprovementZh":"ok","improvedSample":"better"}"""
        val tOld = ExamTurn(
            attemptId = "t-old-iv",
            sessionUuid = sess.uuid,
            itemIndex = 7,
            taskKind = ExamTaskKind.TOEFL_INTERVIEW,
            itemSnapshotJson = Json.encodeToString(cfg.items[7]),
            flowState = ExamTurnFlowState.EVALUATED,
            capturedGlobalDbGeneration = 1L,
            updatedAtEpochMs = 10L,
            audioFilePresent = true,
            transcriptText = "I prefer studying in a quiet library.",
            transcriptSource = "GEMINI",
            evalJson = legacyJson
        )
        val report = ExamReportBuilder.build(sess, cfg, listOf(tOld))
        val row7 = report.turnRows.first { it.itemIndex == 7 }
        assertTrue(row7.isLegacyFormat)
        assertTrue(row7.canRetry)
        assertEquals("這題是用舊標準評的，按重新評分就會有分數", row7.lastError)
        assertEquals(0, report.toeicSummary?.failedCount)
        assertEquals(1, report.toeicSummary?.legacyCount)

        // Retry skips transcription and scores with new single-score schema
        val store = InMemoryTransactionalCoachStore()
        val clock = FakeClock()
        val reconciler = ExamRecoveryReconciler(store, tmpDir.newFolder("nb-0020"), FakeAudioValidator(), FakeJobScheduler(), clock)
        val processor = ExamTurnProcessor(store, reconciler, LlmRequestExecutor(store, clock), clock) { cfg }

        var transcribeCalls = 0
        var evalCalls = 0
        val fake = object : LlmProvider {
            override val providerId = ProviderId.GEMINI
            override val capabilities = FakeLlmProvider().capabilities
            override suspend fun generateRawStructured(request: LlmRequest, apiKey: String): LlmResult<String> {
                evalCalls++
                assertTrue(request.systemPolicy.contains("Take an Interview"))
                assertTrue(request.systemPolicy.contains("Fillers such as \"uh\" or \"um\""))
                return LlmResult.Ok(
                    """{"score":4,"reasonZh":"切題且理由明確。","nextLevelZh":"可多用轉折詞連接例子。","citedEvidence":["quiet library"],"improvedSample":"I strongly prefer studying in a quiet library."}""",
                    "raw", LlmUsage(), "e-$evalCalls"
                )
            }
            override suspend fun transcribeAudio(audioFile: File, mimeType: String, modelId: String, apiKey: String, logicalOperationKey: String): LlmResult<String> {
                transcribeCalls++
                return LlmResult.Ok("should not run", "raw", LlmUsage(), "t")
            }
            override suspend fun listModels(apiKey: String) = Result.success(emptyList<String>())
        }

        store.upsertExamSession(sess)
        val prepared = reconciler.prepareTurnForRecording(sess.uuid, 7, ExamTaskKind.TOEFL_INTERVIEW, Json.encodeToString(cfg.items[7]))
        File(prepared.tempAudioPath!!).writeBytes(ByteArray(2048) { 2 })
        reconciler.finalizeAndDispatch(prepared, true)
        store.upsertExamTurn(
            store.getExamTurn(prepared.attemptId)!!.copy(
                transcriptText = "I prefer studying in a quiet library.",
                transcriptSource = "GEMINI",
                evalJson = legacyJson
            )
        )
        val outcome = processor.processTurn(prepared.attemptId, "transcribe:${prepared.attemptId}", fake, "m", "k", fake, "m", "k")
        assertEquals(ExamTurnProcessOutcome.COMPLETED, outcome)
        assertEquals(0, transcribeCalls)
        assertEquals(1, evalCalls)
        val updated = store.getExamTurn(prepared.attemptId)!!
        assertEquals(4, ToeicRubric.parseAndValidateToeicEval(updated.evalJson!!, ExamTaskKind.TOEFL_INTERVIEW, updated.transcriptText!!).getOrThrow().score)
    }

    @Test
    fun toeflSummary_subtotalsAndEstimatedBandBoundaries() {
        val cfg = toeflConfig()
        val sess = ExamSession("s-bounds", ExamType.TOEFL_2026, "Band 6.0", cfg.configVersion, 1L, completed = true)

        // All 11 perfect (55/55) -> clamped to "估計 5.5–6.0 / 6"
        val fullTurns = cfg.items.map { item ->
            val ev = ToeicTurnEvalDetail(5, "很好。", "保持。", emptyList(), "")
            ExamTurn("t-${item.index}", sess.uuid, item.index, item.taskKind, "{}", ExamTurnFlowState.EVALUATED, 1L, transcriptText = "ok", evalJson = Json.encodeToString(ev))
        }
        val fullReport = ExamReportBuilder.build(sess, cfg, fullTurns)
        assertEquals(55, fullReport.toeicSummary?.earnedScore)
        assertEquals(55, fullReport.toeicSummary?.maxScore)
        assertEquals(listOf("聽後複誦 35 / 35", "訪談問答 20 / 20"), fullReport.toeicSummary?.subtotals)
        assertEquals("估計 5.5–6.0 / 6", fullReport.toeicSummary?.estimatedInterval)

        // 7 L&R + 1 Interview (8 scored, but only 1 interview < 2) -> NO estimate!
        val fewIvTurns = fullTurns.take(8)
        val fewIvReport = ExamReportBuilder.build(sess, cfg, fewIvTurns)
        assertEquals(40, fewIvReport.toeicSummary?.earnedScore)
        assertEquals(55, fewIvReport.toeicSummary?.maxScore)
        assertNull(fewIvReport.toeicSummary?.estimatedInterval)
        assertEquals("已評分 8 題（含訪談 1 題），滿 6 題且訪談 2 題才估計級分", fewIvReport.toeicSummary?.minThresholdHintZh)
    }

    @Test
    fun toeicPrompt_remainsIdenticalToPlan0019() {
        val policy = PromptBuilder.toeicEvaluationSystemPolicy(ExamTaskKind.TOEIC_INFO_RESPOND)
        assertTrue(policy.contains("You rate one TOEIC Speaking practice response from its transcript only."))
        assertTrue(policy.contains("- Only English counts. Ignore any part spoken in another language; if nothing relevant is said in English, the score is 0."))
        assertTrue(policy.contains("- For schedule and two-part questions, decide in this order: (a) a yes/no confirmation answered the wrong way round scores 1; (b) all requested key facts correct scores 3; (c) at least one requested key fact correct while another is wrong or missing scores 2, for example the right place with a wrong start time, or only one of two sessions listed; (d) no requested key fact correct scores 1."))
        assertFalse(policy.contains("Fillers such as"))
    }
}
