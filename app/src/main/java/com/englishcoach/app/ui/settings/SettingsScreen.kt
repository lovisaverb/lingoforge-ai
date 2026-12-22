package com.englishcoach.app.ui.settings

import android.content.Intent
import android.speech.tts.TextToSpeech
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.englishcoach.app.core.data.BackupRestoreMode
import com.englishcoach.app.core.llm.CHAT_LLM_PROVIDERS
import com.englishcoach.app.core.llm.GEMINI_HYDROGEN_MODEL
import com.englishcoach.app.core.llm.displayLabel
import com.englishcoach.app.core.llm.validateSingleApiKeyInput
import com.englishcoach.app.core.model.*
import com.englishcoach.app.core.security.CredentialSlotState

internal fun formatConversationModelOptionLabel(provider: ProviderId, modelId: String): String =
    if (provider == ProviderId.GEMINI && modelId.equals(GEMINI_HYDROGEN_MODEL, ignoreCase = true)) {
        "$modelId（較貴）"
    } else {
        modelId
    }

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SettingsRoute(
    controller: SettingsController,
    onExportJsonClicked: () -> Unit,
    onImportJsonClicked: () -> Unit,
    modifier: Modifier = Modifier
) {
    val state by controller.ui.collectAsState()
    val context = LocalContext.current
    val selectedProviderTab = state.selectedProviderTab
    var keyDraft by remember(selectedProviderTab) { mutableStateOf("") }
    var customUrlDraft by remember(state.prefs.customOpenAiBaseUrl) { mutableStateOf(state.prefs.customOpenAiBaseUrl) }
    var providerDropdownExpanded by remember { mutableStateOf(false) }
    var modelDropdownExpanded by remember(selectedProviderTab, state.availableModels) { mutableStateOf(false) }
    var showReplaceKeyDialog by remember(selectedProviderTab) { mutableStateOf(false) }
    var showDeleteKeyDialog by remember(selectedProviderTab) { mutableStateOf(false) }
    val snackbarHostState = remember { SnackbarHostState() }

    DisposableEffect(Unit) {
        onDispose {
            controller.clearPendingKeyChange()
        }
    }

    val pendingKeyChange = state.pendingKeyChange
    LaunchedEffect(pendingKeyChange?.token) {
        val change = pendingKeyChange ?: return@LaunchedEffect
        val result = snackbarHostState.showSnackbar(
            message = change.snackbarMessage,
            actionLabel = "復原",
            duration = SnackbarDuration.Long
        )
        when (result) {
            SnackbarResult.ActionPerformed -> controller.undoKeyChange(change.token)
            SnackbarResult.Dismissed -> controller.clearPendingKeyChange(change.token)
        }
    }

    val currentSlot = state.vaultStates[selectedProviderTab]
    if (showReplaceKeyDialog) {
        val replaceBody = if (currentSlot is CredentialSlotState.Valid) {
            "目前已儲存尾碼 …${currentSlot.apiKey.takeLast(4)} 的金鑰，要換成尾碼 …${keyDraft.trim().takeLast(4)} 的新金鑰嗎？"
        } else {
            "目前已有一把需要重設的金鑰，要換成新的嗎？"
        }
        AlertDialog(
            onDismissRequest = { showReplaceKeyDialog = false },
            title = { Text("取代 ${selectedProviderTab.displayLabel()} 的金鑰？") },
            text = { Text(replaceBody) },
            confirmButton = {
                Button(
                    onClick = {
                        showReplaceKeyDialog = false
                        if (controller.saveApiKey(selectedProviderTab, keyDraft)) {
                            keyDraft = ""
                        }
                    }
                ) { Text("取代") }
            },
            dismissButton = {
                TextButton(onClick = { showReplaceKeyDialog = false }) { Text("取消") }
            }
        )
    }

    if (showDeleteKeyDialog) {
        AlertDialog(
            onDismissRequest = { showDeleteKeyDialog = false },
            title = { Text("刪除 ${selectedProviderTab.displayLabel()} 的金鑰？") },
            text = { Text("刪除後要重新貼上才能使用。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        showDeleteKeyDialog = false
                        controller.deleteApiKey(selectedProviderTab)
                    },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
                ) { Text("刪除") }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteKeyDialog = false }) { Text("取消") }
            }
        )
    }

    val preview = state.pendingImportPreview
    if (preview != null) {
        AlertDialog(
            onDismissRequest = { controller.cancelImportPreview() },
            title = { Text("確認匯入純 JSON 備份") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("版本 v${preview.schemaVersion} · 不含音檔 (${!preview.includesAudioFiles})")
                    Text("角色卡 ${preview.personaCount} 張 · 對話 ${preview.chatSessionCount} 場")
                    Text("考卷 ${preview.examSessionCount} 場 · 錯題閃卡 ${preview.mistakeCardCount} 張")
                    Text("註：新增還原之考題將標為「無本地錄音」；若選合併，同 UUID 之原機錄音仍會保留。", style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Button(
                        onClick = { controller.confirmImport(BackupRestoreMode.MERGE) },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("合併現有資料") }
                    OutlinedButton(
                        onClick = { controller.confirmImport(BackupRestoreMode.REPLACE) },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("完整覆蓋") }
                    TextButton(
                        onClick = { controller.cancelImportPreview() },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("取消") }
                }
            }
        )
    }

    Scaffold(
        modifier = modifier,
        contentWindowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
        topBar = { TopAppBar(title = { Text("設定、金鑰庫與費用帳本", fontWeight = FontWeight.Bold) }) },
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            contentPadding = PaddingValues(bottom = 28.dp)
        ) {
            // Appearance & Font Multiplier
            item {
                ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("外觀與字體縮放（疊加於系統字體比例）", fontWeight = FontWeight.Bold)
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            ThemeMode.entries.forEach { tm ->
                                FilterChip(
                                    selected = state.prefs.themeMode == tm,
                                    onClick = { controller.setThemeMode(tm) },
                                    label = { Text(tm.name) }
                                )
                            }
                        }
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            FontScaleTier.entries.forEach { ft ->
                                FilterChip(
                                    selected = state.prefs.fontScaleTier == ft,
                                    onClick = { controller.setFontScaleTier(ft) },
                                    label = { Text(ft.labelZh) }
                                )
                            }
                        }
                    }
                }
            }

            // LLM Router & Encrypted Key Vault
            item {
                ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("多模型 LLM 與安全金鑰庫", fontWeight = FontWeight.Bold)
                        Text(
                            "硬體保護狀態：${if (state.hardwareBackedDisplay) "TEE/StrongBox" else "標準 Keystore"} · 已停用系統自動雲端備份",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            "提示：若使用 Google AI Pro/Ultra 訂閱附贈的 Cloud 抵用金，請確認 AI Studio API Key 所屬的 GCP 專案已連結該帳單帳戶。",
                            style = MaterialTheme.typography.bodySmall
                        )
                        val providerOrder = remember {
                            listOf(
                                ProviderId.GEMINI,
                                ProviderId.OPENAI,
                                ProviderId.ANTHROPIC,
                                ProviderId.KIMI,
                                ProviderId.DEEPSEEK,
                                ProviderId.XAI,
                                ProviderId.FISH_AUDIO,
                                ProviderId.ELEVENLABS
                            )
                        }
                        val selectedProviderDisplay = buildString {
                            append(selectedProviderTab.displayLabel())
                            if (selectedProviderTab in CHAT_LLM_PROVIDERS) {
                                if (state.vaultStates[selectedProviderTab] is CredentialSlotState.Valid) append(" ✓")
                                if (state.prefs.activeLlmProvider == selectedProviderTab && state.prefs.activeLlmModel.isNotBlank()) {
                                    append("（主力）")
                                }
                            } else {
                                append("（語音）")
                            }
                        }
                        ExposedDropdownMenuBox(
                            expanded = providerDropdownExpanded,
                            onExpandedChange = { providerDropdownExpanded = !providerDropdownExpanded },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            OutlinedTextField(
                                value = selectedProviderDisplay,
                                onValueChange = {},
                                readOnly = true,
                                label = { Text("AI 廠商") },
                                trailingIcon = {
                                    ExposedDropdownMenuDefaults.TrailingIcon(expanded = providerDropdownExpanded)
                                },
                                modifier = Modifier
                                    .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable, enabled = true)
                                    .fillMaxWidth()
                            )
                            ExposedDropdownMenu(
                                expanded = providerDropdownExpanded,
                                onDismissRequest = { providerDropdownExpanded = false }
                            ) {
                                providerOrder.forEach { pid ->
                                    val isChat = pid in CHAT_LLM_PROVIDERS
                                    val hasKey = state.vaultStates[pid] is CredentialSlotState.Valid
                                    val isMain = isChat && state.prefs.activeLlmProvider == pid && state.prefs.activeLlmModel.isNotBlank()
                                    val primaryLabel = buildString {
                                        append(pid.displayLabel())
                                        if (isChat && hasKey) append(" ✓")
                                        if (isMain) append("（主力）")
                                    }
                                    DropdownMenuItem(
                                        text = {
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                                            ) {
                                                Text(primaryLabel, modifier = Modifier.weight(1f))
                                                if (!isChat) {
                                                    Text(
                                                        "語音",
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                                    )
                                                }
                                            }
                                        },
                                        onClick = {
                                            controller.selectProviderTab(pid)
                                            providerDropdownExpanded = false
                                        }
                                    )
                                }
                            }
                        }
                        val slot = state.vaultStates[selectedProviderTab]
                        Text(
                            when (slot) {
                                is CredentialSlotState.Valid -> "狀態：已加密儲存 (尾碼 ...${slot.apiKey.takeLast(4)})"
                                is CredentialSlotState.NeedsReentry -> "⚠ 金鑰需重設：${slot.reason}"
                                else -> "狀態：尚未填入"
                            },
                            style = MaterialTheme.typography.bodySmall
                        )
                        OutlinedTextField(
                            value = keyDraft,
                            onValueChange = { keyDraft = it },
                            label = { Text("輸入 ${selectedProviderTab.displayLabel()} API Key") },
                            visualTransformation = PasswordVisualTransformation(),
                            singleLine = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("settings_key_input")
                        )
                        Button(
                            onClick = {
                                if (keyDraft.trim().isEmpty() || validateSingleApiKeyInput(keyDraft).isFailure) {
                                    controller.saveApiKey(selectedProviderTab, keyDraft)
                                } else if (slot is CredentialSlotState.Valid || slot is CredentialSlotState.NeedsReentry) {
                                    showReplaceKeyDialog = true
                                } else if (controller.saveApiKey(selectedProviderTab, keyDraft)) {
                                    keyDraft = ""
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("加密儲存") }
                        if (slot is CredentialSlotState.Valid || slot is CredentialSlotState.NeedsReentry) {
                            TextButton(
                                onClick = { showDeleteKeyDialog = true },
                                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("刪除這把金鑰")
                            }
                        }
                        if (!state.keySaveMessage.isNullOrBlank()) {
                            Text(
                                state.keySaveMessage!!,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (state.keySaveMessage!!.startsWith("❌")) {
                                    MaterialTheme.colorScheme.error
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                }
                            )
                        }

                        if (selectedProviderTab in CHAT_LLM_PROVIDERS) {
                            if (state.prefs.activeLlmProvider == selectedProviderTab && state.prefs.activeLlmModel.isNotBlank()) {
                                Text(
                                    "✓ 主力對話中：${state.prefs.activeLlmModel}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                            Button(
                                onClick = { controller.testConnectionAndFetchModels(selectedProviderTab) },
                                enabled = !state.isProbing,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(if (state.isProbing) "測試連線與實測模型中..." else "測試連線並取得可用模型")
                            }
                            if (!state.probeStatusMessage.isNullOrBlank()) {
                                Text(state.probeStatusMessage!!, style = MaterialTheme.typography.bodySmall)
                            }

                            val hasModels = state.availableModels.isNotEmpty()
                            val selectedDisplay = when {
                                !hasModels -> "請先按上面的按鈕測試連線"
                                state.prefs.activeLlmProvider == selectedProviderTab &&
                                    state.prefs.activeLlmModel in state.availableModels ->
                                        formatConversationModelOptionLabel(selectedProviderTab, state.prefs.activeLlmModel)
                                else -> "請選擇模型"
                            }
                            ExposedDropdownMenuBox(
                                expanded = modelDropdownExpanded && hasModels && !state.isProbing,
                                onExpandedChange = { wantOpen ->
                                    if (hasModels && !state.isProbing) {
                                        modelDropdownExpanded = wantOpen
                                    }
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                OutlinedTextField(
                                    value = selectedDisplay,
                                    onValueChange = {},
                                    readOnly = true,
                                    enabled = hasModels && !state.isProbing,
                                    label = { Text("對話模型") },
                                    trailingIcon = {
                                        ExposedDropdownMenuDefaults.TrailingIcon(
                                            expanded = modelDropdownExpanded && hasModels && !state.isProbing
                                        )
                                    },
                                    modifier = Modifier
                                        .menuAnchor(
                                            ExposedDropdownMenuAnchorType.PrimaryNotEditable,
                                            enabled = hasModels && !state.isProbing
                                        )
                                        .fillMaxWidth()
                                )
                                ExposedDropdownMenu(
                                    expanded = modelDropdownExpanded && hasModels && !state.isProbing,
                                    onDismissRequest = { modelDropdownExpanded = false }
                                ) {
                                    state.availableModels.forEach { modelId ->
                                        DropdownMenuItem(
                                            text = { Text(formatConversationModelOptionLabel(selectedProviderTab, modelId)) },
                                            onClick = {
                                                controller.selectConversationModel(selectedProviderTab, modelId)
                                                modelDropdownExpanded = false
                                            }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Voice & Privacy Settings
            item {
                ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("語音引擎與隱私設定", fontWeight = FontWeight.Bold)
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            listOf("en-US" to "美式 US", "en-GB" to "英式 UK", "en-AU" to "澳式 AU").forEach { (tag, label) ->
                                FilterChip(
                                    selected = state.prefs.defaultNativeAccentTag == tag,
                                    onClick = { controller.setDefaultTts(state.prefs.defaultTtsProvider, tag, state.prefs.defaultTtsSpeed) },
                                    label = { Text(label) }
                                )
                            }
                        }
                        Text("AI 說話速度", fontWeight = FontWeight.Medium)
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            listOf(
                                1.0f to "正常",
                                0.9f to "慢 0.1",
                                0.8f to "慢 0.2",
                                0.7f to "慢 0.3"
                            ).forEach { (speedVal, label) ->
                                FilterChip(
                                    selected = kotlin.math.abs(state.prefs.defaultTtsSpeed - speedVal) < 0.01f,
                                    onClick = {
                                        controller.setDefaultTts(
                                            state.prefs.defaultTtsProvider,
                                            state.prefs.defaultNativeAccentTag,
                                            speedVal
                                        )
                                    },
                                    label = { Text(label) }
                                )
                            }
                        }
                        Text("本機已安裝英文語音數：${state.installedTtsVoices.size}", style = MaterialTheme.typography.bodySmall)
                        OutlinedButton(
                            onClick = {
                                runCatching { context.startActivity(Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA)) }
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("管理／下載系統離線 TTS 語音包") }
                    }
                }
            }

            // Cost Ledger & Pure JSON Backup
            item {
                ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("用量帳本、錄音儲存與純 JSON 備份", fontWeight = FontWeight.Bold)
                        Text("近 30 日累計 Token：${state.totalTokensThisMonth}")
                        Text(
                            "預估花費：\$${"%.4f".format(state.monthlyCostUsd)} USD" +
                                if (state.hasUnknownCosts) "（含部分未知成本或逾時項目）" else ""
                        )
                        Text("每日預估花費提醒門檻 (Soft Alert)：\$${"%.2f".format(state.prefs.dailySoftAlertUsd)} USD")
                        Text("本機考場錄音佔用：${"%.2f".format(state.examRecordingsSizeMb)} MB")
                        val examAudioAuthorized = state.prefs.isDataAuthorized(state.prefs.examAudioProvider, DataCategory.EXAM_AUDIO) &&
                            state.prefs.isDataAuthorized(state.prefs.activeLlmProvider, DataCategory.EXAM_AUDIO)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                                Text("允許把考試錄音送到雲端評分", style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    "目前轉錄：${state.prefs.examAudioProvider.displayLabel()} · 評分：${state.prefs.activeLlmProvider.displayLabel()}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = examAudioAuthorized,
                                onCheckedChange = { controller.setExamAudioConsent(it) }
                            )
                        }
                        OutlinedButton(
                            onClick = { controller.cleanupCompletedExamAudio() },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("清理已完成考卷之本機錄音")
                        }
                        HorizontalDivider()
                        Column(
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Button(onClick = onExportJsonClicked, modifier = Modifier.fillMaxWidth()) { Text("匯出 JSON 備份") }
                            OutlinedButton(onClick = onImportJsonClicked, modifier = Modifier.fillMaxWidth()) { Text("匯入 JSON 備份") }
                        }
                        if (!state.backupStatusMessage.isNullOrBlank()) {
                            Text(state.backupStatusMessage!!, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }

            // Custom OpenAI-compat endpoint section
            item {
                OutlinedCard(modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("進階：自訂 OpenAI 相容端點 (獨立 Origin 憑證槽)", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                        OutlinedTextField(
                            value = customUrlDraft,
                            onValueChange = { customUrlDraft = it },
                            label = { Text("Base URL (例：https://my-gateway.example.com)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Button(
                            onClick = { controller.setCustomEndpoint(customUrlDraft, false) },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("儲存並綁定 Origin")
                        }
                    }
                }
            }
        }
    }
}
