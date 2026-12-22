package com.englishcoach.app.core.model

import android.os.SystemClock
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import java.util.UUID

interface MonotonicClock {
    fun elapsedRealtimeMs(): Long
    fun nowEpochMs(): Long
}

object SystemMonotonicClock : MonotonicClock {
    override fun elapsedRealtimeMs(): Long = SystemClock.elapsedRealtime()
    override fun nowEpochMs(): Long = System.currentTimeMillis()
}

fun newUuid(): String = UUID.randomUUID().toString()

@Serializable
enum class ProviderId {
    GEMINI,
    OPENAI,
    ANTHROPIC,
    KIMI,
    DEEPSEEK,
    XAI,
    CUSTOM_OPENAI_COMPAT,
    FISH_AUDIO,
    ELEVENLABS
}

@Serializable
enum class DataCategory {
    CHAT_TEXT,
    EXAM_AUDIO,
    CLOUD_TTS
}

@Serializable
enum class TtsProvider {
    ANDROID_NATIVE,
    FISH_AUDIO,
    ELEVENLABS
}

@Serializable
enum class VoiceGender(val labelZh: String) {
    MALE("男"),
    FEMALE("女"),
    NEUTRAL("中性")
}

@Serializable
enum class VoiceAge(val labelZh: String) {
    CHILD("兒童"),
    YOUNG("年輕"),
    ADULT("成年"),
    ELDER("年長")
}

@Serializable
enum class AiSpeechStyle {
    MODERN_LIGHT_FLAVOR,
    PURE_MODERN,
    CLASSIC_ORIGINAL
}

@Serializable
enum class ThemeMode {
    SYSTEM,
    LIGHT,
    DARK
}

@Serializable
enum class FontScaleTier(val multiplier: Float, val labelZh: String) {
    STANDARD(1.0f, "標準"),
    LARGE(1.12f, "大"),
    EXTRA_LARGE(1.25f, "特大")
}

@Serializable
enum class InputSource {
    VOICE_ON_DEVICE_STT,
    VOICE_SYSTEM_CLOUD_STT,
    KEYBOARD,
    EXAM_AUDIO_RECORDER
}

object EvalStatusSerializer : KSerializer<EvalStatus> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("EvalStatus", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: EvalStatus) {
        encoder.encodeString(value.name)
    }

    override fun deserialize(decoder: Decoder): EvalStatus {
        val raw = decoder.decodeString().trim().uppercase()
        return EvalStatus.entries.firstOrNull { it.name == raw } ?: EvalStatus.UNKNOWN_ENUM
    }
}

@Serializable(with = EvalStatusSerializer::class)
enum class EvalStatus {
    NATURAL,
    UNNATURAL,
    GRAMMAR_ERROR,
    IN_CHARACTER_OK,
    TOO_SHORT,
    MIXED,
    NOT_ENGLISH,
    ASR_SUSPECT,
    UNKNOWN_ENUM
}

object IssueTypeSerializer : KSerializer<IssueType> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("IssueType", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: IssueType) {
        encoder.encodeString(value.name)
    }

    override fun deserialize(decoder: Decoder): IssueType {
        val raw = decoder.decodeString().trim().uppercase()
        return IssueType.entries.firstOrNull { it.name == raw } ?: IssueType.UNKNOWN_ENUM
    }
}

@Serializable(with = IssueTypeSerializer::class)
enum class IssueType {
    GRAMMAR,
    WORD_ORDER,
    COLLOCATION,
    TENSE,
    PREPOSITION,
    ARTICLE,
    WORD_CHOICE,
    PLURALITY,
    INCOMPLETE_SENTENCE,
    REGISTER,
    OTHER,
    UNKNOWN_ENUM
}

fun IssueType.labelZh(): String = when (this) {
    IssueType.GRAMMAR -> "文法"
    IssueType.WORD_ORDER -> "語序"
    IssueType.COLLOCATION -> "搭配詞"
    IssueType.TENSE -> "時態"
    IssueType.PREPOSITION -> "介系詞"
    IssueType.ARTICLE -> "冠詞"
    IssueType.WORD_CHOICE -> "用字"
    IssueType.PLURALITY -> "單複數"
    IssueType.INCOMPLETE_SENTENCE -> "句子結構"
    IssueType.REGISTER -> "語氣／場合"
    IssueType.OTHER -> "表達建議"
    IssueType.UNKNOWN_ENUM -> "其他"
}

@Serializable
data class EvalIssue(
    val span: String,
    val type: IssueType,
    val severity: Int,
    val fix: String,
    val whyZh: String
)

@Serializable
data class TurnEvaluation(
    val status: EvalStatus,
    val intendedMeaningZh: String = "",
    val correctedText: String = "",
    val learningPointKey: String = "",
    val issues: List<EvalIssue> = emptyList(),
    val alternatives: List<String> = emptyList(),
    val modernEquivalentForCharacter: String = ""
)

fun TurnEvaluation.isRegisterOnlyUnnatural(): Boolean =
    status == EvalStatus.UNNATURAL &&
        issues.isNotEmpty() &&
        issues.all { it.type == IssueType.REGISTER }

@Serializable
data class MissionClaim(
    val missionId: String,
    val missionEvidenceSpan: String
)

@Serializable
data class RoleplayTurnPayload(
    val roleplayReply: String,
    val completedMissions: List<MissionClaim> = emptyList(),
    val evaluation: TurnEvaluation
)

@Serializable
data class MissionDef(
    val id: String,
    val descriptionZh: String
)

@Serializable
data class PersonaCard(
    val uuid: String = newUuid(),
    val title: String,
    val universeOrScene: String,
    val userRole: String,
    val aiRole: String,
    val loreContext: String,
    val aiPersonality: String,
    val openingLine: String,
    val missions: List<MissionDef>,
    val speechStyle: AiSpeechStyle = AiSpeechStyle.MODERN_LIGHT_FLAVOR,
    val ttsProvider: TtsProvider = TtsProvider.ANDROID_NATIVE,
    val cloudVoiceId: String = "",
    val nativeAccentTag: String = "en-US",
    val voiceGender: VoiceGender = VoiceGender.NEUTRAL,
    val voiceAge: VoiceAge = VoiceAge.ADULT,
    val isBuiltIn: Boolean = false,
    val updatedAtEpochMs: Long = System.currentTimeMillis()
)

@Serializable
data class ChatSession(
    val uuid: String = newUuid(),
    val personaUuid: String,
    val title: String,
    val completedMissionIds: List<String> = emptyList(),
    val rollingSummary: String = "",
    val immersiveEvalMode: Boolean = false,
    val createdAtEpochMs: Long = System.currentTimeMillis(),
    val updatedAtEpochMs: Long = System.currentTimeMillis()
)

@Serializable
data class ChatMessage(
    val uuid: String = newUuid(),
    val sessionUuid: String,
    val isUser: Boolean,
    val text: String,
    val inputSource: InputSource = InputSource.KEYBOARD,
    val userEditedTranscript: Boolean = false,
    val evalStatus: EvalStatus? = null,
    val primaryIssueType: IssueType? = null,
    val evaluationJson: String? = null,
    val evalRetryAvailable: Boolean = false,
    val evalFailReason: String? = null,
    val promptVersion: String = "v4.3",
    val modelUsed: String = "",
    val createdAtEpochMs: Long = System.currentTimeMillis()
)

@Serializable
enum class ExamType(val displayNameZh: String) {
    TOEFL_2026("TOEFL iBT (2026 新制)"),
    IELTS("IELTS 雅思口說"),
    TOEIC("TOEIC 多益口說")
}

@Serializable
enum class ExamTurnFlowState {
    NOT_STARTED,
    RECORDING_IN_PROGRESS,
    INTERRUPTED,
    DEVICE_INTERRUPTED,
    RECORDING_FAILED,
    AUDIO_READY,
    TRANSCRIBING,
    TRANSCRIPTION_FAILED,
    EVALUATED,
    PRACTICE_COMPLETED
}

@Serializable
enum class ExamReportStatus {
    UNANSWERED,
    RECORDING_FAILED,
    PENDING_TRANSCRIPTION,
    TRANSCRIPTION_FAILED,
    VALID_RESPONSE
}

fun ExamTurnFlowState.toReportStatus(): ExamReportStatus = when (this) {
    ExamTurnFlowState.NOT_STARTED,
    ExamTurnFlowState.RECORDING_IN_PROGRESS,
    ExamTurnFlowState.INTERRUPTED,
    ExamTurnFlowState.DEVICE_INTERRUPTED -> ExamReportStatus.UNANSWERED
    ExamTurnFlowState.RECORDING_FAILED -> ExamReportStatus.RECORDING_FAILED
    ExamTurnFlowState.AUDIO_READY,
    ExamTurnFlowState.TRANSCRIBING -> ExamReportStatus.PENDING_TRANSCRIPTION
    ExamTurnFlowState.TRANSCRIPTION_FAILED -> ExamReportStatus.TRANSCRIPTION_FAILED
    ExamTurnFlowState.EVALUATED,
    ExamTurnFlowState.PRACTICE_COMPLETED -> ExamReportStatus.VALID_RESPONSE
}

@Serializable
enum class ExamTaskKind {
    TOEFL_LISTEN_REPEAT,
    TOEFL_INTERVIEW,
    IELTS_PART1,
    IELTS_PART2_LONG_TURN,
    IELTS_PART2_ROUNDING,
    IELTS_PART3,
    TOEIC_READ_ALOUD,
    TOEIC_PICTURE_DESC,
    TOEIC_RESPOND_QUESTIONS,
    TOEIC_INFO_RESPOND,
    TOEIC_OPINION
}

fun ExamTaskKind.isFreeProduction(): Boolean = when (this) {
    ExamTaskKind.TOEFL_LISTEN_REPEAT,
    ExamTaskKind.TOEIC_READ_ALOUD -> false
    else -> true
}

@Serializable
data class ExamSession(
    val uuid: String = newUuid(),
    val examType: ExamType,
    val targetLevelLabel: String,
    val examConfigVersion: String,
    val capturedGlobalDbGeneration: Long,
    val simulationModified: Boolean = false,
    val completed: Boolean = false,
    val summaryReportJson: String? = null,
    val createdAtEpochMs: Long = System.currentTimeMillis(),
    val updatedAtEpochMs: Long = System.currentTimeMillis()
)

@Serializable
data class ExamTurn(
    val attemptId: String = newUuid(),
    val sessionUuid: String,
    val itemIndex: Int,
    val taskKind: ExamTaskKind,
    val itemSnapshotJson: String,
    val flowState: ExamTurnFlowState = ExamTurnFlowState.NOT_STARTED,
    val capturedGlobalDbGeneration: Long,
    val tempAudioPath: String? = null,
    val finalAudioPath: String? = null,
    val audioFilePresent: Boolean = false,
    val recordedDurationMs: Long = 0L,
    val transcriptText: String? = null,
    val transcriptSource: String = "",
    val werDiffRate: Double? = null,
    val werUnassessable: Boolean = false,
    val evalJson: String? = null,
    val simulationModified: Boolean = false,
    val interruptionReason: String? = null,
    val updatedAtEpochMs: Long = System.currentTimeMillis()
)

@Serializable
data class ExamPracticeAttempt(
    val id: String = newUuid(),
    val sessionUuid: String,
    val itemIndex: Int,
    val transcript: String,
    val score: Int? = null,
    val maxScore: Int = 0,
    val wordMatchRate: Double? = null,
    val evalJson: String? = null,
    val createdAtEpochMs: Long = System.currentTimeMillis()
)

@Serializable
enum class PendingJobStatus {
    QUEUED,
    RUNNING,
    RETRY_WAIT,
    SUCCEEDED,
    FAILED
}

@Serializable
data class PendingJob(
    val jobId: String,
    val attemptId: String,
    val sessionUuid: String,
    val capturedGlobalDbGeneration: Long,
    val status: PendingJobStatus = PendingJobStatus.QUEUED,
    val canceled: Boolean = false,
    val attemptCount: Int = 0,
    val lastError: String? = null,
    val updatedAtEpochMs: Long = System.currentTimeMillis()
)

@Serializable
data class MistakeCard(
    val uuid: String = newUuid(),
    val learningPointKey: String,
    val issueType: IssueType,
    val contextScenario: String,
    val intendedMeaningZh: String,
    val originalMistakeEvidence: String,
    val correctedText: String,
    val targetExpressions: List<String>,
    val explanationZh: String,
    val sm2Repetitions: Int = 0,
    val sm2IntervalDays: Int = 0,
    val sm2EaseFactor: Double = 2.5,
    val dueAtEpochMs: Long = System.currentTimeMillis(),
    val updatedAtEpochMs: Long = System.currentTimeMillis()
)

@Serializable
enum class FlashcardOutcome {
    TARGET_MASTERED,
    MEANING_OK_RETRY_TARGET,
    INCORRECT,
    PENDING_VERIFICATION
}

@Serializable
data class MistakeReviewEvent(
    val eventId: String = newUuid(),
    val cardUuid: String,
    val reviewedAtEpochMs: Long,
    val userResponseText: String,
    val outcome: FlashcardOutcome,
    val usedHint: Boolean = false,
    val revealedAnswer: Boolean = false
)

@Serializable
enum class UsageOutcome {
    SUCCEEDED,
    RETRYABLE_OVERLOAD,
    QUOTA_EXHAUSTED,
    PERMANENT_INVALID,
    SUBMITTED_OUTCOME_UNKNOWN,
    BLOCKED_SAFETY,
    REDIRECT_BLOCKED
}

@Serializable
data class ApiUsageEntry(
    val attemptRequestId: String = newUuid(),
    val logicalOperationKey: String,
    val operationType: String,
    val providerId: ProviderId,
    val modelId: String,
    val inputTokens: Int? = null,
    val cachedTokens: Int? = null,
    val outputTokens: Int? = null,
    val thinkingTokens: Int? = null,
    val audioSeconds: Double? = null,
    val ttsChars: Int? = null,
    val estimatedCostUsd: Double? = null,
    val costUnknown: Boolean = false,
    val pricingVersion: String = "2026-11-v1",
    val currency: String = "USD",
    val outcome: UsageOutcome,
    val createdAtEpochMs: Long = System.currentTimeMillis()
)

@Serializable
data class CoachBackupPayload(
    val schemaVersion: Int = 1,
    val includesAudioFiles: Boolean = false,
    val exportedAtEpochMs: Long = System.currentTimeMillis(),
    val personas: List<PersonaCard> = emptyList(),
    val chatSessions: List<ChatSession> = emptyList(),
    val chatMessages: List<ChatMessage> = emptyList(),
    val examSessions: List<ExamSession> = emptyList(),
    val examTurns: List<ExamTurn> = emptyList(),
    val mistakeCards: List<MistakeCard> = emptyList(),
    val mistakeReviewEvents: List<MistakeReviewEvent> = emptyList()
)
