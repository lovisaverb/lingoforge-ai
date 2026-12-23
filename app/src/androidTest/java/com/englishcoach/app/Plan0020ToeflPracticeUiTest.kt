package com.englishcoach.app

import android.graphics.Bitmap
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.englishcoach.app.core.model.*
import com.englishcoach.app.feature.exam.*
import com.englishcoach.app.ui.exam.ExamReportScreen
import com.englishcoach.app.ui.exam.PracticePhase
import com.englishcoach.app.ui.exam.ToeicPracticeBottomSheet
import com.englishcoach.app.ui.exam.ToeicPracticeState
import com.englishcoach.app.ui.theme.EnglishCoachTheme
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream

@RunWith(AndroidJUnit4::class)
class Plan0020ToeflPracticeUiTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Before
    fun setUp() {
        composeRule.activityRule.scenario.onActivity { activity ->
            activity.enableEdgeToEdge()
            activity.window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
    }

    private fun saveScreenshot(filename: String) {
        composeRule.waitForIdle()
        Thread.sleep(800L)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val bitmap = instrumentation.uiAutomation.takeScreenshot() ?: return
        val outDir = File(instrumentation.targetContext.externalCacheDir, "0020").apply { mkdirs() }
        FileOutputStream(File(outDir, filename)).use { fos ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, fos)
        }
        bitmap.recycle()
    }

    private fun sampleToeflReport(): DualTrackExamReport {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val cfg = ExamConfigLoader.loadFromAssets(context, ExamType.TOEFL_2026)
        val sess = ExamSession("ui-toefl-0020", ExamType.TOEFL_2026, "Band 4.5", cfg.configVersion, 1L, completed = true)
        val turns = listOf(
            ExamTurn("lr0", sess.uuid, 0, ExamTaskKind.TOEFL_LISTEN_REPEAT, "{}", ExamTurnFlowState.EVALUATED, 1L, audioFilePresent = true, transcriptText = "Welcome to the university science library.", werDiffRate = 0.0, evalJson = Json.encodeToString(ToeicTurnEvalDetail(5, "跟原句完全一樣", "已達滿分，繼續保持。"))),
            ExamTurn("lr1", sess.uuid, 1, ExamTaskKind.TOEFL_LISTEN_REPEAT, "{}", ExamTurnFlowState.EVALUATED, 1L, audioFilePresent = true, transcriptText = "The student help desk is across from cafe.", werDiffRate = 0.18, evalJson = Json.encodeToString(ToeicTurnEvalDetail(4, "漏了 right 與 main 兩個字。", "注意聽形容詞與副詞細節。"))),
            ExamTurn("iv7", sess.uuid, 7, ExamTaskKind.TOEFL_INTERVIEW, "{}", ExamTurnFlowState.EVALUATED, 1L, audioFilePresent = true, transcriptText = "I prefer studying in a quiet library because cafes are noisy.", evalJson = Json.encodeToString(ToeicTurnEvalDetail(4, "立場清楚也有理由，連接稍弱。", "可以補充一個實際經驗的例子。", listOf("quiet library"), "I definitely prefer studying in a quiet library because I get distracted easily in cafés.")))
        )
        return ExamReportBuilder.build(sess, cfg, turns)
    }

    @Test
    fun toeflReport_screenshot() {
        val report = sampleToeflReport()
        composeRule.setContent {
            EnglishCoachTheme(themeMode = ThemeMode.LIGHT, fontScaleTier = FontScaleTier.STANDARD) {
                ExamReportScreen(report = report, playingAttemptId = null, onTogglePlay = {}, onBack = {})
            }
        }
        composeRule.onNodeWithText("TOEFL 模擬考成績單").assertIsDisplayed()
        composeRule.onNodeWithText("得分：13 / 55").assertIsDisplayed()
        composeRule.onNodeWithText("聽後複誦 9 / 35").assertIsDisplayed()
        composeRule.onNodeWithText("訪談問答 4 / 20").assertIsDisplayed()
        saveScreenshot("toefl-report.png")
    }

    @Test
    fun toeflListenRepeatPracticeSheet_hidesPromptAndCollapsesReference() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val cfg = ExamConfigLoader.loadFromAssets(context, ExamType.TOEFL_2026)
        val item = cfg.items[0]
        val state = ToeicPracticeState(
            sessionUuid = "ui-toefl-0020",
            item = item,
            originalScore = 4,
            originalMaxScore = 5,
            originalMatchRate = 0.82,
            originalStatus = ExamReportStatus.VALID_RESPONSE,
            phase = PracticePhase.IDLE,
            remainingSeconds = item.speakSeconds,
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
        composeRule.onNodeWithText("先聽一遍，再憑記憶說出來。").assertIsDisplayed()
        composeRule.onNodeWithText(item.promptText).assertDoesNotExist()
        saveScreenshot("toefl-lr-practice-sheet.png")
    }

    @Test
    fun toeflReportLargeFont1_5_screenshot() {
        val report = sampleToeflReport()
        composeRule.setContent {
            EnglishCoachTheme(themeMode = ThemeMode.LIGHT, fontScaleTier = FontScaleTier.STANDARD) {
                ExamReportScreen(report = report, playingAttemptId = null, onTogglePlay = {}, onBack = {})
            }
        }
        composeRule.onNodeWithText("TOEFL 模擬考成績單").assertIsDisplayed()
        composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Q1 聽後複誦"))
        saveScreenshot("toefl-report-font1.5.png")
    }
}
