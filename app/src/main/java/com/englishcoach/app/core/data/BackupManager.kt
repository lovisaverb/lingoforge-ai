package com.englishcoach.app.core.data

import com.englishcoach.app.core.model.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

enum class BackupRestoreMode {
    MERGE,
    REPLACE
}

data class BackupPreview(
    val schemaVersion: Int,
    val includesAudioFiles: Boolean,
    val exportedAtEpochMs: Long,
    val personaCount: Int,
    val chatSessionCount: Int,
    val examSessionCount: Int,
    val mistakeCardCount: Int,
    val reviewEventCount: Int
)

class BackupValidationException(message: String) : IllegalArgumentException(message)

class BackupManager(
    private val store: CoachStore,
    private val noBackupFilesDir: File,
    private val scheduler: BackgroundJobScheduler,
    private val clock: MonotonicClock
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    suspend fun exportPureJson(): String {
        val personas = store.listPersonas()
        val chatSessions = store.listChatSessions()
        val chatMessages = chatSessions.flatMap { store.listChatMessages(it.uuid) }
        val examSessions = store.listExamSessions()
        val examTurns = store.listAllExamTurns().map { turn ->
            // Pure JSON backup never embeds binary audio or stale filesystem paths
            turn.copy(
                tempAudioPath = null,
                finalAudioPath = null,
                audioFilePresent = false
            )
        }
        val mistakeCards = store.listMistakeCards()
        val reviewEvents = store.listReviewEvents()

        val payload = CoachBackupPayload(
            schemaVersion = CURRENT_SCHEMA_VERSION,
            includesAudioFiles = false,
            exportedAtEpochMs = clock.nowEpochMs(),
            personas = personas,
            chatSessions = chatSessions,
            chatMessages = chatMessages,
            examSessions = examSessions,
            examTurns = examTurns,
            mistakeCards = mistakeCards,
            mistakeReviewEvents = reviewEvents
        )
        return json.encodeToString(payload)
    }

    fun parseAndValidate(rawJson: String): Pair<BackupPreview, CoachBackupPayload> {
        val bytes = rawJson.toByteArray(Charsets.UTF_8)
        if (bytes.size > MAX_BACKUP_BYTES) {
            throw BackupValidationException("備份檔超過大小上限 (25 MB)")
        }
        val parsed = runCatching { json.decodeFromString<CoachBackupPayload>(rawJson) }
            .getOrElse { throw BackupValidationException("JSON 格式無效: ${it.message}") }

        if (parsed.schemaVersion != CURRENT_SCHEMA_VERSION) {
            throw BackupValidationException("不支援的備份版本: ${parsed.schemaVersion}")
        }

        fun checkTableSize(name: String, size: Int) {
            if (size > MAX_ROWS_PER_TABLE) {
                throw BackupValidationException("$name 資料筆數超過上限 ($MAX_ROWS_PER_TABLE)")
            }
        }
        checkTableSize("personas", parsed.personas.size)
        checkTableSize("chatSessions", parsed.chatSessions.size)
        checkTableSize("chatMessages", parsed.chatMessages.size)
        checkTableSize("examSessions", parsed.examSessions.size)
        checkTableSize("examTurns", parsed.examTurns.size)
        checkTableSize("mistakeCards", parsed.mistakeCards.size)
        checkTableSize("mistakeReviewEvents", parsed.mistakeReviewEvents.size)

        fun checkStrLen(field: String, value: String?) {
            if (value != null && value.length > MAX_FIELD_CHARS) {
                throw BackupValidationException("欄位 $field 長度超過上限 ($MAX_FIELD_CHARS)")
            }
        }

        val personaIds = parsed.personas.map {
            checkUuid("persona", it.uuid)
            checkStrLen("loreContext", it.loreContext)
            checkStrLen("title", it.title)
            it.uuid
        }.toSet()
        if (personaIds.size != parsed.personas.size) throw BackupValidationException("personas 含重複 UUID")

        val chatSessionIds = parsed.chatSessions.map {
            checkUuid("chatSession", it.uuid)
            if (it.personaUuid !in personaIds) {
                throw BackupValidationException("chatSession ${it.uuid} 參照不存在的 personaUuid")
            }
            it.uuid
        }.toSet()
        if (chatSessionIds.size != parsed.chatSessions.size) throw BackupValidationException("chatSessions 含重複 UUID")

        val msgIds = parsed.chatMessages.map {
            checkUuid("chatMessage", it.uuid)
            checkStrLen("chatMessage.text", it.text)
            if (it.sessionUuid !in chatSessionIds) {
                throw BackupValidationException("chatMessage ${it.uuid} 參照不存在的 sessionUuid")
            }
            it.uuid
        }.toSet()
        if (msgIds.size != parsed.chatMessages.size) throw BackupValidationException("chatMessages 含重複 UUID")

        val examSessionIds = parsed.examSessions.map {
            checkUuid("examSession", it.uuid)
            it.uuid
        }.toSet()
        if (examSessionIds.size != parsed.examSessions.size) throw BackupValidationException("examSessions 含重複 UUID")

        val turnIds = parsed.examTurns.map {
            checkUuid("examTurn", it.attemptId)
            checkStrLen("transcriptText", it.transcriptText)
            if (it.sessionUuid !in examSessionIds) {
                throw BackupValidationException("examTurn ${it.attemptId} 參照不存在的 sessionUuid")
            }
            it.attemptId
        }.toSet()
        if (turnIds.size != parsed.examTurns.size) throw BackupValidationException("examTurns 含重複 attemptId")

        val cardIds = parsed.mistakeCards.map {
            checkUuid("mistakeCard", it.uuid)
            checkStrLen("explanationZh", it.explanationZh)
            if (it.sm2Repetitions < 0 || it.sm2IntervalDays < 0 || it.sm2EaseFactor < 1.3) {
                throw BackupValidationException("mistakeCard ${it.uuid} SM-2 數值超出合法範圍")
            }
            it.uuid
        }.toSet()
        if (cardIds.size != parsed.mistakeCards.size) throw BackupValidationException("mistakeCards 含重複 UUID")

        val eventIds = parsed.mistakeReviewEvents.map {
            checkUuid("reviewEvent", it.eventId)
            if (it.cardUuid !in cardIds) {
                throw BackupValidationException("reviewEvent ${it.eventId} 參照不存在的 cardUuid")
            }
            it.eventId
        }.toSet()
        if (eventIds.size != parsed.mistakeReviewEvents.size) {
            throw BackupValidationException("mistakeReviewEvents 含重複 eventId")
        }

        val preview = BackupPreview(
            schemaVersion = parsed.schemaVersion,
            includesAudioFiles = false,
            exportedAtEpochMs = parsed.exportedAtEpochMs,
            personaCount = parsed.personas.size,
            chatSessionCount = parsed.chatSessions.size,
            examSessionCount = parsed.examSessions.size,
            mistakeCardCount = parsed.mistakeCards.size,
            reviewEventCount = parsed.mistakeReviewEvents.size
        )
        return preview to parsed
    }

    suspend fun importValidated(payload: CoachBackupPayload, mode: BackupRestoreMode): Long {
        val newGeneration = store.runInTransaction {
            val targetGen = when (mode) {
                BackupRestoreMode.REPLACE -> {
                    val next = store.incrementGlobalDbGeneration()
                    store.clearAllUserContentForReplace()
                    next
                }
                BackupRestoreMode.MERGE -> store.getGlobalDbGeneration()
            }

            for (p in payload.personas) {
                val existing = if (mode == BackupRestoreMode.MERGE) store.getPersona(p.uuid) else null
                if (existing == null || p.updatedAtEpochMs >= existing.updatedAtEpochMs) {
                    store.upsertPersona(p)
                }
            }

            for (s in payload.chatSessions) {
                val existing = if (mode == BackupRestoreMode.MERGE) store.getChatSession(s.uuid) else null
                if (existing == null || s.updatedAtEpochMs >= existing.updatedAtEpochMs) {
                    store.upsertChatSession(s)
                }
            }

            for (m in payload.chatMessages) {
                store.upsertChatMessage(m)
            }

            for (es in payload.examSessions) {
                val existing = if (mode == BackupRestoreMode.MERGE) store.getExamSession(es.uuid) else null
                if (existing == null || es.updatedAtEpochMs >= existing.updatedAtEpochMs) {
                    store.upsertExamSession(es.copy(capturedGlobalDbGeneration = targetGen))
                }
            }

            for (turn in payload.examTurns) {
                // Explicitly forbid imported rows from retaining transient recording/transcribing states
                val normalizedState = when (turn.flowState) {
                    ExamTurnFlowState.RECORDING_IN_PROGRESS,
                    ExamTurnFlowState.TRANSCRIBING -> ExamTurnFlowState.INTERRUPTED
                    else -> turn.flowState
                }
                val existing = if (mode == BackupRestoreMode.MERGE) store.getExamTurn(turn.attemptId) else null
                if (mode == BackupRestoreMode.MERGE && existing != null) {
                    val existingAudioPath = existing.finalAudioPath
                    val localExists = existingAudioPath != null && File(existingAudioPath).exists()
                    val base = if (turn.updatedAtEpochMs >= existing.updatedAtEpochMs) turn else existing
                    store.upsertExamTurn(
                        base.copy(
                            flowState = if (base === turn) normalizedState else existing.flowState,
                            capturedGlobalDbGeneration = targetGen,
                            tempAudioPath = null,
                            finalAudioPath = if (localExists) existingAudioPath else null,
                            audioFilePresent = localExists
                        )
                    )
                } else {
                    store.upsertExamTurn(
                        turn.copy(
                            flowState = normalizedState,
                            capturedGlobalDbGeneration = targetGen,
                            tempAudioPath = null,
                            finalAudioPath = null,
                            audioFilePresent = false
                        )
                    )
                }
            }

            for (card in payload.mistakeCards) {
                val existing = if (mode == BackupRestoreMode.MERGE) store.getMistakeCard(card.uuid) else null
                if (existing == null || card.updatedAtEpochMs >= existing.updatedAtEpochMs) {
                    store.upsertMistakeCard(card)
                }
            }

            for (ev in payload.mistakeReviewEvents) {
                store.insertReviewEventIfAbsent(ev)
            }

            targetGen
        }

        if (mode == BackupRestoreMode.REPLACE) {
            scheduler.cancelAllJobs()
            val root = File(noBackupFilesDir, "exam_recordings")
            val keepDirName = "gen_$newGeneration"
            root.listFiles()?.forEach { child ->
                if (child.name != keepDirName) {
                    child.deleteRecursively()
                }
            }
        }
        return newGeneration
    }

    private fun checkUuid(entity: String, id: String) {
        if (id.isBlank() || id.length > 80) {
            throw BackupValidationException("$entity UUID 不合法: $id")
        }
    }

    companion object {
        const val CURRENT_SCHEMA_VERSION = 1
        const val MAX_BACKUP_BYTES = 25 * 1024 * 1024
        const val MAX_ROWS_PER_TABLE = 50_000
        const val MAX_FIELD_CHARS = 16_000
    }
}
