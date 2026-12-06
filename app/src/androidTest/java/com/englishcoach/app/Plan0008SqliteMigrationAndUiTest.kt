package com.englishcoach.app

import android.content.ContentValues
import android.graphics.Bitmap
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.englishcoach.app.core.data.SqliteCoachStore
import com.englishcoach.app.core.llm.FakeLlmProvider
import com.englishcoach.app.core.llm.LlmResult
import com.englishcoach.app.core.llm.LlmUsage
import com.englishcoach.app.core.model.AiSpeechStyle
import com.englishcoach.app.core.model.ChatMessage
import com.englishcoach.app.core.model.ChatSession
import com.englishcoach.app.core.model.EvalIssue
import com.englishcoach.app.core.model.EvalStatus
import com.englishcoach.app.core.model.FontScaleTier
import com.englishcoach.app.core.model.InputSource
import com.englishcoach.app.core.model.IssueType
import com.englishcoach.app.core.model.MissionDef
import com.englishcoach.app.core.model.MistakeCard
import com.englishcoach.app.core.model.PersonaCard
import com.englishcoach.app.core.model.ProviderId
import com.englishcoach.app.core.model.ThemeMode
import com.englishcoach.app.core.model.TtsProvider
import com.englishcoach.app.core.model.TurnEvaluation
import com.englishcoach.app.core.model.VoiceAge
import com.englishcoach.app.core.model.VoiceGender
import com.englishcoach.app.ui.review.MistakeDeckController
import com.englishcoach.app.ui.review.MistakeDeckRoute
import com.englishcoach.app.ui.roleplay.RoleplayController
import com.englishcoach.app.ui.roleplay.RoleplayRoute
import com.englishcoach.app.ui.roleplay.deletePersonaCascade
import com.englishcoach.app.ui.theme.EnglishCoachTheme
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream

@RunWith(AndroidJUnit4::class)
class Plan0008SqliteMigrationAndUiTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private lateinit var container: AppContainer
    private val cleanupPersonaIds = mutableListOf<String>()
    private val cleanupCardIds = mutableListOf<String>()
    private val cleanupDbNames = mutableListOf<String>()
    private val json = Json { encodeDefaults = true }

    private fun bilboPersona(uuid: String): PersonaCard = PersonaCard(
        uuid = uuid,
        title = "《魔戒》袋底洞的午後茶敘",
        universeOrScene = "夏爾霍比屯袋底洞 (Bag End)",
        userRole = "灰袍甘道夫",
        aiRole = "比爾博·巴金斯 (Bilbo Baggins)",
        loreContext = "袋底洞剛烤好司康與蘋果派，茶壺正冒著熱氣。",
        aiPersonality = "機智且禮貌矜持",
        openingLine = "Good morning, Gandalf! Do come in—I've just put the kettle on!",
        missions = listOf(MissionDef("m1", "向比爾博問候並詢問點心或茶")),
        speechStyle = AiSpeechStyle.MODERN_LIGHT_FLAVOR,
        ttsProvider = TtsProvider.ANDROID_NATIVE,
        nativeAccentTag = "en-GB",
        voiceGender = VoiceGender.MALE,
        voiceAge = VoiceAge.ELDER
    )

    @Before
    fun setUp() {
        composeRule.activityRule.scenario.onActivity { activity ->
            activity.enableEdgeToEdge()
            activity.window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as EnglishCoachApplication
        container = app.container
    }

    @After
    fun tearDown() {
        container.providerOverrideForTest = null
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        runBlocking {
            cleanupPersonaIds.forEach { deletePersonaCascade(container.store, it) }
            cleanupCardIds.forEach { container.store.deleteMistakeCard(it) }
        }
        cleanupDbNames.forEach { dbName -> ctx.deleteDatabase(dbName) }
    }

    @Composable
    private fun MainTabShell(selectedTab: Int = 0, content: @Composable () -> Unit) {
        EnglishCoachTheme(themeMode = ThemeMode.LIGHT, fontScaleTier = FontScaleTier.STANDARD) {
            Scaffold(
                bottomBar = {
                    NavigationBar {
                        NavigationBarItem(selected = selectedTab == 0, onClick = {}, icon = { Icon(Icons.Default.Home, null) }, label = { Text("角色對話") })
                        NavigationBarItem(selected = selectedTab == 1, onClick = {}, icon = { Icon(Icons.Default.Build, null) }, label = { Text("檢定考場") })
                        NavigationBarItem(selected = selectedTab == 2, onClick = {}, icon = { Icon(Icons.Default.Check, null) }, label = { Text("錯題閃卡") })
                        NavigationBarItem(selected = selectedTab == 3, onClick = {}, icon = { Icon(Icons.Default.Settings, null) }, label = { Text("設定與金鑰") })
                    }
                }
            ) { innerPadding ->
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(bottom = innerPadding.calculateBottomPadding())
                        .consumeWindowInsets(PaddingValues(bottom = innerPadding.calculateBottomPadding()))
                ) {
                    content()
                }
            }
        }
    }

    private fun saveScreenshot(filename: String) {
        val inst = InstrumentationRegistry.getInstrumentation()
        composeRule.waitForIdle()
        Thread.sleep(450)
        val bitmap = inst.uiAutomation.takeScreenshot()
            ?: error("uiAutomation.takeScreenshot returned null for $filename")
        val outDir = File(inst.targetContext.externalCacheDir, "0008-after").apply { mkdirs() }
        FileOutputStream(File(outDir, filename)).use { fos ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, fos)
        }
        bitmap.recycle()
    }

    @Test
    fun sqliteMigrationV2ToV3_preservesExistingMessagesWithNullFailReason() = runBlocking {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val dbName = "test_migration_v2_to_v3.db"
        cleanupDbNames += dbName
        ctx.deleteDatabase(dbName)

        // Build a strict schema-v2 database WITHOUT eval_fail_reason column
        val v2Helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(ctx)
                .name(dbName)
                .callback(object : SupportSQLiteOpenHelper.Callback(2) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL("CREATE TABLE IF NOT EXISTS app_meta (meta_key TEXT PRIMARY KEY NOT NULL, meta_value TEXT NOT NULL)")
                        db.execSQL("INSERT OR IGNORE INTO app_meta(meta_key, meta_value) VALUES('global_db_generation', '1')")
                        db.execSQL("""
                            CREATE TABLE IF NOT EXISTS personas (
                                uuid TEXT PRIMARY KEY NOT NULL, title TEXT NOT NULL, universe_or_scene TEXT NOT NULL,
                                user_role TEXT NOT NULL, ai_role TEXT NOT NULL, lore_context TEXT NOT NULL,
                                ai_personality TEXT NOT NULL, opening_line TEXT NOT NULL, missions_json TEXT NOT NULL,
                                speech_style TEXT NOT NULL, tts_provider TEXT NOT NULL, cloud_voice_id TEXT NOT NULL,
                                native_accent_tag TEXT NOT NULL, voice_gender TEXT NOT NULL DEFAULT 'NEUTRAL',
                                voice_age TEXT NOT NULL DEFAULT 'ADULT', is_built_in INTEGER NOT NULL, updated_at_ms INTEGER NOT NULL
                            )
                        """.trimIndent())
                        db.execSQL("""
                            CREATE TABLE IF NOT EXISTS chat_sessions (
                                uuid TEXT PRIMARY KEY NOT NULL, persona_uuid TEXT NOT NULL, title TEXT NOT NULL,
                                completed_missions_json TEXT NOT NULL, rolling_summary TEXT NOT NULL,
                                immersive_eval_mode INTEGER NOT NULL, created_at_ms INTEGER NOT NULL,
                                updated_at_ms INTEGER NOT NULL, FOREIGN KEY(persona_uuid) REFERENCES personas(uuid) ON DELETE CASCADE
                            )
                        """.trimIndent())
                        db.execSQL("""
                            CREATE TABLE IF NOT EXISTS chat_messages (
                                uuid TEXT PRIMARY KEY NOT NULL, session_uuid TEXT NOT NULL, is_user INTEGER NOT NULL,
                                text TEXT NOT NULL, input_source TEXT NOT NULL, user_edited_transcript INTEGER NOT NULL,
                                eval_status TEXT, primary_issue_type TEXT, evaluation_json TEXT,
                                eval_retry_available INTEGER NOT NULL, prompt_version TEXT NOT NULL,
                                model_used TEXT NOT NULL, created_at_ms INTEGER NOT NULL,
                                FOREIGN KEY(session_uuid) REFERENCES chat_sessions(uuid) ON DELETE CASCADE
                            )
                        """.trimIndent())
                        db.execSQL("CREATE TABLE IF NOT EXISTS exam_sessions (uuid TEXT PRIMARY KEY NOT NULL, exam_type TEXT NOT NULL, target_level_label TEXT NOT NULL, exam_config_version TEXT NOT NULL, captured_global_db_gen INTEGER NOT NULL, simulation_modified INTEGER NOT NULL, completed INTEGER NOT NULL, summary_report_json TEXT, created_at_ms INTEGER NOT NULL, updated_at_ms INTEGER NOT NULL)")
                        db.execSQL("CREATE TABLE IF NOT EXISTS exam_turns (attempt_id TEXT PRIMARY KEY NOT NULL, session_uuid TEXT NOT NULL, item_index INTEGER NOT NULL, task_kind TEXT NOT NULL, item_snapshot_json TEXT NOT NULL, flow_state TEXT NOT NULL, captured_global_db_gen INTEGER NOT NULL, temp_audio_path TEXT, final_audio_path TEXT, audio_file_present INTEGER NOT NULL, recorded_duration_ms INTEGER NOT NULL, transcript_text TEXT, transcript_source TEXT NOT NULL, wer_diff_rate REAL, wer_unassessable INTEGER NOT NULL, eval_json TEXT, simulation_modified INTEGER NOT NULL, interruption_reason TEXT, updated_at_ms INTEGER NOT NULL)")
                        db.execSQL("CREATE TABLE IF NOT EXISTS pending_jobs (job_id TEXT PRIMARY KEY NOT NULL, attempt_id TEXT NOT NULL, session_uuid TEXT NOT NULL, captured_global_db_gen INTEGER NOT NULL, status TEXT NOT NULL, canceled INTEGER NOT NULL, attempt_count INTEGER NOT NULL, last_error TEXT, updated_at_ms INTEGER NOT NULL)")
                        db.execSQL("CREATE TABLE IF NOT EXISTS mistake_cards (uuid TEXT PRIMARY KEY NOT NULL, learning_point_key TEXT NOT NULL, issue_type TEXT NOT NULL, context_scenario TEXT NOT NULL, intended_meaning_zh TEXT NOT NULL, original_mistake_evidence TEXT NOT NULL, corrected_text TEXT NOT NULL, target_expressions_json TEXT NOT NULL, explanation_zh TEXT NOT NULL, sm2_repetitions INTEGER NOT NULL, sm2_interval_days INTEGER NOT NULL, sm2_ease_factor REAL NOT NULL, due_at_ms INTEGER NOT NULL, updated_at_ms INTEGER NOT NULL)")
                        db.execSQL("CREATE TABLE IF NOT EXISTS mistake_review_events (event_id TEXT PRIMARY KEY NOT NULL, card_uuid TEXT NOT NULL, reviewed_at_ms INTEGER NOT NULL, user_response_text TEXT NOT NULL, outcome TEXT NOT NULL, used_hint INTEGER NOT NULL, revealed_answer INTEGER NOT NULL)")
                        db.execSQL("CREATE TABLE IF NOT EXISTS api_usage_ledger (attempt_request_id TEXT PRIMARY KEY NOT NULL, logical_operation_key TEXT NOT NULL, operation_type TEXT NOT NULL, provider_id TEXT NOT NULL, model_id TEXT NOT NULL, input_tokens INTEGER, cached_tokens INTEGER, output_tokens INTEGER, thinking_tokens INTEGER, audio_seconds REAL, tts_chars INTEGER, estimated_cost_usd REAL, cost_unknown INTEGER NOT NULL, pricing_version TEXT NOT NULL, currency TEXT NOT NULL, outcome TEXT NOT NULL, created_at_ms INTEGER NOT NULL)")
                        db.execSQL("CREATE TABLE IF NOT EXISTS learning_commits (logical_operation_key TEXT PRIMARY KEY NOT NULL, committed_at_ms INTEGER NOT NULL)")
                    }
                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                })
                .build()
        )
        v2Helper.writableDatabase.apply {
            insert("personas", android.database.sqlite.SQLiteDatabase.CONFLICT_REPLACE, ContentValues().apply {
                put("uuid", "p-v2"); put("title", "Old Persona"); put("universe_or_scene", "Scene")
                put("user_role", "U"); put("ai_role", "A"); put("lore_context", "L"); put("ai_personality", "P")
                put("opening_line", "Hi"); put("missions_json", "[]"); put("speech_style", "PURE_MODERN")
                put("tts_provider", "ANDROID_NATIVE"); put("cloud_voice_id", ""); put("native_accent_tag", "en-US")
                put("voice_gender", "NEUTRAL"); put("voice_age", "ADULT"); put("is_built_in", 0); put("updated_at_ms", 10L)
            })
            insert("chat_sessions", android.database.sqlite.SQLiteDatabase.CONFLICT_REPLACE, ContentValues().apply {
                put("uuid", "s-v2"); put("persona_uuid", "p-v2"); put("title", "V2 Sess")
                put("completed_missions_json", "[]"); put("rolling_summary", ""); put("immersive_eval_mode", 0)
                put("created_at_ms", 10L); put("updated_at_ms", 10L)
            })
            insert("chat_messages", android.database.sqlite.SQLiteDatabase.CONFLICT_REPLACE, ContentValues().apply {
                put("uuid", "m-v2-user"); put("session_uuid", "s-v2"); put("is_user", 1)
                put("text", "Greetings from v2 database!"); put("input_source", "KEYBOARD")
                put("user_edited_transcript", 0); putNull("eval_status"); putNull("primary_issue_type")
                putNull("evaluation_json"); put("eval_retry_available", 1); put("prompt_version", "v4.1")
                put("model_used", "gemini-3.5-flash"); put("created_at_ms", 20L)
            })
        }
        v2Helper.close()

        // Open with v3 SqliteCoachStore
        val v3Store = SqliteCoachStore(ctx, dbName)
        val upgradedMsgs = v3Store.listChatMessages("s-v2")
        assertEquals(1, upgradedMsgs.size)
        assertEquals("Greetings from v2 database!", upgradedMsgs.first().text)
        assertEquals(true, upgradedMsgs.first().evalRetryAvailable)
        assertNull(upgradedMsgs.first().evalFailReason)

        // Verify new eval_fail_reason column persists on v3 writes
        v3Store.upsertChatMessage(upgradedMsgs.first().copy(evalFailReason = "批改結構解析失敗"))
        assertEquals("批改結構解析失敗", v3Store.listChatMessages("s-v2").first().evalFailReason)
    }

    @Test
    fun captureGrammarErrorExpanded() {
        val pid = "shot-0008-grammar"
        cleanupPersonaIds += pid
        val persona = bilboPersona(pid)
        val grammarJson = """
            {
              "roleplayReply": "Oh, hello Gandalf! I don't have cake, but I just baked warm scones and apple pie!",
              "completedMissions": [{"missionId": "m1", "missionEvidenceSpan": "I want eat some cake"}],
              "evaluation": {
                "status": "GRAMMAR_ERROR",
                "intendedMeaningZh": "嗨比爾博，我想吃點蛋糕，你有嗎？",
                "correctedText": "Hey Bilbo, I want to eat some cake. Do you have any?",
                "learningPointKey": "shot_want_to_eat_cake",
                "issues": [
                  {
                    "span": "want eat",
                    "type": "GRAMMAR",
                    "severity": 2,
                    "fix": "want to eat",
                    "whyZh": "動詞 want 後面接另一個動詞時，需要加上 to（want to + 動詞原形）。"
                  },
                  {
                    "span": "you have?",
                    "type": "INCOMPLETE_SENTENCE",
                    "severity": 2,
                    "fix": "Do you have any?",
                    "whyZh": "形成一般動詞疑問句時需要助動詞，完整說法為 \"Do you have any?\"。"
                  }
                ],
                "alternatives": [
                  "Hey Bilbo, I'd love some cake. Do you have any?",
                  "Hi Bilbo, do you happen to have any cake?"
                ],
                "modernEquivalentForCharacter": ""
              }
            }
        """.trimIndent()
        val fake = FakeLlmProvider().apply {
            scriptedStructuredResults.addLast(LlmResult.Ok(grammarJson, grammarJson, LlmUsage(40, 0, 50), "g1"))
        }
        container.providerOverrideForTest = { fake }
        runBlocking {
            deletePersonaCascade(container.store, pid)
            container.store.upsertPersona(persona)
            container.store.markPersonaVoiceInferred(pid)
            container.vault.saveKey(ProviderId.GEMINI, "test-key")
            container.preferences.setActiveLlm(ProviderId.GEMINI, "gemini-3.5-flash")
        }
        val controller = RoleplayController(container)
        controller.openPersonaChat(persona)

        composeRule.setContent {
            MainTabShell(0) { RoleplayRoute(controller) }
        }
        composeRule.waitUntil(5_000) { controller.ui.value.messages.size == 1 && controller.ui.value.activeSession != null }

        composeRule.onNodeWithTag("overlay_input_field").performTextInput("Hey Bilbo, I want eat some cake, you have?")
        composeRule.onNodeWithTag("overlay_primary_button").performClick()
        composeRule.waitUntil(8_000) { !controller.ui.value.isSending && controller.ui.value.messages.size == 3 }
        Espresso.closeSoftKeyboard()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("哪裡要注意：").assertIsDisplayed()
        composeRule.onNodeWithText("也可以這樣說：").assertIsDisplayed()
        saveScreenshot("eval-grammar-error-expanded.png")
        runBlocking {
            container.store.listMistakeCards()
                .filter { it.learningPointKey == "shot_want_to_eat_cake" }
                .forEach { container.store.deleteMistakeCard(it.uuid) }
        }
    }

    @Test
    fun captureNaturalExpanded() {
        val pid = "shot-0008-natural"
        cleanupPersonaIds += pid
        val persona = bilboPersona(pid)
        val sessId = "sess-0008-natural"
        val eval = TurnEvaluation(status = EvalStatus.NATURAL)
        runBlocking {
            deletePersonaCascade(container.store, pid)
            container.store.upsertPersona(persona)
            container.store.markPersonaVoiceInferred(pid)
            container.store.upsertChatSession(ChatSession(sessId, pid, persona.title))
            container.store.upsertChatMessage(
                ChatMessage("n-ai1", sessId, false, persona.openingLine, createdAtEpochMs = 100L)
            )
            container.store.upsertChatMessage(
                ChatMessage(
                    uuid = "n-u1",
                    sessionUuid = sessId,
                    isUser = true,
                    text = "Hi Bilbo, what kind of tea do you have?",
                    evalStatus = EvalStatus.NATURAL,
                    evaluationJson = json.encodeToString(eval),
                    createdAtEpochMs = 200L
                )
            )
            container.store.upsertChatMessage(
                ChatMessage("n-ai2", sessId, false, "Just put the kettle on for a pot of Earl Grey!", createdAtEpochMs = 300L)
            )
        }
        val controller = RoleplayController(container)
        controller.openPersonaChat(persona)
        composeRule.setContent { MainTabShell(0) { RoleplayRoute(controller) } }
        composeRule.waitUntil(5_000) { controller.ui.value.messages.size == 3 }
        composeRule.onNodeWithTag("eval_status_card").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("這句很自然").assertIsDisplayed()
        saveScreenshot("eval-natural-expanded.png")
    }

    @Test
    fun captureInCharacterExpanded() {
        val pid = "shot-0008-inchar"
        cleanupPersonaIds += pid
        val persona = bilboPersona(pid)
        val sessId = "sess-0008-inchar"
        val eval = TurnEvaluation(
            status = EvalStatus.IN_CHARACTER_OK,
            intendedMeaningZh = "快逃啊，你們這群傻瓜！",
            issues = listOf(
                EvalIssue(
                    span = "Fly, you fools!",
                    type = IssueType.REGISTER,
                    severity = 1,
                    fix = "Run away! / Get out of here!",
                    whyZh = "這是角色口吻（魔戒經典台詞），現代日常會說得更口語生活化。"
                )
            ),
            modernEquivalentForCharacter = "Run away! / Get out of here right now!"
        )
        runBlocking {
            deletePersonaCascade(container.store, pid)
            container.store.upsertPersona(persona)
            container.store.markPersonaVoiceInferred(pid)
            container.store.upsertChatSession(ChatSession(sessId, pid, persona.title))
            container.store.upsertChatMessage(
                ChatMessage("ic-ai1", sessId, false, persona.openingLine, createdAtEpochMs = 100L)
            )
            container.store.upsertChatMessage(
                ChatMessage(
                    uuid = "ic-u1",
                    sessionUuid = sessId,
                    isUser = true,
                    text = "Fly, you fools!",
                    evalStatus = EvalStatus.IN_CHARACTER_OK,
                    primaryIssueType = IssueType.REGISTER,
                    evaluationJson = json.encodeToString(eval),
                    createdAtEpochMs = 200L
                )
            )
            container.store.upsertChatMessage(
                ChatMessage("ic-ai2", sessId, false, "Goodness gracious, Gandalf, no need to shout in the parlor!", createdAtEpochMs = 300L)
            )
        }
        val controller = RoleplayController(container)
        controller.openPersonaChat(persona)
        composeRule.setContent { MainTabShell(0) { RoleplayRoute(controller) } }
        composeRule.waitUntil(5_000) { controller.ui.value.messages.size == 3 }
        composeRule.onNodeWithTag("eval_status_card").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("現代日常對應：Run away! / Get out of here right now!").assertIsDisplayed()
        saveScreenshot("eval-in-character-expanded.png")
    }

    @Test
    fun captureFailedCollapsedAndExpandedAndVerifyManualRetry() {
        val pid = "shot-0008-failed"
        cleanupPersonaIds += pid
        val persona = bilboPersona(pid)
        val brokenEvalJson = """
            {
              "roleplayReply": "I've baked fresh scones and apple pie for our afternoon tea!",
              "completedMissions": [],
              "evaluation": {
                "status": "GRAMMAR_ERROR",
                "intendedMeaningZh": "你準備了什麼點心？",
                "correctedText": "",
                "learningPointKey": "",
                "issues": [],
                "alternatives": [],
                "modernEquivalentForCharacter": ""
              }
            }
        """.trimIndent()
        val validRetryJson = """
            {
              "roleplayReply": "OK",
              "completedMissions": [],
              "evaluation": {
                "status": "GRAMMAR_ERROR",
                "intendedMeaningZh": "你為我準備了什麼點心？",
                "correctedText": "What have you prepared for me?",
                "learningPointKey": "shot_retry_prepare",
                "issues": [
                  {
                    "span": "What you have prepare",
                    "type": "WORD_ORDER",
                    "severity": 2,
                    "fix": "What have you prepared",
                    "whyZh": "疑問句需將 have 放到主詞前面，並使用過去分詞 prepared。"
                  }
                ],
                "alternatives": ["What did you make for me?"],
                "modernEquivalentForCharacter": ""
              }
            }
        """.trimIndent()

        val fake = FakeLlmProvider().apply {
            scriptedStructuredResults.addLast(LlmResult.Ok(brokenEvalJson, brokenEvalJson, LlmUsage(30, 0, 20), "f1"))
            scriptedStructuredResults.addLast(LlmResult.Ok(brokenEvalJson, brokenEvalJson, LlmUsage(30, 0, 20), "f2"))
            scriptedStructuredResults.addLast(LlmResult.Ok(validRetryJson, validRetryJson, LlmUsage(30, 0, 40), "f3"))
        }
        container.providerOverrideForTest = { fake }
        runBlocking {
            deletePersonaCascade(container.store, pid)
            container.store.upsertPersona(persona)
            container.store.markPersonaVoiceInferred(pid)
            container.vault.saveKey(ProviderId.GEMINI, "test-key")
            container.preferences.setActiveLlm(ProviderId.GEMINI, "gemini-3.5-flash")
        }
        val controller = RoleplayController(container)
        controller.openPersonaChat(persona)
        composeRule.setContent { MainTabShell(0) { RoleplayRoute(controller) } }
        composeRule.waitUntil(5_000) { controller.ui.value.messages.size == 1 && controller.ui.value.activeSession != null }

        composeRule.onNodeWithTag("overlay_input_field").performTextInput("What you have prepare for me?")
        composeRule.onNodeWithTag("overlay_primary_button").performClick()
        composeRule.waitUntil(8_000) { !controller.ui.value.isSending && controller.ui.value.messages.size == 3 }
        Espresso.closeSoftKeyboard()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("eval_failed_banner").assertIsDisplayed()
        composeRule.onNodeWithText("⚠ 這句還沒批改成功　點此查看").assertIsDisplayed()
        saveScreenshot("eval-failed-collapsed.png")

        composeRule.onNodeWithTag("eval_failed_banner").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("原因：AI 沒有給修正後的句子").assertIsDisplayed()
        composeRule.onNodeWithTag("retry_eval_button").assertIsDisplayed()
        saveScreenshot("eval-failed-expanded.png")

        composeRule.onNodeWithTag("retry_eval_button").performClick()
        composeRule.waitUntil(8_000) {
            controller.ui.value.retryingEvalMessageIds.isEmpty() &&
                controller.ui.value.messages.any { it.message.isUser && !it.message.evalRetryAvailable }
        }
        composeRule.onNodeWithText("哪裡要注意：").assertIsDisplayed()
        runBlocking {
            container.store.listMistakeCards()
                .filter { it.learningPointKey == "shot_retry_prepare" }
                .forEach { container.store.deleteMistakeCard(it.uuid) }
        }
    }

    @Test
    fun captureMistakeDeckNewCard() {
        val cardId = "shot-0008-new-card"
        cleanupCardIds += cardId
        val newCard = MistakeCard(
            uuid = cardId,
            learningPointKey = "shot_0008_want_eat_cake",
            issueType = IssueType.GRAMMAR,
            contextScenario = "《魔戒》袋底洞的午後茶敘（夏爾霍比屯袋底洞）",
            intendedMeaningZh = "嗨比爾博，我想吃點蛋糕，你有嗎？",
            originalMistakeEvidence = "Hey Bilbo, I want eat some cake, you have?",
            correctedText = "Hey Bilbo, I want to eat some cake. Do you have any?",
            targetExpressions = listOf(
                "Hey Bilbo, I want to eat some cake. Do you have any?",
                "Hey Bilbo, I'd love some cake. Do you have any?"
            ),
            explanationZh = "動詞 want 後面接另一個動詞時，需要加上 to（want to + 動詞原形）。",
            dueAtEpochMs = 0L,
            updatedAtEpochMs = System.currentTimeMillis()
        )
        runBlocking { container.store.upsertMistakeCard(newCard) }
        val deckController = MistakeDeckController(container)
        composeRule.setContent { MainTabShell(2) { MistakeDeckRoute(deckController) } }
        composeRule.waitUntil(5_000) { deckController.ui.value.currentCard?.uuid == cardId }
        composeRule.onNodeWithText("嗨比爾博，我想吃點蛋糕，你有嗎？").assertIsDisplayed()
        saveScreenshot("mistake-deck-new-card.png")
    }
}
