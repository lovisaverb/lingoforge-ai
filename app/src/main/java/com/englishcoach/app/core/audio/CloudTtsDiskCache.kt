package com.englishcoach.app.core.audio

import android.content.Context
import android.media.MediaPlayer
import android.media.PlaybackParams
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import com.englishcoach.app.core.model.DataCategory
import com.englishcoach.app.core.model.ProviderId
import com.englishcoach.app.core.model.TtsProvider
import com.englishcoach.app.core.model.VoiceAge
import com.englishcoach.app.core.model.VoiceGender
import com.englishcoach.app.core.security.AuthorizedOriginGuard
import com.englishcoach.app.core.security.CredentialSlotState
import com.englishcoach.app.core.security.CredentialVault
import com.englishcoach.app.core.security.ProviderConsentChecker
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

const val FISH_TTS_MODEL = "s2.1-pro-free"
const val ELEVENLABS_TTS_MODEL = "eleven_turbo_v2_5"

class CloudTtsHttpException(
    val provider: TtsProvider,
    val httpCode: Int
) : RuntimeException("HTTP $httpCode")

class CloudFallbackDeduplicator {
    private val shownKeys = ConcurrentHashMap.newKeySet<String>()

    fun shouldNotify(provider: TtsProvider, reasonKey: String): Boolean =
        shownKeys.add("${provider.name}:$reasonKey")
}

internal fun buildFishAudioRequestJson(text: String, voiceId: String): String = buildJsonObject {
    put("text", text)
    if (voiceId.isNotBlank()) {
        put("reference_id", voiceId.trim())
    }
    put("format", "mp3")
}.toString()

internal fun formatCloudTtsFallbackNotice(
    provider: TtsProvider,
    error: Throwable?
): Pair<String, String> {
    val providerName = when (provider) {
        TtsProvider.FISH_AUDIO -> "Fish Audio"
        TtsProvider.ELEVENLABS -> "ElevenLabs"
        TtsProvider.ANDROID_NATIVE -> "手機語音"
    }
    val httpErr = error as? CloudTtsHttpException
    if (httpErr != null) {
        return when (httpErr.httpCode) {
            402 -> {
                val msg = if (provider == TtsProvider.FISH_AUDIO) {
                    "Fish Audio API 點數不足，已改用手機內建語音（免費模型可能已結束，可到 fish.audio 儲值 API 點數）"
                } else {
                    "ElevenLabs API 點數不足，已改用手機內建語音"
                }
                "http_402" to msg
            }
            401, 403 -> "http_auth" to "$providerName 金鑰無效或權限不足，已改用手機內建語音"
            404 -> "http_404" to "$providerName 找不到這個聲音 ID，已改用手機內建語音"
            else -> "http_${httpErr.httpCode}" to "$providerName 語音暫時無法使用 (HTTP ${httpErr.httpCode})，已改用手機內建語音"
        }
    }
    return "other" to "$providerName 語音暫時無法使用，已改用手機內建語音"
}

internal fun executeCloudTtsHttpRequest(
    httpClient: OkHttpClient,
    provider: TtsProvider,
    authorizedUrl: HttpUrl,
    apiKey: String,
    voiceId: String,
    text: String,
    json: Json = Json { ignoreUnknownKeys = true },
    onCallCreated: (Call) -> Unit = {}
): ByteArray {
    val builder = Request.Builder().url(authorizedUrl)
    val bodyStr = if (provider == TtsProvider.ELEVENLABS) {
        builder.header("xi-api-key", apiKey)
        json.encodeToString(
            buildJsonObject {
                put("text", text)
                put("model_id", ELEVENLABS_TTS_MODEL)
            }
        )
    } else {
        builder.header("Authorization", "Bearer $apiKey")
        builder.header("model", FISH_TTS_MODEL)
        buildFishAudioRequestJson(text, voiceId)
    }
    val req = builder
        .post(bodyStr.toRequestBody("application/json; charset=utf-8".toMediaType()))
        .build()
    val call = httpClient.newCall(req)
    onCallCreated(call)
    return call.execute().use { resp ->
        if (!resp.isSuccessful) throw CloudTtsHttpException(provider, resp.code)
        resp.body.bytes()
    }
}

data class CloudTtsCacheKey(
    val provider: TtsProvider,
    val modelId: String,
    val voiceId: String,
    val language: String,
    val speed: Float,
    val synthesisParams: String,
    val format: String = "mp3_44100_128",
    val text: String
) {
    fun sha256Hex(): String {
        val raw = listOf(
            provider.name,
            modelId,
            voiceId,
            language,
            "%.2f".format(Locale.US, speed),
            synthesisParams,
            format,
            text
        ).joinToString("|")
        val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }
}

class CloudTtsDiskCache(
    private val cacheDir: File,
    private val maxBytes: Long = 200L * 1024L * 1024L
) {
    private val root = File(cacheDir, "tts_cache").apply { mkdirs() }
    private val mutex = Mutex()
    private val inFlight = ConcurrentHashMap<String, Deferred<Result<File>>>()
    private val pinnedFiles = ConcurrentHashMap.newKeySet<String>()

    fun pinFile(file: File) {
        pinnedFiles += file.absolutePath
    }

    fun unpinFile(file: File) {
        pinnedFiles -= file.absolutePath
    }

    suspend fun getOrFetch(
        scope: CoroutineScope,
        key: CloudTtsCacheKey,
        fetcher: suspend () -> ByteArray
    ): Result<File> {
        val hash = key.sha256Hex()
        val target = File(root, "$hash.mp3")
        if (target.exists() && target.length() > 0L) {
            target.setLastModified(System.currentTimeMillis())
            return Result.success(target)
        }

        val created = CompletableDeferred<Result<File>>()
        val existing = inFlight.putIfAbsent(hash, created)
        if (existing != null) {
            return existing.await()
        }

        scope.async(Dispatchers.IO) {
            val result = runCatching {
                val bytes = fetcher()
                val tmp = File(root, "$hash.mp3.tmp")
                tmp.writeBytes(bytes)
                if (target.exists()) target.delete()
                if (!tmp.renameTo(target)) {
                    tmp.copyTo(target, overwrite = true)
                    tmp.delete()
                }
                evictIfOverLimit()
                target
            }
            created.complete(result)
            inFlight.remove(hash)
            result
        }
        return created.await()
    }

    private suspend fun evictIfOverLimit() {
        mutex.withLock {
            val files = root.listFiles()?.filter { it.isFile && it.name.endsWith(".mp3") } ?: return
            var total = files.sumOf { it.length() }
            if (total <= maxBytes) return
            val oldestFirst = files.sortedBy { it.lastModified() }
            for (f in oldestFirst) {
                if (total <= maxBytes) break
                if (f.absolutePath !in pinnedFiles) {
                    val len = f.length()
                    if (f.delete()) total -= len
                }
            }
        }
    }
}

data class InstalledVoiceOption(
    val name: String,
    val localeTag: String,
    val requiresNetwork: Boolean
)

interface CoachTtsSpeaker {
    suspend fun speak(
        text: String,
        ttsProvider: TtsProvider,
        voiceId: String,
        nativeAccentTag: String,
        speed: Float,
        voiceGender: VoiceGender = VoiceGender.NEUTRAL,
        voiceAge: VoiceAge = VoiceAge.ADULT,
        onFallbackNotice: (String) -> Unit = {}
    )
}

class NativeAndCloudTtsManager(
    private val context: Context,
    private val scope: CoroutineScope,
    private val httpClient: OkHttpClient,
    private val originGuard: AuthorizedOriginGuard,
    private val vault: CredentialVault,
    private val consentChecker: ProviderConsentChecker,
    private val diskCache: CloudTtsDiskCache,
    private val onCoordinatorEvent: (CoordinatorEvent) -> Unit
) : PlaybackGateway, CoachTtsSpeaker {

    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var mediaPlayer: MediaPlayer? = null
    private var currentPinnedFile: File? = null
    private var activeCloudCall: Call? = null
    private var availableVoices: List<InstalledVoiceOption> = emptyList()
    private val json = Json { ignoreUnknownKeys = true }
    private val fallbackDeduplicator = CloudFallbackDeduplicator()

    fun initializeNativeTts(onVoicesUpdated: (List<InstalledVoiceOption>, Boolean) -> Unit) {
        if (tts != null) {
            onVoicesUpdated(availableVoices, ttsReady)
            return
        }
        tts = TextToSpeech(context) { status ->
            ttsReady = status == TextToSpeech.SUCCESS
            if (ttsReady) {
                availableVoices = runCatching {
                    tts?.voices?.filter { it.locale.language.equals("en", ignoreCase = true) }
                        ?.map { v: Voice ->
                            InstalledVoiceOption(
                                name = v.name,
                                localeTag = v.locale.toLanguageTag(),
                                requiresNetwork = v.isNetworkConnectionRequired
                            )
                        }.orEmpty()
                }.getOrDefault(emptyList())
            }
            onVoicesUpdated(availableVoices, ttsReady)
        }
    }

    override suspend fun speak(
        text: String,
        ttsProvider: TtsProvider,
        voiceId: String,
        nativeAccentTag: String,
        speed: Float,
        voiceGender: VoiceGender,
        voiceAge: VoiceAge,
        onFallbackNotice: (String) -> Unit
    ) {
        onCoordinatorEvent(
            CoordinatorEvent.StartPromptPlayback(
                source = if (ttsProvider == TtsProvider.ANDROID_NATIVE) PromptAudioSource.TTS else PromptAudioSource.MEDIA
            ) { token ->
                scope.launch {
                    when (ttsProvider) {
                        TtsProvider.ANDROID_NATIVE -> speakNative(token, text, nativeAccentTag, speed, voiceGender)
                        TtsProvider.FISH_AUDIO,
                        TtsProvider.ELEVENLABS -> {
                            val res = fetchAndPlayCloud(
                                token = token,
                                provider = ttsProvider,
                                voiceId = voiceId,
                                language = nativeAccentTag,
                                speed = speed,
                                text = text,
                                voiceGender = voiceGender,
                                voiceAge = voiceAge
                            )
                            if (res.isFailure) {
                                val (reasonKey, msg) = formatCloudTtsFallbackNotice(ttsProvider, res.exceptionOrNull())
                                if (fallbackDeduplicator.shouldNotify(ttsProvider, reasonKey)) {
                                    onFallbackNotice(msg)
                                }
                                speakNative(token, text, nativeAccentTag, speed, voiceGender)
                            }
                        }
                    }
                }
            }
        )
    }

    private fun speakNative(
        token: Long,
        text: String,
        accentTag: String,
        speed: Float,
        voiceGender: VoiceGender = VoiceGender.NEUTRAL
    ) {
        val engine = tts
        if (engine == null || !ttsReady) {
            onCoordinatorEvent(CoordinatorEvent.PromptPlaybackFinished(token))
            return
        }
        val preferredVoiceName = VoiceCatalog.selectAndroidNativeVoiceName(availableVoices, accentTag, voiceGender)
        val matchedVoice = if (preferredVoiceName != null) {
            runCatching { engine.voices?.firstOrNull { it.name == preferredVoiceName } }.getOrNull()
        } else null
        if (matchedVoice != null) {
            engine.setVoice(matchedVoice)
        } else {
            val locale = Locale.forLanguageTag(accentTag)
            val langSupport = engine.setLanguage(locale)
            if (langSupport == TextToSpeech.LANG_MISSING_DATA || langSupport == TextToSpeech.LANG_NOT_SUPPORTED) {
                engine.setLanguage(Locale.US)
            }
        }
        engine.setSpeechRate(speed.coerceIn(0.6f, 1.5f))
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}
            override fun onDone(utteranceId: String?) {
                onCoordinatorEvent(CoordinatorEvent.PromptPlaybackFinished(token))
            }
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                onCoordinatorEvent(CoordinatorEvent.PromptPlaybackFinished(token))
            }
            override fun onError(utteranceId: String?, errorCode: Int) {
                onCoordinatorEvent(CoordinatorEvent.PromptPlaybackFinished(token))
            }
        })
        engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, "utt_$token")
    }

    private suspend fun fetchAndPlayCloud(
        token: Long,
        provider: TtsProvider,
        voiceId: String,
        language: String,
        speed: Float,
        text: String,
        voiceGender: VoiceGender = VoiceGender.NEUTRAL,
        voiceAge: VoiceAge = VoiceAge.ADULT
    ): Result<Unit> = runCatching {
        val pid = if (provider == TtsProvider.ELEVENLABS) ProviderId.ELEVENLABS else ProviderId.FISH_AUDIO
        val slot = vault.getSlotState(pid)
        val apiKey = (slot as? CredentialSlotState.Valid)?.apiKey
            ?: error("尚未設定 ${pid.name} API Key")
        val targetVoice = VoiceCatalog.resolveCloudVoiceId(provider, voiceId, voiceGender, voiceAge)
        val modelId = if (provider == TtsProvider.ELEVENLABS) ELEVENLABS_TTS_MODEL else FISH_TTS_MODEL
        val cacheKey = CloudTtsCacheKey(
            provider = provider,
            modelId = modelId,
            voiceId = targetVoice.ifBlank { "none" },
            language = language,
            speed = speed,
            synthesisParams = "default",
            text = text
        )

        val file = diskCache.getOrFetch(scope, cacheKey) {
            withContext(Dispatchers.IO) {
                val rawUrl = if (provider == TtsProvider.ELEVENLABS) {
                    "https://api.elevenlabs.io/v1/text-to-speech/$targetVoice?output_format=mp3_44100_128"
                } else {
                    "https://api.fish.audio/v1/tts"
                }
                val authorizedUrl = originGuard.authorize(pid, DataCategory.CLOUD_TTS, rawUrl, consentChecker)
                executeCloudTtsHttpRequest(
                    httpClient = httpClient,
                    provider = provider,
                    authorizedUrl = authorizedUrl,
                    apiKey = apiKey,
                    voiceId = targetVoice,
                    text = text,
                    json = json,
                    onCallCreated = { activeCloudCall = it }
                )
            }
        }.getOrThrow()

        withContext(Dispatchers.Main) {
            playMp3File(token, file, speed)
        }
    }

    private fun playMp3File(token: Long, file: File, speed: Float) {
        releaseMediaPlayer()
        diskCache.pinFile(file)
        currentPinnedFile = file
        val mp = MediaPlayer().apply {
            setDataSource(file.absolutePath)
            prepare()
            runCatching {
                playbackParams = PlaybackParams().setSpeed(speed.coerceIn(0.6f, 1.5f))
            }
            setOnCompletionListener {
                releaseMediaPlayer()
                onCoordinatorEvent(CoordinatorEvent.PromptPlaybackFinished(token))
            }
            setOnErrorListener { _, _, _ ->
                releaseMediaPlayer()
                onCoordinatorEvent(CoordinatorEvent.PromptPlaybackFinished(token))
                true
            }
            start()
        }
        mediaPlayer = mp
    }

    private fun releaseMediaPlayer() {
        currentPinnedFile?.let { diskCache.unpinFile(it) }
        currentPinnedFile = null
        runCatching { mediaPlayer?.stop() }
        runCatching { mediaPlayer?.release() }
        mediaPlayer = null
    }

    override fun stopAllPlaybackAndDownloads() {
        activeCloudCall?.cancel()
        activeCloudCall = null
        runCatching { tts?.stop() }
        releaseMediaPlayer()
    }

    fun shutdown() {
        stopAllPlaybackAndDownloads()
        runCatching { tts?.shutdown() }
        tts = null
    }
}
