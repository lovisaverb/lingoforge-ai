package com.englishcoach.app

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
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.englishcoach.app.core.llm.FakeLlmProvider
import com.englishcoach.app.core.llm.LlmResult
import com.englishcoach.app.core.llm.LlmUsage
import com.englishcoach.app.core.model.*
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

@RunWith(AndroidJUnit4::class)
class RoleplayChatComposeUiTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private lateinit var container: AppContainer
    private val testPersonaUuid = "test-persona-0003-ui"

    private val testPersona = PersonaCard(
        uuid = testPersonaUuid,
        title = "UI 測試角色：倫敦書店",
        universeOrScene = "倫敦古老書店",
        userRole = "顧客",
        aiRole = "比爾博·巴金斯 (Bilbo Baggins)",
        loreContext = "溫暖安靜的二手書店",
        aiPersonality = "親切友善",
        openingLine = "Good afternoon! Looking for any book in particular?",
        missions = listOf(
            MissionDef("m1", "詢問旅遊書推薦"),
            MissionDef("m2", "確認書籍價格")
        ),
        speechStyle = AiSpeechStyle.PURE_MODERN
    )

    private fun naturalJson(reply: String): String = """
        {
          "roleplayReply": "$reply",
          "completedMissions": [],
          "evaluation": {
            "status": "NATURAL",
            "intendedMeaningZh": "對話練習",
            "correctedText": "",
            "learningPointKey": "",
            "issues": [],
            "alternatives": [],
            "modernEquivalentForCharacter": ""
          }
        }
    """.trimIndent()

    @Before
    fun setUp() {
        composeRule.activityRule.scenario.onActivity { activity ->
            activity.enableEdgeToEdge()
            activity.window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as EnglishCoachApplication
        container = app.container
        val fakeLlm = FakeLlmProvider(ProviderId.GEMINI).apply {
            scriptedStructuredResults.addLast(LlmResult.Ok(naturalJson("We have lovely travel guides over here."), "r1", LlmUsage(10, 0, 10), "id1"))
            scriptedStructuredResults.addLast(LlmResult.Ok(naturalJson("This illustrated edition is twelve pounds."), "r2", LlmUsage(10, 0, 10), "id2"))
            scriptedStructuredResults.addLast(LlmResult.Ok(naturalJson("I can wrap it for you right away!"), "r3", LlmUsage(10, 0, 10), "id3"))
        }
        container.providerOverrideForTest = { fakeLlm }
        runBlocking {
            deletePersonaCascade(container.store, testPersonaUuid)
            container.store.upsertPersona(testPersona)
            container.store.markPersonaVoiceInferred(testPersonaUuid)
            container.vault.saveKey(ProviderId.GEMINI, "test-gemini-key")
            container.preferences.setActiveLlm(ProviderId.GEMINI, "gemini-2.5-flash")
        }
    }

    @After
    fun tearDown() {
        container.providerOverrideForTest = null
        runBlocking {
            deletePersonaCascade(container.store, testPersonaUuid)
        }
    }

    @Test
    fun sendingThreeTurns_persistsAndDisplaysSevenChatBubbles() {
        val controller = RoleplayController(container)
        controller.openPersonaChat(testPersona)

        composeRule.setContent {
            EnglishCoachTheme(
                themeMode = ThemeMode.SYSTEM,
                fontScaleTier = FontScaleTier.STANDARD
            ) {
                RoleplayRoute(controller = controller)
            }
        }

        composeRule.waitUntil(timeoutMillis = 5_000) {
            controller.ui.value.messages.size == 1 && controller.ui.value.activeSession != null
        }

        val userTurns = listOf(
            "Do you have any travel guidebooks on Scotland?",
            "How much does the illustrated edition cost?",
            "Great, I will take that one please."
        )

        userTurns.forEachIndexed { idx, line ->
            val expectedCount = 1 + (idx + 1) * 2
            composeRule.onNodeWithTag("overlay_input_field").performTextInput(line)
            composeRule.onNodeWithTag("overlay_primary_button").performClick()
            composeRule.waitUntil(timeoutMillis = 10_000) {
                !controller.ui.value.isSending && controller.ui.value.messages.size == expectedCount
            }
        }

        composeRule.waitForIdle()
        val sessionUuid = controller.ui.value.activeSession!!.uuid
        val dbMessages = runBlocking { container.store.listChatMessages(sessionUuid) }
        assertEquals(7, dbMessages.size)
        assertEquals(7, controller.ui.value.messages.size)

        val expectedTexts = listOf(
            testPersona.openingLine,
            userTurns[0],
            "We have lovely travel guides over here.",
            userTurns[1],
            "This illustrated edition is twelve pounds.",
            userTurns[2],
            "I can wrap it for you right away!"
        )
        expectedTexts.forEach { msgText ->
            composeRule.onNodeWithTag("chat_message_list").performScrollToNode(hasText(msgText))
            composeRule.onNodeWithText(msgText).assertIsDisplayed()
        }
    }

    @Test
    fun typingThreeLinesWithKeyboard_expandsInputAtLeastThreeLinesAndDisplays() {
        val controller = RoleplayController(container)
        controller.openPersonaChat(testPersona)

        composeRule.setContent {
            EnglishCoachTheme(
                themeMode = ThemeMode.LIGHT,
                fontScaleTier = FontScaleTier.STANDARD
            ) {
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
                        RoleplayRoute(controller = controller)
                    }
                }
            }
        }

        composeRule.waitUntil(timeoutMillis = 5_000) {
            controller.ui.value.messages.size == 1 && controller.ui.value.activeSession != null
        }

        val inputNode = composeRule.onNodeWithTag("overlay_input_field")
        inputNode.performClick()
        inputNode.performTextInput(
            "Line one of a long message.\nLine two of the message.\nLine three clearly visible.\nLine four to confirm expansion."
        )
        composeRule.waitForIdle()
        inputNode.assertIsDisplayed()

        val bounds = inputNode.fetchSemanticsNode().boundsInRoot
        val heightPx = bounds.bottom - bounds.top
        val minThreeLinePx = with(composeRule.density) { (24.dp * 3f + 24.dp).toPx() }
        assertTrue(
            "Expected input height >= $minThreeLinePx px for 3+ lines, actual $heightPx px",
            heightPx >= minThreeLinePx
        )
    }

    @Test
    fun fontScale20_roleplayTopBarStaysUnderTwentyPercentOfScreenHeight() {
        val controller = RoleplayController(container)
        controller.openPersonaChat(testPersona)

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                EnglishCoachTheme(
                    themeMode = ThemeMode.LIGHT,
                    fontScaleTier = FontScaleTier.STANDARD
                ) {
                    Box(modifier = Modifier.fillMaxSize().testTag("roleplay_root_box")) {
                        RoleplayRoute(controller = controller)
                    }
                }
            }
        }

        composeRule.waitUntil(timeoutMillis = 5_000) {
            controller.ui.value.messages.size == 1 && controller.ui.value.activeSession != null
        }
        composeRule.waitForIdle()

        val rootBounds = composeRule.onNodeWithTag("roleplay_root_box").fetchSemanticsNode().boundsInRoot
        val topBarBounds = composeRule.onNodeWithTag("roleplay_top_bar").fetchSemanticsNode().boundsInRoot
        val topBarRatio = (topBarBounds.bottom - topBarBounds.top) / (rootBounds.bottom - rootBounds.top)
        assertTrue(
            "Expected top bar height ratio < 0.20 at fontScale=2.0, actual $topBarRatio",
            topBarRatio < 0.20f
        )
    }
}
