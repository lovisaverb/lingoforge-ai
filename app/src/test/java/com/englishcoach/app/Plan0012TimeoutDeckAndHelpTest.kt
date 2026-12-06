package com.englishcoach.app

import com.englishcoach.app.core.data.InMemoryTransactionalCoachStore
import com.englishcoach.app.core.domain.EvalFailCode
import com.englishcoach.app.core.domain.EvalFailureMessages
import com.englishcoach.app.core.domain.FlashcardGrader
import com.englishcoach.app.core.domain.PromptBuilder
import com.englishcoach.app.core.domain.RoleplayEngine
import com.englishcoach.app.core.domain.RoleplaySubmitResult
import com.englishcoach.app.core.domain.RoleplayTurnValidator
import com.englishcoach.app.core.domain.Sm2Scheduler
import com.englishcoach.app.core.llm.AnthropicProvider
import com.englishcoach.app.core.llm.FakeLlmProvider
import com.englishcoach.app.core.llm.GeminiProvider
import com.englishcoach.app.core.llm.LlmProvider
import com.englishcoach.app.core.llm.LlmRequest
import com.englishcoach.app.core.llm.LlmRequestExecutor
import com.englishcoach.app.core.llm.LlmResult
import com.englishcoach.app.core.llm.LlmUsage
import com.englishcoach.app.core.llm.OpenAiCompatProvider
import com.englishcoach.app.core.llm.SchemaKind
import com.englishcoach.app.core.model.*
import com.englishcoach.app.core.security.AuthorizedOriginGuard
import com.englishcoach.app.core.security.OriginSpec
import com.englishcoach.app.core.security.ProviderConsentChecker
import com.englishcoach.app.core.security.SecureHttpClientFactory
import com.englishcoach.app.ui.review.MistakeDeckSessionManager
import kotlinx.coroutines.test.runTest
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.TimeUnit

class Plan0012TimeoutDeckAndHelpTest {

    private val allowAllConsent = object : ProviderConsentChecker {
        override fun isAuthorized(provider: ProviderId, category: DataCategory): Boolean = true
    }

    private fun shortCallTimeoutClient(): OkHttpClient =
        SecureHttpClientFactory.buildClient(callTimeoutSec = 25L, readTimeoutSec = 5L)
            .newBuilder()
            .callTimeout(200, TimeUnit.MILLISECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .build()

    private fun delayedServer(): MockWebServer = MockWebServer().apply {
        dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                try {
                    Thread.sleep(700)
                } catch (_: InterruptedException) {
                }
                return MockResponse(code = 200, body = "{}")
            }
        }
        start()
    }

    private fun testPersona(
        missions: List<MissionDef> = listOf(
            MissionDef("m1", "向店員打招呼並詢問有沒有位置"),
            MissionDef("m2", "點一杯無糖冰美式咖啡"),
            MissionDef("m3", "詢問店家是否能刷信用卡")
        )
    ): PersonaCard = PersonaCard(
        uuid = "persona-0012",
        title = "溫哥華街角咖啡廳",
        universeOrScene = "Vancouver corner cafe counter",
        userRole = "Customer",
        aiRole = "Barista",
        loreContext = "Busy morning rush at a cozy specialty coffee shop.",
        aiPersonality = "Friendly and quick",
        openingLine = "Morning! What can I get started for you?",
        missions = missions
    )

    @Test
    fun callTimeout_returnsOutcomeUnknownWithTimeoutMessageForAllProvidersAndTranscribe() = runTest {
        val server = delayedServer()
        try {
            val base = server.url("/")
            val baseUrl = base.toString().trimEnd('/')
            val origin = listOf(OriginSpec(base.scheme, base.host, base.port))
            val guard = AuthorizedOriginGuard.forTest(
                testOriginOverrides = mapOf(
                    ProviderId.GEMINI to origin,
                    ProviderId.DEEPSEEK to origin,
                    ProviderId.OPENAI to origin,
                    ProviderId.ANTHROPIC to origin
                )
            )
            val clientFactory: (Long) -> OkHttpClient = { shortCallTimeoutClient() }

            val gemini = GeminiProvider(clientFactory, guard, allowAllConsent, baseHostUrl = baseUrl)
            val openaiCompat = OpenAiCompatProvider(ProviderId.DEEPSEEK, { baseUrl }, clientFactory, guard, allowAllConsent)
            val openaiTranscribe = OpenAiCompatProvider(ProviderId.OPENAI, { baseUrl }, clientFactory, guard, allowAllConsent)
            val anthropic = AnthropicProvider(clientFactory, guard, allowAllConsent, baseHostUrl = baseUrl)

            val providersAndModels = listOf(
                gemini to "gemini-3.5-flash",
                openaiCompat to "deepseek-chat",
                anthropic to "claude-haiku-4-5"
            )
            for ((provider, model) in providersAndModels) {
                val res = provider.generateRawStructured(
                    LlmRequest(
                        providerId = provider.providerId,
                        modelId = model,
                        systemPolicy = "policy",
                        userPayload = "hello",
                        schemaKind = SchemaKind.ROLEPLAY_TURN,
                        logicalOperationKey = "timeout-${provider.providerId.name}",
                        operationType = "ROLEPLAY_TURN"
                    ),
                    apiKey = "test-key"
                )
                assertTrue(
                    "Expected OutcomeUnknown for ${provider.providerId} generateRawStructured, got $res",
                    res is LlmResult.OutcomeUnknown
                )
                assertEquals(EvalFailCode.REQUEST_TIMEOUT.messageZh, EvalFailureMessages.fromLlmResult(res))
            }

            // Audio transcription paths for Gemini and OpenAI
            val tmpAudio = File.createTempFile("plan0012-timeout", ".m4a").apply {
                writeBytes(byteArrayOf(1, 2, 3, 4))
                deleteOnExit()
            }
            val geminiTr = gemini.transcribeAudio(tmpAudio, "audio/mp4", "gemini-3.5-flash", "test-key", "tr-g")
            assertTrue("Expected OutcomeUnknown for Gemini transcribeAudio, got $geminiTr", geminiTr is LlmResult.OutcomeUnknown)
            assertEquals(EvalFailCode.REQUEST_TIMEOUT.messageZh, EvalFailureMessages.fromLlmResult(geminiTr))

            val openaiTr = openaiTranscribe.transcribeAudio(tmpAudio, "audio/mp4", "whisper-1", "test-key", "tr-o")
            assertTrue("Expected OutcomeUnknown for OpenAI transcribeAudio, got $openaiTr", openaiTr is LlmResult.OutcomeUnknown)
            assertEquals(EvalFailCode.REQUEST_TIMEOUT.messageZh, EvalFailureMessages.fromLlmResult(openaiTr))

            // RoleplayEngine end-to-end timeout shows timeout prompt rather than network failure
            val store = InMemoryTransactionalCoachStore()
            val clock = FakeClock(epoch = 1_000_000L)
            val engine = RoleplayEngine(store, LlmRequestExecutor(store, clock), RoleplayTurnValidator(), clock)
            val persona = testPersona()
            val session = ChatSession(uuid = "s-timeout", personaUuid = persona.uuid, title = persona.title)
            store.upsertPersona(persona)
            store.upsertChatSession(session)

            val turnResult = engine.submitUserTurn(
                session = session,
                persona = persona,
                userText = "Hi, can I get an iced Americano?",
                inputSource = InputSource.KEYBOARD,
                userEditedTranscript = false,
                provider = openaiCompat,
                modelId = "deepseek-chat",
                apiKey = "test-key"
            )
            assertTrue(turnResult is RoleplaySubmitResult.ProviderError)
            val providerErr = turnResult as RoleplaySubmitResult.ProviderError
            assertTrue(providerErr.result is LlmResult.OutcomeUnknown)
            assertEquals("請求逾時，遠端可能已計費。是否改用其他供應商重送？", providerErr.messageZh)
            assertFalse(providerErr.messageZh.contains("網路連線失敗"))
        } finally {
            server.close()
        }
    }

    @Test
    fun seedStarterMistakeCardIfNeeded_seedsOnlyOnceAndPreservesDeletedAndExistingStores() = runTest {
        // 1. Fresh install: seeds 1 starter card and marks flag
        val freshStore = InMemoryTransactionalCoachStore()
        seedStarterMistakeCardIfNeeded(freshStore, 10_000L)
        assertEquals(1, freshStore.listMistakeCards().size)
        assertTrue(freshStore.isStarterSampleCardSeeded())

        // 2. Delete all cards and relaunch: still 0 cards (never resurrects)
        freshStore.listMistakeCards().forEach { freshStore.deleteMistakeCard(it.uuid) }
        assertEquals(0, freshStore.listMistakeCards().size)
        seedStarterMistakeCardIfNeeded(freshStore, 20_000L)
        assertEquals(0, freshStore.listMistakeCards().size)
        assertTrue(freshStore.isStarterSampleCardSeeded())

        // 3. Existing user who already has cards (upgrading without flag set): sets flag, does NOT add starter card
        val existingStore = InMemoryTransactionalCoachStore()
        existingStore.upsertMistakeCard(
            MistakeCard(
                uuid = "user-card-1",
                learningPointKey = "user_point",
                issueType = IssueType.GRAMMAR,
                contextScenario = "Custom scenario",
                intendedMeaningZh = "意思",
                originalMistakeEvidence = "wrong",
                correctedText = "right",
                targetExpressions = listOf("right"),
                explanationZh = "說明"
            )
        )
        assertFalse(existingStore.isStarterSampleCardSeeded())
        seedStarterMistakeCardIfNeeded(existingStore, 30_000L)
        assertEquals(1, existingStore.listMistakeCards().size)
        assertEquals("user-card-1", existingStore.listMistakeCards().first().uuid)
        assertTrue(existingStore.isStarterSampleCardSeeded())
    }

    @Test
    fun undoPendingDelete_restoresCardAtOriginalIndexAndPreservesUpdatedScheduleForNextCard() = runTest {
        val store = InMemoryTransactionalCoachStore()
        val now = 1_000_000L
        val clock = FakeClock(epoch = now)
        val executor = LlmRequestExecutor(store, clock)
        val manager = MistakeDeckSessionManager(store, FlashcardGrader(store, executor, clock), clock)

        val cardA = MistakeCard(
            uuid = "card-a",
            learningPointKey = "pt_a",
            issueType = IssueType.COLLOCATION,
            contextScenario = "Cafe A",
            intendedMeaningZh = "意思 A",
            originalMistakeEvidence = "wrong A",
            correctedText = "Only cash is fine.",
            targetExpressions = listOf("Only cash is fine."),
            explanationZh = "解說 A",
            dueAtEpochMs = now - 5_000L
        )
        val cardB = MistakeCard(
            uuid = "card-b",
            learningPointKey = "pt_b",
            issueType = IssueType.TENSE,
            contextScenario = "Cafe B",
            intendedMeaningZh = "意思 B",
            originalMistakeEvidence = "wrong B",
            correctedText = "I went there yesterday.",
            targetExpressions = listOf("I went there yesterday."),
            explanationZh = "解說 B",
            sm2Repetitions = 1,
            sm2IntervalDays = 1,
            sm2EaseFactor = 2.5,
            dueAtEpochMs = now - 2_000L,
            updatedAtEpochMs = now - 2_000L
        )
        store.upsertMistakeCard(cardA)
        store.upsertMistakeCard(cardB)

        manager.refreshDeck()
        assertEquals(listOf("card-a", "card-b"), manager.ui.value.activeQueue.map { it.uuid })

        // Delete A -> B becomes current card (index 0)
        manager.requestDeleteCurrentCard()
        assertEquals("card-b", manager.ui.value.currentCard?.uuid)

        // Answer B while due -> SM-2 advances from (reps=1, interval=1) to (reps=2, interval=6)
        manager.updateAnswerInput("I went there yesterday.")
        val firstGrade = manager.submitAnswer(provider = null, modelId = "", apiKey = null)!!
        assertFalse(firstGrade.isFreePractice)
        assertEquals(2, store.getMistakeCard("card-b")!!.sm2Repetitions)
        assertEquals(6, store.getMistakeCard("card-b")!!.sm2IntervalDays)

        // Click Undo -> A returns to index 0, B in activeQueue carries advanced schedule (reps=2, interval=6)
        manager.undoPendingDelete()
        val afterUndo = manager.ui.value
        assertEquals(listOf("card-a", "card-b"), afterUndo.activeQueue.map { it.uuid })
        val queueB = afterUndo.activeQueue[1]
        assertEquals(2, queueB.sm2Repetitions)
        assertEquals(6, queueB.sm2IntervalDays)
        assertEquals(now + 6 * Sm2Scheduler.DAY_MS, queueB.dueAtEpochMs)
        assertEquals("card-b", afterUndo.currentCard?.uuid)

        // Advance clock 6 days so B is due again and answer B again directly from manager -> advances 2 -> 3, never regresses
        clock.advanceMs(6 * Sm2Scheduler.DAY_MS)
        manager.updateAnswerInput("I went there yesterday.")
        val secondGrade = manager.submitAnswer(provider = null, modelId = "", apiKey = null)!!
        assertFalse(secondGrade.isFreePractice)
        val finalB = store.getMistakeCard("card-b")!!
        assertEquals(3, finalB.sm2Repetitions)
        assertEquals(15, finalB.sm2IntervalDays)
        assertEquals(3, manager.ui.value.activeQueue[1].sm2Repetitions)
    }

    @Test
    fun askSpeakingHelp_handlesQueryBlankWithMissionsAndBlankCompletedMissionsWithoutBreakingNonBlank() = runTest {
        val store = InMemoryTransactionalCoachStore()
        val clock = FakeClock(epoch = 2_000_000L)
        val capturedRequests = mutableListOf<LlmRequest>()
        val delegate = FakeLlmProvider()
        val capturingProvider = object : LlmProvider {
            override val providerId = delegate.providerId
            override val capabilities = delegate.capabilities
            override suspend fun generateRawStructured(request: LlmRequest, apiKey: String): LlmResult<String> {
                capturedRequests += request
                return delegate.generateRawStructured(request, apiKey)
            }

            override suspend fun transcribeAudio(
                audioFile: File,
                mimeType: String,
                modelId: String,
                apiKey: String,
                logicalOperationKey: String
            ) = delegate.transcribeAudio(audioFile, mimeType, modelId, apiKey, logicalOperationKey)

            override suspend fun listModels(apiKey: String) = delegate.listModels(apiKey)
        }
        val engine = RoleplayEngine(store, LlmRequestExecutor(store, clock), RoleplayTurnValidator(), clock)
        val persona = testPersona()
        val sevenMsgs = (1..7).map { idx ->
            ChatMessage(
                uuid = "m-$idx",
                sessionUuid = "s-help",
                isUser = idx % 2 == 1,
                text = "Turn line $idx"
            )
        }

        // 1. Non-blank query keeps EXACT original systemPolicy and takeLast(4) userPayload
        val nonBlankJson = """{"suggestions":[{"english":"This place only takes cash.","noteZh":"直接告訴對方這家店只收現金。"}]}"""
        delegate.scriptedStructuredResults.addLast(LlmResult.Ok(nonBlankJson, nonBlankJson, LlmUsage(20, 0, 20), "h-1"))
        val res1 = engine.askSpeakingHelp(
            persona = persona,
            recentDialogue = sevenMsgs,
            chineseQuery = "這家店只收現金",
            provider = capturingProvider,
            modelId = "gemini-3.5-flash",
            apiKey = "test-key",
            unfinishedMissions = persona.missions.drop(1)
        )
        assertTrue(res1 is LlmResult.Ok)
        val req1 = capturedRequests.last()
        assertEquals(PromptBuilder.speakingHelpSystemPolicy(), req1.systemPolicy)
        val expectedRecent4 = sevenMsgs.takeLast(4).joinToString("\n") {
            val who = if (it.isUser) "Learner" else persona.aiRole
            "$who: ${it.text}"
        }
        assertEquals(
            "Scene: ${persona.universeOrScene}\nRecent:\n$expectedRecent4\nLearnerQueryZh: 這家店只收現金",
            req1.userPayload
        )
        assertFalse(req1.userPayload.contains("Turn line 3"))
        assertFalse(req1.userPayload.contains("UnfinishedMissions:"))

        // 2. Blank query uses new policy, takeLast(6), lists ONLY unfinished missions (m2, m3), and parses suggestions
        val blankJson = """
            {"suggestions":[
              {"english":"Could I get an iced Americano with no sugar, please?","noteZh":"點一杯無糖冰美式（推進任務二）。"},
              {"english":"By the way, do you take credit cards?","noteZh":"詢問是否接受信用卡（推進任務三）。"}
            ]}
        """.trimIndent()
        delegate.scriptedStructuredResults.addLast(LlmResult.Ok(blankJson, blankJson, LlmUsage(25, 0, 25), "h-2"))
        val unfinished = listOf(persona.missions[1], persona.missions[2])
        val res2 = engine.askSpeakingHelp(
            persona = persona,
            recentDialogue = sevenMsgs,
            chineseQuery = "   ",
            provider = capturingProvider,
            modelId = "gemini-3.5-flash",
            apiKey = "test-key",
            unfinishedMissions = unfinished
        )
        assertTrue(res2 is LlmResult.Ok)
        val suggestions2 = (res2 as LlmResult.Ok).value
        assertEquals(2, suggestions2.size)
        assertEquals("Could I get an iced Americano with no sugar, please?", suggestions2[0].english)

        val req2 = capturedRequests.last()
        assertEquals(PromptBuilder.speakingHelpNextLineSystemPolicy(), req2.systemPolicy)
        assertEquals(SchemaKind.SPEAKING_HELP, req2.schemaKind)
        assertEquals("SPEAKING_HELP", req2.operationType)
        assertFalse(req2.userPayload.contains("Turn line 1"))
        assertTrue(req2.userPayload.contains("Turn line 2"))
        assertTrue(req2.userPayload.contains("Turn line 7"))
        assertTrue(req2.userPayload.contains("UnfinishedMissions:"))
        assertFalse(req2.userPayload.contains("向店員打招呼並詢問有沒有位置"))
        assertTrue(req2.userPayload.contains("- 點一杯無糖冰美式咖啡"))
        assertTrue(req2.userPayload.contains("- 詢問店家是否能刷信用卡"))

        // 3. Blank query with all missions finished still dispatches with empty lines under UnfinishedMissions:
        delegate.scriptedStructuredResults.addLast(LlmResult.Ok(blankJson, blankJson, LlmUsage(25, 0, 25), "h-3"))
        val res3 = engine.askSpeakingHelp(
            persona = persona,
            recentDialogue = sevenMsgs,
            chineseQuery = "",
            provider = capturingProvider,
            modelId = "gemini-3.5-flash",
            apiKey = "test-key",
            unfinishedMissions = emptyList()
        )
        assertTrue(res3 is LlmResult.Ok)
        assertEquals(2, (res3 as LlmResult.Ok).value.size)
        val req3 = capturedRequests.last()
        assertEquals(PromptBuilder.speakingHelpNextLineSystemPolicy(), req3.systemPolicy)
        assertTrue(req3.userPayload.endsWith("UnfinishedMissions:"))
    }
}
