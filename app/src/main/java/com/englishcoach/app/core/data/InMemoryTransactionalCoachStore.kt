package com.englishcoach.app.core.data

import com.englishcoach.app.core.model.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class InMemoryTransactionalCoachStore : CoachStore {
    private val mutex = Mutex()
    private var inTxDepth = 0

    private var globalDbGeneration: Long = 1L
    private val personas = linkedMapOf<String, PersonaCard>()
    private val chatSessions = linkedMapOf<String, ChatSession>()
    private val chatMessages = linkedMapOf<String, ChatMessage>()
    private val examSessions = linkedMapOf<String, ExamSession>()
    private val examTurns = linkedMapOf<String, ExamTurn>()
    private val examPracticeAttempts = linkedMapOf<String, ExamPracticeAttempt>()
    private val pendingJobs = linkedMapOf<String, PendingJob>()
    private val mistakeCards = linkedMapOf<String, MistakeCard>()
    private val reviewEvents = linkedMapOf<String, MistakeReviewEvent>()
    private val usageLedger = linkedMapOf<String, ApiUsageEntry>()
    private val learningCommits = linkedMapOf<String, Long>()
    private val voiceInferredPersonas = linkedSetOf<String>()
    private var starterSampleCardSeeded: Boolean = false

    private data class Snapshot(
        val gen: Long,
        val personas: Map<String, PersonaCard>,
        val chatSessions: Map<String, ChatSession>,
        val chatMessages: Map<String, ChatMessage>,
        val examSessions: Map<String, ExamSession>,
        val examTurns: Map<String, ExamTurn>,
        val examPracticeAttempts: Map<String, ExamPracticeAttempt>,
        val pendingJobs: Map<String, PendingJob>,
        val mistakeCards: Map<String, MistakeCard>,
        val reviewEvents: Map<String, MistakeReviewEvent>,
        val usageLedger: Map<String, ApiUsageEntry>,
        val learningCommits: Map<String, Long>,
        val voiceInferredPersonas: Set<String>,
        val starterSampleCardSeeded: Boolean
    )

    private fun capture() = Snapshot(
        gen = globalDbGeneration,
        personas = personas.toMap(),
        chatSessions = chatSessions.toMap(),
        chatMessages = chatMessages.toMap(),
        examSessions = examSessions.toMap(),
        examTurns = examTurns.toMap(),
        examPracticeAttempts = examPracticeAttempts.toMap(),
        pendingJobs = pendingJobs.toMap(),
        mistakeCards = mistakeCards.toMap(),
        reviewEvents = reviewEvents.toMap(),
        usageLedger = usageLedger.toMap(),
        learningCommits = learningCommits.toMap(),
        voiceInferredPersonas = voiceInferredPersonas.toSet(),
        starterSampleCardSeeded = starterSampleCardSeeded
    )

    private fun restore(s: Snapshot) {
        globalDbGeneration = s.gen
        personas.clear(); personas.putAll(s.personas)
        chatSessions.clear(); chatSessions.putAll(s.chatSessions)
        chatMessages.clear(); chatMessages.putAll(s.chatMessages)
        examSessions.clear(); examSessions.putAll(s.examSessions)
        examTurns.clear(); examTurns.putAll(s.examTurns)
        examPracticeAttempts.clear(); examPracticeAttempts.putAll(s.examPracticeAttempts)
        pendingJobs.clear(); pendingJobs.putAll(s.pendingJobs)
        mistakeCards.clear(); mistakeCards.putAll(s.mistakeCards)
        reviewEvents.clear(); reviewEvents.putAll(s.reviewEvents)
        usageLedger.clear(); usageLedger.putAll(s.usageLedger)
        learningCommits.clear(); learningCommits.putAll(s.learningCommits)
        voiceInferredPersonas.clear(); voiceInferredPersonas.addAll(s.voiceInferredPersonas)
        starterSampleCardSeeded = s.starterSampleCardSeeded
    }

    override suspend fun <T> runInTransaction(block: suspend () -> T): T {
        if (inTxDepth > 0) {
            inTxDepth++
            try {
                return block()
            } finally {
                inTxDepth--
            }
        }
        return mutex.withLock {
            val snap = capture()
            inTxDepth = 1
            try {
                block()
            } catch (t: Throwable) {
                restore(snap)
                throw t
            } finally {
                inTxDepth = 0
            }
        }
    }

    override suspend fun getGlobalDbGeneration(): Long = globalDbGeneration
    override suspend fun incrementGlobalDbGeneration(): Long {
        globalDbGeneration += 1
        return globalDbGeneration
    }

    override suspend fun listPersonas(): List<PersonaCard> =
        personas.values.sortedByDescending { it.updatedAtEpochMs }

    override suspend fun getPersona(uuid: String): PersonaCard? = personas[uuid]
    override suspend fun upsertPersona(persona: PersonaCard) { personas[persona.uuid] = persona }
    override suspend fun deletePersona(uuid: String) {
        personas.remove(uuid)
        val removedSessions = chatSessions.values.filter { it.personaUuid == uuid }.map { it.uuid }.toSet()
        chatSessions.entries.removeIf { it.value.personaUuid == uuid }
        chatMessages.entries.removeIf { it.value.sessionUuid in removedSessions }
    }

    override suspend fun listChatSessions(): List<ChatSession> =
        chatSessions.values.sortedByDescending { it.updatedAtEpochMs }

    override suspend fun getChatSession(uuid: String): ChatSession? = chatSessions[uuid]
    override suspend fun upsertChatSession(session: ChatSession) { chatSessions[session.uuid] = session }
    override suspend fun deleteChatSession(uuid: String) {
        chatSessions.remove(uuid)
        chatMessages.entries.removeIf { it.value.sessionUuid == uuid }
    }

    override suspend fun listChatMessages(sessionUuid: String): List<ChatMessage> =
        chatMessages.values.filter { it.sessionUuid == sessionUuid }.sortedBy { it.createdAtEpochMs }

    override suspend fun upsertChatMessage(message: ChatMessage) { chatMessages[message.uuid] = message }

    override suspend fun listExamSessions(): List<ExamSession> =
        examSessions.values.sortedByDescending { it.updatedAtEpochMs }

    override suspend fun getExamSession(uuid: String): ExamSession? = examSessions[uuid]
    override suspend fun upsertExamSession(session: ExamSession) { examSessions[session.uuid] = session }
    override suspend fun deleteExamSession(uuid: String) {
        examSessions.remove(uuid)
        val deletedTurnIds = examTurns.values.filter { it.sessionUuid == uuid }.map { it.attemptId }.toSet()
        examTurns.entries.removeIf { it.value.sessionUuid == uuid }
        examPracticeAttempts.entries.removeIf { it.value.sessionUuid == uuid }
        pendingJobs.entries.forEach { (k, job) ->
            if (job.sessionUuid == uuid || job.attemptId in deletedTurnIds) {
                pendingJobs[k] = job.copy(canceled = true)
            }
        }
    }

    override suspend fun listExamTurns(sessionUuid: String): List<ExamTurn> =
        examTurns.values.filter { it.sessionUuid == sessionUuid }.sortedBy { it.itemIndex }

    override suspend fun listAllExamTurns(): List<ExamTurn> = examTurns.values.toList()
    override suspend fun getExamTurn(attemptId: String): ExamTurn? = examTurns[attemptId]
    override suspend fun upsertExamTurn(turn: ExamTurn) { examTurns[turn.attemptId] = turn }
    override suspend fun deleteExamTurn(attemptId: String) {
        examTurns.remove(attemptId)
        pendingJobs.entries.forEach { (k, job) ->
            if (job.attemptId == attemptId) pendingJobs[k] = job.copy(canceled = true)
        }
    }

    override suspend fun listPracticeAttempts(sessionUuid: String): List<ExamPracticeAttempt> =
        examPracticeAttempts.values.filter { it.sessionUuid == sessionUuid }.sortedBy { it.createdAtEpochMs }

    override suspend fun insertPracticeAttempt(attempt: ExamPracticeAttempt) {
        examPracticeAttempts[attempt.id] = attempt
    }

    override suspend fun listPendingJobs(): List<PendingJob> = pendingJobs.values.toList()
    override suspend fun listDispatchableJobs(): List<PendingJob> = pendingJobs.values.filter {
        !it.canceled && (it.status == PendingJobStatus.QUEUED || it.status == PendingJobStatus.RETRY_WAIT)
    }

    override suspend fun getPendingJob(jobId: String): PendingJob? = pendingJobs[jobId]
    override suspend fun insertPendingJobIfAbsent(job: PendingJob): Boolean {
        if (pendingJobs.containsKey(job.jobId)) return false
        pendingJobs[job.jobId] = job
        return true
    }

    override suspend fun upsertPendingJob(job: PendingJob) { pendingJobs[job.jobId] = job }

    override suspend fun cancelPendingJobForAttempt(attemptId: String) {
        pendingJobs.entries.forEach { (k, job) ->
            if (job.attemptId == attemptId) pendingJobs[k] = job.copy(canceled = true)
        }
    }

    override suspend fun cancelPendingJobsForSession(sessionUuid: String) {
        pendingJobs.entries.forEach { (k, job) ->
            if (job.sessionUuid == sessionUuid) pendingJobs[k] = job.copy(canceled = true)
        }
    }

    override suspend fun cancelAllPendingJobs() {
        pendingJobs.entries.forEach { (k, job) ->
            pendingJobs[k] = job.copy(canceled = true)
        }
    }

    override suspend fun listMistakeCards(): List<MistakeCard> =
        mistakeCards.values.sortedBy { it.dueAtEpochMs }

    override suspend fun getMistakeCard(uuid: String): MistakeCard? = mistakeCards[uuid]
    override suspend fun findMistakeCardByPoint(learningPointKey: String, issueType: IssueType): MistakeCard? =
        mistakeCards.values.firstOrNull {
            it.learningPointKey == learningPointKey && it.issueType == issueType
        }

    override suspend fun upsertMistakeCard(card: MistakeCard) { mistakeCards[card.uuid] = card }
    override suspend fun deleteMistakeCard(uuid: String) {
        mistakeCards.remove(uuid)
        reviewEvents.entries.removeIf { it.value.cardUuid == uuid }
    }

    override suspend fun listReviewEvents(cardUuid: String?): List<MistakeReviewEvent> =
        reviewEvents.values
            .filter { cardUuid == null || it.cardUuid == cardUuid }
            .sortedBy { it.reviewedAtEpochMs }

    override suspend fun insertReviewEventIfAbsent(event: MistakeReviewEvent) {
        reviewEvents.putIfAbsent(event.eventId, event)
    }

    override suspend fun listUsageEntries(): List<ApiUsageEntry> =
        usageLedger.values.sortedByDescending { it.createdAtEpochMs }

    override suspend fun getUsageEntry(attemptRequestId: String): ApiUsageEntry? = usageLedger[attemptRequestId]
    override suspend fun insertUsageEntryIfAbsent(entry: ApiUsageEntry): Boolean {
        if (usageLedger.containsKey(entry.attemptRequestId)) return false
        usageLedger[entry.attemptRequestId] = entry
        return true
    }

    override suspend fun hasLearningCommit(logicalOperationKey: String): Boolean =
        learningCommits.containsKey(logicalOperationKey)

    override suspend fun recordLearningCommitIfAbsent(
        logicalOperationKey: String,
        committedAtEpochMs: Long
    ): Boolean {
        if (learningCommits.containsKey(logicalOperationKey)) return false
        learningCommits[logicalOperationKey] = committedAtEpochMs
        return true
    }

    override suspend fun isPersonaVoiceInferred(personaUuid: String): Boolean =
        personaUuid in voiceInferredPersonas

    override suspend fun markPersonaVoiceInferred(personaUuid: String) {
        voiceInferredPersonas += personaUuid
    }

    override suspend fun isStarterSampleCardSeeded(): Boolean = starterSampleCardSeeded

    override suspend fun markStarterSampleCardSeeded() {
        starterSampleCardSeeded = true
    }

    override suspend fun clearAllUserContentForReplace() {
        personas.clear()
        chatSessions.clear()
        chatMessages.clear()
        examSessions.clear()
        examTurns.clear()
        examPracticeAttempts.clear()
        reviewEvents.clear()
        mistakeCards.clear()
        voiceInferredPersonas.clear()
        cancelAllPendingJobs()
    }
}
