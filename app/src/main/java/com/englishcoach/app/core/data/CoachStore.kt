package com.englishcoach.app.core.data

import com.englishcoach.app.core.model.*

interface CoachStore {
    suspend fun <T> runInTransaction(block: suspend () -> T): T

    suspend fun getGlobalDbGeneration(): Long
    suspend fun incrementGlobalDbGeneration(): Long

    suspend fun listPersonas(): List<PersonaCard>
    suspend fun getPersona(uuid: String): PersonaCard?
    suspend fun upsertPersona(persona: PersonaCard)
    suspend fun deletePersona(uuid: String)

    suspend fun listChatSessions(): List<ChatSession>
    suspend fun getChatSession(uuid: String): ChatSession?
    suspend fun upsertChatSession(session: ChatSession)
    suspend fun deleteChatSession(uuid: String)
    suspend fun listChatMessages(sessionUuid: String): List<ChatMessage>
    suspend fun upsertChatMessage(message: ChatMessage)

    suspend fun listExamSessions(): List<ExamSession>
    suspend fun getExamSession(uuid: String): ExamSession?
    suspend fun upsertExamSession(session: ExamSession)
    suspend fun deleteExamSession(uuid: String)

    suspend fun listExamTurns(sessionUuid: String): List<ExamTurn>
    suspend fun listAllExamTurns(): List<ExamTurn>
    suspend fun getExamTurn(attemptId: String): ExamTurn?
    suspend fun upsertExamTurn(turn: ExamTurn)
    suspend fun deleteExamTurn(attemptId: String)

    suspend fun listPracticeAttempts(sessionUuid: String): List<ExamPracticeAttempt>
    suspend fun insertPracticeAttempt(attempt: ExamPracticeAttempt)

    suspend fun listPendingJobs(): List<PendingJob>
    suspend fun listDispatchableJobs(): List<PendingJob>
    suspend fun getPendingJob(jobId: String): PendingJob?
    suspend fun insertPendingJobIfAbsent(job: PendingJob): Boolean
    suspend fun upsertPendingJob(job: PendingJob)
    suspend fun cancelPendingJobForAttempt(attemptId: String)
    suspend fun cancelPendingJobsForSession(sessionUuid: String)
    suspend fun cancelAllPendingJobs()

    suspend fun listMistakeCards(): List<MistakeCard>
    suspend fun getMistakeCard(uuid: String): MistakeCard?
    suspend fun findMistakeCardByPoint(learningPointKey: String, issueType: IssueType): MistakeCard?
    suspend fun upsertMistakeCard(card: MistakeCard)
    suspend fun deleteMistakeCard(uuid: String)

    suspend fun listReviewEvents(cardUuid: String? = null): List<MistakeReviewEvent>
    suspend fun insertReviewEventIfAbsent(event: MistakeReviewEvent)

    suspend fun listUsageEntries(): List<ApiUsageEntry>
    suspend fun getUsageEntry(attemptRequestId: String): ApiUsageEntry?
    suspend fun insertUsageEntryIfAbsent(entry: ApiUsageEntry): Boolean

    suspend fun hasLearningCommit(logicalOperationKey: String): Boolean
    suspend fun recordLearningCommitIfAbsent(logicalOperationKey: String, committedAtEpochMs: Long): Boolean

    suspend fun isPersonaVoiceInferred(personaUuid: String): Boolean
    suspend fun markPersonaVoiceInferred(personaUuid: String)

    suspend fun isStarterSampleCardSeeded(): Boolean
    suspend fun markStarterSampleCardSeeded()

    suspend fun clearAllUserContentForReplace()
}
