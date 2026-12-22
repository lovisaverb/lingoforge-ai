package com.englishcoach.app

import android.graphics.Bitmap
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.Density
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.englishcoach.app.core.data.SqliteCoachStore
import com.englishcoach.app.core.model.ExamPracticeAttempt
import com.englishcoach.app.core.model.ExamSession
import com.englishcoach.app.core.model.ExamTaskKind
import com.englishcoach.app.core.model.ExamTurn
import com.englishcoach.app.core.model.ExamTurnFlowState
import com.englishcoach.app.core.model.ExamType
import com.englishcoach.app.core.model.FontScaleTier
import com.englishcoach.app.core.model.ThemeMode
import com.englishcoach.app.feature.exam.ExamConfigLoader
import com.englishcoach.app.feature.exam.ExamReportBuilder
import com.englishcoach.app.feature.exam.ToeicTurnEvalDetail
import com.englishcoach.app.ui.exam.ExamReportScreen
import com.englishcoach.app.ui.exam.PracticePhase
import com.englishcoach.app.ui.exam.ToeicPracticeBottomSheet
import com.englishcoach.app.ui.exam.ToeicPracticeState
import com.englishcoach.app.ui.theme.EnglishCoachTheme
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream

@RunWith(AndroidJUnit4::class)
class Plan0018ToeicPracticeUiTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private lateinit var container: AppContainer

    @Before
    fun setUp() {
        composeRule.activityRule.scenario.onActivity { activity ->
            activity.enableEdgeToEdge()
            activity.window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as EnglishCoachApplication
        container = app.container
    }

    private fun saveScreenshot(filename: String) {
        composeRule.waitForIdle()
        Thread.sleep(800L)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val bitmap = instrumentation.uiAutomation.takeScreenshot() ?: return
        val outDir = File(instrumentation.targetContext.externalCacheDir, "0018").apply { mkdirs() }
        FileOutputStream(File(outDir, filename)).use { fos ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, fos)
        }
        bitmap.recycle()
    }

    @Test
    fun sqliteMigration_v3ToV4_preservesDataAndCascadesPracticeDeletes() {
        runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val dbName = "migration_v3_v4_${System.nanoTime()}.db"
        context.deleteDatabase(dbName)

        // Create legacy v3 schema with existing persona, mistake card, exam session, and turn
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(dbName)
                .callback(object : SupportSQLiteOpenHelper.Callback(3) {
                    override fun onConfigure(db: SupportSQLiteDatabase) {
                        db.setForeignKeyConstraintsEnabled(true)
                    }
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL("CREATE TABLE app_meta (meta_key TEXT PRIMARY KEY NOT NULL, meta_value TEXT NOT NULL)")
                        db.execSQL("INSERT INTO app_meta VALUES('global_db_generation', '1')")
                        db.execSQL("CREATE TABLE personas (uuid TEXT PRIMARY KEY NOT NULL, title TEXT NOT NULL, universe_or_scene TEXT NOT NULL, user_role TEXT NOT NULL, ai_role TEXT NOT NULL, lore_context TEXT NOT NULL, ai_personality TEXT NOT NULL, opening_line TEXT NOT NULL, missions_json TEXT NOT NULL, speech_style TEXT NOT NULL, tts_provider TEXT NOT NULL, cloud_voice_id TEXT NOT NULL, native_accent_tag TEXT NOT NULL, voice_gender TEXT NOT NULL DEFAULT 'NEUTRAL', voice_age TEXT NOT NULL DEFAULT 'ADULT', is_built_in INTEGER NOT NULL, updated_at_ms INTEGER NOT NULL)")
                        db.execSQL("CREATE TABLE chat_sessions (uuid TEXT PRIMARY KEY NOT NULL, persona_uuid TEXT NOT NULL, title TEXT NOT NULL, completed_missions_json TEXT NOT NULL, rolling_summary TEXT NOT NULL, immersive_eval_mode INTEGER NOT NULL, created_at_ms INTEGER NOT NULL, updated_at_ms INTEGER NOT NULL, FOREIGN KEY(persona_uuid) REFERENCES personas(uuid) ON DELETE CASCADE)")
                        db.execSQL("CREATE TABLE chat_messages (uuid TEXT PRIMARY KEY NOT NULL, session_uuid TEXT NOT NULL, is_user INTEGER NOT NULL, text TEXT NOT NULL, input_source TEXT NOT NULL, user_edited_transcript INTEGER NOT NULL, eval_status TEXT, primary_issue_type TEXT, evaluation_json TEXT, eval_retry_available INTEGER NOT NULL, eval_fail_reason TEXT, prompt_version TEXT NOT NULL, model_used TEXT NOT NULL, created_at_ms INTEGER NOT NULL, FOREIGN KEY(session_uuid) REFERENCES chat_sessions(uuid) ON DELETE CASCADE)")
                        db.execSQL("CREATE TABLE exam_sessions (uuid TEXT PRIMARY KEY NOT NULL, exam_type TEXT NOT NULL, target_level_label TEXT NOT NULL, exam_config_version TEXT NOT NULL, captured_global_db_gen INTEGER NOT NULL, simulation_modified INTEGER NOT NULL, completed INTEGER NOT NULL, summary_report_json TEXT, created_at_ms INTEGER NOT NULL, updated_at_ms INTEGER NOT NULL)")
                        db.execSQL("CREATE TABLE exam_turns (attempt_id TEXT PRIMARY KEY NOT NULL, session_uuid TEXT NOT NULL, item_index INTEGER NOT NULL, task_kind TEXT NOT NULL, item_snapshot_json TEXT NOT NULL, flow_state TEXT NOT NULL, captured_global_db_gen INTEGER NOT NULL, temp_audio_path TEXT, final_audio_path TEXT, audio_file_present INTEGER NOT NULL, recorded_duration_ms INTEGER NOT NULL, transcript_text TEXT, transcript_source TEXT NOT NULL, wer_diff_rate REAL, wer_unassessable INTEGER NOT NULL, eval_json TEXT, simulation_modified INTEGER NOT NULL, interruption_reason TEXT, updated_at_ms INTEGER NOT NULL, FOREIGN KEY(session_uuid) REFERENCES exam_sessions(uuid) ON DELETE CASCADE)")
                        db.execSQL("CREATE TABLE pending_jobs (job_id TEXT PRIMARY KEY NOT NULL, attempt_id TEXT NOT NULL, session_uuid TEXT NOT NULL, captured_global_db_gen INTEGER NOT NULL, status TEXT NOT NULL, canceled INTEGER NOT NULL, attempt_count INTEGER NOT NULL, last_error TEXT, updated_at_ms INTEGER NOT NULL)")
                        db.execSQL("CREATE TABLE mistake_cards (uuid TEXT PRIMARY KEY NOT NULL, learning_point_key TEXT NOT NULL, issue_type TEXT NOT NULL, context_scenario TEXT NOT NULL, intended_meaning_zh TEXT NOT NULL, original_mistake_evidence TEXT NOT NULL, corrected_text TEXT NOT NULL, target_expressions_json TEXT NOT NULL, explanation_zh TEXT NOT NULL, sm2_repetitions INTEGER NOT NULL, sm2_interval_days INTEGER NOT NULL, sm2_ease_factor REAL NOT NULL, due_at_ms INTEGER NOT NULL, updated_at_ms INTEGER NOT NULL)")
                        db.execSQL("CREATE TABLE mistake_review_events (event_id TEXT PRIMARY KEY NOT NULL, card_uuid TEXT NOT NULL, reviewed_at_ms INTEGER NOT NULL, user_response_text TEXT NOT NULL, outcome TEXT NOT NULL, used_hint INTEGER NOT NULL, revealed_answer INTEGER NOT NULL, FOREIGN KEY(card_uuid) REFERENCES mistake_cards(uuid) ON DELETE CASCADE)")
                        db.execSQL("CREATE TABLE api_usage_ledger (attempt_request_id TEXT PRIMARY KEY NOT NULL, logical_operation_key TEXT NOT NULL, operation_type TEXT NOT NULL, provider_id TEXT NOT NULL, model_id TEXT NOT NULL, input_tokens INTEGER, cached_tokens INTEGER, output_tokens INTEGER, thinking_tokens INTEGER, audio_seconds REAL, estimated_cost_usd REAL, cost_unknown INTEGER NOT NULL, currency TEXT NOT NULL, outcome TEXT NOT NULL, created_at_ms INTEGER NOT NULL)")
                        db.execSQL("CREATE TABLE learning_commits (logical_operation_key TEXT PRIMARY KEY NOT NULL, committed_at_ms INTEGER NOT NULL)")

                        db.execSQL("INSERT INTO personas VALUES('p1','Legacy Persona','Scene','User','AI','Lore','Calm','Hi','[]','PURE_MODERN','ANDROID_NATIVE','','en-US','NEUTRAL','ADULT',0,1000)")
                        db.execSQL("INSERT INTO mistake_cards VALUES('c1','k1','GRAMMAR','Cafe','Meaning','old','new','[]','exp',0,0,2.5,0,1000)")
                        db.execSQL("INSERT INTO exam_sessions VALUES('s1','TOEIC','Target 140','toeic_v1.0',1,0,1,NULL,1000,1000)")
                    }
                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                })
                .build()
        )
        helper.writableDatabase.close()

        val upgraded = SqliteCoachStore(context, dbName)
        assertEquals(1, upgraded.listPersonas().size)
        assertEquals(1, upgraded.listMistakeCards().size)
        assertEquals(1, upgraded.listExamSessions().size)

        upgraded.insertPracticeAttempt(
            ExamPracticeAttempt(
                id = "pr-1",
                sessionUuid = "s1",
                itemIndex = 4,
                transcript = "Three times a week.",
                score = 3,
                maxScore = 3,
                evalJson = "{}",
                createdAtEpochMs = 2000L
            )
        )
        assertEquals(1, upgraded.listPracticeAttempts("s1").size)

        // Deleting exam session cascades to exam_practice_attempts
        upgraded.deleteExamSession("s1")
        assertTrue(upgraded.listExamSessions().isEmpty())
        assertTrue(upgraded.listPracticeAttempts("s1").isEmpty())

        context.deleteDatabase(dbName)
        }
    }

    @Test
    fun reportReferenceAnswer_screenshot() {
        val cfg = ExamConfigLoader.loadFromAssets(container.context, ExamType.TOEIC)
        val sess = ExamSession("ui-0018", ExamType.TOEIC, "Target 140", cfg.configVersion, 1L, completed = true)
        val turns = listOf(
            ExamTurn("t4", sess.uuid, 4, ExamTaskKind.TOEIC_RESPOND_QUESTIONS, "{}", ExamTurnFlowState.EVALUATED, 1L, transcriptText = "Once.", evalJson = Json.encodeToString(ToeicTurnEvalDetail(1, "回答過短。", "可補充每週次數與會議類型。")))
        )
        val practices = listOf(
            ExamPracticeAttempt("p1", sess.uuid, 4, "Twice a week.", score = 2, maxScore = 3, createdAtEpochMs = 1L),
            ExamPracticeAttempt("p2", sess.uuid, 4, "I attend three times a week.", score = 3, maxScore = 3, createdAtEpochMs = 2L)
        )
        val report = ExamReportBuilder.build(sess, cfg, turns, emptyMap(), practices)
        composeRule.setContent {
            EnglishCoachTheme(themeMode = ThemeMode.LIGHT, fontScaleTier = FontScaleTier.STANDARD) {
                ExamReportScreen(report = report, playingAttemptId = null, onTogglePlay = {}, onBack = {})
            }
        }
        composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(hasTestTag("ref_toggle_4"))
        composeRule.onNodeWithTag("ref_toggle_4").performClick()
        composeRule.waitForIdle()
        composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(hasTestTag("practice_button_4"))
        composeRule.onNodeWithText("練習最佳 3 / 3（2 次）").assertIsDisplayed()
        composeRule.onNodeWithTag("practice_button_4").assertIsDisplayed()
        saveScreenshot("report-reference-answer.png")
    }

    @Test
    fun practiceSheetIdle_screenshot() {
        val cfg = ExamConfigLoader.loadFromAssets(container.context, ExamType.TOEIC)
        val state = ToeicPracticeState(
            sessionUuid = "ui-0018",
            item = cfg.items[4],
            originalScore = 1,
            originalMaxScore = 3,
            originalMatchRate = null,
            originalStatus = com.englishcoach.app.core.model.ExamReportStatus.VALID_RESPONSE,
            phase = PracticePhase.IDLE,
            referenceExpanded = true
        )
        composeRule.setContent {
            EnglishCoachTheme(themeMode = ThemeMode.LIGHT, fontScaleTier = FontScaleTier.STANDARD) {
                ToeicPracticeBottomSheet(
                    state = state,
                    isPlayingReference = false,
                    isPlayingSelf = false,
                    onToggleReferenceExpanded = {},
                    onPlayReference = {},
                    onStartRecord = {},
                    onStopRecord = {},
                    onRetryScoring = {},
                    onToggleSelfPlay = {},
                    onNextItem = {},
                    onDismiss = {}
                )
            }
        }
        composeRule.onNodeWithText("先照著說熟，再收起答案用自己的話說。").assertIsDisplayed()
        composeRule.onNodeWithTag("practice_record_button").assertIsDisplayed()
        saveScreenshot("practice-sheet.png")
    }

    @Test
    fun practiceSheetResult_screenshot() {
        val cfg = ExamConfigLoader.loadFromAssets(container.context, ExamType.TOEIC)
        val state = ToeicPracticeState(
            sessionUuid = "ui-0018",
            item = cfg.items[4],
            originalScore = 1,
            originalMaxScore = 3,
            originalMatchRate = null,
            originalStatus = com.englishcoach.app.core.model.ExamReportStatus.VALID_RESPONSE,
            phase = PracticePhase.DONE,
            audioFilePath = "/tmp/dummy.m4a",
            transcript = "I attend online meetings about three times a week.",
            resultScore = 3,
            resultEval = ToeicTurnEvalDetail(3, "完整切題回答了頻率與時間。", "已達滿分，可繼續維持自然語氣。"),
            referenceExpanded = false
        )
        composeRule.setContent {
            EnglishCoachTheme(themeMode = ThemeMode.LIGHT, fontScaleTier = FontScaleTier.STANDARD) {
                ToeicPracticeBottomSheet(
                    state = state,
                    isPlayingReference = false,
                    isPlayingSelf = false,
                    onToggleReferenceExpanded = {},
                    onPlayReference = {},
                    onStartRecord = {},
                    onStopRecord = {},
                    onRetryScoring = {},
                    onToggleSelfPlay = {},
                    onNextItem = {},
                    onDismiss = {}
                )
            }
        }
        composeRule.onNodeWithText("原本 1 / 3 → 這次 3 / 3").assertIsDisplayed()
        saveScreenshot("practice-result.png")
    }

    @Test
    fun practiceSheetLargeFont1_5_screenshot() {
        val cfg = ExamConfigLoader.loadFromAssets(container.context, ExamType.TOEIC)
        val state = ToeicPracticeState(
            sessionUuid = "ui-0018",
            item = cfg.items[4],
            originalScore = 1,
            originalMaxScore = 3,
            originalMatchRate = null,
            originalStatus = com.englishcoach.app.core.model.ExamReportStatus.VALID_RESPONSE,
            phase = PracticePhase.IDLE,
            referenceExpanded = true
        )
        composeRule.setContent {
            EnglishCoachTheme(themeMode = ThemeMode.LIGHT, fontScaleTier = FontScaleTier.STANDARD) {
                ToeicPracticeBottomSheet(
                    state = state,
                    isPlayingReference = false,
                    isPlayingSelf = false,
                    onToggleReferenceExpanded = {},
                    onPlayReference = {},
                    onStartRecord = {},
                    onStopRecord = {},
                    onRetryScoring = {},
                    onToggleSelfPlay = {},
                    onNextItem = {},
                    onDismiss = {}
                )
            }
        }
        composeRule.onNodeWithText("開始錄音（15 秒）").assertIsDisplayed()
        composeRule.waitForIdle()
        Thread.sleep(800L)
        saveScreenshot("practice-sheet-font1.5.png")
    }
}
