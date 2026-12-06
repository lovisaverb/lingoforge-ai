package com.englishcoach.app.ui.review

import com.englishcoach.app.AppContainer
import com.englishcoach.app.core.audio.CoachTtsSpeaker
import com.englishcoach.app.core.audio.CoordinatorEvent
import com.englishcoach.app.core.data.CoachStore
import com.englishcoach.app.core.domain.FlashcardGradeResult
import com.englishcoach.app.core.domain.FlashcardGrader
import com.englishcoach.app.core.domain.Sm2Scheduler
import com.englishcoach.app.core.llm.LlmProvider
import com.englishcoach.app.core.model.*
import com.englishcoach.app.core.security.AppPreferencesState
import com.englishcoach.app.core.security.CredentialSlotState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal suspend fun speakFlashcardTarget(
    speaker: CoachTtsSpeaker,
    prefs: AppPreferencesState,
    text: String
) {
    speaker.speak(
        text = text,
        ttsProvider = prefs.defaultTtsProvider,
        voiceId = "",
        nativeAccentTag = prefs.defaultNativeAccentTag,
        speed = prefs.defaultTtsSpeed
    )
}

sealed interface DeckCollection {
    data object DueToday : DeckCollection
    data object AllCards : DeckCollection
    data class ByIssueType(val issueType: IssueType) : DeckCollection
}

data class DeckCollectionOption(
    val collection: DeckCollection,
    val count: Int,
    val labelZh: String
)

data class PendingCardDeletion(
    val token: String = newUuid(),
    val card: MistakeCard,
    val originalIndex: Int,
    val originalCollection: DeckCollection,
    val autoSwitchedCollection: Boolean = false
)

data class MistakeDeckUiState(
    val selectedCollection: DeckCollection = DeckCollection.DueToday,
    val collectionOptions: List<DeckCollectionOption> = emptyList(),
    val dueTodayCount: Int = 0,
    val activeQueue: List<MistakeCard> = emptyList(),
    val allCardsCount: Int = 0,
    val earliestNextDueEpochMs: Long? = null,
    val issueTypeStats: Map<IssueType, Int> = emptyMap(),
    val currentCardIndex: Int = 0,
    val roundCompleted: Boolean = false,
    val pendingDeletion: PendingCardDeletion? = null,
    val answerInput: String = "",
    val showPreviousMistake: Boolean = false,
    val showAnswerReveal: Boolean = false,
    val isGrading: Boolean = false,
    val lastGrade: FlashcardGradeResult? = null,
    val statusBanner: String? = null
) {
    val dueQueue: List<MistakeCard> get() = activeQueue
    val currentCard: MistakeCard?
        get() = if (roundCompleted) null else activeQueue.getOrNull(currentCardIndex)
}

internal data class DeckMetadataSnapshot(
    val visibleAll: List<MistakeCard>,
    val options: List<DeckCollectionOption>,
    val dueTodayCount: Int,
    val earliestNextDueEpochMs: Long?,
    val stats: Map<IssueType, Int>
)

internal class MistakeDeckSessionManager(
    private val store: CoachStore,
    private val grader: FlashcardGrader,
    private val clock: MonotonicClock
) {
    private val mutex = Mutex()
    private val _ui = MutableStateFlow(MistakeDeckUiState())
    val ui: StateFlow<MistakeDeckUiState> = _ui.asStateFlow()

    fun updateAnswerInput(value: String) {
        _ui.update { it.copy(answerInput = value) }
    }

    fun togglePreviousMistake() {
        _ui.update { it.copy(showPreviousMistake = !it.showPreviousMistake) }
    }

    fun toggleRevealAnswer() {
        _ui.update { it.copy(showAnswerReveal = !it.showAnswerReveal) }
    }

    private fun buildMetadata(
        allCards: List<MistakeCard>,
        excludedUuid: String?,
        now: Long
    ): DeckMetadataSnapshot {
        val visibleAll = if (excludedUuid != null) {
            allCards.filterNot { it.uuid == excludedUuid }
        } else {
            allCards
        }
        val dueTodayList = Sm2Scheduler.selectDueQueue(visibleAll, now, dailyCap = 15)
        val dueCount = dueTodayList.size
        val stats = visibleAll.groupingBy { it.issueType }.eachCount()
        val issueOptions = stats.entries
            .filter { it.value > 0 }
            .sortedWith(
                compareByDescending<Map.Entry<IssueType, Int>> { it.value }
                    .thenBy { it.key.labelZh() }
            )
            .map { (type, cnt) ->
                DeckCollectionOption(
                    collection = DeckCollection.ByIssueType(type),
                    count = cnt,
                    labelZh = "${type.labelZh()}（${cnt} 張）"
                )
            }
        val options = buildList {
            add(DeckCollectionOption(DeckCollection.DueToday, dueCount, "今日待複習（${dueCount} 張）"))
            add(DeckCollectionOption(DeckCollection.AllCards, visibleAll.size, "全部卡片（${visibleAll.size} 張）"))
            addAll(issueOptions)
        }
        return DeckMetadataSnapshot(
            visibleAll = visibleAll,
            options = options,
            dueTodayCount = dueCount,
            earliestNextDueEpochMs = visibleAll.minOfOrNull { it.dueAtEpochMs },
            stats = stats
        )
    }

    private fun resolveCollection(
        preferred: DeckCollection,
        visibleAll: List<MistakeCard>
    ): DeckCollection {
        return if (preferred is DeckCollection.ByIssueType &&
            visibleAll.none { it.issueType == preferred.issueType }
        ) {
            DeckCollection.AllCards
        } else {
            preferred
        }
    }

    private fun buildQueue(
        collection: DeckCollection,
        visibleAll: List<MistakeCard>,
        now: Long
    ): List<MistakeCard> = when (collection) {
        DeckCollection.DueToday -> Sm2Scheduler.selectDueQueue(visibleAll, now, dailyCap = 15)
        DeckCollection.AllCards -> visibleAll.sortedWith(compareBy<MistakeCard> { it.dueAtEpochMs }.thenBy { it.uuid })
        is DeckCollection.ByIssueType -> visibleAll
            .filter { it.issueType == collection.issueType }
            .sortedWith(compareBy<MistakeCard> { it.dueAtEpochMs }.thenBy { it.uuid })
    }

    suspend fun refreshDeck() {
        mutex.withLock {
            val current = _ui.value
            val now = clock.nowEpochMs()
            val all = store.listMistakeCards()
            val meta = buildMetadata(all, current.pendingDeletion?.card?.uuid, now)
            val effectiveCollection = resolveCollection(current.selectedCollection, meta.visibleAll)
            val queue = buildQueue(effectiveCollection, meta.visibleAll, now)
            _ui.value = current.copy(
                selectedCollection = effectiveCollection,
                collectionOptions = meta.options,
                dueTodayCount = meta.dueTodayCount,
                activeQueue = queue,
                allCardsCount = meta.visibleAll.size,
                earliestNextDueEpochMs = meta.earliestNextDueEpochMs,
                issueTypeStats = meta.stats,
                currentCardIndex = 0,
                roundCompleted = false,
                answerInput = "",
                showPreviousMistake = false,
                showAnswerReveal = false,
                lastGrade = null
            )
        }
    }

    suspend fun onScreenResumed() {
        mutex.withLock {
            val current = _ui.value
            val now = clock.nowEpochMs()
            val all = store.listMistakeCards()
            val meta = buildMetadata(all, current.pendingDeletion?.card?.uuid, now)
            val effectiveCollection = resolveCollection(current.selectedCollection, meta.visibleAll)
            val busy = current.isGrading ||
                current.pendingDeletion != null ||
                current.lastGrade != null ||
                current.answerInput.isNotBlank() ||
                current.roundCompleted
            if (busy) {
                _ui.value = current.copy(
                    selectedCollection = effectiveCollection,
                    collectionOptions = meta.options,
                    dueTodayCount = meta.dueTodayCount,
                    allCardsCount = meta.visibleAll.size,
                    earliestNextDueEpochMs = meta.earliestNextDueEpochMs,
                    issueTypeStats = meta.stats
                )
            } else {
                val previousCardUuid = current.currentCard?.uuid
                val queue = buildQueue(effectiveCollection, meta.visibleAll, now)
                val preservedIndex = if (previousCardUuid != null) {
                    queue.indexOfFirst { it.uuid == previousCardUuid }.takeIf { it >= 0 } ?: 0
                } else {
                    0
                }
                _ui.value = current.copy(
                    selectedCollection = effectiveCollection,
                    collectionOptions = meta.options,
                    dueTodayCount = meta.dueTodayCount,
                    activeQueue = queue,
                    allCardsCount = meta.visibleAll.size,
                    earliestNextDueEpochMs = meta.earliestNextDueEpochMs,
                    issueTypeStats = meta.stats,
                    currentCardIndex = preservedIndex
                )
            }
        }
    }

    suspend fun selectCollection(collection: DeckCollection) {
        mutex.withLock {
            val current = _ui.value
            val now = clock.nowEpochMs()
            val all = store.listMistakeCards()
            val meta = buildMetadata(all, current.pendingDeletion?.card?.uuid, now)
            val effectiveCollection = resolveCollection(collection, meta.visibleAll)
            val queue = buildQueue(effectiveCollection, meta.visibleAll, now)
            _ui.value = current.copy(
                selectedCollection = effectiveCollection,
                collectionOptions = meta.options,
                dueTodayCount = meta.dueTodayCount,
                activeQueue = queue,
                allCardsCount = meta.visibleAll.size,
                earliestNextDueEpochMs = meta.earliestNextDueEpochMs,
                issueTypeStats = meta.stats,
                currentCardIndex = 0,
                roundCompleted = false,
                answerInput = "",
                showPreviousMistake = false,
                showAnswerReveal = false,
                lastGrade = null
            )
        }
    }

    suspend fun restartCollectionRound() {
        selectCollection(_ui.value.selectedCollection)
    }

    suspend fun submitAnswer(
        provider: LlmProvider?,
        modelId: String,
        apiKey: String?
    ): FlashcardGradeResult? {
        val snapshot = mutex.withLock {
            val current = _ui.value
            val card = current.currentCard ?: return@withLock null
            val answer = current.answerInput.trim()
            if (answer.isBlank() || current.isGrading) return@withLock null
            _ui.value = current.copy(isGrading = true)
            Triple(card, answer, current.showPreviousMistake to current.showAnswerReveal)
        } ?: return null

        val (card, answer, flags) = snapshot
        val result = grader.gradeAndRecord(
            card = card,
            userResponse = answer,
            provider = provider,
            modelId = modelId,
            apiKey = apiKey,
            usedHint = flags.first,
            revealedAnswer = flags.second
        )
        mutex.withLock {
            val current = _ui.value
            val now = clock.nowEpochMs()
            val all = store.listMistakeCards()
            val allById = all.associateBy { it.uuid }
            val refreshedQueue = current.activeQueue.map { allById[it.uuid] ?: it }
            val meta = buildMetadata(all, current.pendingDeletion?.card?.uuid, now)
            _ui.value = current.copy(
                collectionOptions = meta.options,
                dueTodayCount = meta.dueTodayCount,
                activeQueue = refreshedQueue,
                allCardsCount = meta.visibleAll.size,
                earliestNextDueEpochMs = meta.earliestNextDueEpochMs,
                issueTypeStats = meta.stats,
                isGrading = false,
                lastGrade = result
            )
        }
        return result
    }

    suspend fun nextCard() {
        mutex.withLock {
            val current = _ui.value
            val nextIdx = current.currentCardIndex + 1
            val now = clock.nowEpochMs()
            val all = store.listMistakeCards()
            val meta = buildMetadata(all, current.pendingDeletion?.card?.uuid, now)
            if (nextIdx < current.activeQueue.size) {
                _ui.value = current.copy(
                    collectionOptions = meta.options,
                    dueTodayCount = meta.dueTodayCount,
                    allCardsCount = meta.visibleAll.size,
                    earliestNextDueEpochMs = meta.earliestNextDueEpochMs,
                    issueTypeStats = meta.stats,
                    currentCardIndex = nextIdx,
                    answerInput = "",
                    showPreviousMistake = false,
                    showAnswerReveal = false,
                    lastGrade = null
                )
            } else {
                val effective = resolveCollection(current.selectedCollection, meta.visibleAll)
                if (effective == DeckCollection.DueToday) {
                    val queue = buildQueue(DeckCollection.DueToday, meta.visibleAll, now)
                    _ui.value = current.copy(
                        selectedCollection = DeckCollection.DueToday,
                        collectionOptions = meta.options,
                        dueTodayCount = meta.dueTodayCount,
                        activeQueue = queue,
                        allCardsCount = meta.visibleAll.size,
                        earliestNextDueEpochMs = meta.earliestNextDueEpochMs,
                        issueTypeStats = meta.stats,
                        currentCardIndex = 0,
                        roundCompleted = false,
                        answerInput = "",
                        showPreviousMistake = false,
                        showAnswerReveal = false,
                        lastGrade = null
                    )
                } else {
                    _ui.value = current.copy(
                        selectedCollection = effective,
                        collectionOptions = meta.options,
                        dueTodayCount = meta.dueTodayCount,
                        allCardsCount = meta.visibleAll.size,
                        earliestNextDueEpochMs = meta.earliestNextDueEpochMs,
                        issueTypeStats = meta.stats,
                        currentCardIndex = current.activeQueue.size,
                        roundCompleted = meta.visibleAll.isNotEmpty(),
                        answerInput = "",
                        showPreviousMistake = false,
                        showAnswerReveal = false,
                        lastGrade = null
                    )
                }
            }
        }
    }

    suspend fun requestDeleteCurrentCard() {
        mutex.withLock {
            val current = _ui.value
            current.pendingDeletion?.let { previousPending ->
                store.deleteMistakeCard(previousPending.card.uuid)
                _ui.value = current.copy(pendingDeletion = null)
            }
            val base = _ui.value.copy(pendingDeletion = null)
            val target = base.currentCard ?: return
            val now = clock.nowEpochMs()
            val all = store.listMistakeCards()
            val meta = buildMetadata(all, excludedUuid = target.uuid, now = now)

            val (nextCollection, nextQueue, nextIndex, nextRoundCompleted) =
                if (base.selectedCollection is DeckCollection.ByIssueType &&
                    meta.visibleAll.none { it.issueType == base.selectedCollection.issueType }
                ) {
                    DeckTransition(
                        collection = DeckCollection.AllCards,
                        queue = buildQueue(DeckCollection.AllCards, meta.visibleAll, now),
                        index = 0,
                        roundCompleted = false
                    )
                } else {
                    val trimmed = base.activeQueue.filterNot { it.uuid == target.uuid }
                    when {
                        trimmed.isEmpty() -> DeckTransition(base.selectedCollection, emptyList(), 0, false)
                        base.currentCardIndex < trimmed.size -> DeckTransition(
                            base.selectedCollection,
                            trimmed,
                            base.currentCardIndex,
                            false
                        )
                        base.selectedCollection == DeckCollection.DueToday -> DeckTransition(
                            DeckCollection.DueToday,
                            buildQueue(DeckCollection.DueToday, meta.visibleAll, now),
                            0,
                            false
                        )
                        else -> DeckTransition(
                            base.selectedCollection,
                            trimmed,
                            trimmed.size,
                            true
                        )
                    }
                }

            _ui.value = base.copy(
                selectedCollection = nextCollection,
                collectionOptions = meta.options,
                dueTodayCount = meta.dueTodayCount,
                activeQueue = nextQueue,
                allCardsCount = meta.visibleAll.size,
                earliestNextDueEpochMs = meta.earliestNextDueEpochMs,
                issueTypeStats = meta.stats,
                currentCardIndex = nextIndex,
                roundCompleted = nextRoundCompleted,
                pendingDeletion = PendingCardDeletion(
                    card = target,
                    originalIndex = base.currentCardIndex,
                    originalCollection = base.selectedCollection,
                    autoSwitchedCollection = nextCollection != base.selectedCollection
                ),
                answerInput = "",
                showPreviousMistake = false,
                showAnswerReveal = false,
                lastGrade = null
            )
        }
    }

    suspend fun undoPendingDelete(token: String? = null) {
        mutex.withLock {
            val current = _ui.value
            val pending = current.pendingDeletion ?: return
            if (token != null && pending.token != token) return
            val now = clock.nowEpochMs()
            val all = store.listMistakeCards()
            val allById = all.associateBy { it.uuid }
            val meta = buildMetadata(all, excludedUuid = null, now = now)
            val restoredCard = allById[pending.card.uuid] ?: pending.card

            when {
                pending.autoSwitchedCollection && current.selectedCollection == DeckCollection.AllCards -> {
                    val targetCollection = resolveCollection(pending.originalCollection, meta.visibleAll)
                    val queue = buildQueue(targetCollection, meta.visibleAll, now)
                    val idx = queue.indexOfFirst { it.uuid == restoredCard.uuid }.takeIf { it >= 0 } ?: 0
                    _ui.value = current.copy(
                        selectedCollection = targetCollection,
                        collectionOptions = meta.options,
                        dueTodayCount = meta.dueTodayCount,
                        activeQueue = queue,
                        allCardsCount = meta.visibleAll.size,
                        earliestNextDueEpochMs = meta.earliestNextDueEpochMs,
                        issueTypeStats = meta.stats,
                        currentCardIndex = idx,
                        roundCompleted = false,
                        pendingDeletion = null,
                        answerInput = "",
                        showPreviousMistake = false,
                        showAnswerReveal = false,
                        lastGrade = null
                    )
                }
                current.selectedCollection != pending.originalCollection -> {
                    val effective = resolveCollection(current.selectedCollection, meta.visibleAll)
                    val queue = buildQueue(effective, meta.visibleAll, now)
                    val currentUuid = current.currentCard?.uuid
                    val idx = if (currentUuid != null) {
                        queue.indexOfFirst { it.uuid == currentUuid }.takeIf { it >= 0 } ?: 0
                    } else 0
                    _ui.value = current.copy(
                        selectedCollection = effective,
                        collectionOptions = meta.options,
                        dueTodayCount = meta.dueTodayCount,
                        activeQueue = queue,
                        allCardsCount = meta.visibleAll.size,
                        earliestNextDueEpochMs = meta.earliestNextDueEpochMs,
                        issueTypeStats = meta.stats,
                        currentCardIndex = idx,
                        roundCompleted = false,
                        pendingDeletion = null
                    )
                }
                else -> {
                    val refreshed = current.activeQueue
                        .mapNotNull { allById[it.uuid] }
                        .filterNot { it.uuid == restoredCard.uuid }
                    val insertIdx = pending.originalIndex.coerceIn(0, refreshed.size)
                    val nextQueue = refreshed.toMutableList().apply { add(insertIdx, restoredCard) }
                    val hasCardInteraction = current.lastGrade != null ||
                        current.answerInput.isNotBlank() ||
                        current.showPreviousMistake ||
                        current.showAnswerReveal ||
                        current.isGrading
                    val nextIndex = when {
                        current.roundCompleted -> insertIdx
                        !hasCardInteraction && current.currentCardIndex == insertIdx -> insertIdx
                        current.currentCardIndex >= insertIdx -> (current.currentCardIndex + 1).coerceAtMost(nextQueue.lastIndex)
                        else -> current.currentCardIndex
                    }
                    _ui.value = current.copy(
                        collectionOptions = meta.options,
                        dueTodayCount = meta.dueTodayCount,
                        activeQueue = nextQueue,
                        allCardsCount = meta.visibleAll.size,
                        earliestNextDueEpochMs = meta.earliestNextDueEpochMs,
                        issueTypeStats = meta.stats,
                        currentCardIndex = nextIndex,
                        roundCompleted = false,
                        pendingDeletion = null
                    )
                }
            }
        }
    }

    suspend fun confirmPendingDelete(token: String? = null) {
        mutex.withLock {
            val current = _ui.value
            val pending = current.pendingDeletion ?: return
            if (token != null && pending.token != token) return
            _ui.value = current.copy(pendingDeletion = null)
            store.deleteMistakeCard(pending.card.uuid)
            val now = clock.nowEpochMs()
            val all = store.listMistakeCards()
            val meta = buildMetadata(all, excludedUuid = null, now = now)
            val after = _ui.value
            _ui.value = after.copy(
                selectedCollection = resolveCollection(after.selectedCollection, meta.visibleAll),
                collectionOptions = meta.options,
                dueTodayCount = meta.dueTodayCount,
                allCardsCount = meta.visibleAll.size,
                earliestNextDueEpochMs = meta.earliestNextDueEpochMs,
                issueTypeStats = meta.stats
            )
        }
    }

    suspend fun flushPendingDeleteOnLeave() {
        confirmPendingDelete(token = null)
    }

    private data class DeckTransition(
        val collection: DeckCollection,
        val queue: List<MistakeCard>,
        val index: Int,
        val roundCompleted: Boolean
    )
}

class MistakeDeckController(private val container: AppContainer) {
    private val manager = MistakeDeckSessionManager(
        store = container.store,
        grader = container.flashcardGrader,
        clock = container.clock
    )
    val ui: StateFlow<MistakeDeckUiState> = manager.ui

    init {
        refreshDeck()
    }

    fun refreshDeck() {
        container.appScope.launch {
            manager.refreshDeck()
        }
    }

    fun onScreenResumed() {
        container.appScope.launch {
            manager.onScreenResumed()
        }
    }

    fun selectCollection(collection: DeckCollection) {
        container.appScope.launch {
            manager.selectCollection(collection)
        }
    }

    fun restartCollectionRound() {
        container.appScope.launch {
            manager.restartCollectionRound()
        }
    }

    fun onAnswerInputChanged(v: String) {
        container.coordinator.dispatch(CoordinatorEvent.StopPlaybackOnly)
        manager.updateAnswerInput(v)
    }

    fun togglePreviousMistake() {
        manager.togglePreviousMistake()
    }

    fun toggleRevealAnswer() {
        manager.toggleRevealAnswer()
    }

    fun playTargetAudio(text: String) {
        container.appScope.launch {
            val prefs = container.preferences.current()
            speakFlashcardTarget(container.ttsManager, prefs, text)
        }
    }

    fun submitAnswer() {
        container.appScope.launch {
            val prefs = container.preferences.current()
            val pid = prefs.activeLlmProvider
            val key = (container.vault.getSlotState(pid) as? CredentialSlotState.Valid)?.apiKey
            manager.submitAnswer(
                provider = if (key != null) container.providerFor(pid) else null,
                modelId = prefs.activeLlmModel,
                apiKey = key
            )
        }
    }

    fun nextCard() {
        container.appScope.launch {
            manager.nextCard()
        }
    }

    fun requestDeleteCurrentCard() {
        container.appScope.launch {
            manager.requestDeleteCurrentCard()
        }
    }

    fun undoPendingDelete(token: String) {
        container.appScope.launch {
            manager.undoPendingDelete(token)
        }
    }

    fun confirmPendingDelete(token: String) {
        container.appScope.launch {
            manager.confirmPendingDelete(token)
        }
    }

    fun flushPendingDeleteOnLeave() {
        container.appScope.launch {
            manager.flushPendingDeleteOnLeave()
        }
    }
}
