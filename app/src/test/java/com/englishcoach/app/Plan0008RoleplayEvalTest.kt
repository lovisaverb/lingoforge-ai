package com.englishcoach.app

import com.englishcoach.app.core.data.InMemoryTransactionalCoachStore
import com.englishcoach.app.core.domain.PromptBuilder
import com.englishcoach.app.core.domain.RoleplayEngine
import com.englishcoach.app.core.domain.RoleplaySubmitResult
import com.englishcoach.app.core.domain.RoleplayTurnValidator
import com.englishcoach.app.core.domain.RoleplayValidationResult
import com.englishcoach.app.core.llm.FakeLlmProvider
import com.englishcoach.app.core.llm.LlmRequestExecutor
import com.englishcoach.app.core.llm.LlmResult
import com.englishcoach.app.core.llm.LlmUsage
import com.englishcoach.app.core.llm.SchemaKind
import com.englishcoach.app.core.llm.buildJsonSchemaObject
import com.englishcoach.app.core.model.AiSpeechStyle
import com.englishcoach.app.core.model.ChatSession
import com.englishcoach.app.core.model.EvalStatus
import com.englishcoach.app.core.model.InputSource
import com.englishcoach.app.core.model.IssueType
import com.englishcoach.app.core.model.MissionDef
import com.englishcoach.app.core.model.MonotonicClock
import com.englishcoach.app.core.model.PersonaCard
import com.englishcoach.app.core.model.ProviderId
import com.englishcoach.app.core.model.labelZh
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class Plan0008RoleplayEvalTest {

    private val json = Json { ignoreUnknownKeys = true }

    private fun fixedClock(epochMs: Long): MonotonicClock = object : MonotonicClock {
        override fun elapsedRealtimeMs(): Long = epochMs
        override fun nowEpochMs(): Long = epochMs
    }

    private fun readFixture(name: String): Pair<String, String> {
        val stream = javaClass.classLoader?.getResourceAsStream("fixtures/0008/$name")
        val text = if (stream != null) {
            stream.bufferedReader().use { it.readText() }
        } else {
            val file = File("src/test/resources/fixtures/0008/$name").takeIf { it.exists() }
                ?: File("app/src/test/resources/fixtures/0008/$name")
            file.readText()
        }
        val root = json.parseToJsonElement(text).jsonObject
        val learnerUtterance = root["learnerUtterance"]!!.jsonPrimitive.content
        val modelTextJson = json.encodeToString(root["modelText"]!!.jsonObject)
        return learnerUtterance to modelTextJson
    }

    private fun bilboPersona(): PersonaCard = PersonaCard(
        uuid = "persona-lotr-bag-end",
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
    fun schemaAndPromptV43_defineAllowedStatusesIssueTypesAndSeverityBounds() {
        assertEquals("v4.3", PromptBuilder.PROMPT_VERSION)
        val policy = PromptBuilder.roleplaySystemPolicy(AiSpeechStyle.MODERN_LIGHT_FLAVOR, InputSource.KEYBOARD)
        assertTrue(policy.contains("GRAMMAR_ERROR"))
        assertTrue(policy.contains("IN_CHARACTER_OK"))
        assertTrue(policy.contains("INCOMPLETE_SENTENCE"))
        assertTrue(policy.contains("The shop is cash only."))

        val schema = buildJsonSchemaObject(SchemaKind.ROLEPLAY_TURN)
        val evalProps = schema["properties"]!!.jsonObject["evaluation"]!!.jsonObject["properties"]!!.jsonObject
        val statusEnum = evalProps["status"]!!.jsonObject["enum"]!!.jsonArray.map { it.jsonPrimitive.content }
        assertTrue(EvalStatus.GRAMMAR_ERROR.name in statusEnum)
        assertTrue(EvalStatus.UNNATURAL.name in statusEnum)
        assertTrue(EvalStatus.IN_CHARACTER_OK.name in statusEnum)

        val issueProps = evalProps["issues"]!!.jsonObject["items"]!!.jsonObject["properties"]!!.jsonObject
        val issueEnum = issueProps["type"]!!.jsonObject["enum"]!!.jsonArray.map { it.jsonPrimitive.content }
        assertTrue("GRAMMAR" in issueEnum)
        assertTrue("OTHER" in issueEnum)
        assertEquals(11, issueEnum.size)
        assertEquals("1", issueProps["severity"]!!.jsonObject["minimum"]!!.jsonPrimitive.content)
        assertEquals("3", issueProps["severity"]!!.jsonObject["maximum"]!!.jsonPrimitive.content)
        assertEquals("文法", IssueType.GRAMMAR.labelZh())
        assertEquals("語氣／場合", IssueType.REGISTER.labelZh())
    }

    @Test
    fun fixtures0008_errorResponsesCoerceToGrammarErrorAndAdmitCardsWhileNaturalDoesNot() = runBlocking {
        val validator = RoleplayTurnValidator()
        val errorFixtures = listOf(
            "grammar-error-1-gemini-3.5-flash.json",
            "grammar-error-1-gemini-3.6-flash.json",
            "grammar-error-2-gemini-3.5-flash.json"
        )

        errorFixtures.forEachIndexed { idx, fixtureName ->
            val store = InMemoryTransactionalCoachStore()
            val clock = fixedClock(1_000_000L + idx * 10_000L)
            val executor = LlmRequestExecutor(store, clock)
            val engine = RoleplayEngine(store, executor, validator, clock)
            val persona = bilboPersona()
            val session = ChatSession(uuid = "sess-$idx", personaUuid = persona.uuid, title = persona.title)
            store.upsertPersona(persona)
            store.upsertChatSession(session)

            val (utterance, modelJson) = readFixture(fixtureName)
            val res = validator.validate(modelJson, utterance, setOf("m1"))
            assertTrue("Expected Valid for $fixtureName, got $res", res is RoleplayValidationResult.Valid)
            val validEval = (res as RoleplayValidationResult.Valid).payload.evaluation
            assertEquals("Fixture $fixtureName must coerce to GRAMMAR_ERROR", EvalStatus.GRAMMAR_ERROR, validEval.status)
            assertTrue(validEval.correctedText.isNotBlank())
            assertTrue(validEval.issues.isNotEmpty())
            assertTrue(validEval.issues.all { it.type == IssueType.GRAMMAR && it.whyZh.isNotBlank() })

            val fake = FakeLlmProvider().apply {
                scriptedStructuredResults.addLast(LlmResult.Ok(modelJson, modelJson, LlmUsage(50, 0, 40), "req-$idx"))
            }
            val turnResult = engine.submitUserTurn(
                session = session,
                persona = persona,
                userText = utterance,
                inputSource = InputSource.KEYBOARD,
                userEditedTranscript = false,
                provider = fake,
                modelId = "gemini-3.5-flash",
                apiKey = "test-key"
            )
            assertTrue(turnResult is RoleplaySubmitResult.Success)
            val cards = store.listMistakeCards()
            assertEquals("Fixture $fixtureName should admit 1 mistake card", 1, cards.size)
            assertEquals(validEval.correctedText, cards.first().correctedText)
        }

        // Natural greetings fixture
        val (natUtterance, natJson) = readFixture("correct-greetings-gemini-3.6-flash.json")
        val natRes = validator.validate(natJson, natUtterance, setOf("m1"))
        assertTrue(natRes is RoleplayValidationResult.Valid)
        assertEquals(EvalStatus.NATURAL, (natRes as RoleplayValidationResult.Valid).payload.evaluation.status)

        val store = InMemoryTransactionalCoachStore()
        val clock = fixedClock(2_000_000L)
        val engine = RoleplayEngine(store, LlmRequestExecutor(store, clock), validator, clock)
        val persona = bilboPersona()
        val session = ChatSession(uuid = "sess-nat", personaUuid = persona.uuid, title = persona.title)
        store.upsertPersona(persona)
        store.upsertChatSession(session)
        val fake = FakeLlmProvider().apply {
            scriptedStructuredResults.addLast(LlmResult.Ok(natJson, natJson, LlmUsage(50, 0, 40), "req-nat"))
        }
        val natSubmit = engine.submitUserTurn(session, persona, natUtterance, InputSource.KEYBOARD, false, fake, "gemini-3.6-flash", "k")
        assertTrue(natSubmit is RoleplaySubmitResult.Success)
        assertEquals(0, store.listMistakeCards().size)
    }

    @Test
    fun validator_normalizesOrClearsSpansCoercesUnknownIssueTypeAndClampsSeverity() {
        val validator = RoleplayTurnValidator()
        val raw = """
            {
              "roleplayReply": "Please have a seat.",
              "completedMissions": [],
              "evaluation": {
                "status": "UNNATURAL",
                "intendedMeaningZh": "我現在真的很開心",
                "correctedText": "I am really happy now.",
                "learningPointKey": "be_happy_now",
                "issues": [
                  {
                    "span": "i'm happy really",
                    "type": "STYLE_TWEAK",
                    "severity": 0,
                    "fix": "I am really happy",
                    "whyZh": "未知分類應歸 OTHER 且 severity 0 夾到 1。"
                  },
                  {
                    "span": "phrase not in learner sentence",
                    "type": "WORD_ORDER",
                    "severity": 5,
                    "fix": "really happy",
                    "whyZh": "對不上原話的 span 應清空但保留 issue，severity 5 夾到 3。"
                  }
                ],
                "alternatives": ["I'm so glad right now."],
                "modernEquivalentForCharacter": ""
              }
            }
        """.trimIndent()

        val result = validator.validate(raw, "I’m happy — really!", emptySet())
        assertTrue(result is RoleplayValidationResult.Valid)
        val issues = (result as RoleplayValidationResult.Valid).payload.evaluation.issues
        assertEquals(2, issues.size)
        assertEquals("i'm happy really", issues[0].span)
        assertEquals(IssueType.OTHER, issues[0].type)
        assertEquals(1, issues[0].severity)

        assertEquals("", issues[1].span)
        assertEquals(IssueType.WORD_ORDER, issues[1].type)
        assertEquals(3, issues[1].severity)
    }

    @Test
    fun roleplayEngine_autoRetriesEvalOncePreservesReplyPersistsReasonAndDeduplicatesManualRetryCards() = runBlocking {
        val validator = RoleplayTurnValidator()

        // Case A: First output PartialEvalFailed, second output valid -> keeps 1st roleplayReply and admits card
        run {
            val store = InMemoryTransactionalCoachStore()
            val clock = fixedClock(3_000_000L)
            val engine = RoleplayEngine(store, LlmRequestExecutor(store, clock), validator, clock)
            val persona = bilboPersona()
            val session = ChatSession(uuid = "sess-a", personaUuid = persona.uuid, title = persona.title)
            store.upsertPersona(persona)
            store.upsertChatSession(session)

            val brokenFirst = """
                {
                  "roleplayReply": "First reply that MUST stay!",
                  "completedMissions": [],
                  "evaluation": {
                    "status": "GRAMMAR_ERROR",
                    "intendedMeaningZh": "我想吃蛋糕",
                    "correctedText": "",
                    "learningPointKey": "want_to_eat",
                    "issues": [],
                    "alternatives": [],
                    "modernEquivalentForCharacter": ""
                  }
                }
            """.trimIndent()
            val validSecond = """
                {
                  "roleplayReply": "Second reply must be ignored",
                  "completedMissions": [{"missionId": "m1", "missionEvidenceSpan": "I want eat cake."}],
                  "evaluation": {
                    "status": "GRAMMAR_ERROR",
                    "intendedMeaningZh": "我想吃蛋糕",
                    "correctedText": "I want to eat some cake.",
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
                    "alternatives": ["I'd love some cake."],
                    "modernEquivalentForCharacter": ""
                  }
                }
            """.trimIndent()

            val fake = FakeLlmProvider().apply {
                scriptedStructuredResults.addLast(LlmResult.Ok(brokenFirst, brokenFirst, LlmUsage(30, 0, 20), "a1"))
                scriptedStructuredResults.addLast(LlmResult.Ok(validSecond, validSecond, LlmUsage(30, 0, 30), "a2"))
            }

            val res = engine.submitUserTurn(session, persona, "I want eat cake.", InputSource.KEYBOARD, false, fake, "gemini-3.5-flash", "k")
            assertTrue(res is RoleplaySubmitResult.Success)
            val ok = res as RoleplaySubmitResult.Success
            assertEquals("First reply that MUST stay!", ok.aiMessage.text)
            assertEquals(EvalStatus.GRAMMAR_ERROR, ok.userMessage.evalStatus)
            assertFalse(ok.userMessage.evalRetryAvailable)
            assertNull(ok.userMessage.evalFailReason)
            assertEquals(1, store.listMistakeCards().size)
            // Mission state was NOT altered on repair retry
            assertEquals(emptyList<String>(), store.getChatSession(session.uuid)?.completedMissionIds)
        }

        // Case B & C: Two failing attempts -> evalRetryAvailable = true & evalFailReason stored; manual retry x2 creates only 1 card
        run {
            val store = InMemoryTransactionalCoachStore()
            val clock = fixedClock(4_000_000L)
            val engine = RoleplayEngine(store, LlmRequestExecutor(store, clock), validator, clock)
            val persona = bilboPersona()
            val session = ChatSession(uuid = "sess-b", personaUuid = persona.uuid, title = persona.title)
            store.upsertPersona(persona)
            store.upsertChatSession(session)

            val broken1 = """
                {
                  "roleplayReply": "Ah, let me brew more tea.",
                  "completedMissions": [],
                  "evaluation": {
                    "status": "GRAMMAR_ERROR",
                    "intendedMeaningZh": "你準備了什麼",
                    "correctedText": "",
                    "learningPointKey": "",
                    "issues": [],
                    "alternatives": [],
                    "modernEquivalentForCharacter": ""
                  }
                }
            """.trimIndent()
            val broken2 = broken1.replace("Ah, let me brew more tea.", "Ignored reply 2")
            val validRetryA = """
                {
                  "roleplayReply": "OK",
                  "completedMissions": [],
                  "evaluation": {
                    "status": "GRAMMAR_ERROR",
                    "intendedMeaningZh": "你為我準備了什麼？",
                    "correctedText": "What have you prepared for me?",
                    "learningPointKey": "point_key_1",
                    "issues": [
                      {
                        "span": "What you have prepare",
                        "type": "WORD_ORDER",
                        "severity": 2,
                        "fix": "What have you prepared",
                        "whyZh": "疑問句助動詞 have 需置於主詞前，並用過去分詞 prepared。"
                      }
                    ],
                    "alternatives": ["What did you make for me?"],
                    "modernEquivalentForCharacter": ""
                  }
                }
            """.trimIndent()
            val validRetryB = validRetryA.replace("point_key_1", "point_key_2")

            val fake = FakeLlmProvider().apply {
                scriptedStructuredResults.addLast(LlmResult.Ok(broken1, broken1, LlmUsage(20, 0, 20), "b1"))
                scriptedStructuredResults.addLast(LlmResult.Ok(broken2, broken2, LlmUsage(20, 0, 20), "b2"))
                scriptedStructuredResults.addLast(LlmResult.Ok(validRetryA, validRetryA, LlmUsage(20, 0, 20), "b3"))
                scriptedStructuredResults.addLast(LlmResult.Ok(validRetryB, validRetryB, LlmUsage(20, 0, 20), "b4"))
            }

            val firstTurn = engine.submitUserTurn(
                session,
                persona,
                "What you have prepare for me?",
                InputSource.KEYBOARD,
                false,
                fake,
                "gemini-3.5-flash",
                "k"
            ) as RoleplaySubmitResult.Success

            assertEquals("Ah, let me brew more tea.", firstTurn.aiMessage.text)
            assertTrue(firstTurn.userMessage.evalRetryAvailable)
            assertNotNull(firstTurn.userMessage.evalFailReason)
            assertTrue(firstTurn.userMessage.evalFailReason!!.isNotBlank())
            assertEquals(0, store.listMistakeCards().size)

            // Retry twice manually with distinct point keys -> idempotency key ensures ONLY 1 card exists
            val retried1 = engine.retryMessageEvaluation(
                session, persona, firstTurn.userMessage, fake, "gemini-3.5-flash", "k"
            )
            assertFalse(retried1.evalRetryAvailable)
            assertNull(retried1.evalFailReason)
            assertEquals(EvalStatus.GRAMMAR_ERROR, retried1.evalStatus)
            assertEquals(1, store.listMistakeCards().size)

            engine.retryMessageEvaluation(
                session, persona, firstTurn.userMessage, fake, "gemini-3.5-flash", "k"
            )
            assertEquals(1, store.listMistakeCards().size)
        }
    }
}
