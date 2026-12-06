package com.englishcoach.app.core.llm

import android.util.Log
import com.englishcoach.app.core.model.ProviderId
import com.englishcoach.app.core.model.newUuid
import com.englishcoach.app.core.security.OriginAuthorizationException
import com.englishcoach.app.core.security.RedirectBlockedException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull

const val MISSING_MODEL_PROMPT_ZH = "請先到『設定與金鑰』測試連線並選擇模型"
const val GEMINI_HYDROGEN_MODEL = "gemini-4-hydrogen"

val CHAT_LLM_PROVIDERS: Set<ProviderId> = setOf(
    ProviderId.GEMINI,
    ProviderId.OPENAI,
    ProviderId.ANTHROPIC,
    ProviderId.KIMI,
    ProviderId.DEEPSEEK,
    ProviderId.XAI
)

fun ProviderId.displayLabel(): String = when (this) {
    ProviderId.GEMINI -> "Gemini"
    ProviderId.OPENAI -> "OpenAI"
    ProviderId.ANTHROPIC -> "Claude"
    ProviderId.KIMI -> "Kimi"
    ProviderId.DEEPSEEK -> "DeepSeek"
    ProviderId.XAI -> "Grok"
    ProviderId.FISH_AUDIO -> "Fish Audio"
    ProviderId.ELEVENLABS -> "ElevenLabs"
    ProviderId.CUSTOM_OPENAI_COMPAT -> "Custom OpenAI"
}

fun validateSingleApiKeyInput(rawKey: String): Result<String> {
    val cleaned = rawKey.trim()
    val skCount = Regex("sk-", RegexOption.IGNORE_CASE).findAll(cleaned).count()
    val xaiCount = Regex("xai-", RegexOption.IGNORE_CASE).findAll(cleaned).count()
    if (skCount >= 2 || xaiCount >= 2) {
        return Result.failure(IllegalArgumentException("看起來貼了兩把金鑰，請只貼一把"))
    }
    return Result.success(cleaned)
}

private val NON_CHAT_KEYWORDS = listOf(
    "embed",
    "embedding",
    "tts",
    "image",
    "imagen",
    "veo",
    "vision-only",
    "audio",
    "live",
    "realtime",
    "transcribe",
    "whisper",
    "dall-e",
    "moderation",
    "search",
    "computer-use",
    "robotics",
    "aqa",
    "learnlm",
    "gemma"
)

private val XAI_EXCLUDED_KEYWORDS = listOf(
    "imagine",
    "video",
    "code",
    "build"
)

private val HIGH_OR_EXP_KEYWORDS = listOf(
    "pro",
    "ultra",
    "opus",
    "exp",
    "experimental"
)

private fun seriesKey(id: String): String {
    var s = id.lowercase().trim()
    s = s.replace(Regex("""[-_]?preview"""), "")
    repeat(2) {
        s = s.replace(Regex("""-(?:latest|20\d{2}-\d{2}-\d{2}|20\d{6}|\d{2}-\d{2}|\d{3,4})$"""), "")
    }
    return s.trim('-', '_')
}

private fun extractVersion(id: String): Pair<Int, Int> {
    val cleaned = id.lowercase()
        .replace(Regex("""-(?:20\d{2}-\d{2}-\d{2}|20\d{6}|\d{2}-\d{2}|\d{3,4}|\d+k)(?=-|$)"""), "")

    Regex("""(\d+)\.(\d+)""").find(cleaned)?.let { m ->
        return (m.groupValues[1].toIntOrNull() ?: 0) to (m.groupValues[2].toIntOrNull() ?: 0)
    }
    Regex("""(?:^|-)(\d+)-(\d+)(?:-|$)""").find(cleaned)?.let { m ->
        return (m.groupValues[1].toIntOrNull() ?: 0) to (m.groupValues[2].toIntOrNull() ?: 0)
    }
    Regex("""(?:gemini-|gpt-|kimi-k|deepseek-v?|grok-|moonshot-v|claude-(?:haiku-|sonnet-|opus-)?|^o)(\d+)""").find(cleaned)?.let { m ->
        return (m.groupValues[1].toIntOrNull() ?: 0) to 0
    }
    return 0 to 0
}

private fun preferredBucket(provider: ProviderId, lower: String): Int = when (provider) {
    ProviderId.GEMINI -> if ("flash-lite" in lower || "flash" in lower) 0 else 1
    ProviderId.OPENAI -> if ("mini" in lower || "nano" in lower) 0 else 1
    ProviderId.ANTHROPIC -> if ("haiku" in lower || "sonnet" in lower) 0 else 1
    ProviderId.DEEPSEEK -> if ("flash" in lower) 0 else 1
    ProviderId.XAI -> if ("fast" in lower || "mini" in lower) 0 else 1
    ProviderId.KIMI,
    ProviderId.CUSTOM_OPENAI_COMPAT,
    ProviderId.FISH_AUDIO,
    ProviderId.ELEVENLABS -> 0
}

private fun subTierRank(provider: ProviderId, lower: String): Int = when (provider) {
    ProviderId.GEMINI -> when {
        "flash-lite" in lower -> 0
        "flash" in lower -> 1
        else -> 2
    }
    ProviderId.OPENAI -> when {
        "mini" in lower -> 0
        "nano" in lower -> 1
        else -> 2
    }
    ProviderId.ANTHROPIC -> when {
        "haiku" in lower -> 0
        "sonnet" in lower -> 1
        else -> 2
    }
    ProviderId.DEEPSEEK -> if ("flash" in lower) 0 else 1
    ProviderId.XAI -> when {
        "non-reasoning" in lower -> 0
        "reasoning" in lower -> 2
        else -> 1
    }
    else -> 0
}

/**
 * Filters raw provider model IDs down to affordable/fast conversational practice models
 * and sorts them with preferred series + highest version first.
 */
fun filterPracticeModels(provider: ProviderId, ids: List<String>): List<String> {
    val normalized = ids.asSequence()
        .map { it.trim() }
        .filter { it.isNotBlank() }
        .distinct()
        .toList()

    val nonChat = normalized.filter { id ->
        val lower = id.lowercase()
        NON_CHAT_KEYWORDS.none { kw -> kw in lower } &&
            (provider != ProviderId.XAI || XAI_EXCLUDED_KEYWORDS.none { kw -> kw in lower })
    }

    val withoutHighOrExp = nonChat.filter { id ->
        val lower = id.lowercase()
        HIGH_OR_EXP_KEYWORDS.none { kw -> kw in lower } &&
            (provider != ProviderId.KIMI || "code" !in lower)
    }

    val nonPreviewSeries = withoutHighOrExp
        .filter { "preview" !in it.lowercase() }
        .map(::seriesKey)
        .toSet()

    val strict = withoutHighOrExp.filter { id ->
        "preview" !in id.lowercase() || seriesKey(id) !in nonPreviewSeries
    }

    val pool = strict.ifEmpty { nonChat }

    return pool.sortedWith(
        compareBy<String>(
            { preferredBucket(provider, it.lowercase()) },
            { -extractVersion(it).first },
            { -extractVersion(it).second },
            { subTierRank(provider, it.lowercase()) },
            { if ("preview" !in it.lowercase()) 0 else 1 },
            { it.lowercase() }
        )
    )
}

fun selectProbeCandidates(
    provider: ProviderId,
    rawModels: List<String>,
    maxCandidates: Int = 8
): List<String> {
    val base = filterPracticeModels(provider, rawModels).take(maxCandidates)
    if (provider != ProviderId.GEMINI) return base
    val hydrogenFromRaw = rawModels.asSequence()
        .map { it.trim() }
        .firstOrNull { it.equals(GEMINI_HYDROGEN_MODEL, ignoreCase = true) }
        ?: return base
    return if (base.any { it.equals(GEMINI_HYDROGEN_MODEL, ignoreCase = true) }) {
        base
    } else {
        base + hydrogenFromRaw
    }
}

internal enum class ProbeSkipCategory {
    OVERLOAD_OR_TIMEOUT,
    QUOTA_OR_RATE_LIMIT,
    UNSUPPORTED_MODEL,
    OTHER_FAILURE
}

internal fun classifyProbeFailure(res: LlmResult<String>?): ProbeSkipCategory {
    if (res == null || res is LlmResult.OutcomeUnknown) {
        return ProbeSkipCategory.OVERLOAD_OR_TIMEOUT
    }
    val code = res.extractHttpStatusCode()
    return when {
        code == 503 || code == 529 -> ProbeSkipCategory.OVERLOAD_OR_TIMEOUT
        code == 429 || (res is LlmResult.RateLimited && code == null) -> ProbeSkipCategory.QUOTA_OR_RATE_LIMIT
        code == 404 || code == 400 -> ProbeSkipCategory.UNSUPPORTED_MODEL
        else -> ProbeSkipCategory.OTHER_FAILURE
    }
}

private fun formatSkipBreakdown(counts: Map<ProbeSkipCategory, Int>): String = buildList {
    counts[ProbeSkipCategory.OVERLOAD_OR_TIMEOUT]?.takeIf { it > 0 }?.let { add("${it} 個過載") }
    counts[ProbeSkipCategory.QUOTA_OR_RATE_LIMIT]?.takeIf { it > 0 }?.let { add("${it} 個額度用完") }
    counts[ProbeSkipCategory.UNSUPPORTED_MODEL]?.takeIf { it > 0 }?.let { add("${it} 個不支援") }
    counts[ProbeSkipCategory.OTHER_FAILURE]?.takeIf { it > 0 }?.let { add("${it} 個其他錯誤") }
}.joinToString("、")

data class ProbeModelsOutcome(
    val availableModels: List<String>,
    val statusMessageZh: String,
    val autoSelectedModel: String? = null,
    val syncGeminiExamAudioModel: String? = null
)

class PracticeModelProber(
    private val executor: LlmRequestExecutor
) {
    suspend fun probeAvailableModels(
        provider: LlmProvider,
        apiKey: String,
        currentActiveProvider: ProviderId,
        currentActiveModel: String,
        currentExamAudioModel: String,
        maxCandidates: Int = 8,
        maxConcurrency: Int = 4,
        perModelTimeoutMs: Long = 25_000L
    ): ProbeModelsOutcome {
        val listResult = provider.listModels(apiKey)
        if (listResult.isFailure) {
            val err = listResult.exceptionOrNull()
            runCatching { Log.w("PracticeModelProber", "listModels failed for ${provider.providerId}", err) }
            val friendly = when {
                err is OriginAuthorizationException || err is RedirectBlockedException ->
                    "❌ 連線遭安全規則攔截，請檢查端點與授權"
                err?.message?.contains("401") == true || err?.message?.contains("403") == true ->
                    "❌ 金鑰無效，請重新輸入"
                err?.message?.contains("429") == true ->
                    "❌ 免費額度用完或請求太頻繁，請稍後再試或換模型"
                err?.message?.contains("503") == true || err?.message?.contains("529") == true ->
                    if (provider.providerId == ProviderId.GEMINI) "❌ Google 目前過載，請稍候再試"
                    else "❌ 伺服器目前過載，請稍候再試"
                else ->
                    "❌ 連不上伺服器"
            }
            return ProbeModelsOutcome(emptyList(), friendly)
        }

        val candidates = selectProbeCandidates(provider.providerId, listResult.getOrDefault(emptyList()), maxCandidates)
        if (candidates.isEmpty()) {
            return ProbeModelsOutcome(emptyList(), "❌ 找不到適合口說練習的模型")
        }

        val sem = Semaphore(maxConcurrency.coerceAtLeast(1))
        val results: List<Pair<String, LlmResult<String>?>> = coroutineScope {
            candidates.map { modelId ->
                async {
                    sem.withPermit {
                        val res = withTimeoutOrNull(perModelTimeoutMs) {
                            executor.executeWithLedger(
                                provider = provider,
                                request = LlmRequest(
                                    providerId = provider.providerId,
                                    modelId = modelId,
                                    systemPolicy = "Reply ONLY with JSON matching {\"ok\":true,\"message\":\"ready\"}.",
                                    userPayload = "ping",
                                    schemaKind = SchemaKind.PROBE_HELLO,
                                    logicalOperationKey = "probe:${provider.providerId.name}:$modelId:${newUuid()}",
                                    operationType = "CONNECTION_PROBE"
                                ),
                                apiKey = apiKey
                            )
                        }
                        if (res !is LlmResult.Ok) {
                            runCatching {
                                Log.w("PracticeModelProber", "Model probe failed [$modelId]: $res")
                            }
                        }
                        modelId to res
                    }
                }
            }.awaitAll()
        }

        val rawWorking = results.filter { it.second is LlmResult.Ok }.map { it.first }
        val failedResults = results.filter { it.second !is LlmResult.Ok }
        val skippedCount = failedResults.size
        val skipCounts = failedResults.groupingBy { classifyProbeFailure(it.second) }.eachCount()
        val nonZeroCategories = skipCounts.filterValues { it > 0 }.keys

        if (rawWorking.isEmpty()) {
            val failures = failedResults.mapNotNull { it.second }
            val httpCodes = failures.mapNotNull { it.extractHttpStatusCode() }
            val msg = when {
                failures.any { it is LlmResult.AuthError } -> "❌ 金鑰無效，請重新輸入"
                failures.any { it is LlmResult.RedirectBlocked } -> "❌ 連線遭安全規則攔截"
                httpCodes.isNotEmpty() && httpCodes.size == failedResults.size && httpCodes.all { it == 400 } ->
                    "❌ 模型拒絕了請求參數（HTTP 400），請回報給開發者"
                nonZeroCategories == setOf(ProbeSkipCategory.OVERLOAD_OR_TIMEOUT) ->
                    if (provider.providerId == ProviderId.GEMINI) {
                        "❌ Google 目前過載，請稍候再試"
                    } else {
                        "❌ 伺服器目前過載或回應逾時，請稍候再試"
                    }
                nonZeroCategories == setOf(ProbeSkipCategory.QUOTA_OR_RATE_LIMIT) ->
                    "❌ 免費額度用完或請求太頻繁，請稍後再試或換模型"
                nonZeroCategories.size >= 2 -> {
                    val breakdown = formatSkipBreakdown(skipCounts)
                    if (ProbeSkipCategory.QUOTA_OR_RATE_LIMIT in nonZeroCategories) {
                        "❌ 沒有可用模型（已略過 $skippedCount 個無法使用的模型：$breakdown；免費額度用完或請求太頻繁，請稍後再試或換模型）"
                    } else {
                        "❌ 沒有可用模型（已略過 $skippedCount 個無法使用的模型：$breakdown）"
                    }
                }
                nonZeroCategories == setOf(ProbeSkipCategory.UNSUPPORTED_MODEL) ->
                    "❌ 找不到支援對話的模型（已略過 $skippedCount 個不支援的模型）"
                httpCodes.isNotEmpty() ->
                    "❌ 伺服器回應錯誤（HTTP ${httpCodes.first()}），已略過 $skippedCount 個無法使用的模型"
                failures.isNotEmpty() && failures.all { it is LlmResult.SchemaInvalid || it is LlmResult.Truncated || it is LlmResult.Blocked } ->
                    "❌ 模型回應格式異常（已略過 $skippedCount 個無法使用的模型）"
                else -> "❌ 連不上伺服器（已略過 $skippedCount 個無法使用的模型）"
            }
            return ProbeModelsOutcome(emptyList(), msg)
        }

        val orderedWorking = if (provider.providerId == ProviderId.GEMINI) {
            val (hydrogen, others) = rawWorking.partition { it.equals(GEMINI_HYDROGEN_MODEL, ignoreCase = true) }
            hydrogen + others
        } else {
            rawWorking
        }
        val defaultWorking = rawWorking.firstOrNull { !it.equals(GEMINI_HYDROGEN_MODEL, ignoreCase = true) }
            ?: rawWorking.first()
        val isActiveTab = currentActiveProvider == provider.providerId
        val oldMissing = isActiveTab && currentActiveModel.isNotBlank() && currentActiveModel !in orderedWorking
        val needInitialSelect = isActiveTab && currentActiveModel.isBlank()
        val autoSelectedModel = if (oldMissing || needInitialSelect) defaultWorking else null

        val effectiveModelForTab = autoSelectedModel ?: currentActiveModel.takeIf { it in orderedWorking } ?: defaultWorking
        val syncExamAudio = if (provider.providerId == ProviderId.GEMINI &&
            (currentExamAudioModel.isBlank() || currentExamAudioModel !in orderedWorking)
        ) {
            effectiveModelForTab
        } else {
            null
        }

        val status = buildString {
            append("✅ 找到 ${orderedWorking.size} 個可用模型")
            if (skippedCount > 0) {
                val reasonSuffix = when {
                    nonZeroCategories.size >= 2 -> formatSkipBreakdown(skipCounts)
                    ProbeSkipCategory.OVERLOAD_OR_TIMEOUT in nonZeroCategories ->
                        if (provider.providerId == ProviderId.GEMINI) "Google 目前過載" else "伺服器過載或逾時"
                    ProbeSkipCategory.QUOTA_OR_RATE_LIMIT in nonZeroCategories ->
                        "免費額度用完或請求太頻繁，請稍後再試或換模型"
                    ProbeSkipCategory.UNSUPPORTED_MODEL in nonZeroCategories -> "不支援"
                    else -> "連線或回應異常"
                }
                append("（已略過 $skippedCount 個無法使用的模型：$reasonSuffix）")
            }
            if (oldMissing) {
                append("。原本的模型 $currentActiveModel 已無法使用，已改為 $defaultWorking")
            }
        }

        return ProbeModelsOutcome(
            availableModels = orderedWorking,
            statusMessageZh = status,
            autoSelectedModel = autoSelectedModel,
            syncGeminiExamAudioModel = syncExamAudio
        )
    }
}
