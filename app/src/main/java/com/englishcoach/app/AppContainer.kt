package com.englishcoach.app

import android.app.Application
import android.content.Context
import androidx.work.ListenableWorker
import com.englishcoach.app.core.audio.AndroidDeviceInterruptionMonitor
import com.englishcoach.app.core.audio.AndroidExamRecorderGateway
import com.englishcoach.app.core.audio.AndroidSpeechRecognizerGateway
import com.englishcoach.app.core.audio.AndroidSttEnvironmentProbe
import com.englishcoach.app.core.audio.AudioSessionCoordinator
import com.englishcoach.app.core.audio.CloudTtsDiskCache
import com.englishcoach.app.core.audio.CoordinatorEvent
import com.englishcoach.app.core.audio.CoordinatorListener
import com.englishcoach.app.core.audio.ExamSelfAudioPlayer
import com.englishcoach.app.core.audio.NativeAndCloudTtsManager
import com.englishcoach.app.core.audio.SttPrivacyRouter
import com.englishcoach.app.core.data.AndroidAudioContainerValidator
import com.englishcoach.app.core.data.BackupManager
import com.englishcoach.app.core.data.CoachStore
import com.englishcoach.app.core.data.ExamRecoveryReconciler
import com.englishcoach.app.core.data.SeedData
import com.englishcoach.app.core.data.SqliteCoachStore
import com.englishcoach.app.core.domain.FlashcardGrader
import com.englishcoach.app.core.domain.RoleplayEngine
import com.englishcoach.app.core.domain.RoleplayTurnValidator
import com.englishcoach.app.core.llm.AnthropicProvider
import com.englishcoach.app.core.llm.GeminiProvider
import com.englishcoach.app.core.llm.LlmProvider
import com.englishcoach.app.core.llm.LlmRequestExecutor
import com.englishcoach.app.core.llm.OpenAiCompatProvider
import com.englishcoach.app.core.model.ProviderId
import com.englishcoach.app.core.model.SystemMonotonicClock
import com.englishcoach.app.core.security.AndroidKeystoreCipherProvider
import com.englishcoach.app.core.security.AppPreferencesStore
import com.englishcoach.app.core.security.AuthorizedOriginGuard
import com.englishcoach.app.core.security.CredentialSlotState
import com.englishcoach.app.core.security.CredentialVault
import com.englishcoach.app.core.security.DataStoreCredentialBackingStore
import com.englishcoach.app.core.security.KeystoreCryptoEngine
import com.englishcoach.app.core.security.OriginSpec
import com.englishcoach.app.core.security.SecureHttpClientFactory
import com.englishcoach.app.feature.exam.ExamConfigLoader
import com.englishcoach.app.feature.exam.ExamTurnProcessOutcome
import com.englishcoach.app.feature.exam.ExamTurnProcessor
import com.englishcoach.app.core.llm.displayLabel
import com.englishcoach.app.core.model.PendingJobStatus
import com.englishcoach.app.feature.exam.WorkManagerBackgroundJobScheduler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.File

sealed interface AudioUiEvent {
    data class SttPartial(val text: String) : AudioUiEvent
    data class SttSegmentCommitted(val segment: String) : AudioUiEvent
    data class SttStopped(val reason: String?) : AudioUiEvent
    data class PromptPlaybackDone(val token: Long) : AudioUiEvent
    data class ExamRecorderStarted(val token: Long, val attemptId: String) : AudioUiEvent
    data class ExamRecordingSealed(val attemptId: String, val stopSucceeded: Boolean) : AudioUiEvent
    data class ExamDeviceInterrupted(val attemptId: String, val reason: String) : AudioUiEvent
}

class AppContainer(val context: Context, dbName: String = "lingoforge_coach.db") {
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val clock = SystemMonotonicClock

    val preferences = AppPreferencesStore.createAndroid(context)
    val cryptoEngine = KeystoreCryptoEngine(AndroidKeystoreCipherProvider())
    val vault = CredentialVault(cryptoEngine, DataStoreCredentialBackingStore.createAndroid(context))

    val originGuard = AuthorizedOriginGuard(
        customOriginProvider = {
            val url = kotlinx.coroutines.runBlocking { preferences.current().customOpenAiBaseUrl }
                .toHttpUrlOrNull() ?: return@AuthorizedOriginGuard null
            OriginSpec(url.scheme, url.host, url.port)
        },
        allowCustomCleartextProvider = {
            kotlinx.coroutines.runBlocking { preferences.current().allowCustomCleartextDev }
        }
    )

    val httpClientDefault = SecureHttpClientFactory.buildClient(25L, 25L)
    val store: CoachStore = SqliteCoachStore(context, dbName)
    val scheduler = WorkManagerBackgroundJobScheduler(context)
    val reconciler = ExamRecoveryReconciler(
        store = store,
        noBackupFilesDir = context.noBackupFilesDir,
        validator = AndroidAudioContainerValidator(),
        scheduler = scheduler,
        clock = clock
    )
    val backupManager = BackupManager(store, context.noBackupFilesDir, scheduler, clock)

    val executor = LlmRequestExecutor(store, clock)
    val validator = RoleplayTurnValidator()
    val roleplayEngine = RoleplayEngine(store, executor, validator, clock)
    val flashcardGrader = FlashcardGrader(store, executor, clock)
    val examTurnProcessor = ExamTurnProcessor(
        store = store,
        reconciler = reconciler,
        executor = executor,
        clock = clock,
        currentConfigProvider = { examType ->
            runCatching { ExamConfigLoader.loadFromAssets(context, examType) }.getOrNull()
        }
    )

    val ttsDiskCache = CloudTtsDiskCache(context.cacheDir)
    val sttPrivacyRouter = SttPrivacyRouter(AndroidSttEnvironmentProbe(context))

    private val _audioEvents = MutableSharedFlow<AudioUiEvent>(extraBufferCapacity = 32)
    val audioEvents: SharedFlow<AudioUiEvent> = _audioEvents.asSharedFlow()

    val ttsManager: NativeAndCloudTtsManager by lazy {
        NativeAndCloudTtsManager(
            context = context,
            scope = appScope,
            httpClient = httpClientDefault,
            originGuard = originGuard,
            vault = vault,
            consentChecker = preferences,
            diskCache = ttsDiskCache,
            onCoordinatorEvent = { coordinator.dispatch(it) }
        )
    }

    val sttGateway: AndroidSpeechRecognizerGateway by lazy {
        AndroidSpeechRecognizerGateway(
            context = context,
            privacyRouter = sttPrivacyRouter,
            onCoordinatorEvent = { coordinator.dispatch(it) },
            onFailClosed = { decision ->
                _audioEvents.tryEmit(
                    AudioUiEvent.SttStopped(
                        when (decision) {
                            is com.englishcoach.app.core.audio.SttRouteDecision.FailedClosed -> decision.errorMessageZh
                            is com.englishcoach.app.core.audio.SttRouteDecision.RequireConsentOrOfflineFallback -> decision.reasonZh
                            else -> null
                        }
                    )
                )
            },
            cloudConsentProvider = {
                kotlinx.coroutines.runBlocking { preferences.current().cloudSystemSttConsented }
            }
        )
    }

    val examPracticeDir: File
        get() = File(context.cacheDir, "exam_practice")

    fun clearExamPracticeCache() {
        runCatching {
            val dir = examPracticeDir
            if (dir.exists()) dir.deleteRecursively()
        }
    }

    val examRecorderGateway = AndroidExamRecorderGateway(context) { attemptId ->
        if (attemptId.startsWith(PRACTICE_RECORDING_PREFIX)) {
            val dir = examPracticeDir.apply { mkdirs() }
            File(dir, "$attemptId.m4a")
        } else {
            val gen = kotlinx.coroutines.runBlocking { store.getGlobalDbGeneration() }
            File(reconciler.generationDir(gen), "$attemptId.m4a.part")
        }
    }

    val coordinator: AudioSessionCoordinator by lazy {
        AudioSessionCoordinator(
            scope = appScope,
            clock = clock,
            playbackGateway = ttsManager,
            sttGateway = sttGateway,
            examRecorderGateway = examRecorderGateway,
            listener = object : CoordinatorListener {
                override fun onSttSegmentCommitted(segment: String) {
                    _audioEvents.tryEmit(AudioUiEvent.SttSegmentCommitted(segment))
                }
                override fun onSttPartialUpdated(partial: String) {
                    _audioEvents.tryEmit(AudioUiEvent.SttPartial(partial))
                }
                override fun onSttStopped(reason: String?) {
                    _audioEvents.tryEmit(AudioUiEvent.SttStopped(reason))
                }
                override fun onPromptPlaybackCompleted(token: Long) {
                    _audioEvents.tryEmit(AudioUiEvent.PromptPlaybackDone(token))
                }
                override fun onExamRecorderStarted(token: Long, attemptId: String) {
                    _audioEvents.tryEmit(AudioUiEvent.ExamRecorderStarted(token, attemptId))
                }
                override fun onExamRecordingStopped(attemptId: String, stopSucceeded: Boolean) {
                    _audioEvents.tryEmit(AudioUiEvent.ExamRecordingSealed(attemptId, stopSucceeded))
                }
                override fun onExamDeviceInterrupted(attemptId: String, reason: String) {
                    _audioEvents.tryEmit(AudioUiEvent.ExamDeviceInterrupted(attemptId, reason))
                }
            }
        )
    }

    val examSelfPlayer = ExamSelfAudioPlayer()
    val interruptionMonitor = AndroidDeviceInterruptionMonitor(context) { reason ->
        coordinator.dispatch(CoordinatorEvent.OnDeviceInterruption(reason))
    }

    internal var providerOverrideForTest: ((ProviderId) -> LlmProvider)? = null

    fun providerFor(id: ProviderId): LlmProvider {
        providerOverrideForTest?.invoke(id)?.let { return it }
        val factory = { timeout: Long -> SecureHttpClientFactory.buildClient(timeout, timeout) }
        return when (id) {
            ProviderId.GEMINI -> GeminiProvider(factory, originGuard, preferences)
            ProviderId.OPENAI -> OpenAiCompatProvider(ProviderId.OPENAI, { "https://api.openai.com" }, factory, originGuard, preferences)
            ProviderId.ANTHROPIC -> AnthropicProvider(factory, originGuard, preferences)
            ProviderId.KIMI -> OpenAiCompatProvider(ProviderId.KIMI, { "https://api.moonshot.ai" }, factory, originGuard, preferences)
            ProviderId.DEEPSEEK -> OpenAiCompatProvider(ProviderId.DEEPSEEK, { "https://api.deepseek.com" }, factory, originGuard, preferences)
            ProviderId.XAI -> OpenAiCompatProvider(ProviderId.XAI, { "https://api.x.ai" }, factory, originGuard, preferences)
            ProviderId.CUSTOM_OPENAI_COMPAT -> OpenAiCompatProvider(
                ProviderId.CUSTOM_OPENAI_COMPAT,
                { kotlinx.coroutines.runBlocking { preferences.current().customOpenAiBaseUrl } },
                factory,
                originGuard,
                preferences
            )
            ProviderId.FISH_AUDIO,
            ProviderId.ELEVENLABS -> GeminiProvider(factory, originGuard, preferences)
        }
    }

    fun initializeStartupAsync() {
        appScope.launch(Dispatchers.IO) {
            clearExamPracticeCache()
            reconciler.reconcileOnStartup()
            store.runInTransaction {
                if (store.listPersonas().isEmpty()) {
                    SeedData.builtInPersonas(clock.nowEpochMs()).forEach { store.upsertPersona(it) }
                }
                seedStarterMistakeCardIfNeeded(store, clock.nowEpochMs())
            }
        }
        ttsManager.initializeNativeTts { _, _ -> }
    }

    suspend fun executeBackgroundExamTurn(attemptId: String, jobId: String): ListenableWorker.Result {
        val prefs = preferences.current()
        val trId = prefs.examAudioProvider
        val evalId = prefs.activeLlmProvider
        if (prefs.activeLlmModel.isBlank() || (trId != ProviderId.OPENAI && prefs.examAudioModel.isBlank())) {
            markExamJobActionRequired(jobId, com.englishcoach.app.core.llm.MISSING_MODEL_PROMPT_ZH)
            return ListenableWorker.Result.success()
        }
        val trKey = (vault.getSlotState(trId) as? CredentialSlotState.Valid)?.apiKey
        if (trKey == null) {
            markExamJobActionRequired(jobId, "考試錄音轉文字需要 ${trId.displayLabel()} 金鑰，請到設定頁儲存")
            return ListenableWorker.Result.success()
        }
        val evalKey = (vault.getSlotState(evalId) as? CredentialSlotState.Valid)?.apiKey
        if (evalKey == null) {
            markExamJobActionRequired(jobId, "考試評分需要 ${evalId.displayLabel()} 金鑰，請到設定頁儲存")
            return ListenableWorker.Result.success()
        }

        val outcome = examTurnProcessor.processTurn(
            attemptId = attemptId,
            jobId = jobId,
            transcriptionProvider = providerFor(trId),
            transcriptionModel = prefs.examAudioModel,
            transcriptionKey = trKey,
            evalProvider = providerFor(evalId),
            evalModel = prefs.activeLlmModel,
            evalKey = evalKey
        )
        return when (outcome) {
            ExamTurnProcessOutcome.RETRYABLE_FAILURE -> ListenableWorker.Result.retry()
            ExamTurnProcessOutcome.COMPLETED,
            ExamTurnProcessOutcome.DISCARDED_STALE,
            ExamTurnProcessOutcome.ACTION_REQUIRED -> ListenableWorker.Result.success()
        }
    }

    private suspend fun markExamJobActionRequired(jobId: String, errorMsg: String) {
        val currentGen = store.getGlobalDbGeneration()
        store.runInTransaction {
            val cur = store.getPendingJob(jobId)
            if (cur != null && !cur.canceled && cur.capturedGlobalDbGeneration == currentGen) {
                store.upsertPendingJob(
                    cur.copy(
                        status = PendingJobStatus.RETRY_WAIT,
                        lastError = errorMsg,
                        updatedAtEpochMs = clock.nowEpochMs()
                    )
                )
            }
        }
    }
    companion object {
        const val PRACTICE_RECORDING_PREFIX = "practice_"
    }
}

class EnglishCoachApplication : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        container.initializeStartupAsync()
    }
}

internal suspend fun seedStarterMistakeCardIfNeeded(store: CoachStore, nowEpochMs: Long) {
    if (store.isStarterSampleCardSeeded()) return
    if (store.listMistakeCards().isEmpty()) {
        store.upsertMistakeCard(SeedData.starterSampleMistakeCard(nowEpochMs))
    }
    store.markStarterSampleCardSeeded()
}
