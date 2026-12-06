package com.englishcoach.app

import com.englishcoach.app.core.data.InMemoryTransactionalCoachStore
import com.englishcoach.app.core.domain.RoleplayEngine
import com.englishcoach.app.core.domain.RoleplaySubmitResult
import com.englishcoach.app.core.domain.RoleplayTurnValidator
import com.englishcoach.app.core.llm.LlmRequest
import com.englishcoach.app.core.llm.LlmRequestExecutor
import com.englishcoach.app.core.llm.LlmResult
import com.englishcoach.app.core.llm.OpenAiCompatProvider
import com.englishcoach.app.core.llm.ProviderCapabilityMatrix
import com.englishcoach.app.core.llm.SchemaKind
import com.englishcoach.app.core.llm.buildJsonSchemaObject
import com.englishcoach.app.core.model.ChatSession
import com.englishcoach.app.core.model.DataCategory
import com.englishcoach.app.core.model.InputSource
import com.englishcoach.app.core.model.MissionDef
import com.englishcoach.app.core.model.PersonaCard
import com.englishcoach.app.core.model.ProviderId
import com.englishcoach.app.core.security.AuthorizedOriginGuard
import com.englishcoach.app.core.security.OriginSpec
import com.englishcoach.app.core.security.ProviderConsentChecker
import com.englishcoach.app.core.security.SecureHttpClientFactory
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Plan0014GrokStrictSchemaTest {

    private val allowAllConsent = object : ProviderConsentChecker {
        override fun isAuthorized(provider: ProviderId, category: DataCategory): Boolean = true
    }

    private fun okChoiceBody(contentJson: String): String {
        val escaped = Json.encodeToString(kotlinx.serialization.json.JsonPrimitive(contentJson))
        return """{"choices":[{"message":{"content":$escaped},"finish_reason":"stop"}],"usage":{"prompt_tokens":30,"completion_tokens":20}}"""
    }

    @Test
    fun buildCompatRequestBody_usesStrictSchemaForXaiRoleplayAndProbe_andJsonObjectForOtherKindsAndDeepSeek() = runTest {
        assertTrue(ProviderCapabilityMatrix.forProvider(ProviderId.XAI).openAiStrictSchema)
        assertFalse(ProviderCapabilityMatrix.forProvider(ProviderId.DEEPSEEK).openAiStrictSchema)

        val server = MockWebServer()
        server.start()
        try {
            repeat(4) {
                server.enqueue(MockResponse(code = 200, body = okChoiceBody("""{"ok":true}""")))
            }
            val base = server.url("/")
            val origin = listOf(OriginSpec(base.scheme, base.host, base.port))
            val guard = AuthorizedOriginGuard.forTest(
                testOriginOverrides = mapOf(
                    ProviderId.XAI to origin,
                    ProviderId.DEEPSEEK to origin
                )
            )
            val baseUrl = base.toString().trimEnd('/')
            val xaiProvider = OpenAiCompatProvider(
                providerId = ProviderId.XAI,
                baseUrlProvider = { baseUrl },
                httpClientFactory = { t -> SecureHttpClientFactory.buildClient(t, t) },
                originGuard = guard,
                consentChecker = allowAllConsent
            )
            val deepSeekProvider = OpenAiCompatProvider(
                providerId = ProviderId.DEEPSEEK,
                baseUrlProvider = { baseUrl },
                httpClientFactory = { t -> SecureHttpClientFactory.buildClient(t, t) },
                originGuard = guard,
                consentChecker = allowAllConsent
            )

            // 1. XAI + ROLEPLAY_TURN -> strict json_schema with exact schema + temperature
            val r1 = xaiProvider.generateRawStructured(
                LlmRequest(
                    providerId = ProviderId.XAI,
                    modelId = "grok-4.20-0309-non-reasoning",
                    systemPolicy = "policy",
                    userPayload = "turn",
                    schemaKind = SchemaKind.ROLEPLAY_TURN,
                    logicalOperationKey = "xai-turn",
                    operationType = "ROLEPLAY_TURN"
                ),
                apiKey = "xai-test"
            )
            assertTrue(r1 is LlmResult.Ok)
            val body1 = Json.parseToJsonElement(server.takeRequest().body!!.utf8()).jsonObject
            val rf1 = body1["response_format"]!!.jsonObject
            assertEquals("json_schema", rf1["type"]?.jsonPrimitive?.content)
            val js1 = rf1["json_schema"]!!.jsonObject
            assertEquals(true, js1["strict"]?.jsonPrimitive?.booleanOrNull)
            assertEquals("roleplay_turn", js1["name"]?.jsonPrimitive?.content)
            assertEquals(buildJsonSchemaObject(SchemaKind.ROLEPLAY_TURN), js1["schema"])
            assertEquals("0.4", body1["temperature"]?.jsonPrimitive?.content)

            // 2. XAI + PROBE_HELLO -> strict json_schema
            val r2 = xaiProvider.generateRawStructured(
                LlmRequest(
                    providerId = ProviderId.XAI,
                    modelId = "grok-4.20-0309-non-reasoning",
                    systemPolicy = "policy",
                    userPayload = "ping",
                    schemaKind = SchemaKind.PROBE_HELLO,
                    logicalOperationKey = "xai-probe",
                    operationType = "CONNECTION_PROBE"
                ),
                apiKey = "xai-test"
            )
            assertTrue(r2 is LlmResult.Ok)
            val body2 = Json.parseToJsonElement(server.takeRequest().body!!.utf8()).jsonObject
            val rf2 = body2["response_format"]!!.jsonObject
            assertEquals("json_schema", rf2["type"]?.jsonPrimitive?.content)
            val js2 = rf2["json_schema"]!!.jsonObject
            assertEquals(true, js2["strict"]?.jsonPrimitive?.booleanOrNull)
            assertEquals("probe_hello", js2["name"]?.jsonPrimitive?.content)
            assertEquals(buildJsonSchemaObject(SchemaKind.PROBE_HELLO), js2["schema"])

            // 3. XAI + SPEAKING_HELP -> stays json_object
            val r3 = xaiProvider.generateRawStructured(
                LlmRequest(
                    providerId = ProviderId.XAI,
                    modelId = "grok-4.20-0309-non-reasoning",
                    systemPolicy = "policy",
                    userPayload = "help",
                    schemaKind = SchemaKind.SPEAKING_HELP,
                    logicalOperationKey = "xai-help",
                    operationType = "SPEAKING_HELP"
                ),
                apiKey = "xai-test"
            )
            assertTrue(r3 is LlmResult.Ok)
            val body3 = Json.parseToJsonElement(server.takeRequest().body!!.utf8()).jsonObject
            val rf3 = body3["response_format"]!!.jsonObject
            assertEquals("json_object", rf3["type"]?.jsonPrimitive?.content)
            assertNull(rf3["json_schema"])

            // 4. DEEPSEEK + ROLEPLAY_TURN -> stays json_object
            val r4 = deepSeekProvider.generateRawStructured(
                LlmRequest(
                    providerId = ProviderId.DEEPSEEK,
                    modelId = "deepseek-chat",
                    systemPolicy = "policy",
                    userPayload = "turn",
                    schemaKind = SchemaKind.ROLEPLAY_TURN,
                    logicalOperationKey = "ds-turn",
                    operationType = "ROLEPLAY_TURN"
                ),
                apiKey = "sk-test"
            )
            assertTrue(r4 is LlmResult.Ok)
            val body4 = Json.parseToJsonElement(server.takeRequest().body!!.utf8()).jsonObject
            val rf4 = body4["response_format"]!!.jsonObject
            assertEquals("json_object", rf4["type"]?.jsonPrimitive?.content)
            assertNull(rf4["json_schema"])
        } finally {
            server.close()
        }
    }

    @Test
    fun xaiRoleplayTurn_withStrictSchemaResponse_parsesEvaluationAndCompletesMission() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            val userText = "He go to the lab yesterday and bring the equipment."
            val turnPayloadJson = """
                {
                  "roleplayReply": "Yeah, I brought all the glassware right here in the van.",
                  "completedMissions": [
                    {
                      "missionId": "m1",
                      "missionEvidenceSpan": "bring the equipment"
                    }
                  ],
                  "evaluation": {
                    "status": "GRAMMAR_ERROR",
                    "intendedMeaningZh": "他昨天去了實驗室並帶了器材。",
                    "correctedText": "He went to the lab yesterday and brought the equipment.",
                    "learningPointKey": "past_tense_irregular_go",
                    "issues": [
                      {
                        "span": "go",
                        "type": "TENSE",
                        "severity": 2,
                        "fix": "went",
                        "whyZh": "yesterday 表示過去時間，動詞 go 需改用過去式 went。"
                      }
                    ],
                    "alternatives": ["He went to the lab yesterday with the equipment."],
                    "modernEquivalentForCharacter": ""
                  }
                }
            """.trimIndent()
            server.enqueue(MockResponse(code = 200, body = okChoiceBody(turnPayloadJson)))

            val base = server.url("/")
            val guard = AuthorizedOriginGuard.forTest(
                testOriginOverrides = mapOf(ProviderId.XAI to listOf(OriginSpec(base.scheme, base.host, base.port)))
            )
            val provider = OpenAiCompatProvider(
                providerId = ProviderId.XAI,
                baseUrlProvider = { base.toString().trimEnd('/') },
                httpClientFactory = { t -> SecureHttpClientFactory.buildClient(t, t) },
                originGuard = guard,
                consentChecker = allowAllConsent
            )

            val store = InMemoryTransactionalCoachStore()
            val clock = FakeClock(epoch = 3_000_000L)
            val persona = PersonaCard(
                uuid = "persona-0014",
                title = "Lab Partner",
                universeOrScene = "Albuquerque RV Lab",
                userRole = "Partner",
                aiRole = "Jesse",
                loreContext = "Preparing chemistry equipment.",
                aiPersonality = "Energetic",
                openingLine = "Yo, are we setting up today?",
                missions = listOf(
                    MissionDef("m1", "提到帶了器材來實驗室"),
                    MissionDef("m2", "確認接下來要進行的步驟")
                )
            )
            val session = ChatSession(
                uuid = "session-0014",
                personaUuid = persona.uuid,
                title = persona.title
            )
            store.upsertPersona(persona)
            store.upsertChatSession(session)

            val engine = RoleplayEngine(store, LlmRequestExecutor(store, clock), RoleplayTurnValidator(), clock)
            val result = engine.submitUserTurn(
                session = session,
                persona = persona,
                userText = userText,
                inputSource = InputSource.KEYBOARD,
                userEditedTranscript = false,
                provider = provider,
                modelId = "grok-4.20-0309-non-reasoning",
                apiKey = "xai-test"
            )

            assertTrue(result is RoleplaySubmitResult.Success)
            val success = result as RoleplaySubmitResult.Success
            assertNotNull(success.evaluation)
            assertEquals("went", success.evaluation?.issues?.firstOrNull()?.fix)
            assertTrue(success.evaluation?.issues?.firstOrNull()?.whyZh?.isNotBlank() == true)
            assertTrue("m1" in success.newlyCompletedMissionIds)
        } finally {
            server.close()
        }
    }
}
