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
import com.englishcoach.app.feature.exam.ExamConfigLoader
import com.englishcoach.app.feature.exam.ExamReportBuilder
import com.englishcoach.app.feature.exam.ToeicTurnEvalDetail
import com.englishcoach.app.ui.exam.ExamReportScreen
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
class Plan0019DarkModeReportUiTest {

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
        val outDir = File(instrumentation.targetContext.externalCacheDir, "0019").apply { mkdirs() }
        FileOutputStream(File(outDir, filename)).use { fos ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, fos)
        }
        bitmap.recycle()
    }

    @Test
    fun darkModeToeicReport_showsBrightGreenAndAutoRetryHint() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val cfg = ExamConfigLoader.loadFromAssets(context, ExamType.TOEIC)
        val sess = ExamSession("ui-toeic-0019", ExamType.TOEIC, "Target 140", cfg.configVersion, 1L, completed = true)
        val eval = ToeicTurnEvalDetail(
            score = 2,
            reasonZh = "有描述主要場景但句型較少。",
            nextLevelZh = "可補充桌上的物品與互動細節。",
            citedEvidence = listOf("meeting in an office"),
            improvedSample = "Several colleagues are discussing a chart in a bright meeting room."
        )
        val turns = listOf(
            ExamTurn("t2", sess.uuid, 2, ExamTaskKind.TOEIC_PICTURE_DESC, "{}", ExamTurnFlowState.EVALUATED, 1L, audioFilePresent = true, transcriptText = "People are meeting in an office.", evalJson = Json.encodeToString(eval)),
            ExamTurn("t3", sess.uuid, 3, ExamTaskKind.TOEIC_PICTURE_DESC, "{}", ExamTurnFlowState.TRANSCRIPTION_FAILED, 1L, audioFilePresent = true, transcriptText = "There is a coffee shop.")
        )
        val jobs = mapOf(
            "t3" to PendingJob("transcribe:t3", "t3", sess.uuid, 1L, status = PendingJobStatus.RETRY_WAIT, lastError = "Gemini 忙碌中（503）")
        )
        val report = ExamReportBuilder.build(sess, cfg, turns, jobs)

        composeRule.setContent {
            EnglishCoachTheme(themeMode = ThemeMode.DARK, fontScaleTier = FontScaleTier.STANDARD) {
                ExamReportScreen(
                    report = report,
                    playingAttemptId = null,
                    onTogglePlay = {},
                    onBack = {}
                )
            }
        }
        composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Gemini 忙碌中（503），稍後自動重試"))
        composeRule.onNodeWithText("把你的回答改得更好：Several colleagues are discussing a chart in a bright meeting room.").assertIsDisplayed()
        composeRule.onNodeWithText("Gemini 忙碌中（503），稍後自動重試").assertIsDisplayed()
        saveScreenshot("toeic-report-dark.png")
    }
}
