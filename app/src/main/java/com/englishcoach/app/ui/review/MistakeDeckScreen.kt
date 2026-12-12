package com.englishcoach.app.ui.review

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.englishcoach.app.core.model.FlashcardOutcome
import com.englishcoach.app.ui.components.ExpandableOverlayInputBar
import com.englishcoach.app.ui.components.LabeledExposedDropdown
import com.englishcoach.app.ui.components.clearFocusOnTapOutside
import com.englishcoach.app.ui.theme.*
import java.time.Instant
import java.time.ZoneId

internal fun formatMonthDayZh(
    epochMs: Long,
    zoneId: ZoneId = ZoneId.systemDefault()
): String {
    val date = Instant.ofEpochMilli(epochMs).atZone(zoneId).toLocalDate()
    return "${date.monthValue} 月 ${date.dayOfMonth} 日"
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun MistakeDeckRoute(
    controller: MistakeDeckController,
    modifier: Modifier = Modifier
) {
    val state by controller.ui.collectAsState()
    val scrollState = rememberScrollState()
    val snackbarHostState = remember { SnackbarHostState() }
    val lifecycleOwner = LocalLifecycleOwner.current
    val focusManager = LocalFocusManager.current
    var collapsedInputHeight by remember { mutableStateOf(80.dp) }
    var liveInputHeight by remember { mutableStateOf(80.dp) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                controller.onScreenResumed()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(state.lastGrade) {
        if (state.lastGrade != null) {
            withFrameNanos { }
            scrollState.animateScrollTo(scrollState.maxValue)
        }
    }

    LaunchedEffect(state.selectedCollection, state.currentCard?.uuid, state.roundCompleted) {
        if (state.lastGrade == null) {
            scrollState.scrollTo(0)
        }
    }

    val pendingDeletion = state.pendingDeletion
    LaunchedEffect(pendingDeletion?.token) {
        val deletion = pendingDeletion ?: return@LaunchedEffect
        val result = snackbarHostState.showSnackbar(
            message = "已刪除這張卡",
            actionLabel = "復原",
            duration = SnackbarDuration.Long
        )
        when (result) {
            SnackbarResult.ActionPerformed -> controller.undoPendingDelete(deletion.token)
            SnackbarResult.Dismissed -> controller.confirmPendingDelete(deletion.token)
        }
    }

    Scaffold(
        modifier = modifier,
        contentWindowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        "錯題閃卡 SM-2 闖關本",
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            )
        }
    ) { padding ->
        val card = state.currentCard
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .imePadding()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .clearFocusOnTapOutside(focusManager)
                    .verticalScroll(scrollState)
                    .padding(
                        start = 16.dp,
                        end = 16.dp,
                        top = 16.dp,
                        bottom = if (card != null) collapsedInputHeight + 24.dp else 24.dp
                    ),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    "總收錄：${state.allCardsCount} 張 · 今日待複習：${state.dueTodayCount} 張",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary
                )

                val selectedOption = state.collectionOptions.firstOrNull { it.collection == state.selectedCollection }
                    ?: state.collectionOptions.firstOrNull()
                if (state.collectionOptions.isNotEmpty() && selectedOption != null) {
                    LabeledExposedDropdown(
                        label = "閃卡集合",
                        selectedText = selectedOption.labelZh,
                        options = state.collectionOptions,
                        optionLabel = { it.labelZh },
                        onSelect = { controller.selectCollection(it.collection) },
                        fieldTestTag = "deck_collection_dropdown"
                    )
                }

                if (card == null) {
                    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            Modifier.fillMaxWidth().padding(24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            when {
                                state.allCardsCount == 0 -> {
                                    Text(
                                        "🎉 今日複習佇列已清空！",
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Text(
                                        "在角色扮演聊天室講到不道地句子時，系統會自動收錄進這裡讓你複習。",
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                }

                                state.roundCompleted && state.selectedCollection != DeckCollection.DueToday -> {
                                    Text(
                                        "這一組練完一輪了",
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Button(
                                        onClick = { controller.restartCollectionRound() },
                                        modifier = Modifier.testTag("restart_round_button")
                                    ) {
                                        Text("再練一輪")
                                    }
                                }

                                else -> {
                                    val nextDueLabel = state.earliestNextDueEpochMs?.let { formatMonthDayZh(it) } ?: "排定時間"
                                    Text(
                                        "🎉 今天的複習都完成了",
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Text(
                                        "卡片沒有刪除，會在排定的日子回到這裡。下一張：${nextDueLabel}。",
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                    Button(
                                        onClick = { controller.selectCollection(DeckCollection.AllCards) },
                                        modifier = Modifier.testTag("practice_all_cards_button")
                                    ) {
                                        Text("練習全部卡片（${state.allCardsCount} 張）")
                                    }
                                }
                            }
                        }
                    }
                } else {
                    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.Top
                            ) {
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Text(
                                        "情境：${card.contextScenario}",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                    Text("請用英文說出：", style = MaterialTheme.typography.labelSmall)
                                }
                                IconButton(
                                    onClick = { controller.requestDeleteCurrentCard() },
                                    modifier = Modifier
                                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                        .testTag("delete_card_button")
                                ) {
                                    Icon(Icons.Default.Delete, contentDescription = "刪除這張卡")
                                }
                            }
                            Text(
                                card.intendedMeaningZh,
                                style = MaterialTheme.typography.headlineSmall,
                                fontWeight = FontWeight.Bold
                            )

                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                TextButton(onClick = { controller.togglePreviousMistake() }) {
                                    Text(if (state.showPreviousMistake) "隱藏上次說法" else "查看我上次怎麼說")
                                }
                                TextButton(onClick = { controller.toggleRevealAnswer() }) {
                                    Text(if (state.showAnswerReveal) "隱藏標準句" else "看標準答案")
                                }
                            }
                            if (state.showPreviousMistake) {
                                Surface(color = EvalRedBg, shape = MaterialTheme.shapes.small) {
                                    Text("上次說法：${card.originalMistakeEvidence}", color = EvalRed, modifier = Modifier.padding(8.dp))
                                }
                            }
                            if (state.showAnswerReveal) {
                                Surface(color = EvalGreenBg, shape = MaterialTheme.shapes.small) {
                                    Column(Modifier.padding(8.dp)) {
                                        Text("推薦表達：${card.targetExpressions.joinToString(" / ")}", color = EvalGreen, fontWeight = FontWeight.Bold)
                                        Text(card.explanationZh, style = MaterialTheme.typography.bodySmall, color = ExplainBlue)
                                    }
                                }
                            }
                        }
                    }

                    val grade = state.lastGrade
                    if (grade != null) {
                        val (fg, title) = when (grade.outcome) {
                            FlashcardOutcome.TARGET_MASTERED -> EvalGreen to if (grade.isFreePractice) {
                                "🟢 過關！（自由練習，不影響複習排程）"
                            } else {
                                "🟢 過關！已推進 SM-2 複習排程"
                            }
                            FlashcardOutcome.MEANING_OK_RETRY_TARGET -> EvalAmber to "🟡 語意正確！試著用目標片語重練一次（不扣分）"
                            FlashcardOutcome.INCORRECT -> EvalRedOnBlack to if (grade.isFreePractice) {
                                "🔴 尚未過關（自由練習，不影響複習排程）"
                            } else {
                                "🔴 尚未過關（已重置間隔）"
                            }
                            FlashcardOutcome.PENDING_VERIFICATION -> EvalNeutralOnBlack to "⚪ 待連線確認（排程不變）"
                        }
                        MaterialTheme(colorScheme = DarkColors) {
                            Surface(
                                color = Color.Black,
                                contentColor = OnBlackBodyText,
                                shape = MaterialTheme.shapes.medium,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("mistake_result_panel")
                            ) {
                                CompositionLocalProvider(LocalContentColor provides OnBlackBodyText) {
                                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Text(title, fontWeight = FontWeight.Bold, color = fg)
                                        Text(grade.feedbackZh, style = MaterialTheme.typography.bodyMedium, color = OnBlackBodyText)
                                        Text(
                                            "正解參考：${card.correctedText}",
                                            style = MaterialTheme.typography.bodySmall,
                                            fontWeight = FontWeight.SemiBold,
                                            color = OnBlackBodyText
                                        )
                                        val hasEvidence = card.originalMistakeEvidence.isNotBlank()
                                        val hasExplanation = card.explanationZh.isNotBlank()
                                        if (hasEvidence || hasExplanation) {
                                            HorizontalDivider(
                                                modifier = Modifier.padding(top = 4.dp, bottom = 2.dp),
                                                color = OnBlackBodyText.copy(alpha = 0.25f)
                                            )
                                            if (hasEvidence) {
                                                Text(
                                                    "上次說法：${card.originalMistakeEvidence}",
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = OnBlackBodyText
                                                )
                                            }
                                            if (hasExplanation) {
                                                Text(
                                                    "上次的解說：${card.explanationZh}",
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = OnBlackBodyText
                                                )
                                            }
                                        }
                                        FlowRow(
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            verticalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            OutlinedButton(onClick = { controller.playTargetAudio(card.correctedText) }) {
                                                Icon(Icons.Default.PlayArrow, contentDescription = null)
                                                Text("聽道地發音")
                                            }
                                            if (grade.outcome != FlashcardOutcome.MEANING_OK_RETRY_TARGET) {
                                                Button(onClick = { controller.nextCard() }) { Text("下一張卡片") }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (card != null) {
                ExpandableOverlayInputBar(
                    text = state.answerInput,
                    onTextChange = { controller.onAnswerInputChanged(it) },
                    label = "打出英文句",
                    placeholder = "輸入英文造句（可使用鍵盤語音輸入）...",
                    primaryButtonLabel = if (state.isGrading) "判定中..." else "送出造句闖關",
                    onPrimaryClick = { controller.submitAnswer() },
                    primaryEnabled = state.answerInput.isNotBlank() && !state.isGrading,
                    maxOverlayHeight = maxHeight * 0.60f,
                    onCollapsedHeightChanged = { collapsedInputHeight = it },
                    onLiveHeightChanged = { liveInputHeight = it },
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .zIndex(10f)
                )
            }

            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = if (card != null) liveInputHeight + 8.dp else 12.dp)
                    .zIndex(20f)
                    .testTag("deck_snackbar_host")
            )
        }
    }
}
