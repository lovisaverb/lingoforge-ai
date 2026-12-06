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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.englishcoach.app.core.data.SeedData
import com.englishcoach.app.core.model.AiSpeechStyle
import com.englishcoach.app.core.model.ChatMessage
import com.englishcoach.app.core.model.ChatSession
import com.englishcoach.app.core.model.FontScaleTier
import com.englishcoach.app.core.model.InputSource
import com.englishcoach.app.core.model.MissionDef
import com.englishcoach.app.core.model.PersonaCard
import com.englishcoach.app.core.model.ProviderId
import com.englishcoach.app.core.model.ThemeMode
import com.englishcoach.app.core.model.TtsProvider
import com.englishcoach.app.core.model.VoiceAge
import com.englishcoach.app.core.model.VoiceGender
import com.englishcoach.app.ui.exam.ExamController
import com.englishcoach.app.ui.exam.ExamRoute
import com.englishcoach.app.ui.review.MistakeDeckController
import com.englishcoach.app.ui.review.MistakeDeckRoute
import com.englishcoach.app.ui.roleplay.RoleplayController
import com.englishcoach.app.ui.roleplay.RoleplayRoute
import com.englishcoach.app.ui.roleplay.deletePersonaCascade
import com.englishcoach.app.ui.theme.EnglishCoachTheme
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream

@RunWith(AndroidJUnit4::class)
class Plan0007ScreenshotsTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private lateinit var container: AppContainer
    private val cleanupPersonaIds = mutableListOf<String>()
    private val cleanupCardIds = mutableListOf<String>()

    private fun testPersona(uuid: String): PersonaCard = PersonaCard(
        uuid = uuid,
        title = "《魔戒》袋底洞的午後茶敘",
        universeOrScene = "夏爾霍比屯袋底洞 (Bag End)",
        userRole = "灰袍甘道夫",
        aiRole = "比爾博·巴金斯 (Bilbo Baggins)",
        loreContext = "袋底洞剛烤好司康與蘋果派，茶壺正冒著熱氣。",
        aiPersonality = "機智且禮貌矜持",
        openingLine = "Good morning, Gandalf! Do come in—I've just put the kettle on, though I do hope you haven't brought any unexpected dwarves!",
        missions = listOf(
            MissionDef("m1", "向比爾博問候並詢問點心或茶"),
            MissionDef("m2", "打聽夏爾最近市集的物價或新聞"),
            MissionDef("m3", "用現代英語委婉試探比爾博再冒險")
        ),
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
        runBlocking {
            cleanupPersonaIds.forEach { id -> deletePersonaCascade(container.store, id) }
            cleanupCardIds.forEach { id -> container.store.deleteMistakeCard(id) }
        }
    }

    @Composable
    private fun MainTabScaffoldShell(
        themeMode: ThemeMode = ThemeMode.LIGHT,
        selectedTabIndex: Int = 0,
        content: @Composable () -> Unit
    ) {
        EnglishCoachTheme(
            themeMode = themeMode,
            fontScaleTier = FontScaleTier.STANDARD
        ) {
            Scaffold(
                bottomBar = {
                    NavigationBar(modifier = Modifier.testTag("bottom_nav_bar")) {
                        NavigationBarItem(
                            selected = selectedTabIndex == 0,
                            onClick = {},
                            icon = { Icon(Icons.Default.Home, contentDescription = null) },
                            label = { Text("角色對話") }
                        )
                        NavigationBarItem(
                            selected = selectedTabIndex == 1,
                            onClick = {},
                            icon = { Icon(Icons.Default.Build, contentDescription = null) },
                            label = { Text("檢定考場") }
                        )
                        NavigationBarItem(
                            selected = selectedTabIndex == 2,
                            onClick = {},
                            icon = { Icon(Icons.Default.Check, contentDescription = null) },
                            label = { Text("錯題閃卡") }
                        )
                        NavigationBarItem(
                            selected = selectedTabIndex == 3,
                            onClick = {},
                            icon = { Icon(Icons.Default.Settings, contentDescription = null) },
                            label = { Text("設定與金鑰") }
                        )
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
        val outDir = File(inst.targetContext.externalCacheDir, "0007-after").apply { mkdirs() }
        val outFile = File(outDir, filename)
        FileOutputStream(outFile).use { fos ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, fos)
        }
        bitmap.recycle()
    }

    @Test
    fun captureChatTyping() {
        val tag = InstrumentationRegistry.getArguments().getString("screenshotTag") ?: "font1.0"
        val personaId = "shot-bilbo-$tag"
        cleanupPersonaIds += personaId
        val persona = testPersona(personaId)
        runBlocking {
            deletePersonaCascade(container.store, personaId)
            container.store.upsertPersona(persona)
            container.store.markPersonaVoiceInferred(personaId)
        }
        val controller = RoleplayController(container)
        controller.openPersonaChat(persona)

        composeRule.setContent {
            MainTabScaffoldShell(selectedTabIndex = 0) {
                RoleplayRoute(controller = controller)
            }
        }
        composeRule.waitUntil(5_000) {
            controller.ui.value.messages.size == 1 && controller.ui.value.activeSession != null
        }

        val input = composeRule.onNodeWithTag("overlay_input_field")
        input.performClick()
        input.performTextInput(
            "Good morning, Bilbo!\nWhat delicious scones and hot tea\nhave you prepared for us today\nby the warm fireplace in Bag End?"
        )
        composeRule.waitForIdle()
        input.assertIsDisplayed()
        val inputBounds = input.fetchSemanticsNode().boundsInRoot
        val minThreeLinePx = with(composeRule.density) { (24.dp * 3f).toPx() }
        assertTrue(
            "Input box must remain >= 3 lines at $tag (actual=${inputBounds.bottom - inputBounds.top}, min=$minThreeLinePx)",
            (inputBounds.bottom - inputBounds.top) >= minThreeLinePx
        )

        saveScreenshot("chat-typing-$tag.png")
    }

    @Test
    fun captureChatBottomKeyboardClosed_font10() {
        val personaId = "shot-bottom-0007"
        cleanupPersonaIds += personaId
        val persona = testPersona(personaId)
        val sessionId = "shot-session-bottom-0007"
        val lastAiReply = "That's quite alright—we're actually cash-only today while our card reader is being repaired, so carried away though it feels, I can hold your order."

        runBlocking {
            deletePersonaCascade(container.store, personaId)
            container.store.upsertPersona(persona)
            container.store.markPersonaVoiceInferred(personaId)
            container.store.upsertChatSession(
                ChatSession(
                    uuid = sessionId,
                    personaUuid = personaId,
                    title = persona.title
                )
            )
            val baseMs = 1_700_000_000_000L
            val lines = listOf(
                false to persona.openingLine,
                true to "Good morning! Could I have an oat milk latte?",
                false to "Of course! Medium or large, and hot or iced today?",
                true to "Medium iced, lightly sweetened please.",
                false to "Got it, one medium iced oat milk latte coming right up!",
                true to "Thanks! Can I also pay by credit card at the counter?",
                false to lastAiReply
            )
            lines.forEachIndexed { idx, (isUser, text) ->
                container.store.upsertChatMessage(
                    ChatMessage(
                        uuid = "shot-msg-$idx",
                        sessionUuid = sessionId,
                        isUser = isUser,
                        text = text,
                        inputSource = InputSource.KEYBOARD,
                        createdAtEpochMs = baseMs + idx * 1000L
                    )
                )
            }
        }

        val controller = RoleplayController(container)
        controller.openPersonaChat(persona)

        composeRule.setContent {
            MainTabScaffoldShell(selectedTabIndex = 0) {
                RoleplayRoute(controller = controller)
            }
        }
        composeRule.waitUntil(5_000) {
            controller.ui.value.messages.size == 7
        }
        Espresso.closeSoftKeyboard()
        composeRule.onNodeWithTag("chat_message_list").performScrollToIndex(6)
        composeRule.waitForIdle()

        composeRule.onNodeWithText(lastAiReply).assertIsDisplayed()
        val lastMsgBounds = composeRule.onNodeWithText(lastAiReply).fetchSemanticsNode().boundsInRoot
        val inputBarBounds = composeRule.onNodeWithTag("overlay_input_surface").fetchSemanticsNode().boundsInRoot
        assertTrue(
            "Last AI message bottom (${lastMsgBounds.bottom}) must sit above input surface top (${inputBarBounds.top})",
            lastMsgBounds.bottom <= inputBarBounds.top + 2f
        )

        saveScreenshot("chat-bottom-keyboard-closed-font1.0.png")
    }

    @Test
    fun capturePersonaList_font20() {
        val controller = RoleplayController(container)
        composeRule.setContent {
            MainTabScaffoldShell(selectedTabIndex = 0) {
                RoleplayRoute(controller = controller)
            }
        }
        composeRule.waitUntil(5_000) { controller.ui.value.personas.isNotEmpty() }
        saveScreenshot("persona-list-font2.0.png")
    }

    @Test
    fun capturePersonaEditorDropdowns_font20() {
        val personaId = "shot-edit-0007"
        cleanupPersonaIds += personaId
        val persona = testPersona(personaId)
        runBlocking {
            deletePersonaCascade(container.store, personaId)
            container.store.upsertPersona(persona)
            container.store.markPersonaVoiceInferred(personaId)
        }
        val controller = RoleplayController(container)
        controller.openEditPersona(persona)

        composeRule.setContent {
            MainTabScaffoldShell(selectedTabIndex = 0) {
                RoleplayRoute(controller = controller)
            }
        }
        composeRule.waitUntil(5_000) { controller.ui.value.editingPersona != null }
        composeRule.onNodeWithTag("persona_accent_dropdown").performScrollTo()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("persona_style_dropdown").assertIsDisplayed()
        composeRule.onNodeWithTag("persona_tts_dropdown").assertIsDisplayed()
        composeRule.onNodeWithTag("persona_accent_dropdown").assertIsDisplayed()

        saveScreenshot("persona-editor-dropdowns-font2.0.png")
    }

    @Test
    fun captureExamHubLevelDropdown_font20() {
        val controller = ExamController(container)
        composeRule.setContent {
            MainTabScaffoldShell(selectedTabIndex = 1) {
                ExamRoute(controller = controller, onRequestMicPermission = {})
            }
        }
        composeRule.waitUntil(5_000) { controller.ui.value.availableTargetLevels.size == 4 }
        assertEquals("Band 4.5", controller.ui.value.selectedTargetLevel)
        composeRule.onNodeWithTag("exam_level_dropdown").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Band 6.0").assertIsDisplayed()

        saveScreenshot("exam-hub-level-dropdown-font2.0.png")
    }

    @Test
    fun captureDeckResultBlack_light() {
        runDeckScreenshot(ThemeMode.LIGHT, "deck-result-black-light.png")
    }

    @Test
    fun captureDeckResultBlack_dark() {
        runDeckScreenshot(ThemeMode.DARK, "deck-result-black-dark.png")
    }

    private fun runDeckScreenshot(themeMode: ThemeMode, filename: String) {
        val cardId = "shot-card-${themeMode.name}"
        cleanupCardIds += cardId
        val sample = SeedData.starterSampleMistakeCard(0L).copy(uuid = cardId, dueAtEpochMs = 0L)
        runBlocking {
            container.store.upsertMistakeCard(sample)
        }
        val controller = MistakeDeckController(container)
        composeRule.setContent {
            MainTabScaffoldShell(themeMode = themeMode, selectedTabIndex = 2) {
                MistakeDeckRoute(controller = controller)
            }
        }
        composeRule.waitUntil(5_000) {
            controller.ui.value.currentCard?.uuid == cardId
        }
        composeRule.onNodeWithTag("overlay_input_field").performTextInput("The shop is cash only.")
        composeRule.onNodeWithTag("overlay_primary_button").performClick()
        composeRule.waitUntil(5_000) { controller.ui.value.lastGrade != null }
        Espresso.closeSoftKeyboard()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("mistake_result_panel").assertIsDisplayed()
        composeRule.onNodeWithText("下一張卡片").assertIsDisplayed()
        composeRule.onNodeWithText("聽道地發音").assertIsDisplayed()

        saveScreenshot(filename)
    }
}
