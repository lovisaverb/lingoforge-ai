package com.englishcoach.app

import com.englishcoach.app.core.data.InMemoryTransactionalCoachStore
import com.englishcoach.app.core.llm.FakeLlmProvider
import com.englishcoach.app.core.llm.GEMINI_HYDROGEN_MODEL
import com.englishcoach.app.core.llm.LlmRequestExecutor
import com.englishcoach.app.core.llm.LlmResult
import com.englishcoach.app.core.llm.PracticeModelProber
import com.englishcoach.app.core.llm.selectProbeCandidates
import com.englishcoach.app.core.model.ProviderId
import com.englishcoach.app.ui.settings.formatConversationModelOptionLabel
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class Plan0009GeminiHydrogenTest {

    private val tenPlusFlashModels = listOf(
        "gemini-4.0-flash",
        "gemini-4.0-flash-lite",
        "gemini-3.8-flash",
        "gemini-3.8-flash-lite",
        "gemini-3.7-flash",
        "gemini-3.6-flash",
        "gemini-3.5-flash",
        "gemini-3.5-flash-lite",
        "gemini-2.5-flash",
        "gemini-2.5-flash-lite",
        "gemini-2.0-flash"
    )

    @Test
    fun manyFlashAndHydrogen_includesHydrogenPlacesFirstShowsExpensiveLabelAndKeepsFlashDefault() = runTest {
        val raw = tenPlusFlashModels + GEMINI_HYDROGEN_MODEL
        val candidates = selectProbeCandidates(ProviderId.GEMINI, raw, maxCandidates = 8)
        assertEquals(9, candidates.size)
        assertTrue(GEMINI_HYDROGEN_MODEL in candidates)

        val store = InMemoryTransactionalCoachStore()
        val fake = FakeLlmProvider(ProviderId.GEMINI).apply {
            modelsResult = Result.success(raw)
        }
        val outcome = PracticeModelProber(LlmRequestExecutor(store, FakeClock())).probeAvailableModels(
            provider = fake,
            apiKey = "test-key",
            currentActiveProvider = ProviderId.GEMINI,
            currentActiveModel = "",
            currentExamAudioModel = "",
            maxCandidates = 8
        )

        assertEquals(9, outcome.availableModels.size)
        assertEquals(GEMINI_HYDROGEN_MODEL, outcome.availableModels.first())
        assertNotEquals(GEMINI_HYDROGEN_MODEL, outcome.autoSelectedModel)
        assertTrue(outcome.autoSelectedModel in tenPlusFlashModels)
        assertNotEquals(GEMINI_HYDROGEN_MODEL, outcome.syncGeminiExamAudioModel)
        assertEquals(
            "gemini-4-hydrogen（較貴）",
            formatConversationModelOptionLabel(ProviderId.GEMINI, GEMINI_HYDROGEN_MODEL)
        )
        assertEquals(
            "gemini-3.8-flash",
            formatConversationModelOptionLabel(ProviderId.GEMINI, "gemini-3.8-flash")
        )
    }

    @Test
    fun withoutHydrogen_candidateSelectionUnchanged() = runTest {
        val candidates = selectProbeCandidates(ProviderId.GEMINI, tenPlusFlashModels, maxCandidates = 8)
        assertEquals(8, candidates.size)
        assertFalse(GEMINI_HYDROGEN_MODEL in candidates)

        val store = InMemoryTransactionalCoachStore()
        val fake = FakeLlmProvider(ProviderId.GEMINI).apply {
            modelsResult = Result.success(tenPlusFlashModels)
        }
        val outcome = PracticeModelProber(LlmRequestExecutor(store, FakeClock())).probeAvailableModels(
            provider = fake,
            apiKey = "test-key",
            currentActiveProvider = ProviderId.GEMINI,
            currentActiveModel = "",
            currentExamAudioModel = "",
            maxCandidates = 8
        )
        assertEquals(8, outcome.availableModels.size)
        assertFalse(GEMINI_HYDROGEN_MODEL in outcome.availableModels)
    }

    @Test
    fun hydrogen503OrOverload_omitsHydrogenAndReportsGoogleOverloadInsteadOfKeyError() = runTest {
        val raw = tenPlusFlashModels + GEMINI_HYDROGEN_MODEL

        // Case A: Hydrogen returns 503 overload while Flash models succeed
        val storeA = InMemoryTransactionalCoachStore()
        val fakeA = FakeLlmProvider(ProviderId.GEMINI).apply {
            modelsResult = Result.success(raw)
            perModelStructuredResults[GEMINI_HYDROGEN_MODEL] = LlmResult.RateLimited(
                retryAfterSeconds = null,
                message = "Gemini 限流或過載 (503)",
                attemptRequestId = "req-h503"
            )
        }
        val outcomeA = PracticeModelProber(LlmRequestExecutor(storeA, FakeClock())).probeAvailableModels(
            provider = fakeA,
            apiKey = "test-key",
            currentActiveProvider = ProviderId.GEMINI,
            currentActiveModel = "",
            currentExamAudioModel = "",
            maxCandidates = 8
        )
        assertFalse(GEMINI_HYDROGEN_MODEL in outcomeA.availableModels)
        assertEquals(8, outcomeA.availableModels.size)
        assertTrue(outcomeA.statusMessageZh.contains("Google 目前過載"))
        assertFalse(outcomeA.statusMessageZh.contains("金鑰"))

        // Case B: All candidates return 503 overload / timeout
        val storeB = InMemoryTransactionalCoachStore()
        val fakeB = FakeLlmProvider(ProviderId.GEMINI).apply {
            modelsResult = Result.success(listOf("gemini-3.8-flash", GEMINI_HYDROGEN_MODEL))
            perModelStructuredResults["gemini-3.8-flash"] = LlmResult.RateLimited(
                retryAfterSeconds = null,
                message = "Gemini 限流或過載 (503)",
                attemptRequestId = "req-f503"
            )
            perModelStructuredResults[GEMINI_HYDROGEN_MODEL] = LlmResult.OutcomeUnknown(
                message = "請求逾時",
                attemptRequestId = "req-htimeout"
            )
        }
        val outcomeB = PracticeModelProber(LlmRequestExecutor(storeB, FakeClock())).probeAvailableModels(
            provider = fakeB,
            apiKey = "test-key",
            currentActiveProvider = ProviderId.GEMINI,
            currentActiveModel = "",
            currentExamAudioModel = ""
        )
        assertTrue(outcomeB.availableModels.isEmpty())
        assertTrue(outcomeB.statusMessageZh.contains("Google 目前過載"))
        assertFalse(outcomeB.statusMessageZh.contains("金鑰"))
    }
}
