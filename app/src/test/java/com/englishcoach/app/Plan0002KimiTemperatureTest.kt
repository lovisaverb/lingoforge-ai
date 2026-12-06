package com.englishcoach.app

import com.englishcoach.app.core.data.InMemoryTransactionalCoachStore
import com.englishcoach.app.core.llm.*
import com.englishcoach.app.core.model.DataCategory
import com.englishcoach.app.core.model.ProviderId
import com.englishcoach.app.core.security.AuthorizedOriginGuard
import com.englishcoach.app.core.security.OriginSpec
import com.englishcoach.app.core.security.ProviderConsentChecker
import com.englishcoach.app.core.security.SecureHttpClientFactory
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.Assert.*
import org.junit.Test

class Plan0002KimiTemperatureTest {

    private val allowAllConsent = object : ProviderConsentChecker {
        override fun isAuthorized(provider: ProviderId, category: DataCategory) = true
    }

    @Test
    fun kimiRequest_omitsTemperatureField() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            val okJson = """{"choices":[{"message":{"content":"{\"ok\":true,\"message\":\"ready\"}"},"finish_reason":"stop"}],"usage":{"prompt_tokens":10,"completion_tokens":5}}"""
            server.enqueue(MockResponse(code = 200, body = okJson))

            val base = server.url("/")
            val guard = AuthorizedOriginGuard.forTest(
                testOriginOverrides = mapOf(ProviderId.KIMI to listOf(OriginSpec(base.scheme, base.host, base.port)))
            )
            val provider = OpenAiCompatProvider(
                providerId = ProviderId.KIMI,
                baseUrlProvider = { base.toString().trimEnd('/') },
                httpClientFactory = { t -> SecureHttpClientFactory.buildClient(t, t) },
                originGuard = guard,
                consentChecker = allowAllConsent
            )
            val req = LlmRequest(
                providerId = ProviderId.KIMI,
                modelId = "kimi-k3",
                systemPolicy = "policy",
                userPayload = "ping",
                schemaKind = SchemaKind.PROBE_HELLO,
                logicalOperationKey = "kimi-temp-check",
                operationType = "CONNECTION_PROBE"
            )
            val res = provider.generateRawStructured(req, "sk-kimi-test")
            assertTrue(res is LlmResult.Ok)

            val recorded = server.takeRequest()
            val bodyJson = Json.parseToJsonElement(recorded.body!!.utf8()).jsonObject
            assertFalse("KIMI request must NOT send temperature", bodyJson.containsKey("temperature"))
            assertEquals("kimi-k3", bodyJson["model"]?.toString()?.trim('"'))
        } finally {
            server.close()
        }
    }

    @Test
    fun customOpenAiCompat_http400Temperature_retriesOnceWithoutTemperatureAndSucceeds() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(
                MockResponse(
                    code = 400,
                    body = """{"error":{"message":"invalid temperature: only 1 is allowed for this model","type":"invalid_request_error"}}"""
                )
            )
            server.enqueue(
                MockResponse(
                    code = 200,
                    body = """{"choices":[{"message":{"content":"{\"ok\":true,\"message\":\"ready\"}"},"finish_reason":"stop"}],"usage":{"prompt_tokens":11,"completion_tokens":6}}"""
                )
            )

            val base = server.url("/")
            val guard = AuthorizedOriginGuard(
                customOriginProvider = { OriginSpec(base.scheme, base.host, base.port) },
                allowCustomCleartextProvider = { true }
            )
            val provider = OpenAiCompatProvider(
                providerId = ProviderId.CUSTOM_OPENAI_COMPAT,
                baseUrlProvider = { base.toString().trimEnd('/') },
                httpClientFactory = { t -> SecureHttpClientFactory.buildClient(t, t) },
                originGuard = guard,
                consentChecker = allowAllConsent
            )
            val req = LlmRequest(
                providerId = ProviderId.CUSTOM_OPENAI_COMPAT,
                modelId = "strict-temp-model",
                systemPolicy = "policy",
                userPayload = "ping",
                schemaKind = SchemaKind.PROBE_HELLO,
                logicalOperationKey = "custom-retry-temp",
                operationType = "CONNECTION_PROBE"
            )

            val res = provider.generateRawStructured(req, "sk-custom-test")
            assertTrue(res is LlmResult.Ok)
            assertEquals(2, server.requestCount)

            val firstBody = Json.parseToJsonElement(server.takeRequest().body!!.utf8()).jsonObject
            val secondBody = Json.parseToJsonElement(server.takeRequest().body!!.utf8()).jsonObject
            assertTrue("First attempt must send temperature", firstBody.containsKey("temperature"))
            assertFalse("Retry must omit temperature", secondBody.containsKey("temperature"))
        } finally {
            server.close()
        }
    }

    @Test
    fun filterPracticeModels_kimiExcludesCodeAndProAndRanksK3BeforeK26() {
        val raw = listOf(
            "kimi-k2.6",
            "kimi-k2.7-code",
            "kimi-k2.7-code-highspeed",
            "kimi-k3",
            "kimi-k3.1-pro",
            "kimi-k3.1-pro-highspeed"
        )
        val filtered = filterPracticeModels(ProviderId.KIMI, raw)
        assertEquals(listOf("kimi-k3", "kimi-k2.6"), filtered)
    }

    @Test
    fun proberAllHttp400_reportsParameterRejectionRatherThanCannotConnect() = runTest {
        val store = InMemoryTransactionalCoachStore()
        val fake = FakeLlmProvider(ProviderId.KIMI).apply {
            modelsResult = Result.success(listOf("kimi-k3", "kimi-k2.6"))
            perModelStructuredResults["kimi-k3"] = LlmResult.NetworkError("HTTP 400: invalid temperature", "r1")
            perModelStructuredResults["kimi-k2.6"] = LlmResult.NetworkError("HTTP 400: invalid temperature", "r2")
        }

        val outcome = PracticeModelProber(LlmRequestExecutor(store, FakeClock())).probeAvailableModels(
            provider = fake,
            apiKey = "sk-kimi",
            currentActiveProvider = ProviderId.KIMI,
            currentActiveModel = "",
            currentExamAudioModel = ""
        )

        assertTrue(outcome.availableModels.isEmpty())
        assertEquals("❌ 模型拒絕了請求參數（HTTP 400），請回報給開發者", outcome.statusMessageZh)
        assertFalse(outcome.statusMessageZh.contains("連不上伺服器"))
    }
}
