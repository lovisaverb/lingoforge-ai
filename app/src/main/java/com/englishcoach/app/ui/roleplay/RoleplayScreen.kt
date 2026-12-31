package com.englishcoach.app.ui.roleplay

import android.content.Intent
import android.net.Uri
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.zIndex
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import com.englishcoach.app.core.domain.EvalFailCode
import com.englishcoach.app.core.domain.RESEARCH_NOTES_MAX_CHARS
import com.englishcoach.app.core.domain.SpeakingHelpSuggestion
import com.englishcoach.app.core.domain.applyResearchNotesToLore
import com.englishcoach.app.core.domain.isSameNormalizedSentence
import com.englishcoach.app.core.llm.displayDomain
import com.englishcoach.app.core.llm.displayLabel
import com.englishcoach.app.core.model.*
import com.englishcoach.app.ui.components.CrossProviderSwitchDialog
import com.englishcoach.app.ui.components.ExpandableOverlayInputBar
import com.englishcoach.app.ui.components.LabeledExposedDropdown
import com.englishcoach.app.ui.components.WordDiffText
import com.englishcoach.app.ui.components.clearFocusOnTapOutside
import com.englishcoach.app.ui.theme.*

internal val TitleVisualOverflowKey = SemanticsPropertyKey<Boolean>("TitleVisualOverflow")
private var SemanticsPropertyReceiver.titleVisualOverflow by TitleVisualOverflowKey

@Composable
fun RoleplayRoute(
    controller: RoleplayController,
    modifier: Modifier = Modifier
) {
    val state by controller.ui.collectAsState()

    state.pendingDeletePersona?.let { target ->
        AlertDialog(
            onDismissRequest = { controller.cancelDeletePersona() },
            title = { Text("刪除角色") },
            text = { Text("刪除『${target.title}』和它的所有對話紀錄？") },
            confirmButton = {
                Button(onClick = { controller.confirmDeletePersona() }) { Text("刪除") }
            },
            dismissButton = {
                TextButton(onClick = { controller.cancelDeletePersona() }) { Text("取消") }
            }
        )
    }

    if (state.pendingSwitchError != null && state.switchOfferProviders.isNotEmpty()) {
        CrossProviderSwitchDialog(
            failedMessage = state.pendingSwitchError!!,
            availableProviders = state.switchOfferProviders,
            onSelectFallback = { controller.switchProviderAndRetry(it) },
            onDismiss = { controller.dismissSwitchDialog() }
        )
    }

    if (state.summaryReport != null) {
        RoleplaySummaryDialog(state.summaryReport!!) { controller.dismissSummary() }
    }

    if (state.showBuilderSheet || state.editingPersona != null) {
        PersonaBuilderDialog(
            editingPersona = state.editingPersona,
            isGenerating = state.isGeneratingPersona,
            research = state.research,
            onDismiss = {
                controller.openBuilderSheet(false)
                controller.closeEditPersona()
            },
            onToggleUseWebResearch = { controller.setUseWebResearch(it) },
            onSelectResearchProvider = { controller.selectResearchProvider(it) },
            onUpdateResearchNotes = { controller.updateResearchNotes(it) },
            onStartResearch = { u, h -> controller.startWebResearch(u, h) },
            onCancelResearch = { controller.cancelWebResearch() },
            onReturnToResearchForm = { controller.returnToResearchForm() },
            onGenerateAi = { u, ur, ar, h, st, tp, vid, acc, vg, va, notes ->
                controller.generateAndSavePersona(u, ur, ar, h, st, tp, vid, acc, vg, va, notes)
            },
            onSaveManual = { controller.saveCustomPersonaDirect(it) },
            onSaveEdit = { controller.saveEditedPersona(it) }
        )
    }

    if (state.showSpeakingHelpSheet) {
        SpeakingHelpDialog(
            suggestions = state.helpSuggestions,
            wasBlankQueryResult = state.helpWasBlankQuery,
            unfinishedMissions = state.helpUnfinishedMissions,
            errorMessage = state.helpErrorMessage,
            isLoading = state.isLoadingHelp,
            onAsk = { controller.requestSpeakingHelp(it) },
            onSpeak = { controller.speakMessage(it) },
            onPick = { controller.insertHelpSuggestion(it) },
            onDismiss = { controller.closeSpeakingHelp() }
        )
    }

    if (state.activePersona == null) {
        RoleplayHubView(
            personas = state.personas,
            statusBanner = state.statusBanner,
            onClearBanner = { controller.clearBanner() },
            onSelectPersona = { controller.openPersonaChat(it) },
            onEditPersona = { controller.openEditPersona(it) },
            onRequestDeletePersona = { controller.requestDeletePersona(it) },
            onOpenBuilder = { controller.openBuilderSheet(true) },
            modifier = modifier
        )
    } else {
        RoleplayChatView(
            state = state,
            onBack = { controller.closeChat() },
            onNewRound = { controller.startFreshSession(state.activePersona!!) },
            onToggleImmersive = { controller.toggleImmersiveMode() },
            onShowSummary = { controller.showSessionSummary() },
            onSpeak = { controller.speakMessage(it) },
            onInputChanged = { controller.onInputTextChanged(it) },
            onSend = { controller.sendUserText() },
            onOpenHelp = { controller.openSpeakingHelp() },
            onRetryEval = { controller.retryMessageEvaluation(it) },
            modifier = modifier
        )
    }
}

private fun AiSpeechStyle.labelZh(): String = when (this) {
    AiSpeechStyle.MODERN_LIGHT_FLAVOR -> "輕度口吻"
    AiSpeechStyle.PURE_MODERN -> "純現代"
    AiSpeechStyle.CLASSIC_ORIGINAL -> "原汁古典"
}

private fun TtsProvider.labelZh(): String = when (this) {
    TtsProvider.ANDROID_NATIVE -> "手機內建語音"
    TtsProvider.FISH_AUDIO -> "Fish Audio"
    TtsProvider.ELEVENLABS -> "ElevenLabs"
}

private fun accentLabelZh(tag: String): String = when (tag.lowercase()) {
    "en-us" -> "美式（en-US）"
    "en-gb" -> "英式（en-GB）"
    "en-au" -> "澳式（en-AU）"
    else -> tag
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RoleplayHubView(
    personas: List<PersonaCard>,
    statusBanner: String?,
    onClearBanner: () -> Unit,
    onSelectPersona: (PersonaCard) -> Unit,
    onEditPersona: (PersonaCard) -> Unit,
    onRequestDeletePersona: (PersonaCard) -> Unit,
    onOpenBuilder: () -> Unit,
    modifier: Modifier = Modifier
) {
    val atLimit = personas.size >= MAX_PERSONAS
    val listState = rememberLazyListState()
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var fabExpanded by remember { mutableStateOf(true) }

    LaunchedEffect(listState) {
        var prevIndex = listState.firstVisibleItemIndex
        var prevOffset = listState.firstVisibleItemScrollOffset
        snapshotFlow { listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset }
            .collect { (index, offset) ->
                if (index == 0 && offset == 0) {
                    fabExpanded = true
                } else if (index > prevIndex || (index == prevIndex && offset > prevOffset + 2)) {
                    fabExpanded = false
                } else if (index < prevIndex || offset + 2 < prevOffset) {
                    fabExpanded = true
                }
                prevIndex = index
                prevOffset = offset
            }
    }

    Scaffold(
        modifier = modifier,
        contentWindowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
        snackbarHost = {
            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier.testTag("roleplay_hub_snackbar_host")
            )
        },
        topBar = {
            TopAppBar(
                modifier = Modifier.testTag("roleplay_hub_top_bar"),
                title = {
                    var didOverflow by remember { mutableStateOf(false) }
                    Text(
                        "角色扮演與情境對話",
                        style = MaterialTheme.typography.titleMedium.copy(
                            fontSize = 19.sp,
                            lineHeight = 24.sp,
                            fontWeight = FontWeight.Bold
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        onTextLayout = { result -> didOverflow = result.hasVisualOverflow },
                        modifier = Modifier
                            .testTag("roleplay_hub_title")
                            .semantics { titleVisualOverflow = didOverflow }
                    )
                }
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                expanded = fabExpanded,
                onClick = {
                    if (atLimit) {
                        scope.launch {
                            snackbarHostState.currentSnackbarData?.dismiss()
                            snackbarHostState.showSnackbar("最多 $MAX_PERSONAS 個角色，請先刪除一個")
                        }
                    } else {
                        onOpenBuilder()
                    }
                },
                icon = { Icon(Icons.Default.Add, contentDescription = if (fabExpanded) null else "AI 建角色") },
                text = { Text("AI 建角色", maxLines = 1) },
                modifier = Modifier.testTag("create_persona_fab")
            )
        }
    ) { padding ->
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp)
                .testTag("roleplay_persona_list"),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            contentPadding = PaddingValues(top = 8.dp, bottom = 96.dp)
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
            if (atLimit) {
                item {
                    Surface(
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        shape = MaterialTheme.shapes.small,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            "最多 $MAX_PERSONAS 個角色，請先刪除一個",
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                }
            }
            items(personas, key = { it.uuid }) { persona ->
                ElevatedCard(
                    onClick = { onSelectPersona(persona) },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            persona.title,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            AssistChip(
                                onClick = {},
                                label = {
                                    Text(
                                        persona.ttsProvider.labelZh(),
                                        style = MaterialTheme.typography.labelSmall,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            )
                            Spacer(Modifier.weight(1f))
                            IconButton(onClick = { onEditPersona(persona) }) {
                                Icon(Icons.Default.Edit, contentDescription = "編輯角色")
                            }
                            IconButton(onClick = { onRequestDeletePersona(persona) }) {
                                Icon(Icons.Default.Delete, contentDescription = "刪除角色")
                            }
                        }
                        Text("${persona.userRole} ⇄ ${persona.aiRole}", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                        Text(persona.universeOrScene, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(
                            "任務數：${persona.missions.size} · 風格：${persona.speechStyle.labelZh()} · 聲音：${persona.voiceGender.labelZh}／${persona.voiceAge.labelZh}",
                            style = MaterialTheme.typography.labelSmall
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RoleplayChatView(
    state: RoleplayUiState,
    onBack: () -> Unit,
    onNewRound: () -> Unit,
    onToggleImmersive: () -> Unit,
    onShowSummary: () -> Unit,
    onSpeak: (String) -> Unit,
    onInputChanged: (String) -> Unit,
    onSend: () -> Unit,
    onOpenHelp: () -> Unit,
    onRetryEval: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val persona = state.activePersona ?: return
    val session = state.activeSession ?: return
    val listState = rememberLazyListState()
    val density = LocalDensity.current
    val focusManager = LocalFocusManager.current
    var wasNearBottom by remember(session.uuid) { mutableStateOf(true) }
    var collapsedInputHeight by remember { mutableStateOf(96.dp) }
    var isInputFocused by remember { mutableStateOf(false) }
    var manualExpandMissionsWhileTyping by remember(session.uuid) { mutableStateOf(false) }
    var overflowMenuOpen by remember { mutableStateOf(false) }

    val imeVisible = WindowInsets.ime.getBottom(density) > 0
    val typingActive = isInputFocused || imeVisible
    LaunchedEffect(typingActive) {
        if (!typingActive) manualExpandMissionsWhileTyping = false
    }

    LaunchedEffect(listState) {
        snapshotFlow {
            val info = listState.layoutInfo
            val total = info.totalItemsCount
            if (total == 0) {
                true
            } else {
                val lastVisible = info.visibleItemsInfo.lastOrNull()
                if (lastVisible == null) {
                    true
                } else if (lastVisible.index < total - 1) {
                    val avgItemSize = info.visibleItemsInfo.sumOf { it.size } / info.visibleItemsInfo.size.coerceAtLeast(1)
                    val approxRemainingPx = (total - 1 - lastVisible.index) * avgItemSize +
                        (lastVisible.offset + lastVisible.size - info.viewportEndOffset)
                    approxRemainingPx <= info.viewportSize.height
                } else {
                    val overflowBelowViewport = (lastVisible.offset + lastVisible.size) - info.viewportEndOffset
                    overflowBelowViewport <= info.viewportSize.height
                }
            }
        }.collect { nearBottom ->
            wasNearBottom = nearBottom
        }
    }

    LaunchedEffect(session.uuid) {
        if (state.messages.isNotEmpty()) {
            listState.scrollToItem(state.messages.lastIndex)
        }
    }

    val lastMessageUuid = state.messages.lastOrNull()?.message?.uuid
    LaunchedEffect(state.messages.size, lastMessageUuid, collapsedInputHeight) {
        if (state.messages.isNotEmpty() && (wasNearBottom || lastMessageUuid == "optimistic_ai_pending")) {
            listState.animateScrollToItem(state.messages.lastIndex)
        }
    }

    Scaffold(
        modifier = modifier,
        contentWindowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
        topBar = {
            TopAppBar(
                modifier = Modifier.testTag("roleplay_top_bar"),
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                title = {
                    Column {
                        Text(
                            persona.aiRole,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            if (state.immersiveMode) "沉浸收合模式" else "即時雙軌批改",
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                },
                actions = {
                    Box {
                        IconButton(
                            onClick = { overflowMenuOpen = true },
                            modifier = Modifier.testTag("roleplay_more_menu")
                        ) {
                            Icon(Icons.Default.MoreVert, contentDescription = "更多選項")
                        }
                        DropdownMenu(
                            expanded = overflowMenuOpen,
                            onDismissRequest = { overflowMenuOpen = false }
                        ) {
                            DropdownMenuItem(
                                text = { Text(if (state.immersiveMode) "模式：沉浸（點此改展開）" else "模式：展開（點此改沉浸）") },
                                onClick = {
                                    overflowMenuOpen = false
                                    onToggleImmersive()
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("成績單") },
                                onClick = {
                                    overflowMenuOpen = false
                                    onShowSummary()
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("重開本場對話") },
                                onClick = {
                                    overflowMenuOpen = false
                                    onNewRound()
                                }
                            )
                        }
                    }
                }
            )
        }
    ) { padding ->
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
            ) {
                val doneCount = persona.missions.count { it.id in session.completedMissionIds }
                Surface(
                    tonalElevation = 1.dp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .let {
                            if (typingActive) {
                                it.clickable { manualExpandMissionsWhileTyping = !manualExpandMissionsWhileTyping }
                            } else {
                                it
                            }
                        }
                ) {
                    if (typingActive && !manualExpandMissionsWhileTyping) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                Icons.Default.CheckCircle,
                                contentDescription = null,
                                tint = if (doneCount == persona.missions.size && doneCount > 0) EvalGreen else MaterialTheme.colorScheme.outline,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                "任務 $doneCount/${persona.missions.size} ▾（點此展開）",
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    } else {
                        Column(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            persona.missions.forEach { m ->
                                val done = m.id in session.completedMissionIds
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Icon(
                                        Icons.Default.CheckCircle,
                                        contentDescription = null,
                                        tint = if (done) EvalGreen else MaterialTheme.colorScheme.outline,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Text(m.descriptionZh, style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }
                }

                if (!state.statusBanner.isNullOrBlank()) {
                    Surface(color = MaterialTheme.colorScheme.errorContainer, modifier = Modifier.fillMaxWidth()) {
                        Text(state.statusBanner, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(8.dp))
                    }
                }

                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp)
                        .testTag("chat_message_list"),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    contentPadding = PaddingValues(top = 12.dp, bottom = collapsedInputHeight + 20.dp)
                ) {
                    items(state.messages, key = { it.message.uuid }) { bubble ->
                        if (bubble.message.isUser) {
                            UserChatBubble(
                                bubble = bubble,
                                immersive = state.immersiveMode,
                                isRetryingEval = bubble.message.uuid in state.retryingEvalMessageIds,
                                onRetryEval = { onRetryEval(bubble.message.uuid) }
                            )
                        } else {
                            AiChatBubble(bubble = bubble, onSpeak = { onSpeak(bubble.message.text) })
                        }
                    }
                }
            }

            ExpandableOverlayInputBar(
                text = state.inputText,
                onTextChange = onInputChanged,
                label = "輸入英文回覆",
                placeholder = "打字或用手機鍵盤語音輸入...",
                primaryButtonLabel = if (state.isSending) "送出中…" else "送出",
                onPrimaryClick = onSend,
                primaryEnabled = state.inputText.isNotBlank() && !state.isSending,
                secondaryButtonLabel = "🪄 求救",
                onSecondaryClick = onOpenHelp,
                onCollapsedHeightChanged = { collapsedInputHeight = it },
                onExpandedOrFocusChanged = { isInputFocused = it },
                maxOverlayHeight = maxHeight * 0.60f,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .zIndex(10f)
            )
        }
    }
}

@Composable
private fun AiChatBubble(bubble: ChatBubbleUi, onSpeak: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("chat_bubble"),
        horizontalArrangement = Arrangement.Start
    ) {
        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant,
            shape = RoundedCornerShape(16.dp, 16.dp, 16.dp, 4.dp),
            modifier = Modifier.widthIn(max = 310.dp)
        ) {
            Column(Modifier.padding(12.dp)) {
                Text(bubble.message.text, style = MaterialTheme.typography.bodyMedium)
                if (bubble.message.uuid != "optimistic_ai_pending") {
                    Spacer(Modifier.height(4.dp))
                    TextButton(onClick = onSpeak, contentPadding = PaddingValues(0.dp), modifier = Modifier.height(28.dp)) {
                        Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                        Text("重聽發音", style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }
    }
}

@Composable
private fun UserChatBubble(
    bubble: ChatBubbleUi,
    immersive: Boolean,
    isRetryingEval: Boolean,
    onRetryEval: () -> Unit
) {
    val eval = bubble.evaluation
    val isRegisterOnly = eval?.isRegisterOnlyUnnatural() == true
    var expanded by remember(bubble.message.uuid, immersive, eval?.status, isRegisterOnly) {
        mutableStateOf(
            !immersive && (
                eval?.status == EvalStatus.GRAMMAR_ERROR ||
                    (eval?.status == EvalStatus.UNNATURAL && !isRegisterOnly)
                )
        )
    }
    var failedExpanded by remember(bubble.message.uuid) { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("chat_bubble"),
        horizontalAlignment = Alignment.End
    ) {
        Surface(
            color = MaterialTheme.colorScheme.primaryContainer,
            shape = RoundedCornerShape(16.dp, 16.dp, 4.dp, 16.dp),
            modifier = Modifier.widthIn(max = 310.dp)
        ) {
            Text(bubble.message.text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(12.dp))
        }

        if (bubble.message.evalRetryAvailable) {
            Spacer(Modifier.height(4.dp))
            Column(
                modifier = Modifier
                    .widthIn(max = 310.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(EvalAmberBg)
                    .clickable { failedExpanded = !failedExpanded }
                    .padding(10.dp)
                    .testTag("eval_failed_banner"),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "⚠ 這句還沒批改成功　點此查看",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = EvalAmber,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        if (failedExpanded) "收合" else "查看",
                        style = MaterialTheme.typography.labelSmall,
                        color = EvalAmber
                    )
                }
                if (failedExpanded) {
                    val reasonText = bubble.message.evalFailReason?.takeIf { it.isNotBlank() }
                        ?: EvalFailCode.MALFORMED_EVAL_RESPONSE.messageZh
                    Text(
                        "原因：$reasonText",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFF1F2421)
                    )
                    OutlinedButton(
                        onClick = onRetryEval,
                        enabled = !isRetryingEval,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        modifier = Modifier
                            .defaultMinSize(minWidth = 1.dp, minHeight = 32.dp)
                            .testTag("retry_eval_button")
                    ) {
                        if (isRetryingEval) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(14.dp),
                                strokeWidth = 2.dp
                            )
                            Spacer(Modifier.width(6.dp))
                            Text("批改中…", style = MaterialTheme.typography.labelSmall)
                        } else {
                            Text("重新批改", style = MaterialTheme.typography.labelSmall, color = EvalAmber)
                        }
                    }
                }
            }
        } else if (eval != null) {
            Spacer(Modifier.height(4.dp))
            val neutralBg = MaterialTheme.colorScheme.surfaceVariant
            val neutralFg = MaterialTheme.colorScheme.onSurfaceVariant
            val (badgeText, badgeColor, bgColor) = when (eval.status) {
                EvalStatus.NATURAL -> Triple("🟢 道地自然", EvalGreen, EvalGreenBg)
                EvalStatus.UNNATURAL -> if (isRegisterOnly) {
                    Triple("🟡 偏正式", EvalAmber, EvalAmberBg)
                } else {
                    Triple("🟡 可更道地", EvalAmber, EvalAmberBg)
                }
                EvalStatus.GRAMMAR_ERROR -> Triple("🔴 文法/用詞修正", EvalRed, EvalRedBg)
                EvalStatus.IN_CHARACTER_OK -> Triple("🟣 角色台詞合理", EvalPurple, EvalPurpleBg)
                EvalStatus.TOO_SHORT -> Triple("⚪ 簡短回應", neutralFg, neutralBg)
                EvalStatus.NOT_ENGLISH -> Triple("⚪ 非英文輸入", neutralFg, neutralBg)
                EvalStatus.MIXED -> Triple("🟡 中英夾雜", EvalAmber, EvalAmberBg)
                EvalStatus.ASR_SUSPECT -> Triple("🟡 語音辨識疑似誤聽", EvalAmber, EvalAmberBg)
                EvalStatus.UNKNOWN_ENUM -> Triple("⚠ ${eval.status.name}", EvalAmber, EvalAmberBg)
            }
            val detailTextColor = if (bgColor == neutralBg) neutralFg else Color(0xFF1F2421)
            Column(
                modifier = Modifier
                    .widthIn(max = 310.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(bgColor)
                    .clickable { expanded = !expanded }
                    .padding(10.dp)
                    .testTag("eval_status_card"),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(badgeText, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, color = badgeColor)
                    Spacer(Modifier.weight(1f))
                    Text(if (expanded) "收合" else "詳解", style = MaterialTheme.typography.labelSmall, color = badgeColor)
                }
                if (expanded) {
                    CompositionLocalProvider(LocalContentColor provides detailTextColor) {
                        val sameAsOriginal = eval.correctedText.isBlank() ||
                            isSameNormalizedSentence(eval.correctedText, bubble.message.text)

                        when {
                            eval.status == EvalStatus.NATURAL -> {
                                if (sameAsOriginal) {
                                    Text(
                                        "這句很自然",
                                        style = MaterialTheme.typography.bodySmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = detailTextColor
                                    )
                                } else {
                                    Text(
                                        "更道地的說法：${eval.correctedText}",
                                        style = MaterialTheme.typography.bodySmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = detailTextColor
                                    )
                                }
                                if (eval.alternatives.isNotEmpty()) {
                                    Text(
                                        "也可以這樣說：",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = badgeColor
                                    )
                                    eval.alternatives.forEach { alt ->
                                        Text(
                                            "• $alt",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = detailTextColor
                                        )
                                    }
                                }
                            }

                            isRegisterOnly -> {
                                if (eval.correctedText.isNotBlank()) {
                                    Text(
                                        "現代說法：${eval.correctedText}",
                                        style = MaterialTheme.typography.bodySmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = detailTextColor
                                    )
                                }
                                eval.issues.forEach { issue ->
                                    if (issue.whyZh.isNotBlank()) {
                                        Text(
                                            issue.whyZh,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = detailTextColor
                                        )
                                    }
                                }
                                if (eval.alternatives.isNotEmpty()) {
                                    Text(
                                        "也可以這樣說：",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = badgeColor
                                    )
                                    eval.alternatives.forEach { alt ->
                                        Text(
                                            "• $alt",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = detailTextColor
                                        )
                                    }
                                }
                            }

                            else -> {
                                val hasAnyDetails = eval.correctedText.isNotBlank() ||
                                    eval.issues.isNotEmpty() ||
                                    eval.alternatives.isNotEmpty() ||
                                    eval.modernEquivalentForCharacter.isNotBlank()

                                if (eval.correctedText.isNotBlank()) {
                                    Text(
                                        "建議說法：${eval.correctedText}",
                                        style = MaterialTheme.typography.bodySmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = detailTextColor
                                    )
                                    if (bubble.diffs.isNotEmpty() && !sameAsOriginal) {
                                        WordDiffText(bubble.diffs)
                                    }
                                }
                                if (eval.issues.isNotEmpty()) {
                                    Text(
                                        "哪裡要注意：",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = badgeColor
                                    )
                                    eval.issues.forEach { issue ->
                                        Text(
                                            "• ${issue.type.labelZh()}：${issue.whyZh}",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = detailTextColor
                                        )
                                    }
                                }
                                if (eval.alternatives.isNotEmpty()) {
                                    Text(
                                        "也可以這樣說：",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = badgeColor
                                    )
                                    eval.alternatives.forEach { alt ->
                                        Text(
                                            "• $alt",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = detailTextColor
                                        )
                                    }
                                }
                                if (eval.modernEquivalentForCharacter.isNotBlank()) {
                                    Text(
                                        "現代日常對應：${eval.modernEquivalentForCharacter}",
                                        style = MaterialTheme.typography.bodySmall,
                                        fontWeight = FontWeight.Medium,
                                        color = EvalPurple
                                    )
                                }
                                if (!hasAnyDetails) {
                                    Text(
                                        "句子較簡短，無額外修正建議",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = detailTextColor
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

private fun openExternalHttpUrl(context: android.content.Context, rawUrl: String) {
    val parsed = rawUrl.trim().toHttpUrlOrNull() ?: return
    val scheme = parsed.scheme.lowercase()
    if (scheme != "http" && scheme != "https") return
    runCatching {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(rawUrl.trim())))
    }
}

private fun researchProviderHintZh(provider: ProviderId?): String = when (provider) {
    ProviderId.XAI -> "查一次約 10–20 秒、0.06 美元，可修改後存進卡片。填寫的內容會送給 Grok（xAI）。"
    ProviderId.GEMINI -> "查一次約 30–45 秒；只能看，不能存；要用的內容請自己寫進補充情境。填寫的內容會送給 Google。"
    else -> "要先在設定頁存 Grok 或 Gemini 金鑰"
}

@Composable
private fun GeminiSearchEntryPointWebView(html: String) {
    val context = LocalContext.current
    AndroidView(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp, max = 140.dp),
        factory = { ctx ->
            WebView(ctx).apply {
                settings.javaScriptEnabled = false
                settings.allowFileAccess = false
                settings.allowContentAccess = false
                settings.domStorageEnabled = false
                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(
                        view: WebView?,
                        request: WebResourceRequest?
                    ): Boolean {
                        val target = request?.url?.toString() ?: return true
                        openExternalHttpUrl(context, target)
                        return true
                    }
                }
            }
        },
        update = { webView ->
            if (webView.tag != html) {
                webView.tag = html
                webView.loadDataWithBaseURL(null, html, "text/html", "utf-8", null)
            }
        }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PersonaBuilderDialog(
    editingPersona: PersonaCard?,
    isGenerating: Boolean,
    research: PersonaResearchUiState,
    onDismiss: () -> Unit,
    onToggleUseWebResearch: (Boolean) -> Unit,
    onSelectResearchProvider: (ProviderId) -> Unit,
    onUpdateResearchNotes: (String) -> Unit,
    onStartResearch: (String, String) -> Unit,
    onCancelResearch: () -> Unit,
    onReturnToResearchForm: () -> Unit,
    onGenerateAi: (String, String, String, String, AiSpeechStyle, TtsProvider, String, String, VoiceGender?, VoiceAge?, String?) -> Unit,
    onSaveManual: (PersonaCard) -> Unit,
    onSaveEdit: (PersonaCard) -> Unit
) {
    val context = LocalContext.current
    val isEdit = editingPersona != null
    var title by rememberSaveable(editingPersona?.uuid) { mutableStateOf(editingPersona?.title ?: "") }
    var universe by rememberSaveable(editingPersona?.uuid) { mutableStateOf(editingPersona?.universeOrScene ?: "魔戒中土世界") }
    var userRole by rememberSaveable(editingPersona?.uuid) { mutableStateOf(editingPersona?.userRole ?: "甘道夫") }
    var aiRole by rememberSaveable(editingPersona?.uuid) { mutableStateOf(editingPersona?.aiRole ?: "比爾博·巴金斯") }
    var extra by rememberSaveable(editingPersona?.uuid) { mutableStateOf(editingPersona?.loreContext ?: "") }
    var style by remember(editingPersona?.uuid) { mutableStateOf(editingPersona?.speechStyle ?: AiSpeechStyle.MODERN_LIGHT_FLAVOR) }
    var ttsProvider by remember(editingPersona?.uuid) { mutableStateOf(editingPersona?.ttsProvider ?: TtsProvider.ANDROID_NATIVE) }
    var voiceId by rememberSaveable(editingPersona?.uuid) { mutableStateOf(editingPersona?.cloudVoiceId ?: "") }
    var accent by rememberSaveable(editingPersona?.uuid) { mutableStateOf(editingPersona?.nativeAccentTag ?: "en-US") }
    var selectedGender by remember(editingPersona?.uuid) { mutableStateOf(editingPersona?.voiceGender) }
    var selectedAge by remember(editingPersona?.uuid) { mutableStateOf(editingPersona?.voiceAge) }

    val genderOptions: List<Pair<VoiceGender?, String>> = if (isEdit) {
        VoiceGender.entries.map { it to it.labelZh }
    } else {
        listOf(null to "自動（AI 判斷）") + VoiceGender.entries.map { it to it.labelZh }
    }
    val ageOptions: List<Pair<VoiceAge?, String>> = if (isEdit) {
        VoiceAge.entries.map { it to it.labelZh }
    } else {
        listOf(null to "自動（AI 判斷）") + VoiceAge.entries.map { it to it.labelZh }
    }

    val hasResearchProviders = research.availableProviders.isNotEmpty()
    val effectiveProvider = research.selectedProvider ?: research.availableProviders.firstOrNull()
    val canDismissOutside = research.phase == PersonaResearchPhase.FORM
    val currentResult = research.result

    AlertDialog(
        onDismissRequest = { if (canDismissOutside) onDismiss() },
        properties = DialogProperties(dismissOnClickOutside = canDismissOutside),
        title = {
            Text(
                when {
                    research.phase == PersonaResearchPhase.LOADING -> "上網查資料中"
                    research.phase == PersonaResearchPhase.RESULT ->
                        if (currentResult?.viewOnly == true) "Gemini 搜尋結果（唯讀）" else "查到的資料"
                    isEdit -> "編輯角色卡"
                    else -> "AI 智慧展開角色卡"
                }
            )
        },
        text = {
            when (research.phase) {
                PersonaResearchPhase.LOADING -> {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        CircularProgressIndicator()
                        Text(
                            "正在透過 ${effectiveProvider?.displayLabel() ?: "AI"} 上網查資料...",
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                }
                PersonaResearchPhase.RESULT -> {
                    val res = currentResult
                    Column(
                        modifier = Modifier.verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Surface(
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            shape = MaterialTheme.shapes.small,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                "資料來自書評、訪談等網頁，不是書的全文，可能有錯，請先看過",
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(8.dp)
                            )
                        }
                        if (!research.errorMessage.isNullOrBlank()) {
                            Text(
                                research.errorMessage,
                                color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                        if (res != null && res.viewOnly) {
                            // Read-only verbatim Gemini grounding output; no copy/selection/apply controls.
                            Text(
                                text = res.notes,
                                style = MaterialTheme.typography.bodyMedium
                            )
                            if (res.sources.isNotEmpty()) {
                                HorizontalDivider()
                                Text("來源", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                                res.sources.forEach { src ->
                                    Text(
                                        text = src.title.ifBlank { src.displayDomain() },
                                        color = MaterialTheme.colorScheme.primary,
                                        textDecoration = TextDecoration.Underline,
                                        style = MaterialTheme.typography.bodySmall,
                                        modifier = Modifier.clickable { openExternalHttpUrl(context, src.url) }
                                    )
                                }
                            }
                            if (!res.searchEntryPointHtml.isNullOrBlank()) {
                                GeminiSearchEntryPointWebView(res.searchEntryPointHtml)
                            }
                            HorizontalDivider()
                            OutlinedTextField(
                                value = extra,
                                onValueChange = { extra = it },
                                label = { Text(if (isEdit) "背景設定" else "補充情境（選填）") },
                                modifier = Modifier.fillMaxWidth()
                            )
                        } else if (res != null) {
                            OutlinedTextField(
                                value = research.editableNotes,
                                onValueChange = onUpdateResearchNotes,
                                label = { Text("查到的重點筆記（可修改）") },
                                supportingText = if (research.notesTruncated) {
                                    { Text("超過 $RESEARCH_NOTES_MAX_CHARS 字，已截到前 $RESEARCH_NOTES_MAX_CHARS 字") }
                                } else null,
                                minLines = 5,
                                modifier = Modifier.fillMaxWidth()
                            )
                            if (res.sources.isNotEmpty()) {
                                Text("來源", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                                res.sources.forEach { src ->
                                    Text(
                                        text = src.displayDomain(),
                                        color = MaterialTheme.colorScheme.primary,
                                        textDecoration = TextDecoration.Underline,
                                        style = MaterialTheme.typography.bodySmall,
                                        modifier = Modifier.clickable { openExternalHttpUrl(context, src.url) }
                                    )
                                }
                            }
                        }
                    }
                }
                PersonaResearchPhase.FORM -> {
                    Column(
                        modifier = Modifier.verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (isEdit) {
                            OutlinedTextField(title, { title = it }, label = { Text("角色卡名稱") }, singleLine = true)
                        }
                        OutlinedTextField(universe, { universe = it }, label = { Text("作品或場景") }, singleLine = true)
                        OutlinedTextField(userRole, { userRole = it }, label = { Text("我扮演誰") }, singleLine = true)
                        OutlinedTextField(aiRole, { aiRole = it }, label = { Text("AI 扮演誰") }, singleLine = true)
                        OutlinedTextField(extra, { extra = it }, label = { Text(if (isEdit) "背景設定" else "補充情境（選填）") })

                        if (!isEdit) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable(enabled = hasResearchProviders) {
                                        onToggleUseWebResearch(!research.useWebResearch)
                                    }
                            ) {
                                Checkbox(
                                    checked = research.useWebResearch,
                                    onCheckedChange = { onToggleUseWebResearch(it) },
                                    enabled = hasResearchProviders
                                )
                                Text(
                                    "上網查資料",
                                    color = if (hasResearchProviders) {
                                        MaterialTheme.colorScheme.onSurface
                                    } else {
                                        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                                    }
                                )
                            }
                        }

                        if (!hasResearchProviders) {
                            Text(
                                "要先在設定頁存 Grok 或 Gemini 金鑰",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else {
                            LabeledExposedDropdown(
                                label = "用誰查",
                                selectedText = effectiveProvider?.displayLabel() ?: "",
                                options = research.availableProviders,
                                optionLabel = { it.displayLabel() },
                                onSelect = onSelectResearchProvider,
                                enabled = isEdit || research.useWebResearch,
                                fieldTestTag = "persona_research_provider_dropdown"
                            )
                            Text(
                                researchProviderHintZh(effectiveProvider),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            if (isEdit) {
                                OutlinedButton(
                                    onClick = { onStartResearch(universe, extra) },
                                    enabled = universe.isNotBlank() && aiRole.isNotBlank()
                                ) {
                                    Text("上網重查")
                                }
                            }
                        }

                        if (!research.errorMessage.isNullOrBlank()) {
                            Text(
                                research.errorMessage,
                                color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodySmall
                            )
                        }

                        LabeledExposedDropdown(
                            label = "聲音性別",
                            selectedText = selectedGender?.labelZh ?: "自動（AI 判斷）",
                            options = genderOptions,
                            optionLabel = { it.second },
                            onSelect = { selectedGender = it.first }
                        )
                        LabeledExposedDropdown(
                            label = "聲音年齡",
                            selectedText = selectedAge?.labelZh ?: "自動（AI 判斷）",
                            options = ageOptions,
                            optionLabel = { it.second },
                            onSelect = { selectedAge = it.first }
                        )
                        LabeledExposedDropdown(
                            label = "AI 台詞風格",
                            selectedText = style.labelZh(),
                            options = AiSpeechStyle.entries,
                            optionLabel = { it.labelZh() },
                            onSelect = { style = it },
                            fieldTestTag = "persona_style_dropdown"
                        )
                        LabeledExposedDropdown(
                            label = "綁定語音引擎",
                            selectedText = ttsProvider.labelZh(),
                            options = TtsProvider.entries,
                            optionLabel = { it.labelZh() },
                            onSelect = { ttsProvider = it },
                            fieldTestTag = "persona_tts_dropdown"
                        )
                        if (ttsProvider != TtsProvider.ANDROID_NATIVE) {
                            OutlinedTextField(voiceId, { voiceId = it }, label = { Text("雲端聲音 ID（選填，留空依性別年齡挑選）") }, singleLine = true)
                        } else {
                            LabeledExposedDropdown(
                                label = "系統語音口音",
                                selectedText = accentLabelZh(accent),
                                options = listOf("en-US", "en-GB", "en-AU"),
                                optionLabel = { accentLabelZh(it) },
                                onSelect = { accent = it },
                                fieldTestTag = "persona_accent_dropdown"
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            when (research.phase) {
                PersonaResearchPhase.LOADING -> {
                    TextButton(onClick = onCancelResearch) { Text("取消") }
                }
                PersonaResearchPhase.RESULT -> {
                    val res = currentResult
                    if (res != null && res.viewOnly) {
                        if (!isEdit) {
                            Button(
                                onClick = {
                                    onGenerateAi(
                                        universe, userRole, aiRole, extra, style,
                                        ttsProvider, voiceId, accent, selectedGender, selectedAge, null
                                    )
                                },
                                enabled = !isGenerating && universe.isNotBlank() && aiRole.isNotBlank()
                            ) {
                                Text(if (isGenerating) "生成中..." else "AI 自動展開")
                            }
                        }
                    } else if (res != null) {
                        if (isEdit) {
                            Button(
                                onClick = {
                                    extra = applyResearchNotesToLore(extra, research.editableNotes)
                                    onReturnToResearchForm()
                                }
                            ) {
                                Text("套用")
                            }
                        } else {
                            Button(
                                onClick = {
                                    onGenerateAi(
                                        universe, userRole, aiRole, extra, style,
                                        ttsProvider, voiceId, accent, selectedGender, selectedAge,
                                        research.editableNotes
                                    )
                                },
                                enabled = !isGenerating && universe.isNotBlank() && aiRole.isNotBlank()
                            ) {
                                Text(if (isGenerating) "生成中..." else "用這份資料建卡")
                            }
                        }
                    }
                }
                PersonaResearchPhase.FORM -> {
                    if (editingPersona != null) {
                        Button(
                            onClick = {
                                onSaveEdit(
                                    editingPersona.copy(
                                        title = title.ifBlank { editingPersona.title },
                                        universeOrScene = universe.ifBlank { editingPersona.universeOrScene },
                                        userRole = userRole.ifBlank { editingPersona.userRole },
                                        aiRole = aiRole.ifBlank { editingPersona.aiRole },
                                        loreContext = extra.ifBlank { editingPersona.loreContext },
                                        speechStyle = style,
                                        ttsProvider = ttsProvider,
                                        cloudVoiceId = voiceId.trim(),
                                        nativeAccentTag = accent,
                                        voiceGender = selectedGender ?: editingPersona.voiceGender,
                                        voiceAge = selectedAge ?: editingPersona.voiceAge
                                    )
                                )
                            },
                            enabled = universe.isNotBlank() && aiRole.isNotBlank()
                        ) {
                            Text("儲存變更")
                        }
                    } else if (research.useWebResearch && hasResearchProviders) {
                        Button(
                            onClick = { onStartResearch(universe, extra) },
                            enabled = !isGenerating && universe.isNotBlank() && aiRole.isNotBlank()
                        ) {
                            Text("上網查資料")
                        }
                    } else {
                        Button(
                            onClick = {
                                onGenerateAi(
                                    universe, userRole, aiRole, extra, style,
                                    ttsProvider, voiceId, accent, selectedGender, selectedAge, null
                                )
                            },
                            enabled = !isGenerating && universe.isNotBlank() && aiRole.isNotBlank()
                        ) {
                            Text(if (isGenerating) "生成中..." else "AI 自動展開")
                        }
                    }
                }
            }
        },
        dismissButton = {
            when (research.phase) {
                PersonaResearchPhase.LOADING -> {}
                PersonaResearchPhase.RESULT -> {
                    Row {
                        TextButton(
                            onClick = { onStartResearch(universe, extra) },
                            enabled = !isGenerating && universe.isNotBlank() && aiRole.isNotBlank()
                        ) { Text("重查") }
                        TextButton(
                            onClick = onReturnToResearchForm,
                            enabled = !isGenerating
                        ) { Text("返回") }
                    }
                }
                PersonaResearchPhase.FORM -> {
                    Row {
                        if (!isEdit) {
                            TextButton(onClick = {
                                onSaveManual(
                                    PersonaCard(
                                        title = "$universe：$userRole vs $aiRole",
                                        universeOrScene = universe,
                                        userRole = userRole,
                                        aiRole = aiRole,
                                        loreContext = extra.ifBlank { universe },
                                        aiPersonality = "自然生動符合角色",
                                        openingLine = "Hello there! Nice to meet you in $universe.",
                                        missions = listOf(
                                            MissionDef("m1", "以英文開場互動"),
                                            MissionDef("m2", "推進場景主要話題")
                                        ),
                                        speechStyle = style,
                                        ttsProvider = ttsProvider,
                                        cloudVoiceId = voiceId.trim(),
                                        nativeAccentTag = accent,
                                        voiceGender = selectedGender ?: VoiceGender.NEUTRAL,
                                        voiceAge = selectedAge ?: VoiceAge.ADULT
                                    )
                                )
                            }) { Text("直接建立") }
                        }
                        TextButton(onClick = onDismiss) { Text("取消") }
                    }
                }
            }
        }
    )
}

@Composable
internal fun SpeakingHelpDialog(
    suggestions: List<SpeakingHelpSuggestion>,
    wasBlankQueryResult: Boolean,
    unfinishedMissions: List<MissionDef>,
    errorMessage: String?,
    isLoading: Boolean,
    onAsk: (String) -> Unit,
    onSpeak: (String) -> Unit,
    onPick: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var query by remember { mutableStateOf("") }
    val focusRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current

    LaunchedEffect(Unit) {
        withFrameNanos { }
        runCatching { focusRequester.requestFocus() }
        keyboardController?.show()
    }

    val submitQuery = {
        if (!isLoading) {
            keyboardController?.hide()
            val normalized = query.trim()
            onAsk(if (normalized.isEmpty()) "" else normalized)
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("🪄 卡詞救星（不中斷劇情）") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    singleLine = true,
                    label = { Text("想講的中文（可留空）") },
                    placeholder = { Text("例如：這家店只收現金") },
                    supportingText = { Text("留空直接按：依目前對話幫你想下一句") },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { submitQuery() }),
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(focusRequester)
                        .testTag("speaking_help_input")
                )
                Button(
                    onClick = { submitQuery() },
                    enabled = !isLoading,
                    modifier = Modifier.testTag("speaking_help_ask_button")
                ) {
                    Text(if (isLoading) "查詢中..." else "幫我想怎麼說")
                }
                if (!errorMessage.isNullOrBlank()) {
                    Text(
                        errorMessage,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.testTag("speaking_help_error")
                    )
                }
                if (wasBlankQueryResult && suggestions.isNotEmpty()) {
                    Surface(
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        shape = MaterialTheme.shapes.small,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            if (unfinishedMissions.isNotEmpty()) {
                                Text(
                                    "💡 試著把對話帶向還沒完成的任務：",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Bold
                                )
                                unfinishedMissions.forEach { mission ->
                                    Text("• ${mission.descriptionZh}", style = MaterialTheme.typography.bodySmall)
                                }
                            } else {
                                Text(
                                    "✅ 任務都完成了，可以繼續自由聊，或結束對話看成績單",
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                        }
                    }
                }
                suggestions.forEach { sug ->
                    ElevatedCard(onClick = { onPick(sug.english) }, modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(sug.english, fontWeight = FontWeight.Bold)
                            Text(sug.noteZh, style = MaterialTheme.typography.bodySmall)
                            TextButton(
                                onClick = { onSpeak(sug.english) },
                                contentPadding = PaddingValues(0.dp),
                                modifier = Modifier.height(28.dp)
                            ) {
                                Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                                Text("試聽發音", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("關閉") } }
    )
}

@Composable
private fun RoleplaySummaryDialog(report: RoleplaySummaryReport, onClose: () -> Unit) {
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("📊 本場對話表現成績單") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (report.totalUserTurns == 0) {
                    Text("這場還沒有對話")
                } else {
                    val rate = report.naturalCount * 100 / report.totalUserTurns
                    Text("開口回合：${report.totalUserTurns} 句 · 道地自然率：$rate%")
                    if (report.registerOnlyCount > 0) {
                        Text("偏正式提醒：${report.registerOnlyCount} 句")
                    }
                    Text("任務進度：${report.completedMissions} / ${report.totalMissions}")
                    if (report.completedMissionNames.isNotEmpty()) {
                        HorizontalDivider()
                        Text("✅ 已完成任務：", fontWeight = FontWeight.Bold)
                        report.completedMissionNames.forEach { name ->
                            Text("• $name", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    if (report.uncompletedMissionNames.isNotEmpty()) {
                        HorizontalDivider()
                        Text("⬜ 未完成任務：", fontWeight = FontWeight.Bold)
                        report.uncompletedMissionNames.forEach { name ->
                            Text("• $name", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    if (report.topRewrites.isNotEmpty()) {
                        HorizontalDivider()
                        Text("重點道地改寫精華：", fontWeight = FontWeight.Bold)
                        report.topRewrites.forEach { (orig, fixed) ->
                            Text("• $orig ➔ $fixed", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        },
        confirmButton = { Button(onClick = onClose) { Text("完成") } }
    )
}
