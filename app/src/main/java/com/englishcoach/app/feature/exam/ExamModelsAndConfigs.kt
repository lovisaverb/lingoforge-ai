package com.englishcoach.app.feature.exam

import android.content.Context
import com.englishcoach.app.core.model.ExamTaskKind
import com.englishcoach.app.core.model.ExamType
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.math.min

@Serializable
data class ScheduleRow(
    val time: String,
    val item: String,
    val note: String = ""
)

@Serializable
data class ScheduleCardData(
    val title: String,
    val subtitle: String,
    val rows: List<ScheduleRow>
)

@Serializable
data class ExamConfigItem(
    val index: Int,
    val taskKind: ExamTaskKind,
    val titleZh: String,
    val stimulusHeader: String = "",
    val promptText: String,
    val referenceText: String? = null,
    val sampleAnswer: String? = null,
    val cueCardBullets: List<String> = emptyList(),
    val fallbackFollowUpPrompts: List<String> = emptyList(),
    val vectorSceneId: String? = null,
    val groundTruthNotes: String? = null,
    val sharedInfoReadSeconds: Int = 0,
    val sharedScheduleJson: String? = null,
    val prepSeconds: Int = 0,
    val speakSeconds: Int = 45,
    val audioPlayCount: Int = 1,
    val practiceOnly: Boolean = false
)

@Serializable
data class ExamConfig(
    val examType: ExamType,
    val configVersion: String,
    val totalMinutes: Int,
    val targetLevels: List<String>,
    val items: List<ExamConfigItem>
)

object ExamConfigLoader {
    private val json = Json { ignoreUnknownKeys = true }

    fun loadFromAssets(context: Context, examType: ExamType): ExamConfig {
        val fileName = when (examType) {
            ExamType.TOEFL_2026 -> "exam_configs/toefl_2026_v1.json"
            ExamType.IELTS -> "exam_configs/ielts_v1.json"
            ExamType.TOEIC -> "exam_configs/toeic_v1.json"
        }
        val text = context.assets.open(fileName).bufferedReader().use { it.readText() }
        return json.decodeFromString(text)
    }

    fun decodeFromJson(rawJson: String): ExamConfig = json.decodeFromString(rawJson)
}

data class WerDiffResult(
    val werDiffRate: Double?,
    val unassessable: Boolean,
    val noteZh: String
)

object WordDiffAligner {
    private fun tokenize(text: String): List<String> =
        text.lowercase()
            .replace("\u2019", "'")
            .replace(Regex("""[^a-z0-9'\s]"""), " ")
            .trim()
            .split(Regex("""\s+"""))
            .filter { it.isNotEmpty() }

    /**
     * Computes local normalized Word Error Rate (WER) between pure ASR transcript and reference sentence.
     * Blank/noisy transcripts are marked unassessable rather than producing fake precision.
     */
    fun computeWer(reference: String, asrTranscript: String?): WerDiffResult {
        val refTokens = tokenize(reference)
        if (refTokens.isEmpty()) return WerDiffResult(null, true, "題庫參考句為空")
        val hypTokens = tokenize(asrTranscript.orEmpty())
        if (hypTokens.isEmpty()) {
            return WerDiffResult(null, true, "無法判定（轉錄為空或僅有環境雜訊）")
        }

        val m = refTokens.size
        val n = hypTokens.size
        val dp = Array(m + 1) { IntArray(n + 1) }
        for (i in 0..m) dp[i][0] = i
        for (j in 0..n) dp[0][j] = j
        for (i in 1..m) {
            for (j in 1..n) {
                val cost = if (refTokens[i - 1] == hypTokens[j - 1]) 0 else 1
                dp[i][j] = min(
                    min(dp[i - 1][j] + 1, dp[i][j - 1] + 1),
                    dp[i - 1][j - 1] + cost
                )
            }
        }
        val wer = dp[m][n].toDouble() / m.toDouble()
        return WerDiffResult(
            werDiffRate = wer,
            unassessable = false,
            noteZh = "ASR 逐字稿與題句差異率：${(wer * 100).toInt()}%"
        )
    }
}
