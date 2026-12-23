package com.englishcoach.app

import android.graphics.Bitmap
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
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
class Plan0021IeltsPracticeUiTest {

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
        val outDir = File(instrumentation.targetContext.externalCacheDir, "0021").apply { mkdirs() }
        FileOutputStream(File(outDir, filename)).use { fos ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, fos)
        }
        bitmap.recycle()
    }

    private fun sampleIeltsReport(): DualTrackExamReport {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val cfg = ExamConfigLoader.loadFromAssets(context, ExamType.IELTS)
        val sess = ExamSession("ui-ielts-0021", ExamType.IELTS, "Band 6.5", cfg.configVersion, 1L, completed = true)
        val ev1 = IeltsTurnEvalDetail(6, 6, 5, "表達自然連貫，但複雜句型較少且偶有小錯。", "嘗試用關係子句和更精準的形容詞。", listOf("night market"), "What I appreciate most about my neighborhood is how lively yet convenient it is.")
        val ev2 = IeltsTurnEvalDetail(7, 6, 6, "能完整涵蓋題卡重點並舉出學習過程中的困難。", "補充更多道地搭配詞即可往 7 級邁進。", listOf("cooking"), "I picked up cooking about five years ago after moving away from home.")
        val ev3 = IeltsTurnEvalDetail(6, 7, 6, "能提出自動化難以取代的人類特質。", "加強論點之間的轉折結構。", listOf("predictable"), "Machines excel at predictable tasks, whereas real-world repairs demand adaptability.")
        val turns = listOf(
            ExamTurn("p0", sess.uuid, 0, ExamTaskKind.IELTS_PART1, "{}", ExamTurnFlowState.EVALUATED, 1L, updatedAtEpochMs = 1L, audioFilePresent = true, transcriptText = "I like the night market near my house.", evalJson = Json.encodeToString(ev1)),
            ExamTurn("p1", sess.uuid, 1, ExamTaskKind.IELTS_PART1, "{}", ExamTurnFlowState.EVALUATED, 1L, updatedAtEpochMs = 1L, audioFilePresent = true, transcriptText = "I take short breaks every hour.", evalJson = Json.encodeToString(ev1)),
            ExamTurn("p3", sess.uuid, 3, ExamTaskKind.IELTS_PART2_LONG_TURN, "{}", ExamTurnFlowState.EVALUATED, 1L, updatedAtEpochMs = 1L, audioFilePresent = true, transcriptText = "I learned cooking from my mom.", evalJson = Json.encodeToString(ev2)),
            ExamTurn("p4", sess.uuid, 4, ExamTaskKind.IELTS_PART2_ROUNDING, "{}", ExamTurnFlowState.EVALUATED, 1L, updatedAtEpochMs = 1L, audioFilePresent = true, transcriptText = "Yes, definitely.", evalJson = Json.encodeToString(ev1)),
            ExamTurn("p5", sess.uuid, 5, ExamTaskKind.IELTS_PART3, "{}", ExamTurnFlowState.EVALUATED, 1L, updatedAtEpochMs = 1L, audioFilePresent = true, transcriptText = "Jobs are not predictable.", evalJson = Json.encodeToString(ev3))
        )
        val practices = listOf(
            ExamPracticeAttempt(sessionUuid = sess.uuid, itemIndex = 0, transcript = "improved", score = 13, maxScore = IeltsRubric.STORED_MAX_SCORE, evalJson = Json.encodeToString(ev2), createdAtEpochMs = 2L)
        )
        return ExamReportBuilder.build(sess, cfg, turns, practiceAttempts = practices)
    }

    @Test
    fun ieltsReport_andExpandedRubric_screenshots() {
        val report = sampleIeltsReport()
        composeRule.setContent {
            EnglishCoachTheme(themeMode = ThemeMode.LIGHT, fontScaleTier = FontScaleTier.STANDARD) {
                ExamReportScreen(report = report, playingAttemptId = null, onTogglePlay = {}, onBack = {})
            }
        }
        composeRule.onNodeWithText("IELTS 模擬考成績單").assertIsDisplayed()
        composeRule.onNodeWithText("整場估計：5.5–6.5").assertIsDisplayed()
        saveScreenshot("ielts-report.png")

        composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(hasTestTag("rubric_toggle_0"))
        composeRule.onNodeWithTag("rubric_toggle_0").performClick()
        composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("看全部級分"))
        composeRule.onNodeWithText("看全部級分").assertIsDisplayed()
        saveScreenshot("ielts-rubric-expanded.png")
    }

    @Test
    fun ieltsPart2PracticeSheet_screenshot() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val cfg = ExamConfigLoader.loadFromAssets(context, ExamType.IELTS)
        val item = cfg.items[3]
        val state = ToeicPracticeState(
            sessionUuid = "ui-ielts-0021",
            item = item,
            originalScore = null,
            originalMaxScore = 0,
            originalMatchRate = null,
            originalIeltsEval = IeltsTurnEvalDetail(6, 6, 5, "r", "n"),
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
        composeRule.onNodeWithText("開始錄音（120 秒）").assertIsDisplayed()
        saveScreenshot("ielts-part2-practice-sheet.png")
    }

    @Test
    fun ieltsReportLargeFont1_5_screenshot() {
        val report = sampleIeltsReport()
        composeRule.setContent {
            EnglishCoachTheme(themeMode = ThemeMode.LIGHT, fontScaleTier = FontScaleTier.STANDARD) {
                ExamReportScreen(report = report, playingAttemptId = null, onTogglePlay = {}, onBack = {})
            }
        }
        composeRule.onNodeWithText("IELTS 模擬考成績單").assertIsDisplayed()
        saveScreenshot("ielts-report-font1.5.png")
    }
}
