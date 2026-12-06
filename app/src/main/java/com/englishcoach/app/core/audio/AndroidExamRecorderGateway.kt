package com.englishcoach.app.core.audio

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import java.io.File

class AndroidExamRecorderGateway(
    private val context: Context,
    private val pathResolver: (attemptId: String) -> File
) : ExamRecorderGateway {

    private var recorder: MediaRecorder? = null
    private var activeAttemptId: String? = null

    override fun startRecording(token: Long, attemptId: String): Boolean {
        stopSilently()
        val outputFile = pathResolver(attemptId)
        outputFile.parentFile?.mkdirs()
        return try {
            @Suppress("DEPRECATION")
            val mr = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                MediaRecorder(context)
            } else {
                MediaRecorder()
            }
            mr.setAudioSource(MediaRecorder.AudioSource.MIC)
            mr.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            mr.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            mr.setAudioSamplingRate(16_000)
            mr.setAudioEncodingBitRate(32_000)
            mr.setAudioChannels(1)
            mr.setOutputFile(outputFile.absolutePath)
            mr.prepare()
            mr.start()
            recorder = mr
            activeAttemptId = attemptId
            true
        } catch (_: Throwable) {
            stopSilently()
            outputFile.delete()
            false
        }
    }

    override fun stopRecording(attemptId: String): Boolean {
        val mr = recorder ?: return false
        if (activeAttemptId != attemptId) return false
        recorder = null
        activeAttemptId = null
        return try {
            mr.stop()
            true
        } catch (_: RuntimeException) {
            false
        } finally {
            runCatching { mr.release() }
        }
    }

    private fun stopSilently() {
        val mr = recorder
        recorder = null
        activeAttemptId = null
        if (mr != null) {
            runCatching { mr.stop() }
            runCatching { mr.release() }
        }
    }
}

class ExamSelfAudioPlayer {
    private var player: MediaPlayer? = null

    fun play(file: File, onDone: () -> Unit, onError: (String) -> Unit) {
        stop()
        if (!file.exists()) {
            onError("找不到本機錄音檔")
            return
        }
        try {
            player = MediaPlayer().apply {
                setDataSource(file.absolutePath)
                prepare()
                setOnCompletionListener {
                    stop()
                    onDone()
                }
                setOnErrorListener { _, what, _ ->
                    stop()
                    onError("播放失敗 ($what)")
                    true
                }
                start()
            }
        } catch (t: Throwable) {
            stop()
            onError(t.message ?: "播放異常")
        }
    }

    fun stop() {
        runCatching { player?.stop() }
        runCatching { player?.release() }
        player = null
    }
}

class AndroidDeviceInterruptionMonitor(
    private val context: Context,
    private val onInterruption: (String) -> Unit
) {
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private var bluetoothWasConnected = hasBluetoothAudioDevice()
    private var installed = false

    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        if (change == AudioManager.AUDIOFOCUS_LOSS ||
            change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT
        ) {
            onInterruption("系統音訊焦點被來電或其他媒體搶佔")
        }
    }

    private val focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
        .setOnAudioFocusChangeListener(focusListener)
        .build()

    private val deviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
            bluetoothWasConnected = hasBluetoothAudioDevice()
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
            val removedBt = removedDevices.orEmpty().any { isBluetoothType(it.type) }
            if (removedBt && bluetoothWasConnected && !hasBluetoothAudioDevice()) {
                bluetoothWasConnected = false
                onInterruption("藍牙音訊裝置已斷線")
            }
        }
    }

    private val processObserver = object : DefaultLifecycleObserver {
        override fun onStop(owner: LifecycleOwner) {
            // Bound to ProcessLifecycleOwner so Activity config changes (screen rotation) NEVER trigger this!
            onInterruption("App 進入背景或螢幕鎖定")
        }
    }

    fun startMonitoring() {
        if (installed) return
        installed = true
        bluetoothWasConnected = hasBluetoothAudioDevice()
        audioManager.requestAudioFocus(focusRequest)
        audioManager.registerAudioDeviceCallback(deviceCallback, Handler(Looper.getMainLooper()))
        ProcessLifecycleOwner.get().lifecycle.addObserver(processObserver)
    }

    fun stopMonitoring() {
        if (!installed) return
        installed = false
        runCatching { audioManager.abandonAudioFocusRequest(focusRequest) }
        runCatching { audioManager.unregisterAudioDeviceCallback(deviceCallback) }
        runCatching { ProcessLifecycleOwner.get().lifecycle.removeObserver(processObserver) }
    }

    fun isMicrophoneMuted(): Boolean = audioManager.isMicrophoneMute

    private fun hasBluetoothAudioDevice(): Boolean =
        audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS or AudioManager.GET_DEVICES_INPUTS)
            .any { isBluetoothType(it.type) }

    private fun isBluetoothType(type: Int): Boolean =
        type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
            type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && type == AudioDeviceInfo.TYPE_BLE_HEADSET)
}
