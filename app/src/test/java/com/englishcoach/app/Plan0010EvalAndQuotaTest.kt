package com.englishcoach.app

import com.englishcoach.app.core.data.InMemoryTransactionalCoachStore
import com.englishcoach.app.core.domain.EvalFailCode
import com.englishcoach.app.core.domain.EvalFailureMessages
import com.englishcoach.app.core.domain.MistakeAdmissionPolicy
import com.englishcoach.app.core.domain.PromptBuilder
import com.englishcoach.app.core.domain.RoleplayEngine
import com.englishcoach.app.core.domain.RoleplaySubmitResult
import com.englishcoach.app.core.domain.RoleplayTurnValidator
import com.englishcoach.app.core.domain.isSameNormalizedSentence
import com.englishcoach.app.core.llm.FakeLlmProvider
import com.englishcoach.app.core.llm.LlmRequestExecutor
import com.englishcoach.app.core.llm.LlmResult
import com.englishcoach.app.core.llm.LlmUsage
import com.englishcoach.app.core.llm.PracticeModelProber
import com.englishcoach.app.core.model.*
import com.englishcoach.app.ui.roleplay.buildRoleplaySummaryFromStore
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Plan0010EvalAndQuotaTest {

    private fun bilboPersona(): PersonaCard = PersonaCard(
        uuid = "persona-0010",
        title = "《魔戒》袋底洞的午後茶敘",
        universeOrScene = "夏爾霍比屯袋底洞 (Bag End)",
        userRole = "灰袍甘道夫",
        aiRole = "比爾博·巴金斯",
        loreContext = "袋底洞剛烤好司康與蘋果派，茶壺正冒著熱氣。",
        aiPersonality = "機智禮貌矜持",
        openingLine = "Good morning, Gandalf!",
        missions = listOf(MissionDef("m1", "向比爾博問候並詢問點心或茶")),
        speechStyle = AiSpeechStyle.MODERN_LIGHT_FLAVOR
    )

    @Test
    fun promptV43_hasFormalRegisterRuleAndVersion() {
        assertEquals("v4.3", PromptBuilder.PROMPT_VERSION)
        val policy = PromptBuilder.roleplaySystemPolicy(AiSpeechStyle.MODERN_LIGHT_FLAVOR, InputSource.KEYBOARD)
        assertTrue(policy.contains("Greetings"))
        assertTrue(policy.contains("What have you prepared for me?"))
        assertTrue(policy.contains("符合角色，但現代日常少這樣說"))
        assertTrue(policy.contains("REGISTER"))
        assertTrue(policy.contains("ONLY when the learner is clearly and intentionally quoting"))
    }

    @Test
    fun registerOnlyUnnatural_skipsMistakeDeckCountsAsNaturalAndIncrementsReminder_whileMixedAdmitsCard() = runTest {
        val validator = RoleplayTurnValidator()

        // 1. Register-only UNNATURAL -> no card, counts in naturalCount, increments registerOnlyCount
        run {
            val store = InMemoryTransactionalCoachStore()
            val clock = FakeClock(1_000_000L)
            val engine = RoleplayEngine(store, LlmRequestExecutor(store, clock), validator, clock)
            val persona = bilboPersona()
            val session = ChatSession(uuid = "sess-reg-only", personaUuid = persona.uuid, title = persona.title)
            store.upsertPersona(persona)
            store.upsertChatSession(session)

            val registerOnlyEval = TurnEvaluation(
                status = EvalStatus.UNNATURAL,
                intendedMeaningZh = "問候朋友並詢問準備了什麼",
                correctedText = "Good to see you, my friend! What did you make today?",
                learningPointKey = "casual_greeting",
                issues = listOf(
                    EvalIssue(
                        span = "Greetings, my friend. What have you prepared for me?",
                        type = IssueType.REGISTER,
                        severity = 1,
                        fix = "Good to see you, my friend! What did you make today?",
                        whyZh = "符合角色，但現代日常少這樣說；對老朋友打招呼用 Good to see you 或 Hey 更親切。"
                    )
                ),
                alternatives = listOf("Hey my friend, what's baking today?")
            )
            assertTrue(registerOnlyEval.isRegisterOnlyUnnatural())
            assertFalse(MistakeAdmissionPolicy.shouldAdmit(registerOnlyEval))

            val payload = """
                {
                  "roleplayReply": "Come on in, Gandalf!",
                  "completedMissions": [{"missionId": "m1", "missionEvidenceSpan": "What have you prepared for me?"}],
                  "evaluation": {
                    "status": "UNNATURAL",
                    "intendedMeaningZh": "問候朋友並詢問準備了什麼",
                    "correctedText": "Good to see you, my friend! What did you make today?",
                    "learningPointKey": "casual_greeting",
                    "issues": [
                      {
                        "span": "Greetings, my friend. What have you prepared for me?",
                        "type": "REGISTER",
                        "severity": 1,
                        "fix": "Good to see you, my friend! What did you make today?",
                        "whyZh": "符合角色，但現代日常少這樣說；對老朋友打招呼用 Good to see you 或 Hey 更親切。"
                      }
                    ],
                    "alternatives": ["Hey my friend, what's baking today?"],
                    "modernEquivalentForCharacter": ""
                  }
                }
            """.trimIndent()
            val fake = FakeLlmProvider().apply {
                scriptedStructuredResults.addLast(LlmResult.Ok(payload, payload, LlmUsage(40, 0, 40), "r1"))
            }

            val res = engine.submitUserTurn(
                session = session,
                persona = persona,
                userText = "Greetings, my friend. What have you prepared for me?",
                inputSource = InputSource.KEYBOARD,
                userEditedTranscript = false,
                provider = fake,
                modelId = "gemini-3.5-flash",
                apiKey = "test-key"
            )
            assertTrue(res is RoleplaySubmitResult.Success)
            assertEquals(0, store.listMistakeCards().size)

            val (_, summary) = buildRoleplaySummaryFromStore(store, persona, session)
            assertEquals(1, summary.totalUserTurns)
            assertEquals(1, summary.naturalCount)
            assertEquals(1, summary.registerOnlyCount)
        }

        // 2. REGISTER + COLLOCATION UNNATURAL -> admits card, NOT counted as natural, reminder = 0
        run {
            val store = InMemoryTransactionalCoachStore()
            val clock = FakeClock(2_000_000L)
            val engine = RoleplayEngine(store, LlmRequestExecutor(store, clock), validator, clock)
            val persona = bilboPersona()
            val session = ChatSession(uuid = "sess-mixed", personaUuid = persona.uuid, title = persona.title)
            store.upsertPersona(persona)
            store.upsertChatSession(session)

            val mixedEval = TurnEvaluation(
                status = EvalStatus.UNNATURAL,
                correctedText = "Good to see you! The shop is cash only.",
                issues = listOf(
                    EvalIssue("Greetings", IssueType.REGISTER, 1, "Hi", "偏正式"),
                    EvalIssue("only cash", IssueType.COLLOCATION, 2, "cash only", "用字搭配不自然")
                )
            )
            assertFalse(mixedEval.isRegisterOnlyUnnatural())
            assertTrue(MistakeAdmissionPolicy.shouldAdmit(mixedEval))

            val payload = """
                {
                  "roleplayReply": "Got it!",
                  "completedMissions": [],
                  "evaluation": {
                    "status": "UNNATURAL",
                    "intendedMeaningZh": "這家店只收現金",
                    "correctedText": "The shop is cash only.",
                    "learningPointKey": "register_and_collocation",
                    "issues": [
                      {
                        "span": "Greetings",
                        "type": "REGISTER",
                        "severity": 1,
                        "fix": "Hi",
                        "whyZh": "日常少用 Greetings。"
                      },
                      {
                        "span": "only cash",
                        "type": "COLLOCATION",
                        "severity": 2,
                        "fix": "cash only",
                        "whyZh": "be 後面習慣用 cash only。"
                      }
                    ],
                    "alternatives": ["It's cash only."],
                    "modernEquivalentForCharacter": ""
                  }
                }
            """.trimIndent()
            val fake = FakeLlmProvider().apply {
                scriptedStructuredResults.addLast(LlmResult.Ok(payload, payload, LlmUsage(40, 0, 40), "r2"))
            }

            val res = engine.submitUserTurn(
                session = session,
                persona = persona,
                userText = "Greetings, this shop is only cash.",
                inputSource = InputSource.KEYBOARD,
                userEditedTranscript = false,
                provider = fake,
                modelId = "gemini-3.5-flash",
                apiKey = "test-key"
            )
            assertTrue(res is RoleplaySubmitResult.Success)
            assertEquals(1, store.listMistakeCards().size)

            val (_, summary) = buildRoleplaySummaryFromStore(store, persona, session)
            assertEquals(1, summary.totalUserTurns)
            assertEquals(0, summary.naturalCount)
            assertEquals(0, summary.registerOnlyCount)
        }
    }

    @Test
    fun autoEvalRepair_preservesFirstTurnVerifiedMissions() = runTest {
        val store = InMemoryTransactionalCoachStore()
        val clock = FakeClock(3_000_000L)
        val engine = RoleplayEngine(store, LlmRequestExecutor(store, clock), RoleplayTurnValidator(), clock)
        val persona = bilboPersona()
        val session = ChatSession(uuid = "sess-retry-mission", personaUuid = persona.uuid, title = persona.title)
        store.upsertPersona(persona)
        store.upsertChatSession(session)

        val attempt1WithMissionButMissingCorrection = """
            {
              "roleplayReply": "Ah, Gandalf! Come on in for some tea!",
              "completedMissions": [{"missionId": "m1", "missionEvidenceSpan": "I want eat some cake, you have tea"}],
              "evaluation": {
                "status": "GRAMMAR_ERROR",
                "intendedMeaningZh": "我想吃蛋糕，你有茶嗎？",
                "correctedText": "",
                "learningPointKey": "want_to_eat",
                "issues": [],
                "alternatives": [],
                "modernEquivalentForCharacter": ""
              }
            }
        """.trimIndent()

        val attempt2RepairedWithEmptyMissions = """
            {
              "roleplayReply": "Ignored reply",
              "completedMissions": [],
              "evaluation": {
                "status": "GRAMMAR_ERROR",
                "intendedMeaningZh": "我想吃蛋糕，你有茶嗎？",
                "correctedText": "I want to eat some cake. Do you have tea?",
                "learningPointKey": "want_to_eat",
                "issues": [
                  {
                    "span": "want eat",
                    "type": "GRAMMAR",
                    "severity": 2,
                    "fix": "want to eat",
                    "whyZh": "want 後接動詞需加 to。"
                  }
                ],
                "alternatives": ["I'd love some cake. Do you have any tea?"],
                "modernEquivalentForCharacter": ""
              }
            }
        """.trimIndent()

        val fake = FakeLlmProvider().apply {
            scriptedStructuredResults.addLast(
                LlmResult.Ok(attempt1WithMissionButMissingCorrection, "raw1", LlmUsage(20, 0, 20), "rm-1")
            )
            scriptedStructuredResults.addLast(
                LlmResult.Ok(attempt2RepairedWithEmptyMissions, "raw2", LlmUsage(20, 0, 20), "rm-2")
            )
        }

        val submit = engine.submitUserTurn(
            session = session,
            persona = persona,
            userText = "I want eat some cake, you have tea?",
            inputSource = InputSource.KEYBOARD,
            userEditedTranscript = false,
            provider = fake,
            modelId = "gemini-3.5-flash",
            apiKey = "test-key"
        )
        assertTrue(submit is RoleplaySubmitResult.Success)
        val ok = submit as RoleplaySubmitResult.Success
        assertEquals("Ah, Gandalf! Come on in for some tea!", ok.aiMessage.text)
        assertEquals(listOf("m1"), ok.newlyCompletedMissionIds)
        assertEquals(listOf("m1"), store.getChatSession(session.uuid)?.completedMissionIds)
    }

    @Test
    fun evalFailureMessagesAndSentenceNormalization_neverExposeCodeIdentifiersAndNormalizePunctuation() {
        assertEquals("AI 沒有給修正後的句子", EvalFailCode.MISSING_CORRECTED_TEXT.messageZh)
        assertEquals("AI 沒有回傳角色台詞", EvalFailCode.EMPTY_ROLEPLAY_REPLY.messageZh)
        EvalFailCode.entries.forEach { code ->
            assertFalse(code.messageZh.contains("correctedText"))
            assertFalse(code.messageZh.contains("roleplayReply"))
            assertFalse(code.messageZh.contains("JSON", ignoreCase = true))
            assertFalse(code.messageZh.contains("MAX_TOKENS"))
        }
        assertEquals(
            "免費額度用完或請求太頻繁，請稍後再試",
            EvalFailureMessages.fromLlmResult(LlmResult.RateLimited(null, "Gemini 限流或過載 (429)", "r429", 429))
        )
        assertEquals(
            "AI 伺服器目前過載，請稍後再試",
            EvalFailureMessages.fromLlmResult(LlmResult.RateLimited(null, "Gemini 限流或過載 (503)", "r503", 503))
        )

        assertTrue(
            isSameNormalizedSentence(
                "Hi Bilbo, what are we having for tea?",
                "  hi bilbo,   what are we having for tea!  "
            )
        )
        assertFalse(
            isSameNormalizedSentence(
                "What do you have for me today?",
                "What have you prepared for me?"
            )
        )
    }

    @Test
    fun proberStatusMessages_distinguish429And503AndTimeoutAnd404ByHttpCode() = runTest {
        // 1. 429 even when message contains "過載" -> quota/rate-limit, NOT Google過載
        run {
            val store = InMemoryTransactionalCoachStore()
            val fake = FakeLlmProvider(ProviderId.GEMINI).apply {
                modelsResult = Result.success(listOf("gemini-3.5-flash"))
                perModelStructuredResults["gemini-3.5-flash"] = LlmResult.RateLimited(
                    retryAfterSeconds = null,
                    message = "Gemini 限流或過載 (429)",
                    attemptRequestId = "req-429",
                    httpStatusCode = 429
                )
            }
            val out = PracticeModelProber(LlmRequestExecutor(store, FakeClock())).probeAvailableModels(
                fake, "k", ProviderId.GEMINI, "", ""
            )
            assertTrue(out.availableModels.isEmpty())
            assertEquals("免費額度用完或請求太頻繁，請稍後再試或換模型".let { "❌ $it" }, out.statusMessageZh)
            assertFalse(out.statusMessageZh.contains("Google 目前過載"))
        }

        // 2. 503 -> Google 目前過載
        run {
            val store = InMemoryTransactionalCoachStore()
            val fake = FakeLlmProvider(ProviderId.GEMINI).apply {
                modelsResult = Result.success(listOf("gemini-3.5-flash"))
                perModelStructuredResults["gemini-3.5-flash"] = LlmResult.RateLimited(
                    retryAfterSeconds = null,
                    message = "Gemini 限流或過載 (503)",
                    attemptRequestId = "req-503",
                    httpStatusCode = 503
                )
            }
            val out = PracticeModelProber(LlmRequestExecutor(store, FakeClock())).probeAvailableModels(
                fake, "k", ProviderId.GEMINI, "", ""
            )
            assertEquals("❌ Google 目前過載，請稍候再試", out.statusMessageZh)
        }

        // 3. Timeout -> Google 目前過載
        run {
            val store = InMemoryTransactionalCoachStore()
            val fake = FakeLlmProvider(ProviderId.GEMINI).apply {
                modelsResult = Result.success(listOf("gemini-3.5-flash"))
                perModelStructuredResults["gemini-3.5-flash"] = LlmResult.OutcomeUnknown("請求逾時", "req-to")
            }
            val out = PracticeModelProber(LlmRequestExecutor(store, FakeClock())).probeAvailableModels(
                fake, "k", ProviderId.GEMINI, "", ""
            )
            assertEquals("❌ Google 目前過載，請稍候再試", out.statusMessageZh)
        }

        // 4. 404 -> unsupported, NOT Google 目前過載
        run {
            val store = InMemoryTransactionalCoachStore()
            val fake = FakeLlmProvider(ProviderId.GEMINI).apply {
                modelsResult = Result.success(listOf("gemini-3.5-flash", "gemini-2.5-flash"))
                perModelStructuredResults["gemini-2.5-flash"] = LlmResult.NetworkError("HTTP 404 NOT_FOUND", "req-404", 404)
            }
            val out = PracticeModelProber(LlmRequestExecutor(store, FakeClock())).probeAvailableModels(
                fake, "k", ProviderId.GEMINI, "", ""
            )
            assertEquals(listOf("gemini-3.5-flash"), out.availableModels)
            assertTrue(out.statusMessageZh.contains("不支援"))
            assertFalse(out.statusMessageZh.contains("Google 目前過載"))
        }

        // 5. Mixed skip reasons (3 overload [503 + 529 + timeout], 1 quota [429 with 過載 text], 1 unsupported [404])
        run {
            val store = InMemoryTransactionalCoachStore()
            val fake = FakeLlmProvider(ProviderId.GEMINI).apply {
                modelsResult = Result.success(
                    listOf(
                        "gemini-3.8-flash",
                        "gemini-3.7-flash",
                        "gemini-3.6-flash",
                        "gemini-3.5-flash",
                        "gemini-3.5-flash-lite",
                        "gemini-2.5-flash"
                    )
                )
                perModelStructuredResults["gemini-3.7-flash"] =
                    LlmResult.RateLimited(null, "Gemini 限流或過載 (503)", "r1", 503)
                perModelStructuredResults["gemini-3.6-flash"] =
                    LlmResult.RateLimited(null, "Gemini 限流或過載 (529)", "r2", 529)
                perModelStructuredResults["gemini-3.5-flash"] =
                    LlmResult.OutcomeUnknown("請求逾時", "r3")
                perModelStructuredResults["gemini-3.5-flash-lite"] =
                    LlmResult.RateLimited(null, "Gemini 限流或過載 (429)", "r4", 429)
                perModelStructuredResults["gemini-2.5-flash"] =
                    LlmResult.NetworkError("HTTP 404", "r5", 404)
            }
            val out = PracticeModelProber(LlmRequestExecutor(store, FakeClock())).probeAvailableModels(
                fake, "k", ProviderId.GEMINI, "", ""
            )
            assertEquals(listOf("gemini-3.8-flash"), out.availableModels)
            assertTrue(out.statusMessageZh.contains("3 個過載、1 個額度用完、1 個不支援"))
        }
    }
}
