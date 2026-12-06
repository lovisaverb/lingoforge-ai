package com.englishcoach.app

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
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.englishcoach.app.core.model.AiSpeechStyle
import com.englishcoach.app.core.model.ChatMessage
import com.englishcoach.app.core.model.ChatSession
import com.englishcoach.app.core.model.EvalIssue
import com.englishcoach.app.core.model.EvalStatus
import com.englishcoach.app.core.model.FontScaleTier
import com.englishcoach.app.core.model.IssueType
import com.englishcoach.app.core.model.MissionDef
import com.englishcoach.app.core.model.PersonaCard
import com.englishcoach.app.core.model.ThemeMode
import com.englishcoach.app.core.model.TtsProvider
import com.englishcoach.app.core.model.TurnEvaluation
import com.englishcoach.app.core.model.VoiceAge
import com.englishcoach.app.core.model.VoiceGender
import com.englishcoach.app.ui.roleplay.RoleplayController
import com.englishcoach.app.ui.roleplay.RoleplayRoute
import com.englishcoach.app.ui.roleplay.deletePersonaCascade
import com.englishcoach.app.ui.theme.EnglishCoachTheme
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream

@RunWith(AndroidJUnit4::class)
class Plan0010ScreenshotsAndUiTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private lateinit var container: AppContainer
    private val cleanupPersonaIds = mutableListOf<String>()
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
        runBlocking {
            cleanupPersonaIds.forEach { deletePersonaCascade(container.store, it) }
        }
    }

    @Composable
    private fun MainTabShell(content: @Composable () -> Unit) {
        EnglishCoachTheme(themeMode = ThemeMode.LIGHT, fontScaleTier = FontScaleTier.STANDARD) {
            Scaffold(
                bottomBar = {
                    NavigationBar {
                        NavigationBarItem(selected = true, onClick = {}, icon = { Icon(Icons.Default.Home, null) }, label = { Text("角色對話") })
                        NavigationBarItem(selected = false, onClick = {}, icon = { Icon(Icons.Default.Build, null) }, label = { Text("檢定考場") })
                        NavigationBarItem(selected = false, onClick = {}, icon = { Icon(Icons.Default.Check, null) }, label = { Text("錯題閃卡") })
                        NavigationBarItem(selected = false, onClick = {}, icon = { Icon(Icons.Default.Settings, null) }, label = { Text("設定與金鑰") })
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
        val outDir = File(inst.targetContext.externalCacheDir, "0010-after").apply { mkdirs() }
        FileOutputStream(File(outDir, filename)).use { fos ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, fos)
        }
        bitmap.recycle()
    }

    @Test
    fun naturalWithEchoedCorrectedTextAndAlternatives_capturesScreenshotAndHandlesDistinctNaturalText() {
        // Part 1 (Screenshot): realistic Gemini payload where correctedText equals user's sentence + 2 alternatives
        val pid = "shot-0010-natural-echo"
        cleanupPersonaIds += pid
        val persona = bilboPersona(pid)
        val sessId = "sess-0010-natural-echo"
        val userText = "Hi Bilbo, what are we having for tea?"
        val evalEcho = TurnEvaluation(
            status = EvalStatus.NATURAL,
            intendedMeaningZh = "嗨比爾博，我們今天下午茶吃什麼？",
            correctedText = "Hi Bilbo, what are we having for tea?",
            alternatives = listOf(
                "Hey Bilbo! What's on the menu for tea today?",
                "Hi Bilbo, what did you make for tea?"
            )
        )
        runBlocking {
            deletePersonaCascade(container.store, pid)
            container.store.upsertPersona(persona)
            container.store.markPersonaVoiceInferred(pid)
            container.store.upsertChatSession(ChatSession(sessId, pid, persona.title))
            container.store.upsertChatMessage(
                ChatMessage("n10-ai1", sessId, false, persona.openingLine, createdAtEpochMs = 100L)
            )
            container.store.upsertChatMessage(
                ChatMessage(
                    uuid = "n10-u1",
                    sessionUuid = sessId,
                    isUser = true,
                    text = userText,
                    evalStatus = EvalStatus.NATURAL,
                    evaluationJson = json.encodeToString(evalEcho),
                    createdAtEpochMs = 200L
                )
            )
            container.store.upsertChatMessage(
                ChatMessage(
                    uuid = "n10-ai2",
                    sessionUuid = sessId,
                    isUser = false,
                    text = "I've got warm scones and apple pie right by the fire!",
                    createdAtEpochMs = 300L
                )
            )
        }
        val controller = RoleplayController(container)
        controller.openPersonaChat(persona)
        composeRule.setContent { MainTabShell { RoleplayRoute(controller) } }
        composeRule.waitUntil(5_000) { controller.ui.value.messages.size == 3 }

        composeRule.onNodeWithTag("eval_status_card").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("這句很自然").assertIsDisplayed()
        composeRule.onNodeWithText("也可以這樣說：").assertIsDisplayed()
        composeRule.onNodeWithText("• Hey Bilbo! What's on the menu for tea today?").assertIsDisplayed()
        assertEquals(0, composeRule.onAllNodesWithText("建議說法：", substring = true).fetchSemanticsNodes().size)
        saveScreenshot("eval-natural-expanded.png")

        // Part 2: Verify NATURAL with distinct correctedText shows "更道地的說法："
        val pid2 = "shot-0010-natural-distinct"
        cleanupPersonaIds += pid2
        val persona2 = bilboPersona(pid2)
        val sessId2 = "sess-0010-natural-distinct"
        val evalDistinct = TurnEvaluation(
            status = EvalStatus.NATURAL,
            correctedText = "Hey Bilbo! What's for tea today?",
            alternatives = listOf("Hi Bilbo, what kind of tea do you have?")
        )
        runBlocking {
            deletePersonaCascade(container.store, pid2)
            container.store.upsertPersona(persona2)
            container.store.markPersonaVoiceInferred(pid2)
            container.store.upsertChatSession(ChatSession(sessId2, pid2, persona2.title))
            container.store.upsertChatMessage(
                ChatMessage("nd-u1", sessId2, true, "Hi Bilbo, what tea do you have today?", evalStatus = EvalStatus.NATURAL, evaluationJson = json.encodeToString(evalDistinct), createdAtEpochMs = 200L)
            )
        }
        controller.openPersonaChat(persona2)
        composeRule.waitUntil(5_000) { controller.ui.value.activePersona?.uuid == pid2 && controller.ui.value.messages.size == 1 }
        composeRule.onNodeWithTag("eval_status_card").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("更道地的說法：Hey Bilbo! What's for tea today?").assertIsDisplayed()
        assertEquals(0, composeRule.onAllNodesWithText("建議說法：", substring = true).fetchSemanticsNodes().size)
    }

    @Test
    fun registerOnlyUnnatural_startsCollapsedShowsModernAlternativeWhenExpandedAndShowsSummaryLine() {
        val pid = "shot-0010-register"
        cleanupPersonaIds += pid
        val persona = bilboPersona(pid)
        val sessId = "sess-0010-register"
        val eval = TurnEvaluation(
            status = EvalStatus.UNNATURAL,
            intendedMeaningZh = "問候老友並詢問今天準備了什麼點心。",
            correctedText = "Good to see you, my friend! What did you make today?",
            learningPointKey = "casual_greeting_and_food_inquiry",
            issues = listOf(
                EvalIssue(
                    span = "Greetings, my friend. What have you prepared for me?",
                    type = IssueType.REGISTER,
                    severity = 1,
                    fix = "Good to see you, my friend! What did you make today?",
                    whyZh = "符合角色，但現代日常少這樣說；對老朋友打招呼用 Good to see you 或 Hey 會更自然親切。"
                )
            ),
            alternatives = listOf(
                "Hey, good to see you! What's on the menu today?",
                "Hello, my friend! What did you whip up?"
            )
        )
        runBlocking {
            deletePersonaCascade(container.store, pid)
            container.store.upsertPersona(persona)
            container.store.markPersonaVoiceInferred(pid)
            container.store.upsertChatSession(ChatSession(sessId, pid, persona.title, completedMissionIds = listOf("m1")))
            container.store.upsertChatMessage(
                ChatMessage("reg-ai1", sessId, false, persona.openingLine, createdAtEpochMs = 100L)
            )
            container.store.upsertChatMessage(
                ChatMessage(
                    uuid = "reg-u1",
                    sessionUuid = sessId,
                    isUser = true,
                    text = "Greetings, my friend. What have you prepared for me?",
                    evalStatus = EvalStatus.UNNATURAL,
                    primaryIssueType = IssueType.REGISTER,
                    evaluationJson = json.encodeToString(eval),
                    createdAtEpochMs = 200L
                )
            )
            container.store.upsertChatMessage(
                ChatMessage(
                    uuid = "reg-ai2",
                    sessionUuid = sessId,
                    isUser = false,
                    text = "Oh, just some fresh scones, warm apple pie, and a pot of tea! Please have a seat.",
                    createdAtEpochMs = 300L
                )
            )
        }
        val controller = RoleplayController(container)
        controller.openPersonaChat(persona)
        composeRule.setContent { MainTabShell { RoleplayRoute(controller) } }
        composeRule.waitUntil(5_000) { controller.ui.value.messages.size == 3 }
        composeRule.waitForIdle()

        // Must NOT auto-expand
        composeRule.onNodeWithText("🟡 偏正式").assertIsDisplayed()
        assertEquals(0, composeRule.onAllNodesWithText("現代說法：", substring = true).fetchSemanticsNodes().size)
        saveScreenshot("eval-register-only-collapsed.png")

        // Click to expand
        composeRule.onNodeWithTag("eval_status_card").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("現代說法：Good to see you, my friend! What did you make today?").assertIsDisplayed()
        composeRule.onNodeWithText("符合角色，但現代日常少這樣說；對老朋友打招呼用 Good to see you 或 Hey 會更自然親切。").assertIsDisplayed()
        composeRule.onNodeWithText("也可以這樣說：").assertIsDisplayed()
        saveScreenshot("eval-register-only-expanded.png")

        // Open summary dialog via more menu
        composeRule.onNodeWithTag("roleplay_more_menu").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("成績單").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("開口回合：1 句 · 道地自然率：100%").assertIsDisplayed()
        composeRule.onNodeWithText("偏正式提醒：1 句").assertIsDisplayed()
        saveScreenshot("summary-with-register-reminder.png")
    }
}
