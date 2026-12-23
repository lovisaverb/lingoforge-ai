package com.englishcoach.app.ui.exam

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.englishcoach.app.core.llm.displayLabel
import com.englishcoach.app.core.model.*
import com.englishcoach.app.feature.exam.*
import com.englishcoach.app.ui.components.LabeledExposedDropdown
import com.englishcoach.app.ui.components.ScheduleAgendaCard
import com.englishcoach.app.ui.components.ToeicVectorSceneIllustration
import com.englishcoach.app.ui.theme.*
import kotlinx.serialization.json.Json
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

private fun formatExamDateTime(epochMs: Long): String {
    val sdf = SimpleDateFormat("yyyy/MM/dd HH:mm", Locale.TAIWAN)
    return sdf.format(Date(epochMs))
}

@Composable
fun ExamRoute(
    controller: ExamController,
    onRequestMicPermission: () -> Unit,
    modifier: Modifier = Modifier
) {
    val state by controller.ui.collectAsState()

    if (state.showExitConfirm) {
        AlertDialog(
            onDismissRequest = { controller.requestExitConfirm(false) },
            title = { Text("確定要提早結束模擬考嗎？") },
            text = { Text("已完成的錄音題目會保留並送入成績單；尚未作答的題目將標記為未作答。") },
            confirmButton = {
                Button(onClick = { controller.confirmAbortExam() }) { Text("結束並結算成績單") }
            },
            dismissButton = {
                TextButton(onClick = { controller.requestExitConfirm(false) }) { Text("繼續考試") }
            }
        )
    }

    val pendingConsent = state.pendingExamConsent
    if (pendingConsent != null) {
        AlertDialog(
            onDismissRequest = { controller.cancelExamConsent() },
            title = { Text("考試錄音要送到雲端評分") },
            text = {
                Text("你的錄音會送到 ${pendingConsent.transcriptionProvider.displayLabel()} 轉成文字，逐字稿再送到 ${pendingConsent.evalProvider.displayLabel()} 評分。同意後不會再問，可以在設定頁關掉。")
            },
            confirmButton = {
                Button(onClick = { controller.confirmExamConsent() }) {
                    Text(
                        if (pendingConsent.purpose == ExamConsentPurpose.START_EXAM) "同意並開始" else "同意並評分"
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { controller.cancelExamConsent() }) { Text("取消") }
            }
        )
    }

    BackHandler(enabled = state.isExamInProgress) {
        controller.requestExitConfirm(true)
    }

    when {
        state.activeReport != null -> {
            ExamReportScreen(
                report = state.activeReport!!,
                statusBanner = state.statusBanner,
                playingAttemptId = state.playingAttemptId,
                playingReferenceIndex = state.playingReferenceIndex,
                onTogglePlay = { controller.toggleSelfAudioReplay(it) },
                onPlayReference = { idx, text -> controller.playReferenceAnswer(idx, text) },
                onOpenPractice = { controller.openPractice(it) },
                onRetryTurn = { controller.retryTurnScoring(it) },
                onRetryAll = { controller.retryAllFailedScoring() },
                onClearBanner = { controller.clearBanner() },
                onBack = { controller.closeReport() },
                modifier = modifier
            )
            val practice = state.activePractice
            if (practice != null) {
                ToeicPracticeBottomSheet(
                    state = practice,
                    isPlayingReference = state.playingReferenceIndex == practice.item.index,
                    isPlayingSelf = state.playingAttemptId != null && state.playingAttemptId == practice.recordingAttemptId,
                    onToggleReferenceExpanded = { controller.togglePracticeReferenceExpanded() },
                    onPlayReference = { text -> controller.playReferenceAnswer(practice.item.index, text) },
                    onStartRecord = {
                        onRequestMicPermission()
                        controller.startPracticeRecording()
                    },
                    onStopRecord = { controller.stopPracticeRecording() },
                    onRetryScoring = { controller.retryPracticeScoring() },
                    onToggleSelfPlay = { controller.togglePracticeSelfAudioReplay() },
                    onNextItem = { controller.practiceNextItem() },
                    onDismiss = { controller.closePractice() }
                )
            }
        }
        state.isExamInProgress -> LiveExamRoomScreen(
            state = state,
            onSkipRead = { controller.skipSharedReading() },
            onStopEarly = { controller.stopCurrentRecordingManually() },
            onRetryInterrupted = { controller.retryInterruptedTurn() },
            onSkipInterrupted = { controller.skipInterruptedTurn() },
            onUpdateNotes = { controller.updatePart2Notes(it) },
            onToggleCueCollapsed = { controller.togglePart2CueCollapsed() },
            onRequestExit = { controller.requestExitConfirm(true) },
            modifier = modifier
        )
        else -> ExamHubScreen(
            state = state,
            onSelectType = { controller.selectExamType(it) },
            onSelectLevel = { controller.selectTargetLevel(it) },
            onStart = {
                onRequestMicPermission()
                controller.startNewExam()
            },
            onOpenReport = { controller.openSessionReport(it) },
            onDeleteSession = { controller.deleteSession(it.uuid) },
            onClearBanner = { controller.clearBanner() },
            modifier = modifier
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ExamHubScreen(
    state: ExamUiState,
    onSelectType: (ExamType) -> Unit,
    onSelectLevel: (String) -> Unit,
    onStart: () -> Unit,
    onOpenReport: (ExamSession) -> Unit,
    onDeleteSession: (ExamSession) -> Unit,
    onClearBanner: () -> Unit,
    modifier: Modifier = Modifier
) {
    Scaffold(
        modifier = modifier,
        contentWindowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
        topBar = { TopAppBar(title = { Text("三大檢定全真模擬考場", fontWeight = FontWeight.Bold) }) }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            contentPadding = PaddingValues(bottom = 24.dp)
        ) {
            if (!state.statusBanner.isNullOrBlank()) {
                item {
                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
                        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(state.statusBanner, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                            TextButton(onClick = onClearBanner) { Text("關閉") }
                        }
                    }
                }
            }
            item {
                ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        LabeledExposedDropdown(
                            label = "選擇檢定制度",
                            selectedText = when (state.selectedExamType) {
                                ExamType.TOEFL_2026 -> "TOEFL 2026"
                                ExamType.IELTS -> "IELTS"
                                ExamType.TOEIC -> "TOEIC"
                            },
                            options = ExamType.entries,
                            optionLabel = { t ->
                                when (t) {
                                    ExamType.TOEFL_2026 -> "TOEFL 2026"
                                    ExamType.IELTS -> "IELTS"
                                    ExamType.TOEIC -> "TOEIC"
                                }
                            },
                            onSelect = onSelectType,
                            fieldTestTag = "exam_type_dropdown"
                        )
                        Text(
                            when (state.selectedExamType) {
                                ExamType.TOEFL_2026 -> "2026/01 新制（11 題 / 約 8 分鐘 · 全程 0 秒準備）：7 題 Listen & Repeat + 4 題 Take an Interview"
                                ExamType.IELTS -> "IELTS 三階段（11–14 分鐘）：Part 1 日常快問 + Part 2 (60s 準備/120s 獨白) + Part 3 深度討論"
                                ExamType.TOEIC -> "TOEIC 11 題計時制（含 Q1-2 朗讀、Q3-4 向量圖庫、Q8-10 共用圖表 45s+3s 準備及 Q10 播兩次）"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text("設定練習目標等級（僅供難度與對照，不影響評分標準）：", style = MaterialTheme.typography.labelMedium)
                        LabeledExposedDropdown(
                            label = "設定練習目標等級",
                            selectedText = state.selectedTargetLevel.ifBlank { "請選擇等級" },
                            options = state.availableTargetLevels,
                            optionLabel = { it },
                            onSelect = onSelectLevel,
                            enabled = state.availableTargetLevels.isNotEmpty(),
                            fieldTestTag = "exam_level_dropdown"
                        )
                        Button(onClick = onStart, modifier = Modifier.fillMaxWidth()) {
                            Text("開始全真模擬考試")
                        }
                    }
                }
            }

            if (state.pastSessions.isNotEmpty()) {
                item {
                    Text("歷史模擬考卷", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                }
                items(state.pastSessions, key = { it.uuid }) { sess ->
                    OutlinedCard(onClick = { onOpenReport(sess) }, modifier = Modifier.fillMaxWidth()) {
                        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("${sess.examType.displayNameZh} (${sess.targetLevelLabel})", fontWeight = FontWeight.Bold)
                                Text(
                                    formatExamDateTime(sess.createdAtEpochMs) +
                                        if (sess.simulationModified) " · 含重錄或中斷調整" else " · 標準完成紀錄",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                val toeicSummary = state.pastSessionSummaries[sess.uuid]
                                if (!toeicSummary.isNullOrBlank()) {
                                    Text(
                                        toeicSummary,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                }
                            }
                            IconButton(onClick = { onDeleteSession(sess) }) {
                                Icon(Icons.Default.Delete, contentDescription = "刪除")
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LiveExamRoomScreen(
    state: ExamUiState,
    onSkipRead: () -> Unit,
    onStopEarly: () -> Unit,
    onRetryInterrupted: () -> Unit,
    onSkipInterrupted: () -> Unit,
    onUpdateNotes: (String) -> Unit,
    onToggleCueCollapsed: () -> Unit,
    onRequestExit: () -> Unit,
    modifier: Modifier = Modifier
) {
    val cfg = state.activeConfig ?: return
    val itemIndex = when (val s = state.flowState) {
        is ExamFlowState.PresentingStimulus -> s.itemIndex
        is ExamFlowState.PlayingPromptAudio -> s.itemIndex
        is ExamFlowState.Preparing -> s.itemIndex
        is ExamFlowState.Recording -> s.itemIndex
        is ExamFlowState.FinalizingAudio -> s.itemIndex
        is ExamFlowState.Interrupted -> s.itemIndex
        is ExamFlowState.NextItem -> s.nextIndex
        else -> 0
    }
    val item = cfg.items.getOrNull(itemIndex) ?: return
    val scheduleJson = remember { Json { ignoreUnknownKeys = true } }
    val scheduleData = remember(item.sharedScheduleJson) {
        item.sharedScheduleJson?.let { runCatching { scheduleJson.decodeFromString<ScheduleCardData>(it) }.getOrNull() }
    }

    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onRequestExit) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "結束")
                    }
                },
                title = { Text("${item.titleZh} (${itemIndex + 1}/${cfg.items.size})") }
            )
        }
    ) { padding ->
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp)
                .imePadding()
        ) {
            val isWide = maxWidth >= 600.dp
            Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                // Status & Countdown Card
                ElevatedCard(
                    colors = CardDefaults.cardColors(
                        containerColor = if (state.flowState is ExamFlowState.Recording) EvalRedBg else MaterialTheme.colorScheme.primaryContainer
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                        val phaseText = when (val fs = state.flowState) {
                            is ExamFlowState.PresentingStimulus -> "📖 閱讀圖表時間（剩餘 ${state.remainingSeconds} 秒）"
                            is ExamFlowState.PlayingPromptAudio -> "🔊 播放題音中（第 ${fs.playIndex} / ${fs.totalPlays} 次）"
                            is ExamFlowState.Preparing -> "⏳ 準備作答中（剩餘 ${state.remainingSeconds} 秒）"
                            is ExamFlowState.Recording -> if (fs.started) "🔴 錄音作答中（剩餘 ${state.remainingSeconds} 秒）" else "準備麥克風..."
                            is ExamFlowState.FinalizingAudio -> "💾 正在封存音檔並寫入待轉錄佇列..."
                            is ExamFlowState.Interrupted -> "⚠ 錄音中斷：${fs.reason}"
                            else -> "準備中..."
                        }
                        Text(phaseText, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                    }
                }

                if (isWide) {
                    Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            StimulusContent(item, scheduleData, state.part2CueCollapsed, onToggleCueCollapsed)
                        }
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            ExamActionPane(item, state, onUpdateNotes, onSkipRead, onStopEarly, onRetryInterrupted, onSkipInterrupted)
                        }
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        item { StimulusContent(item, scheduleData, state.part2CueCollapsed, onToggleCueCollapsed) }
                        item { ExamActionPane(item, state, onUpdateNotes, onSkipRead, onStopEarly, onRetryInterrupted, onSkipInterrupted) }
                    }
                }
            }
        }
    }
}

@Composable
private fun StimulusContent(
    item: ExamConfigItem,
    scheduleData: ScheduleCardData?,
    cueCollapsed: Boolean,
    onToggleCueCollapsed: () -> Unit
) {
    if (item.vectorSceneId != null) {
        ToeicVectorSceneIllustration(item.vectorSceneId)
    }
    if (scheduleData != null) {
        ScheduleAgendaCard(scheduleData)
    }
    if (item.taskKind != ExamTaskKind.TOEFL_LISTEN_REPEAT) {
        ElevatedCard(modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(item.stimulusHeader, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary, modifier = Modifier.weight(1f))
                    if (item.cueCardBullets.isNotEmpty()) {
                        TextButton(onClick = onToggleCueCollapsed) { Text(if (cueCollapsed) "展開題卡" else "收合題卡") }
                    }
                }
                if (!cueCollapsed) {
                    Text(item.promptText, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                    item.cueCardBullets.forEach { bullet ->
                        Text("• $bullet", style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }
    } else {
        ElevatedCard(modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(14.dp)) {
                Text(item.stimulusHeader, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Text("請仔細聆聽一次並於麥克風開啟後完整複誦原句（畫面不顯示題句文字）。", style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

@Composable
private fun ExamActionPane(
    item: ExamConfigItem,
    state: ExamUiState,
    onUpdateNotes: (String) -> Unit,
    onSkipRead: () -> Unit,
    onStopEarly: () -> Unit,
    onRetryInterrupted: () -> Unit,
    onSkipInterrupted: () -> Unit
) {
    if (item.taskKind == ExamTaskKind.IELTS_PART2_LONG_TURN) {
        OutlinedTextField(
            value = state.part2Notes,
            onValueChange = onUpdateNotes,
            label = { Text("Part 2 準備筆記欄（鍵盤不遮擋題卡）") },
            minLines = 3,
            maxLines = 5,
            modifier = Modifier.fillMaxWidth()
        )
    }

    when (state.flowState) {
        is ExamFlowState.PresentingStimulus -> {
            Button(onClick = onSkipRead, modifier = Modifier.fillMaxWidth()) {
                Text("已閱讀完畢，進入下一題播放")
            }
        }
        is ExamFlowState.Recording -> {
            Button(
                onClick = onStopEarly,
                colors = ButtonDefaults.buttonColors(containerColor = EvalRed),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("⏹ 我講完了（提早封存音檔並前往下一題）")
            }
        }
        is ExamFlowState.Interrupted -> {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                Button(onClick = onRetryInterrupted, modifier = Modifier.weight(1f)) { Text("重錄本題") }
                OutlinedButton(onClick = onSkipInterrupted, modifier = Modifier.weight(1f)) { Text("跳過本題") }
            }
        }
        else -> Unit
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExamReportScreen(
    report: DualTrackExamReport,
    statusBanner: String? = null,
    playingAttemptId: String?,
    playingReferenceIndex: Int? = null,
    onTogglePlay: (ExamTurnReportRow) -> Unit,
    onPlayReference: (Int, String) -> Unit = { _, _ -> },
    onOpenPractice: (ExamTurnReportRow) -> Unit = {},
    onRetryTurn: (String) -> Unit = {},
    onRetryAll: () -> Unit = {},
    onClearBanner: () -> Unit = {},
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val retryableCount = report.turnRows.count { it.canRetry && !it.blankTranscriptWithAudio }
    val reportTitle = when (report.examType) {
        ExamType.TOEIC -> "TOEIC 模擬考成績單"
        ExamType.TOEFL_2026 -> "TOEFL 模擬考成績單"
        ExamType.IELTS -> "IELTS 模擬考成績單"
    }
    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回") }
                },
                title = { Text(reportTitle) }
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            contentPadding = PaddingValues(bottom = 24.dp)
        ) {
            if (!statusBanner.isNullOrBlank()) {
                item {
                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
                        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(statusBanner, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                            TextButton(onClick = onClearBanner) { Text("關閉") }
                        }
                    }
                }
            }

            if (report.toeicSummary != null) {
                val s = report.toeicSummary
                item {
                    ElevatedCard(modifier = Modifier.fillMaxWidth().testTag("toeic_summary_card")) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                "${s.headingLabel}：${s.earnedScore} / ${s.maxScore}",
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold
                            )
                            s.subtotals.forEach { sub ->
                                Text(sub, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Text("完成作答題數：${report.answeredItemsCount} / ${report.totalItems} 題")
                            Text("練習設定目標：${report.targetLevelLabel}", style = MaterialTheme.typography.bodySmall)
                            if (report.pendingItemCount > 0) {
                                Text(
                                    "評分中… 已完成 ${report.completedItemCount} / ${report.totalItems}",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                            if (s.pendingCount > 0) {
                                Text("還有 ${s.pendingCount} 題評分中", style = MaterialTheme.typography.bodySmall)
                            }
                            if (s.legacyCount > 0) {
                                Text("${s.legacyCount} 題待重新評分（舊標準）", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            if (s.failedCount > 0) {
                                Text("${s.failedCount} 題評分失敗", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                            }
                            if (s.estimatedInterval != null) {
                                HorizontalDivider()
                                Surface(color = EvalAmberBg, shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth()) {
                                    Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Text(s.estimatedInterval, fontWeight = FontWeight.Bold, color = EvalAmber)
                                        Text(report.intervalCaveatZh, style = MaterialTheme.typography.bodySmall, color = EvalAmber)
                                    }
                                }
                            } else if (s.minThresholdHintZh != null) {
                                Text(
                                    s.minThresholdHintZh,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            if (report.simulationModified) {
                                Text("⚠ 本場含重錄或裝置中斷調整，模擬條件與標準考試略有差異", style = MaterialTheme.typography.bodySmall, color = EvalAmber)
                            }
                            if (retryableCount >= 2) {
                                Button(
                                    onClick = onRetryAll,
                                    modifier = Modifier.fillMaxWidth().testTag("retry_all_scoring_button")
                                ) {
                                    Text("全部重新評分")
                                }
                            }
                        }
                    }
                }
            } else if (report.ieltsSummary != null) {
                val s = report.ieltsSummary
                item {
                    ElevatedCard(modifier = Modifier.fillMaxWidth().testTag("ielts_summary_card")) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                if (s.estimatedBandInterval != null) {
                                    "整場估計：${s.estimatedBandInterval}"
                                } else {
                                    "已評分 ${s.scoredCount} / ${s.totalItems} 題"
                                },
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold
                            )
                            if (s.scoredCount > 0) {
                                Text(
                                    "連貫 ${IeltsRubric.formatBand(s.coherenceAvg)} · 字彙 ${IeltsRubric.formatBand(s.lexicalAvg)} · 文法 ${IeltsRubric.formatBand(s.grammarAvg)}",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Text("完成作答題數：${report.answeredItemsCount} / ${report.totalItems} 題")
                            Text("練習設定目標：${report.targetLevelLabel}", style = MaterialTheme.typography.bodySmall)
                            if (s.unansweredCount > 0 && s.estimatedBandInterval != null) {
                                Text("${s.unansweredCount} 題未作答，沒有算進估計", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            if (report.pendingItemCount > 0) {
                                Text("評分中… 已完成 ${report.completedItemCount} / ${report.totalItems}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                            }
                            if (s.legacyCount > 0) {
                                Text("${s.legacyCount} 題待重新評分（舊標準）", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            if (s.failedCount > 0) {
                                Text("${s.failedCount} 題評分失敗", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                            }
                            if (s.estimatedBandInterval != null) {
                                HorizontalDivider()
                                Surface(color = EvalAmberBg, shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth()) {
                                    Text(report.intervalCaveatZh, style = MaterialTheme.typography.bodySmall, color = EvalAmber, modifier = Modifier.padding(10.dp))
                                }
                            } else if (s.missingRequirementZh != null) {
                                Text(s.missingRequirementZh, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            if (report.simulationModified) {
                                Text("⚠ 本場含重錄或裝置中斷調整，模擬條件與標準考試略有差異", style = MaterialTheme.typography.bodySmall, color = EvalAmber)
                            }
                            if (retryableCount >= 2) {
                                Button(onClick = onRetryAll, modifier = Modifier.fillMaxWidth().testTag("retry_all_scoring_button")) {
                                    Text("全部重新評分")
                                }
                            }
                        }
                    }
                }
            }

            items(report.turnRows, key = { it.attemptId }) { row ->
                var rubricExpanded by remember(row.attemptId) { mutableStateOf(false) }
                OutlinedCard(modifier = Modifier.fillMaxWidth().testTag("exam_report_row_${row.itemIndex}")) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                "Q${row.itemIndex + 1} ${ToeicRubric.taskTypeNameZh(row.taskKind)}",
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.weight(1f)
                            )
                            AssistChip(
                                onClick = {},
                                label = {
                                    Text(
                                        when {
                                            row.isLegacyFormat -> "待重新評分"
                                            row.blankTranscriptWithAudio && report.examType != ExamType.TOEIC -> "沒有聽到內容"
                                            else -> ToeicRubric.reportStatusLabelZh(row.reportStatus)
                                        }
                                    )
                                }
                            )
                        }

                        if (row.ieltsEval != null) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Text(
                                    IeltsRubric.formatBand(row.ieltsEval.overallBand),
                                    style = MaterialTheme.typography.headlineSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.primary
                                )
                                if (row.practiceAttemptCount > 0 && row.practiceBestBand != null) {
                                    Text(
                                        "練習最佳 ${IeltsRubric.formatBand(row.practiceBestBand)}（${row.practiceAttemptCount} 次）",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.secondary
                                    )
                                }
                            }
                            Text(
                                "連貫 ${row.ieltsEval.coherence} · 字彙 ${row.ieltsEval.lexical} · 文法 ${row.ieltsEval.grammar}",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else if (row.toeicEval != null) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Text(
                                    "${row.toeicEval.score} / ${ToeicRubric.maxScoreFor(row.taskKind)}",
                                    style = MaterialTheme.typography.headlineSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.primary
                                )
                                if (row.practiceAttemptCount > 0 && row.practiceBestScore != null) {
                                    Text(
                                        "練習最佳 ${row.practiceBestScore} / ${ToeicRubric.maxScoreFor(row.taskKind)}（${row.practiceAttemptCount} 次）",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.secondary
                                    )
                                }
                            }
                            if (row.taskKind == ExamTaskKind.TOEFL_LISTEN_REPEAT) {
                                Text(
                                    when {
                                        row.werUnassessable -> "唸對約：無法判定（轉錄為空或雜訊）"
                                        row.werDiffRate != null -> "唸對約 ${((1.0 - row.werDiffRate).coerceAtLeast(0.0) * 100.0).roundToInt()}%"
                                        else -> ""
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        } else if (row.taskKind == ExamTaskKind.TOEIC_READ_ALOUD && row.reportStatus == ExamReportStatus.VALID_RESPONSE) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                when {
                                    row.werUnassessable -> Text(
                                        "朗讀無法判定（轉錄為空或雜訊）",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                    row.werDiffRate != null -> {
                                        val pct = ((1.0 - row.werDiffRate).coerceAtLeast(0.0) * 100.0).roundToInt()
                                        Text(
                                            "唸對約 $pct%（不計分）",
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.SemiBold,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                }
                                if (row.practiceAttemptCount > 0 && row.practiceBestMatchRate != null) {
                                    val bestPct = (row.practiceBestMatchRate * 100.0).roundToInt()
                                    Text(
                                        "練習最佳 $bestPct%（${row.practiceAttemptCount} 次）",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.secondary
                                    )
                                }
                            }
                        } else if (report.examType == ExamType.IELTS && row.practiceAttemptCount > 0 && row.practiceBestBand != null) {
                            Text(
                                "練習最佳 ${IeltsRubric.formatBand(row.practiceBestBand)}（${row.practiceAttemptCount} 次）",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.secondary
                            )
                        } else if ((report.examType == ExamType.TOEIC || report.examType == ExamType.TOEFL_2026) && row.practiceAttemptCount > 0) {
                            val label = if (row.practiceBestScore != null) {
                                "練習最佳 ${row.practiceBestScore} / ${ToeicRubric.maxScoreFor(row.taskKind)}（${row.practiceAttemptCount} 次）"
                            } else if (row.practiceBestMatchRate != null) {
                                "練習最佳 ${(row.practiceBestMatchRate * 100.0).roundToInt()}%（${row.practiceAttemptCount} 次）"
                            } else {
                                "已練習 ${row.practiceAttemptCount} 次"
                            }
                            Text(
                                label,
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.secondary
                            )
                        } else if (row.taskKind == ExamTaskKind.TOEFL_LISTEN_REPEAT && (row.werDiffRate != null || row.werUnassessable)) {
                            Text(
                                if (row.werUnassessable) "唸對約：無法判定（轉錄為空或雜訊）"
                                else "唸對約 ${((1.0 - (row.werDiffRate ?: 0.0)).coerceAtLeast(0.0) * 100.0).roundToInt()}%",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }

                        if (row.promptText.isNotBlank()) {
                            Text("題目：${row.promptText}", style = MaterialTheme.typography.bodySmall)
                        }
                        if (!row.transcriptText.isNullOrBlank()) {
                            Text("逐字稿：${row.transcriptText}", style = MaterialTheme.typography.bodySmall)
                        }

                        if (row.ieltsEval != null) {
                            Text("為什麼是這個級分：${row.ieltsEval.reasonZh}", style = MaterialTheme.typography.bodySmall)
                            Text("怎麼再進一級：${row.ieltsEval.nextLevelZh}", style = MaterialTheme.typography.bodySmall)
                            if (row.ieltsEval.improvedSample.isNotBlank()) {
                                Text(
                                    "把你的回答改得更好：${row.ieltsEval.improvedSample}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = adaptiveEvalGreen()
                                )
                            }
                        } else if (row.toeicEval != null) {
                            Text("為什麼是這個分數：${row.toeicEval.reasonZh}", style = MaterialTheme.typography.bodySmall)
                            Text("怎麼拿更高分：${row.toeicEval.nextLevelZh}", style = MaterialTheme.typography.bodySmall)
                            if (row.toeicEval.improvedSample.isNotBlank()) {
                                Text(
                                    "把你的回答改得更好：${row.toeicEval.improvedSample}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = adaptiveEvalGreen()
                                )
                            }
                        }

                        if (row.isLegacyFormat) {
                            Text(
                                "這題是用舊標準評的，按重新評分就會有分數",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else if (row.isAutoRetrying) {
                            Text(
                                "${row.lastError ?: "評分暫時失敗"}，稍後自動重試",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else if (row.reportStatus == ExamReportStatus.TRANSCRIPTION_FAILED) {
                            if (row.missingAudioAndTranscript) {
                                Text("錄音已不在，無法評分", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                            } else {
                                Text(
                                    row.lastError ?: "評分失敗，請再試一次",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error
                                )
                            }
                        }
                        if (row.blankTranscriptWithAudio) {
                            Text(
                                "沒有聽到英文內容。如果你有說話，請回聽錄音，再按重新評分。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        if (row.canRetry) {
                            OutlinedButton(
                                onClick = { onRetryTurn(row.attemptId) },
                                modifier = Modifier.testTag("retry_turn_${row.itemIndex}")
                            ) {
                                Text("重新評分")
                            }
                        }

                        if (row.audioFilePresent) {
                            TextButton(onClick = { onTogglePlay(row) }, contentPadding = PaddingValues(0.dp)) {
                                Icon(Icons.Default.PlayArrow, contentDescription = null)
                                Text(if (playingAttemptId == row.attemptId) "停止回聽" else "回聽我的錄音 (${row.recordedDurationMs / 1000}s)")
                            }
                        } else if (!row.missingAudioAndTranscript) {
                            Text("無本地錄音", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }

                        val rubricLevels = ToeicRubric.levelsFor(row.taskKind)
                        run {
                            var refExpanded by remember(row.attemptId) { mutableStateOf(false) }
                            var showAllIeltsBands by remember(row.attemptId) { mutableStateOf(false) }
                            val sampleText = row.sampleAnswer
                            if (!sampleText.isNullOrBlank()) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    TextButton(
                                        onClick = { refExpanded = !refExpanded },
                                        contentPadding = PaddingValues(0.dp),
                                        modifier = Modifier.testTag("ref_toggle_${row.itemIndex}")
                                    ) {
                                        Text(if (refExpanded) "收合參考答案" else "參考答案")
                                    }
                                    TextButton(
                                        onClick = { onPlayReference(row.itemIndex, sampleText) },
                                        contentPadding = PaddingValues(0.dp)
                                    ) {
                                        Icon(Icons.Default.PlayArrow, contentDescription = null)
                                        Text(if (playingReferenceIndex == row.itemIndex) "停止" else "聽發音")
                                    }
                                }
                                if (refExpanded) {
                                    Surface(
                                        color = MaterialTheme.colorScheme.surfaceVariant,
                                        shape = MaterialTheme.shapes.small,
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Text(
                                            sampleText,
                                            style = MaterialTheme.typography.bodySmall,
                                            modifier = Modifier.padding(10.dp)
                                        )
                                    }
                                }
                            }
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                if (rubricLevels.isNotEmpty() || report.examType == ExamType.IELTS) {
                                    TextButton(
                                        onClick = { rubricExpanded = !rubricExpanded },
                                        contentPadding = PaddingValues(0.dp),
                                        modifier = Modifier.testTag("rubric_toggle_${row.itemIndex}")
                                    ) {
                                        Text(if (rubricExpanded) "收合評分標準" else "評分標準")
                                    }
                                }
                                OutlinedButton(
                                    onClick = { onOpenPractice(row) },
                                    modifier = Modifier.testTag("practice_button_${row.itemIndex}")
                                ) {
                                    Text("再說一次")
                                }
                            }
                            if (rubricExpanded && report.examType == ExamType.IELTS) {
                                IeltsRubricSummaryView(
                                    eval = row.ieltsEval,
                                    showAll = showAllIeltsBands,
                                    onToggleShowAll = { showAllIeltsBands = !showAllIeltsBands }
                                )
                            } else if (rubricExpanded && rubricLevels.isNotEmpty()) {
                                Column(
                                    modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    rubricLevels.forEach { lvl ->
                                        val isCurrent = row.toeicEval?.score == lvl.score
                                        Surface(
                                            color = if (isCurrent) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                                            shape = MaterialTheme.shapes.small,
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            Text(
                                                "${if (isCurrent) "▶ " else ""}${lvl.score} 分：${lvl.zh}",
                                                style = MaterialTheme.typography.bodySmall,
                                                fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Normal,
                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ToeicPracticeBottomSheet(
    state: ToeicPracticeState,
    isPlayingReference: Boolean,
    isPlayingSelf: Boolean,
    onToggleReferenceExpanded: () -> Unit,
    onPlayReference: (String) -> Unit,
    onStartRecord: () -> Unit,
    onStopRecord: () -> Unit,
    onRetryScoring: () -> Unit,
    onToggleSelfPlay: () -> Unit,
    onNextItem: () -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scheduleJson = remember { Json { ignoreUnknownKeys = true } }
    val scheduleData = remember(state.item.sharedScheduleJson) {
        state.item.sharedScheduleJson?.let { runCatching { scheduleJson.decodeFromString<ScheduleCardData>(it) }.getOrNull() }
    }
    val sampleText = when (state.item.taskKind) {
        ExamTaskKind.TOEIC_READ_ALOUD -> state.item.promptText
        ExamTaskKind.TOEFL_LISTEN_REPEAT -> state.item.referenceText ?: state.item.promptText
        else -> state.item.sampleAnswer.orEmpty()
    }
    var rubricExpanded by remember(state.item.index) { mutableStateOf(false) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        modifier = Modifier.testTag("practice_bottom_sheet")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                "Q${state.item.index + 1} ${ToeicRubric.taskTypeNameZh(state.item.taskKind)} · 練習",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            Text(
                if (state.item.taskKind == ExamTaskKind.TOEFL_LISTEN_REPEAT) {
                    "先聽一遍，再憑記憶說出來。"
                } else {
                    "先照著說熟，再收起答案用自己的話說。"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            StimulusContent(
                item = state.item,
                scheduleData = scheduleData,
                cueCollapsed = false,
                onToggleCueCollapsed = {}
            )

            if (sampleText.isNotBlank()) {
                ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text("參考答案", fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                            TextButton(
                                onClick = { onPlayReference(sampleText) },
                                contentPadding = PaddingValues(horizontal = 6.dp)
                            ) {
                                Icon(Icons.Default.PlayArrow, contentDescription = null)
                                Text(if (isPlayingReference) "停止" else "聽發音")
                            }
                            TextButton(
                                onClick = onToggleReferenceExpanded,
                                contentPadding = PaddingValues(horizontal = 6.dp)
                            ) {
                                Text(if (state.referenceExpanded) "收起" else "展開")
                            }
                        }
                        if (state.referenceExpanded) {
                            Text(sampleText, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }

            when (state.phase) {
                PracticePhase.IDLE -> {
                    Button(
                        onClick = onStartRecord,
                        modifier = Modifier.fillMaxWidth().testTag("practice_record_button")
                    ) {
                        Text("開始錄音（${state.item.speakSeconds} 秒）")
                    }
                }
                PracticePhase.RECORDING -> {
                    Button(
                        onClick = onStopRecord,
                        colors = ButtonDefaults.buttonColors(containerColor = EvalRed),
                        modifier = Modifier.fillMaxWidth().testTag("practice_stop_button")
                    ) {
                        Text("⏹ 停止錄音（剩餘 ${state.remainingSeconds} 秒）")
                    }
                }
                PracticePhase.TRANSCRIBING -> {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                        Text("轉成文字中…", style = MaterialTheme.typography.bodyMedium)
                    }
                }
                PracticePhase.EVALUATING -> {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                        Text("評分中…", style = MaterialTheme.typography.bodyMedium)
                    }
                }
                PracticePhase.INTERRUPTED -> {
                    Text(
                        state.errorMessage ?: "錄音中斷，請再說一次",
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Button(onClick = onStartRecord, modifier = Modifier.fillMaxWidth()) {
                        Text("再說一次")
                    }
                }
                PracticePhase.ERROR -> {
                    Text(
                        state.errorMessage ?: "評分失敗，請再試一次",
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        Button(onClick = onRetryScoring, modifier = Modifier.weight(1f)) {
                            Text("再試一次")
                        }
                        OutlinedButton(onClick = onStartRecord, modifier = Modifier.weight(1f)) {
                            Text("重錄")
                        }
                    }
                }
                PracticePhase.DONE -> {
                    val isIeltsItem = state.resultIeltsEval != null
                    val comparisonText = when {
                        isIeltsItem -> {
                            val newBand = IeltsRubric.formatBand(state.resultIeltsEval!!.overallBand)
                            val origBand = state.originalIeltsEval?.let { IeltsRubric.formatBand(it.overallBand) }
                            when {
                                origBand != null -> "原本 $origBand → 這次 $newBand"
                                state.originalStatus == ExamReportStatus.UNANSWERED -> "原本：未作答 → 這次 $newBand"
                                else -> "原本：未評分 → 這次 $newBand"
                            }
                        }
                        state.item.taskKind == ExamTaskKind.TOEIC_READ_ALOUD -> {
                            val origStr = state.originalMatchRate?.let { "${(it * 100.0).roundToInt()}%" }
                                ?: if (state.originalStatus == ExamReportStatus.UNANSWERED) "未作答" else "未評分"
                            val newStr = state.resultMatchRate?.let { "${(it * 100.0).roundToInt()}%" } ?: "無法判定"
                            if (state.originalMatchRate != null) "原本 $origStr → 這次 $newStr" else "原本：$origStr · 這次：$newStr"
                        }
                        else -> {
                            val origStr = state.originalScore?.let { "$it / ${state.originalMaxScore}" }
                            val newStr = "${state.resultScore ?: 0} / ${state.originalMaxScore}"
                            if (origStr != null) {
                                "原本 $origStr → 這次 $newStr"
                            } else if (state.originalStatus == ExamReportStatus.UNANSWERED) {
                                "原本：未作答 → 這次 $newStr"
                            } else {
                                "原本：未評分 → 這次 $newStr"
                            }
                        }
                    }
                    ElevatedCard(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
                        modifier = Modifier.fillMaxWidth().testTag("practice_result_card")
                    ) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(comparisonText, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                            if (isIeltsItem) {
                                val resEv = state.resultIeltsEval!!
                                val origEv = state.originalIeltsEval
                                val deltaLine = if (origEv != null) {
                                    "連貫 ${origEv.coherence} → ${resEv.coherence} · 字彙 ${origEv.lexical} → ${resEv.lexical} · 文法 ${origEv.grammar} → ${resEv.grammar}"
                                } else {
                                    "連貫 ${resEv.coherence} · 字彙 ${resEv.lexical} · 文法 ${resEv.grammar}"
                                }
                                Text(deltaLine, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                            }
                            if (!state.transcript.isNullOrBlank()) {
                                Text("逐字稿：${state.transcript}", style = MaterialTheme.typography.bodySmall)
                            }
                            if (isIeltsItem) {
                                val resEv = state.resultIeltsEval!!
                                Text("為什麼是這個級分：${resEv.reasonZh}", style = MaterialTheme.typography.bodySmall)
                                Text("怎麼再進一級：${resEv.nextLevelZh}", style = MaterialTheme.typography.bodySmall)
                                if (resEv.improvedSample.isNotBlank()) {
                                    Text(
                                        "把你的回答改得更好：${resEv.improvedSample}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = adaptiveEvalGreen()
                                    )
                                }
                            } else if (state.resultEval != null) {
                                Text("為什麼是這個分數：${state.resultEval.reasonZh}", style = MaterialTheme.typography.bodySmall)
                                Text("怎麼拿更高分：${state.resultEval.nextLevelZh}", style = MaterialTheme.typography.bodySmall)
                                if (state.resultEval.improvedSample.isNotBlank()) {
                                    Text(
                                        "把你的回答改得更好：${state.resultEval.improvedSample}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = adaptiveEvalGreen()
                                    )
                                }
                            }
                            if (!state.audioFilePath.isNullOrBlank()) {
                                TextButton(onClick = onToggleSelfPlay, contentPadding = PaddingValues(0.dp)) {
                                    Icon(Icons.Default.PlayArrow, contentDescription = null)
                                    Text(if (isPlayingSelf) "停止回聽" else "回聽這次錄音")
                                }
                            }
                            if (isIeltsItem) {
                                var showAllBands by remember(state.item.index) { mutableStateOf(false) }
                                TextButton(
                                    onClick = { rubricExpanded = !rubricExpanded },
                                    contentPadding = PaddingValues(0.dp)
                                ) {
                                    Text(if (rubricExpanded) "收合評分標準" else "評分標準")
                                }
                                if (rubricExpanded) {
                                    IeltsRubricSummaryView(
                                        eval = state.resultIeltsEval,
                                        showAll = showAllBands,
                                        onToggleShowAll = { showAllBands = !showAllBands }
                                    )
                                }
                            } else {
                                val rubricLevels = ToeicRubric.levelsFor(state.item.taskKind)
                                if (rubricLevels.isNotEmpty()) {
                                    TextButton(
                                        onClick = { rubricExpanded = !rubricExpanded },
                                        contentPadding = PaddingValues(0.dp)
                                    ) {
                                        Text(if (rubricExpanded) "收合評分標準" else "評分標準")
                                    }
                                    if (rubricExpanded) {
                                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                            rubricLevels.forEach { lvl ->
                                                val isCurrent = state.resultEval?.score == lvl.score
                                                Surface(
                                                    color = if (isCurrent) MaterialTheme.colorScheme.surface else MaterialTheme.colorScheme.surfaceVariant,
                                                    shape = MaterialTheme.shapes.small,
                                                    modifier = Modifier.fillMaxWidth()
                                                ) {
                                                    Text(
                                                        "${if (isCurrent) "▶ " else ""}${lvl.score} 分：${lvl.zh}",
                                                        style = MaterialTheme.typography.bodySmall,
                                                        fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Normal,
                                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedButton(onClick = onStartRecord, modifier = Modifier.weight(1f)) {
                            Text("再練一次")
                        }
                        Button(onClick = onNextItem, modifier = Modifier.weight(1f)) {
                            Text("練下一題")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun IeltsRubricSummaryView(
    eval: IeltsTurnEvalDetail?,
    showAll: Boolean,
    onToggleShowAll: () -> Unit
) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        IeltsRubric.criteria.forEach { criterion ->
            val currentBand = when (criterion.key) {
                "coherence" -> eval?.coherence
                "lexical" -> eval?.lexical
                else -> eval?.grammar
            }
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(criterion.labelZh, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                if (!showAll && currentBand != null) {
                    val curLvl = criterion.levels.firstOrNull { it.score == currentBand }
                    val nextLvl = if (currentBand < 9) criterion.levels.firstOrNull { it.score == currentBand + 1 } else null
                    if (curLvl != null) {
                        Surface(
                            color = MaterialTheme.colorScheme.primaryContainer,
                            shape = MaterialTheme.shapes.small,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                "▶ 你在的這一級（${curLvl.score}）：${curLvl.zh}",
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                            )
                        }
                    }
                    if (nextLvl != null) {
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            shape = MaterialTheme.shapes.small,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                "再上一級（${nextLvl.score}）：${nextLvl.zh}",
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                            )
                        }
                    }
                } else {
                    criterion.levels.forEach { lvl ->
                        val isCurrent = currentBand == lvl.score
                        Surface(
                            color = if (isCurrent) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                            shape = MaterialTheme.shapes.small,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                "${if (isCurrent) "▶ " else ""}${lvl.score} 級：${lvl.zh}",
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Normal,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                            )
                        }
                    }
                }
            }
        }
        if (eval != null) {
            TextButton(onClick = onToggleShowAll, contentPadding = PaddingValues(0.dp)) {
                Text(if (showAll) "只看目前與下一級" else "看全部級分")
            }
        }
    }
}
