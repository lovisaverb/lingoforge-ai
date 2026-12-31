package com.englishcoach.app

import com.englishcoach.app.core.data.InMemoryTransactionalCoachStore
import com.englishcoach.app.core.domain.PromptBuilder
import com.englishcoach.app.core.domain.RESEARCH_NOTES_END_MARKER
import com.englishcoach.app.core.domain.RESEARCH_NOTES_MAX_CHARS
import com.englishcoach.app.core.domain.RESEARCH_NOTES_START_MARKER
import com.englishcoach.app.core.domain.RESEARCH_VERDICT_FOUND
import com.englishcoach.app.core.domain.RESEARCH_VERDICT_NOT_FOUND
import com.englishcoach.app.core.domain.ResearchVerdictResult
import com.englishcoach.app.core.domain.RoleplayEngine
import com.englishcoach.app.core.domain.RoleplayTurnValidator
import com.englishcoach.app.core.domain.applyResearchNotesToLore
import com.englishcoach.app.core.domain.clampResearchNotes
import com.englishcoach.app.core.domain.parseResearchVerdict
import com.englishcoach.app.core.domain.stripResearchNotesBlock
import com.englishcoach.app.core.llm.FakeLlmProvider
import com.englishcoach.app.core.llm.GEMINI_WEB_RESEARCH_MODEL
import com.englishcoach.app.core.llm.GEMINI_WEB_SEARCH_429_MESSAGE_ZH
import com.englishcoach.app.core.llm.GeminiProvider
import com.englishcoach.app.core.llm.LlmProvider
import com.englishcoach.app.core.llm.LlmRequest
import com.englishcoach.app.core.llm.LlmRequestExecutor
import com.englishcoach.app.core.llm.LlmResult
import com.englishcoach.app.core.llm.LlmUsage
import com.englishcoach.app.core.llm.OpenAiCompatProvider
import com.englishcoach.app.core.llm.SchemaKind
import com.englishcoach.app.core.llm.WEB_RESEARCH_OPERATION_TYPE
import com.englishcoach.app.core.llm.WebResearch
import com.englishcoach.app.core.llm.WebSource
import com.englishcoach.app.core.llm.XAI_WEB_RESEARCH_MODEL
import com.englishcoach.app.core.llm.displayDomain
import com.englishcoach.app.core.model.AiSpeechStyle
import com.englishcoach.app.core.model.DataCategory
import com.englishcoach.app.core.model.InputSource
import com.englishcoach.app.core.model.PersonaCard
import com.englishcoach.app.core.model.ProviderId
import com.englishcoach.app.core.model.UsageOutcome
import com.englishcoach.app.core.security.AuthorizedOriginGuard
import com.englishcoach.app.core.security.OriginSpec
import com.englishcoach.app.core.security.ProviderConsentChecker
import com.englishcoach.app.core.security.SecureHttpClientFactory
import com.englishcoach.app.ui.roleplay.PersonaResearchPhase
import com.englishcoach.app.ui.roleplay.PersonaResearchUiState
import com.englishcoach.app.ui.roleplay.PersonaWebResearchManager
import com.englishcoach.app.ui.roleplay.webResearchErrorMessage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.SocketTimeoutException

@OptIn(ExperimentalCoroutinesApi::class)
class Plan0024WebResearchTest {

    private val json = Json { ignoreUnknownKeys = true }

    private val allowAllConsent = object : ProviderConsentChecker {
        override fun isAuthorized(provider: ProviderId, category: DataCategory): Boolean = true
    }

    private fun testGuardFor(server: MockWebServer): AuthorizedOriginGuard {
        val spec = OriginSpec("http", server.hostName, server.port)
        return AuthorizedOriginGuard.forTest(
            testOriginOverrides = mapOf(
                ProviderId.XAI to listOf(spec),
                ProviderId.GEMINI to listOf(spec)
            ),
            allowCustomCleartextProvider = { true }
        )
    }

    private fun makeRequest(providerId: ProviderId, modelId: String = "user-selected-chat-model") = LlmRequest(
        providerId = providerId,
        modelId = modelId,
        systemPolicy = PromptBuilder.webResearchSystemPolicy(),
        userPayload = PromptBuilder.buildWebResearchUserPayload(
            universeOrScene = "Hunger",
            extraHint = "India chapter"
        ),
        schemaKind = SchemaKind.WEB_RESEARCH,
        logicalOperationKey = "persona_web_research:test-key",
        operationType = WEB_RESEARCH_OPERATION_TYPE
    )

    @Test
    fun xaiResearchWeb_sendsResponsesRequestWithoutTextFormat_parsesNotesSourcesAndCost() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            val urls = (1..10).map { i ->
                """{"type":"url_citation","url":"https://www.example$i.com/article","title":"$i"}"""
            } + listOf(
                """{"type":"url_citation","url":"https://www.example1.com/article","title":"dup"}""",
                """{"type":"url_citation","url":"ftp://bad.example.com/file","title":"bad-ftp"}""",
                """{"type":"url_citation","url":"javascript:alert(1)","title":"bad-js"}""",
                """{"type":"url_citation","url":"http://plain.example.org/p","title":"http-ok"}"""
            )
            server.enqueue(
                MockResponse(
                    code = 200,
                    body = """
                        {
                          "status": "completed",
                          "output": [
                            {"type": "reasoning", "summary": [{"text": "ignore me"}]},
                            {"type": "web_search_call", "action": {"query": "Hunger India"}},
                            {
                              "type": "message",
                              "content": [
                                {
                                  "type": "output_text",
                                  "text": "- 重點一 (India)\n- 重點二 (Hunger)\n未查到：章節頁碼",
                                  "annotations": [${urls.joinToString(",")}]
                                }
                              ]
                            }
                          ],
                          "usage": {
                            "input_tokens": 500,
                            "output_tokens": 180,
                            "cost_in_usd_ticks": 600000000
                          }
                        }
                    """.trimIndent()
                )
            )
            val baseUrl = server.url("").toString().trimEnd('/')
            val provider = OpenAiCompatProvider(
                providerId = ProviderId.XAI,
                baseUrlProvider = { baseUrl },
                httpClientFactory = { SecureHttpClientFactory.buildClient(10L, 10L) },
                originGuard = testGuardFor(server),
                consentChecker = allowAllConsent
            )
            val store = InMemoryTransactionalCoachStore()
            val clock = FakeClock()
            val executor = LlmRequestExecutor(store, clock)
            val res = executor.executeWebResearchWithLedger(provider, makeRequest(ProviderId.XAI), "xai-test")

            assertTrue(res is LlmResult.Ok)
            val ok = res as LlmResult.Ok
            assertFalse(ok.value.viewOnly)
            assertNull(ok.value.searchEntryPointHtml)
            assertEquals("- 重點一 (India)\n- 重點二 (Hunger)\n未查到：章節頁碼", ok.value.notes)
            assertFalse(ok.value.notes.contains("ignore me"))
            assertEquals(8, ok.value.sources.size)
            assertEquals("example1.com", ok.value.sources.first().displayDomain())
            assertTrue(ok.value.sources.all { it.url.startsWith("https://") || it.url.startsWith("http://") })
            assertEquals(0.06, ok.usage.exactCostUsd!!, 0.000001)

            val recorded = server.takeRequest()
            assertEquals("/v1/responses", recorded.target)
            val reqJson = json.parseToJsonElement(recorded.body!!.utf8()).jsonObject
            assertEquals(XAI_WEB_RESEARCH_MODEL, reqJson["model"]?.jsonPrimitive?.content)
            assertEquals(false, reqJson["store"]?.jsonPrimitive?.booleanOrNull)
            assertEquals("web_search", reqJson["tools"]?.jsonArray?.first()?.jsonObject?.get("type")?.jsonPrimitive?.content)
            assertEquals("no_inline_citations", reqJson["include"]?.jsonArray?.first()?.jsonPrimitive?.content)
            assertNull(reqJson["text"])

            val ledger = store.listUsageEntries()
            assertEquals(1, ledger.size)
            assertEquals(WEB_RESEARCH_OPERATION_TYPE, ledger[0].operationType)
            assertFalse(ledger[0].costUnknown)
            assertEquals(0.06, ledger[0].estimatedCostUsd!!, 0.000001)
        } finally {
            server.close()
        }
    }

    @Test
    fun xaiResearchWeb_classifiesIncomplete401429AndTimeout() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            val baseUrl = server.url("").toString().trimEnd('/')
            val provider = OpenAiCompatProvider(
                providerId = ProviderId.XAI,
                baseUrlProvider = { baseUrl },
                httpClientFactory = { SecureHttpClientFactory.buildClient(10L, 10L) },
                originGuard = testGuardFor(server),
                consentChecker = allowAllConsent
            )
            server.enqueue(MockResponse(code = 200, body = """{"status":"incomplete","output":[]}"""))
            server.enqueue(MockResponse(code = 401, body = """{"error":"bad key"}"""))
            server.enqueue(MockResponse(code = 429, body = """{"error":"rate limit"}"""))

            assertTrue(provider.researchWeb(makeRequest(ProviderId.XAI), "xai-test") is LlmResult.Truncated)
            assertTrue(provider.researchWeb(makeRequest(ProviderId.XAI), "xai-test") is LlmResult.AuthError)
            assertTrue(provider.researchWeb(makeRequest(ProviderId.XAI), "xai-test") is LlmResult.RateLimited)

            val timeoutProvider = OpenAiCompatProvider(
                providerId = ProviderId.XAI,
                baseUrlProvider = { baseUrl },
                httpClientFactory = {
                    okhttp3.OkHttpClient.Builder()
                        .addInterceptor { throw SocketTimeoutException("timed out") }
                        .build()
                },
                originGuard = testGuardFor(server),
                consentChecker = allowAllConsent
            )
            assertTrue(timeoutProvider.researchWeb(makeRequest(ProviderId.XAI), "xai-test") is LlmResult.OutcomeUnknown)
        } finally {
            server.close()
        }
    }

    @Test
    fun geminiResearchWeb_sendsGoogleSearchWithoutJsonFormat_parsesViewOnlyAnd429Message() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            val rawNotes = "- 這是 Gemini 原文 (Original)\n- 不可修改。\n未查到：無"
            val entryHtml = """<div class="container"><a href="https://www.google.com/search?q=hunger">Google</a></div>"""
            server.enqueue(
                MockResponse(
                    code = 200,
                    body = """
                        {
                          "candidates": [
                            {
                              "finishReason": "STOP",
                              "content": {
                                "parts": [
                                  {"thought": true, "text": "internal thought should be dropped"},
                                  {"text": "- 這是 Gemini 原文 (Original)\n- 不可修改。\n未查到：無"}
                                ]
                              },
                              "groundingMetadata": {
                                "groundingChunks": [
                                  {"web": {"uri": "https://example.edu/hunger", "title": "Example Edu"}},
                                  {"web": {"uri": "https://example.edu/hunger", "title": "Duplicate"}},
                                  {"web": {"uri": "file:///etc/passwd", "title": "Bad"}}
                                ],
                                "searchEntryPoint": {
                                  "renderedContent": "<div class=\"container\"><a href=\"https://www.google.com/search?q=hunger\">Google</a></div>"
                                }
                              }
                            }
                          ],
                          "usageMetadata": {
                            "promptTokenCount": 400,
                            "candidatesTokenCount": 120
                          }
                        }
                    """.trimIndent()
                )
            )
            server.enqueue(MockResponse(code = 429, body = """{"error":"RESOURCE_EXHAUSTED"}"""))

            val baseUrl = server.url("").toString().trimEnd('/')
            val provider = GeminiProvider(
                httpClientFactory = { SecureHttpClientFactory.buildClient(10L, 10L) },
                originGuard = testGuardFor(server),
                consentChecker = allowAllConsent,
                baseHostUrl = baseUrl
            )
            val store = InMemoryTransactionalCoachStore()
            val clock = FakeClock()
            val executor = LlmRequestExecutor(store, clock)
            val res = executor.executeWebResearchWithLedger(provider, makeRequest(ProviderId.GEMINI), "AIza-test")

            assertTrue(res is LlmResult.Ok)
            val ok = res as LlmResult.Ok
            assertTrue(ok.value.viewOnly)
            assertEquals(rawNotes, ok.value.notes)
            assertFalse(ok.value.notes.contains("internal thought"))
            assertEquals(entryHtml, ok.value.searchEntryPointHtml)
            assertEquals(1, ok.value.sources.size)
            assertEquals("https://example.edu/hunger", ok.value.sources.first().url)
            assertEquals("Example Edu", ok.value.sources.first().title)

            val recorded = server.takeRequest()
            assertEquals("/v1beta/models/$GEMINI_WEB_RESEARCH_MODEL:generateContent", recorded.target)
            val reqJson = json.parseToJsonElement(recorded.body!!.utf8()).jsonObject
            assertTrue(reqJson["tools"]?.jsonArray?.first()?.jsonObject?.containsKey("google_search") == true)
            assertNull(reqJson["generationConfig"])

            // Cost for web research without exactCostUsd must be recorded as unknown (not token-estimated)
            val ledger = store.listUsageEntries()
            assertEquals(1, ledger.size)
            assertTrue(ledger[0].costUnknown)
            assertNull(ledger[0].estimatedCostUsd)

            // 429 error message check
            val rateLimited = provider.researchWeb(makeRequest(ProviderId.GEMINI), "AIza-test")
            assertTrue(rateLimited is LlmResult.RateLimited)
            assertEquals(GEMINI_WEB_SEARCH_429_MESSAGE_ZH, webResearchErrorMessage(rateLimited))
        } finally {
            server.close()
        }
    }

    @Test
    fun personaBuilder_withNotesAppendsVerbatim_withoutNotesUnchanged_andViewOnlyBlockedInEngine() = runTest {
        val store = InMemoryTransactionalCoachStore()
        val clock = FakeClock()
        val engine = RoleplayEngine(store, LlmRequestExecutor(store, clock), RoleplayTurnValidator(), clock)
        val captured = mutableListOf<LlmRequest>()
        val personaJson = """
            {
              "title": "討論《Hunger》印度章",
              "universeOrScene": "大學教授辦公室",
              "loreContext": "教授與學生討論書中情節。",
              "aiPersonality": "友善但要求具體",
              "openingLine": "Let's talk about the India chapter in Hunger.",
              "missions": [
                {"id":"m1","descriptionZh":"談論主角在印度的經歷"},
                {"id":"m2","descriptionZh":"說明家庭關係的影響"},
                {"id":"m3","descriptionZh":"提出自己的觀點"}
              ],
              "nativeAccentTag": "en-US",
              "voiceGender": "FEMALE",
              "voiceAge": "ADULT"
            }
        """.trimIndent()
        val delegate = FakeLlmProvider()
        val capturingProvider = object : LlmProvider {
            override val providerId = ProviderId.XAI
            override val capabilities = delegate.capabilities
            override suspend fun generateRawStructured(request: LlmRequest, apiKey: String): LlmResult<String> {
                captured += request
                return LlmResult.Ok(personaJson, "raw", LlmUsage(10, 0, 10), "id-${captured.size}")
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

        // 1) Without notes
        val noNotesRes = engine.generatePersonaCardWithAi(
            universeOrScene = "Hunger",
            userRole = "學生",
            aiRole = "教授",
            extraHint = "討論第三章",
            speechStyle = AiSpeechStyle.MODERN_LIGHT_FLAVOR,
            provider = capturingProvider,
            modelId = "grok-4.20-0309-non-reasoning",
            apiKey = "xai-test"
        )
        assertTrue(noNotesRes is LlmResult.Ok)
        val baselineReq = captured[0]
        assertFalse(baselineReq.systemPolicy.contains("Research notes rules"))
        assertFalse(baselineReq.userPayload.contains("<research_notes>"))
        assertEquals("教授與學生討論書中情節。", (noNotesRes as LlmResult.Ok).value.loreContext)

        // 2) With Grok notes
        val notes = "- 關鍵地點：Kolkata\n- 主角回憶童年飲食經驗\n未查到：出版年份"
        val withNotesRes = engine.generatePersonaCardWithAi(
            universeOrScene = "Hunger",
            userRole = "學生",
            aiRole = "教授",
            extraHint = "討論第三章",
            speechStyle = AiSpeechStyle.MODERN_LIGHT_FLAVOR,
            provider = capturingProvider,
            modelId = "grok-4.20-0309-non-reasoning",
            apiKey = "xai-test",
            researchNotes = notes,
            researchNotesViewOnly = false
        )
        assertTrue(withNotesRes is LlmResult.Ok)
        val withNotesReq = captured[1]
        assertTrue(withNotesReq.systemPolicy.contains("Research notes rules"))
        assertTrue(withNotesReq.systemPolicy.contains("under 400 Traditional Chinese characters"))
        assertTrue(withNotesReq.userPayload.contains("<research_notes>\n$notes\n</research_notes>"))
        val expectedLore = "教授與學生討論書中情節。\n$RESEARCH_NOTES_START_MARKER\n$notes\n$RESEARCH_NOTES_END_MARKER"
        assertEquals(expectedLore, (withNotesRes as LlmResult.Ok).value.loreContext)

        // 3) View-only Gemini notes MUST be blocked at engine layer
        val viewOnlySecret = "GEMINI_SECRET_GROUNDING_CONTENT"
        val viewOnlyRes = engine.generatePersonaCardWithAi(
            universeOrScene = "Hunger",
            userRole = "學生",
            aiRole = "教授",
            extraHint = "討論第三章",
            speechStyle = AiSpeechStyle.MODERN_LIGHT_FLAVOR,
            provider = capturingProvider,
            modelId = "grok-4.20-0309-non-reasoning",
            apiKey = "xai-test",
            researchNotes = viewOnlySecret,
            researchNotesViewOnly = true
        )
        assertTrue(viewOnlyRes is LlmResult.Ok)
        val viewOnlyReq = captured[2]
        assertEquals(baselineReq.systemPolicy, viewOnlyReq.systemPolicy)
        assertEquals(baselineReq.userPayload, viewOnlyReq.userPayload)
        assertFalse(viewOnlyReq.userPayload.contains(viewOnlySecret))
        assertFalse((viewOnlyRes as LlmResult.Ok).value.loreContext.contains(viewOnlySecret))
    }

    @Test
    fun applyResearchNotesToLore_replacesOnlyBetweenMarkers_andRoleplayPayloadAllows3000Chars() {
        val original = "前段文字。\n$RESEARCH_NOTES_START_MARKER\n舊筆記\n$RESEARCH_NOTES_END_MARKER\n後段文字。"
        val replaced = applyResearchNotesToLore(original, "新筆記內容")
        assertEquals(
            "前段文字。\n$RESEARCH_NOTES_START_MARKER\n新筆記內容\n$RESEARCH_NOTES_END_MARKER\n後段文字。",
            replaced
        )

        val noMarker = "原本的背景"
        val appended = applyResearchNotesToLore(noMarker, "第一次查到的資料")
        assertEquals(
            "原本的背景\n$RESEARCH_NOTES_START_MARKER\n第一次查到的資料\n$RESEARCH_NOTES_END_MARKER",
            appended
        )

        val overLimit = "a".repeat(RESEARCH_NOTES_MAX_CHARS + 200)
        val (clamped, truncated) = clampResearchNotes(overLimit)
        assertTrue(truncated)
        assertEquals(RESEARCH_NOTES_MAX_CHARS, clamped.length)

        val longLore = "背".repeat(500) + "\n" + RESEARCH_NOTES_START_MARKER + "\n" +
            "筆".repeat(1800) + "\n" + RESEARCH_NOTES_END_MARKER
        assertTrue(longLore.length < 3000)
        val payload = PromptBuilder.buildRoleplayUserPayload(
            persona = PersonaCard(
                title = "t",
                universeOrScene = "u",
                userRole = "me",
                aiRole = "ai",
                loreContext = longLore,
                aiPersonality = "p",
                openingLine = "hi",
                missions = emptyList()
            ),
            completedMissions = emptySet(),
            rollingSummary = "",
            userText = "Hello"
        )
        assertTrue(payload.contains(RESEARCH_NOTES_END_MARKER))
        assertTrue(payload.contains(longLore))
    }

    @Test
    fun researchManager_cancelDropsLateResult_andBlocksViewOnlyNotes() = runTest {
        val store = InMemoryTransactionalCoachStore()
        val clock = FakeClock()
        val engine = RoleplayEngine(store, LlmRequestExecutor(store, clock), RoleplayTurnValidator(), clock)
        val deferred = CompletableDeferred<LlmResult<WebResearch>>()
        val delayedProvider = object : LlmProvider {
            override val providerId = ProviderId.XAI
            override val capabilities = FakeLlmProvider().capabilities
            override suspend fun generateRawStructured(request: LlmRequest, apiKey: String) =
                error("unused")
            override suspend fun researchWeb(request: LlmRequest, apiKey: String): LlmResult<WebResearch> =
                deferred.await()
            override suspend fun transcribeAudio(
                audioFile: File,
                mimeType: String,
                modelId: String,
                apiKey: String,
                logicalOperationKey: String
            ) = error("unused")
            override suspend fun listModels(apiKey: String) = Result.success(emptyList<String>())
        }

        val updates = mutableListOf<PersonaResearchUiState>()
        val manager = PersonaWebResearchManager(
            scope = this,
            engine = engine,
            onStateChange = { updates += it }
        )
        manager.prepare(listOf(ProviderId.XAI, ProviderId.GEMINI))
        assertEquals(ProviderId.XAI, manager.state.selectedProvider)

        manager.start("Hunger", "India", delayedProvider, "xai-test")
        assertEquals(PersonaResearchPhase.LOADING, manager.state.phase)

        manager.cancel()
        assertEquals(PersonaResearchPhase.FORM, manager.state.phase)

        // Complete late result AFTER cancel: must NOT flip phase to RESULT or populate result
        deferred.complete(
            LlmResult.Ok(
                WebResearch("LATE_RESULT", listOf(WebSource("https://example.com")), viewOnly = false),
                "LATE_RESULT",
                LlmUsage(),
                "late-id"
            )
        )
        advanceUntilIdle()
        assertEquals(PersonaResearchPhase.FORM, manager.state.phase)
        assertNull(manager.state.result)
        assertEquals("", manager.state.editableNotes)

        // ViewOnly blocking check in ViewModel manager layer
        val geminiDeferred = CompletableDeferred<LlmResult<WebResearch>>()
        val geminiFake = object : LlmProvider {
            override val providerId = ProviderId.GEMINI
            override val capabilities = FakeLlmProvider().capabilities
            override suspend fun generateRawStructured(request: LlmRequest, apiKey: String) =
                error("unused")
            override suspend fun researchWeb(request: LlmRequest, apiKey: String): LlmResult<WebResearch> =
                geminiDeferred.await()
            override suspend fun transcribeAudio(
                audioFile: File,
                mimeType: String,
                modelId: String,
                apiKey: String,
                logicalOperationKey: String
            ) = error("unused")
            override suspend fun listModels(apiKey: String) = Result.success(emptyList<String>())
        }
        manager.start("Hunger", "India", geminiFake, "AIza-test")
        geminiDeferred.complete(
            LlmResult.Ok(
                WebResearch("GEMINI_VIEW_ONLY", listOf(WebSource("https://example.com")), "<div>g</div>", viewOnly = true),
                "",
                LlmUsage(),
                "gem-id"
            )
        )
        advanceUntilIdle()
        assertEquals(PersonaResearchPhase.RESULT, manager.state.phase)
        assertTrue(manager.state.result?.viewOnly == true)
        assertEquals("", manager.state.editableNotes)
        val (safeNotes, wasViewOnly) = manager.safeNotesForGeneration("GEMINI_VIEW_ONLY")
        assertNull(safeNotes)
        assertTrue(wasViewOnly)
        manager.reset()
        assertNull(manager.state.result)
    }

    @Test
    fun verdictLines_threeCasesForGrokAndGemini_notFoundReturnsToFormAndRecordsSucceeded() = runTest {
        // Pure parser checks for both viewOnly=false (Grok) and viewOnly=true (Gemini)
        assertEquals(ResearchVerdictResult.NotFound, parseResearchVerdict("  $RESEARCH_VERDICT_NOT_FOUND\n不要顯示", viewOnly = false))
        assertEquals(ResearchVerdictResult.NotFound, parseResearchVerdict("  $RESEARCH_VERDICT_NOT_FOUND\n不要顯示", viewOnly = true))

        val foundRaw = "$RESEARCH_VERDICT_FOUND\n- 重點一\n未查到：無"
        assertEquals(ResearchVerdictResult.Found("- 重點一\n未查到：無"), parseResearchVerdict(foundRaw, viewOnly = false))
        assertEquals(ResearchVerdictResult.Found(foundRaw), parseResearchVerdict(foundRaw, viewOnly = true))

        val noVerdict = "- 沒有判定行\n未查到：無"
        assertEquals(ResearchVerdictResult.Found(noVerdict), parseResearchVerdict(noVerdict, viewOnly = false))
        assertEquals(ResearchVerdictResult.Found(noVerdict), parseResearchVerdict(noVerdict, viewOnly = true))

        // Manager end-to-end check: NotFound message differs between add/edit mode and usage is SUCCEEDED
        val store = InMemoryTransactionalCoachStore()
        val clock = FakeClock()
        val engine = RoleplayEngine(store, LlmRequestExecutor(store, clock), RoleplayTurnValidator(), clock)
        val notFoundProvider = object : LlmProvider {
            override val providerId = ProviderId.XAI
            override val capabilities = FakeLlmProvider().capabilities
            override suspend fun generateRawStructured(request: LlmRequest, apiKey: String) = error("unused")
            override suspend fun researchWeb(request: LlmRequest, apiKey: String) = LlmResult.Ok(
                WebResearch("$RESEARCH_VERDICT_NOT_FOUND\n雜訊內容", emptyList(), viewOnly = false),
                "raw",
                LlmUsage(inputTokens = 100, outputTokens = 10, exactCostUsd = 0.01),
                "nf-${store.listUsageEntries().size}"
            )
            override suspend fun transcribeAudio(
                audioFile: File,
                mimeType: String,
                modelId: String,
                apiKey: String,
                logicalOperationKey: String
            ) = error("unused")
            override suspend fun listModels(apiKey: String) = Result.success(emptyList<String>())
        }
        val manager = PersonaWebResearchManager(scope = this, engine = engine, onStateChange = {})
        manager.prepare(listOf(ProviderId.XAI))
        manager.start("不存在的書", "第三章", notFoundProvider, "xai-test", isEditMode = false)
        advanceUntilIdle()
        assertEquals(PersonaResearchPhase.FORM, manager.state.phase)
        assertNull(manager.state.result)
        assertTrue(manager.state.errorMessage!!.contains("取消勾選"))
        assertEquals(UsageOutcome.SUCCEEDED, store.listUsageEntries().single().outcome)

        manager.start("不存在的書", "第三章", notFoundProvider, "xai-test", isEditMode = true)
        advanceUntilIdle()
        assertEquals(PersonaResearchPhase.FORM, manager.state.phase)
        assertFalse(manager.state.errorMessage!!.contains("取消勾選"))
        assertTrue(manager.state.errorMessage!!.contains("查不到這個作品或場景的可靠資料"))

        // Gemini with 查證：有 keeps line 1 verbatim in result
        val geminiFoundProvider = object : LlmProvider {
            override val providerId = ProviderId.GEMINI
            override val capabilities = FakeLlmProvider().capabilities
            override suspend fun generateRawStructured(request: LlmRequest, apiKey: String) = error("unused")
            override suspend fun researchWeb(request: LlmRequest, apiKey: String) = LlmResult.Ok(
                WebResearch(foundRaw, emptyList(), viewOnly = true),
                "",
                LlmUsage(inputTokens = 100, outputTokens = 10),
                "gem-found-1"
            )
            override suspend fun transcribeAudio(
                audioFile: File,
                mimeType: String,
                modelId: String,
                apiKey: String,
                logicalOperationKey: String
            ) = error("unused")
            override suspend fun listModels(apiKey: String) = Result.success(emptyList<String>())
        }
        manager.start("Hunger", "India", geminiFoundProvider, "AIza-test", isEditMode = false)
        advanceUntilIdle()
        assertEquals(PersonaResearchPhase.RESULT, manager.state.phase)
        assertEquals(foundRaw, manager.state.result?.notes)
    }

    @Test
    fun reResearch_stripsOldResearchBlock_andPayloadOmitsRoles() = runTest {
        val store = InMemoryTransactionalCoachStore()
        val clock = FakeClock()
        val engine = RoleplayEngine(store, LlmRequestExecutor(store, clock), RoleplayTurnValidator(), clock)
        var capturedPayload = ""
        val capturingProvider = object : LlmProvider {
            override val providerId = ProviderId.XAI
            override val capabilities = FakeLlmProvider().capabilities
            override suspend fun generateRawStructured(request: LlmRequest, apiKey: String) = error("unused")
            override suspend fun researchWeb(request: LlmRequest, apiKey: String): LlmResult<WebResearch> {
                capturedPayload = request.userPayload
                return LlmResult.Ok(
                    WebResearch("$RESEARCH_VERDICT_FOUND\n- 新內容", emptyList(), viewOnly = false),
                    "raw",
                    LlmUsage(),
                    "rr-1"
                )
            }
            override suspend fun transcribeAudio(
                audioFile: File,
                mimeType: String,
                modelId: String,
                apiKey: String,
                logicalOperationKey: String
            ) = error("unused")
            override suspend fun listModels(apiKey: String) = Result.success(emptyList<String>())
        }
        val oldLore = "討論第四章\n$RESEARCH_NOTES_START_MARKER\n舊的印度章筆記\n$RESEARCH_NOTES_END_MARKER\n"
        assertEquals("討論第四章", stripResearchNotesBlock(oldLore))
        engine.researchWithWeb("Hunger", oldLore, capturingProvider, "xai-test")
        assertTrue(capturedPayload.contains("作品或場景：Hunger"))
        assertTrue(capturedPayload.contains("想討論的重點：討論第四章"))
        assertFalse(capturedPayload.contains("舊的印度章筆記"))
        assertFalse(capturedPayload.contains(RESEARCH_NOTES_START_MARKER))
        assertFalse(capturedPayload.contains("我扮演誰"))
        assertFalse(capturedPayload.contains("AI 扮演誰"))
    }

    @Test
    fun roleplaySystemPolicy_addsExtraRulesOnlyWhenNotesPresent_andBuildErrorPreservesNotes() = runTest {
        val withoutNotes = PromptBuilder.roleplaySystemPolicy(AiSpeechStyle.MODERN_LIGHT_FLAVOR, InputSource.KEYBOARD, hasWebResearchNotes = false)
        val defaultPolicy = PromptBuilder.roleplaySystemPolicy(AiSpeechStyle.MODERN_LIGHT_FLAVOR, InputSource.KEYBOARD)
        assertEquals(defaultPolicy, withoutNotes)
        assertFalse(withoutNotes.contains("Extra rules for `roleplayReply`"))

        val withNotes = PromptBuilder.roleplaySystemPolicy(AiSpeechStyle.MODERN_LIGHT_FLAVOR, InputSource.KEYBOARD, hasWebResearchNotes = true)
        assertTrue(withNotes.contains("3) Extra rules for `roleplayReply`, because Lore contains web research notes between 【上網查到的資料】 and 【資料結束】:"))
        assertTrue(withNotes.contains("Never say \"let's stay focused\""))
        assertTrue(withNotes.endsWith("[/IMMUTABLE_SYSTEM_POLICY]"))

        val store = InMemoryTransactionalCoachStore()
        val clock = FakeClock()
        val engine = RoleplayEngine(store, LlmRequestExecutor(store, clock), RoleplayTurnValidator(), clock)
        val grokOkProvider = object : LlmProvider {
            override val providerId = ProviderId.XAI
            override val capabilities = FakeLlmProvider().capabilities
            override suspend fun generateRawStructured(request: LlmRequest, apiKey: String) = error("unused")
            override suspend fun researchWeb(request: LlmRequest, apiKey: String) = LlmResult.Ok(
                WebResearch("$RESEARCH_VERDICT_FOUND\n- 原始筆記", emptyList(), viewOnly = false),
                "raw",
                LlmUsage(),
                "err-test-1"
            )
            override suspend fun transcribeAudio(
                audioFile: File,
                mimeType: String,
                modelId: String,
                apiKey: String,
                logicalOperationKey: String
            ) = error("unused")
            override suspend fun listModels(apiKey: String) = Result.success(emptyList<String>())
        }
        val manager = PersonaWebResearchManager(scope = this, engine = engine, onStateChange = {})
        manager.prepare(listOf(ProviderId.XAI))
        manager.start("Hunger", "India", grokOkProvider, "xai-test")
        advanceUntilIdle()
        assertEquals("- 原始筆記", manager.state.editableNotes)
        manager.updateEditableNotes("- 使用者改過的筆記")
        manager.showBuildErrorInPlace("AI 生成角色失敗：網路連線失敗")
        assertEquals(PersonaResearchPhase.RESULT, manager.state.phase)
        assertEquals("- 使用者改過的筆記", manager.state.editableNotes)
        assertEquals("AI 生成角色失敗：網路連線失敗", manager.state.errorMessage)
    }
}
