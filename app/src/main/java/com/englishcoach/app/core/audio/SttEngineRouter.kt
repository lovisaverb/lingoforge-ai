package com.englishcoach.app.core.audio

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale

sealed interface SttRouteDecision {
    data object UseOnDevice : SttRouteDecision
    data object UseSystemCloudWithConsent : SttRouteDecision
    data class RequireConsentOrOfflineFallback(
        val canOpenLanguageDownload: Boolean,
        val supportsTriggerDownload: Boolean,
        val reasonZh: String
    ) : SttRouteDecision
    data class FailedClosed(
        val errorMessageZh: String,
        val canOfferCloudConsent: Boolean,
        val canOfferDownload: Boolean
    ) : SttRouteDecision
}

interface SttEnvironmentProbe {
    val sdkInt: Int
    fun isOnDeviceAvailable(): Boolean
    fun isSystemRecognitionServiceAvailable(): Boolean
    fun canResolveDownloadSettings(): Boolean
    fun supportsApi33DownloadTrigger(): Boolean
}

class AndroidSttEnvironmentProbe(private val context: Context) : SttEnvironmentProbe {
    override val sdkInt: Int get() = Build.VERSION.SDK_INT

    override fun isOnDeviceAvailable(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            SpeechRecognizer.isOnDeviceRecognitionAvailable(context)

    override fun isSystemRecognitionServiceAvailable(): Boolean =
        SpeechRecognizer.isRecognitionAvailable(context)

    override fun canResolveDownloadSettings(): Boolean {
        val intent = Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA)
        val recognizerDownload = Intent("com.google.android.googlequicksearchbox.action.DOWNLOAD_OFFLINE_LANGUAGE")
        val pm = context.packageManager
        return pm.resolveActivity(recognizerDownload, PackageManager.MATCH_DEFAULT_ONLY) != null ||
            pm.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY) != null
    }

    override fun supportsApi33DownloadTrigger(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && isOnDeviceAvailable()
}

interface SystemRecognizerFactory {
    fun createOnDevice(): SpeechRecognizer
    fun createSystemCloud(): SpeechRecognizer
}

class SttPrivacyRouter(
    private val env: SttEnvironmentProbe
) {
    fun decideRoute(cloudSttConsented: Boolean, runtimeOfflineFailed: Boolean = false): SttRouteDecision {
        if (!runtimeOfflineFailed && env.sdkInt >= Build.VERSION_CODES.S && env.isOnDeviceAvailable()) {
            return SttRouteDecision.UseOnDevice
        }
        if (cloudSttConsented && env.isSystemRecognitionServiceAvailable()) {
            return SttRouteDecision.UseSystemCloudWithConsent
        }
        return if (runtimeOfflineFailed) {
            SttRouteDecision.FailedClosed(
                errorMessageZh = "手機本機英文離線語音模型尚未就緒，已停止辨識（未上傳雲端），可改用鍵盤輸入。",
                canOfferCloudConsent = env.isSystemRecognitionServiceAvailable(),
                canOfferDownload = env.supportsApi33DownloadTrigger() || env.canResolveDownloadSettings()
            )
        } else {
            SttRouteDecision.RequireConsentOrOfflineFallback(
                canOpenLanguageDownload = env.canResolveDownloadSettings(),
                supportsTriggerDownload = env.supportsApi33DownloadTrigger(),
                reasonZh = if (env.sdkInt < Build.VERSION_CODES.S) {
                    "此 Android 版本無系統本機離線辨識，使用系統語音辨識可能將原始語音送往系統雲端服務處理。"
                } else {
                    "尚未偵測到可用之本機離線語音辨識，系統語音辨識可能會將原始語音送往雲端處理。"
                }
            )
        }
    }
}

class AndroidSpeechRecognizerGateway(
    private val context: Context,
    private val privacyRouter: SttPrivacyRouter,
    private val onCoordinatorEvent: (CoordinatorEvent) -> Unit,
    private val onFailClosed: (SttRouteDecision) -> Unit,
    private val cloudConsentProvider: () -> Boolean
) : SpeechRecognizerGateway {

    private var recognizer: SpeechRecognizer? = null
    private var activeToken: Long = -1L
    private var usingOnDevice: Boolean = false
    private val _cloudInvocationCount = MutableStateFlow(0)
    val cloudInvocationCount: StateFlow<Int> = _cloudInvocationCount.asStateFlow()

    override fun startListening(token: Long) {
        val decision = privacyRouter.decideRoute(cloudConsentProvider(), runtimeOfflineFailed = false)
        when (decision) {
            is SttRouteDecision.UseOnDevice -> {
                usingOnDevice = true
                startInternal(token, onDevice = true)
            }
            is SttRouteDecision.UseSystemCloudWithConsent -> {
                usingOnDevice = false
                _cloudInvocationCount.value += 1
                startInternal(token, onDevice = false)
            }
            else -> {
                onFailClosed(decision)
                onCoordinatorEvent(CoordinatorEvent.OnSttError(token, -100, retryable = false))
            }
        }
    }

    private fun startInternal(token: Long, onDevice: Boolean) {
        runCatching { recognizer?.destroy() }
        val sr = if (onDevice && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
        } else {
            SpeechRecognizer.createSpeechRecognizer(context)
        }
        activeToken = token
        sr.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onError(error: Int) {
                val isMissingModel = usingOnDevice && (
                    error == SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED ||
                        error == SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE
                    )
                if (isMissingModel) {
                    // Fail-closed: NEVER silently fall back to cloud STT!
                    val decision = privacyRouter.decideRoute(
                        cloudSttConsented = false,
                        runtimeOfflineFailed = true
                    )
                    onFailClosed(decision)
                    onCoordinatorEvent(CoordinatorEvent.OnSttError(token, error, retryable = false))
                } else {
                    val retryable = error == SpeechRecognizer.ERROR_NO_MATCH ||
                        error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT ||
                        error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY
                    onCoordinatorEvent(CoordinatorEvent.OnSttError(token, error, retryable))
                }
            }

            override fun onResults(results: Bundle?) {
                val best = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                onCoordinatorEvent(CoordinatorEvent.OnSttFinalResults(token, best))
            }

            override fun onPartialResults(partialResults: Bundle?) {
                val partial = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                if (partial.isNotBlank()) {
                    onCoordinatorEvent(CoordinatorEvent.OnSttPartial(token, partial))
                }
            }

            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        recognizer = sr
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.US.toLanguageTag())
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, onDevice)
        }
        sr.startListening(intent)
    }

    override fun stopListening() {
        runCatching { recognizer?.stopListening() }
    }

    override fun cancel() {
        runCatching { recognizer?.cancel() }
        runCatching { recognizer?.destroy() }
        recognizer = null
    }
}
