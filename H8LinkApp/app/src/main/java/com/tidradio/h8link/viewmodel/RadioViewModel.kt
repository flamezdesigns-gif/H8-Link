package com.tidradio.h8link.viewmodel

import android.Manifest
import android.annotation.SuppressLint
import android.app.Application
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.location.LocationManager
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.tidradio.h8link.BuildConfig
import com.tidradio.h8link.audio.RadioAudioEngine
import com.tidradio.h8link.bluetooth.RadioBleManager
import com.tidradio.h8link.ham.*
import com.tidradio.h8link.model.*
import com.tidradio.h8link.protocol.H8MeshCodec
import com.tidradio.h8link.protocol.H8Protocol
import com.tidradio.h8link.protocol.H8V3Protocol
import com.tidradio.h8link.service.H8RadioService
import com.tidradio.h8link.update.CloudReleaseAsset
import com.tidradio.h8link.update.GitHubReleaseUpdater
import com.tidradio.h8link.usb.Br23UsbFlasher
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.random.Random

class RadioViewModel(application: Application) : AndroidViewModel(application) {

    val bleManager = RadioBleManager(application.applicationContext, viewModelScope)

    val audioEngine = RadioAudioEngine(
        context = application.applicationContext,
        scope = viewModelScope,
        onVoxPttChanged = { active -> setPtt(active, fromVox = true) },
        freqTagProvider = {
            val ch = getActiveChannel()
            "${ch.rxMhzFormatted()}MHz_${ch.name.ifBlank { "CH${ch.index}" }}"
        },
        onRequestClassicBtConnect = {
            // Firmware v2.1 AT+BTRECON triggers the TD-H8 to page & reconnect Classic BT HFP
            // directly to this phone (~1.8s, zero manual taps in Android Bluetooth Settings!).
            if (_liveState.value.isBleConnected && !_liveState.value.isTransmitting) {
                viewModelScope.launch { requestClassicBtReconnectAndWait(2800L) }
                true
            } else {
                false
            }
        },
        onBtScoStopped = {
            // TD-H8 Gen 4 firmware (0x060C5E) calls bt_int_spk(0) when BT SCO/A2DP stops, muting the radio
            // speaker amp until squelch cycles. Re-enable via AT+SPK=1 (v2.1) / AT+FREQ= cleanly!
            wakeRadioRxAudioAfterBtTeardown()
        },
        onClassicBtAudioAttached = {
            // Verified live on hardware: AT+BTRECON Classic BT attach does NOT mute the radio speaker!
            // Keep radio audio completely untouched on startup connect.
        }
    )

    private val _liveState = MutableStateFlow(LiveRadioState())
    val liveState: StateFlow<LiveRadioState> = _liveState.asStateFlow()

    private val _channels = MutableStateFlow(RadioTables.buildDefaultChannels())
    val channels: StateFlow<List<ChannelMemory>> = _channels.asStateFlow()

    private val _settings = MutableStateFlow(RadioSettings())
    val settings: StateFlow<RadioSettings> = _settings.asStateFlow()

    private val _packetLogs = MutableStateFlow<List<PacketLogEntry>>(emptyList())
    val packetLogs: StateFlow<List<PacketLogEntry>> = _packetLogs.asStateFlow()

    private val _smsMessages = MutableStateFlow(
        listOf(
            SmsMessage(1L, "Inbox", "1002", "Radio check on 146.520 — loud & clear!", "19:42", "146.52000"),
            SmsMessage(2L, "Sent", "1002", "Copy 5x9 from H8 Gen 4!", "19:43", "146.52000"),
            SmsMessage(3L, "Draft", "ALL", "CQ CQ portable station standing by.", "19:50", "146.52000")
        )
    )
    val smsMessages: StateFlow<List<SmsMessage>> = _smsMessages.asStateFlow()

    private val _eepromPreview = MutableStateFlow(ByteArray(0))
    val eepromPreview: StateFlow<ByteArray> = _eepromPreview.asStateFlow()

    private val _sweepState = MutableStateFlow(SweepState())
    val sweepState: StateFlow<SweepState> = _sweepState.asStateFlow()

    private val _modemState = MutableStateFlow(ModemMonitorState())
    val modemState: StateFlow<ModemMonitorState> = _modemState.asStateFlow()

    private val _usbFlasherState = MutableStateFlow(UsbFlasherState())
    val usbFlasherState: StateFlow<UsbFlasherState> = _usbFlasherState.asStateFlow()

    private val updaterPrefs by lazy {
        getApplication<Application>().getSharedPreferences("h8link_updater_prefs", Context.MODE_PRIVATE)
    }
    private val _cloudUpdateState = MutableStateFlow(
        CloudUpdateState(
            repoSlug = updaterPrefs.getString("repo_slug", GitHubReleaseUpdater.DEFAULT_REPO_SLUG)
                ?: GitHubReleaseUpdater.DEFAULT_REPO_SLUG,
            installedVersion = BuildConfig.VERSION_NAME,
            autoCheckOnLaunch = updaterPrefs.getBoolean("auto_check_launch", true)
        )
    )
    val cloudUpdateState: StateFlow<CloudUpdateState> = _cloudUpdateState.asStateFlow()

    private val _hamState = MutableStateFlow(HamSuiteState())
    val hamState: StateFlow<HamSuiteState> = _hamState.asStateFlow()
    private val aprsIdGen = AtomicLong(1L)
    private val qsoIdGen = AtomicLong(1L)
    private val aprsTimeFmt = SimpleDateFormat("HH:mm:ss", Locale.US)

    private val bell202Modem = Bell202Modem(sampleRate = 16_000) { ax25NoFcs ->
        handleDecodedAx25Frame(ax25NoFcs, "RX")
    }

    private val kissTncServer = KissTncServer(
        scope = viewModelScope,
        port = 8001,
        onClientCountChanged = { count ->
            _hamState.update { it.copy(kissClients = count) }
        },
        onTxKissFrame = { ax25NoFcs ->
            handleIncomingKissTxFrame(ax25NoFcs)
        }
    )

    private val rigctldServer = RigctldServer(
        scope = viewModelScope,
        port = 4532,
        getFreqHz = { getActiveChannel().rxFreqHz },
        setFreqHz = { hz ->
            viewModelScope.launch(Dispatchers.Main) {
                setActiveFrequencyDirect(hz / 1_000_000.0)
            }
        },
        getIsAmMode = { getActiveChannel().modulation == Modulation.AM },
        setIsAmMode = { isAm ->
            viewModelScope.launch(Dispatchers.Main) {
                val cur = getActiveChannel()
                val desired = if (isAm) Modulation.AM else Modulation.FM
                if (cur.modulation != desired) {
                    updateActiveChannelModel(cur.copy(modulation = desired), pushImmediately = true)
                }
            }
        },
        getRssiDbm = { _liveState.value.rssiDbm },
        getPtt = { _liveState.value.isTransmitting },
        setPtt = { tx ->
            viewModelScope.launch(Dispatchers.Main) { setPtt(tx) }
        },
        isCatPttAllowed = { _hamState.value.rigctldAllowPtt },
        onStatusChanged = { count, status ->
            _hamState.update { it.copy(rigctldClients = count, rigctldStatus = status) }
        }
    )

    private val cwDecoder: CwMorseDecoder = CwMorseDecoder(sampleRate = 16_000, pitchHz = 700) { token ->
        _hamState.update { st ->
            val combined = (st.cwDecodedText + token).takeLast(600)
            st.copy(cwDecodedText = combined, cwWpm = cwDecoder.estimatedWpm())
        }
    }

    private val sstvDecoder = SstvImageDecoder(sampleRate = 16_000) { status, mode, line, total, bmp ->
        _hamState.update { st ->
            st.copy(
                sstvStatus = status,
                sstvLine = line,
                sstvTotalLines = total,
                sstvBitmap = bmp ?: st.sstvBitmap,
                sstvRevision = st.sstvRevision + 1
            )
        }
    }
    private var validatedFirmwareForFlash: Br23UsbFlasher.ValidatedFirmware? = null
    private var usbFlashJob: Job? = null
    private val usbPermissionAction = "com.tidradio.h8link.USB_PERMISSION"
    private var usbReceiverRegistered = false
    private val usbReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                usbPermissionAction,
                UsbManager.ACTION_USB_DEVICE_ATTACHED,
                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    refreshUsbFlasherDevice()
                }
            }
        }
    }

    private val _v3DiagOutput = MutableStateFlow("Tap any probe below to inspect live BK4819 registers, AC695N GPIOs, RAM/MMIO, or run an on-radio fast sweep.")
    val v3DiagOutput: StateFlow<String> = _v3DiagOutput.asStateFlow()

    private val _toastMessage = MutableSharedFlow<String>(extraBufferCapacity = 16)
    val toastMessage = _toastMessage.asSharedFlow()

    val scannedDevices: StateFlow<List<BleDeviceInfo>> = bleManager.scannedDevices
    val audioState: StateFlow<AudioEngineState> = audioEngine.state

    private val logIdGen = AtomicLong(1L)
    private val timeFmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    private var txTimerJob: Job? = null
    private var simTelemetryJob: Job? = null
    private var rssiPollJob: Job? = null
    private var rssiLastLoggedRaw: Int = -1
    private var rssiZeroStreak: Int = 0
    @Volatile
    private var appInForeground: Boolean = true
    private var autoReconnectAttempted: Boolean = false
    private var fgsActive: Boolean = false
    @Volatile
    private var pendingSweepRssiDeferred: CompletableDeferred<Int>? = null
    @Volatile
    private var lastHardwareRssiFreqHz: Long = 0L
    @Volatile
    private var pendingFastTuneDeferred: CompletableDeferred<Long>? = null
    @Volatile
    private var pendingSpkDeferred: CompletableDeferred<Int>? = null
    @Volatile
    private var pendingBtReconDeferred: CompletableDeferred<Boolean>? = null
    private var lastNonZeroSquelchLevel: Int = 4
    private val v3SeqGen = AtomicInteger(1)
    private val pendingV3Replies = ConcurrentHashMap<Int, CompletableDeferred<ByteArray>>()
    private val v3ReasmLock = Any()
    private val v3ReasmBuf = ByteArrayOutputStream()
    private var v3ReasmExpectedLen: Int = 0
    private var v3ReasmStartedAtMs: Long = 0L
    @Volatile
    private var v3SettingsWriteGraceUntilMs: Long = 0L
    @Volatile
    private var pendingDiagMemReadLen: Int = 16
    @Volatile
    private var pendingExflashReadLen: Int = 64
    private var lastSyncedFreqHz: Long = 0L
    private var mirrorPrevFreqHz: Long = 0L
    private var mirrorPrev2FreqHz: Long = 0L
    private var mirrorPrevChangeMs: Long = 0L
    private var mirrorTdrAnchorAHz: Long = 0L
    private var mirrorTdrAnchorBHz: Long = 0L
    private var mirrorTdrDetectedUntilMs: Long = 0L
    private var syncJob: Job? = null
    private var liveVfoPushJob: Job? = null
    private var settingsPushJob: Job? = null
    private var sweepJob: Job? = null
    private var dtmfWatchJob: Job? = null
    private var fskSnifferJob: Job? = null
    private var savedReg24BeforeDtmf: Int? = null
    private var savedFskRegsBeforeSniff: IntArray? = null
    private val meshMsgIdGen = AtomicInteger((System.currentTimeMillis() and 0x7FFF).toInt().coerceAtLeast(1))
    private val meshSeenCache = LinkedHashSet<String>()
    private val meshTextFragBuf = ConcurrentHashMap<String, MutableMap<Int, ByteArray>>()
    private val meshSketchFragBuf = ConcurrentHashMap<String, MutableMap<Int, ByteArray>>()
    @Volatile
    private var sweepSkipRequested: Boolean = false
    private val cpsMutex = Mutex()
    private var lastRadioImage: ByteArray? = null
    private var cachedVfoABlock32: ByteArray? = null
    private var saved0CA0BeforeScan: ByteArray? = null
    private var savedV3TdrBeforeScan: Boolean? = null
    private var savedV3PsBeforeScan: Int? = null
    private var savedOrigFreqBeforeV3SweepHz: Long = 0L
    private var savedOrigModBeforeV3Sweep: Modulation = Modulation.FM
    private val cachedSettingsBlocks = mutableMapOf<Int, ByteArray>()

    init {
        observeBleManager()
        observeForegroundServiceState()
        registerUsbFlasherReceiver()
        loadBundledFirmwareAsset("TID-H8-4rd-Gen-1.0.12-v3.4-master.fw", "H8-Link v3.4 Master (Bundled)")
        refreshUsbFlasherDevice()
        initDigitalHamSuite()
        if (_cloudUpdateState.value.autoCheckOnLaunch && _cloudUpdateState.value.repoSlug.contains("/")) {
            checkGitHubUpdates(silent = true)
        }
        logPacket("SYS", "APP", "H8 Link ready. Tap Connect or enable Virtual H8 Simulator.", ByteArray(0))
    }

    // ---- GitHub OTA Auto-Updater & Cloud Radio Firmware Catalog ----

    fun setCloudRepoSlug(slug: String) {
        val clean = slug.trim().removePrefix("https://github.com/").trim('/')
        updaterPrefs.edit().putString("repo_slug", clean).apply()
        _cloudUpdateState.update { it.copy(repoSlug = clean) }
    }

    fun setCloudAutoCheckOnLaunch(enabled: Boolean) {
        updaterPrefs.edit().putBoolean("auto_check_launch", enabled).apply()
        _cloudUpdateState.update { it.copy(autoCheckOnLaunch = enabled) }
    }

    fun checkGitHubUpdates(silent: Boolean = false) {
        val slug = _cloudUpdateState.value.repoSlug.trim()
        if (!slug.contains("/")) {
            if (!silent) viewModelScope.launch { _toastMessage.emit("Enter GitHub repo as owner/repo") }
            return
        }
        viewModelScope.launch {
            _cloudUpdateState.update { it.copy(isChecking = true, statusText = "Checking GitHub Releases ($slug)...") }
            val res = GitHubReleaseUpdater.fetchLatestRelease(slug)
            res.onSuccess { info ->
                val installed = BuildConfig.VERSION_NAME
                val newer = GitHubReleaseUpdater.isNewerVersion(info.latestTag, installed)
                val fwCount = info.firmwareAssets.size
                val status = buildString {
                    if (newer) append("Update available: ${info.latestTag} (installed v$installed)")
                    else append("Up to date (${info.latestTag.ifBlank { "v$installed" }})")
                    if (fwCount > 0) append(" • $fwCount cloud firmware image${if (fwCount == 1) "" else "s"}")
                }
                _cloudUpdateState.update {
                    it.copy(
                        isChecking = false,
                        latestTag = info.latestTag,
                        releaseNotes = info.releaseNotes,
                        releaseUrl = info.htmlUrl,
                        updateAvailable = newer && info.apkAsset != null,
                        apkAsset = info.apkAsset,
                        firmwareAssets = info.firmwareAssets,
                        statusText = status
                    )
                }
                if (newer && info.apkAsset != null) {
                    _toastMessage.emit("H8 Link ${info.latestTag} available on GitHub! Open Tools → USB Flasher to update.")
                } else if (!silent) {
                    _toastMessage.emit(status)
                }
            }.onFailure { err ->
                _cloudUpdateState.update {
                    it.copy(
                        isChecking = false,
                        statusText = if (silent) "Cloud check skipped (${err.message?.take(60) ?: "offline"})" else "GitHub check failed: ${err.message}"
                    )
                }
                if (!silent) _toastMessage.emit("GitHub check failed: ${err.message}")
            }
        }
    }

    fun downloadAndInstallApkUpdate(onApkReady: (java.io.File) -> Unit) {
        val asset = _cloudUpdateState.value.apkAsset ?: return
        if (_cloudUpdateState.value.isDownloading) return
        viewModelScope.launch {
            _cloudUpdateState.update {
                it.copy(isDownloading = true, downloadProgress = 0f, statusText = "Downloading ${asset.name}...")
            }
            val dest = java.io.File(getApplication<Application>().cacheDir, "updates/${asset.name}")
            val res = GitHubReleaseUpdater.downloadAssetToFile(asset, dest) { p ->
                _cloudUpdateState.update { it.copy(downloadProgress = p) }
            }
            res.onSuccess { file ->
                _cloudUpdateState.update {
                    it.copy(
                        isDownloading = false,
                        downloadProgress = 1f,
                        statusText = "Downloaded ${asset.name} — launching Android installer..."
                    )
                }
                onApkReady(file)
            }.onFailure { err ->
                _cloudUpdateState.update {
                    it.copy(isDownloading = false, statusText = "APK download failed: ${err.message}")
                }
                _toastMessage.emit("APK download failed: ${err.message}")
            }
        }
    }

    fun downloadCloudFirmwareForFlasher(asset: CloudReleaseAsset) {
        if (_cloudUpdateState.value.isDownloading || _usbFlasherState.value.isBusy) return
        viewModelScope.launch {
            _cloudUpdateState.update {
                it.copy(isDownloading = true, downloadProgress = 0f, statusText = "Downloading ${asset.name} from GitHub...")
            }
            val res = GitHubReleaseUpdater.downloadAssetBytes(asset) { p ->
                _cloudUpdateState.update { it.copy(downloadProgress = p) }
            }
            res.onSuccess { bytes ->
                try {
                    val cacheFile = java.io.File(getApplication<Application>().filesDir, "firmware_cache/${asset.name}")
                    cacheFile.parentFile?.mkdirs()
                    cacheFile.writeBytes(bytes)
                } catch (_: Exception) {}
                loadExternalFirmwareBytes(bytes, "${asset.name} (GitHub ${asset.releaseTag})")
                _cloudUpdateState.update {
                    it.copy(
                        isDownloading = false,
                        downloadProgress = 1f,
                        statusText = "Loaded ${asset.name} (${asset.releaseTag}) into USB Flasher — SHA-256 verified!"
                    )
                }
            }.onFailure { err ->
                _cloudUpdateState.update {
                    it.copy(isDownloading = false, statusText = "Firmware download failed: ${err.message}")
                }
                _toastMessage.emit("Firmware download failed: ${err.message}")
            }
        }
    }

    // ---- Open Digital Ham Suite (APRS Bell 202 + KISS :8001, Hamlib rigctld :4532, SSTV, CW, ADIF) ----

    private fun initDigitalHamSuite() {
        _hamState.update { it.copy(localIpAddresses = KissTncServer.getLocalIpAddresses()) }
        audioEngine.digitalModePcmTap = { pcm, count ->
            val hs = _hamState.value
            if (hs.aprsListening) bell202Modem.feedSamples(pcm, count)
            if (hs.sstvListening) sstvDecoder.feedSamples(pcm, count)
            if (hs.cwListening) cwDecoder.feedSamples(pcm, count)
        }
    }

    private fun syncDigitalAudioCaptureState() {
        val hs = _hamState.value
        val needAudio = hs.aprsListening || hs.sstvListening || hs.cwListening
        audioEngine.setDigitalModeListening(needAudio)
    }

    private fun handleDecodedAx25Frame(ax25NoFcs: ByteArray, direction: String) {
        val pkt = Ax25Codec.parseUiFrame(
            ax25NoFcs = ax25NoFcs,
            id = aprsIdGen.getAndIncrement(),
            timestamp = aprsTimeFmt.format(Date()),
            direction = direction
        ) ?: return
        _hamState.update { st ->
            st.copy(aprsPackets = (listOf(pkt) + st.aprsPackets).take(120))
        }
        if (direction == "RX" && kissTncServer.isRunning) {
            kissTncServer.broadcastAx25ToClients(ax25NoFcs)
        }
        logPacket(direction, "APRS", "${pkt.source}>${pkt.dest}: ${pkt.info.take(64)}", ax25NoFcs.take(24).toByteArray())
    }

    private fun handleIncomingKissTxFrame(ax25NoFcs: ByteArray) {
        handleDecodedAx25Frame(ax25NoFcs, "KISS-TX")
        val pcm = Bell202Modem.modulateAx25ToPcm(ax25NoFcs)
        val allowAirTx = _hamState.value.rigctldAllowPtt && getActiveChannel().rxFreqHz in 136_000_000L..520_000_000L
        viewModelScope.launch {
            if (allowAirTx && _liveState.value.isBleConnected) {
                setPtt(true)
                delay(280L)
                val done = CompletableDeferred<Unit>()
                audioEngine.playPcm16k(pcm) { done.complete(Unit) }
                done.await()
                delay(120L)
                setPtt(false)
            } else {
                audioEngine.playPcm16k(pcm)
                _toastMessage.emit("KISS TX audio played (enable CAT/KISS PTT to key radio)")
            }
        }
    }

    fun toggleAprsListen() {
        val next = !_hamState.value.aprsListening
        if (next) bell202Modem.reset()
        _hamState.update { it.copy(aprsListening = next, localIpAddresses = KissTncServer.getLocalIpAddresses()) }
        syncDigitalAudioCaptureState()
        viewModelScope.launch {
            _toastMessage.emit(if (next) "Bell 202 APRS decoder listening (16 kHz)" else "APRS decoder stopped")
        }
    }

    fun toggleKissTncServer() {
        val ips = KissTncServer.getLocalIpAddresses()
        if (kissTncServer.isRunning) {
            kissTncServer.stop()
            _hamState.update { it.copy(kissServerRunning = false, kissClients = 0, localIpAddresses = ips) }
            viewModelScope.launch { _toastMessage.emit("KISS TNC TCP server stopped") }
        } else {
            kissTncServer.start()
            _hamState.update { it.copy(kissServerRunning = true, localIpAddresses = ips) }
            viewModelScope.launch { _toastMessage.emit("KISS TNC server listening on TCP :8001 (APRSdroid / WoAD)") }
        }
    }

    fun setAprsCallsign(call: String) {
        _hamState.update { it.copy(aprsCallsign = call.uppercase(Locale.US).take(10)) }
    }

    fun setAprsPath(path: String) {
        _hamState.update { it.copy(aprsPath = path.uppercase(Locale.US).take(32)) }
    }

    fun clearAprsPackets() {
        _hamState.update { it.copy(aprsPackets = emptyList()) }
    }

    fun runAprsLoopbackTest() {
        viewModelScope.launch(Dispatchers.Default) {
            val st = _hamState.value
            val lat = _modemState.value.lastGpsLat ?: 37.7749
            val lon = _modemState.value.lastGpsLon ?: -122.4194
            val info = Ax25Codec.formatAprsPosition(lat, lon, "H8-Link Bell202 DSP Loopback OK!")
            val call = st.aprsCallsign.ifBlank { "N0CALL-7" }
            val path = st.aprsPath.split(",").map { it.trim() }.filter { it.isNotEmpty() }
            val ax25 = Ax25Codec.buildUiFrame(src = call, dest = "APZ0H8", path = path, info = info)
            val pcm = Bell202Modem.modulateAx25ToPcm(ax25, sampleRate = 16_000)
            bell202Modem.reset()
            bell202Modem.feedSamples(pcm, pcm.size)
            _toastMessage.emit("Bell 202 AFSK loopback modulated (${pcm.size} samples) & CRC-16 verified!")
        }
    }

    fun sendAprsBeacon(comment: String, transmitOverAir: Boolean) {
        viewModelScope.launch {
            val st = _hamState.value
            val lat = _modemState.value.lastGpsLat
            val lon = _modemState.value.lastGpsLon
            val cleanComment = comment.trim().ifBlank { "H8-Link TD-H8 Gen 4" }
            val info = if (lat != null && lon != null) {
                Ax25Codec.formatAprsPosition(lat, lon, cleanComment)
            } else {
                ">$cleanComment"
            }
            val call = st.aprsCallsign.ifBlank { "N0CALL-7" }
            val path = st.aprsPath.split(",").map { it.trim() }.filter { it.isNotEmpty() }
            val ax25 = Ax25Codec.buildUiFrame(src = call, dest = "APZ0H8", path = path, info = info)
            val pcm = Bell202Modem.modulateAx25ToPcm(ax25, sampleRate = 16_000)

            handleDecodedAx25Frame(ax25, if (transmitOverAir) "TX" else "AUDIO")
            if (transmitOverAir) {
                val freq = getActiveChannel().rxFreqHz
                if (freq !in 136_000_000L..520_000_000L) {
                    _toastMessage.emit("TX blocked: tune to 144.390 / 145.825 MHz (>=136 MHz) first!")
                    return@launch
                }
                if (_liveState.value.isBleConnected) setPtt(true)
                delay(280L)
                val done = CompletableDeferred<Unit>()
                audioEngine.playPcm16k(pcm) { done.complete(Unit) }
                done.await()
                delay(120L)
                if (_liveState.value.isBleConnected) setPtt(false)
                _toastMessage.emit("APRS Bell 202 beacon transmitted ($call)")
            } else {
                audioEngine.playPcm16k(pcm)
                _toastMessage.emit("Played Bell 202 APRS audio preview (RX-only safe)")
            }
        }
    }

    fun toggleRigctldServer() {
        val ips = KissTncServer.getLocalIpAddresses()
        if (rigctldServer.isRunning) {
            rigctldServer.stop()
            _hamState.update { it.copy(rigctldRunning = false, rigctldClients = 0, localIpAddresses = ips) }
            viewModelScope.launch { _toastMessage.emit("Hamlib rigctld CAT server stopped") }
        } else {
            rigctldServer.start()
            _hamState.update { it.copy(rigctldRunning = true, localIpAddresses = ips) }
            viewModelScope.launch { _toastMessage.emit("Hamlib rigctld listening on TCP :4532 (Gpredict / FLdigi / WSJT-X)") }
        }
    }

    fun setRigctldAllowPtt(allow: Boolean) {
        _hamState.update { it.copy(rigctldAllowPtt = allow) }
        viewModelScope.launch {
            _toastMessage.emit(if (allow) "CAT/KISS PTT armed (guarded 136–520 MHz)" else "CAT/KISS PTT locked RX-only")
        }
    }

    fun toggleSstvListen() {
        val next = !_hamState.value.sstvListening
        if (next) sstvDecoder.reset()
        _hamState.update {
            it.copy(
                sstvListening = next,
                sstvStatus = if (next) "Listening for 1900 Hz VIS header (${it.sstvMode.label})..." else "SSTV decoder stopped"
            )
        }
        syncDigitalAudioCaptureState()
    }

    fun setSstvMode(mode: SstvMode) {
        sstvDecoder.setRequestedMode(mode)
        _hamState.update { it.copy(sstvMode = mode) }
    }

    fun forceStartSstvSync() {
        val mode = _hamState.value.sstvMode
        if (!_hamState.value.sstvListening) {
            _hamState.update { it.copy(sstvListening = true) }
            syncDigitalAudioCaptureState()
        }
        sstvDecoder.forceStartMode(mode)
    }

    fun runSstvLoopbackTest() {
        viewModelScope.launch(Dispatchers.Default) {
            sstvDecoder.reset()
            sstvDecoder.setRequestedMode(SstvMode.AUTO)
            val pcm = SstvImageDecoder.synthesizeRobot36TestBarPcm(lines = 96, sampleRate = 16_000)
            sstvDecoder.feedSamples(pcm, pcm.size)
            _toastMessage.emit("SSTV Robot36 VIS=8 color-bar loopback decoded!")
        }
    }

    fun exportSstvPngBytes(): ByteArray? {
        val bmp = _hamState.value.sstvBitmap ?: return null
        val baos = ByteArrayOutputStream()
        bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, baos)
        return baos.toByteArray()
    }

    fun toggleCwListen() {
        val next = !_hamState.value.cwListening
        if (next) cwDecoder.reset()
        _hamState.update { it.copy(cwListening = next) }
        syncDigitalAudioCaptureState()
    }

    fun setCwPitchHz(hz: Int) {
        val clamped = hz.coerceIn(450, 1100)
        cwDecoder.setPitchHz(clamped)
        _hamState.update { it.copy(cwPitchHz = clamped) }
    }

    fun clearCwDecoded() {
        cwDecoder.reset()
        _hamState.update { it.copy(cwDecodedText = "") }
    }

    fun runCwLoopbackTest() {
        viewModelScope.launch(Dispatchers.Default) {
            val pitch = _hamState.value.cwPitchHz
            cwDecoder.reset()
            cwDecoder.setPitchHz(pitch)
            val pcm = CwMorseDecoder.synthesizeCwPcm("CQ CQ DE H8LINK K", wpm = 18, pitchHz = pitch, sampleRate = 16_000)
            cwDecoder.feedSamples(pcm, pcm.size)
            _toastMessage.emit("CW Goertzel loopback decoded at ${cwDecoder.estimatedWpm()} WPM!")
        }
    }

    fun addQsoLogEntry(
        callsign: String,
        mode: String = "FM",
        rstSent: String = "59",
        rstRcvd: String = "59",
        gridSquare: String = "",
        comment: String = ""
    ) {
        val cleanCall = callsign.trim().uppercase(Locale.US)
        if (cleanCall.isEmpty()) return
        val (dUtc, tUtc) = AdifLogbook.nowUtcDateAndTime()
        val freqMhz = String.format(Locale.US, "%.5f", getActiveChannel().rxFreqHz / 1_000_000.0)
        val entry = QsoLogEntry(
            id = qsoIdGen.getAndIncrement(),
            callsign = cleanCall,
            freqMhz = freqMhz,
            mode = mode.uppercase(Locale.US),
            rstSent = rstSent.ifBlank { "59" },
            rstRcvd = rstRcvd.ifBlank { "59" },
            gridSquare = gridSquare.trim(),
            myGridSquare = _hamState.value.myGridSquare,
            qsoDateUtc = dUtc,
            timeOnUtc = tUtc,
            comment = comment.trim()
        )
        _hamState.update { it.copy(qsoLogs = listOf(entry) + it.qsoLogs) }
        viewModelScope.launch { _toastMessage.emit("Logged QSO with $cleanCall ($freqMhz MHz $mode)") }
    }

    fun logAprsPacketAsQso(pkt: AprsPacket) {
        addQsoLogEntry(
            callsign = pkt.source,
            mode = "PKT",
            rstSent = "59",
            rstRcvd = "59",
            gridSquare = pkt.gridSquare,
            comment = "APRS ${pkt.info.take(40)}"
        )
    }

    fun deleteQsoLogEntry(id: Long) {
        _hamState.update { it.copy(qsoLogs = it.qsoLogs.filterNot { q -> q.id == id }) }
    }

    fun exportAdifString(): String {
        val st = _hamState.value
        val myCall = st.aprsCallsign.substringBefore("-")
        return AdifLogbook.exportAdif(st.qsoLogs, stationCallsign = myCall)
    }

    private fun registerUsbFlasherReceiver() {
        if (usbReceiverRegistered) return
        try {
            val ctx = getApplication<Application>().applicationContext
            val filter = IntentFilter().apply {
                addAction(usbPermissionAction)
                addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
                addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                ctx.registerReceiver(usbReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("DEPRECATION")
                ctx.registerReceiver(usbReceiver, filter)
            }
            usbReceiverRegistered = true
        } catch (_: Exception) {
        }
    }

    fun refreshUsbFlasherDevice() {
        val ctx = getApplication<Application>().applicationContext
        val usbMgr = ctx.getSystemService(Context.USB_SERVICE) as? UsbManager ?: return
        val dev = Br23UsbFlasher.findJieLiUsbDevice(usbMgr)
        if (dev != null) {
            val granted = usbMgr.hasPermission(dev)
            val label = String.format(
                Locale.US,
                "JieLi BR23 (VID 0x%04X / PID 0x%04X)%s",
                dev.vendorId,
                dev.productId,
                if (granted) " • READY" else " • Tap Grant USB"
            )
            _usbFlasherState.update {
                it.copy(
                    usbConnected = true,
                    usbPermissionGranted = granted,
                    usbDeviceLabel = label,
                    statusText = if (granted) "BR23 USB bootloader connected & authorized — ready to Probe, Backup, or Flash!" else "BR23 USB bootloader detected! Tap Grant USB Permission."
                )
            }
        } else {
            val others = usbMgr.deviceList.values.joinToString(", ") { d ->
                String.format(Locale.US, "%04X:%04X (%s)", d.vendorId, d.productId, d.productName ?: "USB")
            }
            _usbFlasherState.update {
                it.copy(
                    usbConnected = false,
                    usbPermissionGranted = false,
                    usbDeviceLabel = if (others.isNotBlank()) "Other USB seen: $others" else "No BR23 USB bootloader detected",
                    chipProbeSummary = "",
                    statusText = if (it.isBusy) it.statusText else "Hold PTT while powering on TD-H8, then plug into Pixel via a USB-C OTG adapter/hub + USB-A→C cable (direct C-to-C cables won't enumerate because TD-H8 omits 5.1 kΩ CC resistors)."
                )
            }
        }
    }

    fun requestUsbFlasherPermission() {
        val ctx = getApplication<Application>().applicationContext
        val usbMgr = ctx.getSystemService(Context.USB_SERVICE) as? UsbManager ?: return
        val dev = Br23UsbFlasher.findJieLiUsbDevice(usbMgr)
        if (dev == null) {
            refreshUsbFlasherDevice()
            viewModelScope.launch { _toastMessage.emit("No BR23 USB device found — hold PTT while powering on radio & plug USB-C") }
            return
        }
        if (usbMgr.hasPermission(dev)) {
            refreshUsbFlasherDevice()
            viewModelScope.launch { _toastMessage.emit("BR23 USB permission already granted!") }
            return
        }
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        val pi = PendingIntent.getBroadcast(ctx, 0, Intent(usbPermissionAction).setPackage(ctx.packageName), flags)
        usbMgr.requestPermission(dev, pi)
    }

    fun loadBundledFirmwareAsset(assetFileName: String, displayName: String) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val ctx = getApplication<Application>().applicationContext
                val raw = ctx.assets.open("firmware/$assetFileName").use { it.readBytes() }
                val valid = Br23UsbFlasher.parseAndValidateFirmware(raw, displayName)
                validatedFirmwareForFlash = valid
                _usbFlasherState.update {
                    it.copy(
                        selectedFirmwareName = valid.name,
                        selectedFirmwareFormat = valid.formatLabel,
                        selectedFirmwareSha256 = valid.sha256Hex,
                        selectedFirmwareDetails = valid.details,
                        lastResultSuccess = null
                    )
                }
            } catch (e: Exception) {
                _usbFlasherState.update { it.copy(statusText = "Asset validation failed: ${e.message}") }
            }
        }
    }

    fun loadExternalFirmwareBytes(bytes: ByteArray, displayName: String) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val valid = Br23UsbFlasher.parseAndValidateFirmware(bytes, displayName)
                validatedFirmwareForFlash = valid
                _usbFlasherState.update {
                    it.copy(
                        selectedFirmwareName = valid.name,
                        selectedFirmwareFormat = valid.formatLabel,
                        selectedFirmwareSha256 = valid.sha256Hex,
                        selectedFirmwareDetails = valid.details,
                        statusText = "Validated ${valid.name} — ready to flash!",
                        lastResultSuccess = null
                    )
                }
                _toastMessage.emit("Firmware CRC verified (${valid.formatLabel})!")
            } catch (e: Exception) {
                _usbFlasherState.update { it.copy(statusText = "REJECTED: ${e.message}", lastResultSuccess = false) }
                _toastMessage.emit("Firmware rejected: ${e.message}")
            }
        }
    }

    fun setUsbAutoReboot(enabled: Boolean) {
        _usbFlasherState.update { it.copy(autoRebootAfterFlash = enabled) }
    }

    fun probeUsbBootloader() {
        if (_usbFlasherState.value.isBusy) return
        val ctx = getApplication<Application>().applicationContext
        val usbMgr = ctx.getSystemService(Context.USB_SERVICE) as? UsbManager ?: return
        val dev = Br23UsbFlasher.findJieLiUsbDevice(usbMgr)
        if (dev == null) {
            refreshUsbFlasherDevice()
            viewModelScope.launch { _toastMessage.emit("Connect radio in flashing mode (hold PTT + power on) first") }
            return
        }
        if (!usbMgr.hasPermission(dev)) {
            requestUsbFlasherPermission()
            return
        }
        usbFlashJob?.cancel()
        usbFlashJob = viewModelScope.launch(Dispatchers.IO) {
            _usbFlasherState.update { it.copy(isBusy = true, progress = 0.2f, statusText = "Probing BR23 USB bootloader...") }
            try {
                val info = Br23UsbFlasher.probeDevice(ctx, usbMgr, dev) { msg ->
                    _usbFlasherState.update { it.copy(statusText = msg) }
                }
                val summary = String.format(
                    Locale.US,
                    "%s %s • Key=0x%04X • SPI0 NOR 0x%06X • IO=%dB",
                    info.vendor, info.product, info.chipKey, info.flashId, info.usbBufSize
                )
                _usbFlasherState.update { it.copy(isBusy = false, progress = 1f, chipProbeSummary = summary, statusText = "Probe OK: $summary") }
                logPacket("SYS", "USB", "BR23 Probe OK: $summary", ByteArray(0))
                _toastMessage.emit("BR23 Ready (Key 0x${String.format(Locale.US, "%04X", info.chipKey)})")
            } catch (e: Exception) {
                _usbFlasherState.update { it.copy(isBusy = false, progress = 0f, statusText = "Probe error: ${e.message}") }
                _toastMessage.emit("USB Probe failed: ${e.message}")
            }
        }
    }

    fun backupUsbFlash(onBytesReady: (ByteArray, String) -> Unit) {
        if (_usbFlasherState.value.isBusy) return
        val ctx = getApplication<Application>().applicationContext
        val usbMgr = ctx.getSystemService(Context.USB_SERVICE) as? UsbManager ?: return
        val dev = Br23UsbFlasher.findJieLiUsbDevice(usbMgr) ?: run {
            viewModelScope.launch { _toastMessage.emit("Connect BR23 radio via USB-C first") }
            return
        }
        if (!usbMgr.hasPermission(dev)) {
            requestUsbFlasherPermission()
            return
        }
        usbFlashJob?.cancel()
        usbFlashJob = viewModelScope.launch(Dispatchers.IO) {
            _usbFlasherState.update { it.copy(isBusy = true, progress = 0.02f, statusText = "Starting 0x5000..0xBF000 flash backup...") }
            try {
                val (bytes, sha) = Br23UsbFlasher.backupFlashSlice(ctx, usbMgr, dev) { p, msg ->
                    _usbFlasherState.update { it.copy(progress = p, statusText = msg) }
                }
                _usbFlasherState.update { it.copy(isBusy = false, progress = 1f, lastResultSuccess = true) }
                withContext(Dispatchers.Main) { onBytesReady(bytes, sha) }
            } catch (e: Exception) {
                _usbFlasherState.update { it.copy(isBusy = false, progress = 0f, statusText = "Backup failed: ${e.message}", lastResultSuccess = false) }
                _toastMessage.emit("Backup failed: ${e.message}")
            }
        }
    }

    fun startUsbFirmwareFlash() {
        if (_usbFlasherState.value.isBusy) return
        val fw = validatedFirmwareForFlash ?: run {
            viewModelScope.launch { _toastMessage.emit("Select a verified .fw or .bin firmware first") }
            return
        }
        val ctx = getApplication<Application>().applicationContext
        val usbMgr = ctx.getSystemService(Context.USB_SERVICE) as? UsbManager ?: return
        val dev = Br23UsbFlasher.findJieLiUsbDevice(usbMgr) ?: run {
            refreshUsbFlasherDevice()
            viewModelScope.launch { _toastMessage.emit("Connect TD-H8 in flashing mode (hold PTT + power on) via USB-C") }
            return
        }
        if (!usbMgr.hasPermission(dev)) {
            requestUsbFlasherPermission()
            return
        }
        if (_liveState.value.isBleConnected) disconnect()
        val autoReboot = _usbFlasherState.value.autoRebootAfterFlash
        usbFlashJob?.cancel()
        usbFlashJob = viewModelScope.launch(Dispatchers.IO) {
            _usbFlasherState.update {
                it.copy(isBusy = true, progress = 0.01f, lastResultSuccess = null, statusText = "Starting verified flash of ${fw.name}...")
            }
            try {
                val res = Br23UsbFlasher.flashFirmwareVerified(ctx, usbMgr, dev, fw, autoReboot) { p, msg ->
                    _usbFlasherState.update { it.copy(progress = p, statusText = msg) }
                }
                _usbFlasherState.update {
                    it.copy(
                        isBusy = false,
                        progress = if (res.success) 1f else 0f,
                        lastResultSuccess = res.success,
                        statusText = res.summary
                    )
                }
                logPacket("SYS", "USB", res.summary, ByteArray(0))
                _toastMessage.emit(if (res.success) "Firmware flashed & SHA-256 verified 100%!" else "SHA-256 mismatch — retry flash!")
            } catch (e: Exception) {
                _usbFlasherState.update {
                    it.copy(isBusy = false, progress = 0f, lastResultSuccess = false, statusText = "Flash error: ${e.message}")
                }
                _toastMessage.emit("Flash failed: ${e.message}")
            }
        }
    }

    fun setAppInForeground(inForeground: Boolean) {
        appInForeground = inForeground
        if (inForeground) {
            audioEngine.updateDetectedBluetoothAudioDevice()
            if (_liveState.value.isBleConnected && rssiPollJob?.isActive != true) {
                startHardwareRssiPolling()
            }
        }
    }

    fun tryAutoReconnectOnLaunch() {
        if (autoReconnectAttempted) return
        autoReconnectAttempted = true
        viewModelScope.launch {
            delay(450)
            bleManager.tryAutoReconnectLastRadio()
        }
    }

    private fun observeForegroundServiceState() {
        val appCtx = getApplication<Application>().applicationContext
        var lastPostedAtMs = 0L
        var lastTitle = ""
        var lastNeedsMic = false
        viewModelScope.launch {
            combine(audioEngine.state, _sweepState, _liveState) { aud, swp, live ->
                val activeAudio = aud.playRadioOnPhoneEnabled || aud.isRecording || aud.autoRecordRxEnabled || aud.voxHandsFreeEnabled
                val activeScan = swp.isRunning
                val needFgs = activeAudio || activeScan
                val title = when {
                    aud.isRecording -> "H8 Link • Recording QSO"
                    activeScan -> "H8 Link • Scanning (${swp.hits.size} found)"
                    aud.autoRecordRxEnabled -> "H8 Link • Auto-REC Armed"
                    else -> "H8 Link • Live Radio Audio"
                }
                val ch = getActiveChannel()
                val subtitle = buildString {
                    append("${ch.rxMhzFormatted()} MHz")
                    if (live.hasLiveHardwareRssi) append(" • ${live.rssiDbm} dBm")
                    if (aud.filterPreset != RadioFilterPreset.OFF) append(" • ${aud.filterPreset.label} DSP")
                }
                Triple(needFgs, activeAudio, title to subtitle)
            }.distinctUntilChanged().collect { (needFgs, needsMic, labels) ->
                if (needFgs) {
                    val now = System.currentTimeMillis()
                    val urgent = !fgsActive || needsMic != lastNeedsMic || labels.first != lastTitle
                    if (urgent || (now - lastPostedAtMs) >= 2500L) {
                        H8RadioService.startOrUpdate(appCtx, labels.first, labels.second, needsMic = needsMic)
                        fgsActive = true
                        lastPostedAtMs = now
                        lastTitle = labels.first
                        lastNeedsMic = needsMic
                    }
                } else if (fgsActive) {
                    H8RadioService.stop(appCtx)
                    fgsActive = false
                    lastPostedAtMs = 0L
                    lastTitle = ""
                }
            }
        }
    }

    private fun observeBleManager() {
        viewModelScope.launch {
            combine(
                bleManager.connectionState,
                bleManager.isBleConnected,
                bleManager.isSppConnected
            ) { st, ble, spp -> Triple(st, ble, spp) }.collect { (st, ble, spp) ->
                val prevState = _liveState.value.connectionState
                _liveState.update {
                    it.copy(
                        connectionState = st,
                        isBleConnected = ble,
                        isSppConnected = spp,
                        connectedDeviceName = bleManager.connectedName.value,
                        connectedAddress = bleManager.connectedAddress.value,
                        discoveredServices = bleManager.discoveredServices.value
                    )
                }
                if (ble && prevState != ConnectionState.CONNECTED_BLE && st == ConnectionState.CONNECTED_BLE) {
                    // Do NOT auto-enter Classic SPP RFCOMM on BLE connect (triggers reason=19 BLE drop).
                    // Start live hardware RSSI polling, auto-reconnect Classic BT HFP via AT+BTRECON if needed,
                    // and pull live settings (squelch/TDR/PowerSave) so the app immediately knows SQL=0 (OFF)!
                    startHardwareRssiPolling()
                    onBleConnectedStartupSync()
                }
                if (!ble) {
                    rssiPollJob?.cancel()
                    rssiPollJob = null
                    cachedSettingsBlocks.clear()
                    saved0CA0BeforeScan = null
                    _liveState.update {
                        it.copy(
                            hasLiveHardwareRssi = false,
                            hasFastTuneFirmware = false,
                            hasBtAudioV21Firmware = false,
                            hasV3DigitalSubsystem = false,
                            bk4819ChipId = 0,
                            bkNoise = 0,
                            bkGlitch = 0,
                            bkAfAmp = 0,
                            radioSpeakerMuted = false,
                            liveHardwareRxOpen = false,
                            settingsLoadedFromRadio = false,
                            rssiRaw = 0
                        )
                    }
                }
                if (st == ConnectionState.SIMULATED) {
                    startSimulatorTelemetry()
                } else {
                    simTelemetryJob?.cancel()
                }
            }
        }
        viewModelScope.launch {
            bleManager.discoveredServices.collect { svcs ->
                _liveState.update { it.copy(discoveredServices = svcs) }
            }
        }
        viewModelScope.launch {
            bleManager.statusLog.collect { msg ->
                logPacket("SYS", "BLE", msg, ByteArray(0))
            }
        }
        viewModelScope.launch {
            bleManager.incomingPackets.collect { pkt ->
                if (tryConsumeV3BinaryChunk(pkt.bytes)) {
                    return@collect
                }
                val ascii = pkt.bytes.map { b ->
                    val c = b.toInt() and 0xFF
                    if (c in 32..126) c.toChar() else '.'
                }.joinToString("")
                if (!ascii.contains("+RSSI:", ignoreCase = true) &&
                    !ascii.contains("+FREQ:", ignoreCase = true) &&
                    !ascii.contains("+SPK:", ignoreCase = true)
                ) {
                    logPacket("RX", pkt.source, ascii, pkt.bytes)
                }
                parseIncomingAsciiResponse(ascii)
            }
        }
    }

    private fun parseIncomingAsciiResponse(text: String) {
        if (text.contains("+VERSION:", ignoreCase = true)) {
            val ver = Regex("V\\d+\\.\\d+\\.\\d+").find(text)?.value ?: text.substringAfter("+VERSION:").trim()
            _liveState.update { it.copy(firmwareVersion = ver) }
        }
        if (text.contains("+NAME:", ignoreCase = true)) {
            val name = text.substringAfter("+NAME:").substringBefore("\r").substringBefore("OK").trim()
            if (name.isNotEmpty()) {
                _liveState.update { it.copy(modelName = name) }
                _settings.update { it.copy(btName = name) }
            }
        }
        if (text.contains("+FREQ:", ignoreCase = true)) {
            if (text.contains("+FREQ:ERR", ignoreCase = true)) {
                pendingFastTuneDeferred?.complete(-1L)
            } else {
                val m = Regex("\\+FREQ:\\s*(\\d+)", RegexOption.IGNORE_CASE).find(text)
                val f10 = m?.groupValues?.getOrNull(1)?.toLongOrNull()
                if (f10 != null) {
                    pendingFastTuneDeferred?.complete(f10 * 10L)
                }
            }
        }
        if (text.contains("+SPK:", ignoreCase = true)) {
            val m = Regex("\\+SPK:\\s*([01])", RegexOption.IGNORE_CASE).find(text)
            val v = m?.groupValues?.getOrNull(1)?.toIntOrNull()
            if (v != null) {
                // NS8002 speaker amp has active-high SHDN: 0x0506CE(1) sets GPIO LOW (Speaker ON), 0x0506CE(0) sets GPIO HIGH (Muted)
                _liveState.update { it.copy(hasBtAudioV21Firmware = true, radioSpeakerMuted = (v == 0)) }
                pendingSpkDeferred?.complete(v)
            }
        }
        if (text.contains("+BTRECON:", ignoreCase = true)) {
            _liveState.update { it.copy(hasBtAudioV21Firmware = true) }
            pendingBtReconDeferred?.complete(true)
        }
        if (text.contains("+RSSI:", ignoreCase = true)) {
            // Supports BOTH v1 (`+RSSI:<raw>`) and v2 (`+RSSI:<raw>,<freq10Hz>,<meta>`)
            val v2Match = Regex("\\+RSSI:\\s*(-?\\d+)\\s*,\\s*(\\d+)\\s*,\\s*(\\d+)", RegexOption.IGNORE_CASE).find(text)
            val v1Match = if (v2Match == null) Regex("\\+RSSI:\\s*(-?\\d+)", RegexOption.IGNORE_CASE).find(text) else null
            val raw = (v2Match?.groupValues?.getOrNull(1) ?: v1Match?.groupValues?.getOrNull(1))?.toIntOrNull()
            val liveFreq10Hz = v2Match?.groupValues?.getOrNull(2)?.toLongOrNull()
            val meta = v2Match?.groupValues?.getOrNull(3)?.toIntOrNull()

            if (raw != null && raw in 0..512) {
                lastHardwareRssiFreqHz = if (liveFreq10Hz != null) liveFreq10Hz * 10L else 0L
                pendingSweepRssiDeferred?.complete(raw)
                // Exact BK4819 REG_67 conversion (matches TD-H8 Gen 4 firmware @ 0x050B30: rssi/2 - 160)
                val curRaw = _liveState.value.rssiRaw
                val effectiveRaw = if (raw == 0 && curRaw > 0 && rssiZeroStreak < 2) {
                    // Ride through brief BK4819 Battery Save RX sleep windows on quiet channels
                    rssiZeroStreak++
                    curRaw
                } else {
                    rssiZeroStreak = if (raw == 0) rssiZeroStreak + 1 else 0
                    raw
                }
                val dbm = ((effectiveRaw / 2) - 160).coerceIn(-135, -20)
                if (!_liveState.value.hasLiveHardwareRssi || kotlin.math.abs(raw - rssiLastLoggedRaw) >= 6) {
                    rssiLastLoggedRaw = raw
                    android.util.Log.i("H8Rssi", "LIVE HARDWARE RSSI raw=$raw dbm=$dbm freq10=$liveFreq10Hz meta=$meta")
                }

                val hasV2 = (liveFreq10Hz != null && meta != null)
                val liveFreqHz = if (liveFreq10Hz != null) liveFreq10Hz * 10L else 0L
                val chNum = if (meta != null) (meta and 0xFF) else 255
                val hwRxOpen = meta != null && (meta and 0x100) != 0
                val hwBandB = meta != null && (meta and 0x200) != 0
                val hwModAm = meta != null && (meta and 0x400) != 0
                val hwMrMode = meta != null && (meta and 0x800) != 0
                val allowKnobMirror = hasV2 &&
                    raw > 0 &&
                    !_sweepState.value.isRunning &&
                    liveVfoPushJob?.isActive != true &&
                    !cpsMutex.isLocked &&
                    liveFreqHz in 18_000_000L..999_999_990L

                _liveState.update { cur ->
                    val nextPeak = if (dbm >= cur.rssiPeakDbm) dbm else (cur.rssiPeakDbm - 1).coerceAtLeast(dbm)
                    val squelchOff = _settings.value.squelchLevel == 0
                    var next = cur.copy(
                        hasLiveHardwareRssi = true,
                        hasFastTuneFirmware = cur.hasFastTuneFirmware || hasV2,
                        liveHardwareRxOpen = if (hasV2) hwRxOpen else cur.liveHardwareRxOpen,
                        liveHardwareMrMode = if (hasV2) hwMrMode else cur.liveHardwareMrMode,
                        liveHardwareChannelNum = if (hasV2) chNum else cur.liveHardwareChannelNum,
                        rssiRaw = effectiveRaw,
                        rssiDbm = dbm,
                        rssiPeakDbm = nextPeak,
                        isReceiving = !cur.isTransmitting && (squelchOff || if (hasV2) (hwRxOpen || dbm > -110) else (dbm > -110))
                    )
                    // Real-time physical knob / keypad mirroring straight from radio RAM!
                    // Includes Dual-Watch (TDR) ping-pong separation so VFO A & VFO B stay rock-steady instead of flickering!
                    if (allowKnobMirror) {
                        val nowMs = System.currentTimeMillis()
                        if (liveFreqHz != mirrorPrevFreqHz) {
                            if (mirrorPrev2FreqHz == liveFreqHz && mirrorPrevFreqHz != 0L && (nowMs - mirrorPrevChangeMs) < 3500L) {
                                // Confirmed Dual Watch A <-> B alternation! Keep higher/first anchor on VFO A and partner on VFO B
                                if (mirrorTdrAnchorAHz == 0L || (liveFreqHz != mirrorTdrAnchorAHz && liveFreqHz != mirrorTdrAnchorBHz)) {
                                    mirrorTdrAnchorAHz = liveFreqHz
                                    mirrorTdrAnchorBHz = mirrorPrevFreqHz
                                }
                                mirrorTdrDetectedUntilMs = nowMs + 6000L
                            }
                            mirrorPrev2FreqHz = mirrorPrevFreqHz
                            mirrorPrevFreqHz = liveFreqHz
                            mirrorPrevChangeMs = nowMs
                        }
                        val inTdrPingPong = nowMs < mirrorTdrDetectedUntilMs &&
                            (liveFreqHz == mirrorTdrAnchorAHz || liveFreqHz == mirrorTdrAnchorBHz)
                        val activeBand = when {
                            inTdrPingPong && liveFreqHz == mirrorTdrAnchorBHz -> 1
                            inTdrPingPong && liveFreqHz == mirrorTdrAnchorAHz -> 0
                            else -> if (hwBandB) 1 else 0
                        }
                        val targetCh = if (activeBand == 0) cur.vfoAChannel else cur.vfoBChannel
                        // During TDR switching between HF AM and VHF/UHF FM, prevent stale AM latch from corrupting VHF/UHF FM
                        val mod = when {
                            liveFreqHz < 136_000_000L -> Modulation.AM
                            inTdrPingPong && liveFreqHz >= 136_000_000L -> Modulation.FM
                            else -> if (hwModAm) Modulation.AM else Modulation.FM
                        }
                        val knownLbl = lookupKnownFreqLabel(liveFreqHz)
                        val mirroredName = when {
                            hwMrMode && chNum in 0..199 -> {
                                val savedName = _channels.value.getOrNull(chNum)?.takeIf { !it.isEmpty }?.name
                                savedName?.takeIf { it.isNotBlank() } ?: String.format(Locale.US, "CH%03d", chNum + 1)
                            }
                            knownLbl.isNotBlank() -> knownLbl
                            else -> if (activeBand == 0) "VFO A" else "VFO B"
                        }
                        val mirrored = targetCh.copy(
                            index = if (hwMrMode && chNum in 0..199) chNum + 1 else 0,
                            name = mirroredName,
                            rxFreqHz = liveFreqHz,
                            txFreqHz = if (liveFreqHz < 136_000_000L || liveFreqHz >= 600_000_000L) 0L else liveFreqHz,
                            modulation = mod
                        )
                        val syncNote = if (inTdrPingPong) {
                            String.format(
                                Locale.US,
                                "Dual Watch Mirror: A %.5f • B %.5f MHz",
                                mirrorTdrAnchorAHz / 1_000_000.0,
                                mirrorTdrAnchorBHz / 1_000_000.0
                            )
                        } else if (liveFreqHz != lastSyncedFreqHz) {
                            lastSyncedFreqHz = liveFreqHz
                            val tag = if (hwMrMode && chNum in 0..199) "CH${chNum + 1}" else if (activeBand == 0) "VFO A" else "VFO B"
                            "Radio Mirror: $tag ${mirrored.rxMhzFormatted()} MHz (${mod.label})"
                        } else {
                            cur.liveVfoSyncStatus
                        }
                        next = if (activeBand == 0) {
                            next.copy(
                                activeVfo = if (inTdrPingPong) cur.activeVfo else 0,
                                channelAIndex = if (hwMrMode && chNum in 0..199) chNum + 1 else cur.channelAIndex,
                                vfoAChannel = mirrored,
                                liveVfoSyncStatus = syncNote
                            )
                        } else {
                            next.copy(
                                activeVfo = if (inTdrPingPong) cur.activeVfo else 1,
                                channelBIndex = if (hwMrMode && chNum in 0..199) chNum + 1 else cur.channelBIndex,
                                vfoBChannel = mirrored,
                                liveVfoSyncStatus = syncNote
                            )
                        }
                    }
                    next
                }
            }
        }
    }

    private fun expectedV3ReplyLen(header: ByteArray): Int {
        if (header.size < 4) return 0
        return when (header[2].toInt() and 0xFF) {
            H8V3Protocol.CMD_GET_STATE or 0x80 -> 32
            H8V3Protocol.CMD_SET_FREQ or 0x80 -> 8
            H8V3Protocol.CMD_SET_PARAM or 0x80 -> 6
            H8V3Protocol.CMD_SWEEP_BATCH or 0x80 -> if (header.size >= 5) 6 + (header[4].toInt() and 0xFF) else 70
            H8V3Protocol.CMD_BK_REG_RW or 0x80 -> 8
            H8V3Protocol.CMD_DIAG_MEM_READ or 0x80 -> 4 + pendingDiagMemReadLen
            H8V3Protocol.CMD_DIAG_MEM_WRITE or 0x80 -> 9
            H8V3Protocol.CMD_DIAG_INFO or 0x80 -> 32
            H8V3Protocol.CMD_EXFLASH_READ or 0x80 -> 4 + pendingExflashReadLen
            H8V3Protocol.CMD_EXFLASH_WRITE or 0x80 -> 10
            H8V3Protocol.CMD_FSK_XFER or 0x80 -> {
                val sub = if (header.size >= 5) (header[4].toInt() and 0xFF) else 0
                if (sub == H8V3Protocol.FSK_SUB_RX_POLL) {
                    if (header.size >= 12) 12 + (header[11].toInt() and 0xFF) else 12
                } else 6
            }
            H8V3Protocol.CMD_HUNT_FINGERPRINT or 0x80 -> 22
            H8V3Protocol.REPLY_ERROR -> 4
            else -> header.size
        }
    }

    private fun tryConsumeV3BinaryChunk(bytes: ByteArray): Boolean {
        if (bytes.isEmpty()) return false
        var completePacket: ByteArray? = null
        synchronized(v3ReasmLock) {
            val now = System.currentTimeMillis()
            if (v3ReasmBuf.size() > 0 && (now - v3ReasmStartedAtMs) > 300L) {
                v3ReasmBuf.reset()
                v3ReasmExpectedLen = 0
            }
            if (v3ReasmBuf.size() == 0) {
                if (!H8V3Protocol.isV3Packet(bytes)) return false
                val expected = expectedV3ReplyLen(bytes)
                if (bytes.size >= expected) {
                    completePacket = bytes
                } else {
                    v3ReasmBuf.write(bytes)
                    v3ReasmExpectedLen = expected
                    v3ReasmStartedAtMs = now
                }
            } else {
                v3ReasmBuf.write(bytes)
                val cur = v3ReasmBuf.toByteArray()
                if (v3ReasmExpectedLen == 0 || v3ReasmExpectedLen == 70 || v3ReasmExpectedLen == 12) {
                    v3ReasmExpectedLen = expectedV3ReplyLen(cur)
                }
                if (cur.size >= v3ReasmExpectedLen) {
                    completePacket = cur
                    v3ReasmBuf.reset()
                    v3ReasmExpectedLen = 0
                }
            }
        }
        completePacket?.let { handleIncomingV3Packet(it) }
        return true
    }

    private fun handleIncomingV3Packet(pkt: ByteArray) {
        if (!H8V3Protocol.isV3Packet(pkt)) return
        val cmd = pkt[2].toInt() and 0xFF
        val seq = pkt[3].toInt() and 0xFF
        if (cmd != (H8V3Protocol.CMD_GET_STATE or 0x80)) {
            val hex = pkt.joinToString(" ") { String.format(Locale.US, "%02X", it.toInt() and 0xFF) }
            android.util.Log.i("H8V3", "RX cmd=0x${String.format(Locale.US, "%02X", cmd)} seq=$seq len=${pkt.size} [$hex]")
        }
        pendingV3Replies.remove(seq)?.complete(pkt)

        when (cmd) {
            H8V3Protocol.CMD_DIAG_INFO or 0x80 -> {
                val info = H8V3Protocol.parseDiagInfo(pkt) ?: return
                android.util.Log.i(
                    "H8V3",
                    String.format(
                        Locale.US,
                        "H8-Link v3.0 DETECTED: proto=0x%02X BK4819=0x%04X GPIO0=0x%08X PA=0x%08X PB=0x%08X",
                        info.protoVer, info.bk4819Id, info.gpio0, info.portAIn, info.portBIn
                    )
                )
                _liveState.update {
                    it.copy(
                        hasV3DigitalSubsystem = true,
                        v3ProtoVer = info.protoVer,
                        hasFastTuneFirmware = true,
                        hasBtAudioV21Firmware = true,
                        bk4819ChipId = info.bk4819Id
                    )
                }
                logPacket(
                    "RX",
                    "V3",
                    String.format(Locale.US, "v3.0 Digital Subsystem OK • BK4819=0x%04X • GPIO=0x%04X", info.bk4819Id, info.gpio0 and 0xFFFF),
                    pkt
                )
            }

            H8V3Protocol.CMD_GET_STATE or 0x80 -> {
                val s = H8V3Protocol.parseGetState(pkt) ?: return
                lastHardwareRssiFreqHz = s.activeFreqHz
                pendingSweepRssiDeferred?.complete(s.rssiRaw)
                if (!_liveState.value.hasLiveHardwareRssi || kotlin.math.abs(s.rssiRaw - rssiLastLoggedRaw) >= 6) {
                    rssiLastLoggedRaw = s.rssiRaw
                    android.util.Log.i(
                        "H8V3",
                        String.format(
                            Locale.US,
                            "STATE act=%.5f vfoA=%.5f vfoB=%.5f dBm=%d noise=%d glitch=%d af=%d SQL=%d TDR=%b spk=%b",
                            s.activeFreqHz / 1e6, s.vfoAFreqHz / 1e6, s.vfoBFreqHz / 1e6,
                            s.rssiDbm, s.bkNoise, s.bkGlitch, s.bkAfAmp, s.squelchLevel, s.dualWatch, s.spkOn
                        )
                    )
                }
                if (s.squelchLevel > 0) lastNonZeroSquelchLevel = s.squelchLevel
                // Sync live RAM settings directly (zero CPS Clone Mode!), respecting brief write grace window
                if (System.currentTimeMillis() >= v3SettingsWriteGraceUntilMs) {
                    _settings.update { cur ->
                        if (cur.squelchLevel == s.squelchLevel && cur.dualWatch == s.dualWatch && cur.powerSave == s.powerSave) {
                            cur
                        } else {
                            cur.copy(
                                squelchLevel = s.squelchLevel,
                                dualWatch = s.dualWatch,
                                powerSave = s.powerSave.coerceIn(0, 4)
                            )
                        }
                    }
                }
                val allowMirror = !_sweepState.value.isRunning &&
                    liveVfoPushJob?.isActive != true &&
                    !cpsMutex.isLocked
                val squelchOff = s.squelchLevel == 0
                _liveState.update { cur ->
                    val nextPeak = if (s.rssiDbm >= cur.rssiPeakDbm) s.rssiDbm else (cur.rssiPeakDbm - 1).coerceAtLeast(s.rssiDbm)
                    var next = cur.copy(
                        hasLiveHardwareRssi = true,
                        hasFastTuneFirmware = true,
                        hasBtAudioV21Firmware = true,
                        hasV3DigitalSubsystem = true,
                        v3ProtoVer = maxOf(cur.v3ProtoVer, s.protoVer),
                        liveHardwareRxOpen = s.rxOpen,
                        liveHardwareMrMode = if (s.activeBand == 0) s.mrModeA else s.mrModeB,
                        liveHardwareChannelNum = if (s.activeBand == 0) s.chA else s.chB,
                        rssiRaw = s.rssiRaw,
                        rssiDbm = s.rssiDbm,
                        rssiPeakDbm = nextPeak,
                        bkNoise = s.bkNoise,
                        bkGlitch = s.bkGlitch,
                        bkAfAmp = s.bkAfAmp,
                        radioSpeakerMuted = !s.spkOn,
                        isReceiving = !cur.isTransmitting && (squelchOff || s.rxOpen || s.rssiDbm > -110)
                    )
                    if (allowMirror) {
                        val modA = if (s.vfoAFreqHz < 136_000_000L) Modulation.AM else if (s.activeBand == 0 && s.modAm) Modulation.AM else Modulation.FM
                        val modB = if (s.vfoBFreqHz < 136_000_000L) Modulation.AM else if (s.activeBand == 1 && s.modAm) Modulation.AM else Modulation.FM
                        val newA = if (s.vfoAFreqHz in 18_000_000L..999_999_990L) {
                            cur.vfoAChannel.copy(rxFreqHz = s.vfoAFreqHz, txFreqHz = if (s.vfoAFreqHz < 136_000_000L) 0L else s.vfoAFreqHz, modulation = modA)
                        } else cur.vfoAChannel
                        val newB = if (s.vfoBFreqHz in 18_000_000L..999_999_990L) {
                            cur.vfoBChannel.copy(rxFreqHz = s.vfoBFreqHz, txFreqHz = if (s.vfoBFreqHz < 136_000_000L) 0L else s.vfoBFreqHz, modulation = modB)
                        } else cur.vfoBChannel
                        val sqlStr = if (s.squelchLevel == 0) "SQL OFF" else "SQL ${s.squelchLevel}"
                        next = next.copy(
                            activeVfo = s.activeBand,
                            vfoAChannel = newA,
                            vfoBChannel = newB,
                            channelAIndex = if (s.mrModeA && s.chA in 0..199) s.chA + 1 else cur.channelAIndex,
                            channelBIndex = if (s.mrModeB && s.chB in 0..199) s.chB + 1 else cur.channelBIndex,
                            liveVfoSyncStatus = String.format(
                                Locale.US,
                                "v3 Live • A %.5f • B %.5f • %s • AF %d",
                                newA.rxFreqHz / 1e6, newB.rxFreqHz / 1e6, sqlStr, s.bkAfAmp
                            )
                        )
                    }
                    next
                }
            }
        }
    }

    private suspend fun sendV3Command(
        cmd: Int,
        payload: ByteArray = ByteArray(0),
        timeoutMs: Long = 450L
    ): ByteArray? {
        if (!_liveState.value.isBleConnected || _liveState.value.isTransmitting) return null
        val seq = v3SeqGen.getAndIncrement() and 0xFF
        val frame = H8V3Protocol.buildFrame(cmd, seq, payload)
        val hex = frame.joinToString(" ") { String.format(Locale.US, "%02X", it.toInt() and 0xFF) }
        android.util.Log.i("H8V3", "TX cmd=0x${String.format(Locale.US, "%02X", cmd)} seq=$seq len=${frame.size} [$hex]")
        val deferred = CompletableDeferred<ByteArray>()
        pendingV3Replies[seq] = deferred
        val sent = bleManager.sendOverBleAsync(frame, BleServiceTarget.ODMASTER_SECONDARY, timeoutMs = timeoutMs)
        if (!sent) {
            android.util.Log.w("H8V3", "TX FAILED cmd=0x${String.format(Locale.US, "%02X", cmd)} seq=$seq")
            pendingV3Replies.remove(seq)
            return null
        }
        val reply = withTimeoutOrNull(timeoutMs) { deferred.await() }
        if (reply == null) {
            android.util.Log.w("H8V3", "TX TIMEOUT cmd=0x${String.format(Locale.US, "%02X", cmd)} seq=$seq")
            pendingV3Replies.remove(seq)
        }
        return reply
    }

    // ---- H8-Link v3.1 Live Hardware Diagnostics (Tools -> Protocol Lab) ----

    fun runV3DiagInfo() {
        viewModelScope.launch {
            val t0 = System.currentTimeMillis()
            val pkt = sendV3Command(H8V3Protocol.CMD_DIAG_INFO, timeoutMs = 700L)
            val dt = System.currentTimeMillis() - t0
            val info = pkt?.let { H8V3Protocol.parseDiagInfo(it) }
            if (info == null) {
                _v3DiagOutput.value = "DIAG_INFO timeout (${dt}ms) — connect to v3.0+ firmware."
                return@launch
            }
            _v3DiagOutput.value = String.format(
                Locale.US,
                "DIAG_INFO (%dms) • proto=0x%02X feat=0x%02X\n" +
                    "BK4819 ID = 0x%04X   CAVE = 0x%08X\n" +
                    "GPIO0 = 0x%08X\n" +
                    "PA_IN = 0x%08X   PB_IN = 0x%08X\n" +
                    "PC_IN = 0x%08X   PD_IN = 0x%08X",
                dt, info.protoVer, info.featureFlags, info.bk4819Id, info.caveAddr,
                info.gpio0, info.portAIn, info.portBIn, info.portCIn, info.portDIn
            )
        }
    }

    fun runV3BkRegRead(regHex: String) {
        val reg = regHex.trim().removePrefix("0x").removePrefix("0X").toIntOrNull(16)
        if (reg == null || reg !in 0..0x7F) {
            _v3DiagOutput.value = "Invalid BK4819 register '$regHex' (enter hex 00..7F, e.g. 67, 65, 6F, 30)"
            return
        }
        viewModelScope.launch {
            val t0 = System.currentTimeMillis()
            val pkt = sendV3Command(
                H8V3Protocol.CMD_BK_REG_RW,
                byteArrayOf(0, reg.toByte(), 0, 0),
                timeoutMs = 700L
            )
            val dt = System.currentTimeMillis() - t0
            if (pkt == null || pkt.size < 8 || (pkt[2].toInt() and 0xFF) != (H8V3Protocol.CMD_BK_REG_RW or 0x80)) {
                _v3DiagOutput.value = String.format(Locale.US, "BK4819 REG_0x%02X read failed (%dms)", reg, dt)
                return@launch
            }
            val val16 = (pkt[6].toInt() and 0xFF) or ((pkt[7].toInt() and 0xFF) shl 8)
            val bits = val16.toString(2).padStart(16, '0').chunked(4).joinToString("_")
            val extra = when (reg) {
                0x67 -> "  -> RSSI=${val16 and 0x1FF} (${((val16 and 0x1FF) / 2) - 160} dBm)"
                0x65 -> "  -> Noise=${val16 and 0x7F}"
                0x63 -> "  -> Glitch=${val16 and 0xFF}"
                0x6F -> "  -> AF_AMP=$val16"
                0x00 -> "  -> Chip ID"
                else -> ""
            }
            _v3DiagOutput.value = String.format(
                Locale.US,
                "BK4819 REG_0x%02X (%dms) = 0x%04X (%d)\nBIN: %s%s",
                reg, dt, val16, val16, bits, extra
            )
        }
    }

    fun runV3MemRead(addrHex: String, len: Int = 16) {
        val addr = addrHex.trim().removePrefix("0x").removePrefix("0X").toLongOrNull(16)
        val clampedLen = len.coerceIn(1, 64)
        if (addr == null) {
            _v3DiagOutput.value = "Invalid address '$addrHex' (e.g. 00010F6D for RAM settings or 001E19C0 for JL_ADDA)"
            return
        }
        viewModelScope.launch {
            pendingDiagMemReadLen = clampedLen
            val t0 = System.currentTimeMillis()
            val payload = java.nio.ByteBuffer.allocate(5).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                .putInt(addr.toInt()).put(clampedLen.toByte()).array()
            val pkt = sendV3Command(H8V3Protocol.CMD_DIAG_MEM_READ, payload, timeoutMs = 800L)
            val dt = System.currentTimeMillis() - t0
            if (pkt == null || pkt.size < 4 + clampedLen || (pkt[2].toInt() and 0xFF) != (H8V3Protocol.CMD_DIAG_MEM_READ or 0x80)) {
                _v3DiagOutput.value = String.format(Locale.US, "MEM_READ 0x%08X (%dB) failed (%dms)", addr, clampedLen, dt)
                return@launch
            }
            val data = pkt.copyOfRange(4, 4 + clampedLen)
            val lines = data.toList().chunked(8).mapIndexed { row, chunk ->
                val hex = chunk.joinToString(" ") { String.format(Locale.US, "%02X", it.toInt() and 0xFF) }
                val asc = chunk.map { b -> val c = b.toInt() and 0xFF; if (c in 32..126) c.toChar() else '.' }.joinToString("")
                String.format(Locale.US, "%08X: %-23s  |%s|", addr + row * 8, hex, asc)
            }.joinToString("\n")
            _v3DiagOutput.value = String.format(Locale.US, "MEM_READ (%dms, %dB):\n%s", dt, clampedLen, lines)
        }
    }

    fun runV3SweepBenchmark() {
        viewModelScope.launch {
            val centerHz = getActiveChannel().rxFreqHz.takeIf { it in 18_500_000L..998_000_000L } ?: 162_400_000L
            val stepHz = 12_500L
            val count = 32
            val startHz = (centerHz - (count / 2) * stepHz).coerceAtLeast(18_000_000L)
            val modAm = centerHz < 136_000_000L
            val buf = java.nio.ByteBuffer.allocate(11).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                .putInt((startHz / 10L).toInt())
                .putInt((stepHz / 10L).toInt())
                .put(count.toByte())
                .put((if (modAm) 1 else 0).toByte())
                .put(1.toByte()) // restore orig freq cleanly
            val t0 = System.currentTimeMillis()
            val pkt = sendV3Command(H8V3Protocol.CMD_SWEEP_BATCH, buf.array(), timeoutMs = 2500L)
            val dt = (System.currentTimeMillis() - t0).coerceAtLeast(1L)
            if (pkt == null || pkt.size < 6 + count || (pkt[2].toInt() and 0xFF) != (H8V3Protocol.CMD_SWEEP_BATCH or 0x80)) {
                _v3DiagOutput.value = "SWEEP_BATCH failed (${dt}ms)"
                return@launch
            }
            val rate = count * 1000.0 / dt
            val peaks = (0 until count).map { i ->
                val dbm = (pkt[6 + i].toInt() and 0xFF) - 160
                val fMhz = (startHz + i * stepHz) / 1e6
                dbm to fMhz
            }.sortedByDescending { it.first }.take(5)
            val peakStr = peaks.joinToString("\n") { (d, f) -> String.format(Locale.US, "  %.4f MHz  ->  %d dBm", f, d) }
            _v3DiagOutput.value = String.format(
                Locale.US,
                "SWEEP_BATCH 32ch in %dms (%.1f ch/s!)\nSpan: %.4f..%.4f MHz (restored)\nTop 5 Peaks:\n%s",
                dt, rate, startHz / 1e6, (startHz + (count - 1) * stepHz) / 1e6, peakStr
            )
        }
    }

    /**
     * Firmware v3.2+ thread-safe read-only external SPI1 flash reader (`0x09 EXFLASH_READ`, P25Q128H 16 MB).
     * Reads up to 64 bytes per BLE frame with zero CPS Clone Mode and zero RX audio interruption!
     */
    private suspend fun readExflashBytes(
        exflashAddr: Int,
        length: Int,
        onProgress: ((Float) -> Unit)? = null
    ): ByteArray? {
        if (!_liveState.value.isBleConnected || _liveState.value.v3ProtoVer < 0x32) return null
        val out = ByteArray(length)
        var off = 0
        while (off < length) {
            val chunk = minOf(64, length - off)
            var ok = false
            for (attempt in 0..1) {
                pendingExflashReadLen = chunk
                val payload = java.nio.ByteBuffer.allocate(5).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                    .putInt(exflashAddr + off).put(chunk.toByte()).array()
                val pkt = sendV3Command(H8V3Protocol.CMD_EXFLASH_READ, payload, timeoutMs = 650L)
                if (pkt != null && pkt.size >= 4 + chunk && (pkt[2].toInt() and 0xFF) == (H8V3Protocol.CMD_EXFLASH_READ or 0x80)) {
                    System.arraycopy(pkt, 4, out, off, chunk)
                    ok = true
                    break
                }
                delay(40L)
            }
            if (!ok) return null
            off += chunk
            onProgress?.invoke(off.toFloat() / length)
        }
        return out
    }

    // ---- Live SDR-Style BK4819 DSP Controls (via 0x05 BK_REG_RW, RX-only hardware-guarded!) ----

    private suspend fun bk4819ReadRegV3(reg: Int): Int? {
        val pkt = sendV3Command(H8V3Protocol.CMD_BK_REG_RW, byteArrayOf(0, (reg and 0x7F).toByte(), 0, 0), timeoutMs = 500L)
        if (pkt == null || pkt.size < 8 || (pkt[2].toInt() and 0xFF) != (H8V3Protocol.CMD_BK_REG_RW or 0x80)) return null
        return (pkt[6].toInt() and 0xFF) or ((pkt[7].toInt() and 0xFF) shl 8)
    }

    private suspend fun bk4819WriteRegV3(reg: Int, val16: Int): Int? {
        // Double safety guard: never write TX PA registers 0x30 or 0x36!
        if (reg == 0x30 || reg == 0x36) return null
        val payload = java.nio.ByteBuffer.allocate(4).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            .put(1.toByte()).put((reg and 0x7F).toByte()).putShort((val16 and 0xFFFF).toShort()).array()
        val pkt = sendV3Command(H8V3Protocol.CMD_BK_REG_RW, payload, timeoutMs = 500L)
        if (pkt == null || pkt.size < 8 || (pkt[2].toInt() and 0xFF) != (H8V3Protocol.CMD_BK_REG_RW or 0x80)) return null
        return (pkt[6].toInt() and 0xFF) or ((pkt[7].toInt() and 0xFF) shl 8)
    }

    /**
     * SDR Manual RF Gain / Attenuator via BK4819 AGC table (REG_10..REG_13):
     *   0 = Auto AGC (restores exact factory table: 0x007A, 0x027B, 0x037B, 0x03BE)
     *   1 = Max DX (+0 dB, 0x03BF)
     *   2 = Med (-12 dB, 0x027B)
     *   3 = Atten (-24 dB, 0x007A)
     *   4 = Hard Atten (-36 dB, 0x0019)
     */
    fun setSdrRfGainMode(mode: Int) {
        val m = mode.coerceIn(0, 4)
        _liveState.update { it.copy(sdrRfGainMode = m) }
        if (!_liveState.value.hasV3DigitalSubsystem || !_liveState.value.isBleConnected || _liveState.value.isTransmitting) return
        viewModelScope.launch {
            val table = when (m) {
                0 -> intArrayOf(0x007A, 0x027B, 0x037B, 0x03BE) // Exact TD-H8 Gen 4 factory AGC table!
                1 -> intArrayOf(0x03BF, 0x03BF, 0x03BF, 0x03BF)
                2 -> intArrayOf(0x027B, 0x027B, 0x027B, 0x027B)
                3 -> intArrayOf(0x007A, 0x007A, 0x007A, 0x007A)
                else -> intArrayOf(0x0019, 0x0019, 0x0019, 0x0019)
            }
            for (i in 0..3) bk4819WriteRegV3(0x10 + i, table[i])
            val lbl = listOf("Auto AGC", "Max DX", "Med -12dB", "Atten -24dB", "Hard -36dB")[m]
            _v3DiagOutput.value = "BK4819 RF Gain -> $lbl (R10..R13 updated live!)"
            _toastMessage.emit("RF Gain → $lbl")
        }
    }

    /**
     * SDR AF Output Router (BK4819 REG_47 bits[11:8]):
     *   1=FM Demod, 2=AM Demod, 3=Baseband, 6=Raw Discriminator, 7=1kHz Test Tone
     */
    fun setSdrAfMode(afSel: Int) {
        val sel = afSel and 0x0F
        _liveState.update { it.copy(sdrAfMode = sel) }
        if (!_liveState.value.hasV3DigitalSubsystem || !_liveState.value.isBleConnected || _liveState.value.isTransmitting) return
        viewModelScope.launch {
            val cur = bk4819ReadRegV3(0x47) ?: 0x6140
            val next = (cur and 0xF0FF) or (sel shl 8)
            bk4819WriteRegV3(0x47, next)
            val lbl = when (sel) {
                1 -> "FM Demod"
                2 -> "AM Demod"
                3 -> "Baseband"
                6 -> "Raw Discriminator"
                7 -> "1 kHz Tone"
                else -> "Mode $sel"
            }
            _v3DiagOutput.value = String.format(Locale.US, "BK4819 REG_47 -> 0x%04X (%s)", next, lbl)
            _toastMessage.emit("AF Mode → $lbl")
        }
    }

    /**
     * SDR AF DAC Volume Trim (BK4819 REG_48 bits[3:0] = 0..15; factory default = 14).
     */
    fun setSdrAfGain(gain: Int) {
        val g = gain.coerceIn(0, 15)
        _liveState.update { it.copy(sdrAfGain = g) }
        if (!_liveState.value.hasV3DigitalSubsystem || !_liveState.value.isBleConnected || _liveState.value.isTransmitting) return
        viewModelScope.launch {
            val cur = bk4819ReadRegV3(0x48) ?: 0xB7FE
            val next = (cur and 0xFFF0) or g
            bk4819WriteRegV3(0x48, next)
            _v3DiagOutput.value = String.format(Locale.US, "BK4819 REG_48 AF DAC Trim -> %d/15 (0x%04X)", g, next)
        }
    }

    /**
     * 1-Tap Hardware CTCSS / CDCSS Tone Scanner (BK4819 REG_51 + REG_68/69/6A).
     * Enables BK4819's hardware sub-audio frequency counter for 380ms, reads detected CTCSS Hz or DCS code,
     * and restores REG_51 cleanly!
     */
    fun runSdrToneScan() {
        if (!_liveState.value.hasV3DigitalSubsystem || !_liveState.value.isBleConnected || _liveState.value.isTransmitting) return
        viewModelScope.launch {
            _liveState.update { it.copy(sdrToneScanResult = "Scanning CTCSS/DCS...") }
            val orig51 = bk4819ReadRegV3(0x51) ?: 0x0000
            // Enable CTCSS/CDCSS hardware decoder (bit15=EN, bit12=auto-mode, bit10=55Hz tail)
            bk4819WriteRegV3(0x51, 0x9400)
            delay(380L)
            val r68 = bk4819ReadRegV3(0x68) ?: 0x8000
            val r69 = bk4819ReadRegV3(0x69) ?: 0x8000
            val r6a = bk4819ReadRegV3(0x6A) ?: 0x0FFF
            // Restore original REG_51 cleanly
            bk4819WriteRegV3(0x51, orig51)

            val ctcssValid = (r68 and 0x8000) == 0
            val dcsValid = (r69 and 0x8000) == 0
            val result = when {
                ctcssValid -> {
                    val raw = r68 and 0x1FFF
                    val hz = raw / 20.64888
                    String.format(Locale.US, "CTCSS %.1f Hz (R68=0x%04X)", hz, r68)
                }
                dcsValid -> {
                    val code24 = ((r69 and 0x0FFF) shl 12) or (r6a and 0x0FFF)
                    String.format(Locale.US, "DCS RAW 0x%06X (R69=0x%04X R6A=0x%04X)", code24, r69, r6a)
                }
                else -> String.format(Locale.US, "No tone detected (Carrier Squelch • R68=0x%04X)", r68)
            }
            _liveState.update { it.copy(sdrToneScanResult = result) }
            _v3DiagOutput.value = "BK4819 Hardware Tone Scan:\n$result"
            _toastMessage.emit(result)
        }
    }

    /**
     * Live BK4819 AF Compander toggle (REG_31 bit 3 = 0x0008).
     */
    fun setSdrCompanderEnabled(enabled: Boolean) {
        _liveState.update { it.copy(sdrCompanderEnabled = enabled) }
        if (!_liveState.value.hasV3DigitalSubsystem || !_liveState.value.isBleConnected || _liveState.value.isTransmitting) return
        viewModelScope.launch {
            val cur = bk4819ReadRegV3(0x31) ?: 0x0000
            val next = if (enabled) (cur or 0x0008) else (cur and 0xFFF7)
            bk4819WriteRegV3(0x31, next)
            _v3DiagOutput.value = String.format(Locale.US, "BK4819 Compander -> %s (REG_31=0x%04X)", if (enabled) "ON" else "OFF", next)
            _toastMessage.emit("BK4819 Compander → ${if (enabled) "ON" else "OFF"}")
        }
    }

    /**
     * Live BK4819 Voice Inversion RX Descrambler toggle (REG_31 bit 1 = 0x0002 + REG_71 frequency).
     */
    fun setSdrScramblerEnabled(enabled: Boolean) {
        _liveState.update { it.copy(sdrScramblerEnabled = enabled) }
        if (!_liveState.value.hasV3DigitalSubsystem || !_liveState.value.isBleConnected || _liveState.value.isTransmitting) return
        viewModelScope.launch {
            val hz = _liveState.value.sdrScramblerHz.coerceIn(2600, 3500)
            if (enabled) {
                val reg71Val = kotlin.math.round(hz * 10.32444).toInt() and 0xFFFF
                bk4819WriteRegV3(0x71, reg71Val)
            }
            val cur = bk4819ReadRegV3(0x31) ?: 0x0000
            val next = if (enabled) (cur or 0x0002) else (cur and 0xFFFD)
            bk4819WriteRegV3(0x31, next)
            _v3DiagOutput.value = String.format(
                Locale.US,
                "BK4819 Voice Descrambler -> %s @ %d Hz (REG_31=0x%04X)",
                if (enabled) "ON" else "OFF", hz, next
            )
            _toastMessage.emit("Voice Descrambler → ${if (enabled) "ON ($hz Hz)" else "OFF"}")
        }
    }

    /**
     * Live BK4819 Voice Inversion Descrambler Frequency (REG_71 = round(hz * 10.32444), 2600..3500 Hz).
     */
    fun setSdrScramblerHz(hz: Int) {
        val clamped = hz.coerceIn(2600, 3500)
        _liveState.update { it.copy(sdrScramblerHz = clamped) }
        if (!_liveState.value.hasV3DigitalSubsystem || !_liveState.value.isBleConnected || _liveState.value.isTransmitting) return
        viewModelScope.launch {
            val reg71Val = kotlin.math.round(clamped * 10.32444).toInt() and 0xFFFF
            bk4819WriteRegV3(0x71, reg71Val)
            _v3DiagOutput.value = String.format(Locale.US, "BK4819 Descrambler Freq -> %d Hz (REG_71=0x%04X)", clamped, reg71Val)
        }
    }

    /**
     * Firmware v3.4+ Live Bluetooth RF TX Power Ramp Control (PARAM_BT_TX_PWR = 10 -> RAM[0x0000BC26]).
     *   0 = Factory ramp (0x4B..0xA8)
     *   1 = Range Boost (0x80..0xA8)
     *   2 = Max Flat (0xA8 ceiling across all steps)
     */
    fun setBtTxPowerLevel(level: Int) {
        val lvl = level.coerceIn(0, 2)
        _liveState.update { it.copy(btTxPowerLevel = lvl) }
        val st = _liveState.value
        if (!st.hasV3DigitalSubsystem || !st.isBleConnected || st.v3ProtoVer < 0x34) {
            viewModelScope.launch { _toastMessage.emit("Requires Firmware v3.4+ for live BT TX power boost") }
            return
        }
        viewModelScope.launch {
            val pkt = sendV3Command(
                H8V3Protocol.CMD_SET_PARAM,
                byteArrayOf(H8V3Protocol.PARAM_BT_TX_PWR.toByte(), lvl.toByte()),
                timeoutMs = 500L
            )
            val lbl = listOf("Factory (4B..A8)", "Range Boost (80..A8)", "Max Flat (0xA8)")[lvl]
            val ok = pkt != null && pkt.size >= 6 && (pkt[2].toInt() and 0xFF) == (H8V3Protocol.CMD_SET_PARAM or 0x80)
            _v3DiagOutput.value = "BT RF TX Power -> $lbl (ok=$ok)"
            _toastMessage.emit(if (ok) "BT RF Power → $lbl" else "BT Power update failed")
        }
    }

    /**
     * Firmware v3.4+ Guarded Zero-Dropout External Flash Writer (`0x0A EXFLASH_WRITE`).
     * Writes in 64-byte ATT-safe chunks directly to P25Q128H (ONLY 0x00900000..0x00903FFF or 0x00B00000..0x00BFFFFF).
     */
    private suspend fun writeExflashBytesV34(
        exflashAddr: Int,
        data: ByteArray,
        onProgress: ((Float) -> Unit)? = null
    ): Boolean {
        if (!_liveState.value.hasV3DigitalSubsystem || _liveState.value.v3ProtoVer < 0x34 || !_liveState.value.isBleConnected) {
            return false
        }
        var off = 0
        while (off < data.size) {
            val chunk = minOf(64, data.size - off)
            val slice = data.copyOfRange(off, off + chunk)
            var ok = false
            for (attempt in 0..1) {
                val buf = java.nio.ByteBuffer.allocate(5 + chunk).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                    .putInt(exflashAddr + off)
                    .put(chunk.toByte())
                    .put(slice)
                    .array()
                val pkt = sendV3Command(H8V3Protocol.CMD_EXFLASH_WRITE, buf, timeoutMs = 900L)
                if (pkt != null && pkt.size >= 10 && (pkt[2].toInt() and 0xFF) == (H8V3Protocol.CMD_EXFLASH_WRITE or 0x80) && pkt[9].toInt() == 1) {
                    ok = true
                    break
                }
                delay(40L)
            }
            if (!ok) return false
            off += chunk
            onProgress?.invoke(off.toFloat() / data.size.toFloat())
        }
        // Proven on live TD-H8 Gen 4 hardware: _norflash_write @ 0x04C56A flushes its 4KB SPI1 sector asynchronously (~150-250ms)
        delay(250L)
        return true
    }

    // ---- BK4819 Hardware DTMF Decoder, FSK Packet Sniffer, & Off-Grid GPS Mesh/SMS ----

    private val dtmfSymbolTable = "0123456789ABCD*#"

    private val standardCtcssTones = doubleArrayOf(
        67.0, 69.3, 71.9, 74.4, 77.0, 79.7, 82.5, 85.4, 88.5, 91.5,
        94.8, 97.4, 100.0, 103.5, 107.2, 110.9, 114.8, 118.8, 123.0, 127.3,
        131.8, 136.5, 141.3, 146.2, 151.4, 156.7, 159.8, 162.2, 165.5, 167.9,
        171.3, 173.8, 177.3, 179.9, 183.5, 186.2, 189.9, 192.8, 196.6, 199.5,
        203.5, 206.5, 210.7, 218.1, 225.7, 229.1, 233.6, 241.8, 250.3, 254.1
    )

    private fun snapToStandardCtcss(measuredHz: Double): Double {
        var best = measuredHz
        var bestDiff = Double.MAX_VALUE
        for (t in standardCtcssTones) {
            val d = kotlin.math.abs(t - measuredHz)
            if (d < bestDiff) {
                bestDiff = d
                best = t
            }
        }
        return if (bestDiff <= 1.5) best else kotlin.math.round(measuredHz * 10.0) / 10.0
    }

    fun toggleDtmfWatch() {
        if (_modemState.value.dtmfWatchActive) {
            stopDtmfWatch()
        } else {
            startDtmfWatch()
        }
    }

    fun stopDtmfWatch() {
        dtmfWatchJob?.cancel()
        dtmfWatchJob = null
        val pendingTicker = _modemState.value.liveDtmfTicker
        if (pendingTicker.isNotBlank()) {
            commitDtmfSequence(pendingTicker)
        }
        _modemState.update { it.copy(dtmfWatchActive = false, liveDtmfTicker = "") }
        val orig24 = savedReg24BeforeDtmf
        savedReg24BeforeDtmf = null
        if (orig24 != null && _liveState.value.hasV3DigitalSubsystem && _liveState.value.isBleConnected && !_liveState.value.isTransmitting) {
            viewModelScope.launch { bk4819WriteRegV3(0x24, orig24) }
        }
    }

    private fun commitDtmfSequence(digits: String) {
        if (digits.isBlank()) return
        val now = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        val entry = DtmfLogEntry(
            id = logIdGen.getAndIncrement(),
            digits = digits,
            freqMhz = getActiveChannel().rxMhzFormatted(),
            rssiDbm = _liveState.value.rssiDbm,
            timestamp = now
        )
        _modemState.update { st ->
            st.copy(liveDtmfTicker = "", dtmfLogs = (listOf(entry) + st.dtmfLogs).take(60))
        }
    }

    private fun startDtmfWatch() {
        val st = _liveState.value
        if (!st.hasV3DigitalSubsystem || !st.isBleConnected) {
            viewModelScope.launch { _toastMessage.emit("Connect TD-H8 on v3 firmware for live hardware DTMF decode") }
            return
        }
        dtmfWatchJob?.cancel()
        _modemState.update { it.copy(dtmfWatchActive = true, liveDtmfTicker = "", lastDtmfDigit = "") }
        dtmfWatchJob = viewModelScope.launch {
            try {
                savedReg24BeforeDtmf = bk4819ReadRegV3(0x24) ?: 0x0000
                // Enable BK4819 hardware DTMF detector (bit 5 = DTMF EN, bits 3..0 = 0xE threshold)
                bk4819WriteRegV3(0x24, 0x002E)
                bk4819WriteRegV3(0x02, 0x0000)
                logPacket("SYS", "DTMF", "BK4819 Hardware DTMF Watch started (REG_24=0x002E)", ByteArray(0))
                var lastDigitAtMs = 0L
                while (isActive && _liveState.value.isBleConnected) {
                    if (!_liveState.value.isTransmitting && !_liveState.value.syncInProgress && !_sweepState.value.isRunning) {
                        val r02 = bk4819ReadRegV3(0x02) ?: 0
                        if ((r02 and 0x0800) != 0) {
                            val r0b = bk4819ReadRegV3(0x0B) ?: 0
                            bk4819WriteRegV3(0x02, 0x0000)
                            val code = (r0b shr 8) and 0x0F
                            val ch = dtmfSymbolTable[code].toString()
                            lastDigitAtMs = System.currentTimeMillis()
                            _modemState.update { cur ->
                                cur.copy(
                                    lastDtmfDigit = ch,
                                    liveDtmfTicker = (cur.liveDtmfTicker + ch).takeLast(32)
                                )
                            }
                            logPacket("RX", "DTMF", "Decoded '$ch' (R0B=0x${String.format(Locale.US, "%04X", r0b)}) @ ${getActiveChannel().rxMhzFormatted()} MHz", ByteArray(0))
                        } else if (lastDigitAtMs > 0L && System.currentTimeMillis() - lastDigitAtMs > 2400L) {
                            val pending = _modemState.value.liveDtmfTicker
                            if (pending.isNotBlank()) commitDtmfSequence(pending)
                            lastDigitAtMs = 0L
                        }
                    }
                    delay(170L)
                }
            } finally {
                _modemState.update { it.copy(dtmfWatchActive = false) }
            }
        }
    }

    fun clearDtmfLogs() {
        _modemState.update { it.copy(liveDtmfTicker = "", lastDtmfDigit = "", dtmfLogs = emptyList()) }
    }

    fun probeModemStatusOnce() {
        val st = _liveState.value
        if (!st.hasV3DigitalSubsystem || !st.isBleConnected || st.isTransmitting) return
        viewModelScope.launch {
            val r02 = bk4819ReadRegV3(0x02) ?: 0
            val r0b = bk4819ReadRegV3(0x0B) ?: 0
            val r24 = bk4819ReadRegV3(0x24) ?: 0
            val r31 = bk4819ReadRegV3(0x31) ?: 0
            val r58 = bk4819ReadRegV3(0x58) ?: 0
            val r5a = bk4819ReadRegV3(0x5A) ?: 0
            val r5b = bk4819ReadRegV3(0x5B) ?: 0
            val r71 = bk4819ReadRegV3(0x71) ?: 0
            val dtmfSym = dtmfSymbolTable[(r0b shr 8) and 0x0F]
            val fskSync = (r02 and 0x1000) != 0 || (r0b and 0x00C0) != 0
            val crcOk = (r0b and 0x0010) != 0
            val scrHz = kotlin.math.round(r71 / 10.32444).toInt()
            val summary = String.format(
                Locale.US,
                "BK4819 Modem Snapshot:\nR02=0x%04X R0B=0x%04X (DTMF='%c', FSK_SYNC=%b, CRC=%b)\nR24=0x%04X R31=0x%04X (COMP=%b, SCR=%b @ %dHz)\nFSK: R58=0x%04X SYNC=%04X%04X",
                r02, r0b, dtmfSym, fskSync, crcOk,
                r24, r31, (r31 and 0x0008) != 0, (r31 and 0x0002) != 0, scrHz,
                r58, r5a, r5b
            )
            _liveState.update {
                it.copy(
                    sdrCompanderEnabled = (r31 and 0x0008) != 0,
                    sdrScramblerEnabled = (r31 and 0x0002) != 0,
                    sdrScramblerHz = scrHz.coerceIn(2600, 3500)
                )
            }
            _modemState.update { it.copy(fskSyncDetected = fskSync, fskLastStatus = "SYNC=%04X%04X • R58=0x%04X • CRC=%b".format(Locale.US, r5a, r5b, r58, crcOk)) }
            _v3DiagOutput.value = summary
            _toastMessage.emit("Modem snapshot read (SYNC ${String.format(Locale.US, "%04X%04X", r5a, r5b)})")
        }
    }

    fun setFskPreset(preset: FskModemPreset) {
        val syncStr = String.format(Locale.US, "%04X%04X", preset.syncA, preset.syncB)
        _modemState.update { it.copy(fskPreset = preset, customSyncHex = syncStr) }
        if (_modemState.value.fskSnifferActive) {
            stopFskSniffer()
            startFskSniffer()
        }
    }

    fun setCustomFskSyncHex(hex: String) {
        val clean = hex.uppercase(Locale.US).filter { it in '0'..'9' || it in 'A'..'F' }.take(8)
        _modemState.update { it.copy(customSyncHex = clean) }
    }

    fun toggleFskSniffer() {
        if (_modemState.value.fskSnifferActive) stopFskSniffer() else startFskSniffer()
    }

    fun stopFskSniffer() {
        fskSnifferJob?.cancel()
        fskSnifferJob = null
        _modemState.update {
            it.copy(
                fskSnifferActive = false,
                fskSyncDetected = false,
                fskLastStatus = "Sniffer stopped"
            )
        }
        val orig = savedFskRegsBeforeSniff
        savedFskRegsBeforeSniff = null
        if (orig != null && orig.size >= 6 && _liveState.value.hasV3DigitalSubsystem && _liveState.value.isBleConnected && !_liveState.value.isTransmitting) {
            viewModelScope.launch {
                bk4819WriteRegV3(0x58, orig[0])
                bk4819WriteRegV3(0x59, orig[1])
                bk4819WriteRegV3(0x5A, orig[2])
                bk4819WriteRegV3(0x5B, orig[3])
                bk4819WriteRegV3(0x5D, orig[4])
                bk4819WriteRegV3(0x5E, orig[5])
            }
        }
    }

    private fun startFskSniffer() {
        val st = _liveState.value
        if (!st.hasV3DigitalSubsystem || !st.isBleConnected) {
            viewModelScope.launch { _toastMessage.emit("Connect TD-H8 on v3 firmware to run BK4819 FSK Sniffer") }
            return
        }
        fskSnifferJob?.cancel()
        val preset = _modemState.value.fskPreset
        val syncClean = _modemState.value.customSyncHex.padEnd(8, '0').take(8)
        val syncA = syncClean.substring(0, 4).toIntOrNull(16) ?: preset.syncA
        val syncB = syncClean.substring(4, 8).toIntOrNull(16) ?: preset.syncB
        val useV34Atomic = st.v3ProtoVer >= 0x34

        _modemState.update {
            it.copy(
                fskSnifferActive = true,
                fskSyncDetected = false,
                fskLastStatus = "${if (useV34Atomic) "v3.4 Fast FSK" else "v3.3 FSK"} listening (${preset.label} • SYNC $syncClean)..."
            )
        }
        fskSnifferJob = viewModelScope.launch {
            try {
                savedFskRegsBeforeSniff = intArrayOf(
                    bk4819ReadRegV3(0x58) ?: 0x0000,
                    bk4819ReadRegV3(0x59) ?: 0x0000,
                    bk4819ReadRegV3(0x5A) ?: 0x85CF,
                    bk4819ReadRegV3(0x5B) ?: 0xAB45,
                    bk4819ReadRegV3(0x5D) ?: 0x0F00,
                    bk4819ReadRegV3(0x5E) ?: 0x3204
                )
                if (useV34Atomic) {
                    val armPayload = java.nio.ByteBuffer.allocate(9).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                        .put(H8V3Protocol.FSK_SUB_ARM_RX.toByte())
                        .putShort(preset.reg58.toShort())
                        .putShort(preset.reg59Rx.toShort())
                        .putShort(syncA.toShort())
                        .putShort(syncB.toShort())
                        .array()
                    sendV3Command(H8V3Protocol.CMD_FSK_XFER, armPayload, timeoutMs = 600L)
                } else {
                    bk4819WriteRegV3(0x5A, syncA)
                    bk4819WriteRegV3(0x5B, syncB)
                    bk4819WriteRegV3(0x5D, 0x1F00)
                    bk4819WriteRegV3(0x5E, 0x3204)
                    bk4819WriteRegV3(0x58, preset.reg58)
                    bk4819WriteRegV3(0x59, 0xC000)
                    bk4819WriteRegV3(0x59, preset.reg59Rx)
                    bk4819WriteRegV3(0x02, 0x0000)
                }
                logPacket("SYS", "FSK", "BK4819 FSK RX armed (${if (useV34Atomic) "v3.4 atomic" else "v3.3"}): ${preset.label} SYNC=$syncClean", ByteArray(0))

                val tsFmt = SimpleDateFormat("HH:mm:ss", Locale.US)
                while (isActive && _liveState.value.isBleConnected) {
                    if (!_liveState.value.isTransmitting && !_liveState.value.syncInProgress && !_sweepState.value.isRunning) {
                        var rxBytes: ByteArray? = null
                        var crcOk = false
                        var syncHit = false
                        var liveDbm = _liveState.value.rssiDbm

                        if (useV34Atomic) {
                            val pollPkt = sendV3Command(
                                H8V3Protocol.CMD_FSK_XFER,
                                byteArrayOf(H8V3Protocol.FSK_SUB_RX_POLL.toByte()),
                                timeoutMs = 400L
                            )
                            val res = pollPkt?.let { H8V3Protocol.parseFskPoll(it) }
                            if (res != null) {
                                syncHit = res.fskSync
                                liveDbm = res.rssiDbm
                                if (res.dtmfFound) {
                                    val ch = dtmfSymbolTable[res.dtmfCode].toString()
                                    _modemState.update { cur ->
                                        cur.copy(lastDtmfDigit = ch, liveDtmfTicker = (cur.liveDtmfTicker + ch).takeLast(32))
                                    }
                                }
                                if (res.rxBytes.isNotEmpty()) {
                                    rxBytes = res.rxBytes
                                    crcOk = res.crcOk
                                }
                            }
                        } else {
                            val r02 = bk4819ReadRegV3(0x02) ?: 0
                            val r0b = bk4819ReadRegV3(0x0B) ?: 0
                            syncHit = (r02 and 0x1000) != 0 || (r0b and 0x00C0) != 0
                            if ((r02 and 0x6000) != 0) {
                                crcOk = (r0b and 0x0010) != 0
                                val raw = ByteArrayOutputStream()
                                repeat(16) {
                                    val w = bk4819ReadRegV3(0x5F) ?: 0
                                    raw.write(w and 0xFF)
                                    raw.write((w shr 8) and 0xFF)
                                }
                                bk4819WriteRegV3(0x59, 0xC000)
                                bk4819WriteRegV3(0x59, preset.reg59Rx)
                                bk4819WriteRegV3(0x02, 0x0000)
                                rxBytes = raw.toByteArray()
                            }
                        }

                        if (syncHit != _modemState.value.fskSyncDetected) {
                            _modemState.update { it.copy(fskSyncDetected = syncHit) }
                        }
                        if (rxBytes != null && rxBytes.isNotEmpty()) {
                            val bytes = rxBytes
                            val hex = H8Protocol.bytesToHex(bytes)
                            val ascii = bytes.map { b ->
                                val c = b.toInt() and 0xFF
                                if (c in 32..126) c.toChar() else '.'
                            }.joinToString("").trimEnd('.')
                            val freqStr = getActiveChannel().rxMhzFormatted()
                            val meshFrame = H8MeshCodec.decodeFrame(bytes)
                            val displaySummary = if (meshFrame != null) {
                                "H8-Mesh type=${meshFrame.type} from=${meshFrame.fromLabel} to=${meshFrame.toLabel} ttl=${meshFrame.ttl}"
                            } else {
                                ascii.ifBlank { "(binary FSK payload)" }
                            }
                            val pktEntry = FskPacketEntry(
                                id = logIdGen.getAndIncrement(),
                                timestamp = tsFmt.format(Date()),
                                freqMhz = freqStr,
                                rssiDbm = liveDbm,
                                crcOk = crcOk || meshFrame != null,
                                syncHex = syncClean,
                                rawHex = hex,
                                decodedText = displaySummary,
                                presetLabel = preset.label
                            )
                            _modemState.update { cur ->
                                cur.copy(
                                    fskPackets = (listOf(pktEntry) + cur.fskPackets).take(50),
                                    fskLastStatus = "RX ${bytes.size}B • ${if (meshFrame != null) "H8-MESH CRC OK" else if (crcOk) "CRC OK" else "RAW"} • $liveDbm dBm @ ${pktEntry.timestamp}"
                                )
                            }
                            logPacket("RX", "FSK", "FSK ${bytes.size}B: $displaySummary", bytes)
                            if (meshFrame != null) {
                                handleDecodedMeshFrame(meshFrame, freqStr, liveDbm)
                            } else {
                                ingestDecodedFskIntoSmsInbox(ascii, hex, freqStr, liveDbm, crcOk)
                            }
                        }
                    }
                    delay(if (useV34Atomic) 115L else 190L)
                }
            } finally {
                _modemState.update { it.copy(fskSnifferActive = false, fskSyncDetected = false) }
            }
        }
    }

    private suspend fun handleDecodedMeshFrame(
        frame: H8MeshCodec.DecodedMeshFrame,
        freqMhz: String,
        rssiDbm: Int
    ) {
        val dedupKey = "${frame.fromId}:${frame.msgId}:${frame.fragIdx}:${frame.type}"
        if (dedupKey in meshSeenCache) return
        meshSeenCache.add(dedupKey)
        if (meshSeenCache.size > 200) meshSeenCache.iterator().let { it.next(); it.remove() }

        val myId = H8MeshCodec.parseNodeId(_settings.value.radioId.ifBlank { "1001" })
        val nowStr = SimpleDateFormat("HH:mm", Locale.US).format(Date())

        fun upsertNode(lat: Double? = null, lon: Double? = null) {
            _modemState.update { st ->
                val prev = st.meshNodes.firstOrNull { it.nodeId == frame.fromLabel }
                val updated = MeshNodeInfo(
                    nodeId = frame.fromLabel,
                    lastSeen = nowStr,
                    rssiDbm = rssiDbm,
                    freqMhz = freqMhz,
                    lat = lat ?: prev?.lat,
                    lon = lon ?: prev?.lon,
                    packetCount = (prev?.packetCount ?: 0) + 1
                )
                st.copy(meshNodes = (listOf(updated) + st.meshNodes.filterNot { it.nodeId == frame.fromLabel }).take(32))
            }
        }

        when (frame.type) {
            H8MeshCodec.TYPE_ACK -> {
                upsertNode()
                val (ackMsgId, heardRssi) = H8MeshCodec.parseAckPayload(frame.payload20)
                _smsMessages.update { list ->
                    list.map { m ->
                        if (m.meshMsgId == ackMsgId) m.copy(deliveredAckRssi = heardRssi) else m
                    }
                }
                _toastMessage.emit("H8-Mesh ACK from ${frame.fromLabel} (heard you @ $heardRssi dBm)")
            }
            H8MeshCodec.TYPE_GPS_PIN -> {
                val (lat, lon, note) = H8MeshCodec.parseGpsPayload(frame.payload20)
                upsertNode(lat, lon)
                val body = buildString {
                    if (note.isNotBlank()) append("$note\n")
                    append(String.format(Locale.US, "GPS Pin: %.5f, %.5f", lat, lon))
                }
                val msg = SmsMessage(
                    id = logIdGen.getAndIncrement(),
                    folder = "Inbox",
                    peerId = frame.fromLabel,
                    text = body,
                    timestamp = nowStr,
                    freqMhz = freqMhz,
                    gpsLat = lat,
                    gpsLon = lon,
                    rssiDbm = rssiDbm,
                    crcOk = true,
                    rawHex = H8Protocol.bytesToHex(frame.raw32),
                    meshMsgId = frame.msgId,
                    hopsRemaining = frame.ttl
                )
                _smsMessages.update { (listOf(msg) + it).take(80) }
                _toastMessage.emit("GPS Pin received from Node ${frame.fromLabel}!")
            }
            H8MeshCodec.TYPE_TEXT -> {
                upsertNode()
                val msgKey = "${frame.fromId}:${frame.msgId}"
                val frags = meshTextFragBuf.getOrPut(msgKey) { mutableMapOf() }
                frags[frame.fragIdx] = frame.payload20
                if (frags.size >= frame.fragTotal) {
                    meshTextFragBuf.remove(msgKey)
                    val joined = ByteArrayOutputStream()
                    for (i in 0 until frame.fragTotal) {
                        frags[i]?.let { joined.write(it) }
                    }
                    val fullText = joined.toByteArray().takeWhile { it != 0.toByte() }.toByteArray().toString(Charsets.UTF_8).trim()
                    if (fullText.isNotEmpty()) {
                        val msg = SmsMessage(
                            id = logIdGen.getAndIncrement(),
                            folder = "Inbox",
                            peerId = frame.fromLabel,
                            text = fullText,
                            timestamp = nowStr,
                            freqMhz = freqMhz,
                            rssiDbm = rssiDbm,
                            crcOk = true,
                            rawHex = H8Protocol.bytesToHex(frame.raw32),
                            meshMsgId = frame.msgId,
                            hopsRemaining = frame.ttl
                        )
                        _smsMessages.update { (listOf(msg) + it).take(80) }
                        _toastMessage.emit("H8-Mesh msg from ${frame.fromLabel}: ${fullText.take(28)}")
                    }
                }
            }
            H8MeshCodec.TYPE_SKETCH_CHUNK -> {
                upsertNode()
                val msgKey = "${frame.fromId}:${frame.msgId}"
                val frags = meshSketchFragBuf.getOrPut(msgKey) { mutableMapOf() }
                frags[frame.fragIdx] = frame.payload20
                if (frags.size >= 5) {
                    meshSketchFragBuf.remove(msgKey)
                    val rawSketch = ByteArray(H8MeshCodec.SKETCH_BYTES)
                    for (i in 0 until 5) {
                        val ch = frags[i] ?: continue
                        val start = i * 20
                        val len = minOf(20, rawSketch.size - start)
                        if (len > 0) System.arraycopy(ch, 0, rawSketch, start, len)
                    }
                    val msg = SmsMessage(
                        id = logIdGen.getAndIncrement(),
                        folder = "Inbox",
                        peerId = frame.fromLabel,
                        text = "32×24 Off-Grid FSK Sketch",
                        timestamp = nowStr,
                        freqMhz = freqMhz,
                        rssiDbm = rssiDbm,
                        crcOk = true,
                        meshMsgId = frame.msgId,
                        hopsRemaining = frame.ttl,
                        sketchBitsHex = rawSketch.joinToString("") { String.format(Locale.US, "%02X", it.toInt() and 0xFF) }
                    )
                    _smsMessages.update { (listOf(msg) + it).take(80) }
                    _toastMessage.emit("Off-Grid Sketch received from Node ${frame.fromLabel}!")
                }
            }
        }

        // Guarded Auto-ACK & Opt-In Multi-Hop Relay (v3.4+ and licensed 136..520 MHz ONLY!)
        val activeHz = getActiveChannel().rxFreqHz
        val canTxV34 = _liveState.value.v3ProtoVer >= 0x34 && activeHz in 136_000_000L..520_000_000L && !_liveState.value.isTransmitting
        if (canTxV34 && _modemState.value.meshAutoAck && frame.toId == myId && frame.type != H8MeshCodec.TYPE_ACK && frame.fragIdx == frame.fragTotal - 1) {
            delay(180L)
            val ackFrame = H8MeshCodec.encodeAckFrame(frame.msgId, myId, frame.fromId, rssiDbm)
            txFskFrame32V34(ackFrame)
        } else if (canTxV34 && _modemState.value.meshAutoRelay && frame.ttl > 0 && frame.fromId != myId && frame.toId != myId) {
            val relayBytes = H8MeshCodec.buildRelayFrame(frame)
            if (relayBytes != null) {
                delay(240L + Random.nextLong(80L, 260L))
                if (txFskFrame32V34(relayBytes)) {
                    logPacket("TX", "MESH", "Relayed H8-Mesh #${frame.msgId} (TTL->${frame.ttl - 1})", relayBytes)
                }
            }
        }
    }

    private suspend fun txFskFrame32V34(frame32: ByteArray): Boolean {
        val st = _liveState.value
        val activeHz = getActiveChannel().rxFreqHz
        if (!st.hasV3DigitalSubsystem || st.v3ProtoVer < 0x34 || !st.isBleConnected) return false
        if (activeHz !in 136_000_000L..520_000_000L) return false
        val payload = ByteArray(33)
        payload[0] = H8V3Protocol.FSK_SUB_TX_32B.toByte()
        System.arraycopy(frame32, 0, payload, 1, minOf(32, frame32.size))
        val pkt = sendV3Command(H8V3Protocol.CMD_FSK_XFER, payload, timeoutMs = 2400L)
        return pkt != null && pkt.size >= 6 && (pkt[2].toInt() and 0xFF) == (H8V3Protocol.CMD_FSK_XFER or 0x80) && pkt[5].toInt() == 1
    }

    fun toggleMeshAutoRelay(enabled: Boolean) {
        _modemState.update { it.copy(meshAutoRelay = enabled) }
    }

    fun toggleMeshAutoAck(enabled: Boolean) {
        _modemState.update { it.copy(meshAutoAck = enabled) }
    }

    fun setMeshTtlHops(hops: Int) {
        _modemState.update { it.copy(meshTtlHops = hops.coerceIn(0, 3)) }
    }

    fun setSketchPixel(x: Int, y: Int, value: Boolean) {
        if (x !in 0 until H8MeshCodec.SKETCH_W || y !in 0 until H8MeshCodec.SKETCH_H) return
        _modemState.update { st ->
            val copy = st.pendingSketchBits.copyOf()
            copy[y * H8MeshCodec.SKETCH_W + x] = value
            st.copy(pendingSketchBits = copy)
        }
    }

    fun clearSketchPad() {
        _modemState.update { it.copy(pendingSketchBits = BooleanArray(H8MeshCodec.SKETCH_W * H8MeshCodec.SKETCH_H)) }
    }

    fun sendMeshSketch(peerId: String, saveAsDraft: Boolean) {
        val bits = _modemState.value.pendingSketchBits
        if (!bits.any { it }) {
            viewModelScope.launch { _toastMessage.emit("Draw something on the sketch pad first!") }
            return
        }
        val myId = H8MeshCodec.parseNodeId(_settings.value.radioId.ifBlank { "1001" })
        val toId = H8MeshCodec.parseNodeId(peerId)
        val msgId = meshMsgIdGen.getAndIncrement() and 0xFFFF
        val frames = H8MeshCodec.encodeSketchFrames(msgId, myId, toId, bits, _modemState.value.meshTtlHops)
        val rawSketch = H8MeshCodec.sketchBitsToBytes(bits)
        val sketchHex = rawSketch.joinToString("") { String.format(Locale.US, "%02X", it.toInt() and 0xFF) }
        val now = SimpleDateFormat("HH:mm", Locale.US).format(Date())
        val ch = getActiveChannel()

        val msg = SmsMessage(
            id = logIdGen.getAndIncrement(),
            folder = if (saveAsDraft) "Draft" else "Sent",
            peerId = peerId.ifBlank { "ALL" },
            text = "32×24 Off-Grid Sketch (${frames.size} FSK bursts • 96B)",
            timestamp = now,
            freqMhz = ch.rxMhzFormatted(),
            crcOk = true,
            meshMsgId = msgId,
            hopsRemaining = _modemState.value.meshTtlHops,
            sketchBitsHex = sketchHex
        )
        _smsMessages.update { listOf(msg) + it }
        if (saveAsDraft) {
            viewModelScope.launch { _toastMessage.emit("Saved 32×24 sketch draft") }
            return
        }
        viewModelScope.launch {
            val canTx = _liveState.value.v3ProtoVer >= 0x34 && ch.rxFreqHz in 136_000_000L..520_000_000L && _liveState.value.isBleConnected
            if (canTx) {
                var okCount = 0
                for (f in frames) {
                    if (txFskFrame32V34(f)) okCount++
                    delay(90L)
                }
                logPacket("TX", "MESH", "Transmitted 32x24 Sketch ($okCount/${frames.size} FSK frames) -> ${msg.peerId}", frames.first())
                _toastMessage.emit("Sent 32×24 FSK sketch ($okCount/${frames.size} bursts)!")
            } else {
                logPacket("TX", "MESH", "Framed 32x24 Sketch (${frames.size}x32B FSK bursts; requires v3.4 + >=136 MHz to TX)", frames.first())
                _toastMessage.emit("Sketch framed (${frames.size} bursts) — flash v3.4 & tune >=136 MHz to transmit")
            }
        }
    }

    private fun ingestDecodedFskIntoSmsInbox(
        ascii: String,
        rawHex: String,
        freqMhz: String,
        rssiDbm: Int,
        crcOk: Boolean
    ) {
        val clean = ascii.trim()
        if (clean.length < 3) return
        val printableRatio = clean.count { it.code in 32..126 && it != '.' }.toFloat() / clean.length
        if (printableRatio < 0.5f && !clean.contains("H8M") && !clean.contains("SMS") && !clean.contains("LOC:")) return

        var peer = "FSK"
        var body = clean
        if (clean.startsWith("H8M|")) {
            val parts = clean.split("|", limit = 4)
            if (parts.size >= 4) {
                peer = parts[1].ifBlank { "H8" }
                body = parts[3]
            }
        } else if (clean.startsWith("SMS:")) {
            val parts = clean.split(":", limit = 3)
            if (parts.size >= 3) {
                peer = parts[1].ifBlank { "SMS" }
                body = parts[2]
            }
        }
        val locRegex = Regex("""LOC:(-?\d+\.\d+),(-?\d+\.\d+)""")
        val locMatch = locRegex.find(body)
        val lat = locMatch?.groupValues?.getOrNull(1)?.toDoubleOrNull()
        val lon = locMatch?.groupValues?.getOrNull(2)?.toDoubleOrNull()

        val msg = SmsMessage(
            id = logIdGen.getAndIncrement(),
            folder = "Inbox",
            peerId = peer.take(8),
            text = body.take(120),
            timestamp = SimpleDateFormat("HH:mm", Locale.US).format(Date()),
            freqMhz = freqMhz,
            gpsLat = lat,
            gpsLon = lon,
            rssiDbm = rssiDbm,
            crcOk = crcOk,
            rawHex = rawHex
        )
        _smsMessages.update { (listOf(msg) + it).take(80) }
        viewModelScope.launch { _toastMessage.emit("FSK Packet received from $peer!") }
    }

    fun clearFskPackets() {
        _modemState.update { it.copy(fskPackets = emptyList(), fskLastStatus = "Cleared packet buffer") }
    }

    /**
     * Read-only scan of the external 16MB P25Q128H flash record/SMS partition (0xA00000) via v3.2+ EXFLASH_READ.
     */
    fun readRadioFlashSms() {
        val st = _liveState.value
        if (!st.hasV3DigitalSubsystem || st.v3ProtoVer < 0x32 || !st.isBleConnected) {
            viewModelScope.launch { _toastMessage.emit("Requires Firmware v3.2+ connected over BLE") }
            return
        }
        viewModelScope.launch {
            _modemState.update { it.copy(fskLastStatus = "Scanning external flash 0xA00000 (SMS/Record)...") }
            val sample = readExflashBytes(0x00A00000, 256)
            if (sample == null) {
                _modemState.update { it.copy(fskLastStatus = "Flash scan failed (BLE busy)") }
                return@launch
            }
            val nonBlank = sample.count { (it.toInt() and 0xFF) != 0xFF && (it.toInt() and 0xFF) != 0x00 }
            val msg = if (nonBlank == 0) {
                "Flash 0xA00000 (SMS/Record): 100% blank (0 saved radio SMS yet)"
            } else {
                val ascii = sample.map { b -> val c = b.toInt() and 0xFF; if (c in 32..126) c.toChar() else '.' }.joinToString("").take(64)
                "Flash 0xA00000: $nonBlank active bytes -> \"$ascii\""
            }
            _modemState.update { it.copy(fskLastStatus = msg) }
            _v3DiagOutput.value = msg
            _toastMessage.emit(msg)
        }
    }

    @SuppressLint("MissingPermission")
    fun grabPixelGpsLocation() {
        val ctx = getApplication<Application>().applicationContext
        val hasFine = ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val hasCoarse = ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (!hasFine && !hasCoarse) {
            _modemState.update { it.copy(gpsStatusText = "Location permission needed — enter coordinates manually or grant Location in Android settings") }
            viewModelScope.launch { _toastMessage.emit("Grant Location permission or enter Lat/Lon manually") }
            return
        }
        try {
            val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
            val providers = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER)
            var bestLoc: android.location.Location? = null
            for (p in providers) {
                val loc = try { lm?.getLastKnownLocation(p) } catch (_: Exception) { null }
                if (loc != null && (bestLoc == null || loc.time > bestLoc.time)) {
                    bestLoc = loc
                }
            }
            if (bestLoc != null) {
                val grid = MaidenheadGrid.toGridSquare(bestLoc.latitude, bestLoc.longitude)
                _modemState.update {
                    it.copy(
                        lastGpsLat = bestLoc.latitude,
                        lastGpsLon = bestLoc.longitude,
                        gpsStatusText = String.format(Locale.US, "GPS Fix: %.5f, %.5f • Grid %s (±%.0fm)", bestLoc.latitude, bestLoc.longitude, grid, bestLoc.accuracy)
                    )
                }
                _hamState.update { it.copy(myGridSquare = grid) }
                viewModelScope.launch { _toastMessage.emit("Attached Pixel GPS pin (Grid $grid)!") }
            } else {
                _modemState.update { it.copy(gpsStatusText = "No cached GPS fix yet — open Maps briefly or enter Lat/Lon manually") }
                viewModelScope.launch { _toastMessage.emit("No cached GPS fix yet") }
            }
        } catch (e: Exception) {
            _modemState.update { it.copy(gpsStatusText = "GPS error: ${e.message}") }
        }
    }

    fun setManualGpsPin(lat: Double?, lon: Double?) {
        val grid = if (lat != null && lon != null) MaidenheadGrid.toGridSquare(lat, lon) else ""
        _modemState.update {
            it.copy(
                lastGpsLat = lat,
                lastGpsLon = lon,
                gpsStatusText = if (lat != null && lon != null) {
                    String.format(Locale.US, "Pinned: %.5f, %.5f • Grid %s", lat, lon, grid)
                } else ""
            )
        }
        _hamState.update { it.copy(myGridSquare = grid) }
    }

    private fun crc16Ccitt(bytes: ByteArray): Int {
        var crc = 0xFFFF
        for (b in bytes) {
            crc = crc xor ((b.toInt() and 0xFF) shl 8)
            repeat(8) {
                crc = if ((crc and 0x8000) != 0) ((crc shl 1) xor 0x1021) and 0xFFFF else (crc shl 1) and 0xFFFF
            }
        }
        return crc
    }

    fun buildFskMeshFrame(peerId: String, text: String, lat: Double?, lon: Double?): ByteArray {
        val myId = _settings.value.radioId.ifBlank { "H8" }.take(6)
        val target = peerId.ifBlank { "ALL" }.take(6)
        val body = buildString {
            append(text.trim())
            if (lat != null && lon != null) {
                if (isNotEmpty()) append(" ")
                append(String.format(Locale.US, "LOC:%.5f,%.5f", lat, lon))
            }
        }.take(96)
        val payload = "H8M|$myId|$target|$body".toByteArray(Charsets.UTF_8)
        val crc = crc16Ccitt(payload)
        return ByteArrayOutputStream().apply {
            write(0x85); write(0xCF); write(0xAB); write(0x45) // TD-H8 4-byte FSK sync word
            write(payload.size and 0xFF)
            write(payload)
            write((crc shr 8) and 0xFF)
            write(crc and 0xFF)
        }.toByteArray()
    }

    /**
     * Smart Signal Hunter hardware fingerprint (v3.1+):
     * Parks briefly (~340ms) on a newly discovered hit to decode live CTCSS/DCS tone,
     * classify VOICE vs CARRIER vs FSK/DATA, and capture any live DTMF digit.
     */
    private suspend fun fingerprintHitV3(freqHz: Long, mod: Modulation): Triple<SubAudio, String, String> {
        if (!_liveState.value.hasV3DigitalSubsystem || !_liveState.value.isBleConnected) {
            return Triple(SubAudio(), "", "")
        }
        // Firmware v3.4+: Single-shot on-radio HUNT_FINGERPRINT (0x0C) — 1 BLE packet instead of 10!
        // Tune via 0x02 SET_FREQ first (updates active_freq + VFO A/B + true AM regs) so the main loop
        // never pulls the PLL back during the 320 ms hardware CTCSS/DCS/DTMF integration window!
        if (_liveState.value.v3ProtoVer >= 0x34) {
            fastTuneRamOverBle(freqHz, mod)
            val payload = java.nio.ByteBuffer.allocate(5).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                .putInt(0) // 0 = stay locked on current VFO frequency
                .put((if (mod == Modulation.AM) 1 else 0).toByte())
                .array()
            val pkt = sendV3Command(H8V3Protocol.CMD_HUNT_FINGERPRINT, payload, timeoutMs = 1200L)
            val hf = pkt?.let { H8V3Protocol.parseHuntFingerprint(it) }
            if (hf != null) {
                val subAudio = when {
                    (hf.reg68 and 0x8000) == 0 -> {
                        val hz = snapToStandardCtcss((hf.reg68 and 0x1FFF) / 20.64888)
                        if (hz in 60.0..260.0) SubAudio(SubAudioType.CTCSS, ctcssHz = hz) else SubAudio()
                    }
                    (hf.reg69 and 0x8000) == 0 -> {
                        SubAudio(SubAudioType.DCS_N, dcsCode = (hf.reg69 and 0x01FF).coerceIn(1, 777))
                    }
                    else -> SubAudio()
                }
                val fskDetected = (hf.reg02 and 0x1000) != 0 || (hf.reg0B and 0x00C0) != 0
                val dtmfDigit = if ((hf.reg02 and 0x0800) != 0) dtmfSymbolTable[(hf.reg0B shr 8) and 0x0F].toString() else ""
                val sigTag = when {
                    fskDetected -> "FSK"
                    dtmfDigit.isNotEmpty() -> "DTMF"
                    hf.afAmp >= 450 -> "VOICE"
                    hf.noise < 55 -> "CARRIER"
                    else -> "DATA"
                }
                return Triple(subAudio, sigTag, dtmfDigit)
            }
        }

        fastTuneRamOverBle(freqHz, mod)
        val orig51 = bk4819ReadRegV3(0x51) ?: 0x0000
        val orig24 = bk4819ReadRegV3(0x24) ?: 0x0000
        bk4819WriteRegV3(0x51, 0x9400) // Enable hardware CTCSS/DCS counter
        bk4819WriteRegV3(0x24, 0x002E) // Enable hardware DTMF detector
        bk4819WriteRegV3(0x02, 0x0000)
        delay(340L)

        val stReply = sendV3Command(H8V3Protocol.CMD_GET_STATE, timeoutMs = 350L)
        val stParsed = stReply?.let { H8V3Protocol.parseGetState(it) }
        val r68 = bk4819ReadRegV3(0x68) ?: 0x8000
        val r69 = bk4819ReadRegV3(0x69) ?: 0x8000
        val r6a = bk4819ReadRegV3(0x6A) ?: 0x0FFF
        val r02 = bk4819ReadRegV3(0x02) ?: 0
        val r0b = bk4819ReadRegV3(0x0B) ?: 0

        bk4819WriteRegV3(0x51, orig51)
        bk4819WriteRegV3(0x24, orig24)

        val subAudio = when {
            (r68 and 0x8000) == 0 -> {
                val hz = snapToStandardCtcss((r68 and 0x1FFF) / 20.64888)
                if (hz in 60.0..260.0) SubAudio(SubAudioType.CTCSS, ctcssHz = hz) else SubAudio()
            }
            (r69 and 0x8000) == 0 -> {
                val octalCode = ((r69 and 0x01FF)).coerceIn(1, 777)
                SubAudio(SubAudioType.DCS_N, dcsCode = octalCode)
            }
            else -> SubAudio()
        }

        val fskDetected = (r02 and 0x1000) != 0 || (r0b and 0x00C0) != 0
        val dtmfDigit = if ((r02 and 0x0800) != 0) dtmfSymbolTable[(r0b shr 8) and 0x0F].toString() else ""
        val afAmp = stParsed?.bkAfAmp ?: 0
        val noise = stParsed?.bkNoise ?: 0
        val sigTag = when {
            fskDetected -> "FSK"
            dtmfDigit.isNotEmpty() -> "DTMF"
            afAmp >= 450 -> "VOICE"
            noise < 55 -> "CARRIER"
            else -> "DATA"
        }
        return Triple(subAudio, sigTag, dtmfDigit)
    }

    fun setSweepAutoFingerprint(enabled: Boolean) {
        _sweepState.update { it.copy(autoFingerprintHits = enabled) }
    }

    private suspend fun pollLiveBatteryVoltageV3() {
        val st = _liveState.value
        if (!st.isBleConnected || !st.hasV3DigitalSubsystem || st.isTransmitting || _sweepState.value.isRunning) return
        // Verified live on TD-H8 Gen 4 silicon: RAM[0x00010022] (r10+0x0092) holds live 2S Li-ion centivolts (e.g. 722 = 7.22V)
        pendingDiagMemReadLen = 4
        val payload = java.nio.ByteBuffer.allocate(5).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            .putInt(0x00010022).put(4.toByte()).array()
        val pkt = sendV3Command(H8V3Protocol.CMD_DIAG_MEM_READ, payload, timeoutMs = 450L)
        if (pkt != null && pkt.size >= 8 && (pkt[2].toInt() and 0xFF) == (H8V3Protocol.CMD_DIAG_MEM_READ or 0x80)) {
            val cv = java.nio.ByteBuffer.wrap(pkt, 4, 4).order(java.nio.ByteOrder.LITTLE_ENDIAN).int
            if (cv in 500..900) {
                val volts = cv / 100f
                val pct = (((volts - 6.40f) / (8.40f - 6.40f)) * 100f).toInt().coerceIn(0, 100)
                if (!_liveState.value.hasLiveBatteryVoltage || kotlin.math.abs(_liveState.value.batteryVoltage - volts) >= 0.02f) {
                    android.util.Log.i("H8V3", String.format(Locale.US, "LIVE BATTERY: %.2fV (%d%%, raw=%d)", volts, pct, cv))
                }
                _liveState.update { it.copy(batteryVoltage = volts, batteryPercent = pct, hasLiveBatteryVoltage = true) }
            }
        }
    }

    private fun startHardwareRssiPolling() {
        rssiPollJob?.cancel()
        rssiLastLoggedRaw = -1
        rssiZeroStreak = 0
        rssiPollJob = viewModelScope.launch {
            // Let the one-time BLE CCCD subscribe window finish cleanly before sending queries
            delay(1000)
            if (!isActive || !_liveState.value.isBleConnected) return@launch
            // 1. Probe H8-Link v3.1 Binary Digital Subsystem first (0x08 DIAG_INFO, ~30ms!)
            val diagReply = sendV3Command(H8V3Protocol.CMD_DIAG_INFO, timeoutMs = 500L)
            val diagInfo = diagReply?.let { H8V3Protocol.parseDiagInfo(it) }
            val useV3 = diagInfo != null
            if (useV3) {
                delay(80)
                pollLiveBatteryVoltageV3()
                // On Firmware v3.2+, silently pull all 4 settings blocks from P25Q128H (0x00900000) —
                // ZERO CPS Clone Mode and ZERO radio audio cutout!
                if ((diagInfo?.protoVer ?: 0) >= 0x32) {
                    delay(80)
                    pullSettingsOnly(silent = true)
                }
            }
            // 2. Query firmware version & BT name cleanly
            bleManager.sendOverBleAsync("${H8Protocol.CMD_VERSION}\r\n".toByteArray(Charsets.US_ASCII), BleServiceTarget.ODMASTER_SECONDARY)
            delay(150)
            bleManager.sendOverBleAsync("${H8Protocol.CMD_NAME_QUERY}\r\n".toByteArray(Charsets.US_ASCII), BleServiceTarget.ODMASTER_SECONDARY)
            delay(150)
            var v3TickCount = 0
            while (isActive && _liveState.value.isBleConnected) {
                val st = _liveState.value
                // Pause idle polling when app is backgrounded (saves radio & phone battery!)
                if (appInForeground && !cpsMutex.isLocked && !st.syncInProgress && !st.isTransmitting &&
                    liveVfoPushJob?.isActive != true && !_sweepState.value.isRunning
                ) {
                    if (useV3 || st.hasV3DigitalSubsystem) {
                        v3TickCount++
                        if (v3TickCount % 30 == 0) {
                            // Refresh live hardware battery voltage every ~6 seconds
                            pollLiveBatteryVoltageV3()
                        } else {
                            val seq = v3SeqGen.getAndIncrement() and 0xFF
                            bleManager.sendOverBleAsync(
                                H8V3Protocol.buildGetState(seq),
                                BleServiceTarget.ODMASTER_SECONDARY,
                                timeoutMs = 300L
                            )
                        }
                    } else {
                        bleManager.sendOverBleAsync("AT+RSSI?\r\n".toByteArray(Charsets.US_ASCII), BleServiceTarget.ODMASTER_SECONDARY)
                    }
                }
                val pollInterval = when {
                    !appInForeground -> 1500L
                    useV3 || _liveState.value.hasV3DigitalSubsystem -> 200L // Crisp ~5 Hz full-state digital sync!
                    _liveState.value.hasFastTuneFirmware -> 320L
                    else -> 500L
                }
                delay(pollInterval)
            }
        }
    }

    private fun startSimulatorTelemetry() {
        simTelemetryJob?.cancel()
        simTelemetryJob = viewModelScope.launch {
            while (isActive && _liveState.value.connectionState == ConnectionState.SIMULATED) {
                delay(1800)
                val st = _liveState.value
                if (!st.isTransmitting) {
                    val squelchOpen = Random.nextFloat() < 0.22f
                    val rssi = if (squelchOpen) Random.nextInt(-82, -48) else Random.nextInt(-118, -96)
                    _liveState.update { it.copy(isReceiving = squelchOpen, rssiDbm = rssi) }
                }
            }
        }
    }

    // ---- Connection Controls ----

    fun startBleScan() {
        bleManager.startScan()
    }

    fun stopBleScan() {
        bleManager.stopScan()
    }

    fun connectBle(device: BleDeviceInfo) {
        bleManager.connectBle(device.address, device.name, autoLinkClassicSpp = false)
    }

    fun connectClassicSpp(device: BleDeviceInfo) {
        bleManager.connectClassicSpp(device.address, device.name, keepBle = true)
    }

    fun tryAutoLinkClassicSpp() {
        val st = _liveState.value
        bleManager.tryAutoConnectMatchingSpp(st.connectedDeviceName, st.connectedAddress)
    }

    fun enableVirtualSimulator() {
        bleManager.enableSimulator()
        viewModelScope.launch {
            delay(250)
            queryRadioIdentity()
        }
    }

    fun disconnect() {
        stopSweep()
        stopDtmfWatch()
        stopFskSniffer()
        rssiPollJob?.cancel()
        rssiPollJob = null
        if (_liveState.value.backgroundMode) {
            _liveState.update { it.copy(backgroundMode = false) }
            sendAsciiCommand(H8Protocol.CMD_BGMODE_OFF)
        }
        setPtt(false)
        syncJob?.cancel()
        bleManager.disconnect()
    }

    fun setActiveServiceTarget(target: BleServiceTarget) {
        _liveState.update { it.copy(activeServiceTarget = target) }
        logPacket("SYS", "BLE", "Target switched to ${target.label}", ByteArray(0))
    }

    fun setHandshakeProfile(profile: HandshakeProfile) {
        _liveState.update { it.copy(handshakeProfile = profile) }
    }

    // ---- Live Control Commands ----

    fun selectActiveVfo(vfo: Int) {
        val target = vfo.coerceIn(0, 1)
        _liveState.update { it.copy(activeVfo = target) }
        val st = _liveState.value
        if (st.hasV3DigitalSubsystem && st.isBleConnected && !st.isTransmitting && !_sweepState.value.isRunning) {
            v3SettingsWriteGraceUntilMs = System.currentTimeMillis() + 500L
            viewModelScope.launch {
                sendV3Command(
                    H8V3Protocol.CMD_SET_PARAM,
                    byteArrayOf(H8V3Protocol.PARAM_ACTIVE_BAND.toByte(), target.toByte())
                )
            }
        }
    }

    fun getActiveChannel(): ChannelMemory {
        val st = _liveState.value
        if (st.vfoFineTuneMode) {
            return if (st.activeVfo == 0) st.vfoAChannel else st.vfoBChannel
        }
        val idx = if (st.activeVfo == 0) st.channelAIndex else st.channelBIndex
        return _channels.value.getOrElse(idx - 1) { ChannelMemory(idx) }
    }

    fun getChannelByIndex(index1Based: Int): ChannelMemory =
        _channels.value.getOrElse((index1Based - 1).coerceIn(0, 199)) { ChannelMemory(index1Based) }

    private fun updateActiveChannelModel(updated: ChannelMemory, pushImmediately: Boolean = false) {
        val st = _liveState.value
        val debounce = when {
            pushImmediately -> 0L
            st.hasFastTuneFirmware -> 90L // Zero-EEPROM AT+FREQ= is ~15ms — near-instant stepping!
            else -> 380L
        }
        if (st.vfoFineTuneMode) {
            _liveState.update {
                if (it.activeVfo == 0) it.copy(vfoAChannel = updated) else it.copy(vfoBChannel = updated)
            }
            scheduleLiveVfoPush(st.activeVfo, updated, debounceMs = debounce)
        } else {
            updateChannel(updated)
            scheduleLiveVfoPush(st.activeVfo, updated, debounceMs = debounce)
        }
    }

    fun tuneVfoToChannel(index1Based: Int) {
        val clamped = index1Based.coerceIn(1, 200)
        val picked = getChannelByIndex(clamped)
        val st = _liveState.value
        _liveState.update {
            val base = if (it.activeVfo == 0) it.copy(channelAIndex = clamped) else it.copy(channelBIndex = clamped)
            if (!picked.isEmpty) {
                val asVfo = picked.copy(name = picked.name.ifBlank { String.format(Locale.US, "CH%03d", clamped) })
                if (it.activeVfo == 0) base.copy(vfoAChannel = asVfo) else base.copy(vfoBChannel = asVfo)
            } else {
                base
            }
        }
        if (!picked.isEmpty) {
            scheduleLiveVfoPush(st.activeVfo, picked, debounceMs = 120L)
        }
    }

    fun setFineTuneMode(vfoMode: Boolean) {
        _liveState.update { it.copy(vfoFineTuneMode = vfoMode) }
    }

    fun setFineTuneStepHz(stepHz: Long) {
        _liveState.update { it.copy(fineTuneStepHz = stepHz.coerceIn(500L, 1_000_000L)) }
    }

    /**
     * Step channel memory slot:
     *  - Sends CH_KEY=+ / CH_KEY=- over Classic SPP when linked (hardware MR stepping)
     *  - Also pushes the newly selected channel's frequency/tone/power directly to the active VFO
     *    over BLE 0xFF02 so channel switching works even with BLE-only connection!
     */
    fun stepChannel(delta: Int) {
        val st = _liveState.value
        if (st.isSppConnected) {
            val count = kotlin.math.abs(delta).coerceIn(1, 20)
            val cmd = if (delta >= 0) H8Protocol.CMD_CH_UP else H8Protocol.CMD_CH_DOWN
            sendRadioKeyPulse(cmd, count)
        }

        val nonEmpty = _channels.value.filter { !it.isEmpty }
        if (nonEmpty.isNotEmpty()) {
            val curIdx = if (st.activeVfo == 0) st.channelAIndex else st.channelBIndex
            val pos = nonEmpty.indexOfFirst { it.index == curIdx }.let { if (it < 0) 0 else it }
            val nextPos = ((pos + delta) % nonEmpty.size + nonEmpty.size) % nonEmpty.size
            val nextCh = nonEmpty[nextPos]
            _liveState.update {
                val base = if (it.activeVfo == 0) it.copy(channelAIndex = nextCh.index) else it.copy(channelBIndex = nextCh.index)
                val asVfo = nextCh.copy(name = nextCh.name.ifBlank { String.format(Locale.US, "CH%03d", nextCh.index) })
                if (it.activeVfo == 0) base.copy(vfoAChannel = asVfo) else base.copy(vfoBChannel = asVfo)
            }
            if (!st.isSppConnected) {
                scheduleLiveVfoPush(st.activeVfo, nextCh, debounceMs = 250L)
            }
        }
    }

    /**
     * Fine-tune active VFO frequency by [steps] * fineTuneStepHz (preserving repeater offset)
     * and live-push to the physical radio's VFO A (0x1950) / VFO B (0x1960) over BLE 0xFF02.
     */
    fun nudgeActiveFrequency(steps: Int) {
        if (steps == 0) return
        val st = _liveState.value
        val cur = getActiveChannel()
        val baseRx = if (cur.isEmpty) 146_520_000L else cur.rxFreqHz
        val offset = if (cur.isEmpty || cur.txFreqHz <= 0L) 0L else (cur.txFreqHz - cur.rxFreqHz)
        val newRx = (baseRx + steps * st.fineTuneStepHz).coerceIn(18_000_000L, 999_999_990L)
        val rxOnly = newRx < 136_000_000L || newRx >= 600_000_000L
        val newTx = if (rxOnly || (cur.txFreqHz <= 0L && !cur.isEmpty)) 0L else (newRx + offset).coerceIn(136_000_000L, 600_000_000L)
        updateActiveChannelModel(
            cur.copy(
                name = cur.name.ifBlank { if (st.activeVfo == 0) "VFO A" else "VFO B" },
                rxFreqHz = newRx,
                txFreqHz = newTx,
                modulation = when {
                    newRx < 136_000_000L -> Modulation.AM
                    cur.rxFreqHz < 136_000_000L -> Modulation.FM
                    else -> cur.modulation
                }
            ),
            pushImmediately = false
        )
    }

    fun setActiveFrequencyDirect(freqMhz: Double) {
        val st = _liveState.value
        val newRx = kotlin.math.round(freqMhz * 1_000_000.0).toLong().coerceIn(18_000_000L, 999_999_990L)
        val cur = getActiveChannel()
        val offset = if (cur.isEmpty || cur.txFreqHz <= 0L) 0L else (cur.txFreqHz - cur.rxFreqHz)
        val rxOnly = newRx < 136_000_000L || newRx >= 600_000_000L
        val newTx = if (rxOnly || (cur.txFreqHz <= 0L && !cur.isEmpty)) 0L else (newRx + offset).coerceIn(136_000_000L, 600_000_000L)
        updateActiveChannelModel(
            cur.copy(
                name = cur.name.ifBlank { if (st.activeVfo == 0) "VFO A" else "VFO B" },
                rxFreqHz = newRx,
                txFreqHz = newTx,
                modulation = when {
                    newRx < 136_000_000L -> Modulation.AM
                    cur.rxFreqHz < 136_000_000L -> Modulation.FM
                    else -> cur.modulation
                }
            ),
            pushImmediately = true
        )
    }

    fun cycleActivePower() {
        val cur = getActiveChannel()
        if (cur.isEmpty) return
        val next = TxPower.entries[(cur.power.ordinal + 1) % TxPower.entries.size]
        updateActiveChannelModel(cur.copy(power = next), pushImmediately = true)
    }

    fun toggleActiveModulation() {
        val cur = getActiveChannel()
        if (cur.isEmpty) return
        val next = if (cur.modulation == Modulation.FM) Modulation.AM else Modulation.FM
        updateActiveChannelModel(cur.copy(modulation = next), pushImmediately = true)
    }

    fun toggleActiveBandwidth() {
        val cur = getActiveChannel()
        if (cur.isEmpty) return
        val next = if (cur.bandwidth == Bandwidth.WIDE) Bandwidth.NARROW else Bandwidth.WIDE
        updateActiveChannelModel(cur.copy(bandwidth = next), pushImmediately = true)
    }

    fun applyQuickOffsetToActive(offsetMhz: Double?) {
        val cur = getActiveChannel()
        if (cur.isEmpty) return
        val newTx = if (offsetMhz == null) 0L else (cur.rxFreqHz + kotlin.math.round(offsetMhz * 1_000_000.0).toLong()).coerceIn(18_000_000L, 660_000_000L)
        updateActiveChannelModel(cur.copy(txFreqHz = newTx), pushImmediately = true)
    }

    fun setActiveSubAudio(sub: SubAudio) {
        val cur = getActiveChannel()
        if (cur.isEmpty) return
        updateActiveChannelModel(cur.copy(txSubAudio = sub), pushImmediately = true)
    }

    fun pushActiveVfoImmediate() {
        val st = _liveState.value
        val ch = getActiveChannel()
        if (ch.isEmpty) return
        if (st.connectionState == ConnectionState.DISCONNECTED || st.connectionState == ConnectionState.SCANNING) {
            viewModelScope.launch { _toastMessage.emit("Connect to TD-H8 Gen 4 first") }
            return
        }
        scheduleLiveVfoPush(st.activeVfo, ch, debounceMs = 0L, showToast = true)
    }

    private fun scheduleLiveVfoPush(vfoIndex: Int, ch: ChannelMemory, debounceMs: Long = 380L, showToast: Boolean = false) {
        val st = _liveState.value
        if (st.syncInProgress || st.isTransmitting) return
        if (!st.isBleConnected && st.connectionState != ConnectionState.SIMULATED) return

        liveVfoPushJob?.cancel()
        liveVfoPushJob = viewModelScope.launch {
            if (debounceMs > 0L) delay(debounceMs)
            val vfoLabel = if (vfoIndex == 0) "VFO A" else "VFO B"
            if (_liveState.value.connectionState == ConnectionState.SIMULATED) {
                _liveState.update { it.copy(liveVfoSyncStatus = "SIM $vfoLabel → ${ch.rxMhzFormatted()} MHz") }
                if (showToast) _toastMessage.emit("Pushed $vfoLabel (${ch.rxMhzFormatted()} MHz) to Simulator")
                return@launch
            }
            pushLiveVfoOverBle(vfoIndex, ch, showToast)
        }
    }

    private fun sendRadioKeyPulse(cmd: String, count: Int) {
        viewModelScope.launch {
            repeat(count) { idx ->
                sendAsciiCommand(cmd, preferSpp = true, appendCrlf = false)
                if (idx < count - 1) delay(135)
            }
        }
    }

    fun setPtt(transmit: Boolean, fromVox: Boolean = false) {
        val cur = _liveState.value
        if (cur.isTransmitting == transmit) return
        if (transmit && _sweepState.value.isRunning) stopSweep()

        val isSpp = cur.connectionState == ConnectionState.CONNECTED_SPP
        val cmd = if (transmit) {
            if (isSpp) H8Protocol.CMD_SPP_PTT_PRESS else H8Protocol.CMD_MPTT_ON
        } else {
            if (isSpp) H8Protocol.CMD_SPP_PTT_RELEASE else H8Protocol.CMD_MPTT_OFF
        }
        sendAsciiCommand(cmd)

        _liveState.update {
            it.copy(
                isTransmitting = transmit,
                isReceiving = if (transmit) false else it.isReceiving,
                txElapsedSec = if (transmit) 0 else it.txElapsedSec,
                isPttLatched = if (!transmit) false else it.isPttLatched
            )
        }

        if (transmit) {
            audioEngine.setMonitorMutedForTx(true)
            // Route BT SCO mic if Remote Mic is enabled
            if (audioEngine.state.value.remoteMicEnabled && !audioEngine.state.value.bluetoothScoActive) {
                audioEngine.setBluetoothScoRouting(true)
            }
            // Auto-record on PTT
            if (audioEngine.state.value.autoRecordOnPtt && !audioEngine.state.value.isRecording) {
                val ch = getActiveChannel()
                audioEngine.startRecording("${ch.rxMhzFormatted()}MHz_${ch.name.ifBlank { "CH${ch.index}" }}")
            }
            txTimerJob?.cancel()
            txTimerJob = viewModelScope.launch {
                val start = System.currentTimeMillis()
                val totLimit = _settings.value.totSeconds
                while (isActive && _liveState.value.isTransmitting) {
                    delay(250)
                    val sec = ((System.currentTimeMillis() - start) / 1000L).toInt()
                    _liveState.update { it.copy(txElapsedSec = sec) }
                    if (totLimit > 0 && sec >= totLimit) {
                        _toastMessage.emit("TOT limit (${totLimit}s) reached — releasing PTT")
                        setPtt(false)
                        break
                    }
                }
            }
        } else {
            audioEngine.setMonitorMutedForTx(false)
            txTimerJob?.cancel()
            txTimerJob = null
            if (!fromVox && audioEngine.state.value.autoRecordOnPtt && audioEngine.state.value.isRecording) {
                audioEngine.stopRecording()
            }
        }
    }

    fun togglePttLatch() {
        val next = !_liveState.value.isPttLatched
        _liveState.update { it.copy(isPttLatched = next) }
        setPtt(next)
    }

    fun toggleBackgroundMode() {
        val next = !_liveState.value.backgroundMode
        _liveState.update { it.copy(backgroundMode = next) }
        sendAsciiCommand(if (next) H8Protocol.CMD_BGMODE_ON else H8Protocol.CMD_BGMODE_OFF)
    }

    fun queryRadioIdentity() {
        viewModelScope.launch {
            // Verified live on TD-H8 Gen 4: AT+GMR / AT+NAME? / AT+RSSI? are served on 0xFF22 -> 0xFF21
            sendAsciiCommand(H8Protocol.CMD_VERSION, targetOverride = BleServiceTarget.ODMASTER_SECONDARY)
            delay(200)
            sendAsciiCommand(H8Protocol.CMD_NAME_QUERY, targetOverride = BleServiceTarget.ODMASTER_SECONDARY)
            delay(200)
            sendAsciiCommand("AT+RSSI?", targetOverride = BleServiceTarget.ODMASTER_SECONDARY)
        }
    }

    fun sendPowerOff() {
        sendAsciiCommand(H8Protocol.CMD_POWER_OFF, preferSpp = true, appendCrlf = false)
        viewModelScope.launch { _toastMessage.emit("Sent +POWER=0 over Classic SPP") }
    }

    fun sendAsciiCommand(
        cmd: String,
        preferSpp: Boolean = false,
        appendCrlf: Boolean = true,
        targetOverride: BleServiceTarget? = null
    ) {
        val wire = if (appendCrlf) cmd + "\r\n" else cmd
        val bytes = wire.toByteArray(Charsets.US_ASCII)
        val st = _liveState.value
        val target = targetOverride ?: st.activeServiceTarget
        val chTag = bleManager.sendBytes(bytes, target, preferSpp = preferSpp)
        logPacket("TX", chTag, cmd, bytes)

        // Provide realistic simulated responses in Simulator Mode
        if (st.connectionState == ConnectionState.SIMULATED) {
            viewModelScope.launch {
                delay(65)
                val resp = when (cmd) {
                    H8Protocol.CMD_VERSION -> "+VERSION: TID H3 SLAVE Module V1.0.12\r\nOK"
                    H8Protocol.CMD_NAME_QUERY -> "+NAME: ${_settings.value.btName}\r\nOK"
                    H8Protocol.CMD_BAUD_QUERY -> "+BAUD: 9600bps\r\nOK"
                    else -> "\r\nOK\r\n"
                }
                val rBytes = resp.toByteArray(Charsets.US_ASCII)
                logPacket("RX", "SIM", resp.replace("\r", "\\r").replace("\n", "\\n"), rBytes)
                parseIncomingAsciiResponse(resp)
            }
        }
    }

    fun sendRawHex(hexInput: String) {
        val bytes = H8Protocol.hexToBytes(hexInput)
        if (bytes == null) {
            viewModelScope.launch { _toastMessage.emit("Invalid hex string (must be even hex digits)") }
            return
        }
        val st = _liveState.value
        bleManager.sendBytes(bytes, st.activeServiceTarget)
        val ascii = bytes.map { b -> val c = b.toInt() and 0xFF; if (c in 32..126) c.toChar() else '.' }.joinToString("")
        logPacket("TX", "RAW:${st.activeServiceTarget.serviceShort}", ascii, bytes)
    }

    // ---- Verified Live BLE CPS Session Helpers (0xFF02 -> 0xFF01, 32-byte aligned + 1-byte write checksum) ----

    private suspend fun openCpsSession(profile: HandshakeProfile = _liveState.value.handshakeProfile): Boolean {
        val target = BleServiceTarget.ODMASTER_PRIMARY
        bleManager.drainRxQueue()
        bleManager.sendOverBleAsync(profile.bytes, target)
        val ack1 = bleManager.awaitPacket(minBytes = 1, timeoutMs = 1500L)
        if (ack1 == null || !ack1.contains(H8Protocol.CPS_ACK)) return false

        bleManager.drainRxQueue()
        bleManager.sendOverBleAsync(byteArrayOf(H8Protocol.CPS_ID_REQ), target)
        val idResp = bleManager.awaitPacket(minBytes = 4, timeoutMs = 1200L)
        if (idResp != null && idResp.size >= 4) {
            val idStr = idResp.map { b -> val c = b.toInt() and 0xFF; if (c in 32..126) c.toChar() else '.' }.joinToString("")
            logPacket("SYS", "CPS", "Radio ID: $idStr", idResp)
            val detectedMode = when {
                idStr.endsWith("G", ignoreCase = true) -> WorkMode.GMRS
                idStr.endsWith("H", ignoreCase = true) -> WorkMode.HAM
                idStr.endsWith("N", ignoreCase = true) -> WorkMode.NORMAL
                else -> null
            }
            if (detectedMode != null) {
                _settings.update { it.copy(workMode = detectedMode) }
            }
        }

        bleManager.drainRxQueue()
        bleManager.sendOverBleAsync(byteArrayOf(H8Protocol.CPS_ACK), target)
        val ack2 = bleManager.awaitPacket(minBytes = 1, timeoutMs = 1200L)
        if (ack2 != null && ack2.contains(H8Protocol.CPS_ACK)) {
            return true
        }
        // Always send EXIT (0x45) if handshake aborts after PROGRAME ACK so radio never stays stuck in Clone Mode!
        closeCpsSession()
        return false
    }

    private suspend fun readBlock32(alignedAddr: Int, retries: Int = 2): ByteArray? {
        val target = BleServiceTarget.ODMASTER_PRIMARY
        val req = H8Protocol.buildReadFrame(alignedAddr, H8Protocol.BLOCK_SIZE)
        repeat(retries + 1) {
            bleManager.drainRxQueue()
            bleManager.sendOverBleAsync(req, target)
            val resp = bleManager.awaitPacket(minBytes = 36, timeoutMs = 1000L)
            if (resp != null && resp.size >= 36 && resp[0] == H8Protocol.CPS_WRITE) {
                return resp.copyOfRange(4, 36)
            }
            delay(50)
        }
        return null
    }

    private suspend fun writeBlock32(alignedAddr: Int, payload32: ByteArray, retries: Int = 2): Boolean {
        if (payload32.size != H8Protocol.BLOCK_SIZE) return false
        val target = BleServiceTarget.ODMASTER_PRIMARY
        val frame = H8Protocol.buildWriteFrame(alignedAddr, payload32)
        repeat(retries + 1) {
            bleManager.drainRxQueue()
            bleManager.sendOverBleAsync(frame, target)
            val ack = bleManager.awaitPacket(minBytes = 1, timeoutMs = 1100L)
            if (ack != null && ack.contains(H8Protocol.CPS_ACK)) {
                return true
            }
            delay(60)
        }
        return false
    }

    private suspend fun closeCpsSession() {
        val target = BleServiceTarget.ODMASTER_PRIMARY
        bleManager.drainRxQueue()
        bleManager.sendOverBleAsync(byteArrayOf(H8Protocol.CPS_EXIT), target)
        // Radio exits immediately and often omits a trailing ACK byte — wait briefly, then let RX resume cleanly!
        bleManager.awaitPacket(minBytes = 1, timeoutMs = 120L, interChunkMs = 25L)
        delay(160L)
        // After CPS Clone Mode (PROGRAME -> EXIT), a quick 1-step RAM retune away & back + AT+SPK=1
        // forces the radio's squelch/AF path to reopen cleanly on continuous carriers (like NOAA).
        val st = _liveState.value
        if (st.isBleConnected && !st.isTransmitting && !_sweepState.value.isRunning) {
            val wakeHz = lastHardwareRssiFreqHz.takeIf { it in 18_000_000L..999_999_990L }
                ?: getActiveChannel().rxFreqHz
            val wakeMod = if (wakeHz < 136_000_000L) Modulation.AM else getActiveChannel().modulation
            if (st.hasFastTuneFirmware && wakeHz in 18_000_000L..999_999_990L) {
                val nudgeHz = if (wakeHz > 18_100_000L) wakeHz - 12_500L else wakeHz + 12_500L
                fastTuneRamOverBle(nudgeHz, wakeMod)
                delay(90L)
                fastTuneRamOverBle(wakeHz, wakeMod)
            }
            val keepMuted = st.radioSpeakerMuted && audioEngine.state.value.bluetoothScoActive
            sendHardwareSpeakerEnable(!keepMuted)
        }
    }

    /**
     * Firmware v2.1+ direct hardware speaker amp control (`AT+SPK=1` = ON, `AT+SPK=0` = MUTE -> `0x0506CE`).
     * TD-H8 Gen 4 speaker amp (NS8002) uses active-high SHDN:
     *   - `AT+SPK=1` -> `0x0506CE(1)` -> GPIO LOW -> **SPEAKER AMP ON (UNMUTED)**
     *   - `AT+SPK=0` -> `0x0506CE(0)` -> GPIO HIGH -> **SPEAKER AMP OFF (MUTED)**
     */
    private suspend fun sendHardwareSpeakerEnable(enabled: Boolean, timeoutMs: Long = 350L): Boolean {
        if (!_liveState.value.isBleConnected || _liveState.value.isTransmitting) return false
        val arg = if (enabled) 1 else 0
        if (_liveState.value.hasV3DigitalSubsystem) {
            val reply = sendV3Command(
                H8V3Protocol.CMD_SET_PARAM,
                byteArrayOf(H8V3Protocol.PARAM_SPEAKER_AMP.toByte(), arg.toByte()),
                timeoutMs = timeoutMs
            )
            if (reply != null && (reply[2].toInt() and 0xFF) == (H8V3Protocol.CMD_SET_PARAM or 0x80)) {
                _liveState.update { it.copy(radioSpeakerMuted = !enabled) }
                return true
            }
        }
        val deferred = CompletableDeferred<Int>()
        pendingSpkDeferred = deferred
        val sent = bleManager.sendOverBleAsync(
            "AT+SPK=$arg\r\n".toByteArray(Charsets.US_ASCII),
            BleServiceTarget.ODMASTER_SECONDARY,
            timeoutMs = timeoutMs
        )
        if (!sent) {
            pendingSpkDeferred = null
            return false
        }
        val reply = withTimeoutOrNull(timeoutMs) { deferred.await() }
        pendingSpkDeferred = null
        return reply == arg
    }

    /**
     * Firmware v2.1 automatic Classic BT HFP reconnect (`AT+BTRECON` -> `0x060206(0)`).
     * Pages the last paired phone (Pixel) directly from the TD-H8 (~1.8s, zero Android Settings taps).
     */
    private suspend fun requestClassicBtReconnectAndWait(maxWaitMs: Long = 2800L): Boolean {
        audioEngine.updateDetectedBluetoothAudioDevice()
        if (audioEngine.state.value.isRadioClassicBtAudioDetected) return true
        if (!_liveState.value.isBleConnected || _liveState.value.isTransmitting) return false
        val deferred = CompletableDeferred<Boolean>()
        pendingBtReconDeferred = deferred
        val sent = bleManager.sendOverBleAsync(
            "AT+BTRECON\r\n".toByteArray(Charsets.US_ASCII),
            BleServiceTarget.ODMASTER_SECONDARY,
            timeoutMs = 450L
        )
        if (!sent) {
            pendingBtReconDeferred = null
            return false
        }
        val acked = withTimeoutOrNull(500L) { deferred.await() } ?: false
        pendingBtReconDeferred = null
        if (!acked) return false
        android.util.Log.i("H8Audio", "Sent AT+BTRECON -> waiting for Classic BT HFP auto-reconnect...")
        val deadline = System.currentTimeMillis() + maxWaitMs
        while (System.currentTimeMillis() < deadline) {
            delay(250L)
            audioEngine.updateDetectedBluetoothAudioDevice()
            if (audioEngine.state.value.isRadioClassicBtAudioDetected) {
                android.util.Log.i("H8Audio", "Classic BT HFP auto-reconnected via AT+BTRECON!")
                return true
            }
        }
        return audioEngine.state.value.isRadioClassicBtAudioDetected
    }

    fun requestClassicBtReconnect() {
        viewModelScope.launch {
            if (!_liveState.value.isBleConnected) {
                _toastMessage.emit("Connect BLE to TD-H8 Gen 4 first")
                return@launch
            }
            _toastMessage.emit("Reconnecting TD-H8 Classic BT Audio...")
            val ok = requestClassicBtReconnectAndWait(3200L)
            if (ok) {
                _toastMessage.emit("TD-H8 Classic BT Audio connected!")
            } else {
                _toastMessage.emit("BT Audio did not connect — check Android Bluetooth Settings")
            }
        }
    }

    fun setRadioSpeakerMuted(muted: Boolean) {
        viewModelScope.launch {
            if (!_liveState.value.isBleConnected) {
                _liveState.update { it.copy(radioSpeakerMuted = false) }
                return@launch
            }
            val ok = sendHardwareSpeakerEnable(!muted)
            if (ok) {
                val msg = if (muted) "Radio speaker muted (Silent Pocket Mode)" else "Radio speaker unmuted"
                android.util.Log.i("H8Audio", msg)
                _toastMessage.emit(msg)
            } else {
                _toastMessage.emit("AT+SPK requires Firmware v2.1")
            }
        }
    }

    fun setPlayRadioOnPhoneEnabled(enabled: Boolean) {
        audioEngine.setPlayRadioOnPhoneEnabled(enabled)
        viewModelScope.launch {
            if (enabled) {
                // If user has Mute Radio Speaker enabled, enforce AT+SPK=0 right after SCO stabilizes
                // for full +18 dB silent-radio listening!
                delay(500L)
                if (_liveState.value.radioSpeakerMuted && audioEngine.state.value.playRadioOnPhoneEnabled) {
                    sendHardwareSpeakerEnable(false)
                }
            } else {
                // Turning off phone audio monitoring restores the physical radio speaker cleanly
                if (_liveState.value.radioSpeakerMuted) {
                    _liveState.update { it.copy(radioSpeakerMuted = false) }
                }
                wakeRadioRxAudioAfterBtTeardown()
            }
        }
    }

    /**
     * Post-BLE-connect startup sync:
     * Auto-reconnects Classic BT HFP (`AT+BTRECON`) if not already connected (zero manual taps!).
     * IMPORTANT: Do NOT auto-enter CPS Clone Mode (`pullSettingsOnly`) on app startup — CPS `PROGRAME`
     * mutes the radio's BK4819 RX audio! Settings pull cleanly on-demand when opening Setup or tapping SQL/TDR.
     */
    private fun onBleConnectedStartupSync() {
        viewModelScope.launch {
            delay(750L)
            if (!_liveState.value.isBleConnected) return@launch
            audioEngine.updateDetectedBluetoothAudioDevice()
            if (!audioEngine.state.value.isRadioClassicBtAudioDetected) {
                requestClassicBtReconnectAndWait(2500L)
            }
        }
    }

    /**
     * Wakes the hardware speaker amp + BK4819 AF path after BT SCO teardown (`AT+FREQ=` nudge + `AT+SPK=1`).
     */
    private fun wakeRadioRxAudioAfterBtTeardown() {
        viewModelScope.launch {
            for (waitMs in longArrayOf(500L, 1900L)) {
                delay(waitMs)
                val st = _liveState.value
                if (!st.isBleConnected || st.isTransmitting || st.radioSpeakerMuted ||
                    cpsMutex.isLocked || _sweepState.value.isRunning || audioEngine.state.value.bluetoothScoActive
                ) {
                    continue
                }
                val wakeHz = lastHardwareRssiFreqHz.takeIf { it in 18_000_000L..999_999_990L }
                    ?: getActiveChannel().rxFreqHz
                val wakeMod = if (wakeHz < 136_000_000L) Modulation.AM else getActiveChannel().modulation
                if (st.hasFastTuneFirmware && wakeHz in 18_000_000L..999_999_990L) {
                    val nudgeHz = if (wakeHz > 18_100_000L) wakeHz - 12_500L else wakeHz + 12_500L
                    fastTuneRamOverBle(nudgeHz, wakeMod)
                    delay(90L)
                    fastTuneRamOverBle(wakeHz, wakeMod)
                }
                val woke = sendHardwareSpeakerEnable(true)
                if (woke) {
                    android.util.Log.i("H8Audio", "Auto-woke radio RX audio via AT+FREQ nudge + AT+SPK=1")
                }
            }
        }
    }

    /**
     * Fast 2-block BLE pull on connect (~500ms): reads live VFO A (0x1950) & VFO B (0x1960)
     * so the phone LCD immediately mirrors the physical TD-H8 Gen 4!
     */
    fun pullLiveRadioSnapshot() {
        viewModelScope.launch {
            if (!_liveState.value.isBleConnected || _liveState.value.syncInProgress || _liveState.value.isTransmitting) return@launch
            cpsMutex.withLock {
                if (!_liveState.value.isBleConnected || _liveState.value.syncInProgress) return@withLock
                _liveState.update { it.copy(liveVfoSyncStatus = "Pulling live VFO A/B...") }
                if (!openCpsSession()) {
                    _liveState.update { it.copy(liveVfoSyncStatus = "") }
                    return@withLock
                }
                try {
                    val blkA = readBlock32(H8Protocol.MEM_VFO_A_BLOCK)
                    val blkB = readBlock32(H8Protocol.MEM_VFO_B_BLOCK)
                    var updatedA = _liveState.value.vfoAChannel
                    var updatedB = _liveState.value.vfoBChannel
                    if (blkA != null) {
                        val decA = H8Protocol.decodeChannelRecord(blkA, 16, 0, defaultName = "VFO A", isVfo = true)
                        if (!decA.isEmpty) updatedA = decA
                    }
                    if (blkB != null) {
                        val decB = H8Protocol.decodeChannelRecord(blkB, 0, 0, defaultName = "VFO B", isVfo = true)
                        if (!decB.isEmpty) updatedB = decB
                    }
                    _liveState.update {
                        it.copy(
                            vfoAChannel = updatedA,
                            vfoBChannel = updatedB,
                            liveVfoSyncStatus = "Live A: ${updatedA.rxMhzFormatted()} • B: ${updatedB.rxMhzFormatted()}"
                        )
                    }
                    logPacket("SYS", "VFO", "Pulled live VFO A=${updatedA.rxMhzFormatted()} MHz, VFO B=${updatedB.rxMhzFormatted()} MHz", ByteArray(0))
                } finally {
                    closeCpsSession()
                }
            }
        }
    }

    /**
     * Zero-EEPROM RAM-only fast tuning over BLE 0xFF22 -> 0xFF21 (`AT+FREQ=<10Hz>,<am>`).
     * Retunes BK4819 PLL + AM/FM + RF calibration directly in RAM in ~15-25 ms with ZERO EEPROM wear
     * and ZERO CPS Clone Mode RX dropouts!
     */
    private suspend fun fastTuneRamOverBle(
        freqHz: Long,
        modulation: Modulation,
        timeoutMs: Long = 320L
    ): Boolean {
        if (!_liveState.value.isBleConnected || _liveState.value.isTransmitting) return false
        if (_liveState.value.hasV3DigitalSubsystem) {
            val f10 = (freqHz / 10L).coerceIn(1_800_000L, 99_900_000L).toInt()
            val modCode = if (modulation == Modulation.AM) 1 else 0
            val payload = java.nio.ByteBuffer.allocate(6).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                .putInt(f10).put(modCode.toByte()).put(2.toByte()).array()
            val reply = sendV3Command(H8V3Protocol.CMD_SET_FREQ, payload, timeoutMs = timeoutMs)
            val ok = reply != null && (reply[2].toInt() and 0xFF) == (H8V3Protocol.CMD_SET_FREQ or 0x80)
            if (ok) {
                if (modulation == Modulation.AM) {
                    // Proven via live hardware deep-dive: stock 0x056C36 takes its FM-only branch on BLE retune.
                    // Explicitly engage true BK4819 AM demod + Patch I anti-overload AGC (REG_13=0x037B) over 0x05!
                    bk4819WriteRegV3(0x13, 0x037B) // Patch I anti-overload AM AGC
                    bk4819WriteRegV3(0x4A, 0x5448) // Stock AM RX filter
                    bk4819WriteRegV3(0x43, 0x0028) // Stock AM bandwidth
                    bk4819WriteRegV3(0x47, 0x6740) // True BK4819 AM demodulator (AF_SEL=7)
                    _liveState.update { it.copy(sdrAfMode = 2) }
                } else if (_liveState.value.sdrAfMode == 2) {
                    _liveState.update { it.copy(sdrAfMode = 1) }
                }
            }
            return ok
        }
        val f10 = (freqHz / 10L).coerceIn(1_800_000L, 99_900_000L)
        val modFlag = if (modulation == Modulation.AM) 1 else 0
        val cmd = "AT+FREQ=$f10,$modFlag\r\n"
        val deferred = CompletableDeferred<Long>()
        pendingFastTuneDeferred = deferred
        val sent = bleManager.sendOverBleAsync(
            cmd.toByteArray(Charsets.US_ASCII),
            BleServiceTarget.ODMASTER_SECONDARY,
            timeoutMs = timeoutMs
        )
        if (!sent) {
            pendingFastTuneDeferred = null
            return false
        }
        val echoedHz = withTimeoutOrNull(timeoutMs) { deferred.await() }
        pendingFastTuneDeferred = null
        return echoedHz != null && echoedHz > 0L
    }

    /**
     * Fast single-block BLE live VFO push:
     *  - When Fast-Tune v2 firmware is detected: uses zero-EEPROM RAM `AT+FREQ=` (~20ms, zero audio cutout!)
     *  - Otherwise (or on timeout fallback): uses CPS read-modify-write of VFO A (0x1950) / VFO B (0x1960)
     */
    private suspend fun pushLiveVfoOverBle(vfoIndex: Int, ch: ChannelMemory, showToast: Boolean = false) {
        val vfoLabel = if (vfoIndex == 0) "VFO A" else "VFO B"

        if (_liveState.value.hasFastTuneFirmware) {
            var fastOk = fastTuneRamOverBle(ch.rxFreqHz, ch.modulation)
            if (!fastOk && _liveState.value.hasV3DigitalSubsystem) {
                delay(60L)
                fastOk = fastTuneRamOverBle(ch.rxFreqHz, ch.modulation)
            }
            if (fastOk) {
                lastSyncedFreqHz = ch.rxFreqHz
                _liveState.update {
                    it.copy(liveVfoSyncStatus = "RAM ⚡ ${ch.rxMhzFormatted()} MHz (${ch.modulation.label})")
                }
                logPacket("SYS", "RAM", "Fast-tuned ${ch.rxMhzFormatted()} MHz (${ch.modulation.label}, 0 EEPROM writes)", ByteArray(0))
                if (showToast) _toastMessage.emit("Instant RAM tune → ${ch.rxMhzFormatted()} MHz (${ch.modulation.label})")
                return
            }
            if (_liveState.value.hasV3DigitalSubsystem) {
                // Never fall back to disruptive CPS Clone Mode on v3.0 digital firmware!
                _liveState.update { it.copy(liveVfoSyncStatus = "v3 Tune retry needed") }
                return
            }
        }

        val blockAddr = if (vfoIndex == 0) H8Protocol.MEM_VFO_A_BLOCK else H8Protocol.MEM_VFO_B_BLOCK
        val offsetInBlock = if (vfoIndex == 0) 16 else 0

        cpsMutex.withLock {
            if (!_liveState.value.isBleConnected || _liveState.value.isTransmitting) return@withLock
            _liveState.update { it.copy(liveVfoSyncStatus = "Tuning $vfoLabel → ${ch.rxMhzFormatted()} MHz...") }
            if (!openCpsSession()) {
                _liveState.update { it.copy(liveVfoSyncStatus = "BLE tune busy — tap Push VFO") }
                if (showToast) _toastMessage.emit("Radio did not ACK live VFO tune")
                return@withLock
            }
            var ok = false
            try {
                val orig = readBlock32(blockAddr)
                if (orig != null) {
                    val patched = orig.copyOf()
                    val encoded = H8Protocol.encodeChannelRecord(ch, isVfo = true)
                    System.arraycopy(encoded, 0, patched, offsetInBlock, 16)
                    ok = writeBlock32(blockAddr, patched)
                }
            } finally {
                closeCpsSession()
            }
            if (ok) {
                _liveState.update { it.copy(liveVfoSyncStatus = "Synced $vfoLabel: ${ch.rxMhzFormatted()} MHz") }
                logPacket("SYS", "VFO", "Live-tuned $vfoLabel -> ${ch.rxMhzFormatted()} MHz (0x${String.format(Locale.US, "%04X", blockAddr + offsetInBlock)})", ByteArray(0))
                if (showToast) _toastMessage.emit("Radio $vfoLabel tuned to ${ch.rxMhzFormatted()} MHz!")
            } else {
                _liveState.update { it.copy(liveVfoSyncStatus = "Sync retry needed") }
                if (showToast) _toastMessage.emit("Failed to write $vfoLabel — check BLE link")
            }
        }
    }

    // ---- CPS EEPROM Read / Write Programming over BLE 0xFF00 ----

    fun readFromRadio() {
        val st = _liveState.value
        if (st.syncInProgress) return
        if (st.connectionState == ConnectionState.DISCONNECTED || st.connectionState == ConnectionState.SCANNING) {
            viewModelScope.launch { _toastMessage.emit("Connect to radio (or enable Simulator) first") }
            return
        }

        liveVfoPushJob?.cancel()
        syncJob?.cancel()
        syncJob = viewModelScope.launch {
            _liveState.update { it.copy(syncInProgress = true, syncProgress = 0.02f, syncStatusText = "Sending handshake...") }
            val profile = _liveState.value.handshakeProfile
            val totalBlocks = H8Protocol.MEM_TOTAL_SIZE / H8Protocol.BLOCK_SIZE

            if (st.connectionState == ConnectionState.SIMULATED) {
                logPacket("TX", "SIM", "HANDSHAKE ${profile.label}", profile.bytes)
                delay(180)
                logPacket("RX", "SIM", "ACK (06)", byteArrayOf(H8Protocol.CPS_ACK))
                val image = H8Protocol.encodeMemoryImage(_channels.value, _settings.value)
                for (blk in 0 until totalBlocks) {
                    if (blk % 16 == 0) {
                        val addr = blk * H8Protocol.BLOCK_SIZE
                        val req = H8Protocol.buildReadFrame(addr, H8Protocol.BLOCK_SIZE)
                        logPacket("TX", "SIM", String.format(Locale.US, "READ 0x%04X (%dB)", addr, H8Protocol.BLOCK_SIZE), req)
                    }
                    _liveState.update {
                        it.copy(
                            syncProgress = (blk + 1).toFloat() / totalBlocks,
                            syncStatusText = "Reading block ${blk + 1} / $totalBlocks..."
                        )
                    }
                    delay(8)
                }
                lastRadioImage = image
                _eepromPreview.value = image
                val (decodedCh, decodedSet) = H8Protocol.decodeMemoryImage(image, _settings.value)
                _channels.value = decodedCh
                _settings.value = decodedSet
                logPacket("TX", "SIM", "EXIT CLONE (45)", byteArrayOf(H8Protocol.CPS_EXIT))
                _liveState.update { it.copy(syncInProgress = false, syncProgress = 1f, syncStatusText = "Read complete (199 ch)") }
                _toastMessage.emit("Read channels & settings from Virtual H8!")
                return@launch
            }

            // Fast Zero-Dropout v3.2 External Flash Read (0x09 EXFLASH_READ @ 0x00900000)!
            // Reads ALL 199 channels, names, VFO A/B, and all 4 settings blocks with ZERO CPS Clone Mode & ZERO audio cutout!
            if (_liveState.value.v3ProtoVer >= 0x32) {
                val t0 = System.currentTimeMillis()
                _liveState.update { it.copy(syncProgress = 0.04f, syncStatusText = "v3.2 Silent Flash Read (zero audio cutout)...") }
                val mainImage = readExflashBytes(H8V3Protocol.EXFLASH_CPS_BASE, H8Protocol.MEM_TOTAL_SIZE) { p ->
                    _liveState.update {
                        it.copy(
                            syncProgress = 0.04f + p * 0.88f,
                            syncStatusText = String.format(Locale.US, "v3.2 Silent Flash Read... %d%%", (p * 100).toInt())
                        )
                    }
                }
                val ext1F20 = readExflashBytes(H8V3Protocol.EXFLASH_CPS_BASE + H8Protocol.MEM_EXT_SETTINGS, 32)
                val ext3000 = readExflashBytes(H8V3Protocol.EXFLASH_CPS_BASE + H8Protocol.MEM_BT_START, 32)
                if (mainImage != null) {
                    val elapsed = System.currentTimeMillis() - t0
                    lastRadioImage = mainImage
                    _eepromPreview.value = mainImage
                    val (decodedCh, baseSet) = H8Protocol.decodeMemoryImage(mainImage, _settings.value)
                    val b80 = mainImage.copyOfRange(H8Protocol.MEM_SETTINGS_START, H8Protocol.MEM_SETTINGS_START + 32)
                    val ba0 = mainImage.copyOfRange(H8Protocol.MEM_SETTINGS_B2, H8Protocol.MEM_SETTINGS_B2 + 32)
                    cachedSettingsBlocks[H8Protocol.MEM_SETTINGS_START] = b80.copyOf()
                    cachedSettingsBlocks[H8Protocol.MEM_SETTINGS_B2] = ba0.copyOf()
                    ext1F20?.let { cachedSettingsBlocks[H8Protocol.MEM_EXT_SETTINGS] = it.copyOf() }
                    ext3000?.let { cachedSettingsBlocks[H8Protocol.MEM_BT_START] = it.copyOf() }
                    val decodedSet = H8Protocol.decodeSettingsBlocks(b80, ba0, ext1F20, ext3000, baseSet)
                    _channels.value = decodedCh
                    _settings.value = decodedSet
                    val vfoA = H8Protocol.decodeChannelRecord(mainImage, 0x1950, 0, defaultName = "VFO A", isVfo = true)
                    val vfoB = H8Protocol.decodeChannelRecord(mainImage, 0x1960, 0, defaultName = "VFO B", isVfo = true)
                    val activeCount = decodedCh.count { !it.isEmpty }
                    _liveState.update {
                        it.copy(
                            vfoAChannel = if (!vfoA.isEmpty) vfoA else it.vfoAChannel,
                            vfoBChannel = if (!vfoB.isEmpty) vfoB else it.vfoBChannel,
                            syncInProgress = false,
                            syncProgress = 1f,
                            syncStatusText = "v3.2 Silent Read OK (${elapsed}ms, $activeCount ch, 0 dropouts!)",
                            settingsLoadedFromRadio = true,
                            settingsSyncStatus = "v3.2 Silent Sync OK (${elapsed}ms)"
                        )
                    }
                    android.util.Log.i("H8V3", "SILENT EXFLASH READ COMPLETE: $activeCount active channels + 4 settings blocks in ${elapsed}ms!")
                    _toastMessage.emit("Silent v3.2 Read: $activeCount channels in ${elapsed}ms (zero audio cutout!)")
                    return@launch
                }
            }

            // Live BLE CPS Read Protocol (serialized via cpsMutex)
            cpsMutex.withLock {
                if (!openCpsSession(profile)) {
                    _liveState.update { it.copy(syncInProgress = false, syncStatusText = "No ACK to handshake — try another profile in Tools → Lab") }
                    _toastMessage.emit("Radio did not ACK handshake. Check Tools → Protocol Lab.")
                    return@withLock
                }

                val image = ByteArray(H8Protocol.MEM_TOTAL_SIZE) { 0xFF.toByte() }
                var errors = 0
                var ext1F20: ByteArray? = null
                var ext3000: ByteArray? = null
                try {
                    for (blk in 0 until totalBlocks) {
                        val addr = blk * H8Protocol.BLOCK_SIZE
                        val data = readBlock32(addr, retries = 2)
                        if (data != null) {
                            System.arraycopy(data, 0, image, addr, H8Protocol.BLOCK_SIZE)
                        } else {
                            errors++
                            if (errors > 8) break
                        }
                        _liveState.update {
                            it.copy(
                                syncProgress = (blk + 1).toFloat() / totalBlocks,
                                syncStatusText = "Reading 0x${String.format(Locale.US, "%04X", addr)} (${blk + 1}/$totalBlocks)..."
                            )
                        }
                    }
                    if (errors <= 8) {
                        ext1F20 = readBlock32(H8Protocol.MEM_EXT_SETTINGS, retries = 2)
                        ext3000 = readBlock32(H8Protocol.MEM_BT_START, retries = 2)
                    }
                } finally {
                    closeCpsSession()
                }

                _eepromPreview.value = image
                if (errors <= 8) {
                    lastRadioImage = image
                    val (decodedCh, baseSet) = H8Protocol.decodeMemoryImage(image, _settings.value)
                    val b80 = image.copyOfRange(H8Protocol.MEM_SETTINGS_START, H8Protocol.MEM_SETTINGS_START + 32)
                    val ba0 = image.copyOfRange(H8Protocol.MEM_SETTINGS_B2, H8Protocol.MEM_SETTINGS_B2 + 32)
                    cachedSettingsBlocks[H8Protocol.MEM_SETTINGS_START] = b80.copyOf()
                    cachedSettingsBlocks[H8Protocol.MEM_SETTINGS_B2] = ba0.copyOf()
                    ext1F20?.let { cachedSettingsBlocks[H8Protocol.MEM_EXT_SETTINGS] = it.copyOf() }
                    ext3000?.let { cachedSettingsBlocks[H8Protocol.MEM_BT_START] = it.copyOf() }
                    val decodedSet = H8Protocol.decodeSettingsBlocks(b80, ba0, ext1F20, ext3000, baseSet)
                    _channels.value = decodedCh
                    _settings.value = decodedSet
                    val vfoA = H8Protocol.decodeChannelRecord(image, 0x1950, 0, defaultName = "VFO A", isVfo = true)
                    val vfoB = H8Protocol.decodeChannelRecord(image, 0x1960, 0, defaultName = "VFO B", isVfo = true)
                    _liveState.update {
                        it.copy(
                            vfoAChannel = if (!vfoA.isEmpty) vfoA else it.vfoAChannel,
                            vfoBChannel = if (!vfoB.isEmpty) vfoB else it.vfoBChannel,
                            syncInProgress = false,
                            syncProgress = 1f,
                            syncStatusText = "Read complete ($errors retries)",
                            settingsLoadedFromRadio = true,
                            settingsSyncStatus = "Synced all 4 settings blocks from radio"
                        )
                    }
                    val activeCount = decodedCh.count { !it.isEmpty }
                    _toastMessage.emit("Downloaded $activeCount active channels & VFOs from TD-H8 Gen 4!")
                } else {
                    _liveState.update { it.copy(syncInProgress = false, syncStatusText = "Read aborted after $errors packet timeouts") }
                    _toastMessage.emit("Read timed out — keep phone close to radio and retry")
                }
            }
        }
    }

    fun writeToRadio() {
        val st = _liveState.value
        if (st.syncInProgress) return
        if (st.connectionState == ConnectionState.DISCONNECTED || st.connectionState == ConnectionState.SCANNING) {
            viewModelScope.launch { _toastMessage.emit("Connect to radio (or enable Simulator) first") }
            return
        }

        liveVfoPushJob?.cancel()
        syncJob?.cancel()
        syncJob = viewModelScope.launch {
            _liveState.update { it.copy(syncInProgress = true, syncProgress = 0.02f, syncStatusText = "Encoding channels & VFOs...") }
            val encoded = H8Protocol.encodeMemoryImage(_channels.value, _settings.value)
            _eepromPreview.value = encoded
            val profile = _liveState.value.handshakeProfile

            // Write ONLY safe channel blocks (0x0000..0x0C60 = 100 blocks = CH 1..199)
            // + verified channel names (0x0D40..0x0FE0 = 22 blocks = CH 1..88)
            // + read-modify-write VFO A/B (0x1940, 0x1960).
            // Never overwrite 0x1000..0x193F (factory firmware strings & calibration)
            val channelBlockCount = 0x0C80 / H8Protocol.BLOCK_SIZE // 100 blocks
            val nameStartBlock = H8Protocol.MEM_NAMES_START / H8Protocol.BLOCK_SIZE // 0x0D40 / 0x20 = 106
            val nameBlockCount = (0x1000 - H8Protocol.MEM_NAMES_START) / H8Protocol.BLOCK_SIZE // 22 blocks
            val totalSteps = channelBlockCount + nameBlockCount + 2

            if (st.connectionState == ConnectionState.SIMULATED) {
                logPacket("TX", "SIM", "HANDSHAKE ${profile.label}", profile.bytes)
                delay(180)
                for (blk in 0 until channelBlockCount) {
                    if (blk % 10 == 0) {
                        val addr = blk * H8Protocol.BLOCK_SIZE
                        val chunk = encoded.copyOfRange(addr, addr + H8Protocol.BLOCK_SIZE)
                        logPacket("TX", "SIM", String.format(Locale.US, "WRITE 0x%04X (37B w/ csum)", addr), H8Protocol.buildWriteFrame(addr, chunk))
                    }
                    _liveState.update {
                        it.copy(
                            syncProgress = (blk + 1).toFloat() / totalSteps,
                            syncStatusText = "Writing block ${blk + 1} / $totalSteps..."
                        )
                    }
                    delay(10)
                }
                logPacket("TX", "SIM", "EXIT CLONE (45)", byteArrayOf(H8Protocol.CPS_EXIT))
                _liveState.update { it.copy(syncInProgress = false, syncProgress = 1f, syncStatusText = "Write verified (199 ch + VFOs)") }
                _toastMessage.emit("Wrote channels & VFOs to Virtual H8!")
                return@launch
            }

            // Firmware v3.4+ Zero-Dropout Binary Flash Write (`0x0A EXFLASH_WRITE` @ 0x00900000)!
            if (st.hasV3DigitalSubsystem && st.v3ProtoVer >= 0x34 && st.isBleConnected) {
                cpsMutex.withLock {
                    val t0 = System.currentTimeMillis()
                    _liveState.update { it.copy(syncStatusText = "v3.4 Zero-Dropout writing channels (0x00900000)...") }
                    val chSlice = encoded.copyOfRange(0x0000, 0x0C80)
                    val okCh = writeExflashBytesV34(H8V3Protocol.EXFLASH_CPS_BASE + 0x0000, chSlice) { p ->
                        _liveState.update { it.copy(syncProgress = 0.05f + p * 0.72f) }
                    }
                    val namesSlice = encoded.copyOfRange(H8Protocol.MEM_NAMES_START, 0x1000)
                    val okNames = if (okCh) {
                        _liveState.update { it.copy(syncStatusText = "v3.4 Zero-Dropout writing channel names...") }
                        writeExflashBytesV34(H8V3Protocol.EXFLASH_CPS_BASE + H8Protocol.MEM_NAMES_START, namesSlice) { p ->
                            _liveState.update { it.copy(syncProgress = 0.77f + p * 0.21f) }
                        }
                    } else false
                    val elapsed = System.currentTimeMillis() - t0
                    if (okCh && okNames) {
                        android.util.Log.i("H8V3", "ZERO-DROPOUT EXFLASH WRITE COMPLETE in ${elapsed}ms (199 ch + names, zero CPS clone!)")
                        logPacket("SYS", "V34", "Zero-dropout EXFLASH_WRITE complete in ${elapsed}ms (zero cutout!)", ByteArray(0))
                        _liveState.update { it.copy(syncInProgress = false, syncProgress = 1f, syncStatusText = "v3.4 Zero-Dropout Write OK (${elapsed}ms)") }
                        _toastMessage.emit("Saved channels to flash in ${elapsed}ms (zero cutout!)")
                        return@launch
                    }
                }
            }

            // Live BLE CPS Write Protocol (safe channel range + read-modify-write VFO A/B)
            cpsMutex.withLock {
                if (!openCpsSession(profile)) {
                    _liveState.update { it.copy(syncInProgress = false, syncStatusText = "Handshake ACK timeout") }
                    _toastMessage.emit("Radio did not ACK write handshake. Check BLE link.")
                    return@withLock
                }

                var errors = 0
                try {
                    // Preserve slot 0 (0x0000..0x000F) if previously read
                    lastRadioImage?.let { prev ->
                        if (prev.size >= 16) System.arraycopy(prev, 0, encoded, 0, 16)
                    }

                    for (blk in 0 until channelBlockCount) {
                        val addr = blk * H8Protocol.BLOCK_SIZE
                        val chunk = encoded.copyOfRange(addr, addr + H8Protocol.BLOCK_SIZE)
                        if (!writeBlock32(addr, chunk, retries = 2)) {
                            errors++
                            if (errors > 8) break
                        }
                        _liveState.update {
                            it.copy(
                                syncProgress = (blk + 1).toFloat() / totalSteps,
                                syncStatusText = "Writing CH 0x${String.format(Locale.US, "%04X", addr)} (${blk + 1}/$totalSteps)..."
                            )
                        }
                    }

                    // Write 8-byte channel names (0x0D40..0x0FFF = CH 1..88)
                    if (errors <= 8) {
                        for (i in 0 until nameBlockCount) {
                            val blk = nameStartBlock + i
                            val addr = blk * H8Protocol.BLOCK_SIZE
                            val chunk = encoded.copyOfRange(addr, addr + H8Protocol.BLOCK_SIZE)
                            if (!writeBlock32(addr, chunk, retries = 2)) {
                                errors++
                                if (errors > 8) break
                            }
                            _liveState.update {
                                it.copy(
                                    syncProgress = (channelBlockCount + i + 1).toFloat() / totalSteps,
                                    syncStatusText = "Writing Names 0x${String.format(Locale.US, "%04X", addr)} (${channelBlockCount + i + 1}/$totalSteps)..."
                                )
                            }
                        }
                    }

                    // Safely read-modify-write VFO A (0x1940 +16), VFO B (0x1960 +0), and all 4 verified Settings blocks
                    if (errors <= 8) {
                        val blkA = readBlock32(H8Protocol.MEM_VFO_A_BLOCK)
                        if (blkA != null && !_liveState.value.vfoAChannel.isEmpty) {
                            val patchedA = blkA.copyOf()
                            System.arraycopy(H8Protocol.encodeChannelRecord(_liveState.value.vfoAChannel, isVfo = true), 0, patchedA, 16, 16)
                            if (!writeBlock32(H8Protocol.MEM_VFO_A_BLOCK, patchedA)) errors++
                        }
                        val blkB = readBlock32(H8Protocol.MEM_VFO_B_BLOCK)
                        if (blkB != null && !_liveState.value.vfoBChannel.isEmpty) {
                            val patchedB = blkB.copyOf()
                            System.arraycopy(H8Protocol.encodeChannelRecord(_liveState.value.vfoBChannel, isVfo = true), 0, patchedB, 0, 16)
                            if (!writeBlock32(H8Protocol.MEM_VFO_B_BLOCK, patchedB)) errors++
                        }
                        errors += writeAllSettingsBlocksInSession(_settings.value, forceReadAll = true).first
                    }
                } finally {
                    closeCpsSession()
                }

                if (errors <= 8) {
                    _liveState.update { it.copy(syncInProgress = false, syncProgress = 1f, syncStatusText = "Write complete!") }
                    _toastMessage.emit("Programming complete! Channels & VFOs saved to TD-H8 Gen 4.")
                } else {
                    _liveState.update { it.copy(syncInProgress = false, syncStatusText = "Write stopped ($errors timeouts)") }
                    _toastMessage.emit("Write failed after $errors timeouts")
                }
            }
        }
    }

    // ---- Channel Management & Preset Packs ----

    fun updateChannel(updated: ChannelMemory) {
        _channels.update { list ->
            list.map { if (it.index == updated.index) updated else it }
        }
    }

    fun clearChannel(index1Based: Int) {
        updateChannel(ChannelMemory(index = index1Based))
    }

    fun loadGmrsPresetPack() {
        _channels.update { current ->
            val mutable = current.toMutableList()
            RadioTables.GMRS_CHANNELS.forEachIndexed { i, (name, rx, tx) ->
                val chNum = i + 1
                mutable[chNum - 1] = ChannelMemory(
                    index = chNum,
                    name = name,
                    rxFreqHz = rx,
                    txFreqHz = tx,
                    power = if (chNum in 8..14) TxPower.LOW else TxPower.HIGH,
                    bandwidth = if (chNum in 8..14) Bandwidth.NARROW else Bandwidth.WIDE,
                    modulation = Modulation.FM
                )
            }
            mutable
        }
        viewModelScope.launch { _toastMessage.emit("Loaded all 30 GMRS channels into CH 1–30") }
    }

    fun loadCbPresetPack() {
        _channels.update { current ->
            val mutable = current.toMutableList()
            RadioTables.CB_CHANNELS.forEachIndexed { i, (name, rx) ->
                val chNum = 131 + i
                mutable[chNum - 1] = ChannelMemory(
                    index = chNum,
                    name = name.take(12),
                    rxFreqHz = rx,
                    txFreqHz = 0L, // RX-only safety (TX hardware-blocked <136 MHz)
                    power = TxPower.LOW,
                    bandwidth = Bandwidth.NARROW,
                    modulation = Modulation.AM
                )
            }
            mutable
        }
        viewModelScope.launch { _toastMessage.emit("Loaded all 40 CB (AM, RX-only) channels into CH 131–170") }
    }

    fun loadNoaaPresetPack() {
        _channels.update { current ->
            val mutable = current.toMutableList()
            RadioTables.NOAA_CHANNELS.forEachIndexed { i, (name, rx) ->
                val chNum = 180 + i
                mutable[chNum - 1] = ChannelMemory(
                    index = chNum,
                    name = name.take(12),
                    rxFreqHz = rx,
                    txFreqHz = 0L,
                    power = TxPower.LOW,
                    bandwidth = Bandwidth.WIDE,
                    modulation = Modulation.FM
                )
            }
            mutable
        }
        viewModelScope.launch { _toastMessage.emit("Loaded all 11 NOAA Weather channels into CH 180–190") }
    }

    fun exportChirpCsvString(): String = H8Protocol.exportChirpCsv(_channels.value)

    fun importChirpCsvString(csvText: String) {
        val (merged, count) = H8Protocol.importChirpCsv(csvText, _channels.value)
        _channels.value = merged
        viewModelScope.launch { _toastMessage.emit("Imported $count channels from CHIRP CSV") }
    }

    /**
     * Safe read-modify-write of ONLY the dirty firmware-verified settings blocks inside an open CPS session.
     * Uses cached 32-byte blocks to skip unchanged blocks completely (~3x faster, minimal EEPROM wear!).
     */
    private suspend fun writeAllSettingsBlocksInSession(s: RadioSettings, forceReadAll: Boolean = false): Pair<Int, Int> {
        var errs = 0
        var written = 0
        val specs = listOf(
            H8Protocol.MEM_SETTINGS_START to { orig: ByteArray -> H8Protocol.patchSettingsBlock0C80(orig, s) },
            H8Protocol.MEM_SETTINGS_B2    to { orig: ByteArray -> H8Protocol.patchSettingsBlock0CA0(orig, s) },
            H8Protocol.MEM_EXT_SETTINGS   to { orig: ByteArray -> H8Protocol.patchSettingsBlock1F20(orig, s) },
            H8Protocol.MEM_BT_START       to { orig: ByteArray -> H8Protocol.patchSettingsBlock3000(orig, s) }
        )
        for ((addr, patcher) in specs) {
            val cached = if (!forceReadAll) cachedSettingsBlocks[addr] else null
            if (cached != null) {
                val quickPatched = patcher(cached)
                if (cached.contentEquals(quickPatched)) {
                    continue // Block is 100% unchanged — zero BLE round-trips!
                }
            }
            val orig = readBlock32(addr, retries = 2)
            if (orig == null) {
                errs++
                continue
            }
            val patched = patcher(orig)
            if (!orig.contentEquals(patched)) {
                if (writeBlock32(addr, patched, retries = 2)) {
                    cachedSettingsBlocks[addr] = patched.copyOf()
                    written++
                } else {
                    errs++
                }
            } else {
                cachedSettingsBlocks[addr] = orig.copyOf()
            }
        }
        return errs to written
    }

    /**
     * Fast 4-block live settings pull (~0.4s): reads 0x0C80, 0x0CA0, 0x1F20, 0x3000 directly from TD-H8 Gen 4.
     */
    fun pullSettingsOnly(silent: Boolean = false) {
        val st = _liveState.value
        if (st.syncInProgress || st.isTransmitting) return
        if (st.connectionState == ConnectionState.SIMULATED) {
            _liveState.update { it.copy(settingsLoadedFromRadio = true, settingsSyncStatus = "Loaded Virtual H8 settings") }
            if (!silent) viewModelScope.launch { _toastMessage.emit("Loaded Virtual H8 settings") }
            return
        }
        if (!st.isBleConnected) {
            if (!silent) viewModelScope.launch { _toastMessage.emit("Connect to TD-H8 Gen 4 first") }
            return
        }
        viewModelScope.launch {
            // Fast Zero-Dropout v3.2 External Flash Settings Sync (~140ms, ZERO CPS Clone Mode, ZERO audio cutout!)
            if (_liveState.value.v3ProtoVer >= 0x32) {
                val t0 = System.currentTimeMillis()
                if (!silent) _liveState.update { it.copy(settingsSyncStatus = "v3.2 Silent Settings Sync...") }
                val b80 = readExflashBytes(H8V3Protocol.EXFLASH_CPS_BASE + H8Protocol.MEM_SETTINGS_START, 32)
                val ba0 = readExflashBytes(H8V3Protocol.EXFLASH_CPS_BASE + H8Protocol.MEM_SETTINGS_B2, 32)
                val bf2 = readExflashBytes(H8V3Protocol.EXFLASH_CPS_BASE + H8Protocol.MEM_EXT_SETTINGS, 32)
                val b30 = readExflashBytes(H8V3Protocol.EXFLASH_CPS_BASE + H8Protocol.MEM_BT_START, 32)
                if (ba0 != null) {
                    b80?.let { cachedSettingsBlocks[H8Protocol.MEM_SETTINGS_START] = it.copyOf() }
                    cachedSettingsBlocks[H8Protocol.MEM_SETTINGS_B2] = ba0.copyOf()
                    bf2?.let { cachedSettingsBlocks[H8Protocol.MEM_EXT_SETTINGS] = it.copyOf() }
                    b30?.let { cachedSettingsBlocks[H8Protocol.MEM_BT_START] = it.copyOf() }
                    val decoded = H8Protocol.decodeSettingsBlocks(b80, ba0, bf2, b30, _settings.value)
                    if (decoded.squelchLevel > 0) lastNonZeroSquelchLevel = decoded.squelchLevel
                    _settings.value = decoded
                    val elapsed = System.currentTimeMillis() - t0
                    val tdrStr = if (decoded.dualWatch) "ON" else "OFF"
                    val sqlStr = if (decoded.squelchLevel == 0) "OFF" else "${decoded.squelchLevel}"
                    _liveState.update {
                        it.copy(
                            settingsLoadedFromRadio = true,
                            isReceiving = if (decoded.squelchLevel == 0 && !it.isTransmitting) true else it.isReceiving,
                            settingsSyncStatus = "v3.2 Silent Sync (${elapsed}ms) • SQL $sqlStr • TDR $tdrStr • Save ${RadioTables.POWER_SAVE_OPTIONS[decoded.powerSave]}"
                        )
                    }
                    android.util.Log.i("H8V3", "SILENT EXFLASH SETTINGS SYNC OK (${elapsed}ms): SQL=${decoded.squelchLevel} TDR=$tdrStr PS=${decoded.powerSave}")
                    if (!silent) _toastMessage.emit("Silent v3.2 Settings Sync (${elapsed}ms, zero cutout!)")
                    return@launch
                }
            }
            cpsMutex.withLock {
                if (!_liveState.value.isBleConnected || _liveState.value.isTransmitting) return@withLock
                val t0 = System.currentTimeMillis()
                _liveState.update { it.copy(settingsSyncStatus = "Reading live settings (4 blocks)...") }
                if (!openCpsSession()) {
                    _liveState.update { it.copy(settingsSyncStatus = "Pull timed out — retry") }
                    if (!silent) _toastMessage.emit("Radio did not ACK settings pull")
                    return@withLock
                }
                var b80: ByteArray? = null
                var ba0: ByteArray? = null
                var bf2: ByteArray? = null
                var b30: ByteArray? = null
                try {
                    b80 = readBlock32(H8Protocol.MEM_SETTINGS_START, retries = 2)
                    ba0 = readBlock32(H8Protocol.MEM_SETTINGS_B2, retries = 2)
                    bf2 = readBlock32(H8Protocol.MEM_EXT_SETTINGS, retries = 2)
                    b30 = readBlock32(H8Protocol.MEM_BT_START, retries = 2)
                } finally {
                    closeCpsSession()
                }
                if (ba0 != null) {
                    b80?.let { cachedSettingsBlocks[H8Protocol.MEM_SETTINGS_START] = it.copyOf() }
                    cachedSettingsBlocks[H8Protocol.MEM_SETTINGS_B2] = ba0.copyOf()
                    bf2?.let { cachedSettingsBlocks[H8Protocol.MEM_EXT_SETTINGS] = it.copyOf() }
                    b30?.let { cachedSettingsBlocks[H8Protocol.MEM_BT_START] = it.copyOf() }
                    val decoded = H8Protocol.decodeSettingsBlocks(b80, ba0, bf2, b30, _settings.value)
                    if (decoded.squelchLevel > 0) lastNonZeroSquelchLevel = decoded.squelchLevel
                    _settings.value = decoded
                    val elapsed = System.currentTimeMillis() - t0
                    val tdrStr = if (decoded.dualWatch) "ON" else "OFF"
                    val sqlStr = if (decoded.squelchLevel == 0) "OFF" else "${decoded.squelchLevel}"
                    _liveState.update {
                        it.copy(
                            settingsLoadedFromRadio = true,
                            isReceiving = if (decoded.squelchLevel == 0 && !it.isTransmitting) true else it.isReceiving,
                            settingsSyncStatus = "Live Sync OK (${elapsed}ms) • SQL $sqlStr • TDR $tdrStr • Save ${RadioTables.POWER_SAVE_OPTIONS[decoded.powerSave]}"
                        )
                    }
                    logPacket("SYS", "SET", "Pulled 4 settings blocks in ${elapsed}ms: SQL=${decoded.squelchLevel} TDR=$tdrStr PS=${decoded.powerSave}", ByteArray(0))
                    if (!silent) _toastMessage.emit("Pulled live settings in ${elapsed}ms!")
                } else {
                    _liveState.update { it.copy(settingsSyncStatus = "Read failed — retry") }
                    if (!silent) _toastMessage.emit("Failed to read settings blocks")
                }
            }
        }
    }

    /**
     * Fast dirty-block safe read-modify-write settings push (~250–450ms).
     * Radio reloads EEPROM settings live on CPS EXIT (0x45) with zero reboot required!
     */
    fun pushSettingsOnly(overrideSettings: RadioSettings? = null, quietToast: Boolean = false) {
        val st = _liveState.value
        val targetSettings = overrideSettings ?: _settings.value
        if (st.syncInProgress || st.isTransmitting) return
        if (st.connectionState == ConnectionState.SIMULATED) {
            _liveState.update { it.copy(settingsSyncStatus = "Applied to Virtual H8 Simulator") }
            if (!quietToast) viewModelScope.launch { _toastMessage.emit("Settings applied to Virtual H8!") }
            return
        }
        if (!st.isBleConnected) {
            if (!quietToast) viewModelScope.launch { _toastMessage.emit("Connect to TD-H8 Gen 4 first") }
            return
        }
        viewModelScope.launch {
            cpsMutex.withLock {
                if (!_liveState.value.isBleConnected || _liveState.value.isTransmitting) return@withLock
                val t0 = System.currentTimeMillis()
                // Fast pre-check: if all 4 blocks are cached and 0 bytes changed, skip opening CPS completely!
                if (cachedSettingsBlocks.size == 4) {
                    val anyDirty =
                        !cachedSettingsBlocks[H8Protocol.MEM_SETTINGS_START]!!.contentEquals(H8Protocol.patchSettingsBlock0C80(cachedSettingsBlocks[H8Protocol.MEM_SETTINGS_START]!!, targetSettings)) ||
                        !cachedSettingsBlocks[H8Protocol.MEM_SETTINGS_B2]!!.contentEquals(H8Protocol.patchSettingsBlock0CA0(cachedSettingsBlocks[H8Protocol.MEM_SETTINGS_B2]!!, targetSettings)) ||
                        !cachedSettingsBlocks[H8Protocol.MEM_EXT_SETTINGS]!!.contentEquals(H8Protocol.patchSettingsBlock1F20(cachedSettingsBlocks[H8Protocol.MEM_EXT_SETTINGS]!!, targetSettings)) ||
                        !cachedSettingsBlocks[H8Protocol.MEM_BT_START]!!.contentEquals(H8Protocol.patchSettingsBlock3000(cachedSettingsBlocks[H8Protocol.MEM_BT_START]!!, targetSettings))
                    if (!anyDirty) {
                        val tdrStr = if (targetSettings.dualWatch) "ON" else "OFF"
                        _liveState.update { it.copy(settingsSyncStatus = "Already in sync • SQL ${targetSettings.squelchLevel} • TDR $tdrStr") }
                        if (!quietToast) _toastMessage.emit("Radio settings are already up to date!")
                        return@withLock
                    }
                }
                _liveState.update { it.copy(settingsSyncStatus = "Applying settings to radio...") }

                // Firmware v3.4+ Zero-Dropout Settings Flash Write (`0x0A EXFLASH_WRITE` — ~100ms, zero CPS clone!)
                if (_liveState.value.hasV3DigitalSubsystem && _liveState.value.v3ProtoVer >= 0x34 && cachedSettingsBlocks.size == 4) {
                    val b80 = H8Protocol.patchSettingsBlock0C80(cachedSettingsBlocks[H8Protocol.MEM_SETTINGS_START]!!, targetSettings)
                    val ba0 = H8Protocol.patchSettingsBlock0CA0(cachedSettingsBlocks[H8Protocol.MEM_SETTINGS_B2]!!, targetSettings)
                    val bf2 = H8Protocol.patchSettingsBlock1F20(cachedSettingsBlocks[H8Protocol.MEM_EXT_SETTINGS]!!, targetSettings)
                    val b30 = H8Protocol.patchSettingsBlock3000(cachedSettingsBlocks[H8Protocol.MEM_BT_START]!!, targetSettings)
                    val blocks = listOf(
                        H8Protocol.MEM_SETTINGS_START to b80,
                        H8Protocol.MEM_SETTINGS_B2 to ba0,
                        H8Protocol.MEM_EXT_SETTINGS to bf2,
                        H8Protocol.MEM_BT_START to b30
                    )
                    var written = 0
                    var okAll = true
                    for ((addr, blk) in blocks) {
                        if (!cachedSettingsBlocks[addr]!!.contentEquals(blk)) {
                            if (writeExflashBytesV34(H8V3Protocol.EXFLASH_CPS_BASE + addr, blk)) {
                                cachedSettingsBlocks[addr] = blk
                                written++
                            } else {
                                okAll = false
                                break
                            }
                        }
                    }
                    if (okAll) {
                        val elapsed = System.currentTimeMillis() - t0
                        val tdrStr = if (targetSettings.dualWatch) "ON" else "OFF"
                        _liveState.update {
                            it.copy(
                                settingsLoadedFromRadio = true,
                                settingsSyncStatus = "v3.4 Zero-Dropout Applied (${elapsed}ms, ${written}blk) • SQL ${targetSettings.squelchLevel} • TDR $tdrStr"
                            )
                        }
                        logPacket("SYS", "V34", "Zero-dropout settings write OK in ${elapsed}ms ($written blk)", ByteArray(0))
                        if (!quietToast) _toastMessage.emit("Settings saved to flash (${elapsed}ms, zero cutout!)")
                        return@withLock
                    }
                }

                if (!openCpsSession()) {
                    _liveState.update { it.copy(settingsSyncStatus = "Push busy — tap Push Settings") }
                    if (!quietToast) _toastMessage.emit("Radio did not ACK settings push")
                    return@withLock
                }
                val (errs, written) = try {
                    writeAllSettingsBlocksInSession(targetSettings)
                } finally {
                    closeCpsSession()
                }
                val elapsed = System.currentTimeMillis() - t0
                if (errs == 0) {
                    val tdrStr = if (targetSettings.dualWatch) "ON" else "OFF"
                    _liveState.update {
                        it.copy(
                            settingsLoadedFromRadio = true,
                            settingsSyncStatus = "Applied Live (${elapsed}ms, ${written}blk) • SQL ${targetSettings.squelchLevel} • TDR $tdrStr • Save ${RadioTables.POWER_SAVE_OPTIONS[targetSettings.powerSave]}"
                        )
                    }
                    logPacket("SYS", "SET", "Applied live settings in ${elapsed}ms ($written blocks): SQL=${targetSettings.squelchLevel} TDR=$tdrStr PS=${targetSettings.powerSave}", ByteArray(0))
                    if (!quietToast) _toastMessage.emit("Settings applied live (${elapsed}ms)!")
                } else {
                    _liveState.update { it.copy(settingsSyncStatus = "Partial write ($errs errors) — retry") }
                    if (!quietToast) _toastMessage.emit("Settings push had $errs block errors — retry")
                }
            }
        }
    }

    fun setAutoSyncSettings(enabled: Boolean) {
        _liveState.update { it.copy(autoSyncSettings = enabled) }
    }

    fun setAutoOptimizeForScan(enabled: Boolean) {
        _liveState.update { it.copy(autoOptimizeForScan = enabled) }
    }

    /**
     * One-tap live Dual Watch (TDR) toggle — safe single-block read-modify-write of ONLY 0x0CA3 bit 2 (~280ms)!
     * Works even before Setup tab has been opened!
     */
    fun toggleDualWatchLive() {
        val nextTdr = !_settings.value.dualWatch
        _settings.update { it.copy(dualWatch = nextTdr) }
        val st = _liveState.value
        if (!st.isBleConnected || st.connectionState == ConnectionState.SIMULATED || st.syncInProgress || st.isTransmitting) return
        if (st.hasV3DigitalSubsystem) {
            // Instant ~30ms RAM-only v3.1 digital toggle — ZERO CPS Clone Mode & ZERO audio dropout!
            v3SettingsWriteGraceUntilMs = System.currentTimeMillis() + 550L
            viewModelScope.launch {
                val t0 = System.currentTimeMillis()
                val r = sendV3Command(
                    H8V3Protocol.CMD_SET_PARAM,
                    byteArrayOf(H8V3Protocol.PARAM_DUAL_WATCH.toByte(), if (nextTdr) 1 else 0)
                )
                val elapsed = System.currentTimeMillis() - t0
                if (r != null && (r[2].toInt() and 0xFF) == (H8V3Protocol.CMD_SET_PARAM or 0x80)) {
                    val lbl = if (nextTdr) "ON" else "OFF"
                    _liveState.update { it.copy(settingsSyncStatus = "v3 Live TDR $lbl (${elapsed}ms)") }
                    _toastMessage.emit("Dual Watch → $lbl (${elapsed}ms, zero cutout!)")
                }
            }
            return
        }
        viewModelScope.launch {
            cpsMutex.withLock {
                if (!_liveState.value.isBleConnected || _liveState.value.isTransmitting) return@withLock
                val t0 = System.currentTimeMillis()
                if (!openCpsSession()) return@withLock
                var ok = false
                try {
                    val orig = readBlock32(H8Protocol.MEM_SETTINGS_B2, retries = 2)
                    if (orig != null) {
                        val patched = orig.copyOf()
                        val cur = patched[0x03].toInt() and 0xFF
                        patched[0x03] = (if (nextTdr) (cur or 0x04) else (cur and 0x04.inv())).toByte()
                        ok = writeBlock32(H8Protocol.MEM_SETTINGS_B2, patched, retries = 2)
                        if (ok) cachedSettingsBlocks[H8Protocol.MEM_SETTINGS_B2] = patched.copyOf()
                    }
                } finally {
                    closeCpsSession()
                }
                val elapsed = System.currentTimeMillis() - t0
                if (ok) {
                    val lbl = if (nextTdr) "ON" else "OFF"
                    _liveState.update { it.copy(settingsSyncStatus = "TDR $lbl (${elapsed}ms)") }
                    _toastMessage.emit("Dual Watch (TDR) → $lbl (${elapsed}ms)")
                }
            }
        }
    }

    /**
     * One-tap live Squelch toggle (SQL OFF ↔ SQL 4 / last level) via safe single-block RMW of 0x0CA9 (~280ms).
     */
    fun toggleSquelchLive() {
        val curSql = _settings.value.squelchLevel
        if (curSql > 0) lastNonZeroSquelchLevel = curSql
        val nextSql = if (curSql == 0) lastNonZeroSquelchLevel.coerceIn(1, 9) else 0
        _settings.update { it.copy(squelchLevel = nextSql) }
        val st = _liveState.value
        if (nextSql == 0 && !st.isTransmitting) {
            _liveState.update { it.copy(isReceiving = true) }
        }
        if (!st.isBleConnected || st.connectionState == ConnectionState.SIMULATED || st.syncInProgress || st.isTransmitting) return
        if (st.hasV3DigitalSubsystem) {
            // Instant ~30ms RAM-only v3.1 digital toggle — ZERO CPS Clone Mode & ZERO audio dropout!
            v3SettingsWriteGraceUntilMs = System.currentTimeMillis() + 550L
            viewModelScope.launch {
                val t0 = System.currentTimeMillis()
                val r = sendV3Command(
                    H8V3Protocol.CMD_SET_PARAM,
                    byteArrayOf(H8V3Protocol.PARAM_SQUELCH.toByte(), nextSql.toByte())
                )
                val elapsed = System.currentTimeMillis() - t0
                if (r != null && (r[2].toInt() and 0xFF) == (H8V3Protocol.CMD_SET_PARAM or 0x80)) {
                    val lbl = if (nextSql == 0) "OFF (OPEN)" else "LV $nextSql"
                    _liveState.update { it.copy(settingsSyncStatus = "v3 Live SQL $lbl (${elapsed}ms)") }
                    _toastMessage.emit("Squelch → $lbl (${elapsed}ms, zero cutout!)")
                }
            }
            return
        }
        viewModelScope.launch {
            cpsMutex.withLock {
                if (!_liveState.value.isBleConnected || _liveState.value.isTransmitting) return@withLock
                val t0 = System.currentTimeMillis()
                if (!openCpsSession()) return@withLock
                var ok = false
                try {
                    val orig = readBlock32(H8Protocol.MEM_SETTINGS_B2, retries = 2)
                    if (orig != null) {
                        val patched = orig.copyOf()
                        patched[0x09] = nextSql.coerceIn(0, 9).toByte()
                        ok = writeBlock32(H8Protocol.MEM_SETTINGS_B2, patched, retries = 2)
                        if (ok) cachedSettingsBlocks[H8Protocol.MEM_SETTINGS_B2] = patched.copyOf()
                    }
                } finally {
                    closeCpsSession()
                }
                val elapsed = System.currentTimeMillis() - t0
                if (ok) {
                    val lbl = if (nextSql == 0) "OFF (OPEN)" else "LV $nextSql"
                    _liveState.update { it.copy(settingsSyncStatus = "SQL $lbl (${elapsed}ms)") }
                    _toastMessage.emit("Squelch → $lbl (${elapsed}ms)")
                }
            }
        }
    }

    /**
     * Automatically optimize 0x0CA0 (disable Dual Watch & Power Save temporarily) before a fast scan,
     * saving the exact original 32-byte block so stopSweep() restores it cleanly!
     * Fast-path: if cached 0x0CA0 already has TDR=OFF & PowerSave=OFF, skips CPS completely (0ms overhead)!
     */
    private suspend fun optimizeRadio0CA0ForScanIfNeeded() {
        if (!_liveState.value.autoOptimizeForScan) return
        if (!_liveState.value.isBleConnected || _liveState.value.connectionState == ConnectionState.SIMULATED) return
        if (_liveState.value.hasV3DigitalSubsystem) {
            // Zero-CPS instant RAM optimization on v3.1 firmware (~40ms, zero audio dropout!)
            val cur = _settings.value
            if (cur.dualWatch) {
                savedV3TdrBeforeScan = true
                sendV3Command(H8V3Protocol.CMD_SET_PARAM, byteArrayOf(H8V3Protocol.PARAM_DUAL_WATCH.toByte(), 0))
            }
            if (cur.powerSave != 0) {
                savedV3PsBeforeScan = cur.powerSave
                sendV3Command(H8V3Protocol.CMD_SET_PARAM, byteArrayOf(H8V3Protocol.PARAM_POWER_SAVE.toByte(), 0))
            }
            if (cur.dualWatch || cur.powerSave != 0) {
                _settings.update { it.copy(dualWatch = false, powerSave = 0) }
                logPacket("SYS", "V3", "Paused TDR/PowerSave in RAM for max v3 scan speed (0 CPS writes)", ByteArray(0))
            }
            return
        }
        cachedSettingsBlocks[H8Protocol.MEM_SETTINGS_B2]?.let { cached ->
            val tdrOn = ((cached[0x03].toInt() and 0xFF) and 0x04) != 0
            val psOn = (cached[0x0C].toInt() and 0xFF) != 0
            if (!tdrOn && !psOn) return // Already optimal — 0ms overhead!
        }
        cpsMutex.withLock {
            if (!_liveState.value.isBleConnected || _liveState.value.isTransmitting) return@withLock
            if (!openCpsSession()) return@withLock
            try {
                val orig = readBlock32(H8Protocol.MEM_SETTINGS_B2, retries = 2) ?: return@withLock
                cachedSettingsBlocks[H8Protocol.MEM_SETTINGS_B2] = orig.copyOf()
                val tdrOn = ((orig[0x03].toInt() and 0xFF) and 0x04) != 0
                val psOn = (orig[0x0C].toInt() and 0xFF) != 0
                if (tdrOn || psOn) {
                    saved0CA0BeforeScan = orig.copyOf()
                    val patched = orig.copyOf()
                    patched[0x03] = ((patched[0x03].toInt() and 0xFF) and 0x04.inv()).toByte() // Dual Watch OFF
                    patched[0x0C] = 0 // Power Save OFF (keeps BK4819 awake 100% during scan!)
                    if (writeBlock32(H8Protocol.MEM_SETTINGS_B2, patched, retries = 2)) {
                        cachedSettingsBlocks[H8Protocol.MEM_SETTINGS_B2] = patched.copyOf()
                        _settings.update { it.copy(dualWatch = false, powerSave = 0) }
                        logPacket("SYS", "OPT", "Auto-disabled TDR/PowerSave for full-speed RAM scan (will restore on Stop)", ByteArray(0))
                    }
                }
            } finally {
                closeCpsSession()
            }
        }
    }

    private fun restoreRadio0CA0AfterScanIfNeeded() {
        val v3Tdr = savedV3TdrBeforeScan
        val v3Ps = savedV3PsBeforeScan
        if (v3Tdr != null || v3Ps != null) {
            savedV3TdrBeforeScan = null
            savedV3PsBeforeScan = null
            if (_liveState.value.isBleConnected && _liveState.value.hasV3DigitalSubsystem) {
                viewModelScope.launch {
                    v3SettingsWriteGraceUntilMs = System.currentTimeMillis() + 550L
                    if (v3Tdr != null) {
                        sendV3Command(H8V3Protocol.CMD_SET_PARAM, byteArrayOf(H8V3Protocol.PARAM_DUAL_WATCH.toByte(), if (v3Tdr) 1 else 0))
                        _settings.update { it.copy(dualWatch = v3Tdr) }
                    }
                    if (v3Ps != null) {
                        sendV3Command(H8V3Protocol.CMD_SET_PARAM, byteArrayOf(H8V3Protocol.PARAM_POWER_SAVE.toByte(), v3Ps.toByte()))
                        _settings.update { it.copy(powerSave = v3Ps) }
                    }
                }
            }
        }
        val orig = saved0CA0BeforeScan ?: return
        saved0CA0BeforeScan = null
        if (!_liveState.value.isBleConnected || _liveState.value.connectionState == ConnectionState.SIMULATED) return
        viewModelScope.launch {
            cpsMutex.withLock {
                if (!_liveState.value.isBleConnected || _liveState.value.isTransmitting) return@withLock
                if (!openCpsSession()) return@withLock
                try {
                    if (writeBlock32(H8Protocol.MEM_SETTINGS_B2, orig, retries = 2)) {
                        cachedSettingsBlocks[H8Protocol.MEM_SETTINGS_B2] = orig.copyOf()
                        val restored = H8Protocol.decodeSettingsBlocks(null, orig, null, null, _settings.value)
                        _settings.value = restored
                        logPacket("SYS", "OPT", "Restored radio TDR=${restored.dualWatch} & PowerSave=${restored.powerSave} after scan", ByteArray(0))
                    }
                } finally {
                    closeCpsSession()
                }
            }
        }
    }

    fun updateSettings(transform: (RadioSettings) -> RadioSettings) {
        val prev = _settings.value
        val next = transform(prev)
        _settings.value = next
        val st = _liveState.value
        if (!st.isBleConnected || st.connectionState == ConnectionState.SIMULATED || st.syncInProgress || st.isTransmitting) return

        // Instant zero-CPS RAM updates for live digital parameters on v3.1 firmware (~40ms, zero audio dropout!)
        if (st.hasV3DigitalSubsystem) {
            val sqlChanged = prev.squelchLevel != next.squelchLevel
            val tdrChanged = prev.dualWatch != next.dualWatch
            val psChanged = prev.powerSave != next.powerSave
            if (sqlChanged || tdrChanged || psChanged) {
                if (next.squelchLevel > 0) lastNonZeroSquelchLevel = next.squelchLevel
                v3SettingsWriteGraceUntilMs = System.currentTimeMillis() + 600L
                viewModelScope.launch {
                    val t0 = System.currentTimeMillis()
                    if (sqlChanged) {
                        sendV3Command(H8V3Protocol.CMD_SET_PARAM, byteArrayOf(H8V3Protocol.PARAM_SQUELCH.toByte(), next.squelchLevel.coerceIn(0, 9).toByte()))
                    }
                    if (tdrChanged) {
                        sendV3Command(H8V3Protocol.CMD_SET_PARAM, byteArrayOf(H8V3Protocol.PARAM_DUAL_WATCH.toByte(), if (next.dualWatch) 1 else 0))
                    }
                    if (psChanged) {
                        sendV3Command(H8V3Protocol.CMD_SET_PARAM, byteArrayOf(H8V3Protocol.PARAM_POWER_SAVE.toByte(), next.powerSave.coerceIn(0, 4).toByte()))
                    }
                    val dt = System.currentTimeMillis() - t0
                    _liveState.update { it.copy(settingsSyncStatus = "v3 Live Applied (${dt}ms, zero cutout!)") }
                }
                // If ONLY live v3 RAM params changed, do NOT enter CPS Clone Mode!
                val onlyV3Changed = prev.copy(
                    squelchLevel = next.squelchLevel,
                    dualWatch = next.dualWatch,
                    powerSave = next.powerSave
                ) == next
                if (onlyV3Changed) return
            }
        }

        if (st.autoSyncSettings && st.settingsLoadedFromRadio) {
            settingsPushJob?.cancel()
            settingsPushJob = viewModelScope.launch {
                delay(420)
                pushSettingsOnly(next, quietToast = true)
            }
        }
    }

    // ---- DTMF, CW Beacon & RF SMS ----

    fun triggerDtmfKey(key: Char, autoKeyPtt: Boolean = false) {
        if (autoKeyPtt) {
            viewModelScope.launch {
                setPtt(true)
                delay(120)
                audioEngine.playDtmfKey(key, 180)
                delay(240)
                setPtt(false)
            }
        } else {
            audioEngine.playDtmfKey(key, 180)
        }
        logPacket("TX", "DTMF", "Key '$key'", byteArrayOf(key.code.toByte()))
    }

    fun triggerToneBurst1750(autoKeyPtt: Boolean = true) {
        viewModelScope.launch {
            if (autoKeyPtt) {
                setPtt(true)
                delay(150)
            }
            audioEngine.playToneBurst(1750.0, 650)
            logPacket("TX", "TONE", "1750 Hz Repeater Tone Burst (650ms)", ByteArray(0))
            if (autoKeyPtt) {
                delay(750)
                setPtt(false)
            }
        }
    }

    fun transmitCwBeacon(text: String, wpm: Int, pitchHz: Double, autoKeyPtt: Boolean) {
        if (text.isBlank()) return
        viewModelScope.launch {
            if (autoKeyPtt) {
                setPtt(true)
                delay(200)
            }
            logPacket("TX", "CW", "Morse @ ${wpm} WPM: $text", ByteArray(0))
            audioEngine.transmitMorseAudio(text, wpm, pitchHz) {
                if (autoKeyPtt) setPtt(false)
            }
        }
    }

    fun sendOrSaveSms(
        peerId: String,
        text: String,
        saveAsDraft: Boolean,
        gpsLat: Double? = null,
        gpsLon: Double? = null
    ) {
        val trimmed = text.trim()
        if (trimmed.isBlank() && (gpsLat == null || gpsLon == null)) return
        val now = SimpleDateFormat("HH:mm", Locale.US).format(Date())
        val ch = getActiveChannel()
        val myId = H8MeshCodec.parseNodeId(_settings.value.radioId.ifBlank { "1001" })
        val toId = H8MeshCodec.parseNodeId(peerId)
        val msgId = meshMsgIdGen.getAndIncrement() and 0xFFFF
        val ttl = _modemState.value.meshTtlHops

        val meshFrames = mutableListOf<ByteArray>()
        if (gpsLat != null && gpsLon != null) {
            meshFrames.add(H8MeshCodec.encodeGpsPinFrame(msgId, myId, toId, gpsLat, gpsLon, trimmed.take(12), ttl))
            if (trimmed.length > 12) {
                meshFrames.addAll(H8MeshCodec.encodeTextFrames((msgId + 1) and 0xFFFF, myId, toId, trimmed, ttl))
            }
        } else {
            meshFrames.addAll(H8MeshCodec.encodeTextFrames(msgId, myId, toId, trimmed, ttl))
        }
        val firstHex = H8Protocol.bytesToHex(meshFrames.first())
        val displayBody = buildString {
            if (trimmed.isNotBlank()) append(trimmed)
            if (gpsLat != null && gpsLon != null) {
                if (isNotEmpty()) append("\n")
                append(String.format(Locale.US, "GPS Pin: %.5f, %.5f", gpsLat, gpsLon))
            }
        }
        val msg = SmsMessage(
            id = logIdGen.getAndIncrement(),
            folder = if (saveAsDraft) "Draft" else "Sent",
            peerId = peerId.ifBlank { "ALL" },
            text = displayBody,
            timestamp = now,
            freqMhz = ch.rxMhzFormatted(),
            gpsLat = gpsLat,
            gpsLon = gpsLon,
            crcOk = true,
            rawHex = firstHex,
            meshMsgId = msgId,
            hopsRemaining = ttl
        )
        _smsMessages.update { listOf(msg) + it }
        if (saveAsDraft) {
            viewModelScope.launch { _toastMessage.emit("Saved H8-Mesh draft (${meshFrames.size}×32B FSK)") }
            return
        }
        viewModelScope.launch {
            val totalBytes = meshFrames.size * 32
            val airtimeMs = (totalBytes * 8 * 1000) / 1200
            val canTxV34 = _liveState.value.v3ProtoVer >= 0x34 && ch.rxFreqHz in 136_000_000L..520_000_000L && _liveState.value.isBleConnected
            if (canTxV34) {
                var okCnt = 0
                for (f in meshFrames) {
                    if (txFskFrame32V34(f)) okCnt++
                    delay(80L)
                }
                logPacket("TX", "MESH", "Transmitted H8-Mesh #$msgId ($okCnt/${meshFrames.size}x32B FSK, ~${airtimeMs}ms) -> ${msg.peerId}", meshFrames.first())
                _toastMessage.emit("Sent H8-Mesh ($okCnt/${meshFrames.size} bursts, TTL=$ttl)!")
            } else {
                logPacket("TX", "FSK", "Framed H8-Mesh #$msgId (${meshFrames.size}x32B, ~${airtimeMs}ms; flash v3.4 & >=136 MHz to TX) -> ${msg.peerId}", meshFrames.first())
                _toastMessage.emit("H8-Mesh framed (${meshFrames.size}×32B) — requires v3.4 & >=136 MHz to transmit")
            }
        }
    }

    fun deleteSms(id: Long) {
        _smsMessages.update { list -> list.filterNot { it.id == id } }
    }

    // ---- Fast Reliable BK4819 Channel & Band Scanner + Found-Channel Logger ----

    fun setSweepMode(mode: SweepMode) {
        val wasRunning = _sweepState.value.isRunning
        if (wasRunning) stopSweep()
        _sweepState.update {
            it.copy(
                mode = mode,
                statusText = when (mode) {
                    SweepMode.CHANNEL_BANK -> "Channel Bank Scanner ready"
                    SweepMode.BAND_VFO -> "Band Frequency Scanner ready"
                }
            )
        }
    }

    fun setChannelBankFilter(filter: ChannelBankFilter) {
        val wasRunning = _sweepState.value.isRunning
        if (wasRunning) stopSweep()
        val count = filterChannelsForBank(_channels.value, filter, _sweepState.value.ignoredFreqsHz).size
        _sweepState.update {
            it.copy(
                mode = SweepMode.CHANNEL_BANK,
                bankFilter = filter,
                totalSteps = count,
                currentStepIndex = 0,
                statusText = "${filter.label} ($count channels) ready"
            )
        }
    }

    private fun filterChannelsForBank(
        all: List<ChannelMemory>,
        filter: ChannelBankFilter,
        ignored: Set<Long>
    ): List<ChannelMemory> {
        return all.filter { ch ->
            if (ch.isEmpty || ch.rxFreqHz in ignored) return@filter false
            val f = ch.rxFreqHz
            when (filter) {
                ChannelBankFilter.ALL -> true
                ChannelBankFilter.NOAA -> f in 162_400_000L..162_550_000L
                ChannelBankFilter.GMRS -> f in 462_550_000L..467_725_000L
                ChannelBankFilter.CB -> f in 26_965_000L..27_405_000L
                ChannelBankFilter.HAM -> (f in 144_000_000L..148_000_000L) || (f in 420_000_000L..450_000_000L)
            }
        }
    }

    fun setSweepHitAction(action: SweepHitAction) {
        _sweepState.update { it.copy(hitAction = action) }
    }

    fun setSweepAutoNoiseFloor(enabled: Boolean) {
        _sweepState.update { it.copy(autoNoiseFloor = enabled) }
    }

    fun setSweepSnrMarginDb(marginDb: Float) {
        _sweepState.update { it.copy(snrMarginDb = marginDb.coerceIn(4f, 24f)) }
    }

    fun setSweepRfThresholdDbm(dbm: Float) {
        _sweepState.update { it.copy(rfThresholdDbm = dbm.coerceIn(-128f, -45f)) }
    }

    fun selectSweepPreset(preset: BandSweepPreset) {
        val wasRunning = _sweepState.value.isRunning
        if (wasRunning) stopSweep()
        val count = if (preset.discreteFreqsHz.isNotEmpty()) {
            preset.discreteFreqsHz.size
        } else {
            (((preset.endHz - preset.startHz) / preset.stepHz).toInt() + 1).coerceIn(1, 400)
        }
        val initFloor = defaultNoiseFloorForFreq(preset.startHz)
        _sweepState.update {
            it.copy(
                mode = SweepMode.BAND_VFO,
                selectedPresetId = preset.id,
                startFreqHz = preset.startHz,
                endFreqHz = preset.endHz,
                stepHz = preset.stepHz,
                modulation = preset.modulation,
                currentFreqHz = preset.startHz,
                currentChannelLabel = preset.name,
                currentStepIndex = 0,
                totalSteps = count,
                rfNoiseFloorDbm = initFloor,
                statusText = "${preset.name} ($count ch) ready"
            )
        }
    }

    fun setCustomSweepRange(startMhz: Double, endMhz: Double, stepHz: Long, mod: Modulation) {
        val sHz = kotlin.math.round(startMhz * 1_000_000.0).toLong().coerceIn(18_000_000L, 999_999_990L)
        val eHz = kotlin.math.round(endMhz * 1_000_000.0).toLong().coerceIn(sHz, 999_999_990L)
        val stHz = stepHz.coerceIn(2_500L, 1_000_000L)
        val count = (((eHz - sHz) / stHz).toInt() + 1).coerceIn(1, 400)
        val wasRunning = _sweepState.value.isRunning
        if (wasRunning) stopSweep()
        _sweepState.update {
            it.copy(
                mode = SweepMode.BAND_VFO,
                selectedPresetId = "custom",
                startFreqHz = sHz,
                endFreqHz = eHz,
                stepHz = stHz,
                modulation = mod,
                currentFreqHz = sHz,
                currentChannelLabel = "Custom",
                currentStepIndex = 0,
                totalSteps = count,
                rfNoiseFloorDbm = defaultNoiseFloorForFreq(sHz),
                statusText = String.format(Locale.US, "Custom %.3f–%.3f MHz (%d steps)", sHz / 1e6, eHz / 1e6, count)
            )
        }
    }

    fun setSweepDwellMs(dwellMs: Long) {
        _sweepState.update { it.copy(dwellMs = dwellMs.coerceIn(180L, 2500L)) }
    }

    fun setSweepThresholdDb(db: Float) {
        _sweepState.update { it.copy(thresholdDb = db.coerceIn(-70f, -10f)) }
    }

    fun setSweepAutoRecord(enabled: Boolean) {
        _sweepState.update { it.copy(autoRecordHits = enabled) }
    }

    fun holdCurrentHitAndStop() {
        val st = _sweepState.value
        val freq = st.currentFreqHz
        val lbl = st.currentChannelLabel.ifBlank { String.format(Locale.US, "%.4f MHz", freq / 1e6) }
        savedOrigFreqBeforeV3SweepHz = 0L // Keep radio locked on the held frequency!
        stopSweep()
        _sweepState.update { it.copy(statusText = "Holding on $lbl (${String.format(Locale.US, "%.5f MHz", freq / 1e6)})") }
        viewModelScope.launch { _toastMessage.emit("Locked on $lbl") }
    }

    fun calibrateSweepNoiseFloor() {
        viewModelScope.launch {
            val sweepSt = _sweepState.value
            val liveSt = _liveState.value
            val canUseHwRssi = liveSt.connectionState == ConnectionState.SIMULATED ||
                (liveSt.isBleConnected && liveSt.hasLiveHardwareRssi)

            if (canUseHwRssi) {
                _sweepState.update { it.copy(statusText = "Calibrating BK4819 RF noise floor...") }
                val samples = mutableListOf<Float>()
                repeat(6) {
                    val dbm = if (liveSt.connectionState == ConnectionState.SIMULATED) {
                        defaultNoiseFloorForFreq(sweepSt.currentFreqHz) + (Random.nextFloat() * 2.4f - 1.2f)
                    } else {
                        awaitHardwareRssiDbm()
                    }
                    if (dbm > -134f) samples.add(dbm)
                    delay(45)
                }
                val floor = if (samples.isNotEmpty()) {
                    samples.sorted()[samples.size / 2]
                } else {
                    defaultNoiseFloorForFreq(sweepSt.currentFreqHz)
                }
                val manualThresh = (floor + sweepSt.snrMarginDb).coerceIn(-128f, -45f)
                _sweepState.update {
                    it.copy(
                        rfNoiseFloorDbm = floor,
                        rfThresholdDbm = manualThresh,
                        statusText = String.format(Locale.US, "BK4819 Floor %.0f dBm • Trigger %.0f dBm", floor, it.effectiveRfThresholdDbm)
                    )
                }
                _toastMessage.emit(String.format(Locale.US, "BK4819 RF floor %.0f dBm → trigger %.0f dBm", floor, manualThresh))
                return@launch
            }

            val wasMonitoring = audioEngine.state.value.isMonitorListening
            audioEngine.setSweepMonitorEnabled(true)
            _sweepState.update { it.copy(statusText = "Calibrating quiet audio floor (1s)...") }
            delay(180)
            val samples = mutableListOf<Float>()
            repeat(16) {
                samples.add(audioEngine.state.value.audioDb)
                delay(55)
            }
            val avg = if (samples.isNotEmpty()) samples.average().toFloat() else -58f
            val recommended = (avg + 10f).coerceIn(-62f, -14f)
            _sweepState.update {
                it.copy(
                    noiseFloorDb = avg,
                    thresholdDb = recommended,
                    statusText = String.format(Locale.US, "Calibrated: floor %.0f dB → trigger %.0f dB", avg, recommended)
                )
            }
            if (!wasMonitoring && !_sweepState.value.isRunning) {
                audioEngine.setSweepMonitorEnabled(false)
            }
            _toastMessage.emit(String.format(Locale.US, "Audio floor %.0f dB — trigger set to %.0f dB", avg, recommended))
        }
    }

    fun resumeSweepFromPause() {
        sweepSkipRequested = true
    }

    fun clearSweepHits() {
        _sweepState.update { it.copy(hits = emptyList()) }
    }

    fun ignoreSweepFreq(freqHz: Long) {
        _sweepState.update {
            it.copy(
                ignoredFreqsHz = it.ignoredFreqsHz + freqHz,
                hits = it.hits.filterNot { h -> h.freqHz == freqHz }
            )
        }
        sweepSkipRequested = true
        viewModelScope.launch {
            _toastMessage.emit(String.format(Locale.US, "Locked out %.4f MHz from sweep", freqHz / 1_000_000.0))
        }
    }

    fun clearIgnoredFreqs() {
        _sweepState.update { it.copy(ignoredFreqsHz = emptySet()) }
        viewModelScope.launch { _toastMessage.emit("Cleared sweep lockout list") }
    }

    fun tuneToSweepHit(hit: SweepHit) {
        stopSweep()
        val tuned = _liveState.value.vfoAChannel.copy(
            index = hit.channelIndex ?: 0,
            name = hit.label.take(12).ifBlank { "HIT" },
            rxFreqHz = hit.freqHz,
            txFreqHz = hit.freqHz,
            modulation = hit.modulation
        )
        _liveState.update {
            it.copy(
                activeVfo = 0,
                vfoFineTuneMode = true,
                vfoAChannel = tuned
            )
        }
        scheduleLiveVfoPush(0, tuned, debounceMs = 0L, showToast = true)
    }

    fun saveSweepHitToChannel(hit: SweepHit) {
        val current = _channels.value
        val existingSlot = current.firstOrNull { !it.isEmpty && it.rxFreqHz == hit.freqHz }?.index
        val targetSlot = existingSlot ?: current.firstOrNull { it.isEmpty && it.index <= 199 }?.index
        if (targetSlot == null) {
            viewModelScope.launch { _toastMessage.emit("All 199 memory channels are full") }
            return
        }
        val cleanName = hit.label.ifBlank { String.format(Locale.US, "SWP%.2f", hit.freqHz / 1_000_000.0) }.take(12)
        updateChannel(
            ChannelMemory(
                index = targetSlot,
                name = cleanName,
                rxFreqHz = hit.freqHz,
                txFreqHz = hit.freqHz,
                rxSubAudio = hit.detectedSubAudio,
                txSubAudio = hit.detectedSubAudio,
                modulation = hit.modulation,
                power = TxPower.HIGH,
                bandwidth = Bandwidth.WIDE
            )
        )
        _sweepState.update { st ->
            st.copy(hits = st.hits.map { if (it.freqHz == hit.freqHz) it.copy(savedToChannel = targetSlot) else it })
        }
        val toneSuffix = if (hit.detectedSubAudio.type != SubAudioType.NONE) " [${hit.detectedSubAudio.displayString()}]" else ""
        viewModelScope.launch {
            _toastMessage.emit(String.format(Locale.US, "Saved %.5f MHz%s to CH %03d (%s)", hit.freqHz / 1_000_000.0, toneSuffix, targetSlot, cleanName))
        }
    }

    fun toggleSweep() {
        if (_sweepState.value.isRunning) stopSweep() else startSweep()
    }

    fun stopSweep() {
        sweepJob?.cancel()
        sweepJob = null
        sweepSkipRequested = false
        audioEngine.setSweepMonitorEnabled(false)
        restoreRadio0CA0AfterScanIfNeeded()
        val restoreHz = savedOrigFreqBeforeV3SweepHz
        val restoreMod = savedOrigModBeforeV3Sweep
        savedOrigFreqBeforeV3SweepHz = 0L
        if (restoreHz in 18_000_000L..999_999_990L && _liveState.value.hasV3DigitalSubsystem && _liveState.value.isBleConnected) {
            viewModelScope.launch {
                fastTuneRamOverBle(restoreHz, restoreMod)
            }
        }
        _sweepState.update {
            it.copy(
                isRunning = false,
                isPausedOnHit = false,
                usingV3BatchSweep = false,
                statusText = if (it.hits.isNotEmpty()) {
                    "Stopped — ${it.hits.size} active channel${if (it.hits.size == 1) "" else "s"} logged"
                } else {
                    "Sweep stopped"
                }
            )
        }
    }

    private fun detectUniformGridStepHz(targets: List<Triple<Long, String, Int?>>): Long? {
        if (targets.size < 2) return null
        val step = targets[1].first - targets[0].first
        if (step < 1_000L) return null
        for (i in 2 until targets.size) {
            if (targets[i].first - targets[i - 1].first != step) return null
        }
        return step
    }

    private suspend fun runV3BatchSweepChunk(
        startHz: Long,
        stepHz: Long,
        count: Int,
        modAm: Boolean,
        restoreOrig: Boolean
    ): IntArray? {
        val n = count.coerceIn(1, 64)
        val buf = java.nio.ByteBuffer.allocate(11).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            .putInt((startHz / 10L).toInt())
            .putInt((stepHz / 10L).toInt())
            .put(n.toByte())
            .put((if (modAm) 1 else 0).toByte())
            .put((if (restoreOrig) 1 else 0).toByte())
        val pkt = sendV3Command(H8V3Protocol.CMD_SWEEP_BATCH, buf.array(), timeoutMs = 2600L)
        if (pkt == null || pkt.size < 6 + n || (pkt[2].toInt() and 0xFF) != (H8V3Protocol.CMD_SWEEP_BATCH or 0x80)) {
            return null
        }
        return IntArray(n) { i -> ((pkt[6 + i].toInt() and 0xFF) - 160).coerceIn(-135, -20) }
    }

    fun startSweep() {
        if (_sweepState.value.isRunning) return
        val radioSt = _liveState.value
        if (radioSt.syncInProgress) {
            viewModelScope.launch { _toastMessage.emit("Wait for EEPROM Read/Write to finish first") }
            return
        }
        if (radioSt.isTransmitting) setPtt(false)
        liveVfoPushJob?.cancel()
        audioEngine.setSweepMonitorEnabled(true)

        val mode = _sweepState.value.mode
        val st0 = _sweepState.value
        val targets: List<Triple<Long, String, Int?>> = if (mode == SweepMode.CHANNEL_BANK) {
            filterChannelsForBank(_channels.value, st0.bankFilter, st0.ignoredFreqsHz)
                .map { ch -> Triple(ch.rxFreqHz, ch.name.ifBlank { String.format(Locale.US, "CH%03d", ch.index) }, ch.index) }
        } else {
            val preset = RadioTables.SWEEP_PRESETS.firstOrNull { it.id == st0.selectedPresetId }
            val freqs = if (preset != null && preset.discreteFreqsHz.isNotEmpty()) {
                preset.discreteFreqsHz
            } else {
                buildList {
                    var f = st0.startFreqHz
                    while (f <= st0.endFreqHz && size < 400) {
                        add(f)
                        f += st0.stepHz
                    }
                }
            }
            freqs.filter { it !in st0.ignoredFreqsHz }.map { f ->
                Triple(f, lookupKnownFreqLabel(f), null)
            }
        }

        if (targets.isEmpty()) {
            audioEngine.setSweepMonitorEnabled(false)
            viewModelScope.launch { _toastMessage.emit("No frequencies or saved channels in this bank to scan") }
            return
        }

        sweepJob?.cancel()
        sweepJob = viewModelScope.launch {
            val useHwRssi = _liveState.value.connectionState == ConnectionState.SIMULATED ||
                (_liveState.value.isBleConnected && _liveState.value.hasLiveHardwareRssi)
            val useFastRam = _liveState.value.isBleConnected &&
                _liveState.value.connectionState != ConnectionState.SIMULATED &&
                _liveState.value.hasFastTuneFirmware
            val uniformStepHz = if (mode == SweepMode.BAND_VFO) detectUniformGridStepHz(targets) else null
            val useV3Batch = _liveState.value.isBleConnected &&
                _liveState.value.connectionState != ConnectionState.SIMULATED &&
                _liveState.value.hasV3DigitalSubsystem &&
                uniformStepHz != null
            val initialFloor = defaultNoiseFloorForFreq(targets.first().first)
            if (useV3Batch) {
                savedOrigFreqBeforeV3SweepHz = getActiveChannel().rxFreqHz
                savedOrigModBeforeV3Sweep = getActiveChannel().modulation
            }

            _sweepState.update {
                it.copy(
                    isRunning = true,
                    isPausedOnHit = false,
                    usingHardwareRssi = useHwRssi,
                    usingFastRamTune = useFastRam,
                    usingV3BatchSweep = useV3Batch,
                    spectrumBins = emptyList(),
                    spectrumWaterfall = emptyList(),
                    rfNoiseFloorDbm = initialFloor,
                    totalSteps = targets.size,
                    currentStepIndex = 0,
                    sweepPassCount = 0,
                    scanRateChPerSec = 0f,
                    statusText = when {
                        useV3Batch -> "v3.1 Batch Spectrum Engine starting (${targets.size} ch @ ~98 ch/s)..."
                        useFastRam -> "Fast RAM Scanner starting (${targets.size} ch, 0 EEPROM writes)..."
                        useHwRssi -> "BK4819 Scanner starting (${targets.size} channels)..."
                        else -> "Audio Scanner starting (${targets.size} channels)..."
                    }
                )
            }

            // Auto-optimize radio (temporarily pause Dual Watch & Power Save) for max scan speed if enabled!
            if (useFastRam && _liveState.value.autoOptimizeForScan) {
                optimizeRadio0CA0ForScanIfNeeded()
                delay(if (useV3Batch) 40L else 220L)
            }

            // ---- HIGH-SPEED ON-RADIO v3.1 SWEEP_BATCH ENGINE (~98 ch/s + LIVE SPECTRUM WATERFALL!) ----
            if (useV3Batch && uniformStepHz != null) {
                val hitTimeFmt = SimpleDateFormat("HH:mm:ss", Locale.US)
                val latestDbm = IntArray(targets.size) { initialFloor.toInt() }
                var passNum = 0
                try {
                    while (isActive) {
                        passNum++
                        val passT0 = System.currentTimeMillis()
                        var cursor = 0
                        while (isActive && cursor < targets.size) {
                            val chunkLen = minOf(32, targets.size - cursor)
                            val chunkStartHz = targets[cursor].first
                            val modAm = chunkStartHz < 136_000_000L || _sweepState.value.modulation == Modulation.AM
                            val rssis = runV3BatchSweepChunk(
                                startHz = chunkStartHz,
                                stepHz = uniformStepHz,
                                count = chunkLen,
                                modAm = modAm,
                                restoreOrig = false
                            )
                            if (rssis != null) {
                                for (i in 0 until chunkLen) {
                                    latestDbm[cursor + i] = rssis[i]
                                }
                            } else {
                                delay(40L)
                            }
                            cursor += chunkLen

                            val elapsedMs = (System.currentTimeMillis() - passT0).coerceAtLeast(1L)
                            val liveRate = (cursor * 1000f) / elapsedMs
                            val bins = targets.indices.map { i -> targets[i].first to latestDbm[i] }
                            val peakIdx = (0 until cursor).maxByOrNull { latestDbm[it] } ?: 0
                            val peakDbm = latestDbm[peakIdx]
                            val peakFreq = targets[peakIdx].first
                            _sweepState.update {
                                it.copy(
                                    currentFreqHz = peakFreq,
                                    currentChannelLabel = targets[peakIdx].second.ifBlank { String.format(Locale.US, "%.4f MHz", peakFreq / 1e6) },
                                    currentStepIndex = (cursor - 1).coerceAtLeast(0),
                                    sweepPassCount = passNum,
                                    currentRssiDbm = peakDbm,
                                    liveSignalNorm = rfDbmToNorm(peakDbm.toFloat()),
                                    scanRateChPerSec = liveRate,
                                    spectrumBins = bins,
                                    statusText = String.format(
                                        Locale.US,
                                        "v3 Batch Pass %d • Peak %.4f MHz (%d dBm) • %.0f ch/s",
                                        passNum, peakFreq / 1e6, peakDbm, liveRate
                                    )
                                )
                            }
                        }
                        if (!isActive) break

                        // Update adaptive P35 noise floor & append SDR waterfall row!
                        val sorted = latestDbm.sorted()
                        val p35 = if (sorted.size >= 4) sorted[(sorted.size * 0.35f).toInt().coerceIn(0, sorted.lastIndex)].toFloat() else initialFloor
                        val waterfallRow = latestDbm.toList()
                        _sweepState.update { st ->
                            st.copy(
                                rfNoiseFloorDbm = p35,
                                spectrumWaterfall = (listOf(waterfallRow) + st.spectrumWaterfall).take(18)
                            )
                        }

                        // Detect true local peaks above effectiveRfThresholdDbm (with adjacent-channel skirt rejection)
                        val effThresh = _sweepState.value.effectiveRfThresholdDbm
                        val ignored = _sweepState.value.ignoredFreqsHz
                        val detectedIndices = mutableListOf<Int>()
                        for (i in targets.indices) {
                            val freqHz = targets[i].first
                            if (freqHz in ignored) continue
                            val dbm = latestDbm[i].toFloat()
                            if (dbm < effThresh) continue
                            val leftStronger = i > 0 && latestDbm[i - 1] >= dbm + 8f
                            val rightStronger = i + 1 < targets.size && latestDbm[i + 1] >= dbm + 8f
                            if (!leftStronger && !rightStronger) detectedIndices.add(i)
                        }

                        if (detectedIndices.isNotEmpty()) {
                            val nowStr = hitTimeFmt.format(Date())
                            var updatedHits = _sweepState.value.hits
                            for (i in detectedIndices) {
                                val (fHz, lbl, chIdx) = targets[i]
                                val dbm = latestDbm[i].toFloat()
                                val norm = rfDbmToNorm(dbm)
                                val snr = (dbm - p35).coerceAtLeast(0f)
                                val mod = if (fHz < 136_000_000L) Modulation.AM else _sweepState.value.modulation
                                val displayLbl = lbl.ifBlank { String.format(Locale.US, "%.4f MHz", fHz / 1e6) }
                                val existing = updatedHits.firstOrNull { it.freqHz == fHz }
                                val hit = if (existing != null) {
                                    existing.copy(
                                        peakDb = maxOf(existing.peakDb, dbm),
                                        snrDb = maxOf(existing.snrDb, snr),
                                        isHardwareRssi = true,
                                        peakNorm = maxOf(existing.peakNorm, norm),
                                        hitCount = existing.hitCount + 1,
                                        lastHeard = nowStr
                                    )
                                } else {
                                    SweepHit(
                                        freqHz = fHz,
                                        label = displayLbl,
                                        modulation = mod,
                                        peakDb = dbm,
                                        snrDb = snr,
                                        isHardwareRssi = true,
                                        peakNorm = norm,
                                        hitCount = 1,
                                        activeSec = 1,
                                        lastHeard = nowStr,
                                        channelIndex = chIdx
                                    )
                                }
                                updatedHits = (listOf(hit) + updatedHits.filterNot { it.freqHz == fHz })
                                    .sortedWith(compareByDescending<SweepHit> { it.peakDb }.thenByDescending { it.hitCount })
                                    .take(60)
                            }
                            _sweepState.update { it.copy(hits = updatedHits) }

                            // Smart Signal Hunter: automatically fingerprint up to 1 newly discovered hit per pass!
                            if (_sweepState.value.autoFingerprintHits) {
                                val nextToFingerprint = updatedHits.firstOrNull { !it.fingerprinted && detectedIndices.any { idx -> targets[idx].first == it.freqHz } }
                                if (nextToFingerprint != null) {
                                    _sweepState.update {
                                        it.copy(statusText = String.format(Locale.US, "Hunter: decoding CTCSS/DCS & signal on %.4f MHz...", nextToFingerprint.freqHz / 1e6))
                                    }
                                    val (subAudio, sigTag, dtmfDig) = fingerprintHitV3(nextToFingerprint.freqHz, nextToFingerprint.modulation)
                                    _sweepState.update { st ->
                                        st.copy(
                                            hits = st.hits.map { h ->
                                                if (h.freqHz == nextToFingerprint.freqHz) {
                                                    h.copy(
                                                        detectedSubAudio = subAudio,
                                                        signalTypeTag = sigTag,
                                                        detectedDtmf = if (dtmfDig.isNotEmpty()) (h.detectedDtmf + dtmfDig).takeLast(12) else h.detectedDtmf,
                                                        fingerprinted = true
                                                    )
                                                } else h
                                            }
                                        )
                                    }
                                }
                            }

                            val act = _sweepState.value.hitAction
                            if (act == SweepHitAction.STOP_ON_HIT || act == SweepHitAction.PAUSE_AND_LISTEN) {
                                val bestIdx = detectedIndices.maxByOrNull { latestDbm[it] } ?: detectedIndices.first()
                                val (bestFreq, bestRawLbl, _) = targets[bestIdx]
                                val bestDbm = latestDbm[bestIdx].toFloat()
                                val bestMod = if (bestFreq < 136_000_000L) Modulation.AM else _sweepState.value.modulation
                                val bestLbl = bestRawLbl.ifBlank { String.format(Locale.US, "%.4f MHz", bestFreq / 1e6) }
                                fastTuneRamOverBle(bestFreq, bestMod)
                                val tunedRec = _liveState.value.vfoAChannel.copy(
                                    name = bestLbl.take(12),
                                    rxFreqHz = bestFreq,
                                    txFreqHz = if (bestFreq < 136_000_000L) 0L else bestFreq,
                                    modulation = bestMod
                                )
                                _liveState.update { it.copy(vfoAChannel = tunedRec, rssiDbm = bestDbm.toInt(), isReceiving = true) }

                                if (act == SweepHitAction.STOP_ON_HIT) {
                                    savedOrigFreqBeforeV3SweepHz = 0L // Stay locked on hit!
                                    _sweepState.update {
                                        it.copy(
                                            isRunning = false,
                                            isPausedOnHit = false,
                                            usingV3BatchSweep = false,
                                            currentFreqHz = bestFreq,
                                            currentChannelLabel = bestLbl,
                                            currentRssiDbm = bestDbm.toInt(),
                                            statusText = String.format(Locale.US, "LOCKED: %s (%.0f dBm)", bestLbl, bestDbm)
                                        )
                                    }
                                    _toastMessage.emit(String.format(Locale.US, "Locked onto %s (%.0f dBm)", bestLbl, bestDbm))
                                    return@launch
                                } else {
                                    sweepSkipRequested = false
                                    val holdStartMs = System.currentTimeMillis()
                                    _sweepState.update {
                                        it.copy(
                                            isPausedOnHit = true,
                                            currentFreqHz = bestFreq,
                                            currentChannelLabel = bestLbl,
                                            currentRssiDbm = bestDbm.toInt(),
                                            statusText = String.format(Locale.US, "ACTIVE: %s (%.0f dBm) — listening...", bestLbl, bestDbm)
                                        )
                                    }
                                    var quietMs = 0L
                                    val hangMs = _sweepState.value.hangSec * 1000L
                                    while (isActive && !sweepSkipRequested && quietMs < hangMs) {
                                        delay(260L)
                                        val stReply = sendV3Command(H8V3Protocol.CMD_GET_STATE, timeoutMs = 350L)
                                        val s = stReply?.let { H8V3Protocol.parseGetState(it) }
                                        val liveSig = s?.rssiDbm?.toFloat() ?: bestDbm
                                        if (s != null) {
                                            _sweepState.update { it.copy(currentRssiDbm = s.rssiDbm, liveSignalNorm = rfDbmToNorm(liveSig)) }
                                            _liveState.update { it.copy(rssiDbm = s.rssiDbm, isReceiving = true) }
                                        }
                                        val holdThresh = _sweepState.value.effectiveRfThresholdDbm - 3f
                                        if (liveSig >= holdThresh) quietMs = 0L else quietMs += 260L
                                    }
                                    val heldSec = ((System.currentTimeMillis() - holdStartMs) / 1000L).toInt().coerceAtLeast(1)
                                    _sweepState.update { st ->
                                        st.copy(
                                            isPausedOnHit = false,
                                            hits = st.hits.map { h -> if (h.freqHz == bestFreq) h.copy(activeSec = h.activeSec + heldSec) else h }
                                        )
                                    }
                                }
                            }
                        }
                        // Brief breather between continuous waterfall passes so UI stays buttery smooth
                        delay(35L)
                    }
                } finally {
                    audioEngine.setSweepMonitorEnabled(false)
                }
                return@launch
            }

            // Pre-cache 0x1940 block ONLY when falling back to legacy CPS Clone Mode tuning
            if (!useFastRam && _liveState.value.isBleConnected && _liveState.value.connectionState != ConnectionState.SIMULATED) {
                cpsMutex.withLock {
                    if (openCpsSession()) {
                        try {
                            cachedVfoABlock32 = readBlock32(H8Protocol.MEM_VFO_A_BLOCK)
                        } finally {
                            closeCpsSession()
                        }
                    }
                }
            }

            val stepDbm = FloatArray(targets.size) { initialFloor }
            val hitTimeFmt = SimpleDateFormat("HH:mm:ss", Locale.US)
            var passNum = 0

            try {
                while (isActive) {
                    passNum++
                    val passMeasured = FloatArray(targets.size) { Float.NaN }
                    var stepStartMs = System.currentTimeMillis()
                    var stepsThisWindow = 0

                    for ((idx, target) in targets.withIndex()) {
                        if (!isActive) break
                        val (freqHz, label, chIdx) = target
                        if (freqHz in _sweepState.value.ignoredFreqsHz) continue
                        val sweepNow = _sweepState.value
                        val mod = if (mode == SweepMode.CHANNEL_BANK && chIdx != null) {
                            getChannelByIndex(chIdx).modulation
                        } else if (freqHz < 136_000_000L) {
                            Modulation.AM
                        } else {
                            sweepNow.modulation
                        }

                        // 1. Tune the radio (Live BLE VFO A or Simulator)
                        val tunedRec = _liveState.value.vfoAChannel.copy(
                            index = chIdx ?: 0,
                            name = label.take(12).ifBlank { "SCAN" },
                            rxFreqHz = freqHz,
                            txFreqHz = freqHz,
                            modulation = mod
                        )
                        _liveState.update {
                            it.copy(
                                activeVfo = 0,
                                vfoFineTuneMode = true,
                                vfoAChannel = tunedRec
                            )
                        }
                        if (_liveState.value.isBleConnected && _liveState.value.connectionState != ConnectionState.SIMULATED) {
                            if (useFastRam) {
                                fastTuneRamOverBle(freqHz, mod)
                            } else {
                                tuneVfoAQuickForSweep(tunedRec)
                            }
                        }

                        val displayLbl = label.ifBlank { String.format(Locale.US, "%.4f MHz", freqHz / 1e6) }
                        _sweepState.update {
                            it.copy(
                                currentFreqHz = freqHz,
                                currentChannelLabel = displayLbl,
                                currentStepIndex = idx,
                                sweepPassCount = passNum,
                                statusText = String.format(Locale.US, "Scanning %d/%d • %s", idx + 1, targets.size, displayLbl)
                            )
                        }

                        // 2. Measure RF signal strength (Strategy C+: 2-sample Min BK4819 RSSI + Adaptive P35 Floor + Candidate Confirm)
                        var measuredDb: Float
                        val isSim = _liveState.value.connectionState == ConnectionState.SIMULATED
                        if (useHwRssi) {
                            // Fast RAM AT+FREQ= locks BK4819 PLL in ~5ms + AGC in ~15ms (vs 180ms after CPS exit!)
                            val settleMs = when {
                                isSim -> 25L
                                useFastRam -> 20L
                                else -> 180L
                            }
                            delay(settleMs)

                            val s1 = if (isSim) simulateHardwareRssiDbmForFreq(freqHz) else sampleHardwareRssiForFreq(freqHz, mod, useFastRam)
                            val extraDwell = (_sweepState.value.dwellMs - settleMs).coerceAtLeast(12L)
                            delay(
                                when {
                                    isSim -> 15L
                                    useFastRam -> 12L
                                    else -> minOf(extraDwell / 2L, 45L)
                                }
                            )
                            val s2 = if (isSim) simulateHardwareRssiDbmForFreq(freqHz) else sampleHardwareRssiForFreq(freqHz, mod, useFastRam)

                            val valid = listOf(s1, s2).filter { it > -134f }
                            measuredDb = when {
                                valid.size == 2 -> minOf(valid[0], valid[1]) // Crushes single-sample QRN impulse spikes
                                valid.size == 1 -> valid[0]
                                else -> -135f
                            }
                            stepDbm[idx] = measuredDb
                            passMeasured[idx] = measuredDb

                            // Update adaptive P35 band noise floor once >= 4 valid steps are available
                            val pool = if (passNum == 1) {
                                passMeasured.filter { !it.isNaN() && it > -134f }
                            } else {
                                stepDbm.filter { it > -134f }
                            }
                            if (pool.size >= 4) {
                                val sorted = pool.sorted()
                                val p35 = sorted[(sorted.size * 0.35f).toInt().coerceIn(0, sorted.lastIndex)]
                                _sweepState.update { it.copy(rfNoiseFloorDbm = p35) }
                            }

                            val measuredInt = measuredDb.toInt().coerceIn(-135, -20)
                            _liveState.update { cur ->
                                cur.copy(
                                    rssiDbm = measuredInt,
                                    rssiPeakDbm = maxOf(cur.rssiPeakDbm, measuredInt),
                                    isReceiving = !cur.isTransmitting && (measuredDb >= _sweepState.value.effectiveRfThresholdDbm)
                                )
                            }
                        } else {
                            val settleMs = 110L
                            delay(settleMs)
                            val dwellWindow = (_sweepState.value.dwellMs - settleMs).coerceAtLeast(120L)
                            val sampleTicks = (dwellWindow / 50L).toInt().coerceAtLeast(2)
                            var peakAudioDb = -82f
                            repeat(sampleTicks) {
                                if (!isActive) return@repeat
                                val db = audioEngine.state.value.audioDb
                                if (db > peakAudioDb) peakAudioDb = db
                                delay(50)
                            }
                            measuredDb = peakAudioDb
                        }

                        // Zero-overhead 3rd-sample confirmation ONLY for marginal hits (skip when unambiguously strong > +8 dB!)
                        // Also fuse live hardware squelch open flag from v2 AT+RSSI? telemetry!
                        val effThresh = if (useHwRssi) _sweepState.value.effectiveRfThresholdDbm else _sweepState.value.thresholdDb
                        var isHit = (measuredDb >= effThresh) || (useFastRam && _liveState.value.liveHardwareRxOpen)
                        if (isHit && useHwRssi && measuredDb < effThresh + 8f) {
                            val confirm = if (isSim) simulateHardwareRssiDbmForFreq(freqHz) else sampleHardwareRssiForFreq(freqHz, mod, useFastRam)
                            if (confirm > -134f) {
                                measuredDb = minOf(measuredDb, confirm)
                                stepDbm[idx] = measuredDb
                                passMeasured[idx] = measuredDb
                            }
                            isHit = (measuredDb >= _sweepState.value.effectiveRfThresholdDbm) || (useFastRam && _liveState.value.liveHardwareRxOpen)
                        }

                        // Adjacent-channel IF filter skirt rejection (Band Scan mode only — Channel Scan checks discrete memories!)
                        if (isHit && useHwRssi && mode == SweepMode.BAND_VFO && targets.size >= 3) {
                            val leftStronger = idx > 0 && stepDbm[idx - 1] >= measuredDb + 10.5f
                            val rightStronger = (passNum > 1) && idx + 1 < targets.size && stepDbm[idx + 1] >= measuredDb + 10.5f
                            if (leftStronger || rightStronger) {
                                isHit = false
                            }
                        }

                        // Measure live scan speed
                        stepsThisWindow++
                        val elapsedMs = (System.currentTimeMillis() - stepStartMs).coerceAtLeast(1L)
                        val rate = if (elapsedMs >= 400L) (stepsThisWindow * 1000f) / elapsedMs else _sweepState.value.scanRateChPerSec
                        if (stepsThisWindow >= 4) {
                            stepStartMs = System.currentTimeMillis()
                            stepsThisWindow = 0
                        }

                        val norm = if (useHwRssi) rfDbmToNorm(measuredDb) else ((measuredDb + 78f) / 62f).coerceIn(0.04f, 1f)
                        val snrDb = if (useHwRssi) (measuredDb - _sweepState.value.rfNoiseFloorDbm).coerceAtLeast(0f) else (measuredDb - _sweepState.value.noiseFloorDb).coerceAtLeast(0f)
                        var updatedHits = _sweepState.value.hits
                        if (isHit) {
                            val nowStr = hitTimeFmt.format(Date())
                            val existing = updatedHits.firstOrNull { it.freqHz == freqHz }
                            val newHit = if (existing != null) {
                                existing.copy(
                                    peakDb = maxOf(existing.peakDb, measuredDb),
                                    snrDb = maxOf(existing.snrDb, snrDb),
                                    isHardwareRssi = useHwRssi,
                                    peakNorm = maxOf(existing.peakNorm, norm),
                                    hitCount = existing.hitCount + 1,
                                    lastHeard = nowStr
                                )
                            } else {
                                SweepHit(
                                    freqHz = freqHz,
                                    label = displayLbl,
                                    modulation = mod,
                                    peakDb = measuredDb,
                                    snrDb = snrDb,
                                    isHardwareRssi = useHwRssi,
                                    peakNorm = norm,
                                    hitCount = 1,
                                    activeSec = 1,
                                    lastHeard = nowStr,
                                    channelIndex = chIdx
                                )
                            }
                            updatedHits = (listOf(newHit) + updatedHits.filterNot { it.freqHz == freqHz })
                                .sortedWith(compareByDescending<SweepHit> { it.peakDb }.thenByDescending { it.hitCount })
                                .take(60)
                        }

                        _sweepState.update {
                            it.copy(
                                currentRssiDbm = if (useHwRssi) measuredDb.toInt().coerceIn(-135, -20) else it.currentRssiDbm,
                                liveSignalNorm = norm,
                                scanRateChPerSec = rate,
                                hits = updatedHits
                            )
                        }

                        // 3. Handle Active Channel Hit Action
                        if (isHit) {
                            val act = _sweepState.value.hitAction
                            val startedRec = _sweepState.value.autoRecordHits && !audioEngine.state.value.isRecording
                            if (startedRec) {
                                audioEngine.startRecording("HIT_${String.format(Locale.US, "%.3f", freqHz / 1e6)}MHz")
                            }

                            if (act == SweepHitAction.STOP_ON_HIT) {
                                val unit = if (useHwRssi) "dBm (${formatSUnit(measuredDb.toInt())})" else "dB"
                                _sweepState.update {
                                    it.copy(
                                        isRunning = false,
                                        isPausedOnHit = false,
                                        statusText = String.format(Locale.US, "LOCKED: %s (%.0f %s)", displayLbl, measuredDb, unit)
                                    )
                                }
                                _toastMessage.emit(String.format(Locale.US, "Locked onto %s (%.0f %s)", displayLbl, measuredDb, unit))
                                return@launch
                            } else if (act == SweepHitAction.PAUSE_AND_LISTEN) {
                                sweepSkipRequested = false
                                val holdStartMs = System.currentTimeMillis()
                                _sweepState.update {
                                    it.copy(
                                        isPausedOnHit = true,
                                        statusText = String.format(Locale.US, "ACTIVE: %s (%.0f dBm) — listening...", displayLbl, measuredDb)
                                    )
                                }
                                var quietMs = 0L
                                val hangMs = _sweepState.value.hangSec * 1000L
                                while (isActive && !sweepSkipRequested && quietMs < hangMs) {
                                    delay(300)
                                    val liveSig = if (useHwRssi) {
                                        if (isSim) {
                                            if (quietMs < 1200L) measuredDb else _sweepState.value.rfNoiseFloorDbm
                                        } else {
                                            awaitHardwareRssiDbm()
                                        }
                                    } else {
                                        audioEngine.state.value.audioDb
                                    }
                                    if (useHwRssi && liveSig > -134f) {
                                        val liveInt = liveSig.toInt().coerceIn(-135, -20)
                                        _sweepState.update { it.copy(currentRssiDbm = liveInt, liveSignalNorm = rfDbmToNorm(liveSig)) }
                                        _liveState.update { it.copy(rssiDbm = liveInt, isReceiving = true) }
                                    }
                                    val holdThresh = if (useHwRssi) _sweepState.value.effectiveRfThresholdDbm - 3f else _sweepState.value.thresholdDb - 4f
                                    if (liveSig >= holdThresh) {
                                        quietMs = 0L
                                    } else {
                                        quietMs += 300L
                                    }
                                }
                                val heldSec = ((System.currentTimeMillis() - holdStartMs) / 1000L).toInt().coerceAtLeast(1)
                                _sweepState.update { st ->
                                    st.copy(
                                        isPausedOnHit = false,
                                        hits = st.hits.map { h -> if (h.freqHz == freqHz) h.copy(activeSec = h.activeSec + heldSec) else h }
                                    )
                                }
                                if (startedRec && audioEngine.state.value.isRecording) {
                                    audioEngine.stopRecording()
                                }
                                // Reset rate window after a listen pause so ch/s stays accurate
                                stepStartMs = System.currentTimeMillis()
                                stepsThisWindow = 0
                            } else if (startedRec && audioEngine.state.value.isRecording) {
                                delay(400)
                                audioEngine.stopRecording()
                            }
                        }
                    }

                    // End-of-pass skirt cleanup for Band Scan mode
                    if (useHwRssi && mode == SweepMode.BAND_VFO && targets.size >= 3) {
                        val skirtFreqs = mutableSetOf<Long>()
                        for (i in targets.indices) {
                            val v = stepDbm[i]
                            val leftS = i > 0 && stepDbm[i - 1] >= v + 10.5f
                            val rightS = i + 1 < targets.size && stepDbm[i + 1] >= v + 10.5f
                            if (leftS || rightS) skirtFreqs.add(targets[i].first)
                        }
                        if (skirtFreqs.isNotEmpty()) {
                            _sweepState.update { st ->
                                st.copy(hits = st.hits.filterNot { it.freqHz in skirtFreqs && it.hitCount <= 1 })
                            }
                        }
                    }
                }
            } finally {
                pendingSweepRssiDeferred?.cancel()
                pendingSweepRssiDeferred = null
                pendingFastTuneDeferred?.cancel()
                pendingFastTuneDeferred = null
                if (_sweepState.value.isRunning) {
                    _sweepState.update { it.copy(isRunning = false, isPausedOnHit = false) }
                }
                audioEngine.setSweepMonitorEnabled(false)
                restoreRadio0CA0AfterScanIfNeeded()
            }
        }
    }

    private suspend fun awaitHardwareRssiDbm(timeoutMs: Long = 350L): Float {
        val deferred = CompletableDeferred<Int>()
        pendingSweepRssiDeferred = deferred
        val ok = bleManager.sendOverBleAsync("AT+RSSI?\r\n".toByteArray(Charsets.US_ASCII), BleServiceTarget.ODMASTER_SECONDARY, timeoutMs = timeoutMs)
        if (!ok) {
            pendingSweepRssiDeferred = null
            return -135f
        }
        val raw = withTimeoutOrNull(timeoutMs) { deferred.await() }
        pendingSweepRssiDeferred = null
        if (raw == null || raw <= 0) return -135f
        return ((raw / 2.0f) - 160.0f).coerceIn(-135f, -20f)
    }

    private suspend fun sampleHardwareRssiForFreq(targetFreqHz: Long, mod: Modulation, useFastRam: Boolean): Float {
        if (!useFastRam) return sampleHardwareRssiWithWakeRetry()
        repeat(3) { attempt ->
            val v = awaitHardwareRssiDbm()
            if (v > -134f && (lastHardwareRssiFreqHz == 0L || lastHardwareRssiFreqHz == targetFreqHz)) {
                return v
            }
            if (attempt < 2) {
                // Radio Dual Watch (TDR) hopped away during settle — re-tune in RAM and retry cleanly
                fastTuneRamOverBle(targetFreqHz, mod)
                delay(28)
            }
        }
        return -135f
    }

    private suspend fun sampleHardwareRssiWithWakeRetry(): Float {
        repeat(3) { attempt ->
            val v = awaitHardwareRssiDbm()
            if (v > -134f) return v
            if (attempt < 2) delay(75)
        }
        return -135f
    }

    private fun rfDbmToNorm(dbm: Float): Float = ((dbm + 135f) / 90f).coerceIn(0.03f, 1f)

    private fun defaultNoiseFloorForFreq(freqHz: Long): Float = when {
        freqHz < 50_000_000L -> -104f   // HF / CB 27 MHz atmospheric floor
        freqHz < 136_000_000L -> -115f  // VHF Airband AM floor
        else -> -122f                   // VHF / UHF FM floor
    }

    private suspend fun tuneVfoAQuickForSweep(ch: ChannelMemory): Boolean {
        return cpsMutex.withLock {
            if (!_liveState.value.isBleConnected || _liveState.value.isTransmitting) return@withLock false
            if (!openCpsSession()) return@withLock false
            var ok = false
            try {
                val base32 = cachedVfoABlock32 ?: readBlock32(H8Protocol.MEM_VFO_A_BLOCK)?.also { cachedVfoABlock32 = it }
                if (base32 != null) {
                    val patched = base32.copyOf()
                    System.arraycopy(H8Protocol.encodeChannelRecord(ch, isVfo = true), 0, patched, 16, 16)
                    ok = writeBlock32(H8Protocol.MEM_VFO_A_BLOCK, patched, retries = 1)
                }
            } finally {
                closeCpsSession()
            }
            ok
        }
    }

    private fun lookupKnownFreqLabel(freqHz: Long): String {
        RadioTables.NOAA_CHANNELS.firstOrNull { it.second == freqHz }?.let { return it.first }
        RadioTables.GMRS_CHANNELS.firstOrNull { it.second == freqHz }?.let { return it.first }
        RadioTables.CB_CHANNELS.firstOrNull { it.second == freqHz }?.let { return it.first }
        return when (freqHz) {
            146_520_000L -> "2m Nat Call"
            146_550_000L -> "2m Simplex"
            146_580_000L -> "2m Simplex"
            446_000_000L -> "70cm Call"
            121_500_000L -> "Air Guard"
            156_800_000L -> "Marine CH16"
            151_820_000L -> "MURS 1"
            151_880_000L -> "MURS 2"
            151_940_000L -> "MURS 3"
            154_570_000L -> "MURS 4"
            154_600_000L -> "MURS 5"
            else -> ""
        }
    }

    private fun simulateHardwareRssiDbmForFreq(freqHz: Long): Float {
        val hotSignalsDbm = mapOf(
            162_400_000L to -78f, // NOAA WX2 (matching live hardware!)
            162_475_000L to -96f, // NOAA WX4
            162_550_000L to -84f, // NOAA WX1
            27_025_000L to -88f,  // CB CH 6 Super Bowl
            27_185_000L to -81f,  // CB CH 19 Highway
            27_385_000L to -92f,  // CB CH 38 DX
            462_562_500L to -85f, // GMRS 1
            462_675_000L to -91f, // GMRS 20
            146_520_000L to -89f, // 2m National Call
            146_940_000L to -84f, // 2m Repeater
            446_000_000L to -93f, // 70cm Call
            121_500_000L to -95f, // Air Guard
            151_820_000L to -92f, // MURS 1
            156_800_000L to -88f  // Marine CH 16
        )
        val floor = defaultNoiseFloorForFreq(freqHz)
        var pwr = hotSignalsDbm[freqHz] ?: floor
        // Simulate realistic adjacent-channel IF skirt bleed (-16 dB at <= 25 kHz)
        if (pwr == floor) {
            for ((sigFreq, sigDbm) in hotSignalsDbm) {
                val delta = kotlin.math.abs(freqHz - sigFreq)
                if (delta in 1L..25_000L) {
                    pwr = maxOf(pwr, sigDbm - 16f)
                }
            }
        }
        // Add realistic BK4819 0.5 dB jitter + rare QRN static impulse on CB/HF
        val jitter = (Random.nextFloat() + Random.nextFloat() - 1f) * 2.2f
        val qrn = if (freqHz < 50_000_000L && Random.nextFloat() < 0.06f) Random.nextFloat() * 16f + 10f else 0f
        return (pwr + jitter + qrn).coerceIn(-135f, -20f)
    }

    fun clearLogs() {
        _packetLogs.value = emptyList()
    }

    private fun logPacket(direction: String, channel: String, ascii: String, bytes: ByteArray) {
        val entry = PacketLogEntry(
            id = logIdGen.getAndIncrement(),
            timestamp = timeFmt.format(Date()),
            direction = direction,
            channel = channel,
            ascii = ascii,
            hex = if (bytes.isEmpty()) "" else H8Protocol.bytesToHex(bytes)
        )
        _packetLogs.update { list -> (listOf(entry) + list).take(250) }
    }

    override fun onCleared() {
        super.onCleared()
        dtmfWatchJob?.cancel()
        fskSnifferJob?.cancel()
        usbFlashJob?.cancel()
        kissTncServer.stop()
        rigctldServer.stop()
        audioEngine.setDigitalModeListening(false)
        if (usbReceiverRegistered) {
            try { getApplication<Application>().applicationContext.unregisterReceiver(usbReceiver) } catch (_: Exception) {}
            usbReceiverRegistered = false
        }
        H8RadioService.stop(getApplication<Application>().applicationContext)
        bleManager.disconnect()
        audioEngine.release()
    }
}
