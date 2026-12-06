package com.englishcoach.app.core.domain

import com.englishcoach.app.core.data.CoachStore
import com.englishcoach.app.core.llm.LlmProvider
import com.englishcoach.app.core.llm.LlmRequest
import com.englishcoach.app.core.llm.LlmRequestExecutor
import com.englishcoach.app.core.llm.LlmResult
import com.englishcoach.app.core.llm.SchemaKind
import com.englishcoach.app.core.model.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.math.roundToLong

object Sm2Scheduler {
    const val DAY_MS = 24L * 60L * 60L * 1000L

    fun applyOutcome(
        card: MistakeCard,
        outcome: FlashcardOutcome,
        nowEpochMs: Long
    ): MistakeCard {
        return when (outcome) {
            // MEANING_OK_RETRY_TARGET & PENDING_VERIFICATION neither advance nor penalize SM-2!
            FlashcardOutcome.MEANING_OK_RETRY_TARGET,
            FlashcardOutcome.PENDING_VERIFICATION -> card

            FlashcardOutcome.INCORRECT -> card.copy(
                sm2Repetitions = 0,
                sm2IntervalDays = 1,
                sm2EaseFactor = (card.sm2EaseFactor - 0.2).coerceAtLeast(1.3),
                dueAtEpochMs = nowEpochMs + DAY_MS,
                updatedAtEpochMs = nowEpochMs
            )

            FlashcardOutcome.TARGET_MASTERED -> {
                val nextRep = card.sm2Repetitions + 1
                val nextInterval = when (nextRep) {
                    1 -> 1
                    2 -> 6
                    else -> (card.sm2IntervalDays * card.sm2EaseFactor).roundToLong().toInt().coerceAtLeast(1)
                }
                val q = 4
                val nextEf = (card.sm2EaseFactor + (0.1 - (5 - q) * (0.08 + (5 - q) * 0.02))).coerceAtLeast(1.3)
                card.copy(
                    sm2Repetitions = nextRep,
                    sm2IntervalDays = nextInterval,
                    sm2EaseFactor = nextEf,
                    dueAtEpochMs = nowEpochMs + nextInterval * DAY_MS,
                    updatedAtEpochMs = nowEpochMs
                )
            }
        }
    }

    /**
     * Returns today's review queue capped by dailyCap WITHOUT mutating overdue cards' dueAtEpochMs.
     */
    fun selectDueQueue(cards: List<MistakeCard>, nowEpochMs: Long, dailyCap: Int = 15): List<MistakeCard> {
        return cards.filter { it.dueAtEpochMs <= nowEpochMs }
            .sortedBy { it.dueAtEpochMs }
            .take(dailyCap)
    }
}

object MistakeAdmissionPolicy {
    fun shouldAdmit(status: EvalStatus, isStyleOnlyPreference: Boolean = false): Boolean {
        if (isStyleOnlyPreference) return false
        return status == EvalStatus.GRAMMAR_ERROR || status == EvalStatus.UNNATURAL
    }

    fun shouldAdmit(eval: TurnEvaluation, isStyleOnlyPreference: Boolean = false): Boolean {
        if (isStyleOnlyPreference) return false
        if (eval.isRegisterOnlyUnnatural()) return false
        return shouldAdmit(eval.status, isStyleOnlyPreference = false)
    }
}

data class FlashcardGradeResult(
    val outcome: FlashcardOutcome,
    val feedbackZh: String,
    val usedLocalExactMatch: Boolean,
    val isFreePractice: Boolean = false
)

class FlashcardGrader(
    private val store: CoachStore,
    private val executor: LlmRequestExecutor,
    private val clock: MonotonicClock
) {
    private val json = Json { ignoreUnknownKeys = true }

    @Serializable
    private data class LlmFlashcardJudgeDto(
        val outcome: String,
        val feedbackZh: String = ""
    )

    /**
     * Conservative exact normalized match preserving ALL negations, numbers, times, quantifiers, and prepositions.
     * Fuzzy string similarity auto-pass is strictly prohibited ("accept cash" != "don't accept cash").
     */
    fun conservativeNormalize(text: String): String {
        return text.trim()
            .lowercase()
            .replace("\u2019", "'")
            .replace(Regex("""[.,!?;:"]+"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
    }

    fun matchesExactTarget(userText: String, card: MistakeCard): Boolean {
        val normUser = conservativeNormalize(userText)
        if (normUser.isBlank()) return false
        val candidates = (listOf(card.correctedText) + card.targetExpressions)
            .map(::conservativeNormalize)
            .filter { it.isNotBlank() }
        return normUser in candidates
    }

    suspend fun gradeAndRecord(
        card: MistakeCard,
        userResponse: String,
        provider: LlmProvider?,
        modelId: String,
        apiKey: String?,
        usedHint: Boolean = false,
        revealedAnswer: Boolean = false
    ): FlashcardGradeResult {
        val now = clock.nowEpochMs()
        val isDue = card.dueAtEpochMs <= now
        val isFreePractice = !isDue
        if (matchesExactTarget(userResponse, card)) {
            val event = MistakeReviewEvent(
                cardUuid = card.uuid,
                reviewedAtEpochMs = now,
                userResponseText = userResponse,
                outcome = FlashcardOutcome.TARGET_MASTERED,
                usedHint = usedHint,
                revealedAnswer = revealedAnswer
            )
            store.runInTransaction {
                if (isDue) {
                    store.upsertMistakeCard(Sm2Scheduler.applyOutcome(card, FlashcardOutcome.TARGET_MASTERED, now))
                }
                store.insertReviewEventIfAbsent(event)
            }
            return FlashcardGradeResult(
                outcome = FlashcardOutcome.TARGET_MASTERED,
                feedbackZh = "精準道地！完全符合目標句型。",
                usedLocalExactMatch = true,
                isFreePractice = isFreePractice
            )
        }

        if (provider == null || apiKey.isNullOrBlank()) {
            return FlashcardGradeResult(
                outcome = FlashcardOutcome.PENDING_VERIFICATION,
                feedbackZh = "目前離線或未設定 AI 金鑰，本地精準比對未完全相符，已保留原排程待連線判定。",
                usedLocalExactMatch = false,
                isFreePractice = isFreePractice
            )
        }
        if (modelId.isBlank()) {
            return FlashcardGradeResult(
                outcome = FlashcardOutcome.PENDING_VERIFICATION,
                feedbackZh = com.englishcoach.app.core.llm.MISSING_MODEL_PROMPT_ZH,
                usedLocalExactMatch = false,
                isFreePractice = isFreePractice
            )
        }

        val payload = """
            Context: ${card.contextScenario}
            IntendedMeaningZh: ${card.intendedMeaningZh}
            TargetExpressions: ${card.targetExpressions.joinToString(" | ")}
            LearnerAnswer: $userResponse
        """.trimIndent()

        val res = executor.executeWithLedger(
            provider = provider,
            request = LlmRequest(
                providerId = provider.providerId,
                modelId = modelId,
                systemPolicy = PromptBuilder.flashcardJudgeSystemPolicy(),
                userPayload = payload,
                schemaKind = SchemaKind.FLASHCARD_JUDGE,
                logicalOperationKey = "flashcard:${card.uuid}:$now",
                operationType = "FLASHCARD_JUDGE"
            ),
            apiKey = apiKey
        )

        val (outcome, feedback) = when (res) {
            is LlmResult.Ok -> {
                val dto = runCatching { json.decodeFromString<LlmFlashcardJudgeDto>(res.value) }.getOrNull()
                val parsed = when (dto?.outcome?.uppercase()) {
                    "TARGET_MASTERED" -> FlashcardOutcome.TARGET_MASTERED
                    "MEANING_OK_RETRY_TARGET" -> FlashcardOutcome.MEANING_OK_RETRY_TARGET
                    "INCORRECT" -> FlashcardOutcome.INCORRECT
                    else -> FlashcardOutcome.PENDING_VERIFICATION
                }
                parsed to (dto?.feedbackZh?.ifBlank { "完成判定" } ?: "判定解析失敗，維持原排程")
            }
            else -> FlashcardOutcome.PENDING_VERIFICATION to "網路或 AI 暫時無法判定，維持原複習排程不扣分。"
        }

        val event = MistakeReviewEvent(
            cardUuid = card.uuid,
            reviewedAtEpochMs = now,
            userResponseText = userResponse,
            outcome = outcome,
            usedHint = usedHint,
            revealedAnswer = revealedAnswer
        )
        store.runInTransaction {
            if (isDue) {
                store.upsertMistakeCard(Sm2Scheduler.applyOutcome(card, outcome, now))
            }
            store.insertReviewEventIfAbsent(event)
        }
        return FlashcardGradeResult(outcome, feedback, usedLocalExactMatch = false, isFreePractice = isFreePractice)
    }
}
