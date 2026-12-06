package com.englishcoach.app.core.domain

import android.util.Log
import com.englishcoach.app.core.llm.LlmResult
import com.englishcoach.app.core.llm.MISSING_MODEL_PROMPT_ZH
import com.englishcoach.app.core.llm.extractHttpStatusCode
import com.englishcoach.app.core.model.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

enum class EvalFailCode(val messageZh: String) {
    MISSING_CORRECTED_TEXT("AI 沒有給修正後的句子"),
    MALFORMED_EVAL_RESPONSE("AI 回傳的批改格式不完整"),
    MALFORMED_TURN_RESPONSE("AI 回傳的內容格式無法讀取"),
    EMPTY_ROLEPLAY_REPLY("AI 沒有回傳角色台詞"),
    SAFETY_FILTERED("內容觸發安全過濾，無法完成批改"),
    QUOTA_OR_RATE_LIMITED("免費額度用完或請求太頻繁，請稍後再試"),
    SERVER_OVERLOADED("AI 伺服器目前過載，請稍後再試"),
    REQUEST_TIMEOUT("等待 AI 回應逾時，請稍後再試"),
    RESPONSE_TRUNCATED("AI 回應被截斷，沒有完整寫完"),
    AUTH_INVALID("API 金鑰無效或沒有權限，請到設定頁檢查"),
    NETWORK_ERROR("網路連線失敗，請檢查網路後再試"),
    REDIRECT_BLOCKED("連線被安全規則攔截")
}

object EvalFailureMessages {
    fun fromLlmResult(res: LlmResult<*>): String = when (res) {
        is LlmResult.Ok -> ""
        is LlmResult.AuthError -> if (res.message == MISSING_MODEL_PROMPT_ZH) {
            res.message
        } else {
            EvalFailCode.AUTH_INVALID.messageZh
        }
        is LlmResult.RateLimited -> {
            val code = res.extractHttpStatusCode()
            if (code == 503 || code == 529) {
                EvalFailCode.SERVER_OVERLOADED.messageZh
            } else {
                EvalFailCode.QUOTA_OR_RATE_LIMITED.messageZh
            }
        }
        is LlmResult.OutcomeUnknown -> EvalFailCode.REQUEST_TIMEOUT.messageZh
        is LlmResult.Truncated -> EvalFailCode.RESPONSE_TRUNCATED.messageZh
        is LlmResult.Blocked -> EvalFailCode.SAFETY_FILTERED.messageZh
        is LlmResult.RedirectBlocked -> EvalFailCode.REDIRECT_BLOCKED.messageZh
        is LlmResult.SchemaInvalid -> EvalFailCode.MALFORMED_EVAL_RESPONSE.messageZh
        is LlmResult.NetworkError -> when (res.extractHttpStatusCode()) {
            429 -> EvalFailCode.QUOTA_OR_RATE_LIMITED.messageZh
            503, 529 -> EvalFailCode.SERVER_OVERLOADED.messageZh
            else -> EvalFailCode.NETWORK_ERROR.messageZh
        }
    }
}

fun normalizeSentenceForComparison(raw: String): String = raw
    .replace('\u2018', '\'')
    .replace('\u2019', '\'')
    .replace('\u201c', '"')
    .replace('\u201d', '"')
    .trim()
    .replace(Regex("""\s+"""), " ")
    .replace(Regex("""[\s.!?。！？]+$"""), "")
    .trim()
    .lowercase()

fun isSameNormalizedSentence(a: String, b: String): Boolean =
    a.isNotBlank() && b.isNotBlank() &&
        normalizeSentenceForComparison(a) == normalizeSentenceForComparison(b)

sealed interface RoleplayValidationResult {
    data class Valid(
        val payload: RoleplayTurnPayload,
        val verifiedMissionIds: List<String>,
        val wordDiffs: List<DiffSegment>
    ) : RoleplayValidationResult

    data class PartialEvalFailed(
        val roleplayReply: String,
        val reason: String,
        val verifiedMissionIds: List<String> = emptyList()
    ) : RoleplayValidationResult

    data class Failed(val reason: String) : RoleplayValidationResult
}

data class DiffSegment(
    val text: String,
    val kind: DiffKind
)

enum class DiffKind {
    UNCHANGED,
    REMOVED,
    ADDED
}

object TextDiffEngine {
    fun computeWordDiff(original: String, corrected: String): List<DiffSegment> {
        if (corrected.isBlank() || original.trim().equals(corrected.trim(), ignoreCase = true)) {
            return listOf(DiffSegment(original, DiffKind.UNCHANGED))
        }
        val a = original.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        val b = corrected.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        val dp = Array(a.size + 1) { IntArray(b.size + 1) }
        for (i in a.indices.reversed()) {
            for (j in b.indices.reversed()) {
                dp[i][j] = if (a[i].equals(b[j], ignoreCase = true)) {
                    dp[i + 1][j + 1] + 1
                } else {
                    maxOf(dp[i + 1][j], dp[i][j + 1])
                }
            }
        }
        val out = mutableListOf<DiffSegment>()
        var i = 0
        var j = 0
        while (i < a.size && j < b.size) {
            when {
                a[i].equals(b[j], ignoreCase = true) -> {
                    out += DiffSegment(b[j], DiffKind.UNCHANGED); i++; j++
                }
                dp[i + 1][j] >= dp[i][j + 1] -> {
                    out += DiffSegment(a[i], DiffKind.REMOVED); i++
                }
                else -> {
                    out += DiffSegment(b[j], DiffKind.ADDED); j++
                }
            }
        }
        while (i < a.size) out += DiffSegment(a[i++], DiffKind.REMOVED)
        while (j < b.size) out += DiffSegment(b[j++], DiffKind.ADDED)
        return out
    }
}

class RoleplayTurnValidator {
    @Serializable
    private data class EvaluationWrapperDto(val evaluation: TurnEvaluation)

    @Serializable
    private data class SalvageMissionsDto(val completedMissions: List<MissionClaim> = emptyList())

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = false
        coerceInputValues = false
    }

    private val grammarIssueTypes = setOf(
        IssueType.GRAMMAR,
        IssueType.TENSE,
        IssueType.WORD_ORDER,
        IssueType.ARTICLE,
        IssueType.PLURALITY,
        IssueType.PREPOSITION,
        IssueType.INCOMPLETE_SENTENCE
    )

    fun validate(
        rawJson: String,
        userOriginalText: String,
        activeScenarioMissionIds: Set<String>,
        recentUserUtterances: List<String> = listOf(userOriginalText)
    ): RoleplayValidationResult {
        val cleaned = extractJsonObject(rawJson)
        val payload = runCatching { json.decodeFromString<RoleplayTurnPayload>(cleaned) }.getOrNull()
        if (payload == null) {
            val salvageReply = extractRoleplayReplyFallback(cleaned)
            return if (!salvageReply.isNullOrBlank()) {
                val salvagedClaims = runCatching {
                    json.decodeFromString<SalvageMissionsDto>(cleaned).completedMissions
                }.getOrDefault(emptyList())
                val salvagedMissions = verifyMissionClaims(
                    claims = salvagedClaims,
                    evalStatus = null,
                    userOriginalText = userOriginalText,
                    activeScenarioMissionIds = activeScenarioMissionIds,
                    recentUserUtterances = recentUserUtterances
                )
                RoleplayValidationResult.PartialEvalFailed(
                    roleplayReply = salvageReply,
                    reason = EvalFailCode.MALFORMED_EVAL_RESPONSE.messageZh,
                    verifiedMissionIds = salvagedMissions
                )
            } else {
                RoleplayValidationResult.Failed(EvalFailCode.MALFORMED_TURN_RESPONSE.messageZh)
            }
        }
        return validatePayload(payload, userOriginalText, activeScenarioMissionIds, recentUserUtterances)
    }

    fun validateEvaluationRepair(
        rawJson: String,
        preservedRoleplayReply: String,
        userOriginalText: String,
        preservedVerifiedMissionIds: List<String> = emptyList()
    ): RoleplayValidationResult {
        val cleaned = extractJsonObject(rawJson)
        val eval = runCatching { json.decodeFromString<RoleplayTurnPayload>(cleaned).evaluation }.getOrNull()
            ?: runCatching { json.decodeFromString<EvaluationWrapperDto>(cleaned).evaluation }.getOrNull()
            ?: runCatching { json.decodeFromString<TurnEvaluation>(cleaned) }.getOrNull()
            ?: return RoleplayValidationResult.PartialEvalFailed(
                roleplayReply = preservedRoleplayReply,
                reason = EvalFailCode.MALFORMED_EVAL_RESPONSE.messageZh,
                verifiedMissionIds = preservedVerifiedMissionIds
            )

        val synthesized = RoleplayTurnPayload(
            roleplayReply = preservedRoleplayReply,
            completedMissions = emptyList(),
            evaluation = eval
        )
        return when (
            val validated = validatePayload(
                payload = synthesized,
                userOriginalText = userOriginalText,
                activeScenarioMissionIds = emptySet(),
                recentUserUtterances = listOf(userOriginalText)
            )
        ) {
            is RoleplayValidationResult.Valid -> {
                val finalStatus = validated.payload.evaluation.status
                val adoptedMissions = if (finalStatus == EvalStatus.NOT_ENGLISH || finalStatus == EvalStatus.ASR_SUSPECT) {
                    emptyList()
                } else {
                    preservedVerifiedMissionIds
                }
                validated.copy(verifiedMissionIds = adoptedMissions)
            }
            is RoleplayValidationResult.PartialEvalFailed ->
                validated.copy(verifiedMissionIds = preservedVerifiedMissionIds)
            is RoleplayValidationResult.Failed -> validated
        }
    }

    private fun validatePayload(
        payload: RoleplayTurnPayload,
        userOriginalText: String,
        activeScenarioMissionIds: Set<String>,
        recentUserUtterances: List<String>
    ): RoleplayValidationResult {
        if (payload.roleplayReply.isBlank()) {
            return RoleplayValidationResult.Failed(EvalFailCode.EMPTY_ROLEPLAY_REPLY.messageZh)
        }

        val rawEval = payload.evaluation
        val coercedIssues = rawEval.issues.map { issue ->
            val coercedType = if (issue.type == IssueType.UNKNOWN_ENUM) IssueType.OTHER else issue.type
            val coercedSeverity = issue.severity.coerceIn(1, 3)
            val coercedSpan = coerceSpanOrClear(issue.span, userOriginalText)
            issue.copy(span = coercedSpan, type = coercedType, severity = coercedSeverity)
        }

        val hasCorrection = rawEval.correctedText.isNotBlank() &&
            !isSameNormalizedSentence(rawEval.correctedText, userOriginalText)
        val coercedStatus = when {
            rawEval.status == EvalStatus.UNKNOWN_ENUM -> {
                if (hasCorrection) {
                    if (coercedIssues.any { it.type in grammarIssueTypes }) {
                        EvalStatus.GRAMMAR_ERROR
                    } else {
                        EvalStatus.UNNATURAL
                    }
                } else {
                    EvalStatus.NATURAL
                }
            }
            rawEval.status == EvalStatus.TOO_SHORT && isCompleteValidShortReply(userOriginalText) -> EvalStatus.NATURAL
            else -> rawEval.status
        }

        val coercedEval = rawEval.copy(
            status = coercedStatus,
            issues = coercedIssues
        )
        val coercedPayload = payload.copy(evaluation = coercedEval)

        val verifiedMissions = verifyMissionClaims(
            claims = coercedPayload.completedMissions,
            evalStatus = coercedEval.status,
            userOriginalText = userOriginalText,
            activeScenarioMissionIds = activeScenarioMissionIds,
            recentUserUtterances = recentUserUtterances
        )

        if ((coercedEval.status == EvalStatus.UNNATURAL || coercedEval.status == EvalStatus.GRAMMAR_ERROR) &&
            coercedEval.correctedText.isBlank()
        ) {
            return RoleplayValidationResult.PartialEvalFailed(
                roleplayReply = coercedPayload.roleplayReply,
                reason = EvalFailCode.MISSING_CORRECTED_TEXT.messageZh,
                verifiedMissionIds = verifiedMissions
            )
        }

        val diffs = TextDiffEngine.computeWordDiff(userOriginalText, coercedEval.correctedText)
        return RoleplayValidationResult.Valid(coercedPayload, verifiedMissions, diffs)
    }

    private fun verifyMissionClaims(
        claims: List<MissionClaim>,
        evalStatus: EvalStatus?,
        userOriginalText: String,
        activeScenarioMissionIds: Set<String>,
        recentUserUtterances: List<String>
    ): List<String> {
        if (claims.isEmpty() || activeScenarioMissionIds.isEmpty()) return emptyList()
        if (evalStatus == EvalStatus.NOT_ENGLISH || evalStatus == EvalStatus.ASR_SUSPECT) {
            return emptyList()
        }
        val allUtterances = (recentUserUtterances + userOriginalText)
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinct()
        val candidateNorms = (allUtterances + allUtterances.joinToString(" "))
            .map(::normalizeForMissionEvidence)
            .filter { it.isNotBlank() }

        return claims.mapNotNull { claim ->
            val validId = claim.missionId in activeScenarioMissionIds
            val evidence = claim.missionEvidenceSpan.trim()
            val matched = evidence.length >= 2 && matchesMissionEvidence(evidence, candidateNorms)
            if (validId && matched) {
                claim.missionId
            } else {
                if (validId) {
                    runCatching {
                        Log.w(
                            "RoleplayMission",
                            "Rejected mission claim id=${claim.missionId} evidence='${claim.missionEvidenceSpan}' current='$userOriginalText'"
                        )
                    }
                }
                null
            }
        }.distinct()
    }

    private fun coerceSpanOrClear(rawSpan: String, userOriginalText: String): String {
        val trimmed = rawSpan.trim()
        if (trimmed.isBlank()) return ""
        if (userOriginalText.contains(trimmed, ignoreCase = true)) return trimmed
        val normSpan = normalizeForMissionEvidence(trimmed)
        val normUser = normalizeForMissionEvidence(userOriginalText)
        return if (normSpan.isNotBlank() && normUser.contains(normSpan)) trimmed else ""
    }

    internal fun matchesMissionEvidence(evidenceSpan: String, normalizedCandidates: List<String>): Boolean {
        val normEv = normalizeForMissionEvidence(evidenceSpan)
        if (normEv.length < 2) return false
        val evWords = normEv.split(' ').filter { it.isNotBlank() }
        return normalizedCandidates.any { cand ->
            if (cand.contains(normEv)) return@any true
            if (evWords.size >= 2) {
                val candWords = cand.split(' ').filter { it.isNotBlank() }.toSet()
                val overlap = evWords.count { it in candWords }
                overlap.toDouble() / evWords.size.toDouble() >= 0.60
            } else {
                false
            }
        }
    }

    internal fun normalizeForMissionEvidence(raw: String): String {
        var s = raw.lowercase().replace('\u2019', '\'').trim()
        val contractions = listOf(
            "\\bi'm\\b" to "i am",
            "\\bi'd\\b" to "i would",
            "\\bi'll\\b" to "i will",
            "\\bi've\\b" to "i have",
            "\\byou're\\b" to "you are",
            "\\byou'd\\b" to "you would",
            "\\byou'll\\b" to "you will",
            "\\byou've\\b" to "you have",
            "\\bwe're\\b" to "we are",
            "\\bwe'd\\b" to "we would",
            "\\bwe'll\\b" to "we will",
            "\\bwe've\\b" to "we have",
            "\\bthey're\\b" to "they are",
            "\\bthey'd\\b" to "they would",
            "\\bthey'll\\b" to "they will",
            "\\bthey've\\b" to "they have",
            "\\bhe's\\b" to "he is",
            "\\bshe's\\b" to "she is",
            "\\bit's\\b" to "it is",
            "\\bthat's\\b" to "that is",
            "\\bthere's\\b" to "there is",
            "\\bwhat's\\b" to "what is",
            "\\blet's\\b" to "let us",
            "\\bdon't\\b" to "do not",
            "\\bdoesn't\\b" to "does not",
            "\\bdidn't\\b" to "did not",
            "\\bcan't\\b" to "cannot",
            "\\bcouldn't\\b" to "could not",
            "\\bwon't\\b" to "will not",
            "\\bwouldn't\\b" to "would not",
            "\\bshouldn't\\b" to "should not",
            "\\bisn't\\b" to "is not",
            "\\baren't\\b" to "are not",
            "\\bwasn't\\b" to "was not",
            "\\bweren't\\b" to "were not",
            "\\bhaven't\\b" to "have not",
            "\\bhasn't\\b" to "has not"
        )
        for ((pattern, repl) in contractions) {
            s = s.replace(Regex(pattern), repl)
        }
        s = s.replace(Regex("""[^a-z0-9\s]"""), " ")
        return s.replace(Regex("""\s+"""), " ").trim()
    }

    private fun isCompleteValidShortReply(text: String): Boolean {
        val norm = text.trim().lowercase().removeSuffix(".").removeSuffix("!")
        val validShort = setOf(
            "yes", "no", "sure", "okay", "ok", "i do", "i did", "i am", "i will",
            "i can", "of course", "no problem", "sounds good", "got it", "thank you", "thanks"
        )
        return norm in validShort
    }

    private fun extractJsonObject(raw: String): String {
        val trimmed = raw.trim()
        val start = trimmed.indexOf('{')
        val end = trimmed.lastIndexOf('}')
        return if (start >= 0 && end > start) trimmed.substring(start, end + 1) else trimmed
    }

    private fun extractRoleplayReplyFallback(raw: String): String? {
        val regex = Regex(""""roleplayReply"\s*:\s*"((?:\\.|[^"\\])*)"""")
        val match = regex.find(raw) ?: return null
        return match.groupValues[1].replace("\\\"", "\"").replace("\\n", "\n")
    }
}
