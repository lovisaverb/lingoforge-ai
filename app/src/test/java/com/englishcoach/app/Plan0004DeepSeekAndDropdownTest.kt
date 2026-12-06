package com.englishcoach.app

import com.englishcoach.app.core.data.BackupManager
import com.englishcoach.app.core.data.InMemoryTransactionalCoachStore
import com.englishcoach.app.core.llm.*
import com.englishcoach.app.core.model.DataCategory
import com.englishcoach.app.core.model.ProviderId
import com.englishcoach.app.core.security.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class Plan0004DeepSeekAndDropdownTest {

    @get:Rule
    val tmpDir = TemporaryFolder()

    private val allowAllConsent = object : ProviderConsentChecker {
        override fun isAuthorized(provider: ProviderId, category: DataCategory) = true
    }

    @Test
    fun originGuard_allowsDeepSeekHttpsAndRejectsHttpOrForeignHost() {
        val guard = AuthorizedOriginGuard()
        val okUrl = guard.authorize(
            ProviderId.DEEPSEEK,
            DataCategory.CHAT_TEXT,
            "https://api.deepseek.com/v1/chat/completions",
            allowAllConsent
        )
        assertEquals("https", okUrl.scheme)
        assertEquals("api.deepseek.com", okUrl.host)

        assertThrows(OriginAuthorizationException::class.java) {
            guard.authorize(ProviderId.DEEPSEEK, DataCategory.CHAT_TEXT, "http://api.deepseek.com/v1/chat/completions", allowAllConsent)
        }
        assertThrows(OriginAuthorizationException::class.java) {
            guard.authorize(ProviderId.DEEPSEEK, DataCategory.CHAT_TEXT, "https://evil.example.com/v1/chat/completions", allowAllConsent)
        }
    }

    @Test
    fun filterPracticeModels_deepSeekKeepsFlashAndExcludesPro() {
        assertEquals(
            listOf("deepseek-flash"),
            filterPracticeModels(ProviderId.DEEPSEEK, listOf("deepseek-flash", "deepseek-v4-pro"))
        )
    }

    @Test
    fun deepSeekOpenAiCompatProvider_sendsExpectedEndpointHeaderAndTemperatureAndUnknownCost() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(
                MockResponse(
                    code = 200,
                    body = """{"choices":[{"message":{"content":"{\"ok\":true,\"message\":\"ready\"}"},"finish_reason":"stop"}],"usage":{"prompt_tokens":15,"completion_tokens":7}}"""
                )
            )
            val base = server.url("/")
            val guard = AuthorizedOriginGuard.forTest(
                testOriginOverrides = mapOf(ProviderId.DEEPSEEK to listOf(OriginSpec(base.scheme, base.host, base.port)))
            )
            val provider = OpenAiCompatProvider(
                providerId = ProviderId.DEEPSEEK,
                baseUrlProvider = { base.toString().trimEnd('/') },
                httpClientFactory = { t -> SecureHttpClientFactory.buildClient(t, t) },
                originGuard = guard,
                consentChecker = allowAllConsent
            )

            val res = provider.generateRawStructured(
                LlmRequest(
                    providerId = ProviderId.DEEPSEEK,
                    modelId = "deepseek-flash",
                    systemPolicy = "policy",
                    userPayload = "ping",
                    schemaKind = SchemaKind.PROBE_HELLO,
                    logicalOperationKey = "ds-probe",
                    operationType = "CONNECTION_PROBE"
                ),
                apiKey = "sk-deepseek-single"
            )
            assertTrue(res is LlmResult.Ok)

            val recorded = server.takeRequest()
            assertEquals("/v1/chat/completions", recorded.target)
            assertEquals("Bearer sk-deepseek-single", recorded.headers["Authorization"])
            val bodyJson = Json.parseToJsonElement(recorded.body!!.utf8()).jsonObject
            assertEquals("deepseek-flash", bodyJson["model"]?.jsonPrimitive?.content)
            assertEquals("0.4", bodyJson["temperature"]?.jsonPrimitive?.content)

            // Pricing should remain unknown (null, true) rather than guessed
            val (cost, unknown) = PricingEstimator.estimateUsd(ProviderId.DEEPSEEK, "deepseek-flash", LlmUsage(15, 0, 7))
            assertNull(cost)
            assertTrue(unknown)
        } finally {
            server.close()
        }
    }

    @Test
    fun validateSingleApiKeyInput_rejectsConcatenatedSkKeysAndTrimsWhitespace() {
        val concatenated = "  sk-aaaaaaaaaaaaaaaaaaaaaaaaaaaaf4ffsk-bbbbbbbbbbbbbbbbbbbbbbbbbbbb5571 \n"
        val rejected = validateSingleApiKeyInput(concatenated)
        assertTrue(rejected.isFailure)
        assertTrue(rejected.exceptionOrNull()!!.message!!.contains("看起來貼了兩把金鑰"))

        val single = validateSingleApiKeyInput("  \nsk-validkey12345\t\n ")
        assertTrue(single.isSuccess)
        assertEquals("sk-validkey12345", single.getOrThrow())
    }

    @Test
    fun legacyBackupWithoutDeepSeek_importsCleanly() = runTest {
        val store = InMemoryTransactionalCoachStore()
        val clock = FakeClock()
        val mgr = BackupManager(store, tmpDir.newFolder("nb"), FakeJobScheduler(), clock)
        val legacyJson = """
            {
              "schemaVersion": 1,
              "includesAudioFiles": false,
              "exportedAtEpochMs": 1700000000000,
              "personas": [
                {
                  "uuid": "p1",
                  "title": "Coffee Shop",
                  "universeOrScene": "Seattle",
                  "userRole": "Customer",
                  "aiRole": "Alex",
                  "loreContext": "Cafe",
                  "aiPersonality": "Friendly",
                  "openingLine": "Hi!",
                  "missions": [{"id": "m1", "descriptionZh": "Order coffee"}],
                  "speechStyle": "PURE_MODERN",
                  "ttsProvider": "ANDROID_NATIVE",
                  "cloudVoiceId": "",
                  "nativeAccentTag": "en-US",
                  "isBuiltIn": false,
                  "updatedAtEpochMs": 1700000000000
                }
              ],
              "chatSessions": [],
              "chatMessages": [],
              "examSessions": [],
              "examTurns": [],
              "mistakeCards": [],
              "mistakeReviewEvents": []
            }
        """.trimIndent()

        val (preview, payload) = mgr.parseAndValidate(legacyJson)
        assertEquals(1, preview.personaCount)
        mgr.importValidated(payload, com.englishcoach.app.core.data.BackupRestoreMode.REPLACE)
        assertEquals("Coffee Shop", store.getPersona("p1")?.title)
    }
}
