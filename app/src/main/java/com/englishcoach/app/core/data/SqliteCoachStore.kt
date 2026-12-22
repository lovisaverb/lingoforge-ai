package com.englishcoach.app.core.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import com.englishcoach.app.core.model.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

class SqliteCoachStore(context: Context, dbName: String = "lingoforge_coach.db") : CoachStore {

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val txMutex = Mutex()
    private val inTx = ThreadLocal<Boolean>()

    private val openHelper: SupportSQLiteOpenHelper = FrameworkSQLiteOpenHelperFactory().create(
        SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(dbName)
            .callback(object : SupportSQLiteOpenHelper.Callback(SCHEMA_VERSION) {
                override fun onConfigure(db: SupportSQLiteDatabase) {
                    db.setForeignKeyConstraintsEnabled(true)
                    db.enableWriteAheadLogging()
                }

                override fun onCreate(db: SupportSQLiteDatabase) {
                    db.execSQL("""
                        CREATE TABLE IF NOT EXISTS app_meta (
                            meta_key TEXT PRIMARY KEY NOT NULL,
                            meta_value TEXT NOT NULL
                        )
                    """.trimIndent())
                    db.execSQL("INSERT OR IGNORE INTO app_meta(meta_key, meta_value) VALUES('global_db_generation', '1')")

                    db.execSQL("""
                        CREATE TABLE IF NOT EXISTS personas (
                            uuid TEXT PRIMARY KEY NOT NULL,
                            title TEXT NOT NULL,
                            universe_or_scene TEXT NOT NULL,
                            user_role TEXT NOT NULL,
                            ai_role TEXT NOT NULL,
                            lore_context TEXT NOT NULL,
                            ai_personality TEXT NOT NULL,
                            opening_line TEXT NOT NULL,
                            missions_json TEXT NOT NULL,
                            speech_style TEXT NOT NULL,
                            tts_provider TEXT NOT NULL,
                            cloud_voice_id TEXT NOT NULL,
                            native_accent_tag TEXT NOT NULL,
                            voice_gender TEXT NOT NULL DEFAULT 'NEUTRAL',
                            voice_age TEXT NOT NULL DEFAULT 'ADULT',
                            is_built_in INTEGER NOT NULL,
                            updated_at_ms INTEGER NOT NULL
                        )
                    """.trimIndent())

                    db.execSQL("""
                        CREATE TABLE IF NOT EXISTS chat_sessions (
                            uuid TEXT PRIMARY KEY NOT NULL,
                            persona_uuid TEXT NOT NULL,
                            title TEXT NOT NULL,
                            completed_missions_json TEXT NOT NULL,
                            rolling_summary TEXT NOT NULL,
                            immersive_eval_mode INTEGER NOT NULL,
                            created_at_ms INTEGER NOT NULL,
                            updated_at_ms INTEGER NOT NULL,
                            FOREIGN KEY(persona_uuid) REFERENCES personas(uuid) ON DELETE CASCADE
                        )
                    """.trimIndent())

                    db.execSQL("""
                        CREATE TABLE IF NOT EXISTS chat_messages (
                            uuid TEXT PRIMARY KEY NOT NULL,
                            session_uuid TEXT NOT NULL,
                            is_user INTEGER NOT NULL,
                            text TEXT NOT NULL,
                            input_source TEXT NOT NULL,
                            user_edited_transcript INTEGER NOT NULL,
                            eval_status TEXT,
                            primary_issue_type TEXT,
                            evaluation_json TEXT,
                            eval_retry_available INTEGER NOT NULL,
                            eval_fail_reason TEXT,
                            prompt_version TEXT NOT NULL,
                            model_used TEXT NOT NULL,
                            created_at_ms INTEGER NOT NULL,
                            FOREIGN KEY(session_uuid) REFERENCES chat_sessions(uuid) ON DELETE CASCADE
                        )
                    """.trimIndent())
                    db.execSQL("CREATE INDEX IF NOT EXISTS idx_chat_msg_session ON chat_messages(session_uuid, created_at_ms)")

                    db.execSQL("""
                        CREATE TABLE IF NOT EXISTS exam_sessions (
                            uuid TEXT PRIMARY KEY NOT NULL,
                            exam_type TEXT NOT NULL,
                            target_level_label TEXT NOT NULL,
                            exam_config_version TEXT NOT NULL,
                            captured_global_db_gen INTEGER NOT NULL,
                            simulation_modified INTEGER NOT NULL,
                            completed INTEGER NOT NULL,
                            summary_report_json TEXT,
                            created_at_ms INTEGER NOT NULL,
                            updated_at_ms INTEGER NOT NULL
                        )
                    """.trimIndent())

                    db.execSQL("""
                        CREATE TABLE IF NOT EXISTS exam_turns (
                            attempt_id TEXT PRIMARY KEY NOT NULL,
                            session_uuid TEXT NOT NULL,
                            item_index INTEGER NOT NULL,
                            task_kind TEXT NOT NULL,
                            item_snapshot_json TEXT NOT NULL,
                            flow_state TEXT NOT NULL,
                            captured_global_db_gen INTEGER NOT NULL,
                            temp_audio_path TEXT,
                            final_audio_path TEXT,
                            audio_file_present INTEGER NOT NULL,
                            recorded_duration_ms INTEGER NOT NULL,
                            transcript_text TEXT,
                            transcript_source TEXT NOT NULL,
                            wer_diff_rate REAL,
                            wer_unassessable INTEGER NOT NULL,
                            eval_json TEXT,
                            simulation_modified INTEGER NOT NULL,
                            interruption_reason TEXT,
                            updated_at_ms INTEGER NOT NULL,
                            FOREIGN KEY(session_uuid) REFERENCES exam_sessions(uuid) ON DELETE CASCADE
                        )
                    """.trimIndent())
                    db.execSQL("CREATE INDEX IF NOT EXISTS idx_exam_turns_session ON exam_turns(session_uuid, item_index)")
                    db.execSQL("CREATE INDEX IF NOT EXISTS idx_exam_turns_flow ON exam_turns(flow_state)")

                    db.execSQL("""
                        CREATE TABLE IF NOT EXISTS pending_jobs (
                            job_id TEXT PRIMARY KEY NOT NULL,
                            attempt_id TEXT NOT NULL,
                            session_uuid TEXT NOT NULL,
                            captured_global_db_gen INTEGER NOT NULL,
                            status TEXT NOT NULL,
                            canceled INTEGER NOT NULL,
                            attempt_count INTEGER NOT NULL,
                            last_error TEXT,
                            updated_at_ms INTEGER NOT NULL
                        )
                    """.trimIndent())
                    db.execSQL("CREATE INDEX IF NOT EXISTS idx_pending_jobs_dispatch ON pending_jobs(canceled, status)")

                    db.execSQL("""
                        CREATE TABLE IF NOT EXISTS mistake_cards (
                            uuid TEXT PRIMARY KEY NOT NULL,
                            learning_point_key TEXT NOT NULL,
                            issue_type TEXT NOT NULL,
                            context_scenario TEXT NOT NULL,
                            intended_meaning_zh TEXT NOT NULL,
                            original_mistake_evidence TEXT NOT NULL,
                            corrected_text TEXT NOT NULL,
                            target_expressions_json TEXT NOT NULL,
                            explanation_zh TEXT NOT NULL,
                            sm2_repetitions INTEGER NOT NULL,
                            sm2_interval_days INTEGER NOT NULL,
                            sm2_ease_factor REAL NOT NULL,
                            due_at_ms INTEGER NOT NULL,
                            updated_at_ms INTEGER NOT NULL
                        )
                    """.trimIndent())
                    db.execSQL("CREATE INDEX IF NOT EXISTS idx_mistake_point ON mistake_cards(learning_point_key, issue_type)")

                    db.execSQL("""
                        CREATE TABLE IF NOT EXISTS mistake_review_events (
                            event_id TEXT PRIMARY KEY NOT NULL,
                            card_uuid TEXT NOT NULL,
                            reviewed_at_ms INTEGER NOT NULL,
                            user_response_text TEXT NOT NULL,
                            outcome TEXT NOT NULL,
                            used_hint INTEGER NOT NULL,
                            revealed_answer INTEGER NOT NULL,
                            FOREIGN KEY(card_uuid) REFERENCES mistake_cards(uuid) ON DELETE CASCADE
                        )
                    """.trimIndent())
                    db.execSQL("CREATE INDEX IF NOT EXISTS idx_review_events_card ON mistake_review_events(card_uuid, reviewed_at_ms)")

                    db.execSQL("""
                        CREATE TABLE IF NOT EXISTS api_usage_ledger (
                            attempt_request_id TEXT PRIMARY KEY NOT NULL,
                            logical_operation_key TEXT NOT NULL,
                            operation_type TEXT NOT NULL,
                            provider_id TEXT NOT NULL,
                            model_id TEXT NOT NULL,
                            input_tokens INTEGER,
                            cached_tokens INTEGER,
                            output_tokens INTEGER,
                            thinking_tokens INTEGER,
                            audio_seconds REAL,
                            tts_chars INTEGER,
                            estimated_cost_usd REAL,
                            cost_unknown INTEGER NOT NULL,
                            pricing_version TEXT NOT NULL,
                            currency TEXT NOT NULL,
                            outcome TEXT NOT NULL,
                            created_at_ms INTEGER NOT NULL
                        )
                    """.trimIndent())

                    db.execSQL("""
                        CREATE TABLE IF NOT EXISTS learning_commits (
                            logical_operation_key TEXT PRIMARY KEY NOT NULL,
                            committed_at_ms INTEGER NOT NULL
                        )
                    """.trimIndent())

                    db.execSQL("""
                        CREATE TABLE IF NOT EXISTS exam_practice_attempts (
                            id TEXT PRIMARY KEY NOT NULL,
                            session_uuid TEXT NOT NULL,
                            item_index INTEGER NOT NULL,
                            transcript TEXT NOT NULL,
                            score INTEGER,
                            max_score INTEGER NOT NULL,
                            word_match_rate REAL,
                            eval_json TEXT,
                            created_at_ms INTEGER NOT NULL,
                            FOREIGN KEY(session_uuid) REFERENCES exam_sessions(uuid) ON DELETE CASCADE
                        )
                    """.trimIndent())
                    db.execSQL("CREATE INDEX IF NOT EXISTS idx_exam_practice_session ON exam_practice_attempts(session_uuid, item_index)")
                }

                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {
                    if (oldVersion < 2) {
                        db.execSQL("ALTER TABLE personas ADD COLUMN voice_gender TEXT NOT NULL DEFAULT 'NEUTRAL'")
                        db.execSQL("ALTER TABLE personas ADD COLUMN voice_age TEXT NOT NULL DEFAULT 'ADULT'")
                        db.execSQL("UPDATE personas SET voice_gender = 'MALE', voice_age = 'ELDER' WHERE is_built_in = 1 AND (uuid = 'persona-lotr-bag-end' OR title LIKE '%袋底洞%' OR ai_role LIKE '%比爾博%' OR ai_role LIKE '%Bilbo%')")
                        db.execSQL("UPDATE personas SET voice_gender = 'FEMALE', voice_age = 'YOUNG' WHERE is_built_in = 1 AND (uuid = 'persona-seattle-coffee' OR title LIKE '%咖啡%' OR ai_role LIKE '%Alex%')")
                        db.execSQL("UPDATE personas SET voice_gender = 'MALE', voice_age = 'ADULT' WHERE is_built_in = 1 AND (uuid = 'persona-tech-interview' OR title LIKE '%行為面試%' OR ai_role LIKE '%Jordan%')")
                    }
                    if (oldVersion < 3) {
                        db.execSQL("ALTER TABLE chat_messages ADD COLUMN eval_fail_reason TEXT")
                    }
                    if (oldVersion < 4) {
                        db.execSQL("""
                            CREATE TABLE IF NOT EXISTS exam_practice_attempts (
                                id TEXT PRIMARY KEY NOT NULL,
                                session_uuid TEXT NOT NULL,
                                item_index INTEGER NOT NULL,
                                transcript TEXT NOT NULL,
                                score INTEGER,
                                max_score INTEGER NOT NULL,
                                word_match_rate REAL,
                                eval_json TEXT,
                                created_at_ms INTEGER NOT NULL,
                                FOREIGN KEY(session_uuid) REFERENCES exam_sessions(uuid) ON DELETE CASCADE
                            )
                        """.trimIndent())
                        db.execSQL("CREATE INDEX IF NOT EXISTS idx_exam_practice_session ON exam_practice_attempts(session_uuid, item_index)")
                    }
                }
            })
            .build()
    )

    private val db: SupportSQLiteDatabase
        get() = openHelper.writableDatabase

    override suspend fun <T> runInTransaction(block: suspend () -> T): T {
        if (inTx.get() == true) {
            return block()
        }
        return txMutex.withLock {
            withContext(Dispatchers.IO) {
                val database = db
                database.beginTransaction()
                inTx.set(true)
                try {
                    val result = block()
                    database.setTransactionSuccessful()
                    result
                } finally {
                    inTx.set(false)
                    database.endTransaction()
                }
            }
        }
    }

    override suspend fun getGlobalDbGeneration(): Long = withContext(Dispatchers.IO) {
        db.query("SELECT meta_value FROM app_meta WHERE meta_key = ?", arrayOf("global_db_generation")).use { c ->
            if (c.moveToFirst()) c.getString(0).toLongOrNull() ?: 1L else 1L
        }
    }

    override suspend fun incrementGlobalDbGeneration(): Long = withContext(Dispatchers.IO) {
        val next = getGlobalDbGeneration() + 1L
        val cv = ContentValues().apply {
            put("meta_key", "global_db_generation")
            put("meta_value", next.toString())
        }
        db.insert("app_meta", SQLiteDatabase.CONFLICT_REPLACE, cv)
        next
    }

    override suspend fun listPersonas(): List<PersonaCard> = withContext(Dispatchers.IO) {
        val list = mutableListOf<PersonaCard>()
        db.query("SELECT * FROM personas ORDER BY updated_at_ms DESC", emptyArray()).use { c ->
            while (c.moveToNext()) list += readPersona(c)
        }
        list
    }

    override suspend fun getPersona(uuid: String): PersonaCard? = withContext(Dispatchers.IO) {
        db.query("SELECT * FROM personas WHERE uuid = ?", arrayOf(uuid)).use { c ->
            if (c.moveToFirst()) readPersona(c) else null
        }
    }

    override suspend fun upsertPersona(persona: PersonaCard) {
        withContext(Dispatchers.IO) {
            val cv = ContentValues().apply {
                put("uuid", persona.uuid)
                put("title", persona.title)
                put("universe_or_scene", persona.universeOrScene)
                put("user_role", persona.userRole)
                put("ai_role", persona.aiRole)
                put("lore_context", persona.loreContext)
                put("ai_personality", persona.aiPersonality)
                put("opening_line", persona.openingLine)
                put("missions_json", json.encodeToString(persona.missions))
                put("speech_style", persona.speechStyle.name)
                put("tts_provider", persona.ttsProvider.name)
                put("cloud_voice_id", persona.cloudVoiceId)
                put("native_accent_tag", persona.nativeAccentTag)
                put("voice_gender", persona.voiceGender.name)
                put("voice_age", persona.voiceAge.name)
                put("is_built_in", if (persona.isBuiltIn) 1 else 0)
                put("updated_at_ms", persona.updatedAtEpochMs)
            }
            upsertRow("personas", cv, "uuid = ?", arrayOf(persona.uuid))
        }
    }

    override suspend fun deletePersona(uuid: String) {
        withContext(Dispatchers.IO) {
            db.delete("personas", "uuid = ?", arrayOf(uuid))
        }
    }

    override suspend fun listChatSessions(): List<ChatSession> = withContext(Dispatchers.IO) {
        val list = mutableListOf<ChatSession>()
        db.query("SELECT * FROM chat_sessions ORDER BY updated_at_ms DESC", emptyArray()).use { c ->
            while (c.moveToNext()) list += readChatSession(c)
        }
        list
    }

    override suspend fun getChatSession(uuid: String): ChatSession? = withContext(Dispatchers.IO) {
        db.query("SELECT * FROM chat_sessions WHERE uuid = ?", arrayOf(uuid)).use { c ->
            if (c.moveToFirst()) readChatSession(c) else null
        }
    }

    override suspend fun upsertChatSession(session: ChatSession) {
        withContext(Dispatchers.IO) {
            val cv = ContentValues().apply {
                put("uuid", session.uuid)
                put("persona_uuid", session.personaUuid)
                put("title", session.title)
                put("completed_missions_json", json.encodeToString(session.completedMissionIds))
                put("rolling_summary", session.rollingSummary)
                put("immersive_eval_mode", if (session.immersiveEvalMode) 1 else 0)
                put("created_at_ms", session.createdAtEpochMs)
                put("updated_at_ms", session.updatedAtEpochMs)
            }
            upsertRow("chat_sessions", cv, "uuid = ?", arrayOf(session.uuid))
        }
    }

    override suspend fun deleteChatSession(uuid: String) {
        withContext(Dispatchers.IO) {
            db.delete("chat_sessions", "uuid = ?", arrayOf(uuid))
        }
    }

    override suspend fun listChatMessages(sessionUuid: String): List<ChatMessage> = withContext(Dispatchers.IO) {
        val list = mutableListOf<ChatMessage>()
        db.query("SELECT * FROM chat_messages WHERE session_uuid = ? ORDER BY created_at_ms ASC", arrayOf(sessionUuid)).use { c ->
            while (c.moveToNext()) list += readChatMessage(c)
        }
        list
    }

    override suspend fun upsertChatMessage(message: ChatMessage) {
        withContext(Dispatchers.IO) {
            val cv = ContentValues().apply {
                put("uuid", message.uuid)
                put("session_uuid", message.sessionUuid)
                put("is_user", if (message.isUser) 1 else 0)
                put("text", message.text)
                put("input_source", message.inputSource.name)
                put("user_edited_transcript", if (message.userEditedTranscript) 1 else 0)
                if (message.evalStatus != null) put("eval_status", message.evalStatus.name) else putNull("eval_status")
                if (message.primaryIssueType != null) put("primary_issue_type", message.primaryIssueType.name) else putNull("primary_issue_type")
                if (message.evaluationJson != null) put("evaluation_json", message.evaluationJson) else putNull("evaluation_json")
                put("eval_retry_available", if (message.evalRetryAvailable) 1 else 0)
                if (message.evalFailReason != null) put("eval_fail_reason", message.evalFailReason) else putNull("eval_fail_reason")
                put("prompt_version", message.promptVersion)
                put("model_used", message.modelUsed)
                put("created_at_ms", message.createdAtEpochMs)
            }
            upsertRow("chat_messages", cv, "uuid = ?", arrayOf(message.uuid))
        }
    }

    override suspend fun listExamSessions(): List<ExamSession> = withContext(Dispatchers.IO) {
        val list = mutableListOf<ExamSession>()
        db.query("SELECT * FROM exam_sessions ORDER BY updated_at_ms DESC", emptyArray()).use { c ->
            while (c.moveToNext()) list += readExamSession(c)
        }
        list
    }

    override suspend fun getExamSession(uuid: String): ExamSession? = withContext(Dispatchers.IO) {
        db.query("SELECT * FROM exam_sessions WHERE uuid = ?", arrayOf(uuid)).use { c ->
            if (c.moveToFirst()) readExamSession(c) else null
        }
    }

    override suspend fun upsertExamSession(session: ExamSession) {
        withContext(Dispatchers.IO) {
            val cv = ContentValues().apply {
                put("uuid", session.uuid)
                put("exam_type", session.examType.name)
                put("target_level_label", session.targetLevelLabel)
                put("exam_config_version", session.examConfigVersion)
                put("captured_global_db_gen", session.capturedGlobalDbGeneration)
                put("simulation_modified", if (session.simulationModified) 1 else 0)
                put("completed", if (session.completed) 1 else 0)
                if (session.summaryReportJson != null) put("summary_report_json", session.summaryReportJson) else putNull("summary_report_json")
                put("created_at_ms", session.createdAtEpochMs)
                put("updated_at_ms", session.updatedAtEpochMs)
            }
            upsertRow("exam_sessions", cv, "uuid = ?", arrayOf(session.uuid))
        }
    }

    override suspend fun deleteExamSession(uuid: String) {
        withContext(Dispatchers.IO) {
            cancelPendingJobsForSession(uuid)
            db.delete("exam_sessions", "uuid = ?", arrayOf(uuid))
        }
    }

    override suspend fun listExamTurns(sessionUuid: String): List<ExamTurn> = withContext(Dispatchers.IO) {
        val list = mutableListOf<ExamTurn>()
        db.query("SELECT * FROM exam_turns WHERE session_uuid = ? ORDER BY item_index ASC", arrayOf(sessionUuid)).use { c ->
            while (c.moveToNext()) list += readExamTurn(c)
        }
        list
    }

    override suspend fun listAllExamTurns(): List<ExamTurn> = withContext(Dispatchers.IO) {
        val list = mutableListOf<ExamTurn>()
        db.query("SELECT * FROM exam_turns", emptyArray()).use { c ->
            while (c.moveToNext()) list += readExamTurn(c)
        }
        list
    }

    override suspend fun getExamTurn(attemptId: String): ExamTurn? = withContext(Dispatchers.IO) {
        db.query("SELECT * FROM exam_turns WHERE attempt_id = ?", arrayOf(attemptId)).use { c ->
            if (c.moveToFirst()) readExamTurn(c) else null
        }
    }

    override suspend fun upsertExamTurn(turn: ExamTurn) {
        withContext(Dispatchers.IO) {
            val cv = ContentValues().apply {
                put("attempt_id", turn.attemptId)
                put("session_uuid", turn.sessionUuid)
                put("item_index", turn.itemIndex)
                put("task_kind", turn.taskKind.name)
                put("item_snapshot_json", turn.itemSnapshotJson)
                put("flow_state", turn.flowState.name)
                put("captured_global_db_gen", turn.capturedGlobalDbGeneration)
                if (turn.tempAudioPath != null) put("temp_audio_path", turn.tempAudioPath) else putNull("temp_audio_path")
                if (turn.finalAudioPath != null) put("final_audio_path", turn.finalAudioPath) else putNull("final_audio_path")
                put("audio_file_present", if (turn.audioFilePresent) 1 else 0)
                put("recorded_duration_ms", turn.recordedDurationMs)
                if (turn.transcriptText != null) put("transcript_text", turn.transcriptText) else putNull("transcript_text")
                put("transcript_source", turn.transcriptSource)
                if (turn.werDiffRate != null) put("wer_diff_rate", turn.werDiffRate) else putNull("wer_diff_rate")
                put("wer_unassessable", if (turn.werUnassessable) 1 else 0)
                if (turn.evalJson != null) put("eval_json", turn.evalJson) else putNull("eval_json")
                put("simulation_modified", if (turn.simulationModified) 1 else 0)
                if (turn.interruptionReason != null) put("interruption_reason", turn.interruptionReason) else putNull("interruption_reason")
                put("updated_at_ms", turn.updatedAtEpochMs)
            }
            upsertRow("exam_turns", cv, "attempt_id = ?", arrayOf(turn.attemptId))
        }
    }

    override suspend fun deleteExamTurn(attemptId: String) {
        withContext(Dispatchers.IO) {
            cancelPendingJobForAttempt(attemptId)
            db.delete("exam_turns", "attempt_id = ?", arrayOf(attemptId))
        }
    }

    override suspend fun listPendingJobs(): List<PendingJob> = withContext(Dispatchers.IO) {
        val list = mutableListOf<PendingJob>()
        db.query("SELECT * FROM pending_jobs", emptyArray()).use { c ->
            while (c.moveToNext()) list += readPendingJob(c)
        }
        list
    }

    override suspend fun listDispatchableJobs(): List<PendingJob> = withContext(Dispatchers.IO) {
        val list = mutableListOf<PendingJob>()
        db.query(
            "SELECT * FROM pending_jobs WHERE canceled = 0 AND status IN (?, ?)",
            arrayOf(PendingJobStatus.QUEUED.name, PendingJobStatus.RETRY_WAIT.name)
        ).use { c ->
            while (c.moveToNext()) list += readPendingJob(c)
        }
        list
    }

    override suspend fun getPendingJob(jobId: String): PendingJob? = withContext(Dispatchers.IO) {
        db.query("SELECT * FROM pending_jobs WHERE job_id = ?", arrayOf(jobId)).use { c ->
            if (c.moveToFirst()) readPendingJob(c) else null
        }
    }

    override suspend fun insertPendingJobIfAbsent(job: PendingJob): Boolean = withContext(Dispatchers.IO) {
        val rowId = db.insert("pending_jobs", SQLiteDatabase.CONFLICT_IGNORE, pendingJobCv(job))
        rowId != -1L
    }

    override suspend fun upsertPendingJob(job: PendingJob) {
        withContext(Dispatchers.IO) {
            upsertRow("pending_jobs", pendingJobCv(job), "job_id = ?", arrayOf(job.jobId))
        }
    }

    override suspend fun cancelPendingJobForAttempt(attemptId: String) {
        withContext(Dispatchers.IO) {
            val cv = ContentValues().apply { put("canceled", 1) }
            db.update("pending_jobs", SQLiteDatabase.CONFLICT_ABORT, cv, "attempt_id = ?", arrayOf(attemptId))
        }
    }

    override suspend fun cancelPendingJobsForSession(sessionUuid: String) {
        withContext(Dispatchers.IO) {
            val cv = ContentValues().apply { put("canceled", 1) }
            db.update("pending_jobs", SQLiteDatabase.CONFLICT_ABORT, cv, "session_uuid = ?", arrayOf(sessionUuid))
        }
    }

    override suspend fun cancelAllPendingJobs() {
        withContext(Dispatchers.IO) {
            val cv = ContentValues().apply { put("canceled", 1) }
            db.update("pending_jobs", SQLiteDatabase.CONFLICT_ABORT, cv, null, null)
        }
    }

    override suspend fun listMistakeCards(): List<MistakeCard> = withContext(Dispatchers.IO) {
        val list = mutableListOf<MistakeCard>()
        db.query("SELECT * FROM mistake_cards ORDER BY due_at_ms ASC", emptyArray()).use { c ->
            while (c.moveToNext()) list += readMistakeCard(c)
        }
        list
    }

    override suspend fun getMistakeCard(uuid: String): MistakeCard? = withContext(Dispatchers.IO) {
        db.query("SELECT * FROM mistake_cards WHERE uuid = ?", arrayOf(uuid)).use { c ->
            if (c.moveToFirst()) readMistakeCard(c) else null
        }
    }

    override suspend fun findMistakeCardByPoint(learningPointKey: String, issueType: IssueType): MistakeCard? =
        withContext(Dispatchers.IO) {
            db.query(
                "SELECT * FROM mistake_cards WHERE learning_point_key = ? AND issue_type = ? LIMIT 1",
                arrayOf(learningPointKey, issueType.name)
            ).use { c -> if (c.moveToFirst()) readMistakeCard(c) else null }
        }

    override suspend fun upsertMistakeCard(card: MistakeCard) {
        withContext(Dispatchers.IO) {
            val cv = ContentValues().apply {
                put("uuid", card.uuid)
                put("learning_point_key", card.learningPointKey)
                put("issue_type", card.issueType.name)
                put("context_scenario", card.contextScenario)
                put("intended_meaning_zh", card.intendedMeaningZh)
                put("original_mistake_evidence", card.originalMistakeEvidence)
                put("corrected_text", card.correctedText)
                put("target_expressions_json", json.encodeToString(card.targetExpressions))
                put("explanation_zh", card.explanationZh)
                put("sm2_repetitions", card.sm2Repetitions)
                put("sm2_interval_days", card.sm2IntervalDays)
                put("sm2_ease_factor", card.sm2EaseFactor)
                put("due_at_ms", card.dueAtEpochMs)
                put("updated_at_ms", card.updatedAtEpochMs)
            }
            upsertRow("mistake_cards", cv, "uuid = ?", arrayOf(card.uuid))
        }
    }

    /**
     * Updates an existing row in-place and inserts only when missing.
     * Avoids SQLite CONFLICT_REPLACE delete-then-insert behavior that fires ON DELETE CASCADE!
     */
    private fun upsertRow(
        table: String,
        cv: ContentValues,
        whereClause: String,
        whereArgs: Array<String>
    ) {
        val updated = db.update(table, SQLiteDatabase.CONFLICT_ABORT, cv, whereClause, whereArgs)
        if (updated == 0) {
            db.insert(table, SQLiteDatabase.CONFLICT_ABORT, cv)
        }
    }

    override suspend fun deleteMistakeCard(uuid: String) {
        withContext(Dispatchers.IO) {
            db.delete("mistake_cards", "uuid = ?", arrayOf(uuid))
        }
    }

    override suspend fun listReviewEvents(cardUuid: String?): List<MistakeReviewEvent> = withContext(Dispatchers.IO) {
        val list = mutableListOf<MistakeReviewEvent>()
        val cursor = if (cardUuid == null) {
            db.query("SELECT * FROM mistake_review_events ORDER BY reviewed_at_ms ASC", emptyArray())
        } else {
            db.query(
                "SELECT * FROM mistake_review_events WHERE card_uuid = ? ORDER BY reviewed_at_ms ASC",
                arrayOf(cardUuid)
            )
        }
        cursor.use { c ->
            while (c.moveToNext()) list += readReviewEvent(c)
        }
        list
    }

    override suspend fun insertReviewEventIfAbsent(event: MistakeReviewEvent) {
        withContext(Dispatchers.IO) {
            val cv = ContentValues().apply {
                put("event_id", event.eventId)
                put("card_uuid", event.cardUuid)
                put("reviewed_at_ms", event.reviewedAtEpochMs)
                put("user_response_text", event.userResponseText)
                put("outcome", event.outcome.name)
                put("used_hint", if (event.usedHint) 1 else 0)
                put("revealed_answer", if (event.revealedAnswer) 1 else 0)
            }
            db.insert("mistake_review_events", SQLiteDatabase.CONFLICT_IGNORE, cv)
        }
    }

    override suspend fun listUsageEntries(): List<ApiUsageEntry> = withContext(Dispatchers.IO) {
        val list = mutableListOf<ApiUsageEntry>()
        db.query("SELECT * FROM api_usage_ledger ORDER BY created_at_ms DESC", emptyArray()).use { c ->
            while (c.moveToNext()) list += readUsageEntry(c)
        }
        list
    }

    override suspend fun getUsageEntry(attemptRequestId: String): ApiUsageEntry? = withContext(Dispatchers.IO) {
        db.query("SELECT * FROM api_usage_ledger WHERE attempt_request_id = ?", arrayOf(attemptRequestId)).use { c ->
            if (c.moveToFirst()) readUsageEntry(c) else null
        }
    }

    override suspend fun insertUsageEntryIfAbsent(entry: ApiUsageEntry): Boolean = withContext(Dispatchers.IO) {
        val cv = ContentValues().apply {
            put("attempt_request_id", entry.attemptRequestId)
            put("logical_operation_key", entry.logicalOperationKey)
            put("operation_type", entry.operationType)
            put("provider_id", entry.providerId.name)
            put("model_id", entry.modelId)
            if (entry.inputTokens != null) put("input_tokens", entry.inputTokens) else putNull("input_tokens")
            if (entry.cachedTokens != null) put("cached_tokens", entry.cachedTokens) else putNull("cached_tokens")
            if (entry.outputTokens != null) put("output_tokens", entry.outputTokens) else putNull("output_tokens")
            if (entry.thinkingTokens != null) put("thinking_tokens", entry.thinkingTokens) else putNull("thinking_tokens")
            if (entry.audioSeconds != null) put("audio_seconds", entry.audioSeconds) else putNull("audio_seconds")
            if (entry.ttsChars != null) put("tts_chars", entry.ttsChars) else putNull("tts_chars")
            if (entry.estimatedCostUsd != null) put("estimated_cost_usd", entry.estimatedCostUsd) else putNull("estimated_cost_usd")
            put("cost_unknown", if (entry.costUnknown) 1 else 0)
            put("pricing_version", entry.pricingVersion)
            put("currency", entry.currency)
            put("outcome", entry.outcome.name)
            put("created_at_ms", entry.createdAtEpochMs)
        }
        db.insert("api_usage_ledger", SQLiteDatabase.CONFLICT_IGNORE, cv) != -1L
    }

    override suspend fun hasLearningCommit(logicalOperationKey: String): Boolean = withContext(Dispatchers.IO) {
        db.query("SELECT 1 FROM learning_commits WHERE logical_operation_key = ?", arrayOf(logicalOperationKey)).use { c ->
            c.moveToFirst()
        }
    }

    override suspend fun recordLearningCommitIfAbsent(
        logicalOperationKey: String,
        committedAtEpochMs: Long
    ): Boolean = withContext(Dispatchers.IO) {
        val cv = ContentValues().apply {
            put("logical_operation_key", logicalOperationKey)
            put("committed_at_ms", committedAtEpochMs)
        }
        db.insert("learning_commits", SQLiteDatabase.CONFLICT_IGNORE, cv) != -1L
    }

    override suspend fun isPersonaVoiceInferred(personaUuid: String): Boolean = withContext(Dispatchers.IO) {
        db.query(
            "SELECT 1 FROM app_meta WHERE meta_key = ?",
            arrayOf("voice_inferred:$personaUuid")
        ).use { c -> c.moveToFirst() }
    }

    override suspend fun markPersonaVoiceInferred(personaUuid: String) {
        withContext(Dispatchers.IO) {
            val cv = ContentValues().apply {
                put("meta_key", "voice_inferred:$personaUuid")
                put("meta_value", "1")
            }
            upsertRow("app_meta", cv, "meta_key = ?", arrayOf("voice_inferred:$personaUuid"))
        }
    }

    override suspend fun isStarterSampleCardSeeded(): Boolean = withContext(Dispatchers.IO) {
        db.query(
            "SELECT 1 FROM app_meta WHERE meta_key = ?",
            arrayOf("starter_sample_card_seeded")
        ).use { c -> c.moveToFirst() }
    }

    override suspend fun markStarterSampleCardSeeded() {
        withContext(Dispatchers.IO) {
            val cv = ContentValues().apply {
                put("meta_key", "starter_sample_card_seeded")
                put("meta_value", "1")
            }
            upsertRow("app_meta", cv, "meta_key = ?", arrayOf("starter_sample_card_seeded"))
        }
    }

    override suspend fun clearAllUserContentForReplace() {
        withContext(Dispatchers.IO) {
            db.delete("mistake_review_events", null, null)
            db.delete("mistake_cards", null, null)
            db.delete("exam_practice_attempts", null, null)
            db.delete("exam_turns", null, null)
            db.delete("exam_sessions", null, null)
            db.delete("chat_messages", null, null)
            db.delete("chat_sessions", null, null)
            db.delete("personas", null, null)
            db.delete("app_meta", "meta_key LIKE 'voice_inferred:%'", null)
            cancelAllPendingJobs()
        }
    }

    override suspend fun listPracticeAttempts(sessionUuid: String): List<ExamPracticeAttempt> = withContext(Dispatchers.IO) {
        val out = mutableListOf<ExamPracticeAttempt>()
        db.query(
            "SELECT * FROM exam_practice_attempts WHERE session_uuid = ? ORDER BY created_at_ms ASC",
            arrayOf(sessionUuid)
        ).use { c ->
            while (c.moveToNext()) {
                val scoreIdx = c.getColumnIndexOrThrow("score")
                val werIdx = c.getColumnIndexOrThrow("word_match_rate")
                val evalIdx = c.getColumnIndexOrThrow("eval_json")
                out += ExamPracticeAttempt(
                    id = c.getString(c.getColumnIndexOrThrow("id")),
                    sessionUuid = c.getString(c.getColumnIndexOrThrow("session_uuid")),
                    itemIndex = c.getInt(c.getColumnIndexOrThrow("item_index")),
                    transcript = c.getString(c.getColumnIndexOrThrow("transcript")),
                    score = if (c.isNull(scoreIdx)) null else c.getInt(scoreIdx),
                    maxScore = c.getInt(c.getColumnIndexOrThrow("max_score")),
                    wordMatchRate = if (c.isNull(werIdx)) null else c.getDouble(werIdx),
                    evalJson = if (c.isNull(evalIdx)) null else c.getString(evalIdx),
                    createdAtEpochMs = c.getLong(c.getColumnIndexOrThrow("created_at_ms"))
                )
            }
        }
        out
    }

    override suspend fun insertPracticeAttempt(attempt: ExamPracticeAttempt) {
        withContext(Dispatchers.IO) {
            val cv = ContentValues().apply {
                put("id", attempt.id)
                put("session_uuid", attempt.sessionUuid)
                put("item_index", attempt.itemIndex)
                put("transcript", attempt.transcript)
                if (attempt.score != null) put("score", attempt.score) else putNull("score")
                put("max_score", attempt.maxScore)
                if (attempt.wordMatchRate != null) put("word_match_rate", attempt.wordMatchRate) else putNull("word_match_rate")
                if (attempt.evalJson != null) put("eval_json", attempt.evalJson) else putNull("eval_json")
                put("created_at_ms", attempt.createdAtEpochMs)
            }
            upsertRow("exam_practice_attempts", cv, "id = ?", arrayOf(attempt.id))
        }
    }

    private fun pendingJobCv(job: PendingJob) = ContentValues().apply {
        put("job_id", job.jobId)
        put("attempt_id", job.attemptId)
        put("session_uuid", job.sessionUuid)
        put("captured_global_db_gen", job.capturedGlobalDbGeneration)
        put("status", job.status.name)
        put("canceled", if (job.canceled) 1 else 0)
        put("attempt_count", job.attemptCount)
        if (job.lastError != null) put("last_error", job.lastError) else putNull("last_error")
        put("updated_at_ms", job.updatedAtEpochMs)
    }

    private fun readPersona(c: android.database.Cursor): PersonaCard = PersonaCard(
        uuid = c.getString(c.getColumnIndexOrThrow("uuid")),
        title = c.getString(c.getColumnIndexOrThrow("title")),
        universeOrScene = c.getString(c.getColumnIndexOrThrow("universe_or_scene")),
        userRole = c.getString(c.getColumnIndexOrThrow("user_role")),
        aiRole = c.getString(c.getColumnIndexOrThrow("ai_role")),
        loreContext = c.getString(c.getColumnIndexOrThrow("lore_context")),
        aiPersonality = c.getString(c.getColumnIndexOrThrow("ai_personality")),
        openingLine = c.getString(c.getColumnIndexOrThrow("opening_line")),
        missions = json.decodeFromString(c.getString(c.getColumnIndexOrThrow("missions_json"))),
        speechStyle = AiSpeechStyle.valueOf(c.getString(c.getColumnIndexOrThrow("speech_style"))),
        ttsProvider = TtsProvider.valueOf(c.getString(c.getColumnIndexOrThrow("tts_provider"))),
        cloudVoiceId = c.getString(c.getColumnIndexOrThrow("cloud_voice_id")),
        nativeAccentTag = c.getString(c.getColumnIndexOrThrow("native_accent_tag")),
        voiceGender = c.getColumnIndex("voice_gender").takeIf { it >= 0 }
            ?.let { idx -> runCatching { VoiceGender.valueOf(c.getString(idx)) }.getOrDefault(VoiceGender.NEUTRAL) }
            ?: VoiceGender.NEUTRAL,
        voiceAge = c.getColumnIndex("voice_age").takeIf { it >= 0 }
            ?.let { idx -> runCatching { VoiceAge.valueOf(c.getString(idx)) }.getOrDefault(VoiceAge.ADULT) }
            ?: VoiceAge.ADULT,
        isBuiltIn = c.getInt(c.getColumnIndexOrThrow("is_built_in")) == 1,
        updatedAtEpochMs = c.getLong(c.getColumnIndexOrThrow("updated_at_ms"))
    )

    private fun readChatSession(c: android.database.Cursor): ChatSession = ChatSession(
        uuid = c.getString(c.getColumnIndexOrThrow("uuid")),
        personaUuid = c.getString(c.getColumnIndexOrThrow("persona_uuid")),
        title = c.getString(c.getColumnIndexOrThrow("title")),
        completedMissionIds = json.decodeFromString(c.getString(c.getColumnIndexOrThrow("completed_missions_json"))),
        rollingSummary = c.getString(c.getColumnIndexOrThrow("rolling_summary")),
        immersiveEvalMode = c.getInt(c.getColumnIndexOrThrow("immersive_eval_mode")) == 1,
        createdAtEpochMs = c.getLong(c.getColumnIndexOrThrow("created_at_ms")),
        updatedAtEpochMs = c.getLong(c.getColumnIndexOrThrow("updated_at_ms"))
    )

    private fun readChatMessage(c: android.database.Cursor): ChatMessage {
        val statusIdx = c.getColumnIndexOrThrow("eval_status")
        val issueIdx = c.getColumnIndexOrThrow("primary_issue_type")
        val evalJsonIdx = c.getColumnIndexOrThrow("evaluation_json")
        val failReasonIdx = c.getColumnIndex("eval_fail_reason")
        return ChatMessage(
            uuid = c.getString(c.getColumnIndexOrThrow("uuid")),
            sessionUuid = c.getString(c.getColumnIndexOrThrow("session_uuid")),
            isUser = c.getInt(c.getColumnIndexOrThrow("is_user")) == 1,
            text = c.getString(c.getColumnIndexOrThrow("text")),
            inputSource = InputSource.valueOf(c.getString(c.getColumnIndexOrThrow("input_source"))),
            userEditedTranscript = c.getInt(c.getColumnIndexOrThrow("user_edited_transcript")) == 1,
            evalStatus = if (c.isNull(statusIdx)) null else EvalStatus.valueOf(c.getString(statusIdx)),
            primaryIssueType = if (c.isNull(issueIdx)) null else IssueType.valueOf(c.getString(issueIdx)),
            evaluationJson = if (c.isNull(evalJsonIdx)) null else c.getString(evalJsonIdx),
            evalRetryAvailable = c.getInt(c.getColumnIndexOrThrow("eval_retry_available")) == 1,
            evalFailReason = if (failReasonIdx >= 0 && !c.isNull(failReasonIdx)) c.getString(failReasonIdx) else null,
            promptVersion = c.getString(c.getColumnIndexOrThrow("prompt_version")),
            modelUsed = c.getString(c.getColumnIndexOrThrow("model_used")),
            createdAtEpochMs = c.getLong(c.getColumnIndexOrThrow("created_at_ms"))
        )
    }

    private fun readExamSession(c: android.database.Cursor): ExamSession {
        val summaryIdx = c.getColumnIndexOrThrow("summary_report_json")
        return ExamSession(
            uuid = c.getString(c.getColumnIndexOrThrow("uuid")),
            examType = ExamType.valueOf(c.getString(c.getColumnIndexOrThrow("exam_type"))),
            targetLevelLabel = c.getString(c.getColumnIndexOrThrow("target_level_label")),
            examConfigVersion = c.getString(c.getColumnIndexOrThrow("exam_config_version")),
            capturedGlobalDbGeneration = c.getLong(c.getColumnIndexOrThrow("captured_global_db_gen")),
            simulationModified = c.getInt(c.getColumnIndexOrThrow("simulation_modified")) == 1,
            completed = c.getInt(c.getColumnIndexOrThrow("completed")) == 1,
            summaryReportJson = if (c.isNull(summaryIdx)) null else c.getString(summaryIdx),
            createdAtEpochMs = c.getLong(c.getColumnIndexOrThrow("created_at_ms")),
            updatedAtEpochMs = c.getLong(c.getColumnIndexOrThrow("updated_at_ms"))
        )
    }

    private fun readExamTurn(c: android.database.Cursor): ExamTurn {
        val tempIdx = c.getColumnIndexOrThrow("temp_audio_path")
        val finalIdx = c.getColumnIndexOrThrow("final_audio_path")
        val trIdx = c.getColumnIndexOrThrow("transcript_text")
        val werIdx = c.getColumnIndexOrThrow("wer_diff_rate")
        val evalIdx = c.getColumnIndexOrThrow("eval_json")
        val intIdx = c.getColumnIndexOrThrow("interruption_reason")
        return ExamTurn(
            attemptId = c.getString(c.getColumnIndexOrThrow("attempt_id")),
            sessionUuid = c.getString(c.getColumnIndexOrThrow("session_uuid")),
            itemIndex = c.getInt(c.getColumnIndexOrThrow("item_index")),
            taskKind = ExamTaskKind.valueOf(c.getString(c.getColumnIndexOrThrow("task_kind"))),
            itemSnapshotJson = c.getString(c.getColumnIndexOrThrow("item_snapshot_json")),
            flowState = ExamTurnFlowState.valueOf(c.getString(c.getColumnIndexOrThrow("flow_state"))),
            capturedGlobalDbGeneration = c.getLong(c.getColumnIndexOrThrow("captured_global_db_gen")),
            tempAudioPath = if (c.isNull(tempIdx)) null else c.getString(tempIdx),
            finalAudioPath = if (c.isNull(finalIdx)) null else c.getString(finalIdx),
            audioFilePresent = c.getInt(c.getColumnIndexOrThrow("audio_file_present")) == 1,
            recordedDurationMs = c.getLong(c.getColumnIndexOrThrow("recorded_duration_ms")),
            transcriptText = if (c.isNull(trIdx)) null else c.getString(trIdx),
            transcriptSource = c.getString(c.getColumnIndexOrThrow("transcript_source")),
            werDiffRate = if (c.isNull(werIdx)) null else c.getDouble(werIdx),
            werUnassessable = c.getInt(c.getColumnIndexOrThrow("wer_unassessable")) == 1,
            evalJson = if (c.isNull(evalIdx)) null else c.getString(evalIdx),
            simulationModified = c.getInt(c.getColumnIndexOrThrow("simulation_modified")) == 1,
            interruptionReason = if (c.isNull(intIdx)) null else c.getString(intIdx),
            updatedAtEpochMs = c.getLong(c.getColumnIndexOrThrow("updated_at_ms"))
        )
    }

    private fun readPendingJob(c: android.database.Cursor): PendingJob {
        val errIdx = c.getColumnIndexOrThrow("last_error")
        return PendingJob(
            jobId = c.getString(c.getColumnIndexOrThrow("job_id")),
            attemptId = c.getString(c.getColumnIndexOrThrow("attempt_id")),
            sessionUuid = c.getString(c.getColumnIndexOrThrow("session_uuid")),
            capturedGlobalDbGeneration = c.getLong(c.getColumnIndexOrThrow("captured_global_db_gen")),
            status = PendingJobStatus.valueOf(c.getString(c.getColumnIndexOrThrow("status"))),
            canceled = c.getInt(c.getColumnIndexOrThrow("canceled")) == 1,
            attemptCount = c.getInt(c.getColumnIndexOrThrow("attempt_count")),
            lastError = if (c.isNull(errIdx)) null else c.getString(errIdx),
            updatedAtEpochMs = c.getLong(c.getColumnIndexOrThrow("updated_at_ms"))
        )
    }

    private fun readMistakeCard(c: android.database.Cursor): MistakeCard = MistakeCard(
        uuid = c.getString(c.getColumnIndexOrThrow("uuid")),
        learningPointKey = c.getString(c.getColumnIndexOrThrow("learning_point_key")),
        issueType = IssueType.valueOf(c.getString(c.getColumnIndexOrThrow("issue_type"))),
        contextScenario = c.getString(c.getColumnIndexOrThrow("context_scenario")),
        intendedMeaningZh = c.getString(c.getColumnIndexOrThrow("intended_meaning_zh")),
        originalMistakeEvidence = c.getString(c.getColumnIndexOrThrow("original_mistake_evidence")),
        correctedText = c.getString(c.getColumnIndexOrThrow("corrected_text")),
        targetExpressions = json.decodeFromString(c.getString(c.getColumnIndexOrThrow("target_expressions_json"))),
        explanationZh = c.getString(c.getColumnIndexOrThrow("explanation_zh")),
        sm2Repetitions = c.getInt(c.getColumnIndexOrThrow("sm2_repetitions")),
        sm2IntervalDays = c.getInt(c.getColumnIndexOrThrow("sm2_interval_days")),
        sm2EaseFactor = c.getDouble(c.getColumnIndexOrThrow("sm2_ease_factor")),
        dueAtEpochMs = c.getLong(c.getColumnIndexOrThrow("due_at_ms")),
        updatedAtEpochMs = c.getLong(c.getColumnIndexOrThrow("updated_at_ms"))
    )

    private fun readReviewEvent(c: android.database.Cursor): MistakeReviewEvent = MistakeReviewEvent(
        eventId = c.getString(c.getColumnIndexOrThrow("event_id")),
        cardUuid = c.getString(c.getColumnIndexOrThrow("card_uuid")),
        reviewedAtEpochMs = c.getLong(c.getColumnIndexOrThrow("reviewed_at_ms")),
        userResponseText = c.getString(c.getColumnIndexOrThrow("user_response_text")),
        outcome = FlashcardOutcome.valueOf(c.getString(c.getColumnIndexOrThrow("outcome"))),
        usedHint = c.getInt(c.getColumnIndexOrThrow("used_hint")) == 1,
        revealedAnswer = c.getInt(c.getColumnIndexOrThrow("revealed_answer")) == 1
    )

    private fun readUsageEntry(c: android.database.Cursor): ApiUsageEntry {
        fun optInt(col: String): Int? = c.getColumnIndexOrThrow(col).let { if (c.isNull(it)) null else c.getInt(it) }
        fun optDouble(col: String): Double? = c.getColumnIndexOrThrow(col).let { if (c.isNull(it)) null else c.getDouble(it) }
        return ApiUsageEntry(
            attemptRequestId = c.getString(c.getColumnIndexOrThrow("attempt_request_id")),
            logicalOperationKey = c.getString(c.getColumnIndexOrThrow("logical_operation_key")),
            operationType = c.getString(c.getColumnIndexOrThrow("operation_type")),
            providerId = ProviderId.valueOf(c.getString(c.getColumnIndexOrThrow("provider_id"))),
            modelId = c.getString(c.getColumnIndexOrThrow("model_id")),
            inputTokens = optInt("input_tokens"),
            cachedTokens = optInt("cached_tokens"),
            outputTokens = optInt("output_tokens"),
            thinkingTokens = optInt("thinking_tokens"),
            audioSeconds = optDouble("audio_seconds"),
            ttsChars = optInt("tts_chars"),
            estimatedCostUsd = optDouble("estimated_cost_usd"),
            costUnknown = c.getInt(c.getColumnIndexOrThrow("cost_unknown")) == 1,
            pricingVersion = c.getString(c.getColumnIndexOrThrow("pricing_version")),
            currency = c.getString(c.getColumnIndexOrThrow("currency")),
            outcome = UsageOutcome.valueOf(c.getString(c.getColumnIndexOrThrow("outcome"))),
            createdAtEpochMs = c.getLong(c.getColumnIndexOrThrow("created_at_ms"))
        )
    }

    companion object {
        const val SCHEMA_VERSION = 4
    }
}
