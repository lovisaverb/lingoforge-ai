package com.englishcoach.app

import android.os.Build
import com.englishcoach.app.core.audio.*
import com.englishcoach.app.core.model.ExamTaskKind
import com.englishcoach.app.feature.exam.*
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class Gate2AudioCoordinatorAndSttPrivacyTest {

    @Test
    fun typingStopsPlaybackOnly_zeroMicStarts_andNonBlockingStopFinishesCleanly() = runTest {
        val clock = FakeClock()
        var stopPlaybackCalls = 0
        val sttStarts = mutableListOf<Long>()
        var sttStopCalled = false
        val committed = mutableListOf<String>()
        val stoppedReasons = mutableListOf<String?>()

        val coord = AudioSessionCoordinator(
            scope = backgroundScope,
            clock = clock,
            playbackGateway = object : PlaybackGateway {
                override fun stopAllPlaybackAndDownloads() { stopPlaybackCalls++ }
            },
            sttGateway = object : SpeechRecognizerGateway {
                override fun startListening(token: Long) { sttStarts += token }
                override fun stopListening() { sttStopCalled = true }
                override fun cancel() {}
            },
            examRecorderGateway = object : ExamRecorderGateway {
                override fun startRecording(token: Long, attemptId: String) = true
                override fun stopRecording(attemptId: String) = true
            },
            listener = object : CoordinatorListener {
                override fun onSttSegmentCommitted(segment: String) { committed += segment }
                override fun onSttPartialUpdated(partial: String) {}
                override fun onSttStopped(reason: String?) { stoppedReasons += reason }
                override fun onPromptPlaybackCompleted(token: Long) {}
                override fun onExamRecorderStarted(token: Long, attemptId: String) {}
                override fun onExamRecordingStopped(attemptId: String, stopSucceeded: Boolean) {}
                override fun onExamDeviceInterrupted(attemptId: String, reason: String) {}
            }
        )

        // Start prompt playback, then user types -> StopPlaybackOnly -> ZERO mic starts!
        var playToken = -1L
        coord.dispatch(CoordinatorEvent.StartPromptPlayback(PromptAudioSource.TTS) { playToken = it })
        runCurrent()
        assertTrue(coord.state.value is AudioCoordState.PlayingPrompt)

        coord.dispatch(CoordinatorEvent.StopPlaybackOnly)
        runCurrent()
        assertEquals(AudioCoordState.Idle, coord.state.value)
        assertEquals(0, sttStarts.size)
        assertTrue(stopPlaybackCalls >= 2)

        // Now tap Mic -> StartStt -> Manual Stop -> non-blocking StoppingStt -> OnSttFinalResults finishes cleanly!
        coord.dispatch(CoordinatorEvent.StartStt(autoRestart = true))
        runCurrent()
        val sttToken = (coord.state.value as AudioCoordState.ListeningStt).token
        assertEquals(1, sttStarts.size)

        coord.dispatch(CoordinatorEvent.StopSttManual)
        runCurrent()
        assertTrue(sttStopCalled)
        assertTrue(coord.state.value is AudioCoordState.StoppingStt)

        // Final results arrive asynchronously from callback while in StoppingStt -> no deadlock, phrase committed!
        coord.dispatch(CoordinatorEvent.OnSttFinalResults(sttToken, "The shop is only cash"))
        runCurrent()
        assertEquals(AudioCoordState.Idle, coord.state.value)
        assertEquals(listOf("The shop is only cash"), committed)
        assertEquals(1, stoppedReasons.size)
    }

    @Test
    fun bluetoothUnplugInterruptsExamWithoutPenalty_andZeroPrepExamStopsAtExactDeadline() = runTest {
        val clock = FakeClock()
        var interruptedAttempt: String? = null
        val coord = AudioSessionCoordinator(
            scope = backgroundScope,
            clock = clock,
            playbackGateway = object : PlaybackGateway { override fun stopAllPlaybackAndDownloads() {} },
            sttGateway = object : SpeechRecognizerGateway {
                override fun startListening(token: Long) {}
                override fun stopListening() {}
                override fun cancel() {}
            },
            examRecorderGateway = object : ExamRecorderGateway {
                override fun startRecording(token: Long, attemptId: String) = true
                override fun stopRecording(attemptId: String) = true
            },
            listener = object : CoordinatorListener {
                override fun onSttSegmentCommitted(segment: String) {}
                override fun onSttPartialUpdated(partial: String) {}
                override fun onSttStopped(reason: String?) {}
                override fun onPromptPlaybackCompleted(token: Long) {}
                override fun onExamRecorderStarted(token: Long, attemptId: String) {}
                override fun onExamRecordingStopped(attemptId: String, stopSucceeded: Boolean) {}
                override fun onExamDeviceInterrupted(attemptId: String, reason: String) {
                    interruptedAttempt = attemptId
                }
            }
        )

        coord.dispatch(CoordinatorEvent.StartExamRecording("att-bt-1"))
        runCurrent()
        assertTrue(coord.state.value is AudioCoordState.RecordingExam)

        coord.dispatch(CoordinatorEvent.OnDeviceInterruption("藍牙音訊裝置已斷線"))
        runCurrent()
        assertEquals("att-bt-1", interruptedAttempt)
        assertEquals(AudioCoordState.Idle, coord.state.value)

        // Verify ExamStateReducer for 0s-prep 8s TOEFL L&R: waits for PromptPlaybackFinished & RecorderStarted, stops at exact 8.0s
        val item = ExamConfigItem(
            index = 0,
            taskKind = ExamTaskKind.TOEFL_LISTEN_REPEAT,
            titleZh = "L&R 1",
            promptText = "Welcome.",
            prepSeconds = 0,
            speakSeconds = 8,
            audioPlayCount = 1
        )
        val reducer = ExamStateReducer(listOf(item), clock)
        var s = reducer.reduce(ExamFlowState.Idle, ExamReducerAction.StartSession)
        assertTrue(s is ExamFlowState.PlayingPromptAudio)

        // Unified PromptPlaybackFinished moves to Recording(started=false); countdown NOT armed yet
        s = reducer.reduce(s, ExamReducerAction.PromptPlaybackFinished(1))
        assertTrue(s is ExamFlowState.Recording && !s.started)

        // RecorderStarted arms exact 8000ms deadline
        s = reducer.reduce(s, ExamReducerAction.RecorderStarted("att-lr-1"))
        val rec = s as ExamFlowState.Recording
        assertTrue(rec.started)
        assertEquals(clock.elapsedRealtimeMs() + 8000L, rec.deadlineMs)

        // At 7999ms: still recording (haptic warning triggered at 5s)
        clock.advanceMs(7999L)
        s = reducer.reduce(s, ExamReducerAction.Tick(clock.elapsedRealtimeMs()))
        assertTrue(s is ExamFlowState.Recording && s.hapticSentAt5s)

        // At exact 8000ms: transitions immediately to FinalizingAudio (zero +800ms tail!)
        clock.advanceMs(1L)
        s = reducer.reduce(s, ExamReducerAction.Tick(clock.elapsedRealtimeMs()))
        assertTrue(s is ExamFlowState.FinalizingAudio)

        // Sealing branches directly to CompletedSession without routing through Interrupted!
        s = reducer.reduce(s, ExamReducerAction.AudioSealed(true))
        assertEquals(ExamFlowState.CompletedSession, s)
    }

    @Test
    fun offlineSttMissingModelApi31AndDownloadFailureApi33_neverStartCloudSttWithoutConsent() {
        // Case 1: API 32 has on-device service, runtime returns missing English model -> fail-closed, 0 cloud starts
        val router32 = SttPrivacyRouter(object : SttEnvironmentProbe {
            override val sdkInt = Build.VERSION_CODES.S_V2
            override fun isOnDeviceAvailable() = true
            override fun isSystemRecognitionServiceAvailable() = true
            override fun canResolveDownloadSettings() = true
            override fun supportsApi33DownloadTrigger() = false
        })
        val decision32 = router32.decideRoute(cloudSttConsented = false, runtimeOfflineFailed = true)
        assertTrue(decision32 is SttRouteDecision.FailedClosed)
        assertFalse(decision32 is SttRouteDecision.UseSystemCloudWithConsent)

        // Case 2: API 33+ model download fails and user has NOT consented to cloud -> RequireConsentOrOfflineFallback / FailedClosed
        val router33 = SttPrivacyRouter(object : SttEnvironmentProbe {
            override val sdkInt = Build.VERSION_CODES.TIRAMISU
            override fun isOnDeviceAvailable() = false
            override fun isSystemRecognitionServiceAvailable() = true
            override fun canResolveDownloadSettings() = false
            override fun supportsApi33DownloadTrigger() = false
        })
        val decision33 = router33.decideRoute(cloudSttConsented = false, runtimeOfflineFailed = false)
        assertTrue(decision33 is SttRouteDecision.RequireConsentOrOfflineFallback)
        assertFalse((decision33 as SttRouteDecision.RequireConsentOrOfflineFallback).canOpenLanguageDownload)

        // Only when user EXPLICITLY consents does cloud route unlock
        val consented = router33.decideRoute(cloudSttConsented = true, runtimeOfflineFailed = false)
        assertEquals(SttRouteDecision.UseSystemCloudWithConsent, consented)
    }
}
