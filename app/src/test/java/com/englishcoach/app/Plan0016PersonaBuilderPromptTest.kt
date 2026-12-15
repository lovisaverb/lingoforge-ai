package com.englishcoach.app

import com.englishcoach.app.core.data.InMemoryTransactionalCoachStore
import com.englishcoach.app.core.domain.RoleplayEngine
import com.englishcoach.app.core.domain.RoleplayTurnValidator
import com.englishcoach.app.core.llm.FakeLlmProvider
import com.englishcoach.app.core.llm.LlmProvider
import com.englishcoach.app.core.llm.LlmRequest
import com.englishcoach.app.core.llm.LlmRequestExecutor
import com.englishcoach.app.core.llm.LlmResult
import com.englishcoach.app.core.llm.LlmUsage
import com.englishcoach.app.core.llm.SchemaKind
import com.englishcoach.app.core.model.AiSpeechStyle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class Plan0016PersonaBuilderPromptTest {

    @Test
    fun generatePersonaCardWithAi_promptSpecifiesLearnerMissionsEnglishOnlyAndRoleDirection() = runTest {
        val store = InMemoryTransactionalCoachStore()
        val clock = FakeClock()
        val engine = RoleplayEngine(store, LlmRequestExecutor(store, clock), RoleplayTurnValidator(), clock)
        val captured = mutableListOf<LlmRequest>()
        val delegate = FakeLlmProvider().apply {
            scriptedStructuredResults.addLast(
                LlmResult.Ok(
                    """
                        {
                          "title": "幽暗密林地牢談判",
                          "universeOrScene": "精靈王宮殿大廳",
                          "loreContext": "索林與矮人同伴被精靈王囚禁。",
                          "aiPersonality": "威嚴冷峻且多疑",
                          "openingLine": "Why do you wander through my forest without leave, Thorin?",
                          "missions": [
                            {"id":"m1","descriptionZh":"向精靈王解釋誤入密林的苦衷"},
                            {"id":"m2","descriptionZh":"要求精靈王釋放被關押的同伴"},
                            {"id":"m3","descriptionZh":"提出互利條件說服對方放行"}
                          ],
                          "nativeAccentTag": "en-GB",
                          "voiceGender": "MALE",
                          "voiceAge": "ADULT"
                        }
                    """.trimIndent(),
                    "raw",
                    LlmUsage(20, 0, 30),
                    "p-0016"
                )
            )
        }
        val capturingProvider = object : LlmProvider {
            override val providerId = delegate.providerId
            override val capabilities = delegate.capabilities

            override suspend fun generateRawStructured(request: LlmRequest, apiKey: String): LlmResult<String> {
                captured += request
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

        val res = engine.generatePersonaCardWithAi(
            universeOrScene = "哈比人幽暗密林地牢",
            userRole = "索林",
            aiRole = "精靈王",
            extraHint = "",
            speechStyle = AiSpeechStyle.MODERN_LIGHT_FLAVOR,
            provider = capturingProvider,
            modelId = "grok-4.20-0309-non-reasoning",
            apiKey = "xai-test"
        )
        assertTrue(res is LlmResult.Ok)
        assertTrue(captured.size == 1)

        val req = captured.single()
        assertTrue(req.schemaKind == SchemaKind.PERSONA_BUILDER)
        assertTrue(req.systemPolicy.contains("Never swap them"))
        assertTrue(req.systemPolicy.contains("speaking goal for the LEARNER"))
        assertTrue(req.systemPolicy.contains("Never write a mission about what AiRole does"))
        assertTrue(req.systemPolicy.contains("Never ask the learner to speak Chinese"))
        val openingLineSpec = req.systemPolicy.lines().first { "\"openingLine\"" in it }
        assertTrue(openingLineSpec.contains("spoken BY AiRole TO LearnerRole"))
        assertTrue(openingLineSpec.contains(AiSpeechStyle.MODERN_LIGHT_FLAVOR.name))
        assertTrue(req.userPayload.contains("LearnerRole: 索林"))
        assertTrue(req.userPayload.contains("AiRole: 精靈王"))
    }
}
