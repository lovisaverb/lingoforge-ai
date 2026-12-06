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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.englishcoach.app.core.data.SeedData
import com.englishcoach.app.core.domain.SpeakingHelpSuggestion
import com.englishcoach.app.core.model.FontScaleTier
import com.englishcoach.app.core.model.MissionDef
import com.englishcoach.app.core.model.MistakeCard
import com.englishcoach.app.core.model.MistakeReviewEvent
import com.englishcoach.app.core.model.ThemeMode
import com.englishcoach.app.ui.review.MistakeDeckController
import com.englishcoach.app.ui.review.MistakeDeckRoute
import com.englishcoach.app.ui.roleplay.SpeakingHelpDialog
import com.englishcoach.app.ui.theme.EnglishCoachTheme
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream

@RunWith(AndroidJUnit4::class)
class Plan0012ScreenshotsAndUiTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private lateinit var container: AppContainer
    private val savedCards = mutableListOf<MistakeCard>()
    private val savedEvents = mutableListOf<MistakeReviewEvent>()
    private val testCardIds = mutableListOf<String>()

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
            testCardIds.forEach { container.store.deleteMistakeCard(it) }
            savedCards.forEach { container.store.upsertMistakeCard(it) }
            savedEvents.forEach { container.store.insertReviewEventIfAbsent(it) }
        }
    }

    private fun saveScreenshot(filename: String) {
        val inst = InstrumentationRegistry.getInstrumentation()
        composeRule.waitForIdle()
        Thread.sleep(450)
        val bitmap = inst.uiAutomation.takeScreenshot()
            ?: error("uiAutomation.takeScreenshot returned null for $filename")
        val outDir = File(inst.targetContext.externalCacheDir, "0012-after").apply { mkdirs() }
        val outFile = File(outDir, filename)
        FileOutputStream(outFile).use { fos ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, fos)
        }
        bitmap.recycle()
    }

    @Composable
    private fun MainTabScaffoldShell(
        themeMode: ThemeMode,
        selectedTabIndex: Int,
        content: @Composable () -> Unit
    ) {
        EnglishCoachTheme(themeMode = themeMode, fontScaleTier = FontScaleTier.STANDARD) {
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

    private fun runDeckAnswerRevealScreenshot(themeMode: ThemeMode, filename: String) {
        runBlocking {
            savedCards.clear()
            savedEvents.clear()
            savedCards.addAll(container.store.listMistakeCards())
            savedEvents.addAll(container.store.listReviewEvents())
            savedCards.forEach { container.store.deleteMistakeCard(it.uuid) }
        }
        val cardId = "plan0012-reveal-${themeMode.name}"
        testCardIds += cardId
        val sample = SeedData.starterSampleMistakeCard(0L).copy(
            uuid = cardId,
            dueAtEpochMs = 0L
        )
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
        composeRule.onNodeWithText("看標準答案").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(sample.explanationZh).assertIsDisplayed()
        saveScreenshot(filename)
    }

    @Test
    fun captureDeckAnswerReveal_light() {
        runDeckAnswerRevealScreenshot(ThemeMode.LIGHT, "deck-answer-reveal-light.png")
    }

    @Test
    fun captureDeckAnswerReveal_dark() {
        runDeckAnswerRevealScreenshot(ThemeMode.DARK, "deck-answer-reveal-dark.png")
    }

    @Test
    fun speakingHelpDialog_focusBlankQueryResultsErrorAndDarkScreenshots() {
        val capturedQueries = mutableListOf<String>()
        val fakeSuggestions = listOf(
            SpeakingHelpSuggestion(
                english = "Could I get a hot flat white with oat milk?",
                noteZh = "向店員點一杯熱燕麥奶白咖啡，語氣自然有禮（推進點餐任務）。"
            ),
            SpeakingHelpSuggestion(
                english = "By the way, do you take Apple Pay or credit cards?",
                noteZh = "順便詢問能不能使用 Apple Pay 或刷信用卡（推進確認付款方式任務）。"
            )
        )
        val twoMissions = listOf(
            MissionDef("m2", "點一杯客製化熱咖啡"),
            MissionDef("m3", "確認店內是否收信用卡")
        )

        var suggestionsState by mutableStateOf<List<SpeakingHelpSuggestion>>(emptyList())
        var wasBlankQueryState by mutableStateOf(false)
        var missionsState by mutableStateOf<List<MissionDef>>(emptyList())
        var errorState by mutableStateOf<String?>(null)

        composeRule.setContent {
            EnglishCoachTheme(themeMode = ThemeMode.DARK, fontScaleTier = FontScaleTier.STANDARD) {
                SpeakingHelpDialog(
                    suggestions = suggestionsState,
                    wasBlankQueryResult = wasBlankQueryState,
                    unfinishedMissions = missionsState,
                    errorMessage = errorState,
                    isLoading = false,
                    onAsk = { capturedQueries += it },
                    onSpeak = {},
                    onPick = {},
                    onDismiss = {}
                )
            }
        }

        // 1. Freshly opened dialog: input auto-focused, ask button enabled even when empty, dark screenshot #1
        composeRule.waitForIdle()
        Thread.sleep(300)
        composeRule.onNodeWithTag("speaking_help_input").assertIsFocused()
        composeRule.onNodeWithTag("speaking_help_ask_button").assertIsEnabled()
        saveScreenshot("speaking-help-opened-dark.png")

        // 2. Click ask button with empty query -> onAsk("")
        composeRule.onNodeWithTag("speaking_help_ask_button").performClick()
        assertEquals(listOf(""), capturedQueries)

        // 3. Type Chinese text -> click button AND trigger IME Search action -> onAsk("這家店只收現金")
        composeRule.onNodeWithTag("speaking_help_input").performTextInput("這家店只收現金")
        composeRule.onNodeWithTag("speaking_help_ask_button").performClick()
        assertEquals(listOf("", "這家店只收現金"), capturedQueries)

        composeRule.onNodeWithTag("speaking_help_input").performImeAction()
        assertEquals(listOf("", "這家店只收現金", "這家店只收現金"), capturedQueries)

        Espresso.closeSoftKeyboard()
        composeRule.waitForIdle()

        // 4. Error message renders inside dialog
        composeRule.runOnUiThread {
            errorState = "等待 AI 回應逾時，請再按一次"
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("speaking_help_error").assertIsDisplayed()
        composeRule.onNodeWithText("等待 AI 回應逾時，請再按一次").assertIsDisplayed()

        // 5. Blank-query result with unfinished missions -> clear input, reminder + task bullets + 2 suggestions + dark screenshot #2
        composeRule.onNodeWithTag("speaking_help_input").performTextClearance()
        Espresso.closeSoftKeyboard()
        composeRule.waitForIdle()
        composeRule.runOnUiThread {
            errorState = null
            suggestionsState = fakeSuggestions
            wasBlankQueryState = true
            missionsState = twoMissions
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("💡 試著把對話帶向還沒完成的任務：").assertIsDisplayed()
        composeRule.onNodeWithText("• 點一杯客製化熱咖啡").assertIsDisplayed()
        composeRule.onNodeWithText("• 確認店內是否收信用卡").assertIsDisplayed()
        composeRule.onNodeWithText(fakeSuggestions[0].english).assertIsDisplayed()
        composeRule.onNodeWithText(fakeSuggestions[1].english).assertIsDisplayed()
        saveScreenshot("speaking-help-blank-result-dark.png")

        // 6. Blank-query result with ALL missions finished -> shows all-done banner
        composeRule.runOnUiThread {
            missionsState = emptyList()
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("✅ 任務都完成了，可以繼續自由聊，或結束對話看成績單").assertIsDisplayed()

        // 7. Non-blank query result -> reminder block hidden
        composeRule.runOnUiThread {
            wasBlankQueryState = false
        }
        composeRule.waitForIdle()
        assertEquals(
            0,
            composeRule.onAllNodesWithText("💡 試著把對話帶向還沒完成的任務：").fetchSemanticsNodes().size
        )
        assertEquals(
            0,
            composeRule.onAllNodesWithText("✅ 任務都完成了，可以繼續自由聊，或結束對話看成績單").fetchSemanticsNodes().size
        )
    }
}
