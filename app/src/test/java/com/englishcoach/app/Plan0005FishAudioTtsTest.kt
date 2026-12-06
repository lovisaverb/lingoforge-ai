package com.englishcoach.app

import com.englishcoach.app.core.audio.*
import com.englishcoach.app.core.model.TtsProvider
import com.englishcoach.app.core.security.SecureHttpClientFactory
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test

class Plan0005FishAudioTtsTest {

    @Test
    fun fishAudioRequest_sendsFreeModelHeaderAndConditionalReferenceId() {
        val server = MockWebServer()
        server.start()
        try {
            val mp3Bytes = ByteArray(16) { it.toByte() }
            server.enqueue(
                MockResponse.Builder()
                    .code(200)
                    .addHeader("Content-Type", "audio/mpeg")
                    .body(Buffer().write(mp3Bytes))
                    .build()
            )
            server.enqueue(
                MockResponse.Builder()
                    .code(200)
                    .addHeader("Content-Type", "audio/mpeg")
                    .body(Buffer().write(mp3Bytes))
                    .build()
            )

            val client = SecureHttpClientFactory.buildClient(10L, 10L)
            val url = server.url("/v1/tts")

            // 1. Blank voiceId -> NO reference_id in JSON body, header model = s2.1-pro-free
            val bytes1 = executeCloudTtsHttpRequest(
                httpClient = client,
                provider = TtsProvider.FISH_AUDIO,
                authorizedUrl = url,
                apiKey = "fish-key-1",
                voiceId = "",
                text = "Good morning!"
            )
            assertArrayEquals(mp3Bytes, bytes1)
            val req1 = server.takeRequest()
            assertEquals(FISH_TTS_MODEL, req1.headers["model"])
            assertEquals("s2.1-pro-free", req1.headers["model"])
            assertEquals("Bearer fish-key-1", req1.headers["Authorization"])
            val body1 = Json.parseToJsonElement(req1.body!!.utf8()).jsonObject
            assertFalse("Blank voiceId must omit reference_id", body1.containsKey("reference_id"))
            assertEquals("Good morning!", body1["text"]?.jsonPrimitive?.content)

            // 2. Non-blank voiceId -> includes reference_id
            executeCloudTtsHttpRequest(
                httpClient = client,
                provider = TtsProvider.FISH_AUDIO,
                authorizedUrl = url,
                apiKey = "fish-key-1",
                voiceId = "voice-abc",
                text = "Tea is ready."
            )
            val req2 = server.takeRequest()
            assertEquals("s2.1-pro-free", req2.headers["model"])
            val body2 = Json.parseToJsonElement(req2.body!!.utf8()).jsonObject
            assertEquals("voice-abc", body2["reference_id"]?.jsonPrimitive?.content)
        } finally {
            server.close()
        }
    }

    @Test
    fun formatCloudTtsFallbackNotice_mapsHttpCodesClearlyAndDeduplicatesPerSession() {
        val (k402, msgFish402) = formatCloudTtsFallbackNotice(
            TtsProvider.FISH_AUDIO,
            CloudTtsHttpException(TtsProvider.FISH_AUDIO, 402)
        )
        assertTrue(msgFish402.contains("Fish Audio API 點數不足，已改用手機內建語音"))
        assertTrue(msgFish402.contains("fish.audio"))

        val (_, msgEl402) = formatCloudTtsFallbackNotice(
            TtsProvider.ELEVENLABS,
            CloudTtsHttpException(TtsProvider.ELEVENLABS, 402)
        )
        assertEquals("ElevenLabs API 點數不足，已改用手機內建語音", msgEl402)

        val (k401, msgEl401) = formatCloudTtsFallbackNotice(
            TtsProvider.ELEVENLABS,
            CloudTtsHttpException(TtsProvider.ELEVENLABS, 401)
        )
        assertEquals("ElevenLabs 金鑰無效或權限不足，已改用手機內建語音", msgEl401)

        val (_, msgFish404) = formatCloudTtsFallbackNotice(
            TtsProvider.FISH_AUDIO,
            CloudTtsHttpException(TtsProvider.FISH_AUDIO, 404)
        )
        assertEquals("Fish Audio 找不到這個聲音 ID，已改用手機內建語音", msgFish404)

        val (_, msg503) = formatCloudTtsFallbackNotice(
            TtsProvider.FISH_AUDIO,
            CloudTtsHttpException(TtsProvider.FISH_AUDIO, 503)
        )
        assertEquals("Fish Audio 語音暫時無法使用 (HTTP 503)，已改用手機內建語音", msg503)

        val dedup = CloudFallbackDeduplicator()
        assertTrue(dedup.shouldNotify(TtsProvider.FISH_AUDIO, k402))
        assertFalse(dedup.shouldNotify(TtsProvider.FISH_AUDIO, k402))
        assertTrue(dedup.shouldNotify(TtsProvider.ELEVENLABS, k401))
    }
}
