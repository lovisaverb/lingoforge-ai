package com.englishcoach.app.ui.roleplay

import com.englishcoach.app.AppContainer
import com.englishcoach.app.core.audio.CoachTtsSpeaker
import com.englishcoach.app.core.audio.CoordinatorEvent
import com.englishcoach.app.core.data.CoachStore
import com.englishcoach.app.core.security.AppPreferencesState
import com.englishcoach.app.core.domain.DiffSegment
import com.englishcoach.app.core.domain.RoleplaySubmitResult
import com.englishcoach.app.core.domain.SpeakingHelpSuggestion
import com.englishcoach.app.core.domain.TextDiffEngine
import com.englishcoach.app.core.domain.isSameNormalizedSentence
import com.englishcoach.app.core.llm.LlmResult
import com.englishcoach.app.core.model.*
import com.englishcoach.app.core.security.CredentialSlotState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json

const val MAX_PERSONAS = 7

internal suspend fun speakWithPersonaSettings(
    speaker: CoachTtsSpeaker,
    persona: PersonaCard,
    prefs: AppPreferencesState,
    text: String,
    onFallbackNotice: (String) -> Unit = {}
) {
    speaker.speak(
        text = text,
        ttsProvider = persona.ttsProvider,
        voiceId = persona.cloudVoiceId,
        nativeAccentTag = persona.nativeAccentTag,
        speed = prefs.defaultTtsSpeed,
        voiceGender = persona.voiceGender,
        voiceAge = persona.voiceAge,
        onFallbackNotice = onFallbackNotice
    )
}

internal suspend fun canCreateMorePersonas(store: CoachStore): Boolean =
    store.listPersonas().size < MAX_PERSONAS

internal suspend fun deletePersonaCascade(store: CoachStore, personaUuid: String) {
    store.runInTransaction {
        store.listChatSessions()
            .filter { it.personaUuid == personaUuid }
            .forEach { sess -> store.deleteChatSession(sess.uuid) }
        store.deletePersona(personaUuid)
    }
}

internal suspend fun buildRoleplaySummaryFromStore(
    store: CoachStore,
    persona: PersonaCard,
    session: ChatSession,
    json: Json = Json { ignoreUnknownKeys = true }
): Pair<ChatSession, RoleplaySummaryReport> {
    val reloadedSession = store.getChatSession(session.uuid) ?: session
    val dbMessages = store.listChatMessages(session.uuid)
    val userMsgs = dbMessages.filter { it.isUser }
    val evals = userMsgs.map { msg ->
        msg to msg.evaluationJson?.let { raw ->
            runCatching { json.decodeFromString<TurnEvaluation>(raw) }.getOrNull()
        }
    }
    val registerOnly = evals.count { (_, ev) -> ev?.isRegisterOnlyUnnatural() == true }
    val natural = evals.count { (_, ev) ->
        ev?.status == EvalStatus.NATURAL || ev?.isRegisterOnlyUnnatural() == true
    }
    val completedIds = reloadedSession.completedMissionIds.toSet()
    val completedNames = persona.missions.filter { it.id in completedIds }.map { it.descriptionZh }
    val uncompletedNames = persona.missions.filter { it.id !in completedIds }.map { it.descriptionZh }
    val rewrites = evals.mapNotNull { (msg, ev) ->
        if (ev != null && ev.correctedText.isNotBlank() && !isSameNormalizedSentence(ev.correctedText, msg.text)) {
            msg.text to ev.correctedText
        } else null
    }.take(3)
    return reloadedSession to RoleplaySummaryReport(
        totalUserTurns = userMsgs.size,
        naturalCount = natural,
        registerOnlyCount = registerOnly,
        completedMissions = completedNames.size,
        totalMissions = persona.missions.size,
        completedMissionNames = completedNames,
        uncompletedMissionNames = uncompletedNames,
        topRewrites = rewrites
    )
}

data class ChatBubbleUi(
    val message: ChatMessage,
    val evaluation: TurnEvaluation?,
    val diffs: List<DiffSegment>
)

data class RoleplaySummaryReport(
    val totalUserTurns: Int,
    val naturalCount: Int,
    val registerOnlyCount: Int = 0,
    val completedMissions: Int,
    val totalMissions: Int,
    val completedMissionNames: List<String> = emptyList(),
    val uncompletedMissionNames: List<String> = emptyList(),
    val topRewrites: List<Pair<String, String>>
)

data class RoleplayUiState(
    val personas: List<PersonaCard> = emptyList(),
    val activePersona: PersonaCard? = null,
    val activeSession: ChatSession? = null,
    val messages: List<ChatBubbleUi> = emptyList(),
    val inputText: String = "",
    val isSending: Boolean = false,
    val immersiveMode: Boolean = false,
    val showBuilderSheet: Boolean = false,
    val editingPersona: PersonaCard? = null,
    val isGeneratingPersona: Boolean = false,
    val pendingDeletePersona: PersonaCard? = null,
    val showSpeakingHelpSheet: Boolean = false,
    val helpSuggestions: List<SpeakingHelpSuggestion> = emptyList(),
    val helpWasBlankQuery: Boolean = false,
    val helpUnfinishedMissions: List<MissionDef> = emptyList(),
    val helpErrorMessage: String? = null,
    val isLoadingHelp: Boolean = false,
    val switchOfferProviders: List<ProviderId> = emptyList(),
    val pendingSwitchError: String? = null,
    val summaryReport: RoleplaySummaryReport? = null,
    val retryingEvalMessageIds: Set<String> = emptySet(),
    val statusBanner: String? = null
)

class RoleplayController(private val container: AppContainer) {
    private val json = Json { ignoreUnknownKeys = true }
    private val _ui = MutableStateFlow(RoleplayUiState())
    val ui: StateFlow<RoleplayUiState> = _ui.asStateFlow()

    init {
        refreshPersonas()
    }

    fun refreshPersonas() {
        container.appScope.launch {
            val list = container.store.listPersonas()
            _ui.update { it.copy(personas = list) }
        }
    }

    fun openPersonaChat(persona: PersonaCard) {
        container.appScope.launch {
            val existing = container.store.listChatSessions().firstOrNull { it.personaUuid == persona.uuid }
            val session = existing ?: ChatSession(
                personaUuid = persona.uuid,
                title = persona.title
            ).also { s ->
                container.store.runInTransaction {
                    container.store.upsertChatSession(s)
                    container.store.upsertChatMessage(
                        ChatMessage(
                            sessionUuid = s.uuid,
                            isUser = false,
                            text = persona.openingLine,
                            createdAtEpochMs = container.clock.nowEpochMs()
                        )
                    )
                }
            }
            val msgs = container.store.listChatMessages(session.uuid).map { toBubble(it) }
            _ui.update {
                it.copy(
                    activePersona = persona,
                    activeSession = session,
                    messages = msgs,
                    immersiveMode = session.immersiveEvalMode,
                    statusBanner = null
                )
            }
            if (!persona.isBuiltIn && persona.voiceGender == VoiceGender.NEUTRAL && persona.voiceAge == VoiceAge.ADULT) {
                launchLazyVoiceInferenceIfNeeded(persona)
            }
        }
    }

    private fun launchLazyVoiceInferenceIfNeeded(persona: PersonaCard) {
        container.appScope.launch {
            if (container.store.isPersonaVoiceInferred(persona.uuid)) return@launch
            val prefs = container.preferences.current()
            val pid = prefs.activeLlmProvider
            val model = prefs.activeLlmModel
            val key = (container.vault.getSlotState(pid) as? CredentialSlotState.Valid)?.apiKey
            if (key == null || model.isBlank()) return@launch

            container.store.markPersonaVoiceInferred(persona.uuid)
            val inferred = container.roleplayEngine.inferPersonaVoiceProfile(
                aiRole = persona.aiRole,
                loreContext = persona.loreContext,
                provider = container.providerFor(pid),
                modelId = model,
                apiKey = key
            ) ?: return@launch

            val updated = (container.store.getPersona(persona.uuid) ?: return@launch).let { latest ->
                if (latest.voiceGender != VoiceGender.NEUTRAL || latest.voiceAge != VoiceAge.ADULT) {
                    return@launch
                }
                latest.copy(
                    voiceGender = inferred.first,
                    voiceAge = inferred.second,
                    updatedAtEpochMs = container.clock.nowEpochMs()
                )
            }
            container.store.upsertPersona(updated)
            val refreshed = container.store.listPersonas()
            _ui.update { state ->
                state.copy(
                    personas = refreshed,
                    activePersona = if (state.activePersona?.uuid == updated.uuid) updated else state.activePersona
                )
            }
        }
    }

    fun startFreshSession(persona: PersonaCard) {
        container.appScope.launch {
            val session = ChatSession(personaUuid = persona.uuid, title = persona.title)
            container.store.runInTransaction {
                container.store.upsertChatSession(session)
                container.store.upsertChatMessage(
                    ChatMessage(
                        sessionUuid = session.uuid,
                        isUser = false,
                        text = persona.openingLine,
                        createdAtEpochMs = container.clock.nowEpochMs()
                    )
                )
            }
            val msgs = container.store.listChatMessages(session.uuid).map { toBubble(it) }
            _ui.update { it.copy(activeSession = session, messages = msgs) }
        }
    }

    fun closeChat() {
        container.coordinator.dispatch(CoordinatorEvent.StopPlaybackOnly)
        _ui.update { it.copy(activePersona = null, activeSession = null, messages = emptyList(), summaryReport = null) }
    }

    fun onInputTextChanged(newText: String) {
        // Typing stops TTS playback ONLY; never opens mic!
        container.coordinator.dispatch(CoordinatorEvent.StopPlaybackOnly)
        _ui.update { it.copy(inputText = newText) }
    }

    fun toggleImmersiveMode() {
        val sess = _ui.value.activeSession ?: return
        val next = !_ui.value.immersiveMode
        _ui.update { it.copy(immersiveMode = next) }
        container.appScope.launch {
            val updated = sess.copy(immersiveEvalMode = next, updatedAtEpochMs = container.clock.nowEpochMs())
            container.store.upsertChatSession(updated)
            _ui.update { it.copy(activeSession = updated) }
        }
    }

    fun speakMessage(text: String) {
        val persona = _ui.value.activePersona ?: return
        container.appScope.launch {
            val prefs = container.preferences.current()
            speakWithPersonaSettings(
                speaker = container.ttsManager,
                persona = persona,
                prefs = prefs,
                text = text,
                onFallbackNotice = { notice -> _ui.update { it.copy(statusBanner = notice) } }
            )
        }
    }

    fun sendUserText(overrideProvider: ProviderId? = null) {
        val state = _ui.value
        val text = state.inputText.trim()
        val persona = state.activePersona ?: return
        val session = state.activeSession ?: return
        if (text.isBlank() || state.isSending) return

        container.appScope.launch {
            val prefs = container.preferences.current()
            val pid = overrideProvider ?: prefs.activeLlmProvider
            val model = prefs.activeLlmModel
            val slot = container.vault.getSlotState(pid)
            val apiKey = (slot as? CredentialSlotState.Valid)?.apiKey
            if (apiKey == null) {
                _ui.update { it.copy(statusBanner = "請先於「設定」頁面填入並授權 ${pid.name} API Key") }
                return@launch
            }
            if (model.isBlank()) {
                _ui.update { it.copy(statusBanner = com.englishcoach.app.core.llm.MISSING_MODEL_PROMPT_ZH) }
                return@launch
            }
            if (!prefs.isDataAuthorized(pid, DataCategory.CHAT_TEXT)) {
                container.preferences.setDataCategoryConsent(pid, DataCategory.CHAT_TEXT, true)
            }

            val draftText = text
            val nowMs = container.clock.nowEpochMs()
            val optimisticUser = ChatMessage(
                uuid = "optimistic_user",
                sessionUuid = session.uuid,
                isUser = true,
                text = draftText,
                inputSource = InputSource.KEYBOARD,
                createdAtEpochMs = nowMs
            )
            val optimisticAi = ChatMessage(
                uuid = "optimistic_ai_pending",
                sessionUuid = session.uuid,
                isUser = false,
                text = "…",
                createdAtEpochMs = nowMs + 1
            )
            _ui.update {
                it.copy(
                    isSending = true,
                    inputText = "",
                    messages = it.messages + toBubble(optimisticUser) + toBubble(optimisticAi),
                    pendingSwitchError = null,
                    statusBanner = null
                )
            }
            val result = container.roleplayEngine.submitUserTurn(
                session = session,
                persona = persona,
                userText = draftText,
                inputSource = InputSource.KEYBOARD,
                userEditedTranscript = false,
                provider = container.providerFor(pid),
                modelId = model,
                apiKey = apiKey
            )

            when (result) {
                is RoleplaySubmitResult.Success -> {
                    val reloadedSession = container.store.getChatSession(session.uuid) ?: session
                    val refreshedMsgs = container.store.listChatMessages(session.uuid).map { toBubble(it) }
                    _ui.update {
                        it.copy(
                            activeSession = reloadedSession,
                            messages = refreshedMsgs,
                            inputText = "",
                            isSending = false
                        )
                    }
                    speakMessage(result.aiMessage.text)
                }
                is RoleplaySubmitResult.ProviderError -> {
                    val others = listOtherValidLlmProviders(pid)
                    val dbMsgs = container.store.listChatMessages(session.uuid).map { toBubble(it) }
                    _ui.update {
                        it.copy(
                            messages = dbMsgs,
                            inputText = if (it.inputText.isBlank()) draftText else it.inputText,
                            isSending = false,
                            pendingSwitchError = result.messageZh,
                            switchOfferProviders = if (result.canOfferProviderSwitch) others else emptyList(),
                            statusBanner = result.messageZh
                        )
                    }
                }
            }
        }
    }

    fun switchProviderAndRetry(fallback: ProviderId) {
        container.appScope.launch {
            container.preferences.setDataCategoryConsent(fallback, DataCategory.CHAT_TEXT, true)
            _ui.update { it.copy(pendingSwitchError = null, switchOfferProviders = emptyList()) }
            sendUserText(overrideProvider = fallback)
        }
    }

    fun dismissSwitchDialog() {
        _ui.update { it.copy(pendingSwitchError = null, switchOfferProviders = emptyList()) }
    }

    fun retryMessageEvaluation(messageUuid: String) {
        val state = _ui.value
        val persona = state.activePersona ?: return
        val session = state.activeSession ?: return
        if (messageUuid in state.retryingEvalMessageIds) return
        val targetMsg = state.messages
            .firstOrNull { it.message.uuid == messageUuid && it.message.isUser && it.message.evalRetryAvailable }
            ?.message ?: return

        _ui.update { it.copy(retryingEvalMessageIds = it.retryingEvalMessageIds + messageUuid, statusBanner = null) }
        container.appScope.launch {
            try {
                val prefs = container.preferences.current()
                val pid = prefs.activeLlmProvider
                val model = prefs.activeLlmModel
                val apiKey = (container.vault.getSlotState(pid) as? CredentialSlotState.Valid)?.apiKey
                if (apiKey == null) {
                    _ui.update {
                        it.copy(
                            retryingEvalMessageIds = it.retryingEvalMessageIds - messageUuid,
                            statusBanner = "請先於「設定」頁面填入並授權 ${pid.name} API Key"
                        )
                    }
                    return@launch
                }
                if (model.isBlank()) {
                    _ui.update {
                        it.copy(
                            retryingEvalMessageIds = it.retryingEvalMessageIds - messageUuid,
                            statusBanner = com.englishcoach.app.core.llm.MISSING_MODEL_PROMPT_ZH
                        )
                    }
                    return@launch
                }
                if (!prefs.isDataAuthorized(pid, DataCategory.CHAT_TEXT)) {
                    container.preferences.setDataCategoryConsent(pid, DataCategory.CHAT_TEXT, true)
                }
                container.roleplayEngine.retryMessageEvaluation(
                    session = session,
                    persona = persona,
                    userMessage = targetMsg,
                    provider = container.providerFor(pid),
                    modelId = model,
                    apiKey = apiKey
                )
                val dbMsgs = container.store.listChatMessages(session.uuid).map { toBubble(it) }
                _ui.update {
                    it.copy(
                        messages = dbMsgs,
                        retryingEvalMessageIds = it.retryingEvalMessageIds - messageUuid
                    )
                }
            } catch (t: Throwable) {
                val dbMsgs = runCatching {
                    container.store.listChatMessages(session.uuid).map { toBubble(it) }
                }.getOrDefault(_ui.value.messages)
                _ui.update {
                    it.copy(
                        messages = dbMsgs,
                        retryingEvalMessageIds = it.retryingEvalMessageIds - messageUuid,
                        statusBanner = "重新批改發生異常：${t.message ?: "未知錯誤"}"
                    )
                }
            }
        }
    }

    fun openSpeakingHelp() {
        _ui.update {
            it.copy(
                showSpeakingHelpSheet = true,
                helpSuggestions = emptyList(),
                helpWasBlankQuery = false,
                helpUnfinishedMissions = emptyList(),
                helpErrorMessage = null
            )
        }
    }

    fun closeSpeakingHelp() {
        _ui.update { it.copy(showSpeakingHelpSheet = false, helpErrorMessage = null) }
    }

    fun requestSpeakingHelp(chineseQuery: String) {
        val stateSnapshot = _ui.value
        val persona = stateSnapshot.activePersona ?: return
        val trimmedQuery = chineseQuery.trim()
        val isBlankQuery = trimmedQuery.isEmpty()
        val completedIds = stateSnapshot.activeSession?.completedMissionIds.orEmpty().toSet()
        val unfinishedMissions = persona.missions.filter { it.id !in completedIds }
        _ui.update { it.copy(helpErrorMessage = null) }
        container.appScope.launch {
            val prefs = container.preferences.current()
            val pid = prefs.activeLlmProvider
            val key = (container.vault.getSlotState(pid) as? CredentialSlotState.Valid)?.apiKey
            if (key == null) {
                _ui.update { it.copy(helpErrorMessage = "請先設定 ${pid.name} API Key") }
                return@launch
            }
            if (prefs.activeLlmModel.isBlank()) {
                _ui.update { it.copy(helpErrorMessage = com.englishcoach.app.core.llm.MISSING_MODEL_PROMPT_ZH) }
                return@launch
            }
            if (!prefs.isDataAuthorized(pid, DataCategory.CHAT_TEXT)) {
                container.preferences.setDataCategoryConsent(pid, DataCategory.CHAT_TEXT, true)
            }
            _ui.update { it.copy(isLoadingHelp = true, helpErrorMessage = null) }
            val recent = _ui.value.messages.map { it.message }
            val res = container.roleplayEngine.askSpeakingHelp(
                persona = persona,
                recentDialogue = recent,
                chineseQuery = trimmedQuery,
                provider = container.providerFor(pid),
                modelId = prefs.activeLlmModel,
                apiKey = key,
                unfinishedMissions = unfinishedMissions
            )
            when (res) {
                is LlmResult.Ok -> _ui.update {
                    it.copy(
                        isLoadingHelp = false,
                        helpSuggestions = res.value,
                        helpWasBlankQuery = isBlankQuery,
                        helpUnfinishedMissions = if (isBlankQuery) unfinishedMissions else emptyList(),
                        helpErrorMessage = null
                    )
                }
                is LlmResult.OutcomeUnknown -> _ui.update {
                    it.copy(
                        isLoadingHelp = false,
                        helpErrorMessage = "等待 AI 回應逾時，請再按一次"
                    )
                }
                else -> _ui.update {
                    it.copy(
                        isLoadingHelp = false,
                        helpErrorMessage = "卡詞救星取得失敗，請檢查連線或金鑰"
                    )
                }
            }
        }
    }

    fun insertHelpSuggestion(english: String) {
        _ui.update {
            it.copy(
                inputText = english,
                showSpeakingHelpSheet = false,
                helpErrorMessage = null
            )
        }
    }

    fun openBuilderSheet(open: Boolean) {
        if (!open) {
            _ui.update { it.copy(showBuilderSheet = false) }
            return
        }
        container.appScope.launch {
            val currentList = container.store.listPersonas()
            if (currentList.size >= MAX_PERSONAS) {
                _ui.update {
                    it.copy(
                        personas = currentList,
                        showBuilderSheet = false,
                        statusBanner = "最多 $MAX_PERSONAS 個角色，請先刪除一個"
                    )
                }
            } else {
                _ui.update { it.copy(personas = currentList, showBuilderSheet = true, statusBanner = null) }
            }
        }
    }

    fun requestDeletePersona(persona: PersonaCard) {
        _ui.update { it.copy(pendingDeletePersona = persona) }
    }

    fun cancelDeletePersona() {
        _ui.update { it.copy(pendingDeletePersona = null) }
    }

    fun confirmDeletePersona() {
        val target = _ui.value.pendingDeletePersona ?: return
        container.appScope.launch {
            deletePersonaCascade(container.store, target.uuid)
            val refreshed = container.store.listPersonas()
            _ui.update { state ->
                val clearingActive = state.activePersona?.uuid == target.uuid
                state.copy(
                    personas = refreshed,
                    pendingDeletePersona = null,
                    activePersona = if (clearingActive) null else state.activePersona,
                    activeSession = if (clearingActive) null else state.activeSession,
                    messages = if (clearingActive) emptyList() else state.messages,
                    summaryReport = if (clearingActive) null else state.summaryReport,
                    statusBanner = null
                )
            }
        }
    }

    fun openEditPersona(persona: PersonaCard) {
        _ui.update { it.copy(editingPersona = persona, showBuilderSheet = false) }
    }

    fun closeEditPersona() {
        _ui.update { it.copy(editingPersona = null) }
    }

    fun saveEditedPersona(updated: PersonaCard) {
        container.appScope.launch {
            val stamped = updated.copy(updatedAtEpochMs = container.clock.nowEpochMs())
            container.store.upsertPersona(stamped)
            container.store.markPersonaVoiceInferred(stamped.uuid)
            val refreshed = container.store.listPersonas()
            _ui.update { state ->
                state.copy(
                    personas = refreshed,
                    editingPersona = null,
                    activePersona = if (state.activePersona?.uuid == stamped.uuid) stamped else state.activePersona
                )
            }
        }
    }

    fun generateAndSavePersona(
        universe: String,
        userRole: String,
        aiRole: String,
        extraHint: String,
        speechStyle: AiSpeechStyle,
        ttsProvider: TtsProvider,
        voiceId: String,
        accentTag: String,
        overrideVoiceGender: VoiceGender? = null,
        overrideVoiceAge: VoiceAge? = null
    ) {
        container.appScope.launch {
            if (!canCreateMorePersonas(container.store)) {
                val currentList = container.store.listPersonas()
                _ui.update {
                    it.copy(
                        personas = currentList,
                        isGeneratingPersona = false,
                        showBuilderSheet = false,
                        statusBanner = "最多 $MAX_PERSONAS 個角色，請先刪除一個"
                    )
                }
                return@launch
            }
            val prefs = container.preferences.current()
            val pid = prefs.activeLlmProvider
            val key = (container.vault.getSlotState(pid) as? CredentialSlotState.Valid)?.apiKey
            if (key == null) {
                _ui.update { it.copy(statusBanner = "請先設定 ${pid.name} API Key 才能使用 AI 展開角色") }
                return@launch
            }
            if (prefs.activeLlmModel.isBlank()) {
                _ui.update { it.copy(statusBanner = com.englishcoach.app.core.llm.MISSING_MODEL_PROMPT_ZH) }
                return@launch
            }
            _ui.update { it.copy(isGeneratingPersona = true) }
            val res = container.roleplayEngine.generatePersonaCardWithAi(
                universe, userRole, aiRole, extraHint, speechStyle, container.providerFor(pid), prefs.activeLlmModel, key
            )
            when (res) {
                is LlmResult.Ok -> {
                    if (!canCreateMorePersonas(container.store)) {
                        val latestList = container.store.listPersonas()
                        _ui.update {
                            it.copy(
                                personas = latestList,
                                isGeneratingPersona = false,
                                showBuilderSheet = false,
                                statusBanner = "最多 $MAX_PERSONAS 個角色，請先刪除一個"
                            )
                        }
                        return@launch
                    }
                    val customized = res.value.copy(
                        ttsProvider = ttsProvider,
                        cloudVoiceId = voiceId.trim(),
                        nativeAccentTag = accentTag,
                        voiceGender = overrideVoiceGender ?: res.value.voiceGender,
                        voiceAge = overrideVoiceAge ?: res.value.voiceAge
                    )
                    container.store.upsertPersona(customized)
                    container.store.markPersonaVoiceInferred(customized.uuid)
                    refreshPersonas()
                    _ui.update { it.copy(isGeneratingPersona = false, showBuilderSheet = false) }
                    openPersonaChat(customized)
                }
                else -> _ui.update { it.copy(isGeneratingPersona = false, statusBanner = "AI 生成角色失敗") }
            }
        }
    }

    fun saveCustomPersonaDirect(card: PersonaCard) {
        container.appScope.launch {
            if (!canCreateMorePersonas(container.store)) {
                val currentList = container.store.listPersonas()
                _ui.update {
                    it.copy(
                        personas = currentList,
                        showBuilderSheet = false,
                        statusBanner = "最多 $MAX_PERSONAS 個角色，請先刪除一個"
                    )
                }
                return@launch
            }
            container.store.upsertPersona(card)
            container.store.markPersonaVoiceInferred(card.uuid)
            refreshPersonas()
            _ui.update { it.copy(showBuilderSheet = false) }
            openPersonaChat(card)
        }
    }

    fun showSessionSummary() {
        val persona = _ui.value.activePersona ?: return
        val session = _ui.value.activeSession ?: return
        container.appScope.launch {
            val (reloadedSession, report) = buildRoleplaySummaryFromStore(container.store, persona, session, json)
            _ui.update {
                it.copy(
                    activeSession = reloadedSession,
                    summaryReport = report
                )
            }
        }
    }

    fun dismissSummary() {
        _ui.update { it.copy(summaryReport = null) }
    }

    fun clearBanner() {
        _ui.update { it.copy(statusBanner = null) }
    }

    private suspend fun listOtherValidLlmProviders(current: ProviderId): List<ProviderId> {
        val candidates = listOf(ProviderId.GEMINI, ProviderId.OPENAI, ProviderId.ANTHROPIC, ProviderId.KIMI, ProviderId.DEEPSEEK, ProviderId.XAI)
        return candidates.filter { it != current && container.vault.getSlotState(it) is CredentialSlotState.Valid }
    }

    private fun toBubble(msg: ChatMessage): ChatBubbleUi {
        val eval = msg.evaluationJson?.let { raw ->
            runCatching { json.decodeFromString<TurnEvaluation>(raw) }.getOrNull()
        }
        val diffs = if (eval != null && eval.correctedText.isNotBlank()) {
            TextDiffEngine.computeWordDiff(msg.text, eval.correctedText)
        } else emptyList()
        return ChatBubbleUi(msg, eval, diffs)
    }
}
