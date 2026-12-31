package com.englishcoach.app.core.llm

import com.englishcoach.app.core.model.*
import java.io.File

data class ProviderCapabilities(
    val geminiSubsetJsonSchema: Boolean = false,
    val openAiStrictSchema: Boolean = false,
    val claudeStructuredTool: Boolean = false,
    val jsonObjectWithRepair: Boolean = true,
    val audioTranscriptionMimeTypes: Set<String> = emptySet(),
    val thinkingControl: Boolean = false,
    val promptCaching: Boolean = false
)

object ProviderCapabilityMatrix {
    fun forProvider(provider: ProviderId): ProviderCapabilities = when (provider) {
        ProviderId.GEMINI -> ProviderCapabilities(
            geminiSubsetJsonSchema = true,
            audioTranscriptionMimeTypes = setOf("audio/mp4", "audio/aac", "audio/mpeg", "audio/wav"),
            thinkingControl = true,
            promptCaching = true
        )
        ProviderId.OPENAI -> ProviderCapabilities(
            openAiStrictSchema = true,
            audioTranscriptionMimeTypes = setOf("audio/mp4", "audio/m4a", "audio/mpeg", "audio/wav"),
            thinkingControl = true,
            promptCaching = true
        )
        ProviderId.ANTHROPIC -> ProviderCapabilities(
            claudeStructuredTool = true,
            audioTranscriptionMimeTypes = emptySet(),
            thinkingControl = true,
            promptCaching = true
        )
        ProviderId.KIMI -> ProviderCapabilities(
            jsonObjectWithRepair = true,
            audioTranscriptionMimeTypes = emptySet()
        )
        ProviderId.DEEPSEEK -> ProviderCapabilities(
            jsonObjectWithRepair = true,
            audioTranscriptionMimeTypes = emptySet()
        )
        ProviderId.XAI -> ProviderCapabilities(
            openAiStrictSchema = true,
            jsonObjectWithRepair = true,
            audioTranscriptionMimeTypes = emptySet()
        )
        ProviderId.CUSTOM_OPENAI_COMPAT -> ProviderCapabilities(
            jsonObjectWithRepair = true,
            audioTranscriptionMimeTypes = emptySet()
        )
        ProviderId.FISH_AUDIO,
        ProviderId.ELEVENLABS -> ProviderCapabilities(jsonObjectWithRepair = false)
    }
}

data class LlmMessage(
    val role: String, // "user" or "assistant"
    val content: String
)

enum class SchemaKind {
    ROLEPLAY_TURN,
    PERSONA_BUILDER,
    SPEAKING_HELP,
    FLASHCARD_JUDGE,
    TOEIC_TURN_EVAL,
    IELTS_TURN_EVAL,
    EXAM_SUMMARY,
    TOEIC_AGENDA_GEN,
    PROBE_HELLO,
    WEB_RESEARCH
}

const val WEB_RESEARCH_OPERATION_TYPE = "PERSONA_WEB_RESEARCH"
const val XAI_WEB_RESEARCH_MODEL = "grok-4.20-0309-non-reasoning"
const val GEMINI_WEB_RESEARCH_MODEL = "gemini-3.8-flash"
const val GEMINI_WEB_SEARCH_429_MESSAGE_ZH =
    "Gemini 搜尋被拒：額度用完，或這把金鑰的專案不能用搜尋。請到 Google AI Studio 查看，或改用 Grok 查。"

data class WebSource(
    val url: String,
    val title: String = ""
)

data class WebResearch(
    val notes: String,
    val sources: List<WebSource> = emptyList(),
    val searchEntryPointHtml: String? = null,
    val viewOnly: Boolean = false
)

data class LlmRequest(
    val providerId: ProviderId,
    val modelId: String,
    val systemPolicy: String,
    val userPayload: String,
    val history: List<LlmMessage> = emptyList(),
    val schemaKind: SchemaKind,
    val logicalOperationKey: String,
    val operationType: String,
    val isBackground: Boolean = false,
    val temperature: Double = 0.4
)

data class LlmUsage(
    val inputTokens: Int? = null,
    val cachedTokens: Int? = null,
    val outputTokens: Int? = null,
    val thinkingTokens: Int? = null,
    val audioSeconds: Double? = null,
    val exactCostUsd: Double? = null
)

sealed interface LlmResult<out T> {
    data class Ok<T>(
        val value: T,
        val rawJson: String,
        val usage: LlmUsage,
        val attemptRequestId: String
    ) : LlmResult<T>

    data class Truncated(val message: String, val attemptRequestId: String) : LlmResult<Nothing>
    data class Blocked(val reason: String, val attemptRequestId: String) : LlmResult<Nothing>
    data class RateLimited(
        val retryAfterSeconds: Long?,
        val message: String,
        val attemptRequestId: String,
        val httpStatusCode: Int? = null
    ) : LlmResult<Nothing>
    data class AuthError(
        val message: String,
        val attemptRequestId: String,
        val httpStatusCode: Int? = null
    ) : LlmResult<Nothing>
    data class RedirectBlocked(val message: String, val attemptRequestId: String) : LlmResult<Nothing>
    data class OutcomeUnknown(val message: String, val attemptRequestId: String) : LlmResult<Nothing>
    data class NetworkError(
        val message: String,
        val attemptRequestId: String,
        val httpStatusCode: Int? = null
    ) : LlmResult<Nothing>
    data class SchemaInvalid(val partialReply: String?, val reason: String, val attemptRequestId: String) : LlmResult<Nothing>
}

fun LlmResult<*>.extractHttpStatusCode(): Int? {
    val explicit = when (this) {
        is LlmResult.RateLimited -> httpStatusCode
        is LlmResult.AuthError -> httpStatusCode
        is LlmResult.NetworkError -> httpStatusCode
        else -> null
    }
    if (explicit != null) return explicit
    val msg = when (this) {
        is LlmResult.RateLimited -> message
        is LlmResult.AuthError -> message
        is LlmResult.NetworkError -> message
        else -> return null
    }
    return Regex("""(?:HTTP\s+|\()(\d{3})(?:\)|\b)""").find(msg)?.groupValues?.getOrNull(1)?.toIntOrNull()
}

interface LlmProvider {
    val providerId: ProviderId
    val capabilities: ProviderCapabilities

    suspend fun generateRawStructured(request: LlmRequest, apiKey: String): LlmResult<String>

    suspend fun researchWeb(request: LlmRequest, apiKey: String): LlmResult<WebResearch> =
        LlmResult.AuthError("${providerId.name} 不支援上網查資料", newUuid())

    suspend fun transcribeAudio(
        audioFile: File,
        mimeType: String,
        modelId: String,
        apiKey: String,
        logicalOperationKey: String
    ): LlmResult<String>

    suspend fun listModels(apiKey: String): Result<List<String>>
}

object PricingEstimator {
    // Approximate 2026-11 reference rates per 1M tokens (USD) for soft cost visibility
    fun estimateUsd(provider: ProviderId, modelId: String, usage: LlmUsage): Pair<Double?, Boolean> {
        val inp = usage.inputTokens
        val out = usage.outputTokens
        if (inp == null || out == null) return null to true
        val lower = modelId.lowercase()
        val (inPerM, outPerM) = when (provider) {
            ProviderId.GEMINI -> if ("flash" in lower) 0.15 to 0.60 else 1.25 to 5.00
            ProviderId.OPENAI -> if ("mini" in lower || "nano" in lower) 0.25 to 1.00 else 2.50 to 10.00
            ProviderId.ANTHROPIC -> if ("haiku" in lower) 0.80 to 4.00 else 3.00 to 15.00
            ProviderId.KIMI -> 0.60 to 2.40
            ProviderId.DEEPSEEK, ProviderId.XAI -> return null to true
            ProviderId.CUSTOM_OPENAI_COMPAT -> return 0.0 to false
            ProviderId.FISH_AUDIO, ProviderId.ELEVENLABS -> return null to true
        }
        val cached = (usage.cachedTokens ?: 0).coerceAtMost(inp)
        val uncached = (inp - cached).coerceAtLeast(0)
        val think = usage.thinkingTokens ?: 0
        val cost = (uncached * inPerM + cached * (inPerM * 0.25) + (out + think) * outPerM) / 1_000_000.0
        return cost to false
    }
}
