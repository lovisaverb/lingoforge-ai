package com.englishcoach.app.feature.exam

import com.englishcoach.app.core.model.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.math.roundToInt

@Serializable
data class ExamTurnEvalDetail(
    val lexicalDiversity: Int, // 1..5 (required, no default)
    val grammarAccuracy: Int,  // 1..5 (required, no default)
    val coherenceRelevance: Int, // 1..5 (required, no default)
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

data class ToeicScoreSummary(
    val earnedScore: Int,
    val maxScore: Int,
    val scoredCount: Int,
    val pendingCount: Int,
    val failedCount: Int,
    val estimatedInterval: String?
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
    val evalDetail: ExamTurnEvalDetail?,
    val promptText: String = "",
    val toeicEval: ToeicTurnEvalDetail? = null,
    val lastError: String? = null,
    val canRetry: Boolean = false,
    val missingAudioAndTranscript: Boolean = false,
    val isAutoRetrying: Boolean = false,
    val blankTranscriptWithAudio: Boolean = false,
    val sampleAnswer: String? = null,
    val practiceAttemptCount: Int = 0,
    val practiceBestScore: Int? = null,
    val practiceBestMatchRate: Double? = null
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
    val simulationModified: Boolean,
    val toeicSummary: ToeicScoreSummary? = null,
    val completedItemCount: Int = 0,
    val pendingItemCount: Int = 0,
    val failedItemCount: Int = 0
)

object ExamReportBuilder {
    private val json = Json { ignoreUnknownKeys = true }

    fun build(
        session: ExamSession,
        config: ExamConfig,
        turns: List<ExamTurn>,
        jobsByAttemptId: Map<String, PendingJob> = emptyMap(),
        practiceAttempts: List<ExamPracticeAttempt> = emptyList()
    ): DualTrackExamReport {
        val isToeic = session.examType == ExamType.TOEIC
        val turnsByIndex = turns.groupBy { it.itemIndex }
        val practiceByIndex = practiceAttempts.groupBy { it.itemIndex }

        val rows: List<ExamTurnReportRow> = if (isToeic) {
            config.items.sortedBy { it.index }.map { item ->
                val candidates = turnsByIndex[item.index].orEmpty()
                val chosen = candidates
                    .filter { it.audioFilePresent || !it.transcriptText.isNullOrBlank() || it.evalJson != null }
                    .maxByOrNull { it.updatedAtEpochMs }
                    ?: candidates.maxByOrNull { it.updatedAtEpochMs }
                val sample = if (item.taskKind == ExamTaskKind.TOEIC_READ_ALOUD) item.promptText else item.sampleAnswer
                val itemPractices = practiceByIndex[item.index].orEmpty()
                val bestScore = itemPractices.mapNotNull { it.score }.maxOrNull()
                val bestMatch = itemPractices.mapNotNull { it.wordMatchRate }.maxOrNull()
                if (chosen == null) {
                    ExamTurnReportRow(
                        attemptId = "unanswered:${session.uuid}:${item.index}",
                        itemIndex = item.index,
                        taskKind = item.taskKind,
                        reportStatus = ExamReportStatus.UNANSWERED,
                        audioFilePresent = false,
                        finalAudioPath = null,
                        recordedDurationMs = 0L,
                        transcriptText = null,
                        werDiffRate = null,
                        werUnassessable = false,
                        evalDetail = null,
                        promptText = item.promptText,
                        sampleAnswer = sample,
                        practiceAttemptCount = itemPractices.size,
                        practiceBestScore = bestScore,
                        practiceBestMatchRate = bestMatch
                    )
                } else {
                    buildRowFromTurn(chosen, item.promptText, jobsByAttemptId[chosen.attemptId], isToeic = true).copy(
                        sampleAnswer = sample,
                        practiceAttemptCount = itemPractices.size,
                        practiceBestScore = bestScore,
                        practiceBestMatchRate = bestMatch
                    )
                }
            }
        } else {
            turns.sortedBy { it.itemIndex }.map { t ->
                val itemPrompt = config.items.firstOrNull { it.index == t.itemIndex }?.promptText.orEmpty()
                buildRowFromTurn(t, itemPrompt, jobsByAttemptId[t.attemptId], isToeic = false)
            }
        }

        val answeredCount = rows.count {
            it.reportStatus == ExamReportStatus.VALID_RESPONSE ||
                it.reportStatus == ExamReportStatus.PENDING_TRANSCRIPTION
        }
        val pendingCount = rows.count { it.reportStatus == ExamReportStatus.PENDING_TRANSCRIPTION }
        val failedCount = rows.count { it.reportStatus == ExamReportStatus.TRANSCRIPTION_FAILED }
        val completedCount = rows.count { it.reportStatus == ExamReportStatus.VALID_RESPONSE }

        val freeProdConfigItems = config.items.filter { it.taskKind.isFreeProduction() && !it.practiceOnly }

        if (isToeic) {
            val freeProdRows = rows.filter { it.taskKind.isFreeProduction() }
            val scoredRows = freeProdRows.filter { it.reportStatus == ExamReportStatus.VALID_RESPONSE && it.toeicEval != null }
            val unansweredRows = freeProdRows.filter { it.reportStatus == ExamReportStatus.UNANSWERED }
            val earned = scoredRows.sumOf { it.toeicEval?.score ?: 0 }
            val maxScore = scoredRows.sumOf { ToeicRubric.maxScoreFor(it.taskKind) } +
                unansweredRows.sumOf { ToeicRubric.maxScoreFor(it.taskKind) }
            val freePending = freeProdRows.count { it.reportStatus == ExamReportStatus.PENDING_TRANSCRIPTION }
            val freeFailed = freeProdRows.count { it.reportStatus == ExamReportStatus.TRANSCRIPTION_FAILED }

            val estimatedInterval = if (scoredRows.size >= 5 && freePending == 0 && pendingCount == 0 && maxScore > 0) {
                val center = ((earned.toDouble() / maxScore.toDouble()) * 200.0 / 10.0).roundToInt() * 10
                val low = (center - 10).coerceIn(0, 200)
                val high = (center + 10).coerceIn(0, 200)
                "估計 $low–$high / 200"
            } else null

            val summary = ToeicScoreSummary(
                earnedScore = earned,
                maxScore = maxScore,
                scoredCount = scoredRows.size,
                pendingCount = freePending,
                failedCount = freeFailed,
                estimatedInterval = estimatedInterval
            )

            return DualTrackExamReport(
                sessionUuid = session.uuid,
                examType = session.examType,
                targetLevelLabel = session.targetLevelLabel,
                totalItems = config.items.size,
                answeredItemsCount = answeredCount,
                assessableFreeProdTotal = freeProdConfigItems.size,
                assessableValidCount = scoredRows.size,
                sufficientEvidence = estimatedInterval != null,
                insufficiencyReasonZh = null,
                dimensions = null,
                nonOfficialTextInterval = estimatedInterval,
                intervalCaveatZh = "非官方估計：只看文字內容，不含發音和語調；ETS 沒有公開換算表，這裡直接按比例換算。",
                turnRows = rows,
                simulationModified = session.simulationModified || turns.any { it.simulationModified },
                toeicSummary = summary,
                completedItemCount = completedCount,
                pendingItemCount = pendingCount,
                failedItemCount = failedCount
            )
        }

        // Strict metric isolation for TOEFL & IELTS
        val validFreeProdRows = rows.filter { row ->
            row.taskKind.isFreeProduction() &&
                row.reportStatus == ExamReportStatus.VALID_RESPONSE &&
                !row.transcriptText.isNullOrBlank() &&
                row.evalDetail != null
        }

        val requiredFreeTurns = when (session.examType) {
            ExamType.TOEFL_2026 -> 2 // >= 2/4 Interview questions
            ExamType.IELTS -> 3      // >= ~50% of free turns (>= 2 parts / >=3 items)
            ExamType.TOEIC -> 5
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
            simulationModified = session.simulationModified || turns.any { it.simulationModified },
            completedItemCount = completedCount,
            pendingItemCount = pendingCount,
            failedItemCount = failedCount
        )
    }

    private fun buildRowFromTurn(
        t: ExamTurn,
        promptText: String,
        job: PendingJob?,
        isToeic: Boolean
    ): ExamTurnReportRow {
        val examDetail = if (!isToeic && t.taskKind.isFreeProduction()) {
            t.evalJson?.let { raw ->
                ToeicRubric.parseAndValidateExamEval(raw, t.transcriptText.orEmpty()).getOrNull()
                    ?: runCatching { json.decodeFromString<ExamTurnEvalDetail>(raw) }
                        .getOrNull()
                        ?.takeIf { it.lexicalDiversity in 1..5 && it.grammarAccuracy in 1..5 && it.coherenceRelevance in 1..5 }
            }
        } else null

        val toeicEval = if (isToeic && t.taskKind.isFreeProduction()) {
            t.evalJson?.let { raw ->
                ToeicRubric.parseAndValidateToeicEval(raw, t.taskKind, t.transcriptText.orEmpty()).getOrNull()
            }
        } else null

        val baseStatus = t.flowState.toReportStatus()
        val isAutoRetrying = job?.status == PendingJobStatus.RETRY_WAIT &&
            (baseStatus == ExamReportStatus.PENDING_TRANSCRIPTION || baseStatus == ExamReportStatus.TRANSCRIPTION_FAILED)
        val effectiveStatus = when {
            isAutoRetrying -> ExamReportStatus.PENDING_TRANSCRIPTION
            baseStatus == ExamReportStatus.PENDING_TRANSCRIPTION && job?.status == PendingJobStatus.FAILED ->
                ExamReportStatus.TRANSCRIPTION_FAILED
            isToeic && t.taskKind.isFreeProduction() &&
                baseStatus == ExamReportStatus.VALID_RESPONSE && toeicEval == null ->
                ExamReportStatus.TRANSCRIPTION_FAILED
            else -> baseStatus
        }

        val hasMediaOrText = t.audioFilePresent || !t.transcriptText.isNullOrBlank()
        val blankTranscriptWithAudio = t.audioFilePresent &&
            t.transcriptText.isNullOrBlank() &&
            effectiveStatus == ExamReportStatus.VALID_RESPONSE
        val isOldUncomparedReadAloud = isToeic &&
            t.taskKind == ExamTaskKind.TOEIC_READ_ALOUD &&
            t.werDiffRate == null &&
            !t.werUnassessable &&
            effectiveStatus == ExamReportStatus.VALID_RESPONSE &&
            t.audioFilePresent
        val canRetry = ((effectiveStatus == ExamReportStatus.TRANSCRIPTION_FAILED || isAutoRetrying) && hasMediaOrText) ||
            blankTranscriptWithAudio ||
            isOldUncomparedReadAloud
        val missingMedia = effectiveStatus == ExamReportStatus.TRANSCRIPTION_FAILED && !hasMediaOrText

        val lastError = when {
            isAutoRetrying -> job?.lastError?.takeIf { it.isNotBlank() } ?: "評分暫時失敗"
            effectiveStatus == ExamReportStatus.TRANSCRIPTION_FAILED -> {
                if (missingMedia) {
                    "錄音已不在，無法評分"
                } else {
                    job?.lastError?.takeIf { it.isNotBlank() } ?: "評分失敗，請再試一次"
                }
            }
            else -> null
        }

        return ExamTurnReportRow(
            attemptId = t.attemptId,
            itemIndex = t.itemIndex,
            taskKind = t.taskKind,
            reportStatus = effectiveStatus,
            audioFilePresent = t.audioFilePresent,
            finalAudioPath = t.finalAudioPath,
            recordedDurationMs = t.recordedDurationMs,
            transcriptText = t.transcriptText,
            werDiffRate = t.werDiffRate,
            werUnassessable = t.werUnassessable,
            evalDetail = examDetail,
            promptText = promptText,
            toeicEval = toeicEval,
            lastError = lastError,
            canRetry = canRetry,
            missingAudioAndTranscript = missingMedia,
            isAutoRetrying = isAutoRetrying,
            blankTranscriptWithAudio = blankTranscriptWithAudio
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
