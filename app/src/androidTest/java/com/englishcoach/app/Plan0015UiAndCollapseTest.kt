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
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.englishcoach.app.core.model.AiSpeechStyle
import com.englishcoach.app.core.model.FontScaleTier
import com.englishcoach.app.core.model.IssueType
import com.englishcoach.app.core.model.MissionDef
import com.englishcoach.app.core.model.MistakeCard
import com.englishcoach.app.core.model.MistakeReviewEvent
import com.englishcoach.app.core.model.PersonaCard
import com.englishcoach.app.core.model.ProviderId
import com.englishcoach.app.core.model.ThemeMode
import com.englishcoach.app.core.security.CredentialSlotState
import com.englishcoach.app.ui.review.MistakeDeckController
import com.englishcoach.app.ui.review.MistakeDeckRoute
import com.englishcoach.app.ui.roleplay.RoleplayController
import com.englishcoach.app.ui.roleplay.RoleplayRoute
import com.englishcoach.app.ui.roleplay.deletePersonaCascade
import com.englishcoach.app.ui.settings.SettingsController
import com.englishcoach.app.ui.settings.SettingsRoute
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
class Plan0015UiAndCollapseTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private lateinit var container: AppContainer
    private val savedCards = mutableListOf<MistakeCard>()
    private val savedEvents = mutableListOf<MistakeReviewEvent>()
    private val cleanupPersonaIds = mutableListOf<String>()
    private var savedGeminiSlot: CredentialSlotState? = null
    private var restoreGeminiSlot = false
    private var savedActiveProvider: ProviderId? = null
    private var savedActiveModel: String? = null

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
            if (savedCards.isNotEmpty() || savedEvents.isNotEmpty()) {
                container.store.listMistakeCards().forEach { container.store.deleteMistakeCard(it.uuid) }
                savedCards.forEach { container.store.upsertMistakeCard(it) }
                savedEvents.forEach { container.store.insertReviewEventIfAbsent(it) }
                savedCards.clear()
                savedEvents.clear()
            }
            if (restoreGeminiSlot) {
                when (val prev = savedGeminiSlot) {
                    is CredentialSlotState.Valid -> container.vault.saveKey(ProviderId.GEMINI, prev.apiKey)
                    else -> container.vault.clearKey(ProviderId.GEMINI)
                }
                restoreGeminiSlot = false
            }
            val prevProv = savedActiveProvider
            val prevModel = savedActiveModel
            if (prevProv != null && prevModel != null) {
                container.preferences.setActiveLlm(prevProv, prevModel)
                savedActiveProvider = null
                savedActiveModel = null
            }
        }
    }

    @Composable
    private fun MainTabScaffoldShell(
        selectedTabIndex: Int,
        content: @Composable () -> Unit
    ) {
        EnglishCoachTheme(themeMode = ThemeMode.DARK, fontScaleTier = FontScaleTier.STANDARD) {
            Scaffold(
                bottomBar = {
                    NavigationBar {
                        NavigationBarItem(selected = selectedTabIndex == 0, onClick = {}, icon = { Icon(Icons.Default.Home, null) }, label = { Text("角色對話") })
                        NavigationBarItem(selected = selectedTabIndex == 1, onClick = {}, icon = { Icon(Icons.Default.Build, null) }, label = { Text("檢定考場") })
                        NavigationBarItem(selected = selectedTabIndex == 2, onClick = {}, icon = { Icon(Icons.Default.Check, null) }, label = { Text("錯題閃卡") })
                        NavigationBarItem(selected = selectedTabIndex == 3, onClick = {}, icon = { Icon(Icons.Default.Settings, null) }, label = { Text("設定與金鑰") })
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

    private fun prepareIsolatedDeckWithCard(card: MistakeCard): MistakeDeckController {
        runBlocking {
            savedCards.clear()
            savedEvents.clear()
            savedCards.addAll(container.store.listMistakeCards())
            savedEvents.addAll(container.store.listReviewEvents())
            savedCards.forEach { container.store.deleteMistakeCard(it.uuid) }
            container.store.upsertMistakeCard(card)
        }
        return MistakeDeckController(container)
    }

    @Test
    fun deckResultPanel_showsLabeledPreviousEvidenceAndExplanationBelowFeedback() {
        val card = MistakeCard(
            uuid = "plan0015-result-labels",
            learningPointKey = "collocation_under_duress",
            issueType = IssueType.COLLOCATION,
            contextScenario = "緊急談判現場",
            intendedMeaningZh = "我是在脅迫之下才簽的。",
            originalMistakeEvidence = "He made me sign it under the threat of a sword.",
            correctedText = "I was forced to sign it under duress.",
            targetExpressions = listOf("under duress"),
            explanationZh = "「under the threat of a sword」文法正確但略顯中式直譯，日常英文常說 under duress。",
            dueAtEpochMs = 0L
        )
        val controller = prepareIsolatedDeckWithCard(card)
        composeRule.setContent {
            MainTabScaffoldShell(selectedTabIndex = 2) {
                MistakeDeckRoute(controller = controller)
            }
        }
        composeRule.waitUntil(5_000) { controller.ui.value.currentCard?.uuid == card.uuid }

        composeRule.onNodeWithTag("overlay_input_field").performClick()
        composeRule.onNodeWithTag("overlay_input_field").performTextInput("I was forced to sign it under duress.")
        composeRule.onNodeWithTag("overlay_primary_button").performClick()

        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithText("上次說法：${card.originalMistakeEvidence}").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("mistake_result_panel").assertIsDisplayed()
        val feedbackNode = composeRule.onNodeWithText("精準道地！完全符合目標句型。", substring = true)
            .assertIsDisplayed()
            .fetchSemanticsNode()
        val prevEvidenceNode = composeRule.onNodeWithText("上次說法：${card.originalMistakeEvidence}")
            .assertIsDisplayed()
            .fetchSemanticsNode()
        val prevExplainNode = composeRule.onNodeWithText("上次的解說：${card.explanationZh}")
            .assertIsDisplayed()
            .fetchSemanticsNode()

        assertTrue(prevEvidenceNode.boundsInRoot.top >= feedbackNode.boundsInRoot.bottom)
        assertTrue(prevExplainNode.boundsInRoot.top >= prevEvidenceNode.boundsInRoot.bottom)
    }

    @Test
    fun deckInput_expandsWhenTypingLongText_andCollapsesWhenTappingOutsideButtonWithoutSwallowingClick() {
        val card = MistakeCard(
            uuid = "plan0015-deck-collapse",
            learningPointKey = "payment_cash_only",
            issueType = IssueType.COLLOCATION,
            contextScenario = "咖啡廳櫃檯點餐",
            intendedMeaningZh = "這家店只收現金。",
            originalMistakeEvidence = "I only cash",
            correctedText = "This shop is cash only.",
            targetExpressions = listOf("This shop is cash only."),
            explanationZh = "在 be 動詞後說明只收現金通常說 cash only。",
            dueAtEpochMs = 0L
        )
        val controller = prepareIsolatedDeckWithCard(card)
        composeRule.setContent {
            MainTabScaffoldShell(selectedTabIndex = 2) {
                MistakeDeckRoute(controller = controller)
            }
        }
        composeRule.waitUntil(5_000) { controller.ui.value.currentCard?.uuid == card.uuid }
        composeRule.waitForIdle()

        val collapsedHeight = composeRule.onNodeWithTag("overlay_input_surface").fetchSemanticsNode().size.height
        val longSentence = "I have been trying very hard to explain to everyone at this busy cafe counter why this particular neighborhood shop has always accepted only cash payments."
        composeRule.onNodeWithTag("overlay_input_field").performClick()
        composeRule.onNodeWithTag("overlay_input_field").performTextInput(longSentence)

        composeRule.waitUntil(5_000) {
            composeRule.onNodeWithTag("overlay_input_surface").fetchSemanticsNode().size.height > collapsedHeight * 1.5f
        }

        // Tapping outside button ("看標準答案") must BOTH clear focus / collapse the input AND open the answer reveal!
        composeRule.onNodeWithText("看標準答案").performClick()
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithText("推薦表達：", substring = true).fetchSemanticsNodes().isNotEmpty() &&
                composeRule.onNodeWithTag("overlay_input_surface").fetchSemanticsNode().size.height <= collapsedHeight + 8
        }

        composeRule.onNodeWithText("推薦表達：", substring = true).assertIsDisplayed()
        assertEquals(longSentence, controller.ui.value.answerInput)
    }

    @Test
    fun roleplayInput_expandsWhenTypingLongText_andCollapsesWhenTappingChatListWhilePreservingText() {
        val personaId = "plan0015-roleplay-collapse"
        cleanupPersonaIds += personaId
        val persona = PersonaCard(
            uuid = personaId,
            title = "0015 Collapse Test",
            universeOrScene = "Seattle Corner Cafe",
            userRole = "Customer",
            aiRole = "Barista",
            loreContext = "Quiet morning",
            aiPersonality = "Friendly",
            openingLine = "Morning! What can I get for you?",
            missions = listOf(MissionDef("m1", "向店員點一杯咖啡")),
            speechStyle = AiSpeechStyle.PURE_MODERN
        )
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
            controller.ui.value.messages.size == 1 &&
                controller.ui.value.activeSession != null &&
                composeRule.onAllNodes(hasText("Barista")).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitForIdle()

        val collapsedHeight = composeRule.onNodeWithTag("overlay_input_surface").fetchSemanticsNode().size.height
        val longSentence = "Good morning, I would really appreciate a large iced Americano with no sugar and maybe a blueberry muffin warmed up on the side if you still have some."
        composeRule.onNodeWithTag("overlay_input_field").performClick()
        composeRule.onNodeWithTag("overlay_input_field").performTextInput(longSentence)

        composeRule.waitUntil(5_000) {
            composeRule.onNodeWithTag("overlay_input_surface").fetchSemanticsNode().size.height > collapsedHeight * 1.5f
        }

        // Tap the visible upper chat area above the 60% overlay bar
        composeRule.onNodeWithTag("chat_message_list").performTouchInput {
            click(Offset(centerX, height * 0.15f))
        }
        composeRule.waitUntil(5_000) {
            composeRule.onNodeWithTag("overlay_input_surface").fetchSemanticsNode().size.height <= collapsedHeight + 8
        }
        assertEquals(longSentence, controller.ui.value.inputText)
    }

    @Test
    fun settingsKeyGuard_blocksBlankSave_confirmsReplace_andUndoesDeleteViaSnackbar() {
        runBlocking {
            val prefs = container.preferences.current()
            savedActiveProvider = prefs.activeLlmProvider
            savedActiveModel = prefs.activeLlmModel
            savedGeminiSlot = container.vault.getSlotState(ProviderId.GEMINI)
            restoreGeminiSlot = true
            container.preferences.setActiveLlm(ProviderId.GEMINI, "gemini-2.5-flash")
            container.vault.saveKey(ProviderId.GEMINI, "sk-aaaaaaaaaaaa1111")
        }

        val controller = SettingsController(container)
        composeRule.setContent {
            MainTabScaffoldShell(selectedTabIndex = 3) {
                SettingsRoute(
                    controller = controller,
                    onExportJsonClicked = {},
                    onImportJsonClicked = {}
                )
            }
        }

        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithText("狀態：已加密儲存 (尾碼 ...1111)").fetchSemanticsNodes().isNotEmpty()
        }

        // 1. Blank input when key exists -> no dialog, shows "請先輸入金鑰", key preserved
        composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("加密儲存"))
        composeRule.onNodeWithText("加密儲存").performClick()
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithText("請先輸入金鑰", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue(composeRule.onAllNodesWithText("取代 Gemini 的金鑰？").fetchSemanticsNodes().isEmpty())
        composeRule.onNodeWithText("狀態：已加密儲存 (尾碼 ...1111)").assertIsDisplayed()

        // 2. Non-blank new key when valid key exists -> confirmation dialog; Cancel preserves key
        composeRule.onNodeWithTag("settings_key_input").performClick()
        composeRule.onNodeWithTag("settings_key_input").performTextInput("sk-bbbbbbbbbbbb2222")
        composeRule.onNodeWithText("加密儲存").performClick()
        composeRule.onNodeWithText("取代 Gemini 的金鑰？").assertIsDisplayed()
        composeRule.onNodeWithText("…1111", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("…2222", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("取消").performClick()
        composeRule.waitForIdle()
        assertTrue(composeRule.onAllNodesWithText("取代 Gemini 的金鑰？").fetchSemanticsNodes().isEmpty())
        composeRule.onNodeWithText("狀態：已加密儲存 (尾碼 ...1111)").assertIsDisplayed()
        val draftEditable = composeRule.onNodeWithTag("settings_key_input")
            .fetchSemanticsNode()
            .config[SemanticsProperties.EditableText]
            .text
        assertEquals("sk-bbbbbbbbbbbb2222".length, draftEditable.length)

        // 3. Delete key -> confirm dialog -> Empty -> Snackbar Undo -> restored to ...1111
        composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("刪除這把金鑰"))
        composeRule.onNodeWithText("刪除這把金鑰").performClick()
        composeRule.onNodeWithText("刪除 Gemini 的金鑰？").assertIsDisplayed()
        composeRule.onNodeWithText("刪除").performClick()

        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithText("狀態：尚未填入").fetchSemanticsNodes().isNotEmpty() &&
                composeRule.onAllNodesWithText("復原").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("復原").performClick()
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithText("狀態：已加密儲存 (尾碼 ...1111)").fetchSemanticsNodes().isNotEmpty()
        }
    }
}
