package com.englishcoach.app

import com.englishcoach.app.core.data.ExamRecoveryReconciler
import com.englishcoach.app.core.data.InMemoryTransactionalCoachStore
import com.englishcoach.app.core.data.SeedData
import com.englishcoach.app.core.data.WorkerCommitOutcome
import com.englishcoach.app.core.domain.FlashcardGrader
import com.englishcoach.app.core.domain.RoleplayEngine
import com.englishcoach.app.core.domain.RoleplaySubmitResult
import com.englishcoach.app.core.domain.RoleplayTurnValidator
import com.englishcoach.app.core.llm.FakeLlmProvider
import com.englishcoach.app.core.llm.LlmRequestExecutor
import com.englishcoach.app.core.llm.LlmResult
import com.englishcoach.app.core.llm.MISSING_MODEL_PROMPT_ZH
import com.englishcoach.app.core.llm.PracticeModelProber
import com.englishcoach.app.core.llm.filterPracticeModels
import com.englishcoach.app.core.model.*
import com.englishcoach.app.feature.exam.ExamTurnProcessOutcome
import com.englishcoach.app.feature.exam.ExamTurnProcessor
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class SettingsModelPickerTest {

    @get:Rule
    val tmpDir = TemporaryFolder()

    @Test
    fun filterPracticeModels_filtersNonChatAndProAndSortsByPriorityAndVersion() {
        val geminiMixed = listOf(
            "gemini-2.5-pro",
            "gemini-2.5-flash",
            "gemini-3.8-flash",
            "gemini-3.8-flash-lite",
            "gemini-3.8-flash-preview",
            "gemini-4.0-flash-preview",
            "text-embedding-004",
            "gemini-2.5-flash-preview-tts",
            "imagen-4",
            "gemini-2.5-flash-native-audio-preview"
        )
        val filteredGemini = filterPracticeModels(ProviderId.GEMINI, geminiMixed)
        assertEquals(
            listOf(
                "gemini-4.0-flash-preview",
                "gemini-3.8-flash-lite",
                "gemini-3.8-flash",
                "gemini-2.5-flash"
            ),
            filteredGemini
        )

        val openAiMixed = listOf("gpt-5-mini", "gpt-5", "gpt-4o-mini", "dall-e-3", "whisper-1", "gpt-4o-realtime-preview")
        val filteredOpenAi = filterPracticeModels(ProviderId.OPENAI, openAiMixed)
        assertEquals(listOf("gpt-5-mini", "gpt-4o-mini", "gpt-5"), filteredOpenAi)

        val claudeMixed = listOf(
            "claude-haiku-4-5-20251001",
            "claude-haiku-4-5-preview",
            "claude-sonnet-4-5-20250929",
            "claude-opus-4-20250514"
        )
        val filteredClaude = filterPracticeModels(ProviderId.ANTHROPIC, claudeMixed)
        assertEquals(
            listOf("claude-haiku-4-5-20251001", "claude-sonnet-4-5-20250929"),
            filteredClaude
        )

        // Fallback rule: when only pro/exp chat models remain after excluding non-chat, fall back to non-chat pool
        val onlyPro = filterPracticeModels(ProviderId.GEMINI, listOf("gemini-2.5-pro", "text-embedding-004"))
        assertEquals(listOf("gemini-2.5-pro"), onlyPro)
    }

    @Test
    fun probeAvailableModels_skips404ModelsRecordsLedgerAndReportsSkippedCount() = runTest {
        val store = InMemoryTransactionalCoachStore()
        val clock = FakeClock()
        val executor = LlmRequestExecutor(store, clock)
        val fake = FakeLlmProvider(ProviderId.GEMINI).apply {
            modelsResult = Result.success(
                listOf("gemini-3.8-flash-lite", "gemini-3.8-flash", "gemini-2.5-flash", "text-embedding-004")
            )
            perModelStructuredResults["gemini-2.5-flash"] = LlmResult.NetworkError(
                "HTTP 404 NOT_FOUND {\"error\":{\"code\":404}}",
                "req-404"
            )
        }

        val outcome = PracticeModelProber(executor).probeAvailableModels(
            provider = fake,
            apiKey = "test-key",
            currentActiveProvider = ProviderId.GEMINI,
            currentActiveModel = "gemini-3.8-flash-lite",
            currentExamAudioModel = "gemini-3.8-flash"
        )

        assertEquals(listOf("gemini-3.8-flash-lite", "gemini-3.8-flash"), outcome.availableModels)
        assertTrue(outcome.statusMessageZh.contains("找到 2 個可用模型"))
        assertTrue(outcome.statusMessageZh.contains("已略過 1 個無法使用的模型"))
        assertFalse(outcome.statusMessageZh.contains("{"))
        assertFalse(outcome.statusMessageZh.contains("404"))
        assertEquals(3, store.listUsageEntries().size)
    }

    @Test
    fun probeAvailableModels_replacesUnavailableActiveModelWithFirstWorkingAndSyncsExamAudio() = runTest {
        val store = InMemoryTransactionalCoachStore()
        val clock = FakeClock()
        val executor = LlmRequestExecutor(store, clock)
        val fake = FakeLlmProvider(ProviderId.GEMINI).apply {
            modelsResult = Result.success(listOf("gemini-3.8-flash-lite", "gemini-3.8-flash", "gemini-2.5-flash"))
            perModelStructuredResults["gemini-2.5-flash"] = LlmResult.NetworkError("HTTP 404", "req-25")
        }

        val outcome = PracticeModelProber(executor).probeAvailableModels(
            provider = fake,
            apiKey = "test-key",
            currentActiveProvider = ProviderId.GEMINI,
            currentActiveModel = "gemini-2.5-pro",
            currentExamAudioModel = "gemini-2.5-flash"
        )

        assertEquals("gemini-3.8-flash-lite", outcome.autoSelectedModel)
        assertEquals("gemini-3.8-flash-lite", outcome.syncGeminiExamAudioModel)
        assertTrue(outcome.statusMessageZh.contains("原本的模型 gemini-2.5-pro 已無法使用，已改為 gemini-3.8-flash-lite"))
    }

    @Test
    fun emptyModelGuard_blocksRoleplayExamAndFlashcardWithoutSendingRequests() = runTest {
        val store = InMemoryTransactionalCoachStore()
        val clock = FakeClock()
        val fake = FakeLlmProvider()
        val executor = LlmRequestExecutor(store, clock)

        // 1. RoleplayEngine rejects blank modelId with 0 dispatches
        val persona = SeedData.builtInPersonas(clock.nowEpochMs()).first()
        store.upsertPersona(persona)
        val chatSession = ChatSession("chat-empty", persona.uuid, persona.title)
        store.upsertChatSession(chatSession)
        val engine = RoleplayEngine(store, executor, RoleplayTurnValidator(), clock)

        val rpResult = engine.submitUserTurn(
            session = chatSession,
            persona = persona,
            userText = "Hello Bilbo",
            inputSource = InputSource.KEYBOARD,
            userEditedTranscript = false,
            provider = fake,
            modelId = "",
            apiKey = "test-key"
        )
        assertTrue(rpResult is RoleplaySubmitResult.ProviderError)
        assertEquals(MISSING_MODEL_PROMPT_ZH, (rpResult as RoleplaySubmitResult.ProviderError).messageZh)
        assertEquals(0, fake.dispatchCount)

        // 2. FlashcardGrader skips LLM judge when modelId is blank (when exact match didn't trigger)
        val card = SeedData.starterSampleMistakeCard(clock.nowEpochMs())
        store.upsertMistakeCard(card)
        val grader = FlashcardGrader(store, executor, clock)
        val grade = grader.gradeAndRecord(
            card = card,
            userResponse = "I pay cash here",
            provider = fake,
            modelId = "",
            apiKey = "test-key"
        )
        assertEquals(FlashcardOutcome.PENDING_VERIFICATION, grade.outcome)
        assertEquals(MISSING_MODEL_PROMPT_ZH, grade.feedbackZh)
        assertEquals(0, fake.dispatchCount)

        // 3. ExamTurnProcessor defers turn without calling transcribeAudio or eval when models are blank
        val scheduler = FakeJobScheduler()
        val reconciler = ExamRecoveryReconciler(store, tmpDir.newFolder("nb"), FakeAudioValidator(), scheduler, clock)
        val examSession = ExamSession("sess-empty", ExamType.IELTS, "Band 6.5", "ielts_v1.0", 1L)
        store.upsertExamSession(examSession)
        val turn = reconciler.prepareTurnForRecording(examSession.uuid, 0, ExamTaskKind.IELTS_PART1, "{}")
        File(turn.tempAudioPath!!).writeBytes(ByteArray(2048) { 9 })
        reconciler.finalizeAndDispatch(turn, stopSucceeded = true)

        val processor = ExamTurnProcessor(store, reconciler, executor, clock)
        val jobId = "transcribe:${turn.attemptId}"
        val outcome = processor.processTurn(
            attemptId = turn.attemptId,
            jobId = jobId,
            transcriptionProvider = fake,
            transcriptionModel = "",
            transcriptionKey = "test-key",
            evalProvider = fake,
            evalModel = "",
            evalKey = "test-key"
        )
        assertEquals(ExamTurnProcessOutcome.ACTION_REQUIRED, outcome)
        assertEquals(MISSING_MODEL_PROMPT_ZH, store.getPendingJob(jobId)?.lastError)
        assertEquals(PendingJobStatus.RETRY_WAIT, store.getPendingJob(jobId)?.status)
        assertEquals(0, fake.dispatchCount)
    }
}
