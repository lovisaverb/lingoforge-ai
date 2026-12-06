package com.englishcoach.app.feature.exam

import com.englishcoach.app.core.model.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.math.roundToInt

@Serializable
data class ExamTurnEvalDetail(
    val lexicalDiversity: Int = 3, // 1..5
    val grammarAccuracy: Int = 3,  // 1..5
    val coherenceRelevance: Int = 3, // 1..5
    val citedEvidence: List<String> = emptyList(),
    val topImprovementZh: String = "",
    val improvedSample: String = ""
)

data class ExamDimensionSummary(
    val lexicalAvg: Double,
    val grammarAvg: Double,
    val coherenceAvg: Double,
    val citedQuotes: List<String>
)

data class ExamTurnReportRow(
    val attemptId: String,
    val itemIndex: Int,
    val taskKind: ExamTaskKind,
    val reportStatus: ExamReportStatus,
    val audioFilePresent: Boolean,
    val finalAudioPath: String?,
    val recordedDurationMs: Long,
    val transcriptText: String?,
    val werDiffRate: Double?,
    val werUnassessable: Boolean,
    val evalDetail: ExamTurnEvalDetail?
)

data class DualTrackExamReport(
    val sessionUuid: String,
    val examType: ExamType,
    val targetLevelLabel: String,
    val totalItems: Int,
    val answeredItemsCount: Int,          // 完成作答題數 (audio recorded / practice completed / valid)
    val assessableFreeProdTotal: Int,     // 本考制自由表達題總數
    val assessableValidCount: Int,        // 納入文字評量題數 (free-production VALID_RESPONSE only!)
    val sufficientEvidence: Boolean,
    val insufficiencyReasonZh: String?,
    val dimensions: ExamDimensionSummary?,
    val nonOfficialTextInterval: String?, // Secondary track ONLY when sufficientEvidence == true
    val intervalCaveatZh: String,
    val turnRows: List<ExamTurnReportRow>,
    val simulationModified: Boolean
)

object ExamReportBuilder {
    private val json = Json { ignoreUnknownKeys = true }

    fun build(session: ExamSession, config: ExamConfig, turns: List<ExamTurn>): DualTrackExamReport {
        val rows = turns.sortedBy { it.itemIndex }.map { t ->
            val detail = t.evalJson?.let { raw ->
                runCatching { json.decodeFromString<ExamTurnEvalDetail>(raw) }.getOrNull()
            }
            ExamTurnReportRow(
                attemptId = t.attemptId,
                itemIndex = t.itemIndex,
                taskKind = t.taskKind,
                reportStatus = t.flowState.toReportStatus(),
                audioFilePresent = t.audioFilePresent,
                finalAudioPath = t.finalAudioPath,
                recordedDurationMs = t.recordedDurationMs,
                transcriptText = t.transcriptText,
                werDiffRate = t.werDiffRate,
                werUnassessable = t.werUnassessable,
                evalDetail = detail
            )
        }

        val answeredCount = rows.count {
            it.reportStatus == ExamReportStatus.VALID_RESPONSE ||
                it.reportStatus == ExamReportStatus.PENDING_TRANSCRIPTION
        }

        // Strict metric isolation: TOEIC Q1-Q2 Read Aloud & TOEFL Listen & Repeat are NEVER included
        // in free-production lexical/grammar scoring!
        val freeProdConfigItems = config.items.filter { it.taskKind.isFreeProduction() && !it.practiceOnly }
        val validFreeProdRows = rows.filter { row ->
            row.taskKind.isFreeProduction() &&
                row.reportStatus == ExamReportStatus.VALID_RESPONSE &&
                !row.transcriptText.isNullOrBlank() &&
                row.evalDetail != null
        }

        val requiredFreeTurns = when (session.examType) {
            ExamType.TOEFL_2026 -> 2 // >= 2/4 Interview questions
            ExamType.IELTS -> 3      // >= ~50% of free turns (>= 2 parts / >=3 items)
            ExamType.TOEIC -> 5      // >= 5/9 Q3-Q11 items
        }

        val sufficient = validFreeProdRows.isNotEmpty() && validFreeProdRows.size >= requiredFreeTurns

        val dimensions = if (sufficient) {
            val evals = validFreeProdRows.mapNotNull { it.evalDetail }
            ExamDimensionSummary(
                lexicalAvg = evals.map { it.lexicalDiversity }.average(),
                grammarAvg = evals.map { it.grammarAccuracy }.average(),
                coherenceAvg = evals.map { it.coherenceRelevance }.average(),
                citedQuotes = evals.flatMap { it.citedEvidence }.distinct().take(6)
            )
        } else null

        val nonOfficialInterval = if (sufficient && dimensions != null) {
            computeNonOfficialTextReference(session.examType, dimensions)
        } else null

        val insufficiencyReason = if (!sufficient) {
            "有效自由表達證據不足（納入文字評量僅 ${validFreeProdRows.size}/${freeProdConfigItems.size} 題，未達 50% 最低門檻），不產出總體維度評級與參考級分區間。"
        } else null

        return DualTrackExamReport(
            sessionUuid = session.uuid,
            examType = session.examType,
            targetLevelLabel = session.targetLevelLabel,
            totalItems = config.items.size,
            answeredItemsCount = answeredCount,
            assessableFreeProdTotal = freeProdConfigItems.size,
            assessableValidCount = validFreeProdRows.size,
            sufficientEvidence = sufficient,
            insufficiencyReasonZh = insufficiencyReason,
            dimensions = dimensions,
            nonOfficialTextInterval = nonOfficialInterval,
            intervalCaveatZh = "僅依文字表現推估之非官方參考區間（未計入發音、重音、語調與聲學流暢度；僅供自主練習對照）。",
            turnRows = rows,
            simulationModified = session.simulationModified || turns.any { it.simulationModified }
        )
    }

    private fun computeNonOfficialTextReference(type: ExamType, dim: ExamDimensionSummary): String {
        val avg = (dim.lexicalAvg + dim.grammarAvg + dim.coherenceAvg) / 3.0 // 1.0..5.0
        return when (type) {
            ExamType.TOEFL_2026 -> {
                val low = (1.0 + (avg - 1.0) * 1.1).coerceIn(1.0, 5.5)
                val roundedLow = (low * 2.0).roundToInt() / 2.0
                val high = (roundedLow + 0.5).coerceAtMost(6.0)
                "僅依文字推估 Band $roundedLow–$high（未計入發音與聲學流暢度）"
            }
            ExamType.IELTS -> {
                val low = (4.5 + (avg - 1.0) * 0.95).coerceIn(4.0, 8.0)
                val roundedLow = (low * 2.0).roundToInt() / 2.0
                val high = (roundedLow + 0.5).coerceAtMost(8.5)
                "僅依文字推估 Band $roundedLow–$high（未計入佔 25% 之發音維度）"
            }
            ExamType.TOEIC -> {
                val low = (60 + ((avg - 1.0) * 30).roundToInt()).coerceIn(50, 180)
                val high = (low + 20).coerceAtMost(200)
                "僅依 Q3–Q11 文字推估 $low–$high / 200（未含 Q1–Q2 朗讀與發音表現）"
            }
        }
    }
}
