package com.englishcoach.app.core.llm

import com.englishcoach.app.core.data.CoachStore
import com.englishcoach.app.core.model.*
import com.englishcoach.app.core.security.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.io.InterruptedIOException
import java.util.Base64

internal fun buildJsonSchemaObject(kind: SchemaKind): JsonObject = when (kind) {
    SchemaKind.ROLEPLAY_TURN -> buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            putJsonObject("roleplayReply") { put("type", "string") }
            putJsonObject("completedMissions") {
                put("type", "array")
                putJsonObject("items") {
                    put("type", "object")
                    putJsonObject("properties") {
                        putJsonObject("missionId") { put("type", "string") }
                        putJsonObject("missionEvidenceSpan") { put("type", "string") }
                    }
                    putJsonArray("required") { add("missionId"); add("missionEvidenceSpan") }
                    put("additionalProperties", false)
                }
            }
            putJsonObject("evaluation") {
                put("type", "object")
                putJsonObject("properties") {
                    putJsonObject("status") {
                        put("type", "string")
                        putJsonArray("enum") {
                            add("NATURAL")
                            add("UNNATURAL")
                            add("GRAMMAR_ERROR")
                            add("IN_CHARACTER_OK")
                            add("TOO_SHORT")
                            add("NOT_ENGLISH")
                            add("MIXED")
                            add("ASR_SUSPECT")
                        }
                    }
                    putJsonObject("intendedMeaningZh") { put("type", "string") }
                    putJsonObject("correctedText") { put("type", "string") }
                    putJsonObject("learningPointKey") { put("type", "string") }
                    putJsonObject("issues") {
                        put("type", "array")
                        putJsonObject("items") {
                            put("type", "object")
                            putJsonObject("properties") {
                                putJsonObject("span") { put("type", "string") }
                                putJsonObject("type") {
                                    put("type", "string")
                                    putJsonArray("enum") {
                                        add("GRAMMAR")
                                        add("WORD_ORDER")
                                        add("COLLOCATION")
                                        add("TENSE")
                                        add("PREPOSITION")
                                        add("ARTICLE")
                                        add("WORD_CHOICE")
                                        add("PLURALITY")
                                        add("INCOMPLETE_SENTENCE")
                                        add("REGISTER")
                                        add("OTHER")
                                    }
                                }
                                putJsonObject("severity") {
                                    put("type", "integer")
                                    put("minimum", 1)
                                    put("maximum", 3)
                                }
                                putJsonObject("fix") { put("type", "string") }
                                putJsonObject("whyZh") { put("type", "string") }
                            }
                            putJsonArray("required") {
                                add("span"); add("type"); add("severity"); add("fix"); add("whyZh")
                            }
                            put("additionalProperties", false)
                        }
                    }
                    putJsonObject("alternatives") {
                        put("type", "array")
                        putJsonObject("items") { put("type", "string") }
                    }
                    putJsonObject("modernEquivalentForCharacter") { put("type", "string") }
                }
                putJsonArray("required") {
                    add("status"); add("intendedMeaningZh"); add("correctedText")
                    add("learningPointKey"); add("issues"); add("alternatives")
                    add("modernEquivalentForCharacter")
                }
                put("additionalProperties", false)
            }
        }
        putJsonArray("required") { add("roleplayReply"); add("completedMissions"); add("evaluation") }
        put("additionalProperties", false)
    }

    SchemaKind.PROBE_HELLO -> buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            putJsonObject("ok") { put("type", "boolean") }
            putJsonObject("message") { put("type", "string") }
        }
        putJsonArray("required") { add("ok"); add("message") }
        put("additionalProperties", false)
    }

    SchemaKind.TOEIC_TURN_EVAL -> buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            putJsonObject("reasonZh") { put("type", "string") }
            putJsonObject("nextLevelZh") { put("type", "string") }
            putJsonObject("citedEvidence") {
                put("type", "array")
                putJsonObject("items") { put("type", "string") }
            }
            putJsonObject("improvedSample") { put("type", "string") }
            putJsonObject("score") { put("type", "integer") }
        }
        putJsonArray("required") {
            add("reasonZh"); add("nextLevelZh"); add("citedEvidence"); add("improvedSample"); add("score")
        }
        put("additionalProperties", false)
    }

    SchemaKind.IELTS_TURN_EVAL -> buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            putJsonObject("coherence") { put("type", "integer") }
            putJsonObject("lexical") { put("type", "integer") }
            putJsonObject("grammar") { put("type", "integer") }
            putJsonObject("reasonZh") { put("type", "string") }
            putJsonObject("nextLevelZh") { put("type", "string") }
            putJsonObject("citedEvidence") {
                put("type", "array")
                putJsonObject("items") { put("type", "string") }
            }
            putJsonObject("improvedSample") { put("type", "string") }
        }
        putJsonArray("required") {
            add("coherence"); add("lexical"); add("grammar")
            add("reasonZh"); add("nextLevelZh"); add("citedEvidence"); add("improvedSample")
        }
        put("additionalProperties", false)
    }

    else -> buildJsonObject {
        put("type", "object")
        put("additionalProperties", true)
    }
}

internal fun WebSource.displayDomain(): String {
    val parsed = url.trim().toHttpUrlOrNull() ?: return url
    return parsed.host.removePrefix("www.")
}

private fun filterHttpSources(rawSources: List<WebSource>, maxCount: Int?): List<WebSource> {
    val seen = LinkedHashSet<String>()
    val result = mutableListOf<WebSource>()
    for (source in rawSources) {
        val trimmedUrl = source.url.trim()
        val parsed = trimmedUrl.toHttpUrlOrNull() ?: continue
        val scheme = parsed.scheme.lowercase()
        if (scheme != "http" && scheme != "https") continue
        if (!seen.add(trimmedUrl)) continue
        result += WebSource(url = trimmedUrl, title = source.title.trim())
        if (maxCount != null && result.size >= maxCount) break
    }
    return result
}

internal fun parseGeminiWebResearchResponse(
    raw: String,
    attemptId: String,
    json: Json = Json { ignoreUnknownKeys = true }
): LlmResult<WebResearch> {
    val root = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull()
        ?: return LlmResult.SchemaInvalid(null, "無法解析 Gemini 搜尋回應 JSON", attemptId)

    val usageObj = root["usageMetadata"]?.jsonObject
    val usage = LlmUsage(
        inputTokens = usageObj?.get("promptTokenCount")?.jsonPrimitive?.intOrNull,
        cachedTokens = usageObj?.get("cachedContentTokenCount")?.jsonPrimitive?.intOrNull,
        outputTokens = usageObj?.get("candidatesTokenCount")?.jsonPrimitive?.intOrNull,
        thinkingTokens = usageObj?.get("thoughtsTokenCount")?.jsonPrimitive?.intOrNull
    )

    val cand = root["candidates"]?.jsonArray?.firstOrNull()?.jsonObject
        ?: return LlmResult.Blocked("Gemini 未回傳候選內容（可能遭安全過濾）", attemptId)
    val finish = cand["finishReason"]?.jsonPrimitive?.contentOrNull ?: ""
    if (finish == "SAFETY" || finish == "RECITATION" || finish == "PROHIBITED_CONTENT") {
        return LlmResult.Blocked("Gemini 安全過濾觸發 ($finish)", attemptId)
    }
    if (finish == "MAX_TOKENS") {
        return LlmResult.Truncated("Gemini 輸出達到 MAX_TOKENS 截斷", attemptId)
    }
    val text = cand["content"]?.jsonObject?.get("parts")?.jsonArray
        ?.filter { it.jsonObject["thought"]?.jsonPrimitive?.booleanOrNull != true }
        ?.mapNotNull { it.jsonObject["text"]?.jsonPrimitive?.contentOrNull }
        ?.joinToString("")
        .orEmpty()
    if (text.isBlank()) {
        return LlmResult.SchemaInvalid(null, "Gemini 搜尋回傳內容為空", attemptId)
    }

    val grounding = cand["groundingMetadata"]?.jsonObject
    val rawSources = grounding?.get("groundingChunks")?.jsonArray.orEmpty().mapNotNull { chunk ->
        val web = chunk.jsonObject["web"]?.jsonObject ?: return@mapNotNull null
        val uri = web["uri"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
        val title = web["title"]?.jsonPrimitive?.contentOrNull.orEmpty()
        WebSource(url = uri, title = title)
    }
    val sources = filterHttpSources(rawSources, maxCount = null)
    val searchEntryPointHtml = grounding?.get("searchEntryPoint")?.jsonObject
        ?.get("renderedContent")?.jsonPrimitive?.contentOrNull
    return LlmResult.Ok(
        value = WebResearch(
            notes = text,
            sources = sources,
            searchEntryPointHtml = searchEntryPointHtml,
            viewOnly = true
        ),
        rawJson = "",
        usage = usage,
        attemptRequestId = attemptId
    )
}

internal fun parseXaiWebResearchResponse(
    raw: String,
    attemptId: String,
    json: Json = Json { ignoreUnknownKeys = true }
): LlmResult<WebResearch> {
    val root = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull()
        ?: return LlmResult.SchemaInvalid(null, "非 JSON 回應", attemptId)

    val status = root["status"]?.jsonPrimitive?.contentOrNull
    if (status == "incomplete") {
        return LlmResult.Truncated("輸出遭截斷", attemptId)
    }

    val usageObj = root["usage"]?.jsonObject
    val costTicks = usageObj?.get("cost_in_usd_ticks")?.jsonPrimitive
    val exactCostUsd = costTicks?.longOrNull?.let { it / 10_000_000_000.0 }
        ?: costTicks?.doubleOrNull?.let { it / 10_000_000_000.0 }
    val usage = LlmUsage(
        inputTokens = usageObj?.get("input_tokens")?.jsonPrimitive?.intOrNull
            ?: usageObj?.get("prompt_tokens")?.jsonPrimitive?.intOrNull,
        outputTokens = usageObj?.get("output_tokens")?.jsonPrimitive?.intOrNull
            ?: usageObj?.get("completion_tokens")?.jsonPrimitive?.intOrNull,
        exactCostUsd = exactCostUsd
    )

    val textBuilder = StringBuilder()
    val rawSources = mutableListOf<WebSource>()
    val outputs = root["output"]?.jsonArray.orEmpty()
    for (outItem in outputs) {
        val obj = runCatching { outItem.jsonObject }.getOrNull() ?: continue
        if (obj["type"]?.jsonPrimitive?.contentOrNull != "message") continue
        val contents = obj["content"]?.jsonArray.orEmpty()
        for (contentItem in contents) {
            val cObj = runCatching { contentItem.jsonObject }.getOrNull() ?: continue
            cObj["text"]?.jsonPrimitive?.contentOrNull?.let { textBuilder.append(it) }
            val annotations = cObj["annotations"]?.jsonArray.orEmpty()
            for (annItem in annotations) {
                val ann = runCatching { annItem.jsonObject }.getOrNull() ?: continue
                if (ann["type"]?.jsonPrimitive?.contentOrNull != "url_citation") continue
                val url = ann["url"]?.jsonPrimitive?.contentOrNull ?: continue
                val title = ann["title"]?.jsonPrimitive?.contentOrNull.orEmpty()
                rawSources += WebSource(url = url, title = title)
            }
        }
    }
    val text = textBuilder.toString()
    if (text.isBlank()) {
        return LlmResult.SchemaInvalid(null, "Grok 搜尋回覆空白", attemptId)
    }
    val sources = filterHttpSources(rawSources, maxCount = 8)
    return LlmResult.Ok(
        value = WebResearch(
            notes = text,
            sources = sources,
            searchEntryPointHtml = null,
            viewOnly = false
        ),
        rawJson = text,
        usage = usage,
        attemptRequestId = attemptId
    )
}

class GeminiProvider(
    private val httpClientFactory: (timeoutSec: Long) -> OkHttpClient,
    private val originGuard: AuthorizedOriginGuard,
    private val consentChecker: ProviderConsentChecker,
    private val baseHostUrl: String = "https://generativelanguage.googleapis.com"
) : LlmProvider {
    override val providerId = ProviderId.GEMINI
    override val capabilities = ProviderCapabilityMatrix.forProvider(ProviderId.GEMINI)
    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun generateRawStructured(request: LlmRequest, apiKey: String): LlmResult<String> =
        withContext(Dispatchers.IO) {
            val attemptId = newUuid()
            val timeoutSec = if (request.isBackground) 60L else 25L
            val rawUrl = "$baseHostUrl/v1beta/models/${request.modelId}:generateContent"
            val url = try {
                originGuard.authorize(
                    ProviderId.GEMINI,
                    if (request.isBackground) DataCategory.EXAM_AUDIO else DataCategory.CHAT_TEXT,
                    rawUrl,
                    consentChecker
                )
            } catch (e: OriginAuthorizationException) {
                return@withContext LlmResult.AuthError(e.message ?: "未授權來源", attemptId)
            }

            val contents = buildJsonArray {
                for (msg in request.history) {
                    addJsonObject {
                        put("role", if (msg.role == "assistant") "model" else "user")
                        putJsonArray("parts") { addJsonObject { put("text", msg.content) } }
                    }
                }
                addJsonObject {
                    put("role", "user")
                    putJsonArray("parts") { addJsonObject { put("text", request.userPayload) } }
                }
            }

            val bodyJson = buildJsonObject {
                putJsonObject("systemInstruction") {
                    putJsonArray("parts") { addJsonObject { put("text", request.systemPolicy) } }
                }
                put("contents", contents)
                putJsonObject("generationConfig") {
                    put("temperature", request.temperature)
                    put("responseMimeType", "application/json")
                    if (request.schemaKind == SchemaKind.ROLEPLAY_TURN ||
                        request.schemaKind == SchemaKind.PROBE_HELLO ||
                        request.schemaKind == SchemaKind.TOEIC_TURN_EVAL ||
                        request.schemaKind == SchemaKind.IELTS_TURN_EVAL
                    ) {
                        put("responseJsonSchema", buildJsonSchemaObject(request.schemaKind))
                    }
                    putJsonObject("thinkingConfig") {
                        put("thinkingBudget", if (request.isBackground) 256 else 128)
                    }
                }
            }

            val req = Request.Builder()
                .url(url)
                .header("x-goog-api-key", apiKey)
                .post(json.encodeToString(bodyJson).toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()

            try {
                httpClientFactory(timeoutSec).newCall(req).execute().use { resp ->
                    val respText = resp.body.string()
                    when {
                        resp.code == 401 || resp.code == 403 ->
                            LlmResult.AuthError("Gemini API Key 無效或無權限", attemptId, resp.code)
                        resp.code == 429 || resp.code == 503 || resp.code == 529 -> {
                            val retryAfter = resp.header("Retry-After")?.toLongOrNull()?.coerceIn(1L, 15L)
                            LlmResult.RateLimited(retryAfter, "Gemini 限流或過載 (${resp.code})", attemptId, resp.code)
                        }
                        !resp.isSuccessful ->
                            LlmResult.NetworkError("HTTP ${resp.code}: $respText", attemptId, resp.code)
                        else -> parseGeminiResponse(respText, attemptId)
                    }
                }
            } catch (e: RedirectBlockedException) {
                LlmResult.RedirectBlocked(e.message ?: "跨站轉址已阻擋", attemptId)
            } catch (e: InterruptedIOException) {
                LlmResult.OutcomeUnknown("請求逾時（遠端可能已受理並計費）: ${e.message}", attemptId)
            } catch (e: Throwable) {
                LlmResult.NetworkError(e.message ?: "網路錯誤", attemptId)
            }
        }

    private fun parseGeminiResponse(
        raw: String,
        attemptId: String,
        allowEmptyText: Boolean = false
    ): LlmResult<String> {
        val root = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull()
            ?: return LlmResult.SchemaInvalid(null, "無法解析 Gemini 回應 JSON", attemptId)

        val usageObj = root["usageMetadata"]?.jsonObject
        val usage = LlmUsage(
            inputTokens = usageObj?.get("promptTokenCount")?.jsonPrimitive?.intOrNull,
            cachedTokens = usageObj?.get("cachedContentTokenCount")?.jsonPrimitive?.intOrNull,
            outputTokens = usageObj?.get("candidatesTokenCount")?.jsonPrimitive?.intOrNull,
            thinkingTokens = usageObj?.get("thoughtsTokenCount")?.jsonPrimitive?.intOrNull
        )

        val cand = root["candidates"]?.jsonArray?.firstOrNull()?.jsonObject
            ?: return LlmResult.Blocked("Gemini 未回傳候選內容（可能遭安全過濾）", attemptId)
        val finish = cand["finishReason"]?.jsonPrimitive?.contentOrNull ?: ""
        if (finish == "SAFETY" || finish == "RECITATION" || finish == "PROHIBITED_CONTENT") {
            return LlmResult.Blocked("Gemini 安全過濾觸發 ($finish)", attemptId)
        }
        if (finish == "MAX_TOKENS") {
            return LlmResult.Truncated("Gemini 輸出達到 MAX_TOKENS 截斷", attemptId)
        }
        val text = cand["content"]?.jsonObject?.get("parts")?.jsonArray
            ?.mapNotNull { it.jsonObject["text"]?.jsonPrimitive?.contentOrNull }
            ?.joinToString("")
            .orEmpty()
        if (text.isBlank()) {
            if (allowEmptyText) {
                return LlmResult.Ok("", "", usage, attemptId)
            }
            return LlmResult.SchemaInvalid(null, "Gemini 回傳內容為空", attemptId)
        }
        return LlmResult.Ok(text, text, usage, attemptId)
    }

    override suspend fun researchWeb(request: LlmRequest, apiKey: String): LlmResult<WebResearch> =
        withContext(Dispatchers.IO) {
            val attemptId = newUuid()
            val rawUrl = "$baseHostUrl/v1beta/models/$GEMINI_WEB_RESEARCH_MODEL:generateContent"
            val url = try {
                originGuard.authorize(
                    ProviderId.GEMINI,
                    DataCategory.CHAT_TEXT,
                    rawUrl,
                    consentChecker
                )
            } catch (e: OriginAuthorizationException) {
                return@withContext LlmResult.AuthError(e.message ?: "未授權來源", attemptId)
            }

            val bodyJson = buildJsonObject {
                putJsonObject("systemInstruction") {
                    putJsonArray("parts") { addJsonObject { put("text", request.systemPolicy) } }
                }
                putJsonArray("contents") {
                    addJsonObject {
                        put("role", "user")
                        putJsonArray("parts") { addJsonObject { put("text", request.userPayload) } }
                    }
                }
                putJsonArray("tools") {
                    addJsonObject { putJsonObject("google_search") {} }
                }
            }

            val req = Request.Builder()
                .url(url)
                .header("x-goog-api-key", apiKey)
                .post(json.encodeToString(bodyJson).toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()

            try {
                httpClientFactory(90L).newCall(req).execute().use { resp ->
                    val respText = resp.body.string()
                    when {
                        resp.code == 401 || resp.code == 403 ->
                            LlmResult.AuthError("Gemini API Key 無效或無權限", attemptId, resp.code)
                        resp.code == 429 -> {
                            val retryAfter = resp.header("Retry-After")?.toLongOrNull()?.coerceIn(1L, 15L)
                            LlmResult.RateLimited(retryAfter, GEMINI_WEB_SEARCH_429_MESSAGE_ZH, attemptId, resp.code)
                        }
                        resp.code == 503 || resp.code == 529 -> {
                            val retryAfter = resp.header("Retry-After")?.toLongOrNull()?.coerceIn(1L, 15L)
                            LlmResult.RateLimited(retryAfter, "Gemini 限流或過載 (${resp.code})", attemptId, resp.code)
                        }
                        !resp.isSuccessful ->
                            LlmResult.NetworkError("HTTP ${resp.code}: $respText", attemptId, resp.code)
                        else -> parseGeminiWebResearchResponse(respText, attemptId, json)
                    }
                }
            } catch (e: RedirectBlockedException) {
                LlmResult.RedirectBlocked(e.message ?: "跨站轉址已阻擋", attemptId)
            } catch (e: InterruptedIOException) {
                LlmResult.OutcomeUnknown("請求逾時（遠端可能已受理並計費）: ${e.message}", attemptId)
            } catch (e: Throwable) {
                LlmResult.NetworkError(e.message ?: "網路錯誤", attemptId)
            }
        }

    override suspend fun transcribeAudio(
        audioFile: File,
        mimeType: String,
        modelId: String,
        apiKey: String,
        logicalOperationKey: String
    ): LlmResult<String> = withContext(Dispatchers.IO) {
        val attemptId = newUuid()
        val url = try {
            originGuard.authorize(
                ProviderId.GEMINI,
                DataCategory.EXAM_AUDIO,
                "$baseHostUrl/v1beta/models/$modelId:generateContent",
                consentChecker
            )
        } catch (e: OriginAuthorizationException) {
            return@withContext LlmResult.AuthError(e.message ?: "未授權考試音檔送出", attemptId)
        }

        val b64 = Base64.getEncoder().encodeToString(audioFile.readBytes())
        // NEVER include reference answer text in audio transcription prompt!
        val bodyJson = buildJsonObject {
            putJsonArray("contents") {
                addJsonObject {
                    put("role", "user")
                    putJsonArray("parts") {
                        addJsonObject {
                            put(
                                "text",
                                "Transcribe the English speech verbatim word-for-word. Preserve all grammar mistakes, hesitations, and exact spoken words. Do NOT fix or improve the speaker's English. Return plain transcript text only."
                            )
                        }
                        addJsonObject {
                            putJsonObject("inlineData") {
                                put("mimeType", mimeType)
                                put("data", b64)
                            }
                        }
                    }
                }
            }
        }
        val req = Request.Builder()
            .url(url)
            .header("x-goog-api-key", apiKey)
            .post(json.encodeToString(bodyJson).toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()

        try {
            httpClientFactory(60L).newCall(req).execute().use { resp ->
                val raw = resp.body.string()
                if (!resp.isSuccessful) {
                    return@use if (resp.code == 401 || resp.code == 403) {
                        LlmResult.AuthError("Gemini API Key 無效", attemptId, resp.code)
                    } else if (resp.code == 429 || resp.code == 503 || resp.code == 529) {
                        LlmResult.RateLimited(resp.header("Retry-After")?.toLongOrNull(), "限流 (${resp.code})", attemptId, resp.code)
                    } else {
                        LlmResult.NetworkError("轉錄失敗 HTTP ${resp.code}", attemptId, resp.code)
                    }
                }
                parseGeminiResponse(raw, attemptId, allowEmptyText = true)
            }
        } catch (e: RedirectBlockedException) {
            LlmResult.RedirectBlocked(e.message ?: "跨站轉址已阻擋", attemptId)
        } catch (e: InterruptedIOException) {
            LlmResult.OutcomeUnknown("音檔轉錄逾時: ${e.message}", attemptId)
        } catch (e: Throwable) {
            LlmResult.NetworkError(e.message ?: "音檔轉錄網路錯誤", attemptId)
        }
    }

    override suspend fun listModels(apiKey: String): Result<List<String>> = withContext(Dispatchers.IO) {
        runCatching {
            val url = originGuard.authorize(
                ProviderId.GEMINI,
                DataCategory.CHAT_TEXT,
                "$baseHostUrl/v1beta/models",
                consentChecker
            )
            val req = Request.Builder().url(url).header("x-goog-api-key", apiKey).get().build()
            httpClientFactory(25L).newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("HTTP ${resp.code}")
                val root = json.parseToJsonElement(resp.body.string()).jsonObject
                root["models"]?.jsonArray?.mapNotNull { item ->
                    val obj = item.jsonObject
                    val methods = obj["supportedGenerationMethods"]?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty()
                    if ("generateContent" in methods) {
                        obj["name"]?.jsonPrimitive?.content?.removePrefix("models/")
                    } else null
                }.orEmpty()
            }
        }
    }
}

class OpenAiCompatProvider(
    override val providerId: ProviderId,
    private val baseUrlProvider: () -> String,
    private val httpClientFactory: (timeoutSec: Long) -> OkHttpClient,
    private val originGuard: AuthorizedOriginGuard,
    private val consentChecker: ProviderConsentChecker
) : LlmProvider {
    override val capabilities = ProviderCapabilityMatrix.forProvider(providerId)
    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun generateRawStructured(request: LlmRequest, apiKey: String): LlmResult<String> =
        withContext(Dispatchers.IO) {
            val attemptId = newUuid()
            val timeoutSec = if (request.isBackground) 60L else 25L
            val base = baseUrlProvider().trimEnd('/')
            val endpoint = if (providerId == ProviderId.OPENAI) "$base/v1/responses" else "$base/v1/chat/completions"
            val url = try {
                originGuard.authorize(
                    providerId,
                    if (request.isBackground) DataCategory.EXAM_AUDIO else DataCategory.CHAT_TEXT,
                    endpoint,
                    consentChecker
                )
            } catch (e: OriginAuthorizationException) {
                return@withContext LlmResult.AuthError(e.message ?: "未授權來源", attemptId)
            }

            var includeTemp = providerId != ProviderId.KIMI && providerId != ProviderId.OPENAI
            try {
                var exec = executeCompatCall(
                    url = url,
                    apiKey = apiKey,
                    timeoutSec = timeoutSec,
                    bodyObj = buildCompatRequestBody(request, includeTemp)
                )
                // Safety fallback: if HTTP 400 complains about temperature, drop it and retry ONCE.
                if (exec.code == 400 && includeTemp && exec.body.contains("temperature", ignoreCase = true)) {
                    exec = executeCompatCall(
                        url = url,
                        apiKey = apiKey,
                        timeoutSec = timeoutSec,
                        bodyObj = buildCompatRequestBody(request, includeTemperature = false)
                    )
                }
                when {
                    exec.code == 401 || exec.code == 403 ->
                        LlmResult.AuthError("API Key 無效 (${exec.code})", attemptId, exec.code)
                    exec.code == 429 || exec.code == 503 || exec.code == 529 -> {
                        LlmResult.RateLimited(exec.retryAfterSeconds, "限流 (${exec.code})", attemptId, exec.code)
                    }
                    !exec.isSuccessful ->
                        LlmResult.NetworkError("HTTP ${exec.code}: ${exec.body}", attemptId, exec.code)
                    else -> parseResponse(exec.body, attemptId)
                }
            } catch (e: RedirectBlockedException) {
                LlmResult.RedirectBlocked(e.message ?: "跨站轉址已阻擋", attemptId)
            } catch (e: InterruptedIOException) {
                LlmResult.OutcomeUnknown("請求逾時: ${e.message}", attemptId)
            } catch (e: Throwable) {
                LlmResult.NetworkError(e.message ?: "網路錯誤", attemptId)
            }
        }

    private data class CompatHttpResult(
        val code: Int,
        val isSuccessful: Boolean,
        val retryAfterSeconds: Long?,
        val body: String
    )

    private fun executeCompatCall(
        url: okhttp3.HttpUrl,
        apiKey: String,
        timeoutSec: Long,
        bodyObj: JsonObject
    ): CompatHttpResult {
        val req = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $apiKey")
            .post(json.encodeToString(bodyObj).toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()
        return httpClientFactory(timeoutSec).newCall(req).execute().use { resp ->
            CompatHttpResult(
                code = resp.code,
                isSuccessful = resp.isSuccessful,
                retryAfterSeconds = resp.header("Retry-After")?.toLongOrNull(),
                body = resp.body.string()
            )
        }
    }

    private fun buildCompatRequestBody(request: LlmRequest, includeTemperature: Boolean): JsonObject =
        if (providerId == ProviderId.OPENAI) {
            buildJsonObject {
                put("model", request.modelId)
                put("instructions", request.systemPolicy)
                putJsonArray("input") {
                    for (m in request.history) {
                        addJsonObject {
                            put("role", m.role)
                            put("content", m.content)
                        }
                    }
                    addJsonObject {
                        put("role", "user")
                        put("content", request.userPayload)
                    }
                }
                putJsonObject("text") {
                    putJsonObject("format") {
                        if (request.schemaKind == SchemaKind.ROLEPLAY_TURN ||
                            request.schemaKind == SchemaKind.PROBE_HELLO ||
                            request.schemaKind == SchemaKind.TOEIC_TURN_EVAL ||
                            request.schemaKind == SchemaKind.IELTS_TURN_EVAL
                        ) {
                            put("type", "json_schema")
                            put("name", request.schemaKind.name.lowercase())
                            put("strict", true)
                            put("schema", buildJsonSchemaObject(request.schemaKind))
                        } else {
                            put("type", "json_object")
                        }
                    }
                }
            }
        } else {
            buildJsonObject {
                put("model", request.modelId)
                if (includeTemperature) {
                    put("temperature", request.temperature)
                }
                putJsonObject("response_format") {
                    val useStrictSchema = ProviderCapabilityMatrix.forProvider(providerId).openAiStrictSchema &&
                        (request.schemaKind == SchemaKind.ROLEPLAY_TURN ||
                            request.schemaKind == SchemaKind.PROBE_HELLO ||
                            request.schemaKind == SchemaKind.TOEIC_TURN_EVAL ||
                            request.schemaKind == SchemaKind.IELTS_TURN_EVAL)
                    if (useStrictSchema) {
                        put("type", "json_schema")
                        putJsonObject("json_schema") {
                            put("name", request.schemaKind.name.lowercase())
                            put("strict", true)
                            put("schema", buildJsonSchemaObject(request.schemaKind))
                        }
                    } else {
                        put("type", "json_object")
                    }
                }
                putJsonArray("messages") {
                    addJsonObject { put("role", "system"); put("content", request.systemPolicy) }
                    for (m in request.history) {
                        addJsonObject { put("role", m.role); put("content", m.content) }
                    }
                    addJsonObject { put("role", "user"); put("content", request.userPayload) }
                }
            }
        }

    private fun parseResponse(raw: String, attemptId: String): LlmResult<String> {
        val root = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull()
            ?: return LlmResult.SchemaInvalid(null, "非 JSON 回應", attemptId)
        val usageObj = root["usage"]?.jsonObject
        val usage = LlmUsage(
            inputTokens = usageObj?.get("input_tokens")?.jsonPrimitive?.intOrNull
                ?: usageObj?.get("prompt_tokens")?.jsonPrimitive?.intOrNull,
            outputTokens = usageObj?.get("output_tokens")?.jsonPrimitive?.intOrNull
                ?: usageObj?.get("completion_tokens")?.jsonPrimitive?.intOrNull
        )

        if (providerId == ProviderId.OPENAI) {
            val status = root["status"]?.jsonPrimitive?.contentOrNull
            if (status == "incomplete") return LlmResult.Truncated("輸出遭截斷", attemptId)
            val text = root["output"]?.jsonArray?.flatMap { outItem ->
                outItem.jsonObject["content"]?.jsonArray.orEmpty()
            }?.mapNotNull { it.jsonObject["text"]?.jsonPrimitive?.contentOrNull }?.joinToString("").orEmpty()
            if (text.isBlank()) return LlmResult.SchemaInvalid(null, "OpenAI 回覆空白", attemptId)
            return LlmResult.Ok(text, text, usage, attemptId)
        } else {
            val choice = root["choices"]?.jsonArray?.firstOrNull()?.jsonObject
                ?: return LlmResult.SchemaInvalid(null, "缺少 choices", attemptId)
            if (choice["finish_reason"]?.jsonPrimitive?.contentOrNull == "length") {
                return LlmResult.Truncated("輸出遭 length 截斷", attemptId)
            }
            val text = choice["message"]?.jsonObject?.get("content")?.jsonPrimitive?.contentOrNull.orEmpty()
            if (text.isBlank()) return LlmResult.SchemaInvalid(null, "回覆空白", attemptId)
            return LlmResult.Ok(text, text, usage, attemptId)
        }
    }

    override suspend fun researchWeb(request: LlmRequest, apiKey: String): LlmResult<WebResearch> =
        withContext(Dispatchers.IO) {
            val attemptId = newUuid()
            if (providerId != ProviderId.XAI) {
                return@withContext LlmResult.AuthError("${providerId.name} 不支援上網查資料", attemptId)
            }
            val base = baseUrlProvider().trimEnd('/')
            val endpoint = "$base/v1/responses"
            val url = try {
                originGuard.authorize(
                    providerId,
                    DataCategory.CHAT_TEXT,
                    endpoint,
                    consentChecker
                )
            } catch (e: OriginAuthorizationException) {
                return@withContext LlmResult.AuthError(e.message ?: "未授權來源", attemptId)
            }

            val bodyObj = buildJsonObject {
                put("model", XAI_WEB_RESEARCH_MODEL)
                put("instructions", request.systemPolicy)
                putJsonArray("input") {
                    addJsonObject {
                        put("role", "user")
                        put("content", request.userPayload)
                    }
                }
                putJsonArray("tools") {
                    addJsonObject { put("type", "web_search") }
                }
                putJsonArray("include") { add("no_inline_citations") }
                put("store", false)
            }

            try {
                val exec = executeCompatCall(
                    url = url,
                    apiKey = apiKey,
                    timeoutSec = 60L,
                    bodyObj = bodyObj
                )
                when {
                    exec.code == 401 || exec.code == 403 ->
                        LlmResult.AuthError("API Key 無效 (${exec.code})", attemptId, exec.code)
                    exec.code == 429 || exec.code == 503 || exec.code == 529 ->
                        LlmResult.RateLimited(exec.retryAfterSeconds, "限流 (${exec.code})", attemptId, exec.code)
                    !exec.isSuccessful ->
                        LlmResult.NetworkError("HTTP ${exec.code}: ${exec.body}", attemptId, exec.code)
                    else -> parseXaiWebResearchResponse(exec.body, attemptId, json)
                }
            } catch (e: RedirectBlockedException) {
                LlmResult.RedirectBlocked(e.message ?: "跨站轉址已阻擋", attemptId)
            } catch (e: InterruptedIOException) {
                LlmResult.OutcomeUnknown("請求逾時: ${e.message}", attemptId)
            } catch (e: Throwable) {
                LlmResult.NetworkError(e.message ?: "網路錯誤", attemptId)
            }
        }

    override suspend fun transcribeAudio(
        audioFile: File,
        mimeType: String,
        modelId: String,
        apiKey: String,
        logicalOperationKey: String
    ): LlmResult<String> = withContext(Dispatchers.IO) {
        val attemptId = newUuid()
        if (providerId != ProviderId.OPENAI) {
            return@withContext LlmResult.AuthError("${providerId.name} 不支援考場音檔直接轉錄", attemptId)
        }
        val base = baseUrlProvider().trimEnd('/')
        val url = try {
            originGuard.authorize(providerId, DataCategory.EXAM_AUDIO, "$base/v1/audio/transcriptions", consentChecker)
        } catch (e: OriginAuthorizationException) {
            return@withContext LlmResult.AuthError(e.message ?: "未授權轉錄", attemptId)
        }
        val multipart = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("model", modelId.ifBlank { "whisper-1" })
            .addFormDataPart("language", "en")
            .addFormDataPart("file", audioFile.name, audioFile.asRequestBody(mimeType.toMediaType()))
            .build()
        val req = Request.Builder().url(url).header("Authorization", "Bearer $apiKey").post(multipart).build()
        try {
            httpClientFactory(60L).newCall(req).execute().use { resp ->
                val raw = resp.body.string()
                if (!resp.isSuccessful) return@use LlmResult.NetworkError("Whisper HTTP ${resp.code}", attemptId, resp.code)
                val txt = json.parseToJsonElement(raw).jsonObject["text"]?.jsonPrimitive?.contentOrNull.orEmpty()
                LlmResult.Ok(txt, raw, LlmUsage(), attemptId)
            }
        } catch (e: RedirectBlockedException) {
            LlmResult.RedirectBlocked(e.message ?: "轉址已阻擋", attemptId)
        } catch (e: InterruptedIOException) {
            LlmResult.OutcomeUnknown("轉錄逾時", attemptId)
        } catch (e: Throwable) {
            LlmResult.NetworkError(e.message ?: "網路錯誤", attemptId)
        }
    }

    override suspend fun listModels(apiKey: String): Result<List<String>> = withContext(Dispatchers.IO) {
        runCatching {
            val base = baseUrlProvider().trimEnd('/')
            val url = originGuard.authorize(providerId, DataCategory.CHAT_TEXT, "$base/v1/models", consentChecker)
            val req = Request.Builder().url(url).header("Authorization", "Bearer $apiKey").get().build()
            httpClientFactory(25L).newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("HTTP ${resp.code}")
                val root = json.parseToJsonElement(resp.body.string()).jsonObject
                root["data"]?.jsonArray?.mapNotNull { it.jsonObject["id"]?.jsonPrimitive?.contentOrNull }.orEmpty().sorted()
            }
        }
    }
}

class AnthropicProvider(
    private val httpClientFactory: (timeoutSec: Long) -> OkHttpClient,
    private val originGuard: AuthorizedOriginGuard,
    private val consentChecker: ProviderConsentChecker,
    private val baseHostUrl: String = "https://api.anthropic.com"
) : LlmProvider {
    override val providerId = ProviderId.ANTHROPIC
    override val capabilities = ProviderCapabilityMatrix.forProvider(ProviderId.ANTHROPIC)
    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun generateRawStructured(request: LlmRequest, apiKey: String): LlmResult<String> =
        withContext(Dispatchers.IO) {
            val attemptId = newUuid()
            val timeoutSec = if (request.isBackground) 60L else 25L
            val url = try {
                originGuard.authorize(
                    ProviderId.ANTHROPIC,
                    if (request.isBackground) DataCategory.EXAM_AUDIO else DataCategory.CHAT_TEXT,
                    "$baseHostUrl/v1/messages",
                    consentChecker
                )
            } catch (e: OriginAuthorizationException) {
                return@withContext LlmResult.AuthError(e.message ?: "未授權來源", attemptId)
            }

            val body = buildJsonObject {
                put("model", request.modelId)
                put("max_tokens", 2048)
                put("system", request.systemPolicy)
                putJsonArray("messages") {
                    for (m in request.history) {
                        addJsonObject { put("role", m.role); put("content", m.content) }
                    }
                    addJsonObject { put("role", "user"); put("content", request.userPayload) }
                }
                putJsonArray("tools") {
                    addJsonObject {
                        put("name", "emit_structured_output")
                        put("description", "Emit strictly formatted JSON output matching schema.")
                        put("input_schema", buildJsonSchemaObject(request.schemaKind))
                    }
                }
                putJsonObject("tool_choice") {
                    put("type", "tool")
                    put("name", "emit_structured_output")
                }
            }

            val req = Request.Builder()
                .url(url)
                .header("x-api-key", apiKey)
                .header("anthropic-version", "2023-06-01")
                .post(json.encodeToString(body).toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()

            try {
                httpClientFactory(timeoutSec).newCall(req).execute().use { resp ->
                    val raw = resp.body.string()
                    when {
                        resp.code == 401 || resp.code == 403 ->
                            LlmResult.AuthError("Anthropic Key 無效", attemptId, resp.code)
                        resp.code == 429 || resp.code == 529 -> LlmResult.RateLimited(
                            resp.header("Retry-After")?.toLongOrNull(),
                            "Anthropic 限流 (${resp.code})",
                            attemptId,
                            resp.code
                        )
                        !resp.isSuccessful -> LlmResult.NetworkError("HTTP ${resp.code}", attemptId, resp.code)
                        else -> {
                            val root = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull()
                                ?: return@use LlmResult.SchemaInvalid(null, "無法解析 Anthropic 回應", attemptId)
                            val stopReason = root["stop_reason"]?.jsonPrimitive?.contentOrNull
                            if (stopReason == "max_tokens") return@use LlmResult.Truncated("max_tokens 截斷", attemptId)
                            if (stopReason == "refusal") return@use LlmResult.Blocked("Claude 拒絕回應", attemptId)
                            val usageObj = root["usage"]?.jsonObject
                            val usage = LlmUsage(
                                inputTokens = usageObj?.get("input_tokens")?.jsonPrimitive?.intOrNull,
                                cachedTokens = usageObj?.get("cache_read_input_tokens")?.jsonPrimitive?.intOrNull,
                                outputTokens = usageObj?.get("output_tokens")?.jsonPrimitive?.intOrNull
                            )
                            val toolInput = root["content"]?.jsonArray
                                ?.firstOrNull { it.jsonObject["type"]?.jsonPrimitive?.contentOrNull == "tool_use" }
                                ?.jsonObject?.get("input")?.toString()
                                ?: return@use LlmResult.SchemaInvalid(null, "缺少 tool_use input", attemptId)
                            LlmResult.Ok(toolInput, toolInput, usage, attemptId)
                        }
                    }
                }
            } catch (e: RedirectBlockedException) {
                LlmResult.RedirectBlocked(e.message ?: "跨站轉址已阻擋", attemptId)
            } catch (e: InterruptedIOException) {
                LlmResult.OutcomeUnknown("Anthropic 請求逾時", attemptId)
            } catch (e: Throwable) {
                LlmResult.NetworkError(e.message ?: "網路錯誤", attemptId)
            }
        }

    override suspend fun transcribeAudio(
        audioFile: File,
        mimeType: String,
        modelId: String,
        apiKey: String,
        logicalOperationKey: String
    ): LlmResult<String> = LlmResult.AuthError("Anthropic 不支援直接音檔轉錄", newUuid())

    override suspend fun listModels(apiKey: String): Result<List<String>> = withContext(Dispatchers.IO) {
        runCatching {
            val url = originGuard.authorize(
                ProviderId.ANTHROPIC,
                DataCategory.CHAT_TEXT,
                "$baseHostUrl/v1/models",
                consentChecker
            )
            val req = Request.Builder()
                .url(url)
                .header("x-api-key", apiKey)
                .header("anthropic-version", "2023-06-01")
                .get()
                .build()
            httpClientFactory(25L).newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("HTTP ${resp.code}")
                val root = json.parseToJsonElement(resp.body.string()).jsonObject
                root["data"]?.jsonArray?.mapNotNull { it.jsonObject["id"]?.jsonPrimitive?.contentOrNull }.orEmpty()
            }
        }
    }
}

class FakeLlmProvider(
    override val providerId: ProviderId = ProviderId.GEMINI,
    override val capabilities: ProviderCapabilities = ProviderCapabilityMatrix.forProvider(ProviderId.GEMINI)
) : LlmProvider {
    val scriptedStructuredResults = ArrayDeque<LlmResult<String>>()
    val scriptedTranscripts = ArrayDeque<LlmResult<String>>()
    val perModelStructuredResults = mutableMapOf<String, LlmResult<String>>()
    var modelsResult: Result<List<String>> = Result.success(emptyList())
    var dispatchCount = 0

    override suspend fun generateRawStructured(request: LlmRequest, apiKey: String): LlmResult<String> {
        dispatchCount++
        perModelStructuredResults[request.modelId]?.let { return it }
        if (scriptedStructuredResults.isNotEmpty()) {
            return scriptedStructuredResults.removeFirst()
        }
        if (request.schemaKind == SchemaKind.PROBE_HELLO) {
            val okJson = """{"ok":true,"message":"ready"}"""
            return LlmResult.Ok(okJson, okJson, LlmUsage(inputTokens = 12, outputTokens = 8), newUuid())
        }
        if (request.schemaKind == SchemaKind.TOEIC_TURN_EVAL) {
            val toeicJson = """{"score":2,"reasonZh":"已回應題目重點，但細節可以更完整。","nextLevelZh":"加上一個具體原因或例子即可拉高分數。","citedEvidence":[],"improvedSample":"I usually attend about five online meetings each week."}"""
            return LlmResult.Ok(toeicJson, toeicJson, LlmUsage(inputTokens = 60, outputTokens = 40), newUuid())
        }
        if (request.schemaKind == SchemaKind.IELTS_TURN_EVAL) {
            val ieltsJson = """{"coherence":6,"lexical":6,"grammar":6,"reasonZh":"表達連貫且字彙夠用，偶有小錯。","nextLevelZh":"可多用複雜句型與道地片語。","citedEvidence":[],"improvedSample":"I really appreciate how convenient my neighborhood is."}"""
            return LlmResult.Ok(ieltsJson, ieltsJson, LlmUsage(inputTokens = 60, outputTokens = 40), newUuid())
        }
        val payload = """
            {
              "roleplayReply": "Ah, Gandalf! Old Sandyman's bakery only takes good Shire silver today—no IOUs.",
              "completedMissions": [],
              "evaluation": {
                "status": "UNNATURAL",
                "intendedMeaningZh": "這家店只收現金。",
                "correctedText": "The shop is cash only.",
                "learningPointKey": "payment_collocation_cash_only",
                "issues": [
                  {
                    "span": "only cash",
                    "type": "COLLOCATION",
                    "severity": 2,
                    "fix": "cash only",
                    "whyZh": "在動詞 be 後方說明付款限制時常用 cash only（如 The shop is cash only.）；若動詞為 accept 則可說 They accept only cash。"
                  }
                ],
                "alternatives": ["The shop is cash only.", "They only take cash."],
                "modernEquivalentForCharacter": ""
              }
            }
        """.trimIndent()
        return LlmResult.Ok(payload, payload, LlmUsage(inputTokens = 210, outputTokens = 115), newUuid())
    }

    override suspend fun transcribeAudio(
        audioFile: File,
        mimeType: String,
        modelId: String,
        apiKey: String,
        logicalOperationKey: String
    ): LlmResult<String> {
        dispatchCount++
        return if (scriptedTranscripts.isNotEmpty()) {
            scriptedTranscripts.removeFirst()
        } else {
            LlmResult.Ok("This is a sample spoken exam response.", "text", LlmUsage(audioSeconds = 12.0), newUuid())
        }
    }

    override suspend fun listModels(apiKey: String): Result<List<String>> = modelsResult
}

class LlmRequestExecutor(
    private val store: CoachStore,
    private val clock: MonotonicClock
) {
    /**
     * Executes at most 1 automatic retry on transient 429/503/529 honoring Retry-After <= 15s.
     * SAFETY refusals NEVER retry. Records every physical HTTP dispatch by unique attemptRequestId.
     */
    suspend fun executeWithLedger(
        provider: LlmProvider,
        request: LlmRequest,
        apiKey: String
    ): LlmResult<String> = executeGenericWithLedger(request) {
        provider.generateRawStructured(request, apiKey)
    }

    suspend fun executeWebResearchWithLedger(
        provider: LlmProvider,
        request: LlmRequest,
        apiKey: String
    ): LlmResult<WebResearch> = executeGenericWithLedger(request) {
        provider.researchWeb(request, apiKey)
    }

    private suspend fun <T> executeGenericWithLedger(
        request: LlmRequest,
        call: suspend () -> LlmResult<T>
    ): LlmResult<T> {
        var attempt = 0
        while (true) {
            val res = call()
            recordLedger(request, res)
            if (res is LlmResult.RateLimited && attempt < 1) {
                attempt++
                val waitSec = (res.retryAfterSeconds ?: 1L).coerceIn(1L, 15L)
                delay(waitSec * 100L) // bounded backoff for UX responsiveness
                continue
            }
            return res
        }
    }

    suspend fun recordExplicitRetryResult(
        request: LlmRequest,
        result: LlmResult<String>
    ) {
        recordLedger(request, result)
    }

    private suspend fun <T> recordLedger(request: LlmRequest, res: LlmResult<T>) {
        val entry = when (res) {
            is LlmResult.Ok -> {
                val (cost, unknown) = when {
                    res.usage.exactCostUsd != null -> res.usage.exactCostUsd to false
                    request.operationType == WEB_RESEARCH_OPERATION_TYPE -> null to true
                    else -> PricingEstimator.estimateUsd(request.providerId, request.modelId, res.usage)
                }
                ApiUsageEntry(
                    attemptRequestId = res.attemptRequestId,
                    logicalOperationKey = request.logicalOperationKey,
                    operationType = request.operationType,
                    providerId = request.providerId,
                    modelId = request.modelId,
                    inputTokens = res.usage.inputTokens,
                    cachedTokens = res.usage.cachedTokens,
                    outputTokens = res.usage.outputTokens,
                    thinkingTokens = res.usage.thinkingTokens,
                    audioSeconds = res.usage.audioSeconds,
                    estimatedCostUsd = cost,
                    costUnknown = unknown,
                    outcome = UsageOutcome.SUCCEEDED,
                    createdAtEpochMs = clock.nowEpochMs()
                )
            }
            is LlmResult.RateLimited -> ApiUsageEntry(
                attemptRequestId = res.attemptRequestId,
                logicalOperationKey = request.logicalOperationKey,
                operationType = request.operationType,
                providerId = request.providerId,
                modelId = request.modelId,
                costUnknown = true,
                outcome = UsageOutcome.RETRYABLE_OVERLOAD,
                createdAtEpochMs = clock.nowEpochMs()
            )
            is LlmResult.Blocked -> ApiUsageEntry(
                attemptRequestId = res.attemptRequestId,
                logicalOperationKey = request.logicalOperationKey,
                operationType = request.operationType,
                providerId = request.providerId,
                modelId = request.modelId,
                costUnknown = true,
                outcome = UsageOutcome.BLOCKED_SAFETY,
                createdAtEpochMs = clock.nowEpochMs()
            )
            is LlmResult.RedirectBlocked -> ApiUsageEntry(
                attemptRequestId = res.attemptRequestId,
                logicalOperationKey = request.logicalOperationKey,
                operationType = request.operationType,
                providerId = request.providerId,
                modelId = request.modelId,
                costUnknown = false,
                estimatedCostUsd = 0.0,
                outcome = UsageOutcome.REDIRECT_BLOCKED,
                createdAtEpochMs = clock.nowEpochMs()
            )
            is LlmResult.OutcomeUnknown -> ApiUsageEntry(
                attemptRequestId = res.attemptRequestId,
                logicalOperationKey = request.logicalOperationKey,
                operationType = request.operationType,
                providerId = request.providerId,
                modelId = request.modelId,
                costUnknown = true,
                outcome = UsageOutcome.SUBMITTED_OUTCOME_UNKNOWN,
                createdAtEpochMs = clock.nowEpochMs()
            )
            is LlmResult.AuthError -> ApiUsageEntry(
                attemptRequestId = res.attemptRequestId,
                logicalOperationKey = request.logicalOperationKey,
                operationType = request.operationType,
                providerId = request.providerId,
                modelId = request.modelId,
                costUnknown = false,
                estimatedCostUsd = 0.0,
                outcome = UsageOutcome.PERMANENT_INVALID,
                createdAtEpochMs = clock.nowEpochMs()
            )
            is LlmResult.Truncated -> ApiUsageEntry(
                attemptRequestId = res.attemptRequestId,
                logicalOperationKey = request.logicalOperationKey,
                operationType = request.operationType,
                providerId = request.providerId,
                modelId = request.modelId,
                costUnknown = true,
                outcome = UsageOutcome.RETRYABLE_OVERLOAD,
                createdAtEpochMs = clock.nowEpochMs()
            )
            is LlmResult.SchemaInvalid -> ApiUsageEntry(
                attemptRequestId = res.attemptRequestId,
                logicalOperationKey = request.logicalOperationKey,
                operationType = request.operationType,
                providerId = request.providerId,
                modelId = request.modelId,
                costUnknown = true,
                outcome = UsageOutcome.RETRYABLE_OVERLOAD,
                createdAtEpochMs = clock.nowEpochMs()
            )
            is LlmResult.NetworkError -> ApiUsageEntry(
                attemptRequestId = res.attemptRequestId,
                logicalOperationKey = request.logicalOperationKey,
                operationType = request.operationType,
                providerId = request.providerId,
                modelId = request.modelId,
                costUnknown = true,
                outcome = UsageOutcome.RETRYABLE_OVERLOAD,
                createdAtEpochMs = clock.nowEpochMs()
            )
        }
        store.insertUsageEntryIfAbsent(entry)
    }
}
