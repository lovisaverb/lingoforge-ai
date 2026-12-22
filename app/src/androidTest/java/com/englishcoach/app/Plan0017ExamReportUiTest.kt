package com.englishcoach.app

import android.graphics.Bitmap
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.englishcoach.app.core.model.DataCategory
import com.englishcoach.app.core.model.ExamReportStatus
import com.englishcoach.app.core.model.ExamSession
import com.englishcoach.app.core.model.ExamTaskKind
import com.englishcoach.app.core.model.ExamTurn
import com.englishcoach.app.core.model.ExamTurnFlowState
import com.englishcoach.app.core.model.FontScaleTier
import com.englishcoach.app.core.model.PendingJob
import com.englishcoach.app.core.model.PendingJobStatus
import com.englishcoach.app.core.model.ProviderId
import com.englishcoach.app.core.model.ThemeMode
import com.englishcoach.app.core.security.CredentialSlotState
import com.englishcoach.app.feature.exam.ExamConfigLoader
import com.englishcoach.app.feature.exam.ExamReportBuilder
import com.englishcoach.app.feature.exam.ToeicTurnEvalDetail
import com.englishcoach.app.ui.exam.ExamController
import com.englishcoach.app.ui.exam.ExamReportScreen
import com.englishcoach.app.ui.exam.ExamRoute
import com.englishcoach.app.ui.theme.EnglishCoachTheme
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream

@RunWith(AndroidJUnit4::class)
class Plan0017ExamReportUiTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private lateinit var container: AppContainer
    private var savedGeminiSlot: CredentialSlotState? = null
    private var savedActiveProvider: ProviderId? = null
    private var savedActiveModel: String? = null
    private var savedExamProvider: ProviderId? = null
    private var savedExamModel: String? = null
    private var savedConsentPairs: Set<String> = emptySet()

    @Before
    fun setUp() {
        composeRule.activityRule.scenario.onActivity { activity ->
            activity.enableEdgeToEdge()
            activity.window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as EnglishCoachApplication
        container = app.container
        runBlocking {
            val prefs = container.preferences.current()
            savedActiveProvider = prefs.activeLlmProvider
            savedActiveModel = prefs.activeLlmModel
            savedExamProvider = prefs.examAudioProvider
            savedExamModel = prefs.examAudioModel
            savedConsentPairs = prefs.authorizedPairs
            savedGeminiSlot = container.vault.getSlotState(ProviderId.GEMINI)
        }
    }

    @After
    fun tearDown() {
        runBlocking {
            val prevSlot = savedGeminiSlot
            if (prevSlot is CredentialSlotState.Valid) {
                container.vault.saveKey(ProviderId.GEMINI, prevSlot.apiKey)
            } else {
                container.vault.clearKey(ProviderId.GEMINI)
            }
            val ap = savedActiveProvider
            val am = savedActiveModel
            if (ap != null && am != null) {
                container.preferences.setActiveLlm(ap, am)
            }
            val ep = savedExamProvider
            val em = savedExamModel
            if (ep != null && em != null) {
                container.preferences.setExamAudioTranscription(ep, em)
            }
            ProviderId.entries.forEach { pid ->
                val wasAuthorized = "${pid.name}:${DataCategory.EXAM_AUDIO.name}" in savedConsentPairs
                container.preferences.setDataCategoryConsent(pid, DataCategory.EXAM_AUDIO, wasAuthorized)
            }
        }
    }

    private fun saveScreenshot(filename: String) {
        composeRule.waitForIdle()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val bitmap = instrumentation.uiAutomation.takeScreenshot() ?: return
        val outDir = File(instrumentation.targetContext.externalCacheDir, "0017").apply { mkdirs() }
        val outFile = File(outDir, filename)
        FileOutputStream(outFile).use { fos ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, fos)
        }
        bitmap.recycle()
    }

    @Test
    fun consentDialogCancel_doesNotStartExam_andSavesScreenshot() {
        runBlocking {
            container.vault.saveKey(ProviderId.GEMINI, "sk-aaaaaaaaaaaa1111")
            container.preferences.setActiveLlm(ProviderId.GEMINI, "gemini-2.5-flash")
            container.preferences.setExamAudioTranscription(ProviderId.GEMINI, "gemini-2.5-flash")
            container.preferences.setDataCategoryConsent(ProviderId.GEMINI, DataCategory.EXAM_AUDIO, false)
        }
        val controller = ExamController(container)
        controller.selectExamType(com.englishcoach.app.core.model.ExamType.TOEIC)
        composeRule.setContent {
            EnglishCoachTheme(themeMode = ThemeMode.LIGHT, fontScaleTier = FontScaleTier.STANDARD) {
                ExamRoute(controller = controller, onRequestMicPermission = {})
            }
        }
        composeRule.onNodeWithText("開始全真模擬考試").performClick()
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithText("考試錄音要送到雲端評分").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("考試錄音要送到雲端評分").assertIsDisplayed()
        saveScreenshot("consent-dialog.png")

        composeRule.onNodeWithText("取消").performClick()
        composeRule.waitForIdle()
        assertNull(controller.ui.value.activeSession)
        assertTrue(!controller.ui.value.isExamInProgress)
    }

    private fun buildSampleReport(): com.englishcoach.app.feature.exam.DualTrackExamReport {
        val cfg = ExamConfigLoader.loadFromAssets(container.context, com.englishcoach.app.core.model.ExamType.TOEIC)
        val sess = ExamSession("ui-toeic-0017", com.englishcoach.app.core.model.ExamType.TOEIC, "Target 140", cfg.configVersion, 1L, completed = true)
        val turns = listOf(
            ExamTurn("t0", sess.uuid, 0, ExamTaskKind.TOEIC_READ_ALOUD, "{}", ExamTurnFlowState.PRACTICE_COMPLETED, 1L, audioFilePresent = true, transcriptText = "Welcome to the expo.", werDiffRate = 0.08),
            ExamTurn("t2", sess.uuid, 2, ExamTaskKind.TOEIC_PICTURE_DESC, "{}", ExamTurnFlowState.EVALUATED, 1L, audioFilePresent = true, transcriptText = "People are meeting in an office.", evalJson = Json.encodeToString(ToeicTurnEvalDetail(2, "有描述主要場景但句型較少。", "可補充桌上的物品與互動細節。", listOf("meeting in an office"), "Several colleagues are discussing a chart in a modern meeting room."))),
            ExamTurn("t3", sess.uuid, 3, ExamTaskKind.TOEIC_PICTURE_DESC, "{}", ExamTurnFlowState.TRANSCRIPTION_FAILED, 1L, audioFilePresent = true, transcriptText = "There is a coffee shop.")
        )
        val jobs = mapOf(
            "t3" to PendingJob("transcribe:t3", "t3", sess.uuid, 1L, status = PendingJobStatus.RETRY_WAIT, lastError = "Gemini 忙碌中（503）")
        )
        return ExamReportBuilder.build(sess, cfg, turns, jobs)
    }

    @Test
    fun toeicReport_showsScoreRubricExpandAndRetryButton() {
        val report = buildSampleReport()
        composeRule.setContent {
            EnglishCoachTheme(themeMode = ThemeMode.LIGHT, fontScaleTier = FontScaleTier.STANDARD) {
                ExamReportScreen(
                    report = report,
                    playingAttemptId = null,
                    onTogglePlay = {},
                    onBack = {}
                )
            }
        }
        composeRule.onNodeWithText("Q3–Q11 得分：2 / 26").assertIsDisplayed()
        composeRule.onNodeWithText("已評分 1 題，滿 5 題才估計總分").assertIsDisplayed()
        composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(androidx.compose.ui.test.hasTestTag("rubric_toggle_2"))
        composeRule.onNodeWithTag("rubric_toggle_2").performClick()
        composeRule.waitForIdle()
        composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("2 分：跟圖片有關，但有些地方意思不清楚，用字或句型有限", substring = true))
        composeRule.onNodeWithText("2 分：跟圖片有關，但有些地方意思不清楚，用字或句型有限", substring = true).assertIsDisplayed()
        saveScreenshot("toeic-report.png")

        composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(androidx.compose.ui.test.hasTestTag("retry_turn_3"))
        composeRule.onNodeWithTag("retry_turn_3").assertIsDisplayed()
        composeRule.onNodeWithText("Gemini 忙碌中（503）").assertIsDisplayed()
    }

    @Test
    fun toeicReport_largeFont1_5Screenshot() {
        val report = buildSampleReport()
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 1.5f)) {
                EnglishCoachTheme(themeMode = ThemeMode.LIGHT, fontScaleTier = FontScaleTier.STANDARD) {
                    ExamReportScreen(
                        report = report,
                        playingAttemptId = null,
                        onTogglePlay = {},
                        onBack = {}
                    )
                }
            }
        }
        composeRule.onNodeWithText("Q3–Q11 得分：2 / 26").assertIsDisplayed()
        saveScreenshot("toeic-report-font1.5.png")
    }
}
