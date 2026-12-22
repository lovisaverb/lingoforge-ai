package com.englishcoach.app.feature.exam

import com.englishcoach.app.core.model.ExamReportStatus
import com.englishcoach.app.core.model.ExamTaskKind
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class ToeicTurnEvalDetail(
    val score: Int,
    val reasonZh: String,
    val nextLevelZh: String,
    val citedEvidence: List<String> = emptyList(),
    val improvedSample: String = ""
)

data class ToeicRubricLevel(
    val score: Int,
    val english: String,
    val zh: String
)

object ToeicRubric {
    private val strictJson = Json {
        ignoreUnknownKeys = true
        isLenient = false
        coerceInputValues = false
    }

    private val pictureLevels = listOf(
        ToeicRubricLevel(
            3,
            "Describes the main features of the picture; vocabulary and structures express ideas coherently.",
            "說出圖片的主要內容，用字和句子清楚連貫"
        ),
        ToeicRubricLevel(
            2,
            "Connected to the picture, but meaning is unclear in places; vocabulary or structures are limited.",
            "跟圖片有關，但有些地方意思不清楚，用字或句型有限"
        ),
        ToeicRubricLevel(
            1,
            "May be connected to the picture, but language is so limited that little is understandable.",
            "可能跟圖片有關，但能聽懂的內容很少"
        ),
        ToeicRubricLevel(
            0,
            "No response, no English, or completely unrelated.",
            "沒有作答、沒有英文，或完全無關"
        )
    )

    private val respondLevels = listOf(
        ToeicRubricLevel(
            3,
            "Full, relevant, appropriate answer; for schedule questions all information is accurate; vocabulary and structures fit the task.",
            "完整切題地回答；圖表題的資訊全部正確；用字和句型合適"
        ),
        ToeicRubricLevel(
            2,
            "Partly effective: incomplete, not fully appropriate, or not fully accurate; overall meaning is still clear.",
            "只回答了一部分，或資訊不完全正確，但大意清楚"
        ),
        ToeicRubricLevel(
            1,
            "Does not answer the question effectively; relevant information is not conveyed.",
            "沒有有效回答問題，沒說出需要的資訊"
        ),
        ToeicRubricLevel(
            0,
            "No response, no English, or completely unrelated.",
            "沒有作答、沒有英文，或完全無關"
        )
    )

    private val opinionLevels = listOf(
        ToeicRubricLevel(
            5,
            "Clear opinion with sustained, coherent support (reasons, details, examples); good control of basic and complex structures; effective vocabulary; only minor errors.",
            "立場清楚，理由和例子充分連貫；簡單和複雜句型都用得好，只有小錯"
        ),
        ToeicRubricLevel(
            4,
            "Clear opinion with adequate support, not fully developed; mostly clear links between ideas; somewhat limited range of structures.",
            "立場清楚，理由足夠但沒有完全展開；句型變化稍少"
        ),
        ToeicRubricLevel(
            3,
            "Gives an opinion and at least one reason, but little elaboration, or repetitive or vague; mostly basic sentences; limited vocabulary.",
            "有立場和至少一個理由，但說明很少、重複或模糊；多半是簡單句"
        ),
        ToeicRubricLevel(
            2,
            "States a relevant opinion, but support is missing or incoherent; severely limited grammar and vocabulary.",
            "有立場，但沒有理由或理由不連貫；文法和字彙很有限"
        ),
        ToeicRubricLevel(
            1,
            "Only repeats the prompt, or no intelligible opinion, or isolated words.",
            "只重複題目、看不出立場，或只有零散單字"
        ),
        ToeicRubricLevel(
            0,
            "No response, no English, or completely unrelated.",
            "沒有作答、沒有英文，或完全無關"
        )
    )

    fun maxScoreFor(taskKind: ExamTaskKind): Int = when (taskKind) {
        ExamTaskKind.TOEIC_OPINION -> 5
        ExamTaskKind.TOEIC_PICTURE_DESC,
        ExamTaskKind.TOEIC_RESPOND_QUESTIONS,
        ExamTaskKind.TOEIC_INFO_RESPOND -> 3
        else -> 0
    }

    fun levelsFor(taskKind: ExamTaskKind): List<ToeicRubricLevel> = when (taskKind) {
        ExamTaskKind.TOEIC_PICTURE_DESC -> pictureLevels
        ExamTaskKind.TOEIC_RESPOND_QUESTIONS,
        ExamTaskKind.TOEIC_INFO_RESPOND -> respondLevels
        ExamTaskKind.TOEIC_OPINION -> opinionLevels
        else -> emptyList()
    }

    fun englishRubricText(taskKind: ExamTaskKind): String =
        levelsFor(taskKind).joinToString("\n") { "${it.score}: ${it.english}" }

    fun taskTypeNameZh(taskKind: ExamTaskKind): String = when (taskKind) {
        ExamTaskKind.TOEIC_READ_ALOUD -> "朗讀短文"
        ExamTaskKind.TOEIC_PICTURE_DESC -> "看圖描述"
        ExamTaskKind.TOEIC_RESPOND_QUESTIONS -> "即時問答"
        ExamTaskKind.TOEIC_INFO_RESPOND -> "依圖表回答"
        ExamTaskKind.TOEIC_OPINION -> "陳述意見"
        ExamTaskKind.TOEFL_LISTEN_REPEAT -> "聽力複誦"
        ExamTaskKind.TOEFL_INTERVIEW -> "訪談問答"
        ExamTaskKind.IELTS_PART1 -> "Part 1 日常問答"
        ExamTaskKind.IELTS_PART2_LONG_TURN -> "Part 2 個人獨白"
        ExamTaskKind.IELTS_PART2_ROUNDING -> "Part 2 延伸問答"
        ExamTaskKind.IELTS_PART3 -> "Part 3 深度討論"
    }

    fun reportStatusLabelZh(status: ExamReportStatus): String = when (status) {
        ExamReportStatus.VALID_RESPONSE -> "已評分"
        ExamReportStatus.PENDING_TRANSCRIPTION -> "評分中"
        ExamReportStatus.UNANSWERED -> "未作答"
        ExamReportStatus.RECORDING_FAILED -> "錄音失敗"
        ExamReportStatus.TRANSCRIPTION_FAILED -> "評分失敗"
    }

    fun extractJsonObject(raw: String): String {
        val trimmed = raw.trim()
            .removePrefix("```json")
            .removePrefix("```JSON")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()
        val start = trimmed.indexOf('{')
        val end = trimmed.lastIndexOf('}')
        return if (start >= 0 && end > start) trimmed.substring(start, end + 1) else trimmed
    }

    private fun filterVerifiedQuotes(quotes: List<String>, transcript: String): List<String> {
        if (transcript.isBlank()) return emptyList()
        val normTranscript = transcript.lowercase()
        return quotes
            .map { it.trim() }
            .filter { it.isNotEmpty() && normTranscript.contains(it.lowercase()) }
            .distinct()
            .take(3)
    }

    fun parseAndValidateToeicEval(
        rawJson: String,
        taskKind: ExamTaskKind,
        transcript: String
    ): Result<ToeicTurnEvalDetail> {
        val maxScore = maxScoreFor(taskKind)
        if (maxScore <= 0) {
            return Result.failure(IllegalArgumentException("此題型不支援 TOEIC 級分"))
        }
        val cleaned = extractJsonObject(rawJson)
        val parsed = runCatching { strictJson.decodeFromString<ToeicTurnEvalDetail>(cleaned) }.getOrElse {
            return Result.failure(IllegalArgumentException("無法解析 TOEIC 評分 JSON"))
        }
        if (parsed.score !in 0..maxScore) {
            return Result.failure(IllegalArgumentException("TOEIC 分數超出範圍 (0..$maxScore): ${parsed.score}"))
        }
        if (parsed.reasonZh.isBlank() || parsed.nextLevelZh.isBlank()) {
            return Result.failure(IllegalArgumentException("TOEIC 評分理由或改進建議空白"))
        }
        return Result.success(
            parsed.copy(
                reasonZh = parsed.reasonZh.trim(),
                nextLevelZh = parsed.nextLevelZh.trim(),
                citedEvidence = filterVerifiedQuotes(parsed.citedEvidence, transcript),
                improvedSample = parsed.improvedSample.trim()
            )
        )
    }

    fun parseAndValidateExamEval(
        rawJson: String,
        transcript: String
    ): Result<ExamTurnEvalDetail> {
        val cleaned = extractJsonObject(rawJson)
        val parsed = runCatching { strictJson.decodeFromString<ExamTurnEvalDetail>(cleaned) }.getOrElse {
            return Result.failure(IllegalArgumentException("無法解析考試評分 JSON"))
        }
        val scores = listOf(parsed.lexicalDiversity, parsed.grammarAccuracy, parsed.coherenceRelevance)
        if (scores.any { it !in 1..5 }) {
            return Result.failure(IllegalArgumentException("評分維度超出範圍 (1..5)"))
        }
        return Result.success(
            parsed.copy(
                citedEvidence = filterVerifiedQuotes(parsed.citedEvidence, transcript),
                topImprovementZh = parsed.topImprovementZh.trim(),
                improvedSample = parsed.improvedSample.trim()
            )
        )
    }
}
