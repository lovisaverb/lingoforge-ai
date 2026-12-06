package com.englishcoach.app.ui.exam

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.englishcoach.app.core.model.*
import com.englishcoach.app.feature.exam.*
import com.englishcoach.app.ui.components.LabeledExposedDropdown
import com.englishcoach.app.ui.components.ScheduleAgendaCard
import com.englishcoach.app.ui.components.ToeicVectorSceneIllustration
import com.englishcoach.app.ui.theme.*
import kotlinx.serialization.json.Json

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

    BackHandler(enabled = state.isExamInProgress) {
        controller.requestExitConfirm(true)
    }

    when {
        state.activeReport != null -> ExamReportScreen(
            report = state.activeReport!!,
            playingAttemptId = state.playingAttemptId,
            onTogglePlay = { controller.toggleSelfAudioReplay(it) },
            onBack = { controller.closeReport() },
            modifier = modifier
        )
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
                                    if (sess.simulationModified) "含重錄或中斷調整" else "標準完成紀錄",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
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
private fun ExamReportScreen(
    report: DualTrackExamReport,
    playingAttemptId: String?,
    onTogglePlay: (ExamTurnReportRow) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回") }
                },
                title = { Text("模擬考成績單 (${report.examType.displayNameZh})") }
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
            item {
                ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("作答覆蓋率統計", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Text("完成作答題數：${report.answeredItemsCount} / ${report.totalItems} 題")
                        Text("納入文字評量題數（自由表達）：${report.assessableValidCount} / ${report.assessableFreeProdTotal} 題")
                        Text("練習設定目標：${report.targetLevelLabel}", style = MaterialTheme.typography.bodySmall)
                        if (report.simulationModified) {
                            Text("⚠ 本場含重錄或裝置中斷調整，模擬條件與標準考試略有差異", style = MaterialTheme.typography.bodySmall, color = EvalAmber)
                        }
                    }
                }
            }

            item {
                if (report.sufficientEvidence && report.dimensions != null) {
                    val d = report.dimensions
                    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("主評量核心：可觀察文字維度表現", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                            Text("• 詞彙多樣性：${"%.1f".format(d.lexicalAvg)} / 5.0")
                            Text("• 文法準確度：${"%.1f".format(d.grammarAvg)} / 5.0")
                            Text("• 切題與組織：${"%.1f".format(d.coherenceAvg)} / 5.0")
                            if (d.citedQuotes.isNotEmpty()) {
                                Text("引用原話證據：", fontWeight = FontWeight.SemiBold)
                                d.citedQuotes.forEach { q -> Text("「$q」", style = MaterialTheme.typography.bodySmall) }
                            }
                            if (report.nonOfficialTextInterval != null) {
                                HorizontalDivider()
                                Surface(color = EvalAmberBg, shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth()) {
                                    Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Text(report.nonOfficialTextInterval, fontWeight = FontWeight.Bold, color = EvalAmber)
                                        Text(report.intervalCaveatZh, style = MaterialTheme.typography.bodySmall, color = EvalAmber)
                                    }
                                }
                            }
                        }
                    }
                } else {
                    Card(colors = CardDefaults.cardColors(containerColor = EvalAmberBg), modifier = Modifier.fillMaxWidth()) {
                        Text(
                            report.insufficiencyReasonZh ?: "有效自由表達證據不足，不產出總體維度評級與參考級分區間。",
                            color = EvalAmber,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.padding(14.dp)
                        )
                    }
                }
            }

            items(report.turnRows, key = { it.attemptId }) { row ->
                OutlinedCard(modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("第 ${row.itemIndex + 1} 題 · ${row.taskKind.name}", fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                            AssistChip(onClick = {}, label = { Text(row.reportStatus.name) })
                        }
                        if (row.audioFilePresent) {
                            TextButton(onClick = { onTogglePlay(row) }, contentPadding = PaddingValues(0.dp)) {
                                Icon(Icons.Default.PlayArrow, contentDescription = null)
                                Text(if (playingAttemptId == row.attemptId) "停止回聽" else "回聽我的錄音 (${row.recordedDurationMs / 1000}s)")
                            }
                        } else {
                            Text("無本地錄音", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (row.taskKind == ExamTaskKind.TOEFL_LISTEN_REPEAT) {
                            Text(
                                if (row.werUnassessable) "Listen & Repeat：無法判定（轉錄為空或雜訊）"
                                else "ASR 逐字稿與題句差異率：${((row.werDiffRate ?: 0.0) * 100).toInt()}%",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        if (!row.transcriptText.isNullOrBlank()) {
                            Text("逐字稿：${row.transcriptText}", style = MaterialTheme.typography.bodySmall)
                        }
                        if (row.evalDetail != null && row.evalDetail.improvedSample.isNotBlank()) {
                            Text("進階表達參考：${row.evalDetail.improvedSample}", style = MaterialTheme.typography.bodySmall, color = EvalGreen)
                        }
                    }
                }
            }
        }
    }
}
