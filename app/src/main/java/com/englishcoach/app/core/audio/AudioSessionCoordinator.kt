package com.englishcoach.app.core.audio

import com.englishcoach.app.core.model.MonotonicClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

sealed interface AudioCoordState {
    data object Idle : AudioCoordState
    data class PlayingPrompt(val token: Long, val source: PromptAudioSource) : AudioCoordState
    data class ListeningStt(val token: Long, val autoRestart: Boolean) : AudioCoordState
    data class StoppingStt(val token: Long, val deadlineMs: Long) : AudioCoordState
    data class RecordingExam(val token: Long, val attemptId: String) : AudioCoordState
    data class StoppingExam(val token: Long, val attemptId: String) : AudioCoordState
}

enum class PromptAudioSource {
    TTS,
    MEDIA
}

sealed interface CoordinatorEvent {
    data class StartPromptPlayback(
        val source: PromptAudioSource,
        val onStartPlayback: (Long) -> Unit
    ) : CoordinatorEvent

    data class PromptPlaybackFinished(val token: Long) : CoordinatorEvent
    data object StopPlaybackOnly : CoordinatorEvent

    data class StartStt(val autoRestart: Boolean = true) : CoordinatorEvent
    data object StopSttManual : CoordinatorEvent
    data class OnSttPartial(val token: Long, val partial: String) : CoordinatorEvent
    data class OnSttFinalResults(val token: Long, val text: String) : CoordinatorEvent
    data class OnSttError(val token: Long, val errorCode: Int, val retryable: Boolean) : CoordinatorEvent
    data class SttStopTimeout(val token: Long) : CoordinatorEvent

    data class StartExamRecording(val attemptId: String) : CoordinatorEvent
    data class RecorderStarted(val token: Long, val attemptId: String) : CoordinatorEvent
    data class StopExamRecording(val attemptId: String) : CoordinatorEvent
    data class OnDeviceInterruption(val reason: String) : CoordinatorEvent
}

interface SpeechRecognizerGateway {
    fun startListening(token: Long)
    fun stopListening()
    fun cancel()
}

interface PlaybackGateway {
    fun stopAllPlaybackAndDownloads()
}

interface ExamRecorderGateway {
    fun startRecording(token: Long, attemptId: String): Boolean
    fun stopRecording(attemptId: String): Boolean
}

interface CoordinatorListener {
    fun onSttSegmentCommitted(segment: String)
    fun onSttPartialUpdated(partial: String)
    fun onSttStopped(reason: String?)
    fun onPromptPlaybackCompleted(token: Long)
    fun onExamRecorderStarted(token: Long, attemptId: String)
    fun onExamRecordingStopped(attemptId: String, stopSucceeded: Boolean)
    fun onExamDeviceInterrupted(attemptId: String, reason: String)
}

class AudioSessionCoordinator(
    private val scope: CoroutineScope,
    private val clock: MonotonicClock,
    private val playbackGateway: PlaybackGateway,
    private val sttGateway: SpeechRecognizerGateway,
    private val examRecorderGateway: ExamRecorderGateway,
    private val listener: CoordinatorListener,
    private val stopTimeoutMs: Long = 1500L
) {
    private val _state = MutableStateFlow<AudioCoordState>(AudioCoordState.Idle)
    val state: StateFlow<AudioCoordState> = _state.asStateFlow()

    private val queue = Channel<CoordinatorEvent>(Channel.UNLIMITED)
    private var currentToken: Long = 0L
    private var sttRetryJob: Job? = null
    private var sttStopTimeoutJob: Job? = null
    private var sttRetryCount: Int = 0

    init {
        scope.launch {
            for (event in queue) {
                handleEvent(event)
            }
        }
    }

    fun dispatch(event: CoordinatorEvent) {
        queue.trySend(event)
    }

    private fun nextToken(): Long {
        currentToken += 1L
        return currentToken
    }

    private fun cancelSttTimers() {
        sttRetryJob?.cancel()
        sttRetryJob = null
        sttStopTimeoutJob?.cancel()
        sttStopTimeoutJob = null
    }

    private fun handleEvent(event: CoordinatorEvent) {
        when (event) {
            is CoordinatorEvent.StartPromptPlayback -> {
                if (_state.value is AudioCoordState.RecordingExam ||
                    _state.value is AudioCoordState.ListeningStt
                ) {
                    return
                }
                cancelSttTimers()
                playbackGateway.stopAllPlaybackAndDownloads()
                val token = nextToken()
                _state.value = AudioCoordState.PlayingPrompt(token, event.source)
                event.onStartPlayback(token)
            }

            is CoordinatorEvent.PromptPlaybackFinished -> {
                val cur = _state.value
                if (cur is AudioCoordState.PlayingPrompt && cur.token == event.token) {
                    _state.value = AudioCoordState.Idle
                    listener.onPromptPlaybackCompleted(event.token)
                }
            }

            is CoordinatorEvent.StopPlaybackOnly -> {
                // Typing stops TTS/audio playback ONLY; NEVER opens mic or starts STT.
                playbackGateway.stopAllPlaybackAndDownloads()
                if (_state.value is AudioCoordState.PlayingPrompt) {
                    nextToken()
                    _state.value = AudioCoordState.Idle
                }
            }

            is CoordinatorEvent.StartStt -> {
                val cur = _state.value
                if (cur is AudioCoordState.RecordingExam || cur is AudioCoordState.StoppingExam) return
                cancelSttTimers()
                playbackGateway.stopAllPlaybackAndDownloads()
                sttRetryCount = 0
                val token = nextToken()
                _state.value = AudioCoordState.ListeningStt(token, event.autoRestart)
                sttGateway.startListening(token)
            }

            is CoordinatorEvent.StopSttManual -> {
                val cur = _state.value
                if (cur is AudioCoordState.ListeningStt) {
                    // Non-blocking transition: cancel retry, request stop, yield actor loop immediately.
                    sttRetryJob?.cancel()
                    sttRetryJob = null
                    val deadline = clock.elapsedRealtimeMs() + stopTimeoutMs
                    _state.value = AudioCoordState.StoppingStt(cur.token, deadline)
                    sttGateway.stopListening()
                    sttStopTimeoutJob?.cancel()
                    val stopToken = cur.token
                    sttStopTimeoutJob = scope.launch {
                        delay(stopTimeoutMs)
                        dispatch(CoordinatorEvent.SttStopTimeout(stopToken))
                    }
                }
            }

            is CoordinatorEvent.OnSttPartial -> {
                val cur = _state.value
                if (cur is AudioCoordState.ListeningStt && cur.token == event.token) {
                    listener.onSttPartialUpdated(event.partial)
                }
            }

            is CoordinatorEvent.OnSttFinalResults -> {
                val cur = _state.value
                when (cur) {
                    is AudioCoordState.ListeningStt -> {
                        if (cur.token != event.token) return
                        sttRetryCount = 0
                        if (event.text.isNotBlank()) listener.onSttSegmentCommitted(event.text.trim())
                        if (cur.autoRestart) {
                            val next = nextToken()
                            _state.value = AudioCoordState.ListeningStt(next, autoRestart = true)
                            sttGateway.startListening(next)
                        } else {
                            _state.value = AudioCoordState.Idle
                            listener.onSttStopped(null)
                        }
                    }
                    is AudioCoordState.StoppingStt -> {
                        if (cur.token != event.token) return
                        sttStopTimeoutJob?.cancel()
                        sttStopTimeoutJob = null
                        if (event.text.isNotBlank()) listener.onSttSegmentCommitted(event.text.trim())
                        nextToken()
                        _state.value = AudioCoordState.Idle
                        listener.onSttStopped(null)
                    }
                    else -> Unit
                }
            }

            is CoordinatorEvent.OnSttError -> {
                val cur = _state.value
                when (cur) {
                    is AudioCoordState.StoppingStt -> {
                        if (cur.token != event.token) return
                        sttStopTimeoutJob?.cancel()
                        sttStopTimeoutJob = null
                        nextToken()
                        _state.value = AudioCoordState.Idle
                        listener.onSttStopped(null)
                    }
                    is AudioCoordState.ListeningStt -> {
                        if (cur.token != event.token) return
                        if (cur.autoRestart && event.retryable && sttRetryCount < 2) {
                            val attempt = sttRetryCount
                            sttRetryCount++
                            val delayMs = if (attempt == 0) 300L else 800L
                            val expectedToken = cur.token
                            sttRetryJob?.cancel()
                            sttRetryJob = scope.launch {
                                delay(delayMs)
                                val still = _state.value
                                if (still is AudioCoordState.ListeningStt && still.token == expectedToken && still.autoRestart) {
                                    sttGateway.startListening(expectedToken)
                                }
                            }
                        } else {
                            nextToken()
                            _state.value = AudioCoordState.Idle
                            listener.onSttStopped("語音辨識錯誤 (${event.errorCode})")
                        }
                    }
                    else -> Unit
                }
            }

            is CoordinatorEvent.SttStopTimeout -> {
                val cur = _state.value
                if (cur is AudioCoordState.StoppingStt && cur.token == event.token) {
                    sttGateway.cancel()
                    nextToken()
                    _state.value = AudioCoordState.Idle
                    listener.onSttStopped(null)
                }
            }

            is CoordinatorEvent.StartExamRecording -> {
                cancelSttTimers()
                sttGateway.cancel()
                playbackGateway.stopAllPlaybackAndDownloads()
                val token = nextToken()
                _state.value = AudioCoordState.RecordingExam(token, event.attemptId)
                val started = examRecorderGateway.startRecording(token, event.attemptId)
                if (started) {
                    dispatch(CoordinatorEvent.RecorderStarted(token, event.attemptId))
                } else {
                    _state.value = AudioCoordState.Idle
                    listener.onExamDeviceInterrupted(event.attemptId, "無法開啟麥克風錄音")
                }
            }

            is CoordinatorEvent.RecorderStarted -> {
                val cur = _state.value
                if (cur is AudioCoordState.RecordingExam && cur.token == event.token) {
                    listener.onExamRecorderStarted(event.token, event.attemptId)
                }
            }

            is CoordinatorEvent.StopExamRecording -> {
                val cur = _state.value
                if (cur is AudioCoordState.RecordingExam && cur.attemptId == event.attemptId) {
                    _state.value = AudioCoordState.StoppingExam(cur.token, cur.attemptId)
                    val ok = examRecorderGateway.stopRecording(event.attemptId)
                    nextToken()
                    _state.value = AudioCoordState.Idle
                    listener.onExamRecordingStopped(event.attemptId, ok)
                }
            }

            is CoordinatorEvent.OnDeviceInterruption -> {
                cancelSttTimers()
                playbackGateway.stopAllPlaybackAndDownloads()
                when (val cur = _state.value) {
                    is AudioCoordState.ListeningStt,
                    is AudioCoordState.StoppingStt -> {
                        sttGateway.cancel()
                        nextToken()
                        _state.value = AudioCoordState.Idle
                        listener.onSttStopped(event.reason)
                    }
                    is AudioCoordState.RecordingExam -> {
                        examRecorderGateway.stopRecording(cur.attemptId)
                        nextToken()
                        _state.value = AudioCoordState.Idle
                        listener.onExamDeviceInterrupted(cur.attemptId, event.reason)
                    }
                    is AudioCoordState.PlayingPrompt -> {
                        nextToken()
                        _state.value = AudioCoordState.Idle
                    }
                    else -> Unit
                }
            }
        }
    }
}
