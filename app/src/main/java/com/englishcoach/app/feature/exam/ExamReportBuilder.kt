package com.englishcoach.app.feature.exam

import com.englishcoach.app.core.model.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.math.roundToInt

/** Legacy 3-dim detail kept only for Plan0017 schema check test; no longer used by report UI. */
@Serializable
data class ExamTurnEvalDetail(
    val lexicalDiversity: Int, // 1..5 (required, no default)
    val grammarAccuracy: Int,  // 1..5 (required, no default)
    val coherenceRelevance: Int, // 1..5 (required, no default)
    val citedEvidence: List<String> = emptyList(),
    val topImprovementZh: String = "",
    val improvedSample: String = ""
)

data class ToeicScoreSummary(
    val earnedScore: Int,
    val maxScore: Int,
    val scoredCount: Int,
    val pendingCount: Int,
    val failedCount: Int,
    val estimatedInterval: String?,
    val headingLabel: String = "Q3–Q11 得分",
    val subtotals: List<String> = emptyList(),
    val legacyCount: Int = 0,
    val canEstimateWhenDone: Boolean = false,
    val minThresholdHintZh: String? = null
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
    val ieltsEval: IeltsTurnEvalDetail? = null,
    val cueCardBullets: List<String> = emptyList(),
    val lastError: String? = null,
    val canRetry: Boolean = false,
    val missingAudioAndTranscript: Boolean = false,
    val isAutoRetrying: Boolean = false,
    val blankTranscriptWithAudio: Boolean = false,
    val isLegacyFormat: Boolean = false,
    val sampleAnswer: String? = null,
    val practiceAttemptCount: Int = 0,
    val practiceBestScore: Int? = null,
    val practiceBestBand: Double? = null,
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
    val nonOfficialTextInterval: String?, // Secondary track ONLY when sufficientEvidence == true
    val intervalCaveatZh: String,
    val turnRows: List<ExamTurnReportRow>,
    val simulationModified: Boolean,
    val toeicSummary: ToeicScoreSummary? = null,
    val ieltsSummary: IeltsScoreSummary? = null,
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
        val isToefl = session.examType == ExamType.TOEFL_2026
        val isIelts = session.examType == ExamType.IELTS
        val turnsByIndex = turns.groupBy { it.itemIndex }
        val practiceByIndex = practiceAttempts.groupBy { it.itemIndex }

        val rows: List<ExamTurnReportRow> = config.items.sortedBy { it.index }.map { item ->
            val candidates = turnsByIndex[item.index].orEmpty()
            val chosen = candidates
                .filter { it.audioFilePresent || !it.transcriptText.isNullOrBlank() || it.evalJson != null }
                .maxByOrNull { it.updatedAtEpochMs }
                ?: candidates.maxByOrNull { it.updatedAtEpochMs }
            val sample = when (item.taskKind) {
                ExamTaskKind.TOEIC_READ_ALOUD -> item.promptText
                ExamTaskKind.TOEFL_LISTEN_REPEAT -> item.referenceText ?: item.promptText
                else -> item.sampleAnswer
            }
            val itemPractices = practiceByIndex[item.index].orEmpty()
            val bestScore = if (isIelts) null else itemPractices.mapNotNull { it.score }.maxOrNull()
            val bestBand = if (isIelts) {
                itemPractices.mapNotNull { it.score }.maxOrNull()?.let { IeltsRubric.storedIntToBand(it) }
            } else null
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
                    cueCardBullets = item.cueCardBullets,
                    sampleAnswer = sample,
                    practiceAttemptCount = itemPractices.size,
                    practiceBestScore = bestScore,
                    practiceBestBand = bestBand,
                    practiceBestMatchRate = bestMatch
                )
            } else {
                buildRowFromTurn(chosen, item.promptText, jobsByAttemptId[chosen.attemptId], session.examType).copy(
                    cueCardBullets = item.cueCardBullets,
                    sampleAnswer = sample,
                    practiceAttemptCount = itemPractices.size,
                    practiceBestScore = bestScore,
                    practiceBestBand = bestBand,
                    practiceBestMatchRate = bestMatch
                )
            }
        }

        val answeredCount = rows.count {
            it.reportStatus == ExamReportStatus.VALID_RESPONSE ||
                it.reportStatus == ExamReportStatus.PENDING_TRANSCRIPTION
        }
        val pendingCount = rows.count { it.reportStatus == ExamReportStatus.PENDING_TRANSCRIPTION }
        val failedCount = rows.count { it.reportStatus == ExamReportStatus.TRANSCRIPTION_FAILED && !it.isLegacyFormat }
        val legacyCount = rows.count { it.isLegacyFormat }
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
            val freeFailed = freeProdRows.count { it.reportStatus == ExamReportStatus.TRANSCRIPTION_FAILED && !it.isLegacyFormat }

            val canEstimate = scoredRows.size >= 5 && maxScore > 0
            val estimatedInterval = if (canEstimate && freePending == 0 && pendingCount == 0) {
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
                estimatedInterval = estimatedInterval,
                headingLabel = "Q3–Q11 得分",
                canEstimateWhenDone = canEstimate,
                minThresholdHintZh = when {
                    estimatedInterval != null -> null
                    freePending > 0 || pendingCount > 0 -> if (canEstimate) "全部評完才估計總分" else null
                    else -> "已評分 ${scoredRows.size} 題，滿 5 題才估計總分"
                }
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

        if (isToefl) {
            val scoredRows = rows.filter { it.reportStatus == ExamReportStatus.VALID_RESPONSE && it.toeicEval != null }
            val unansweredRows = rows.filter { it.reportStatus == ExamReportStatus.UNANSWERED }
            val earned = scoredRows.sumOf { it.toeicEval?.score ?: 0 }
            val maxScore = scoredRows.sumOf { ToeicRubric.maxScoreFor(it.taskKind) } +
                unansweredRows.sumOf { ToeicRubric.maxScoreFor(it.taskKind) }

            val lrRows = rows.filter { it.taskKind == ExamTaskKind.TOEFL_LISTEN_REPEAT }
            val lrScored = lrRows.filter { it.reportStatus == ExamReportStatus.VALID_RESPONSE && it.toeicEval != null }
            val lrUnanswered = lrRows.filter { it.reportStatus == ExamReportStatus.UNANSWERED }
            val lrEarned = lrScored.sumOf { it.toeicEval?.score ?: 0 }
            val lrMax = (lrScored.size + lrUnanswered.size) * 5

            val ivRows = rows.filter { it.taskKind == ExamTaskKind.TOEFL_INTERVIEW }
            val ivScored = ivRows.filter { it.reportStatus == ExamReportStatus.VALID_RESPONSE && it.toeicEval != null }
            val ivUnanswered = ivRows.filter { it.reportStatus == ExamReportStatus.UNANSWERED }
            val ivEarned = ivScored.sumOf { it.toeicEval?.score ?: 0 }
            val ivMax = (ivScored.size + ivUnanswered.size) * 5

            val canEstimate = scoredRows.size >= 6 && ivScored.size >= 2 && maxScore > 0
            val estimatedInterval = if (canEstimate && pendingCount == 0) {
                val raw = 1.0 + (earned.toDouble() / maxScore.toDouble()) * 5.0
                val center = (raw * 2.0).roundToInt() / 2.0
                val low = (center - 0.5).coerceIn(1.0, 6.0)
                val high = (center + 0.5).coerceIn(1.0, 6.0)
                "估計 ${"%.1f".format(low)}–${"%.1f".format(high)} / 6"
            } else null

            val summary = ToeicScoreSummary(
                earnedScore = earned,
                maxScore = maxScore,
                scoredCount = scoredRows.size,
                pendingCount = pendingCount,
                failedCount = failedCount,
                estimatedInterval = estimatedInterval,
                headingLabel = "得分",
                subtotals = listOf(
                    "聽後複誦 $lrEarned / $lrMax",
                    "訪談問答 $ivEarned / $ivMax"
                ),
                legacyCount = legacyCount,
                canEstimateWhenDone = canEstimate,
                minThresholdHintZh = when {
                    estimatedInterval != null -> null
                    pendingCount > 0 -> if (canEstimate) "全部評完才估計總分" else null
                    else -> "已評分 ${scoredRows.size} 題（含訪談 ${ivScored.size} 題），滿 6 題且訪談 2 題才估計級分"
                }
            )

            return DualTrackExamReport(
                sessionUuid = session.uuid,
                examType = session.examType,
                targetLevelLabel = session.targetLevelLabel,
                totalItems = config.items.size,
                answeredItemsCount = answeredCount,
                assessableFreeProdTotal = freeProdConfigItems.size,
                assessableValidCount = ivScored.size,
                sufficientEvidence = estimatedInterval != null,
                insufficiencyReasonZh = null,
                nonOfficialTextInterval = estimatedInterval,
                intervalCaveatZh = "非官方估計：只看文字內容，不含發音、語調和流暢度；這裡直接按比例換算，不是 ETS 的換算方式。",
                turnRows = rows,
                simulationModified = session.simulationModified || turns.any { it.simulationModified },
                toeicSummary = summary,
                completedItemCount = completedCount,
                pendingItemCount = pendingCount,
                failedItemCount = failedCount
            )
        }

        // IELTS weighted band summary
        val scoredPairs = rows.mapNotNull { r ->
            val ev = r.ieltsEval ?: return@mapNotNull null
            if (r.reportStatus != ExamReportStatus.VALID_RESPONSE) return@mapNotNull null
            val cfgItem = config.items.firstOrNull { it.index == r.itemIndex } ?: return@mapNotNull null
            cfgItem to ev
        }
        val unansweredCount = rows.count { it.reportStatus == ExamReportStatus.UNANSWERED }
        val ieltsSummary = IeltsRubric.computeWeightedSummary(
            items = config.items,
            scored = scoredPairs,
            totalItems = config.items.size,
            unansweredCount = unansweredCount,
            pendingCount = pendingCount,
            failedCount = failedCount,
            legacyCount = legacyCount
        )

        return DualTrackExamReport(
            sessionUuid = session.uuid,
            examType = session.examType,
            targetLevelLabel = session.targetLevelLabel,
            totalItems = config.items.size,
            answeredItemsCount = answeredCount,
            assessableFreeProdTotal = freeProdConfigItems.size,
            assessableValidCount = scoredPairs.size,
            sufficientEvidence = ieltsSummary.estimatedBandInterval != null,
            insufficiencyReasonZh = ieltsSummary.missingRequirementZh,
            nonOfficialTextInterval = ieltsSummary.estimatedBandInterval,
            intervalCaveatZh = "非官方估計：IELTS 官方只給整場級分，沒有單題分數；這裡只看文字，不含發音和流暢度。",
            turnRows = rows,
            simulationModified = session.simulationModified || turns.any { it.simulationModified },
            ieltsSummary = ieltsSummary,
            completedItemCount = completedCount,
            pendingItemCount = pendingCount,
            failedItemCount = failedCount
        )
    }

    private fun buildRowFromTurn(
        t: ExamTurn,
        promptText: String,
        job: PendingJob?,
        examType: ExamType
    ): ExamTurnReportRow {
        val isToeic = examType == ExamType.TOEIC
        val isToefl = examType == ExamType.TOEFL_2026
        val isIelts = examType == ExamType.IELTS
        val isSingleScoreExam = isToeic || isToefl

        val toeicEval = if (isSingleScoreExam && ToeicRubric.maxScoreFor(t.taskKind) > 0) {
            t.evalJson?.let { raw ->
                ToeicRubric.parseAndValidateToeicEval(raw, t.taskKind, t.transcriptText.orEmpty()).getOrNull()
            }
        } else null

        val ieltsEval = if (isIelts) {
            t.evalJson?.let { raw ->
                IeltsRubric.parseAndValidateIeltsEval(raw, t.transcriptText.orEmpty()).getOrNull()
            }
        } else null

        val isLegacyFormat = (isToefl || isIelts) &&
            t.flowState.toReportStatus() == ExamReportStatus.VALID_RESPONSE &&
            (if (isIelts) ieltsEval == null else toeicEval == null) &&
            (t.evalJson != null && ToeicRubric.isLegacyFormatEval(t.evalJson))

        val isLegacyListenRepeat = isToefl &&
            t.taskKind == ExamTaskKind.TOEFL_LISTEN_REPEAT &&
            t.flowState.toReportStatus() == ExamReportStatus.VALID_RESPONSE &&
            toeicEval == null &&
            t.evalJson == null &&
            !t.transcriptText.isNullOrBlank()

        val treatAsLegacy = isLegacyFormat || isLegacyListenRepeat

        val baseStatus = t.flowState.toReportStatus()
        val isAutoRetrying = job?.status == PendingJobStatus.RETRY_WAIT &&
            (baseStatus == ExamReportStatus.PENDING_TRANSCRIPTION || baseStatus == ExamReportStatus.TRANSCRIPTION_FAILED)
        val effectiveStatus = when {
            isAutoRetrying -> ExamReportStatus.PENDING_TRANSCRIPTION
            baseStatus == ExamReportStatus.PENDING_TRANSCRIPTION && job?.status == PendingJobStatus.FAILED ->
                ExamReportStatus.TRANSCRIPTION_FAILED
            treatAsLegacy -> ExamReportStatus.TRANSCRIPTION_FAILED
            isSingleScoreExam && ToeicRubric.maxScoreFor(t.taskKind) > 0 &&
                baseStatus == ExamReportStatus.VALID_RESPONSE && toeicEval == null &&
                !(t.audioFilePresent && t.transcriptText.isNullOrBlank()) ->
                ExamReportStatus.TRANSCRIPTION_FAILED
            isIelts && baseStatus == ExamReportStatus.VALID_RESPONSE && ieltsEval == null &&
                !(t.audioFilePresent && t.transcriptText.isNullOrBlank()) ->
                ExamReportStatus.TRANSCRIPTION_FAILED
            else -> baseStatus
        }

        val hasMediaOrText = t.audioFilePresent || !t.transcriptText.isNullOrBlank()
        val blankTranscriptWithAudio = !treatAsLegacy &&
            t.audioFilePresent &&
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
            treatAsLegacy -> "這題是用舊標準評的，按重新評分就會有分數"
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
            evalDetail = null,
            promptText = promptText,
            toeicEval = toeicEval,
            ieltsEval = ieltsEval,
            lastError = lastError,
            canRetry = canRetry,
            missingAudioAndTranscript = missingMedia,
            isAutoRetrying = isAutoRetrying,
            blankTranscriptWithAudio = blankTranscriptWithAudio,
            isLegacyFormat = treatAsLegacy
        )
    }
}
