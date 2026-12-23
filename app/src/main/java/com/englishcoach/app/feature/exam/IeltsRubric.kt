package com.englishcoach.app.feature.exam

import com.englishcoach.app.core.model.ExamTaskKind
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.math.roundToInt

@Serializable
data class IeltsTurnEvalDetail(
    val coherence: Int,
    val lexical: Int,
    val grammar: Int,
    val reasonZh: String,
    val nextLevelZh: String,
    val citedEvidence: List<String> = emptyList(),
    val improvedSample: String = ""
) {
    val overallBand: Double
        get() = IeltsRubric.roundToHalfBand((coherence + lexical + grammar) / 3.0)
}

data class IeltsCriterionDescriptor(
    val key: String,
    val labelZh: String,
    val levels: List<ToeicRubricLevel>
)

data class IeltsScoreSummary(
    val coherenceAvg: Double,
    val lexicalAvg: Double,
    val grammarAvg: Double,
    val overallBandAvg: Double,
    val estimatedBandInterval: String?,
    val scoredCount: Int,
    val totalItems: Int,
    val unansweredCount: Int,
    val pendingCount: Int,
    val failedCount: Int,
    val legacyCount: Int,
    val missingRequirementZh: String?
)

object IeltsRubric {
    /** exam_practice_attempts.score stores integer values; IELTS stores (band * 2) with max 18. */
    const val STORED_MAX_SCORE = 18

    private val strictJson = Json {
        ignoreUnknownKeys = true
        isLenient = false
        coerceInputValues = false
    }

    fun roundToHalfBand(value: Double): Double = (value * 2.0).roundToInt() / 2.0

    fun formatBand(band: Double): String = "%.1f".format(band.coerceIn(0.0, 9.0))

    /** Converts an IELTS band (0.0..9.0 in 0.5 steps) to integer storage (0..18). */
    fun bandToStoredInt(band: Double): Int =
        (roundToHalfBand(band).coerceIn(0.0, 9.0) * 2.0).roundToInt()

    /** Converts integer storage (0..18) back to an IELTS band (0.0..9.0). */
    fun storedIntToBand(stored: Int): Double = (stored / 2.0).coerceIn(0.0, 9.0)

    val coherenceLevels = listOf(
        ToeicRubricLevel(9, "Fully coherent and appropriately extended; cohesive features fully acceptable.", "完全連貫，展開恰到好處"),
        ToeicRubricLevel(8, "Coherent, appropriate and relevant topic development.", "主題展開連貫、切題"),
        ToeicRubricLevel(7, "Coherent long turns; flexible use of discourse markers and connectives.", "能連貫地說較長的內容，靈活使用連接詞"),
        ToeicRubricLevel(6, "Willing to extend, but coherence is lost at times; range of connectives, not always appropriate.", "願意多說，但有時不連貫；連接詞不一定用得對"),
        ToeicRubricLevel(5, "Keeps going but relies on repetition; overuses certain connectives.", "靠重複撐內容，某些連接詞用太多"),
        ToeicRubricLevel(4, "Links simple sentences with repetitive connectives; some breakdowns in coherence.", "只能用重複的連接詞串簡單句，有時斷掉"),
        ToeicRubricLevel(3, "Limited ability to link simple sentences; no more than simple responses.", "很難連接句子，只能簡單回應"),
        ToeicRubricLevel(2, "Isolated words, almost no communicative meaning.", "只有零散單字，幾乎沒有意思"),
        ToeicRubricLevel(1, "Totally incoherent.", "完全不連貫"),
        ToeicRubricLevel(0, "No response, no English, or completely unrelated.", "沒有作答、沒有英文，或完全無關")
    )

    val lexicalLevels = listOf(
        ToeicRubricLevel(9, "Total flexibility and precise use; sustained accurate, idiomatic language.", "用字完全靈活精準，道地自然"),
        ToeicRubricLevel(8, "Wide resource, flexible and precise; skilful less common and idiomatic items, occasional inaccuracies.", "字彙廣、用得精準，能用少見和道地的說法，偶有小錯"),
        ToeicRubricLevel(7, "Flexible for a variety of topics; some less common and idiomatic items; effective paraphrase.", "各種話題都能應付，會用一些少見或道地的說法"),
        ToeicRubricLevel(6, "Sufficient to discuss topics at length; some inappropriate use but meaning is clear; generally paraphrases successfully.", "字彙夠用，偶爾用錯但意思清楚，大致能換句話說"),
        ToeicRubricLevel(5, "Sufficient for familiar and unfamiliar topics but limited flexibility; paraphrase not always successful.", "夠用但不靈活，換句話說不一定成功"),
        ToeicRubricLevel(4, "Sufficient for familiar topics; only basic meaning on unfamiliar ones; frequent errors in word choice.", "熟悉的話題還行，不熟的只能說基本意思，常用錯字"),
        ToeicRubricLevel(3, "Simple vocabulary, mainly personal information.", "只有簡單字彙，多半講個人資訊"),
        ToeicRubricLevel(2, "Isolated words or memorised utterances.", "只有零散單字或背好的句子"),
        ToeicRubricLevel(1, "A few isolated words.", "只有幾個字"),
        ToeicRubricLevel(0, "No response, no English, or completely unrelated.", "沒有作答、沒有英文，或完全無關")
    )

    val grammarLevels = listOf(
        ToeicRubricLevel(9, "Precise and accurate structures at all times.", "句型一直都精準正確"),
        ToeicRubricLevel(8, "Wide range, flexibly used; most sentences error-free; a few basic errors may persist.", "句型多樣靈活，多數句子沒有錯"),
        ToeicRubricLevel(7, "A range of structures used flexibly; frequent error-free sentences; simple and complex sentences used effectively despite some errors.", "簡單句和複雜句都用得好，常有完全正確的句子"),
        ToeicRubricLevel(6, "Mix of short and complex forms with limited flexibility; errors in complex structures rarely impede communication.", "長短句混用但不夠靈活，複雜句常有錯，但不影響理解"),
        ToeicRubricLevel(5, "Basic sentences fairly well controlled; complex structures limited and nearly always contain errors.", "基本句大致正確，複雜句幾乎都有錯"),
        ToeicRubricLevel(4, "Basic sentences and some short error-free utterances; subordinate clauses are rare; frequent errors.", "只有基本句，很少用子句，常出錯"),
        ToeicRubricLevel(3, "Basic sentence forms attempted; numerous errors.", "嘗試基本句，但錯誤很多"),
        ToeicRubricLevel(2, "No evidence of basic sentence forms.", "看不到基本句型"),
        ToeicRubricLevel(1, "No rateable language.", "沒有可評分的內容"),
        ToeicRubricLevel(0, "No response, no English, or completely unrelated.", "沒有作答、沒有英文，或完全無關")
    )

    val criteria = listOf(
        IeltsCriterionDescriptor("coherence", "連貫", coherenceLevels),
        IeltsCriterionDescriptor("lexical", "字彙", lexicalLevels),
        IeltsCriterionDescriptor("grammar", "文法", grammarLevels)
    )

    fun partLabelFor(taskKind: ExamTaskKind): String = when (taskKind) {
        ExamTaskKind.IELTS_PART1 -> "Part 1"
        ExamTaskKind.IELTS_PART2_LONG_TURN -> "Part 2 long turn"
        ExamTaskKind.IELTS_PART2_ROUNDING -> "Part 2 rounding-off question"
        ExamTaskKind.IELTS_PART3 -> "Part 3"
        else -> "Speaking"
    }

    fun englishRubricText(): String = buildString {
        appendLine("Coherence:")
        coherenceLevels.forEach { appendLine("${it.score}: ${it.english}") }
        appendLine("Lexical resource:")
        lexicalLevels.forEach { appendLine("${it.score}: ${it.english}") }
        appendLine("Grammatical range and accuracy:")
        grammarLevels.forEach { appendLine("${it.score}: ${it.english}") }
    }.trim()

    fun parseAndValidateIeltsEval(rawJson: String, transcript: String): Result<IeltsTurnEvalDetail> {
        val cleaned = ToeicRubric.extractJsonObject(rawJson)
        val parsed = runCatching { strictJson.decodeFromString<IeltsTurnEvalDetail>(cleaned) }.getOrElse {
            return Result.failure(IllegalArgumentException("無法解析 IELTS 評分 JSON"))
        }
        val bands = listOf(parsed.coherence, parsed.lexical, parsed.grammar)
        if (bands.any { it !in 0..9 }) {
            return Result.failure(IllegalArgumentException("IELTS 級分超出範圍 (0..9): $bands"))
        }
        if (parsed.reasonZh.isBlank() || parsed.nextLevelZh.isBlank()) {
            return Result.failure(IllegalArgumentException("IELTS 評分理由或改進建議空白"))
        }
        val normTranscript = transcript.lowercase()
        val verified = if (transcript.isBlank()) emptyList() else {
            parsed.citedEvidence
                .map { it.trim() }
                .filter { it.isNotEmpty() && normTranscript.contains(it.lowercase()) }
                .distinct()
                .take(3)
        }
        return Result.success(
            parsed.copy(
                reasonZh = parsed.reasonZh.trim(),
                nextLevelZh = parsed.nextLevelZh.trim(),
                citedEvidence = verified,
                improvedSample = parsed.improvedSample.trim()
            )
        )
    }

    fun computeWeightedSummary(
        items: List<ExamConfigItem>,
        scored: List<Pair<ExamConfigItem, IeltsTurnEvalDetail>>,
        totalItems: Int,
        unansweredCount: Int,
        pendingCount: Int,
        failedCount: Int,
        legacyCount: Int
    ): IeltsScoreSummary {
        val totalWeight = scored.sumOf { it.first.speakSeconds.coerceAtLeast(1) }.toDouble()
        val cohAvg = if (totalWeight > 0.0) scored.sumOf { it.second.coherence * it.first.speakSeconds.coerceAtLeast(1) } / totalWeight else 0.0
        val lexAvg = if (totalWeight > 0.0) scored.sumOf { it.second.lexical * it.first.speakSeconds.coerceAtLeast(1) } / totalWeight else 0.0
        val graAvg = if (totalWeight > 0.0) scored.sumOf { it.second.grammar * it.first.speakSeconds.coerceAtLeast(1) } / totalWeight else 0.0
        val overallRaw = if (totalWeight > 0.0) (cohAvg + lexAvg + graAvg) / 3.0 else 0.0
        val overallRounded = roundToHalfBand(overallRaw)

        val hasPart1 = scored.any { it.first.taskKind == ExamTaskKind.IELTS_PART1 }
        val hasPart2 = scored.any { it.first.taskKind == ExamTaskKind.IELTS_PART2_LONG_TURN || it.first.taskKind == ExamTaskKind.IELTS_PART2_ROUNDING }
        val hasPart3 = scored.any { it.first.taskKind == ExamTaskKind.IELTS_PART3 }
        val missingParts = buildList {
            if (!hasPart1) add("Part 1")
            if (!hasPart2) add("Part 2")
            if (!hasPart3) add("Part 3")
        }
        val meetsCount = scored.size >= 5
        val canEstimate = meetsCount && missingParts.isEmpty() && pendingCount == 0

        val interval = if (canEstimate) {
            val low = (overallRounded - 0.5).coerceIn(0.0, 9.0)
            val high = (overallRounded + 0.5).coerceIn(0.0, 9.0)
            "${formatBand(low)}–${formatBand(high)}"
        } else null

        val missingHint = when {
            canEstimate -> null
            pendingCount > 0 -> if (meetsCount && missingParts.isEmpty()) "全部評完才估計整場級分" else "還有 $pendingCount 題評分中"
            else -> {
                val reasons = mutableListOf<String>()
                if (!meetsCount) reasons += "至少需評分 5 題（目前 ${scored.size} 題）"
                if (missingParts.isNotEmpty()) reasons += "缺少 ${missingParts.joinToString("、")}"
                "尚未產出整場估計：${reasons.joinToString("，")}"
            }
        }

        return IeltsScoreSummary(
            coherenceAvg = roundToHalfBand(cohAvg),
            lexicalAvg = roundToHalfBand(lexAvg),
            grammarAvg = roundToHalfBand(graAvg),
            overallBandAvg = overallRounded,
            estimatedBandInterval = interval,
            scoredCount = scored.size,
            totalItems = totalItems,
            unansweredCount = unansweredCount,
            pendingCount = pendingCount,
            failedCount = failedCount,
            legacyCount = legacyCount,
            missingRequirementZh = missingHint
        )
    }
}
