package com.tidradio.h8link.audio

import android.annotation.SuppressLint
import android.content.Context
import android.media.*
import android.os.Build
import android.util.Log
import com.tidradio.h8link.model.AudioEngineState
import com.tidradio.h8link.model.RadioFilterPreset
import com.tidradio.h8link.model.RecordingItem
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Handles:
 *  - Bluetooth HFP / SCO Audio Routing (Android 12+ setCommunicationDevice + legacy SCO)
 *  - Real-time PCM Mic Monitoring, VU Meter & VOX Auto-PTT trigger
 *  - QSO WAV Audio Recording + Recordings Library + Playback
 *  - Real-time DTMF Dual-Tone, 1750 Hz Tone Burst, and CW Morse Code Audio Synthesizer
 */
class RadioAudioEngine(
    private val context: Context,
    private val scope: CoroutineScope,
    private val onVoxPttChanged: (Boolean) -> Unit,
    private val freqTagProvider: () -> String = { "QSO" },
    private val onRequestClassicBtConnect: () -> Boolean = { false },
    private val onBtScoStopped: () -> Unit = {},
    private val onClassicBtAudioAttached: () -> Unit = {}
) {
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    private val _state = MutableStateFlow(AudioEngineState())
    val state: StateFlow<AudioEngineState> = _state.asStateFlow()

    private val recordingsDir: File by lazy {
        File(context.filesDir, "recordings").apply { mkdirs() }
    }

    private var monitorJob: Job? = null
    private var recordingJob: Job? = null
    private var mediaPlayer: MediaPlayer? = null
    private var playbackTrackerJob: Job? = null

    private val recordingLock = Any()
    @Volatile
    private var activeRecordingStream: FileOutputStream? = null
    @Volatile
    private var activeRecordingFile: File? = null
    @Volatile
    private var recordedBytes: Long = 0L
    @Volatile
    private var activeRecordingIsAutoRx: Boolean = false
    @Volatile
    private var monitorMutedForTx: Boolean = false
    @Volatile
    private var monitorMutedForPlayback: Boolean = false
    @Volatile
    private var digitalModeListening: Boolean = false
    @Volatile
    var digitalModePcmTap: ((ShortArray, Int) -> Unit)? = null

    private val sampleRate = 16_000
    private val dsp = RadioAudioDsp(sampleRate)

    private val audioDeviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
            updateDetectedBluetoothAudioDevice()
            val hasBtSco = findBluetoothScoInputDevice() != null || findBluetoothAudioDevice() != null
            val st = _state.value
            // If user already turned on Play Radio / Auto-REC / Recording while Classic BT was waking up,
            // seamlessly switch onto BT HFP/SCO the instant TD-H8 Classic BT audio arrives!
            if (hasBtSco && !st.bluetoothScoActive && (st.playRadioOnPhoneEnabled || st.autoRecordRxEnabled || st.isRecording)) {
                Log.i("H8Audio", "Classic BT HFP/SCO device appeared — auto-attaching live audio route!")
                setBluetoothScoRouting(true, restartMonitor = true)
            } else if (hasBtSco && !st.bluetoothScoActive) {
                Log.i("H8Audio", "Classic BT HFP/A2DP attached — scheduling radio speaker wake (AT+SPK=1)")
                onClassicBtAudioAttached()
            }
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
            updateDetectedBluetoothAudioDevice()
        }
    }

    init {
        refreshRecordings()
        updateDetectedBluetoothAudioDevice()
        try {
            audioManager.registerAudioDeviceCallback(audioDeviceCallback, null)
        } catch (_: Exception) {
        }
    }

    fun updateDetectedBluetoothAudioDevice() {
        val wiredIn = findExternalCableInputDevice()
        val btDevice = findBluetoothScoInputDevice() ?: findBluetoothAudioDevice()
        val outDev = findPhonePlaybackOutputDevice()
        _state.update {
            it.copy(
                isRadioClassicBtAudioDetected = wiredIn != null || btDevice != null,
                btAudioDeviceName = when {
                    wiredIn != null -> "USB-C / K1 Cable (${wiredIn.productName ?: "External Audio"})"
                    btDevice != null -> "Bluetooth HFP/SCO (${btDevice.productName ?: "TD-H8 Audio"})"
                    else -> "Phone Mic (Acoustic)"
                },
                audioOutputRouteLabel = outDev?.productName?.toString()?.takeIf { n -> n.isNotBlank() }
                    ?: when (outDev?.type) {
                        AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> "Wired Headphones"
                        AudioDeviceInfo.TYPE_USB_HEADSET -> "USB-C Audio"
                        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLE_HEADSET -> "Bluetooth Earbuds"
                        else -> "Phone Speaker"
                    }
            )
        }
    }

    private fun findExternalCableInputDevice(): AudioDeviceInfo? {
        val inputs = audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS)
        return inputs.firstOrNull {
            it.type == AudioDeviceInfo.TYPE_USB_HEADSET ||
                it.type == AudioDeviceInfo.TYPE_USB_DEVICE ||
                it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET
        }
    }

    private fun isTidRadioAudioName(name: String?): Boolean {
        val up = (name ?: "").uppercase(Locale.US)
        return up.contains("TD-H8") || up.contains("TD-H3") || up.contains("TID") || up.contains("H8")
    }

    private fun findBluetoothScoInputDevice(): AudioDeviceInfo? {
        val inputs = audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS)
        return inputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO && isTidRadioAudioName(it.productName?.toString()) }
            ?: inputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }
    }

    private fun findBluetoothAudioDevice(): AudioDeviceInfo? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val devices = audioManager.availableCommunicationDevices
            return devices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO && isTidRadioAudioName(it.productName?.toString()) }
                ?: devices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }
                ?: devices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BLE_HEADSET && isTidRadioAudioName(it.productName?.toString()) }
        }
        return audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstOrNull {
            it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
        }
    }

    /**
     * Picks the best local playback output for "Play Radio Audio on Phone":
     * prefers wired/USB headphones or non-radio earbuds if connected, otherwise built-in phone speaker.
     */
    private fun findPhonePlaybackOutputDevice(): AudioDeviceInfo? {
        val outputs = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        return outputs.firstOrNull {
            it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                it.type == AudioDeviceInfo.TYPE_USB_HEADSET
        } ?: outputs.firstOrNull {
            (it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || it.type == AudioDeviceInfo.TYPE_BLE_HEADSET) &&
                !isTidRadioAudioName(it.productName?.toString())
        } ?: outputs.firstOrNull {
            it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
        }
    }

    fun setBluetoothScoRouting(enable: Boolean, restartMonitor: Boolean = true) {
        val wasScoActive = _state.value.bluetoothScoActive
        try {
            if (enable) {
                audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    val btDev = findBluetoothAudioDevice()
                    if (btDev != null) {
                        val ok = audioManager.setCommunicationDevice(btDev)
                        Log.i("H8Audio", "setCommunicationDevice(${btDev.type}:${btDev.productName}) -> $ok")
                    } else {
                        Log.w("H8Audio", "setBluetoothScoRouting(true): no BT SCO device found")
                    }
                } else {
                    @Suppress("DEPRECATION")
                    audioManager.startBluetoothSco()
                    @Suppress("DEPRECATION")
                    audioManager.isBluetoothScoOn = true
                }
            } else {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    audioManager.clearCommunicationDevice()
                } else {
                    @Suppress("DEPRECATION")
                    audioManager.isBluetoothScoOn = false
                    @Suppress("DEPRECATION")
                    audioManager.stopBluetoothSco()
                }
                audioManager.mode = AudioManager.MODE_NORMAL
                Log.i("H8Audio", "Cleared BT SCO communication device -> MODE_NORMAL")
                if (wasScoActive) {
                    onBtScoStopped()
                }
            }
        } catch (e: Exception) {
            Log.e("H8Audio", "setBluetoothScoRouting($enable) failed", e)
        }
        val btDev = findBluetoothAudioDevice()
        val textAudioLabel = if (enable) {
            "BT SCO (${btDev?.productName ?: "TD-H8 Audio"})"
        } else {
            val wired = findExternalCableInputDevice()
            when {
                wired != null -> "USB-C / K1 Cable (${wired.productName ?: "External"})"
                btDev != null -> "Bluetooth HFP/SCO (${btDev.productName ?: "TD-H8 Audio"})"
                else -> "Phone Mic (Acoustic)"
            }
        }
        _state.update {
            it.copy(
                bluetoothScoActive = enable,
                isRadioClassicBtAudioDetected = btDev != null || findExternalCableInputDevice() != null,
                btAudioDeviceName = textAudioLabel
            )
        }
        if (!restartMonitor) return
        if (enable) {
            if (monitorJob?.isActive == true) stopMicMonitor()
            ensureMicMonitorRunning()
        } else if (monitorJob?.isActive == true) {
            stopMicMonitor()
            if (needsMicMonitor()) {
                ensureMicMonitorRunning()
            }
        }
    }

    private fun needsMicMonitor(): Boolean {
        val st = _state.value
        return st.playRadioOnPhoneEnabled ||
            st.remoteMicEnabled ||
            st.voxHandsFreeEnabled ||
            st.isRecording ||
            st.isMonitorListening ||
            st.autoRecordRxEnabled ||
            digitalModeListening
    }

    /**
     * Enables/disables raw 16 kHz PCM capture for digital ham decoders (APRS Bell 202, SSTV, CW Morse).
     * Automatically taps USB-C/K1 cable or active BT SCO if present, or falls back cleanly to Phone Mic
     * without disturbing the radio speaker.
     */
    fun setDigitalModeListening(enabled: Boolean) {
        digitalModeListening = enabled
        updateDetectedBluetoothAudioDevice()
        if (enabled) {
            ensureMicMonitorRunning()
        } else if (!needsMicMonitor()) {
            stopMicMonitor()
        }
    }

    fun playPcm16k(samples: ShortArray, onComplete: () -> Unit = {}) {
        scope.launch(Dispatchers.IO) {
            playPcmSamples(samples, 16_000)
            withContext(Dispatchers.Main) { onComplete() }
        }
    }

    private fun ensureRadioAudioRouteIfAvailable(): Boolean {
        val hasCable = findExternalCableInputDevice() != null
        val hasBtSco = findBluetoothScoInputDevice() != null || findBluetoothAudioDevice() != null
        if (!hasCable && hasBtSco && !_state.value.bluetoothScoActive) {
            setBluetoothScoRouting(true, restartMonitor = false)
            return true
        }
        if (!hasCable && !hasBtSco) {
            // Classic BT HFP/SCO is paired-but-idle (e.g. after radio reboot) — auto-wake BR/EDR link!
            val waking = onRequestClassicBtConnect()
            if (waking) {
                Log.i("H8Audio", "Auto-waking paired Classic BT radio link for HFP/SCO audio...")
                _state.update { it.copy(btAudioDeviceName = "Connecting Classic BT Audio (TD-H8-4rd)...") }
            }
        }
        return false
    }

    fun setFilterPreset(preset: RadioFilterPreset) {
        _state.update {
            it.copy(
                filterPreset = preset,
                noiseReductionDb = if (preset == RadioFilterPreset.OFF) 0f else it.noiseReductionDb,
                activeNotchHz = if (preset == RadioFilterPreset.OFF) 0 else it.activeNotchHz
            )
        }
        Log.i("H8Audio", "Audio filter preset -> ${preset.name}")
    }

    fun setNoiseBlankerEnabled(enabled: Boolean) {
        _state.update { it.copy(noiseBlankerEnabled = enabled) }
    }

    fun setAutoNotchEnabled(enabled: Boolean) {
        _state.update { it.copy(autoNotchEnabled = enabled, activeNotchHz = if (!enabled) 0 else it.activeNotchHz) }
    }

    fun setApplyFilterToRecordings(enabled: Boolean) {
        _state.update { it.copy(applyFilterToRecordings = enabled) }
    }

    fun setAutoRecordRxEnabled(enabled: Boolean) {
        _state.update { it.copy(autoRecordRxEnabled = enabled) }
        updateDetectedBluetoothAudioDevice()
        if (enabled) {
            val scoChanged = ensureRadioAudioRouteIfAvailable()
            if (scoChanged && monitorJob?.isActive == true) {
                stopMicMonitor()
            }
            ensureMicMonitorRunning()
        } else {
            if (activeRecordingIsAutoRx && _state.value.isRecording) {
                stopRecording()
            }
            if (!needsMicMonitor()) {
                stopMicMonitor()
                if (_state.value.bluetoothScoActive) {
                    setBluetoothScoRouting(false, restartMonitor = false)
                }
            }
        }
    }

    fun setRxRecordThresholdDb(db: Float) {
        _state.update { it.copy(rxRecordThresholdDb = db.coerceIn(-55f, -15f)) }
    }

    fun setRxRecordHangSec(sec: Float) {
        _state.update { it.copy(rxRecordHangSec = sec.coerceIn(1.0f, 6.0f)) }
    }

    fun setPlayRadioOnPhoneEnabled(enabled: Boolean) {
        _state.update { it.copy(playRadioOnPhoneEnabled = enabled) }
        updateDetectedBluetoothAudioDevice()
        if (enabled) {
            ensureRadioAudioRouteIfAvailable()
            if (monitorJob?.isActive == true) {
                stopMicMonitor()
            }
            ensureMicMonitorRunning()
        } else {
            if (!needsMicMonitor()) {
                stopMicMonitor()
                if (_state.value.bluetoothScoActive) {
                    setBluetoothScoRouting(false, restartMonitor = false)
                }
            } else if (monitorJob?.isActive == true) {
                stopMicMonitor()
                ensureMicMonitorRunning()
            }
        }
    }

    fun setPhoneSpeakerGain(gain: Float) {
        _state.update { it.copy(phoneSpeakerGain = gain.coerceIn(0.4f, 6.0f)) }
    }

    fun getMediaVolumeFraction(): Float {
        return try {
            val max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
            val cur = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
            (cur.toFloat() / max.toFloat()).coerceIn(0f, 1f)
        } catch (_: Exception) {
            0.5f
        }
    }

    fun setMediaVolumeFraction(fraction: Float) {
        try {
            val max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
            val idx = (fraction.coerceIn(0f, 1f) * max).toInt().coerceIn(0, max)
            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, idx, 0)
        } catch (_: Exception) {
        }
    }

    fun setMonitorMutedForTx(muted: Boolean) {
        monitorMutedForTx = muted
    }

    fun setSweepMonitorEnabled(enabled: Boolean) {
        _state.update { it.copy(isMonitorListening = enabled) }
        if (enabled) {
            ensureMicMonitorRunning()
        } else if (!needsMicMonitor()) {
            stopMicMonitor()
        }
    }

    fun setRemoteMicEnabled(enabled: Boolean) {
        _state.update { it.copy(remoteMicEnabled = enabled) }
        if (enabled) {
            setBluetoothScoRouting(true)
            ensureMicMonitorRunning()
        } else if (!needsMicMonitor()) {
            stopMicMonitor()
            setBluetoothScoRouting(false)
        }
    }

    fun setAutoRecordOnPtt(enabled: Boolean) {
        _state.update { it.copy(autoRecordOnPtt = enabled) }
    }

    fun setVoxEnabled(enabled: Boolean) {
        _state.update { it.copy(voxHandsFreeEnabled = enabled, voxTriggered = false) }
        if (enabled) {
            ensureMicMonitorRunning()
        } else {
            onVoxPttChanged(false)
            if (!needsMicMonitor()) {
                stopMicMonitor()
            }
        }
    }

    fun setVoxThreshold(threshold: Float) {
        _state.update { it.copy(voxThreshold = threshold.coerceIn(0.05f, 0.90f)) }
    }

    fun setVoxHangSec(hangSec: Float) {
        _state.update { it.copy(voxHangSec = hangSec.coerceIn(0.5f, 4.0f)) }
    }

    fun startRecording(
        freqTag: String,
        isAutoRx: Boolean = false,
        preRollBytes: ByteArray? = null
    ) {
        if (_state.value.isRecording) return
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val safeTag = freqTag.replace(Regex("[^0-9A-Za-z._-]"), "_").take(24)
        val prefix = if (isAutoRx) "RX" else "QSO"
        val file = File(recordingsDir, "${prefix}_${stamp}_${safeTag}.wav")
        try {
            val fos = FileOutputStream(file)
            // Write 44-byte placeholder WAV header
            fos.write(ByteArray(44))
            var initBytes = 0L
            if (preRollBytes != null && preRollBytes.isNotEmpty()) {
                fos.write(preRollBytes)
                initBytes = preRollBytes.size.toLong()
            }
            synchronized(recordingLock) {
                activeRecordingFile = file
                activeRecordingStream = fos
                recordedBytes = initBytes
                activeRecordingIsAutoRx = isAutoRx
            }
            _state.update {
                it.copy(
                    isRecording = true,
                    isAutoRxRecording = isAutoRx,
                    recordingElapsedSec = 0
                )
            }
            Log.i("H8Audio", "Started ${if (isAutoRx) "AUTO-RX" else "MANUAL"} WAV recording: ${file.name} (preRoll=${initBytes}B)")

            // Auto-open Bluetooth SCO route so recordings capture directly from TD-H8 Gen 4!
            if (!isAutoRx) {
                val scoChanged = ensureRadioAudioRouteIfAvailable()
                if (scoChanged && monitorJob?.isActive == true) {
                    stopMicMonitor()
                }
            }
            ensureMicMonitorRunning()

            recordingJob?.cancel()
            recordingJob = scope.launch {
                val startMs = System.currentTimeMillis()
                while (isActive && _state.value.isRecording) {
                    delay(500)
                    val sec = ((System.currentTimeMillis() - startMs) / 1000L).toInt()
                    _state.update { it.copy(recordingElapsedSec = sec) }
                }
            }
        } catch (e: Exception) {
            Log.e("H8Audio", "startRecording failed", e)
            stopRecording()
        }
    }

    fun stopRecording() {
        if (!_state.value.isRecording && activeRecordingStream == null) return
        recordingJob?.cancel()
        recordingJob = null
        val file: File?
        val fos: FileOutputStream?
        val dataLen: Long
        synchronized(recordingLock) {
            file = activeRecordingFile
            fos = activeRecordingStream
            dataLen = recordedBytes
            activeRecordingStream = null
            activeRecordingFile = null
            recordedBytes = 0L
            activeRecordingIsAutoRx = false
        }

        try {
            fos?.flush()
            fos?.close()
            if (file != null && file.exists()) {
                if (dataLen < 3200) { // < 0.1s clip -> discard
                    file.delete()
                    Log.i("H8Audio", "Discarded tiny recording (<0.1s): ${file.name}")
                } else {
                    writeWavHeader(file, dataLen, sampleRate, 1, 16)
                    Log.i("H8Audio", "Saved WAV recording: ${file.name} (${dataLen + 44} bytes, ${dataLen * 1000L / (sampleRate * 2)}ms)")
                }
            }
        } catch (e: Exception) {
            Log.e("H8Audio", "stopRecording finalization error", e)
        }

        _state.update { it.copy(isRecording = false, isAutoRxRecording = false, recordingElapsedSec = 0) }
        refreshRecordings()
        if (!needsMicMonitor()) {
            stopMicMonitor()
            if (_state.value.bluetoothScoActive) {
                setBluetoothScoRouting(false, restartMonitor = false)
            }
        }
    }

    @SuppressLint("MissingPermission")
    fun ensureMicMonitorRunning() {
        if (monitorJob?.isActive == true) return
        monitorJob = scope.launch(Dispatchers.IO) {
            // Wait for Android Bluetooth HFP/SCO synchronous link to actually reach AudioOn (typically 500-900ms)
            if (_state.value.bluetoothScoActive) {
                val startWait = System.currentTimeMillis()
                while (isActive && System.currentTimeMillis() - startWait < 2500L) {
                    val ready = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        audioManager.communicationDevice?.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
                    } else {
                        @Suppress("DEPRECATION")
                        audioManager.isBluetoothScoOn
                    }
                    if (ready) {
                        Log.i("H8Audio", "BT SCO active after ${System.currentTimeMillis() - startWait}ms")
                        break
                    }
                    delay(50)
                }
                delay(150)
            }
            val minBuf = AudioRecord.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(2048)

            val recorder = try {
                // Use VOICE_RECOGNITION on BT SCO (avoids aggressive Pixel AEC/NS ducking continuous NOAA/AM RF audio)
                // falling back cleanly to VOICE_COMMUNICATION if needed.
                val src = if (_state.value.bluetoothScoActive) {
                    MediaRecorder.AudioSource.VOICE_RECOGNITION
                } else {
                    MediaRecorder.AudioSource.MIC
                }
                AudioRecord(
                    src,
                    sampleRate,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    minBuf * 2
                ).let { r ->
                    if (r.state == AudioRecord.STATE_INITIALIZED) r else {
                        r.release()
                        AudioRecord(
                            MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                            sampleRate,
                            AudioFormat.CHANNEL_IN_MONO,
                            AudioFormat.ENCODING_PCM_16BIT,
                            minBuf * 2
                        )
                    }
                }
            } catch (_: Exception) {
                null
            }

            if (recorder == null || recorder.state != AudioRecord.STATE_INITIALIZED) {
                // Fallback synthetic idle level when permission not granted yet
                return@launch
            }

            // Prefer USB-C / K1 cable input if plugged in, else BT SCO if enabled
            val externalIn = findExternalCableInputDevice()
            if (externalIn != null) {
                try { recorder.preferredDevice = externalIn } catch (_: Exception) {}
            } else if (_state.value.bluetoothScoActive) {
                findBluetoothScoInputDevice()?.let { scoIn ->
                    try { recorder.preferredDevice = scoIn } catch (_: Exception) {}
                }
            }

            // Low-latency 20 ms frame chunks (320 samples @ 16 kHz) for smooth speaker passthrough & responsive VU
            val chunkSamples = 320
            // Optional low-latency AudioTrack passthrough to play radio RX audio on phone speaker / earbuds
            val monitorTrack: AudioTrack? = if (_state.value.playRadioOnPhoneEnabled) {
                try {
                    val outMin = AudioTrack.getMinBufferSize(
                        sampleRate,
                        AudioFormat.CHANNEL_OUT_MONO,
                        AudioFormat.ENCODING_PCM_16BIT
                    ).coerceAtLeast(2048)
                    val track = AudioTrack.Builder()
                        .setAudioAttributes(
                            AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_MEDIA)
                                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                                .build()
                        )
                        .setAudioFormat(
                            AudioFormat.Builder()
                                .setSampleRate(sampleRate)
                                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                                .build()
                        )
                        .setTransferMode(AudioTrack.MODE_STREAM)
                        .setBufferSizeInBytes(maxOf(outMin * 2, chunkSamples * 8))
                        .build()
                    findPhonePlaybackOutputDevice()?.let { outDev ->
                        try { track.preferredDevice = outDev } catch (_: Exception) {}
                    }
                    track.play()
                    track
                } catch (_: Exception) {
                    null
                }
            } else null

            val pcm = ShortArray(chunkSamples)
            val cleanPcm = ShortArray(chunkSamples)
            val playPcm = ShortArray(chunkSamples)
            val byteBuf = ByteArray(chunkSamples * 2)

            // 0.6-second pre-roll ring buffer (30 frames x 20 ms) so Auto-Record RX never clips the first syllable!
            val preRollFrames = 30
            val preRollRing = Array(preRollFrames) { ByteArray(chunkSamples * 2) }
            val preRollLens = IntArray(preRollFrames)
            var preRollWriteIdx = 0
            var preRollFilled = 0
            var rxAboveCount = 0
            var rxLastActiveMs = 0L

            dsp.reset()
            var lastLoudMs = 0L
            var lastLogMs = 0L
            var lastUiUpdateMs = 0L
            var voxActive = false

            try {
                recorder.startRecording()
                Log.i(
                    "H8Audio",
                    "AudioRecord started: src=${if (_state.value.bluetoothScoActive) "VOICE_COMM" else "MIC"} " +
                        "pref=${recorder.preferredDevice?.let { "${it.type}:${it.productName}" }} " +
                        "routed=${recorder.routedDevice?.let { "${it.type}:${it.productName}" }} " +
                        "trackRouted=${monitorTrack?.routedDevice?.let { "${it.type}:${it.productName}" }}"
                )
                while (isActive) {
                    val read = recorder.read(pcm, 0, pcm.size)
                    if (read <= 0) continue

                    // Feed raw unfiltered 16 kHz PCM directly to open digital ham decoders (APRS, SSTV, CW)
                    if (digitalModeListening) {
                        try {
                            digitalModePcmTap?.invoke(pcm, read)
                        } catch (_: Exception) {
                        }
                    }

                    val curState = _state.value
                    val preset = curState.filterPreset
                    dsp.processFrame(
                        input = pcm,
                        output = cleanPcm,
                        count = read,
                        preset = preset,
                        noiseBlankerEnabled = curState.noiseBlankerEnabled,
                        autoNotchEnabled = curState.autoNotchEnabled
                    )

                    val recSource = if (curState.applyFilterToRecordings && preset != RadioFilterPreset.OFF) cleanPcm else pcm
                    val monitorSource = if (preset != RadioFilterPreset.OFF) cleanPcm else pcm

                    var sumSq = 0.0
                    var peak = 0
                    val gain = curState.phoneSpeakerGain
                    val inType = recorder.routedDevice?.type
                    val outType = monitorTrack?.routedDevice?.type
                    // Safety guard: NEVER feed Phone's own built-in mic directly into Phone's own built-in speaker (prevents acoustic feedback whistle!)
                    val isPhoneMicToSpeakerLoop =
                        (inType == AudioDeviceInfo.TYPE_BUILTIN_MIC) &&
                            (outType == null || outType == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER || outType == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE)
                    val shouldPlay = monitorTrack != null &&
                        curState.playRadioOnPhoneEnabled &&
                        !isPhoneMicToSpeakerLoop &&
                        !monitorMutedForTx &&
                        !monitorMutedForPlayback
                    for (i in 0 until read) {
                        val ms = monitorSource[i].toInt()
                        val a = abs(ms)
                        if (a > peak) peak = a
                        sumSq += (ms * ms).toDouble()

                        val rs = recSource[i].toInt()
                        byteBuf[i * 2] = (rs and 0xFF).toByte()
                        byteBuf[i * 2 + 1] = ((rs shr 8) and 0xFF).toByte()
                        if (shouldPlay) {
                            // Soft-knee limiter prevents harsh clipping even at 4x–6x gain on quiet RF stations
                            val scaled = ms * gain
                            val limited = if (abs(scaled) > 26000f) {
                                val sign = if (scaled >= 0f) 1f else -1f
                                val excess = (abs(scaled) - 26000f) / 14000f
                                sign * (26000f + 6500f * (excess / (1f + excess)))
                            } else scaled
                            playPcm[i] = limited.toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
                        }
                    }
                    if (shouldPlay) {
                        try {
                            monitorTrack?.write(playPcm, 0, read, AudioTrack.WRITE_BLOCKING)
                        } catch (_: Exception) {}
                    }
                    val rms = sqrt(sumSq / read) / 32768.0
                    val level = (rms * 4.5).toFloat().coerceIn(0f, 1f)
                    val audioDb = (20.0 * log10(rms.coerceAtLeast(1e-5))).toFloat().coerceIn(-85f, 0f)
                    val nrDb = dsp.lastNoiseReductionDb
                    val notchHz = dsp.activeNotchHz
                    val nowMs = System.currentTimeMillis()
                    if (nowMs - lastLogMs >= 1000L) {
                        lastLogMs = nowMs
                        Log.i(
                            "H8Audio",
                            "LIVE: recIn=${recorder.routedDevice?.let { "${it.type}:${it.productName}" }} " +
                                "trackOut=${monitorTrack?.routedDevice?.let { "${it.type}:${it.productName}" }} " +
                                "filter=${preset.name} nr=-${String.format(Locale.US, "%.1f", nrDb)}dB " +
                                "read=$read peak=$peak db=${String.format(Locale.US, "%.1f", audioDb)} level=${(level * 100).toInt()}%"
                        )
                    }
                    val fftBins = if (nowMs - lastUiUpdateMs >= 50L) computeFftBins32(monitorSource, read) else null

                    // Auto-Record Incoming RX Transmissions (squelch/voice-activated with 0.6s pre-roll)
                    if (curState.autoRecordRxEnabled && !monitorMutedForTx && !monitorMutedForPlayback) {
                        if (!curState.isRecording) {
                            if (audioDb >= curState.rxRecordThresholdDb) {
                                rxAboveCount++
                                if (rxAboveCount >= 2) { // 40 ms debounce ignores transient pops
                                    rxAboveCount = 0
                                    rxLastActiveMs = nowMs
                                    // Assemble pre-roll ring oldest -> newest
                                    var totalPre = 0
                                    val countFrames = preRollFilled
                                    val startIdx = if (countFrames < preRollFrames) 0 else preRollWriteIdx
                                    for (f in 0 until countFrames) {
                                        totalPre += preRollLens[(startIdx + f) % preRollFrames]
                                    }
                                    val preBytes = ByteArray(totalPre)
                                    var pos = 0
                                    for (f in 0 until countFrames) {
                                        val idx = (startIdx + f) % preRollFrames
                                        val len = preRollLens[idx]
                                        System.arraycopy(preRollRing[idx], 0, preBytes, pos, len)
                                        pos += len
                                    }
                                    startRecording(
                                        freqTag = freqTagProvider(),
                                        isAutoRx = true,
                                        preRollBytes = preBytes
                                    )
                                }
                            } else {
                                rxAboveCount = 0
                            }
                        } else if (activeRecordingIsAutoRx) {
                            // 4 dB hysteresis keeps recording cleanly across natural pauses between words
                            if (audioDb >= curState.rxRecordThresholdDb - 4f) {
                                rxLastActiveMs = nowMs
                            } else if (nowMs - rxLastActiveMs >= (curState.rxRecordHangSec * 1000f).toLong()) {
                                stopRecording()
                            }
                        }
                    } else {
                        rxAboveCount = 0
                    }

                    // Write PCM to active WAV recording (thread-safe) OR keep pre-roll ring fresh
                    synchronized(recordingLock) {
                        val fos = activeRecordingStream
                        if (fos != null) {
                            try {
                                fos.write(byteBuf, 0, read * 2)
                                recordedBytes += (read * 2).toLong()
                            } catch (_: Exception) {
                            }
                        }
                    }
                    val bytesLen = read * 2
                    if (bytesLen <= preRollRing[preRollWriteIdx].size) {
                        System.arraycopy(byteBuf, 0, preRollRing[preRollWriteIdx], 0, bytesLen)
                        preRollLens[preRollWriteIdx] = bytesLen
                        preRollWriteIdx = (preRollWriteIdx + 1) % preRollFrames
                        if (preRollFilled < preRollFrames) preRollFilled++
                    }

                    // VOX detection
                    val st = _state.value
                    if (st.voxHandsFreeEnabled) {
                        if (level >= st.voxThreshold) {
                            lastLoudMs = nowMs
                            if (!voxActive) {
                                voxActive = true
                                withContext(Dispatchers.Main) { onVoxPttChanged(true) }
                            }
                        } else if (voxActive && (nowMs - lastLoudMs) >= (st.voxHangSec * 1000f).toLong()) {
                            voxActive = false
                            withContext(Dispatchers.Main) { onVoxPttChanged(false) }
                        }
                    } else if (voxActive) {
                        voxActive = false
                        withContext(Dispatchers.Main) { onVoxPttChanged(false) }
                    }

                    if (fftBins != null) {
                        lastUiUpdateMs = nowMs
                        _state.update { cur ->
                            val nextWave = (cur.waveformHistory.drop(1) + level.coerceAtLeast(0.05f))
                            cur.copy(
                                micLevel = level,
                                audioDb = audioDb,
                                noiseReductionDb = nrDb,
                                activeNotchHz = notchHz,
                                audioSpectrumBins = fftBins,
                                waveformHistory = nextWave,
                                voxTriggered = voxActive
                            )
                        }
                    }
                }
            } catch (_: Exception) {
            } finally {
                try {
                    monitorTrack?.stop()
                    monitorTrack?.release()
                } catch (_: Exception) {}
                try {
                    recorder.stop()
                    recorder.release()
                } catch (_: Exception) {
                }
                if (voxActive) {
                    withContext(Dispatchers.Main) { onVoxPttChanged(false) }
                }
                _state.update { it.copy(micLevel = 0f, audioDb = -85f, noiseReductionDb = 0f, activeNotchHz = 0, voxTriggered = false) }
            }
        }
    }

    /**
     * Fast in-place 256-point Radix-2 FFT with Hann window -> 32 log-normalized bins (187 Hz .. 4125 Hz)
     * for live AF Spectrogram & Waterfall visualization.
     */
    private fun computeFftBins32(pcm: ShortArray, count: Int): List<Float> {
        val n = 256
        if (count < n) return List(32) { 0f }
        val re = DoubleArray(n)
        val im = DoubleArray(n)
        val start = count - n
        for (i in 0 until n) {
            val win = 0.5 * (1.0 - cos(2.0 * PI * i / (n - 1)))
            re[i] = (pcm[start + i] / 32768.0) * win
        }
        // Bit-reversal permutation
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while ((j and bit) != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j xor bit
            if (i < j) {
                val tr = re[i]; re[i] = re[j]; re[j] = tr
            }
        }
        // Cooley-Tukey butterflies
        var len = 2
        while (len <= n) {
            val ang = -2.0 * PI / len
            val wLenRe = cos(ang)
            val wLenIm = sin(ang)
            var i = 0
            while (i < n) {
                var wRe = 1.0
                var wIm = 0.0
                val half = len shr 1
                for (k in 0 until half) {
                    val uRe = re[i + k]
                    val uIm = im[i + k]
                    val vRe = re[i + k + half] * wRe - im[i + k + half] * wIm
                    val vIm = re[i + k + half] * wIm + im[i + k + half] * wRe
                    re[i + k] = uRe + vRe
                    im[i + k] = uIm + vIm
                    re[i + k + half] = uRe - vRe
                    im[i + k + half] = uIm - vIm
                    val nextWRe = wRe * wLenRe - wIm * wLenIm
                    wIm = wRe * wLenIm + wIm * wLenRe
                    wRe = nextWRe
                }
                i += len
            }
            len = len shl 1
        }
        // Aggregate bins 3..66 (187.5 Hz .. 4125 Hz at 16 kHz / 256 = 62.5 Hz per bin) into 32 output bars
        return List(32) { idx ->
            val b0 = 3 + idx * 2
            val m0 = sqrt(re[b0] * re[b0] + im[b0] * im[b0]) / (n / 2.0)
            val m1 = sqrt(re[b0 + 1] * re[b0 + 1] + im[b0 + 1] * im[b0 + 1]) / (n / 2.0)
            val mag = maxOf(m0, m1)
            val db = 20.0 * log10(mag.coerceAtLeast(1e-5))
            // Map -75 dB .. -12 dB -> 0..1
            ((db + 75.0) / 63.0).toFloat().coerceIn(0f, 1f)
        }
    }

    fun stopMicMonitor() {
        monitorJob?.cancel()
        monitorJob = null
    }

    fun refreshRecordings() {
        val files = recordingsDir.listFiles { f -> f.isFile && f.name.endsWith(".wav", true) }
            ?.sortedByDescending { it.lastModified() }
            ?: emptyList()
        val fmt = SimpleDateFormat("MMM dd, HH:mm:ss", Locale.US)
        val items = files.map { f ->
            val dataBytes = (f.length() - 44L).coerceAtLeast(0L)
            val durationMs = (dataBytes * 1000L) / (sampleRate * 2L)
            val parts = f.nameWithoutExtension.split("_")
            val baseTag = if (parts.size >= 4) parts.drop(3).joinToString(" ") else "QSO"
            val tag = if (parts.firstOrNull() == "RX") "RX • $baseTag" else baseTag
            RecordingItem(
                fileName = f.name,
                filePath = f.absolutePath,
                timestampLabel = fmt.format(Date(f.lastModified())),
                durationMs = durationMs,
                sizeBytes = f.length(),
                freqTag = tag
            )
        }
        _state.update { it.copy(recordings = items) }
    }

    fun togglePlayRecording(item: RecordingItem) {
        val cur = _state.value
        if (cur.playingFilePath == item.filePath && cur.isPlayingAudio) {
            stopPlayback()
            return
        }
        stopPlayback()
        try {
            monitorMutedForPlayback = true
            val mp = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                setDataSource(item.filePath)
                prepare()
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    findPhonePlaybackOutputDevice()?.let { outDev ->
                        try { preferredDevice = outDev } catch (_: Exception) {}
                    }
                }
                setOnCompletionListener { stopPlayback() }
                start()
            }
            mediaPlayer = mp
            Log.i("H8Audio", "Playing recording: ${item.fileName} -> ${findPhonePlaybackOutputDevice()?.productName}")
            _state.update {
                it.copy(
                    playingFilePath = item.filePath,
                    isPlayingAudio = true,
                    playbackProgress = 0f
                )
            }
            playbackTrackerJob = scope.launch {
                while (isActive && mediaPlayer?.isPlaying == true) {
                    val dur = (mediaPlayer?.duration ?: 1).coerceAtLeast(1)
                    val pos = mediaPlayer?.currentPosition ?: 0
                    _state.update { it.copy(playbackProgress = (pos.toFloat() / dur).coerceIn(0f, 1f)) }
                    delay(120)
                }
            }
        } catch (e: Exception) {
            Log.e("H8Audio", "togglePlayRecording failed", e)
            stopPlayback()
        }
    }

    fun stopPlayback() {
        playbackTrackerJob?.cancel()
        playbackTrackerJob = null
        monitorMutedForPlayback = false
        try {
            mediaPlayer?.stop()
            mediaPlayer?.release()
        } catch (_: Exception) {
        }
        mediaPlayer = null
        _state.update { it.copy(playingFilePath = null, isPlayingAudio = false, playbackProgress = 0f) }
    }

    fun deleteRecording(item: RecordingItem) {
        if (_state.value.playingFilePath == item.filePath) stopPlayback()
        File(item.filePath).delete()
        refreshRecordings()
    }

    // ---- Audio Tone Synthesizers (DTMF, 1750 Hz Tone Burst, CW Morse Code) ----

    fun playDtmfKey(key: Char, durationMs: Int = 180) {
        val pair = DTMF_FREQS[key.uppercaseChar()] ?: return
        scope.launch(Dispatchers.Default) {
            playDualTone(pair.first, pair.second, durationMs)
        }
    }

    fun playDtmfSequence(sequence: String, toneMs: Int = 120, gapMs: Int = 60) {
        scope.launch(Dispatchers.Default) {
            for (ch in sequence.uppercase(Locale.US)) {
                val pair = DTMF_FREQS[ch]
                if (pair != null) {
                    playDualTone(pair.first, pair.second, toneMs)
                    delay(gapMs.toLong())
                } else if (ch == ' ' || ch == ',') {
                    delay(250L)
                }
            }
        }
    }

    fun playToneBurst(freqHz: Double = 1750.0, durationMs: Int = 600) {
        scope.launch(Dispatchers.Default) {
            playSingleTone(freqHz, durationMs)
        }
    }

    fun transmitMorseAudio(
        message: String,
        wpm: Int = 18,
        pitchHz: Double = 700.0,
        onComplete: () -> Unit = {}
    ) {
        scope.launch(Dispatchers.Default) {
            val dotMs = (1200 / wpm.coerceIn(5, 35)).coerceAtLeast(30)
            val upper = message.uppercase(Locale.US)
            for (c in upper) {
                if (c == ' ') {
                    delay((dotMs * 4).toLong())
                    continue
                }
                val code = MORSE_MAP[c] ?: continue
                for (sym in code) {
                    val dur = if (sym == '-') dotMs * 3 else dotMs
                    playSingleTone(pitchHz, dur)
                    delay(dotMs.toLong())
                }
                delay((dotMs * 2).toLong())
            }
            withContext(Dispatchers.Main) { onComplete() }
        }
    }

    private fun playSingleTone(freqHz: Double, durationMs: Int) {
        val sr = 22_050
        val count = ((sr * durationMs) / 1000).coerceAtLeast(100)
        val samples = ShortArray(count)
        val fade = (sr * 0.005).toInt().coerceAtLeast(1)
        for (i in 0 until count) {
            val env = when {
                i < fade -> i.toDouble() / fade
                i > count - fade -> (count - i).toDouble() / fade
                else -> 1.0
            }
            val v = sin(2.0 * PI * freqHz * i / sr) * 0.65 * env
            samples[i] = (v * Short.MAX_VALUE).toInt().toShort()
        }
        playPcmSamples(samples, sr)
    }

    private fun playDualTone(f1: Double, f2: Double, durationMs: Int) {
        val sr = 22_050
        val count = ((sr * durationMs) / 1000).coerceAtLeast(100)
        val samples = ShortArray(count)
        val fade = (sr * 0.004).toInt().coerceAtLeast(1)
        for (i in 0 until count) {
            val env = when {
                i < fade -> i.toDouble() / fade
                i > count - fade -> (count - i).toDouble() / fade
                else -> 1.0
            }
            val v = (sin(2.0 * PI * f1 * i / sr) + sin(2.0 * PI * f2 * i / sr)) * 0.35 * env
            samples[i] = (v * Short.MAX_VALUE).toInt().toShort()
        }
        playPcmSamples(samples, sr)
    }

    private fun playPcmSamples(samples: ShortArray, sr: Int) {
        try {
            val track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(
                            if (_state.value.bluetoothScoActive) AudioAttributes.USAGE_VOICE_COMMUNICATION
                            else AudioAttributes.USAGE_MEDIA
                        )
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(sr)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(samples.size * 2)
                .setTransferMode(AudioTrack.MODE_STATIC)
                .build()
            track.write(samples, 0, samples.size)
            track.play()
            val sleepMs = (samples.size * 1000L / sr) + 30L
            Thread.sleep(sleepMs)
            track.stop()
            track.release()
        } catch (_: Exception) {
        }
    }

    private fun writeWavHeader(file: File, totalAudioLen: Long, sampleRate: Int, channels: Int, bitsPerSample: Int) {
        val totalDataLen = totalAudioLen + 36
        val byteRate = sampleRate * channels * bitsPerSample / 8L
        val header = ByteArray(44)
        header[0] = 'R'.code.toByte(); header[1] = 'I'.code.toByte(); header[2] = 'F'.code.toByte(); header[3] = 'F'.code.toByte()
        header[4] = (totalDataLen and 0xFF).toByte()
        header[5] = ((totalDataLen shr 8) and 0xFF).toByte()
        header[6] = ((totalDataLen shr 16) and 0xFF).toByte()
        header[7] = ((totalDataLen shr 24) and 0xFF).toByte()
        header[8] = 'W'.code.toByte(); header[9] = 'A'.code.toByte(); header[10] = 'V'.code.toByte(); header[11] = 'E'.code.toByte()
        header[12] = 'f'.code.toByte(); header[13] = 'm'.code.toByte(); header[14] = 't'.code.toByte(); header[15] = ' '.code.toByte()
        header[16] = 16; header[17] = 0; header[18] = 0; header[19] = 0
        header[20] = 1; header[21] = 0
        header[22] = channels.toByte(); header[23] = 0
        header[24] = (sampleRate and 0xFF).toByte()
        header[25] = ((sampleRate shr 8) and 0xFF).toByte()
        header[26] = ((sampleRate shr 16) and 0xFF).toByte()
        header[27] = ((sampleRate shr 24) and 0xFF).toByte()
        header[28] = (byteRate and 0xFF).toByte()
        header[29] = ((byteRate shr 8) and 0xFF).toByte()
        header[30] = ((byteRate shr 16) and 0xFF).toByte()
        header[31] = ((byteRate shr 24) and 0xFF).toByte()
        header[32] = (channels * bitsPerSample / 8).toByte(); header[33] = 0
        header[34] = bitsPerSample.toByte(); header[35] = 0
        header[36] = 'd'.code.toByte(); header[37] = 'a'.code.toByte(); header[38] = 't'.code.toByte(); header[39] = 'a'.code.toByte()
        header[40] = (totalAudioLen and 0xFF).toByte()
        header[41] = ((totalAudioLen shr 8) and 0xFF).toByte()
        header[42] = ((totalAudioLen shr 16) and 0xFF).toByte()
        header[43] = ((totalAudioLen shr 24) and 0xFF).toByte()

        RandomAccessFile(file, "rw").use { raf ->
            raf.seek(0)
            raf.write(header)
        }
    }

    fun release() {
        try {
            audioManager.unregisterAudioDeviceCallback(audioDeviceCallback)
        } catch (_: Exception) {
        }
        stopRecording()
        stopMicMonitor()
        stopPlayback()
        setBluetoothScoRouting(false)
    }

    companion object {
        private val DTMF_FREQS = mapOf(
            '1' to (697.0 to 1209.0), '2' to (697.0 to 1336.0), '3' to (697.0 to 1477.0), 'A' to (697.0 to 1633.0),
            '4' to (770.0 to 1209.0), '5' to (770.0 to 1336.0), '6' to (770.0 to 1477.0), 'B' to (770.0 to 1633.0),
            '7' to (852.0 to 1209.0), '8' to (852.0 to 1336.0), '9' to (852.0 to 1477.0), 'C' to (852.0 to 1633.0),
            '*' to (941.0 to 1209.0), '0' to (941.0 to 1336.0), '#' to (941.0 to 1477.0), 'D' to (941.0 to 1633.0)
        )

        private val MORSE_MAP = mapOf(
            'A' to ".-", 'B' to "-...", 'C' to "-.-.", 'D' to "-..", 'E' to ".",
            'F' to "..-.", 'G' to "--.", 'H' to "....", 'I' to "..", 'J' to ".---",
            'K' to "-.-", 'L' to ".-..", 'M' to "--", 'N' to "-.", 'O' to "---",
            'P' to ".--.", 'Q' to "--.-", 'R' to ".-.", 'S' to "...", 'T' to "-",
            'U' to "..-", 'V' to "...-", 'W' to ".--", 'X' to "-..-", 'Y' to "-.--",
            'Z' to "--..", '0' to "-----", '1' to ".----", '2' to "..---",
            '3' to "...--", '4' to "....-", '5' to ".....", '6' to "-....",
            '7' to "--...", '8' to "---..", '9' to "----.", '/' to "-..-."
        )
    }
}
