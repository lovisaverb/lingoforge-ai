package com.englishcoach.app

import com.englishcoach.app.core.data.BackupManager
import com.englishcoach.app.core.data.BackupRestoreMode
import com.englishcoach.app.core.data.InMemoryTransactionalCoachStore
import com.englishcoach.app.core.llm.CHAT_LLM_PROVIDERS
import com.englishcoach.app.core.llm.LlmRequest
import com.englishcoach.app.core.llm.LlmResult
import com.englishcoach.app.core.llm.LlmUsage
import com.englishcoach.app.core.llm.OpenAiCompatProvider
import com.englishcoach.app.core.llm.PricingEstimator
import com.englishcoach.app.core.llm.ProviderCapabilityMatrix
import com.englishcoach.app.core.llm.SchemaKind
import com.englishcoach.app.core.llm.displayLabel
import com.englishcoach.app.core.llm.filterPracticeModels
import com.englishcoach.app.core.llm.validateSingleApiKeyInput
import com.englishcoach.app.core.model.DataCategory
import com.englishcoach.app.core.model.ProviderId
import com.englishcoach.app.core.security.AuthorizedOriginGuard
import com.englishcoach.app.core.security.CredentialSlotState
import com.englishcoach.app.core.security.CredentialVault
import com.englishcoach.app.core.security.InMemoryCredentialBackingStore
import com.englishcoach.app.core.security.JvmTestAesGcmCipherProvider
import com.englishcoach.app.core.security.KeystoreCryptoEngine
import com.englishcoach.app.core.security.OriginAuthorizationException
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class Plan0013GrokProviderTest {

    @get:Rule
    val tmpDir = TemporaryFolder()

    private val allowAllConsent = object : ProviderConsentChecker {
        override fun isAuthorized(provider: ProviderId, category: DataCategory): Boolean = true
    }

    @Test
    fun originGuard_allowsXaiHttpsAndRejectsHttpUsRegionAndForeignHost() {
        val guard = AuthorizedOriginGuard()
        val okUrl = guard.authorize(
            ProviderId.XAI,
            DataCategory.CHAT_TEXT,
            "https://api.x.ai/v1/chat/completions",
            allowAllConsent
        )
        assertEquals("https", okUrl.scheme)
        assertEquals("api.x.ai", okUrl.host)
        assertEquals(443, okUrl.port)

        assertThrowsOriginRejected {
            guard.authorize(ProviderId.XAI, DataCategory.CHAT_TEXT, "http://api.x.ai/v1/chat/completions", allowAllConsent)
        }
        assertThrowsOriginRejected {
            guard.authorize(ProviderId.XAI, DataCategory.CHAT_TEXT, "https://us.api.x.ai/v1/chat/completions", allowAllConsent)
        }
        assertThrowsOriginRejected {
            guard.authorize(ProviderId.XAI, DataCategory.CHAT_TEXT, "https://evil.example.com/v1/chat/completions", allowAllConsent)
        }
    }

    private inline fun assertThrowsOriginRejected(block: () -> Unit) {
        var threw = false
        try {
            block()
        } catch (_: OriginAuthorizationException) {
            threw = true
        }
        assertTrue("Expected OriginAuthorizationException", threw)
    }

    @Test
    fun filterPracticeModels_filtersAndSortsGrokModelsAndExposesDisplayLabel() {
        assertTrue(ProviderId.XAI in CHAT_LLM_PROVIDERS)
        assertEquals("Grok", ProviderId.XAI.displayLabel())

        val raw = listOf(
            "grok-4.7",
            "grok-4-1-fast-reasoning",
            "grok-4-1-fast-non-reasoning",
            "grok-code-fast-1",
            "grok-build-0.1",
            "grok-2-image-1212",
            "grok-imagine-video"
        )
        assertEquals(
            listOf("grok-4-1-fast-non-reasoning", "grok-4-1-fast-reasoning", "grok-4.7"),
            filterPracticeModels(ProviderId.XAI, raw)
        )

        // Integer version without dot (e.g. grok-4 vs grok-3) sorts newest first
        assertEquals(
            listOf("grok-4", "grok-3"),
            filterPracticeModels(ProviderId.XAI, listOf("grok-3", "grok-4"))
        )
    }

    @Test
    fun xaiProvider_sendsChatCompletionsListsModelsAndReturnsUnknownPricingAndCapabilities() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(
                MockResponse(
                    code = 200,
                    body = """{"choices":[{"message":{"content":"{\"ok\":true,\"message\":\"ready\"}"},"finish_reason":"stop"}],"usage":{"prompt_tokens":20,"completion_tokens":10}}"""
                )
            )
            server.enqueue(
                MockResponse(
                    code = 200,
                    body = """{"data":[{"id":"grok-4-1-fast-reasoning"},{"id":"grok-4-1-fast-non-reasoning"}]}"""
                )
            )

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

            val res = provider.generateRawStructured(
                LlmRequest(
                    providerId = ProviderId.XAI,
                    modelId = "grok-4-1-fast-non-reasoning",
                    systemPolicy = "policy",
                    userPayload = "ping",
                    schemaKind = SchemaKind.PROBE_HELLO,
                    logicalOperationKey = "xai-probe",
                    operationType = "CONNECTION_PROBE"
                ),
                apiKey = "xai-test"
            )
            assertTrue(res is LlmResult.Ok)
            assertTrue((res as LlmResult.Ok).value.contains("\"ready\""))

            val req1 = server.takeRequest()
            assertEquals("/v1/chat/completions", req1.target)
            assertEquals("Bearer xai-test", req1.headers["Authorization"])
            val bodyJson = Json.parseToJsonElement(req1.body!!.utf8()).jsonObject
            assertEquals("grok-4-1-fast-non-reasoning", bodyJson["model"]?.jsonPrimitive?.content)
            val rf = bodyJson["response_format"]?.jsonObject
            assertEquals("json_schema", rf?.get("type")?.jsonPrimitive?.content)
            assertEquals(true, rf?.get("json_schema")?.jsonObject?.get("strict")?.jsonPrimitive?.booleanOrNull)
            assertEquals("0.4", bodyJson["temperature"]?.jsonPrimitive?.content)

            val modelsRes = provider.listModels("xai-test")
            assertTrue(modelsRes.isSuccess)
            assertEquals(listOf("grok-4-1-fast-non-reasoning", "grok-4-1-fast-reasoning"), modelsRes.getOrThrow())
            val req2 = server.takeRequest()
            assertEquals("GET", req2.method)
            assertEquals("/v1/models", req2.target)
            assertEquals("Bearer xai-test", req2.headers["Authorization"])

            val caps = ProviderCapabilityMatrix.forProvider(ProviderId.XAI)
            assertTrue(caps.jsonObjectWithRepair)
            assertTrue(caps.audioTranscriptionMimeTypes.isEmpty())
            val trRes = provider.transcribeAudio(File("dummy.m4a"), "audio/mp4", "", "xai-test", "tr-xai")
            assertTrue(trRes is LlmResult.AuthError)

            val (cost, unknown) = PricingEstimator.estimateUsd(
                ProviderId.XAI,
                "grok-4-1-fast-non-reasoning",
                LlmUsage(20, 0, 10)
            )
            assertNull(cost)
            assertTrue(unknown)
        } finally {
            server.close()
        }
    }

    @Test
    fun validateSingleApiKeyInput_rejectsTwoXaiKeysAndAcceptsSingleKey() {
        val doubled = validateSingleApiKeyInput("xai-aaaaaaaaaaaaaaaaaaaaxai-bbbbbbbbbbbbbbbbbbbb")
        assertTrue(doubled.isFailure)
        assertEquals("看起來貼了兩把金鑰，請只貼一把", doubled.exceptionOrNull()?.message)

        val spaceSeparated = validateSingleApiKeyInput("  xai-aaaaaaaaaaaaaaaaaaaa  xai-bbbbbbbbbbbbbbbbbbbb ")
        assertTrue(spaceSeparated.isFailure)

        val single = validateSingleApiKeyInput("  \nxai-aaaaaaaaaaaaaaaaaaaa\t\n ")
        assertTrue(single.isSuccess)
        assertEquals("xai-aaaaaaaaaaaaaaaaaaaa", single.getOrThrow())
    }

    @Test
    fun legacyBackupAndVault_remainCompatibleWithXaiEnumEntry() = runTest {
        val store = InMemoryTransactionalCoachStore()
        val clock = FakeClock()
        val mgr = BackupManager(store, tmpDir.newFolder("nb-xai"), FakeJobScheduler(), clock)
        val legacyJson = """
            {
              "schemaVersion": 1,
              "includesAudioFiles": false,
              "exportedAtEpochMs": 1700000000000,
              "personas": [
                {
                  "uuid": "legacy-p1",
                  "title": "Seattle Cafe",
                  "universeOrScene": "Seattle",
                  "userRole": "Customer",
                  "aiRole": "Barista",
                  "loreContext": "Cafe",
                  "aiPersonality": "Friendly",
                  "openingLine": "Hi there!",
                  "missions": [{"id": "m1", "descriptionZh": "Order tea"}],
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
        mgr.importValidated(payload, BackupRestoreMode.REPLACE)
        assertEquals("Seattle Cafe", store.getPersona("legacy-p1")?.title)

        val vault = CredentialVault(KeystoreCryptoEngine(JvmTestAesGcmCipherProvider()), InMemoryCredentialBackingStore())
        vault.saveKey(ProviderId.DEEPSEEK, "sk-aaaaaaaaaaaaaaaaaaaa")
        assertTrue(vault.getSlotState(ProviderId.XAI) is CredentialSlotState.Empty)
        vault.saveKey(ProviderId.XAI, "xai-aaaaaaaaaaaaaaaaaaaa")
        assertEquals(CredentialSlotState.Valid("sk-aaaaaaaaaaaaaaaaaaaa"), vault.getSlotState(ProviderId.DEEPSEEK))
        assertEquals(CredentialSlotState.Valid("xai-aaaaaaaaaaaaaaaaaaaa"), vault.getSlotState(ProviderId.XAI))
        assertFalse(vault.getSlotState(ProviderId.GEMINI) is CredentialSlotState.Valid)
    }
}
