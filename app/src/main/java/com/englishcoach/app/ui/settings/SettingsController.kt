package com.englishcoach.app.ui.settings

import android.net.Uri
import com.englishcoach.app.AppContainer
import com.englishcoach.app.core.audio.InstalledVoiceOption
import com.englishcoach.app.core.data.BackupPreview
import com.englishcoach.app.core.data.BackupRestoreMode
import com.englishcoach.app.core.llm.CHAT_LLM_PROVIDERS
import com.englishcoach.app.core.llm.PracticeModelProber
import com.englishcoach.app.core.llm.displayLabel
import com.englishcoach.app.core.llm.validateSingleApiKeyInput
import com.englishcoach.app.core.model.*
import com.englishcoach.app.core.security.AppPreferencesStore
import com.englishcoach.app.core.security.AppPreferencesState
import com.englishcoach.app.core.security.CredentialSlotState
import com.englishcoach.app.core.security.CredentialVault
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentLinkedQueue

data class PendingKeyChangeBanner(
    val token: String = newUuid(),
    val provider: ProviderId,
    val snackbarMessage: String
)

class SettingsKeyManager(
    private val vault: CredentialVault,
    private val preferences: AppPreferencesStore,
    private val scope: CoroutineScope
) {
    private data class PendingKeySecret(
        val token: String,
        val provider: ProviderId,
        val previousKey: String
    )

    private val mutex = Mutex()
    private val pendingJobs = ConcurrentLinkedQueue<Job>()

    @Volatile
    private var pendingUndo: PendingKeySecret? = null

    @Volatile
    private var undoEpoch: Long = 0L

    private val _keySaveMessage = MutableStateFlow<String?>(null)
    val keySaveMessage: StateFlow<String?> = _keySaveMessage.asStateFlow()

    private val _pendingKeyChange = MutableStateFlow<PendingKeyChangeBanner?>(null)
    val pendingKeyChange: StateFlow<PendingKeyChangeBanner?> = _pendingKeyChange.asStateFlow()

    private fun consentCategoryFor(provider: ProviderId): DataCategory = when (provider) {
        ProviderId.FISH_AUDIO, ProviderId.ELEVENLABS -> DataCategory.CLOUD_TTS
        else -> DataCategory.CHAT_TEXT
    }

    fun clearKeySaveMessage() {
        _keySaveMessage.value = null
    }

    private fun trackLaunch(block: suspend () -> Unit) {
        val job = scope.launch { block() }
        pendingJobs.add(job)
        job.invokeOnCompletion { pendingJobs.remove(job) }
    }

    internal suspend fun awaitPendingOperations() {
        while (true) {
            val job = pendingJobs.peek() ?: break
            job.join()
        }
    }

    fun saveApiKey(provider: ProviderId, rawKey: String): Boolean {
        if (rawKey.trim().isEmpty()) {
            _keySaveMessage.value = "❌ 請先輸入金鑰"
            return false
        }
        val check = validateSingleApiKeyInput(rawKey)
        if (check.isFailure) {
            _keySaveMessage.value = "❌ ${check.exceptionOrNull()?.message ?: "金鑰格式不正確"}"
            return false
        }
        val cleaned = check.getOrThrow()
        _keySaveMessage.value = null
        val targetEpoch = ++undoEpoch
        pendingUndo = null
        _pendingKeyChange.value = null
        trackLaunch {
            mutex.withLock {
                val previousSlot = vault.getSlotState(provider)
                vault.saveKey(provider, cleaned)
                preferences.setDataCategoryConsent(provider, consentCategoryFor(provider), true)
                if (previousSlot is CredentialSlotState.Valid && undoEpoch == targetEpoch) {
                    val token = newUuid()
                    pendingUndo = PendingKeySecret(token, provider, previousSlot.apiKey)
                    _pendingKeyChange.value = PendingKeyChangeBanner(
                        token = token,
                        provider = provider,
                        snackbarMessage = "已換成新的 ${provider.displayLabel()} 金鑰"
                    )
                }
            }
        }
        return true
    }

    fun deleteApiKey(provider: ProviderId) {
        val targetEpoch = ++undoEpoch
        pendingUndo = null
        _pendingKeyChange.value = null
        trackLaunch {
            mutex.withLock {
                val previousSlot = vault.getSlotState(provider)
                vault.clearKey(provider)
                val msg = "已刪除 ${provider.displayLabel()} 金鑰"
                _keySaveMessage.value = msg
                if (previousSlot is CredentialSlotState.Valid && undoEpoch == targetEpoch) {
                    val token = newUuid()
                    pendingUndo = PendingKeySecret(token, provider, previousSlot.apiKey)
                    _pendingKeyChange.value = PendingKeyChangeBanner(
                        token = token,
                        provider = provider,
                        snackbarMessage = msg
                    )
                }
            }
        }
    }

    fun undoKeyChange(token: String? = null) {
        trackLaunch {
            mutex.withLock {
                val secret = pendingUndo ?: return@withLock
                if (token != null && secret.token != token) return@withLock
                pendingUndo = null
                _pendingKeyChange.value = null
                _keySaveMessage.value = null
                vault.saveKey(secret.provider, secret.previousKey)
                preferences.setDataCategoryConsent(secret.provider, consentCategoryFor(secret.provider), true)
            }
        }
    }

    fun clearPendingKeyChange(token: String? = null) {
        val current = pendingUndo
        if (token == null) {
            undoEpoch++
            pendingUndo = null
            _pendingKeyChange.value = null
        } else if (current?.token == token) {
            pendingUndo = null
            _pendingKeyChange.value = null
        }
    }
}

data class SettingsUiState(
    val prefs: AppPreferencesState = AppPreferencesState(),
    val selectedProviderTab: ProviderId = ProviderId.GEMINI,
    val vaultStates: Map<ProviderId, CredentialSlotState> = emptyMap(),
    val hardwareBackedDisplay: Boolean = false,
    val availableModels: List<String> = emptyList(),
    val probedModelsByProvider: Map<ProviderId, List<String>> = emptyMap(),
    val probeStatusByProvider: Map<ProviderId, String> = emptyMap(),
    val installedTtsVoices: List<InstalledVoiceOption> = emptyList(),
    val nativeTtsReady: Boolean = false,
    val monthlyCostUsd: Double = 0.0,
    val hasUnknownCosts: Boolean = false,
    val totalTokensThisMonth: Int = 0,
    val examRecordingsSizeMb: Double = 0.0,
    val probeStatusMessage: String? = null,
    val keySaveMessage: String? = null,
    val isProbing: Boolean = false,
    val pendingImportJson: String? = null,
    val pendingImportPreview: BackupPreview? = null,
    val backupStatusMessage: String? = null,
    val pendingKeyChange: PendingKeyChangeBanner? = null
)

class SettingsController(private val container: AppContainer) {
    private val keyManager = SettingsKeyManager(
        vault = container.vault,
        preferences = container.preferences,
        scope = container.appScope
    )
    private val _ui = MutableStateFlow(SettingsUiState(hardwareBackedDisplay = container.vault.isHardwareBackedDisplayOnly))
    val ui: StateFlow<SettingsUiState> = _ui.asStateFlow()
    private var tabInitialized = false

    init {
        container.appScope.launch {
            keyManager.keySaveMessage.collect { msg ->
                _ui.update { it.copy(keySaveMessage = msg) }
            }
        }
        container.appScope.launch {
            keyManager.pendingKeyChange.collect { change ->
                _ui.update { it.copy(pendingKeyChange = change) }
            }
        }
        container.appScope.launch {
            container.preferences.stateFlow.collect { prefs ->
                _ui.update { cur ->
                    val nextTab = if (!tabInitialized) {
                        tabInitialized = true
                        prefs.activeLlmProvider
                    } else {
                        cur.selectedProviderTab
                    }
                    cur.copy(
                        prefs = prefs,
                        selectedProviderTab = nextTab,
                        availableModels = cur.probedModelsByProvider[nextTab].orEmpty(),
                        probeStatusMessage = cur.probeStatusByProvider[nextTab] ?: cur.probeStatusMessage
                    )
                }
            }
        }
        container.appScope.launch {
            container.vault.observeAllStates().collect { slots ->
                _ui.update { it.copy(vaultStates = slots) }
            }
        }
        refreshStats()
        refreshNativeVoices()
    }

    fun selectProviderTab(provider: ProviderId) {
        tabInitialized = true
        keyManager.clearKeySaveMessage()
        _ui.update { cur ->
            cur.copy(
                selectedProviderTab = provider,
                availableModels = cur.probedModelsByProvider[provider].orEmpty(),
                probeStatusMessage = cur.probeStatusByProvider[provider],
                keySaveMessage = null
            )
        }
    }

    fun refreshStats() {
        container.appScope.launch {
            val entries = container.store.listUsageEntries()
            val monthStart = container.clock.nowEpochMs() - 30L * 24L * 60L * 60L * 1000L
            val recent = entries.filter { it.createdAtEpochMs >= monthStart }
            val cost = recent.mapNotNull { it.estimatedCostUsd }.sum()
            val unknown = recent.any { it.costUnknown }
            val tokens = recent.sumOf { (it.inputTokens ?: 0) + (it.outputTokens ?: 0) + (it.thinkingTokens ?: 0) }
            val gen = container.store.getGlobalDbGeneration()
            val dirBytes = container.reconciler.generationDir(gen).listFiles()?.sumOf { it.length() } ?: 0L
            _ui.update {
                it.copy(
                    monthlyCostUsd = cost,
                    hasUnknownCosts = unknown,
                    totalTokensThisMonth = tokens,
                    examRecordingsSizeMb = dirBytes / (1024.0 * 1024.0)
                )
            }
        }
    }

    fun refreshNativeVoices() {
        container.ttsManager.initializeNativeTts { voices, ready ->
            _ui.update { it.copy(installedTtsVoices = voices, nativeTtsReady = ready) }
        }
    }

    fun setThemeMode(mode: ThemeMode) {
        container.appScope.launch { container.preferences.setThemeMode(mode) }
    }

    fun setFontScaleTier(tier: FontScaleTier) {
        container.appScope.launch { container.preferences.setFontScaleTier(tier) }
    }

    fun saveApiKey(provider: ProviderId, rawKey: String): Boolean {
        val ok = keyManager.saveApiKey(provider, rawKey)
        _ui.update {
            it.copy(
                keySaveMessage = keyManager.keySaveMessage.value,
                pendingKeyChange = keyManager.pendingKeyChange.value
            )
        }
        return ok
    }

    fun deleteApiKey(provider: ProviderId) {
        keyManager.deleteApiKey(provider)
    }

    fun undoKeyChange(token: String? = null) {
        keyManager.undoKeyChange(token)
    }

    fun clearPendingKeyChange(token: String? = null) {
        keyManager.clearPendingKeyChange(token)
        _ui.update { it.copy(pendingKeyChange = keyManager.pendingKeyChange.value) }
    }

    fun setActiveLlm(provider: ProviderId, model: String) {
        container.appScope.launch { container.preferences.setActiveLlm(provider, model) }
    }

    fun selectConversationModel(provider: ProviderId, model: String) {
        container.appScope.launch {
            val prefs = container.preferences.current()
            container.preferences.setActiveLlm(provider, model)
            if (provider == ProviderId.GEMINI) {
                val probed = _ui.value.probedModelsByProvider[ProviderId.GEMINI].orEmpty()
                if (prefs.examAudioModel.isBlank() || (probed.isNotEmpty() && prefs.examAudioModel !in probed)) {
                    container.preferences.setExamAudioTranscription(ProviderId.GEMINI, model)
                }
            }
        }
    }

    fun setExamAudioProvider(provider: ProviderId, model: String) {
        container.appScope.launch { container.preferences.setExamAudioTranscription(provider, model) }
    }

    fun setDataConsent(provider: ProviderId, category: DataCategory, granted: Boolean) {
        container.appScope.launch { container.preferences.setDataCategoryConsent(provider, category, granted) }
    }

    fun setExamAudioConsent(granted: Boolean) {
        container.appScope.launch {
            val prefs = container.preferences.current()
            if (granted) {
                container.preferences.setDataCategoryConsent(prefs.examAudioProvider, DataCategory.EXAM_AUDIO, true)
                container.preferences.setDataCategoryConsent(prefs.activeLlmProvider, DataCategory.EXAM_AUDIO, true)
            } else {
                ProviderId.entries.forEach { pid ->
                    container.preferences.setDataCategoryConsent(pid, DataCategory.EXAM_AUDIO, false)
                }
            }
        }
    }

    fun setCustomEndpoint(baseUrl: String, allowCleartext: Boolean) {
        container.appScope.launch { container.preferences.setCustomEndpoint(baseUrl, allowCleartext) }
    }

    fun setDefaultTts(provider: TtsProvider, accentTag: String, speed: Float) {
        container.appScope.launch { container.preferences.setDefaultTts(provider, accentTag, speed) }
    }

    fun setSttAutoSend(enabled: Boolean) {
        container.appScope.launch { container.preferences.setSttAutoSend(enabled) }
    }

    fun setCloudSttConsent(consented: Boolean) {
        container.appScope.launch { container.preferences.setCloudSystemSttConsented(consented) }
    }

    fun setDailySoftAlertUsd(usd: Double) {
        container.appScope.launch { container.preferences.setDailySoftAlertUsd(usd) }
    }

    fun testConnectionAndFetchModels(providerTab: ProviderId = _ui.value.selectedProviderTab) {
        if (providerTab !in CHAT_LLM_PROVIDERS) return
        container.appScope.launch {
            val key = (container.vault.getSlotState(providerTab) as? CredentialSlotState.Valid)?.apiKey
            if (key == null) {
                val msg = "❌ 請先輸入並加密儲存 ${providerTab.displayLabel()} API Key"
                _ui.update { cur ->
                    val nextMsgs = cur.probeStatusByProvider + (providerTab to msg)
                    cur.copy(
                        probeStatusByProvider = nextMsgs,
                        probeStatusMessage = if (cur.selectedProviderTab == providerTab) msg else cur.probeStatusMessage
                    )
                }
                return@launch
            }

            val prefs = container.preferences.current()
            if (!prefs.isDataAuthorized(providerTab, DataCategory.CHAT_TEXT)) {
                container.preferences.setDataCategoryConsent(providerTab, DataCategory.CHAT_TEXT, true)
            }

            _ui.update {
                it.copy(
                    isProbing = true,
                    probeStatusMessage = "正在連線 ${providerTab.displayLabel()} 並實測可用模型..."
                )
            }

            val provider = container.providerFor(providerTab)
            val outcome = PracticeModelProber(container.executor).probeAvailableModels(
                provider = provider,
                apiKey = key,
                currentActiveProvider = prefs.activeLlmProvider,
                currentActiveModel = prefs.activeLlmModel,
                currentExamAudioModel = prefs.examAudioModel
            )

            outcome.autoSelectedModel?.let { chosen ->
                container.preferences.setActiveLlm(providerTab, chosen)
            }
            outcome.syncGeminiExamAudioModel?.let { examModel ->
                container.preferences.setExamAudioTranscription(ProviderId.GEMINI, examModel)
            }

            _ui.update { cur ->
                val nextModels = cur.probedModelsByProvider + (providerTab to outcome.availableModels)
                val nextMsgs = cur.probeStatusByProvider + (providerTab to outcome.statusMessageZh)
                cur.copy(
                    isProbing = false,
                    probedModelsByProvider = nextModels,
                    probeStatusByProvider = nextMsgs,
                    availableModels = if (cur.selectedProviderTab == providerTab) outcome.availableModels else cur.availableModels,
                    probeStatusMessage = if (cur.selectedProviderTab == providerTab) outcome.statusMessageZh else cur.probeStatusMessage
                )
            }
            refreshStats()
        }
    }

    fun cleanupCompletedExamAudio() {
        container.appScope.launch {
            val gen = container.store.getGlobalDbGeneration()
            container.reconciler.enforceRetentionPolicy(gen, maxCompletedSessions = 0, maxBytes = 0L)
            refreshStats()
            _ui.update { it.copy(backupStatusMessage = "已完成歷史考卷錄音清理") }
        }
    }

    fun exportBackupToUri(uri: Uri) {
        container.appScope.launch {
            runCatching {
                val jsonStr = container.backupManager.exportPureJson()
                container.context.contentResolver.openOutputStream(uri)?.use { out ->
                    out.write(jsonStr.toByteArray(Charsets.UTF_8))
                } ?: error("無法開啟匯出檔案")
            }.onSuccess {
                _ui.update { it.copy(backupStatusMessage = "✅ 純 JSON 備份已成功匯出（不含 API Key 與錄音檔）") }
            }.onFailure { err ->
                _ui.update { it.copy(backupStatusMessage = "❌ 匯出失敗：${err.message}") }
            }
        }
    }

    fun stageImportFromUri(uri: Uri) {
        container.appScope.launch {
            runCatching {
                val raw = container.context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                    ?: error("無法讀取檔案")
                val (preview, _) = container.backupManager.parseAndValidate(raw)
                raw to preview
            }.onSuccess { (raw, preview) ->
                _ui.update { it.copy(pendingImportJson = raw, pendingImportPreview = preview) }
            }.onFailure { err ->
                _ui.update { it.copy(backupStatusMessage = "❌ 備份驗證失敗：${err.message}") }
            }
        }
    }

    fun confirmImport(mode: BackupRestoreMode) {
        val raw = _ui.value.pendingImportJson ?: return
        container.appScope.launch {
            runCatching {
                val (_, payload) = container.backupManager.parseAndValidate(raw)
                container.backupManager.importValidated(payload, mode)
            }.onSuccess { gen ->
                val personaCount = container.store.listPersonas().size
                val baseMsg = "✅ 備份匯入完成 (${mode.name}, gen=$gen)"
                val finalMsg = if (personaCount > com.englishcoach.app.ui.roleplay.MAX_PERSONAS) {
                    "$baseMsg · 目前有 $personaCount 個角色，超過 ${com.englishcoach.app.ui.roleplay.MAX_PERSONAS} 個上限，要新增前請先刪除"
                } else {
                    baseMsg
                }
                _ui.update {
                    it.copy(
                        pendingImportJson = null,
                        pendingImportPreview = null,
                        backupStatusMessage = finalMsg
                    )
                }
                refreshStats()
            }.onFailure { err ->
                _ui.update {
                    it.copy(
                        pendingImportJson = null,
                        pendingImportPreview = null,
                        backupStatusMessage = "❌ 匯入中止（零殘留寫入）：${err.message}"
                    )
                }
            }
        }
    }

    fun cancelImportPreview() {
        _ui.update { it.copy(pendingImportJson = null, pendingImportPreview = null) }
    }
}
