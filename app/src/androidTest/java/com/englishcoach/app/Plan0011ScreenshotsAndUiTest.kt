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
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.englishcoach.app.core.data.SeedData
import com.englishcoach.app.core.data.SqliteCoachStore
import com.englishcoach.app.core.domain.FlashcardGrader
import com.englishcoach.app.core.domain.Sm2Scheduler
import com.englishcoach.app.core.llm.LlmRequestExecutor
import com.englishcoach.app.core.model.AiSpeechStyle
import com.englishcoach.app.core.model.FlashcardOutcome
import com.englishcoach.app.core.model.FontScaleTier
import com.englishcoach.app.core.model.IssueType
import com.englishcoach.app.core.model.MissionDef
import com.englishcoach.app.core.model.MistakeCard
import com.englishcoach.app.core.model.MistakeReviewEvent
import com.englishcoach.app.core.model.PersonaCard
import com.englishcoach.app.core.model.ThemeMode
import com.englishcoach.app.core.model.TtsProvider
import com.englishcoach.app.core.model.VoiceAge
import com.englishcoach.app.core.model.VoiceGender
import com.englishcoach.app.ui.review.DeckCollection
import com.englishcoach.app.ui.review.MistakeDeckController
import com.englishcoach.app.ui.review.MistakeDeckRoute
import com.englishcoach.app.ui.review.MistakeDeckSessionManager
import com.englishcoach.app.ui.roleplay.RoleplayController
import com.englishcoach.app.ui.roleplay.RoleplayRoute
import com.englishcoach.app.ui.roleplay.TitleVisualOverflowKey
import com.englishcoach.app.ui.roleplay.deletePersonaCascade
import com.englishcoach.app.ui.theme.EnglishCoachTheme
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream
import java.time.ZonedDateTime

@RunWith(AndroidJUnit4::class)
class Plan0011ScreenshotsAndUiTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private lateinit var container: AppContainer
    private val savedExistingCards = mutableListOf<MistakeCard>()
    private val savedExistingEvents = mutableListOf<MistakeReviewEvent>()
    private val savedExistingPersonas = mutableListOf<PersonaCard>()
    private val testCardIds = mutableListOf<String>()
    private val testPersonaIds = mutableListOf<String>()
    private val cleanupDbNames = mutableListOf<String>()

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
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        cleanupDbNames.forEach { ctx.deleteDatabase(it) }
        runBlocking {
            testCardIds.forEach { container.store.deleteMistakeCard(it) }
            testPersonaIds.forEach { deletePersonaCascade(container.store, it) }
            savedExistingCards.forEach { container.store.upsertMistakeCard(it) }
            savedExistingEvents.forEach { container.store.insertReviewEventIfAbsent(it) }
            savedExistingPersonas.forEach { container.store.upsertPersona(it) }
        }
    }

    @Composable
    private fun MainTabShell(selectedTab: Int, content: @Composable () -> Unit) {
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
        val outDir = File(inst.targetContext.externalCacheDir, "0011-after").apply { mkdirs() }
        FileOutputStream(File(outDir, filename)).use { fos ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, fos)
        }
        bitmap.recycle()
    }

    private fun stashAndClearCards() = runBlocking {
        savedExistingCards.clear()
        savedExistingEvents.clear()
        val existingCards = container.store.listMistakeCards()
        savedExistingCards += existingCards
        savedExistingEvents += container.store.listReviewEvents(null)
        existingCards.forEach { container.store.deleteMistakeCard(it.uuid) }
    }

    private fun stashAndClearPersonas() = runBlocking {
        savedExistingPersonas.clear()
        val existing = container.store.listPersonas()
        savedExistingPersonas += existing
        existing.forEach { container.store.deletePersona(it.uuid) }
    }

    private fun sampleCard(
        uuid: String,
        issueType: IssueType,
        dueAtMs: Long,
        meaningZh: String,
        corrected: String
    ): MistakeCard = MistakeCard(
        uuid = uuid,
        learningPointKey = "pt_$uuid",
        issueType = issueType,
        contextScenario = "西雅圖咖啡廳對話 ($uuid)",
        intendedMeaningZh = meaningZh,
        originalMistakeEvidence = "original $uuid",
        correctedText = corrected,
        targetExpressions = listOf(corrected),
        explanationZh = "這是道地的日常英語說法。",
        sm2Repetitions = if (dueAtMs > System.currentTimeMillis()) 1 else 0,
        sm2IntervalDays = if (dueAtMs > System.currentTimeMillis()) 3 else 0,
        sm2EaseFactor = 2.5,
        dueAtEpochMs = dueAtMs,
        updatedAtEpochMs = System.currentTimeMillis()
    )

    private fun samplePersona(idx: Int): PersonaCard {
        val id = "shot-0011-persona-$idx"
        testPersonaIds += id
        return PersonaCard(
            uuid = id,
            title = "角色情境 #$idx：倫敦書店與茶敘練習",
            universeOrScene = "倫敦百年書店與午後紅茶沙龍第 $idx 區",
            userRole = "顧客",
            aiRole = "店員 Alex #$idx",
            loreContext = "日常會話練習背景 #$idx",
            aiPersonality = "親切有耐心",
            openingLine = "Welcome in! How can I help you today?",
            missions = listOf(MissionDef("m1", "用英文自然打招呼並詢問推薦")),
            speechStyle = AiSpeechStyle.PURE_MODERN,
            ttsProvider = TtsProvider.ANDROID_NATIVE,
            nativeAccentTag = "en-US",
            voiceGender = VoiceGender.FEMALE,
            voiceAge = VoiceAge.YOUNG,
            updatedAtEpochMs = 1_700_000_000_000L + (10 - idx) * 1000L
        )
    }

    @Test
    fun sqliteCascadeDelete_removesCardAndReviewEvents_andPendingAppClosePreservesCard() = runBlocking {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val dbName = "test_0011_cascade_delete.db"
        cleanupDbNames += dbName
        ctx.deleteDatabase(dbName)

        val store = SqliteCoachStore(ctx, dbName)
        val clock = System.currentTimeMillis()
        val fixedClock = object : com.englishcoach.app.core.model.MonotonicClock {
            override fun elapsedRealtimeMs(): Long = clock
            override fun nowEpochMs(): Long = clock
        }
        val manager = MistakeDeckSessionManager(
            store = store,
            grader = FlashcardGrader(store, LlmRequestExecutor(store, fixedClock), fixedClock),
            clock = fixedClock
        )
        val c1 = sampleCard("cas-1", IssueType.COLLOCATION, clock - 5000L, "這家店只收現金。", "The shop is cash only.")
        store.upsertMistakeCard(c1)
        store.insertReviewEventIfAbsent(
            MistakeReviewEvent("ev-cas-1", c1.uuid, clock - 2000L, "only cash", FlashcardOutcome.INCORRECT)
        )

        manager.refreshDeck()
        // Simulate App closing while Snackbar is still visible -> NOT confirmed -> card & events remain in SQLite
        manager.requestDeleteCurrentCard()
        assertNotNull(store.getMistakeCard(c1.uuid))
        assertEquals(1, store.listReviewEvents(c1.uuid).size)

        // Confirm delete -> ON DELETE CASCADE deletes card AND mistake_review_events
        manager.confirmPendingDelete()
        assertNull(store.getMistakeCard(c1.uuid))
        assertEquals(0, store.listReviewEvents(c1.uuid).size)
    }

    @Test
    fun captureDeckDropdownFreePracticeSnackbarAndEmpty() {
        val tag = InstrumentationRegistry.getArguments().getString("screenshotTag") ?: "font1.0"
        stashAndClearCards()
        val now = System.currentTimeMillis()
        val futureDueDec5 = ZonedDateTime.of(2026, 12, 5, 10, 0, 0, 0, java.time.ZoneId.systemDefault())
            .toInstant().toEpochMilli().coerceAtLeast(now + 2 * Sm2Scheduler.DAY_MS)

        val cards = listOf(
            sampleCard("d-col-1", IssueType.COLLOCATION, now - 10_000L, "這家店只收現金。", "The shop is cash only."),
            sampleCard("d-col-2", IssueType.COLLOCATION, now - 5_000L, "我們等一下要去哪裡？", "Where are we going next?"),
            sampleCard("d-col-3", IssueType.COLLOCATION, futureDueDec5 + 20_000L, "請給我一點時間。", "Please give me a minute."),
            sampleCard("d-ten-1", IssueType.TENSE, futureDueDec5, "我昨天去那裡了。", "I went there yesterday."),
            sampleCard("d-ten-2", IssueType.TENSE, futureDueDec5 + 30_000L, "我已經看過那本書了。", "I have already read that book."),
            sampleCard("d-grm-1", IssueType.GRAMMAR, futureDueDec5 + 40_000L, "我想點一杯冰拿鐵。", "I want to order an iced latte."),
            sampleCard("d-wrd-1", IssueType.WORD_CHOICE, futureDueDec5 + 50_000L, "你今天還好嗎？", "How are you doing today?")
        )
        testCardIds += cards.map { it.uuid }
        runBlocking { cards.forEach { container.store.upsertMistakeCard(it) } }

        val controller = MistakeDeckController(container)
        composeRule.setContent { MainTabShell(2) { MistakeDeckRoute(controller) } }
        composeRule.waitUntil(5_000) { controller.ui.value.collectionOptions.size == 6 && controller.ui.value.dueTodayCount == 2 }
        composeRule.waitForIdle()

        // Confirm no Refresh button
        assertEquals(0, composeRule.onAllNodesWithText("重新整理").fetchSemanticsNodes().size)
        composeRule.onNodeWithTag("deck_collection_dropdown").assertIsDisplayed()
        saveScreenshot("deck-dropdown-collapsed-$tag.png")

        // Open collection dropdown -> assert 4 Chinese issue types visible & capture
        composeRule.onNodeWithTag("deck_collection_dropdown").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("搭配詞（3 張）").assertIsDisplayed()
        composeRule.onNodeWithText("時態（2 張）").assertIsDisplayed()
        composeRule.onNodeWithText("文法（1 張）").assertIsDisplayed()
        if (tag == "font1.0") {
            composeRule.onNodeWithText("用字（1 張）").assertIsDisplayed()
        }
        saveScreenshot("deck-dropdown-expanded-$tag.png")

        // Pick "時態（2 張）" -> first card is future-due -> exact answer shows Free Practice banner
        composeRule.onNodeWithText("時態（2 張）").performClick()
        composeRule.waitUntil(5_000) { controller.ui.value.currentCard?.uuid == "d-ten-1" }
        composeRule.onNodeWithTag("overlay_input_field").performTextInput("I went there yesterday.")
        composeRule.onNodeWithTag("overlay_primary_button").performClick()
        composeRule.waitUntil(5_000) { controller.ui.value.lastGrade != null }
        Espresso.closeSoftKeyboard()
        Thread.sleep(300)
        composeRule.waitForIdle()
        composeRule.onNodeWithText("🟢 過關！（自由練習，不影響複習排程）").assertIsDisplayed()
        saveScreenshot("deck-free-practice-result-$tag.png")

        // Switch to "今日待複習（2 張）", click Delete -> Snackbar visible ABOVE overlay input bar
        composeRule.onNodeWithTag("deck_collection_dropdown").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("今日待複習（2 張）").performClick()
        composeRule.waitUntil(5_000) { controller.ui.value.currentCard?.uuid == "d-col-1" }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("delete_card_button").performClick()
        composeRule.waitUntil(5_000) { controller.ui.value.pendingDeletion != null && controller.ui.value.currentCard?.uuid == "d-col-2" }
        composeRule.onNodeWithText("已刪除這張卡").assertIsDisplayed()
        composeRule.onNodeWithText("復原").assertIsDisplayed()
        composeRule.onNodeWithTag("overlay_input_surface").assertIsDisplayed()
        val snackBounds = composeRule.onNodeWithTag("deck_snackbar_host").fetchSemanticsNode().boundsInRoot
        val inputBounds = composeRule.onNodeWithTag("overlay_input_surface").fetchSemanticsNode().boundsInRoot
        assertTrue(
            "Delete Snackbar bottom (${snackBounds.bottom}) must stay above input surface top (${inputBounds.top})",
            snackBounds.bottom <= inputBounds.top + 2f
        )
        saveScreenshot("deck-delete-snackbar-$tag.png")

        // Undo deletion, push all cards to future Dec 5 -> show completed today empty screen
        composeRule.onNodeWithText("復原").performClick()
        composeRule.waitUntil(5_000) { controller.ui.value.pendingDeletion == null }
        runBlocking {
            cards.forEach { card ->
                if (card.dueAtEpochMs <= System.currentTimeMillis()) {
                    container.store.upsertMistakeCard(card.copy(dueAtEpochMs = futureDueDec5))
                }
            }
        }
        controller.refreshDeck()
        composeRule.waitUntil(5_000) { controller.ui.value.dueTodayCount == 0 && controller.ui.value.allCardsCount == 7 }
        composeRule.onNodeWithText("🎉 今天的複習都完成了").assertIsDisplayed()
        composeRule.onNodeWithTag("practice_all_cards_button").assertIsDisplayed()
        saveScreenshot("deck-due-empty-$tag.png")
    }

    @Test
    fun captureRoleplayHubHeaderAndFab() {
        val tag = InstrumentationRegistry.getArguments().getString("screenshotTag") ?: "font1.0"
        stashAndClearPersonas()
        runBlocking {
            for (i in 1..6) {
                container.store.upsertPersona(samplePersona(i))
            }
        }
        val controller = RoleplayController(container)
        composeRule.setContent { MainTabShell(0) { RoleplayRoute(controller) } }
        composeRule.waitUntil(5_000) { controller.ui.value.personas.size == 6 }
        composeRule.waitForIdle()

        val titleNode = composeRule.onNodeWithTag("roleplay_hub_title")
        titleNode.assertIsDisplayed()
        if (tag == "font1.0" || tag == "font1.3") {
            val overflow = titleNode.fetchSemanticsNode().config.getOrElse(TitleVisualOverflowKey) { true }
            assertFalse("Roleplay hub title must not overflow/truncate at $tag", overflow)
        }
        composeRule.onNodeWithTag("create_persona_fab").assertIsDisplayed()
        composeRule.onNodeWithText("AI 建角色", useUnmergedTree = true).assertIsDisplayed()
        val expandedFabBounds = composeRule.onNodeWithTag("create_persona_fab").fetchSemanticsNode().boundsInRoot
        assertTrue(
            "Expanded FAB width (${expandedFabBounds.width}) should exceed height (${expandedFabBounds.height})",
            expandedFabBounds.width > expandedFabBounds.height * 1.3f
        )
        saveScreenshot("roleplay-hub-fab-expanded-$tag.png")

        if (tag == "font1.0" || tag == "font2.0") {
            // Scroll down monotonically to the bottom (including 96.dp bottom contentPadding) to collapse FAB
            composeRule.onNodeWithTag("roleplay_persona_list").performTouchInput {
                swipeUp()
                swipeUp()
                swipeUp()
            }
            composeRule.waitUntil(5_000) {
                composeRule.onAllNodesWithText("AI 建角色", useUnmergedTree = true).fetchSemanticsNodes().isEmpty()
            }
            composeRule.waitForIdle()
            composeRule.onNodeWithContentDescription("AI 建角色").assertIsDisplayed()
            val deleteNodes = composeRule.onAllNodesWithContentDescription("刪除角色").fetchSemanticsNodes()
            assertTrue("Expected visible delete buttons at bottom", deleteNodes.isNotEmpty())
            val lastDeleteBounds = deleteNodes.last().boundsInRoot
            val fabBounds = composeRule.onNodeWithTag("create_persona_fab").fetchSemanticsNode().boundsInRoot
            assertTrue(
                "Last persona delete button ($lastDeleteBounds) must not be covered by FAB ($fabBounds)",
                lastDeleteBounds.bottom <= fabBounds.top + 2f || lastDeleteBounds.right <= fabBounds.left + 2f
            )
            saveScreenshot("roleplay-hub-fab-collapsed-$tag.png")

            // Add 7th persona -> click FAB -> shows limit Snackbar without opening builder dialog
            runBlocking { container.store.upsertPersona(samplePersona(7)) }
            controller.refreshPersonas()
            composeRule.waitUntil(5_000) { controller.ui.value.personas.size == 7 }
            composeRule.onNodeWithTag("create_persona_fab").performClick()
            composeRule.waitUntil(5_000) {
                composeRule.onAllNodes(
                    hasText("最多 7 個角色，請先刪除一個") and hasAnyAncestor(hasTestTag("roleplay_hub_snackbar_host"))
                ).fetchSemanticsNodes().isNotEmpty()
            }
            assertEquals(0, composeRule.onAllNodesWithText("AI 智慧展開角色卡").fetchSemanticsNodes().size)
            saveScreenshot("roleplay-hub-limit7-snackbar-$tag.png")
        }
    }
}
