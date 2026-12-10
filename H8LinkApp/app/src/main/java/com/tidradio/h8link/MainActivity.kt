package com.tidradio.h8link

import android.Manifest
import android.content.Intent
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ViewList
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.tidradio.h8link.model.ChannelMemory
import com.tidradio.h8link.model.RecordingItem
import com.tidradio.h8link.model.TxPower
import com.tidradio.h8link.ui.components.ConnectionSheet
import com.tidradio.h8link.ui.components.RadioTopStatusBar
import com.tidradio.h8link.ui.screens.*
import com.tidradio.h8link.ui.theme.H8Colors
import com.tidradio.h8link.ui.theme.H8LinkTheme
import com.tidradio.h8link.viewmodel.RadioViewModel
import java.io.File

private enum class AppTab(val label: String, val icon: ImageVector) {
    RADIO("Radio", Icons.Rounded.SettingsInputAntenna),
    SCAN("Scan", Icons.Rounded.Radar),
    AUDIO("Audio", Icons.Rounded.GraphicEq),
    CHANNELS("Ch", Icons.AutoMirrored.Rounded.ViewList),
    SETTINGS("Setup", Icons.Rounded.Tune),
    TOOLS("Tools", Icons.Rounded.Build)
}

class MainActivity : ComponentActivity() {

    private val viewModel: RadioViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            H8LinkTheme {
                H8LinkAppRoot(viewModel = viewModel)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        viewModel.setAppInForeground(true)
    }

    override fun onStop() {
        super.onStop()
        viewModel.setAppInForeground(false)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun H8LinkAppRoot(viewModel: RadioViewModel) {
    val context = LocalContext.current
    val liveState by viewModel.liveState.collectAsState()
    val channels by viewModel.channels.collectAsState()
    val settings by viewModel.settings.collectAsState()
    val audioState by viewModel.audioState.collectAsState()
    val sweepState by viewModel.sweepState.collectAsState()
    val modemState by viewModel.modemState.collectAsState()
    val usbFlasherState by viewModel.usbFlasherState.collectAsState()
    val cloudUpdateState by viewModel.cloudUpdateState.collectAsState()
    val hamState by viewModel.hamState.collectAsState()
    val v3DiagOutput by viewModel.v3DiagOutput.collectAsState()
    val scannedDevices by viewModel.scannedDevices.collectAsState()
    val packetLogs by viewModel.packetLogs.collectAsState()
    val smsMessages by viewModel.smsMessages.collectAsState()

    var currentTab by remember { mutableStateOf(AppTab.RADIO) }
    var showConnectionSheet by remember { mutableStateOf(false) }
    val snackbarHostState = remember { SnackbarHostState() }

    // Runtime permissions for Pixel 11 Pro (Android 12+ BLE + Mic)
    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { _ ->
        viewModel.audioEngine.updateDetectedBluetoothAudioDevice()
        viewModel.tryAutoReconnectOnLaunch()
    }

    // Ensure physical Volume Up/Down buttons control Media (Pixel Speaker) while listening or playing recordings
    LaunchedEffect(audioState.playRadioOnPhoneEnabled, audioState.isPlayingAudio) {
        val act = context as? ComponentActivity
        act?.volumeControlStream = if (audioState.playRadioOnPhoneEnabled || audioState.isPlayingAudio) {
            AudioManager.STREAM_MUSIC
        } else {
            AudioManager.USE_DEFAULT_STREAM_TYPE
        }
    }

    LaunchedEffect(Unit) {
        val perms = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                add(Manifest.permission.BLUETOOTH_SCAN)
                add(Manifest.permission.BLUETOOTH_CONNECT)
            } else {
                add(Manifest.permission.ACCESS_FINE_LOCATION)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
            add(Manifest.permission.RECORD_AUDIO)
        }.toTypedArray()
        permissionLauncher.launch(perms)
    }

    LaunchedEffect(Unit) {
        viewModel.toastMessage.collect { msg ->
            snackbarHostState.showSnackbar(msg, duration = SnackbarDuration.Short)
        }
    }

    // CHIRP CSV Export via Storage Access Framework
    val exportCsvLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/csv")
    ) { uri ->
        if (uri != null) {
            try {
                val csv = viewModel.exportChirpCsvString()
                context.contentResolver.openOutputStream(uri)?.use { os ->
                    os.write(csv.toByteArray(Charsets.UTF_8))
                }
            } catch (_: Exception) {
            }
        }
    }

    // ADIF v3.1.4 (.adi) QSO Logbook Export via Storage Access Framework
    val exportAdifLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/plain")
    ) { uri ->
        if (uri != null) {
            try {
                val adif = viewModel.exportAdifString()
                context.contentResolver.openOutputStream(uri)?.use { os ->
                    os.write(adif.toByteArray(Charsets.UTF_8))
                }
            } catch (_: Exception) {
            }
        }
    }

    // Decoded SSTV PNG Export via Storage Access Framework
    val exportSstvPngLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("image/png")
    ) { uri ->
        if (uri != null) {
            try {
                val png = viewModel.exportSstvPngBytes()
                if (png != null) {
                    context.contentResolver.openOutputStream(uri)?.use { os ->
                        os.write(png)
                    }
                }
            } catch (_: Exception) {
            }
        }
    }

    // Firmware .fw / .bin picker via Storage Access Framework
    val pickFirmwareLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            try {
                val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                if (bytes != null) {
                    val name = uri.lastPathSegment?.substringAfterLast('/') ?: "Custom Firmware"
                    viewModel.loadExternalFirmwareBytes(bytes, name)
                }
            } catch (_: Exception) {
            }
        }
    }

    var pendingBackupBytes by remember { mutableStateOf<ByteArray?>(null) }
    val saveFlashBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri ->
        val data = pendingBackupBytes
        pendingBackupBytes = null
        if (uri != null && data != null) {
            try {
                context.contentResolver.openOutputStream(uri)?.use { it.write(data) }
            } catch (_: Exception) {
            }
        }
    }

    // CHIRP CSV Import via Storage Access Framework
    val importCsvLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            try {
                val text = context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                if (!text.isNullOrBlank()) {
                    viewModel.importChirpCsvString(text)
                }
            } catch (_: Exception) {
            }
        }
    }

    fun shareRecording(rec: RecordingItem) {
        try {
            val file = File(rec.filePath)
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "audio/wav"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, "TD-H8 Gen 4 QSO Recording: ${rec.freqTag}")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(Intent.createChooser(intent, "Share QSO Recording"))
        } catch (_: Exception) {
        }
    }

    fun installDownloadedApk(apkFile: File) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !context.packageManager.canRequestPackageInstalls()) {
                val permIntent = Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    android.net.Uri.parse("package:${context.packageName}")
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(permIntent)
                return
            }
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apkFile)
            val installIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(installIntent)
        } catch (_: Exception) {
        }
    }

    val channelA = remember(channels, liveState.channelAIndex, liveState.vfoFineTuneMode, liveState.vfoAChannel) {
        if (liveState.vfoFineTuneMode) liveState.vfoAChannel
        else channels.getOrElse((liveState.channelAIndex - 1).coerceIn(0, 199)) { ChannelMemory(1) }
    }
    val channelB = remember(channels, liveState.channelBIndex, liveState.vfoFineTuneMode, liveState.vfoBChannel) {
        if (liveState.vfoFineTuneMode) liveState.vfoBChannel
        else channels.getOrElse((liveState.channelBIndex - 1).coerceIn(0, 199)) { ChannelMemory(2) }
    }
    val activeChannel = if (liveState.activeVfo == 0) channelA else channelB

    Scaffold(
        containerColor = H8Colors.BgObsidian,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            RadioTopStatusBar(
                liveState = liveState,
                btAudioActive = audioState.bluetoothScoActive,
                isRecording = audioState.isRecording,
                onConnectClick = {
                    showConnectionSheet = true
                    viewModel.startBleScan()
                },
                onDisconnectClick = { viewModel.disconnect() }
            )
        },
        bottomBar = {
            NavigationBar(
                containerColor = H8Colors.SurfaceCard,
                contentColor = H8Colors.TextPrimary
            ) {
                AppTab.entries.forEach { tab ->
                    NavigationBarItem(
                        selected = currentTab == tab,
                        onClick = { currentTab = tab },
                        icon = { Icon(tab.icon, contentDescription = tab.label) },
                        label = { Text(tab.label, fontSize = 10.sp, maxLines = 1) },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = H8Colors.AmberPrimary,
                            selectedTextColor = H8Colors.AmberPrimary,
                            indicatorColor = H8Colors.AmberDim.copy(alpha = 0.6f),
                            unselectedIconColor = H8Colors.TextSecondary,
                            unselectedTextColor = H8Colors.TextSecondary
                        )
                    )
                }
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            Crossfade(targetState = currentTab, label = "tabCrossfade") { tab ->
                when (tab) {
                    AppTab.RADIO -> LiveControlScreen(
                        liveState = liveState,
                        settings = settings,
                        audioState = audioState,
                        channels = channels,
                        channelA = channelA,
                        channelB = channelB,
                        onSelectVfo = viewModel::selectActiveVfo,
                        onPttPress = { viewModel.setPtt(true) },
                        onPttRelease = { viewModel.setPtt(false) },
                        onToggleLatch = viewModel::togglePttLatch,
                        onStepChannel = viewModel::stepChannel,
                        onSetFineTuneMode = viewModel::setFineTuneMode,
                        onSetFineTuneStepHz = viewModel::setFineTuneStepHz,
                        onNudgeFrequency = viewModel::nudgeActiveFrequency,
                        onSetFrequencyDirect = viewModel::setActiveFrequencyDirect,
                        onTuneChannel = viewModel::tuneVfoToChannel,
                        onCyclePower = viewModel::cycleActivePower,
                        onToggleModulation = viewModel::toggleActiveModulation,
                        onToggleBandwidth = viewModel::toggleActiveBandwidth,
                        onApplyOffset = viewModel::applyQuickOffsetToActive,
                        onSetSubAudio = viewModel::setActiveSubAudio,
                        onWriteRadio = viewModel::pushActiveVfoImmediate,
                        onLinkClassicSpp = viewModel::tryAutoLinkClassicSpp,
                        onOpenBtSettings = {
                            context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
                        },
                        onToggleBgMode = viewModel::toggleBackgroundMode,
                        onQueryRadio = viewModel::queryRadioIdentity,
                        onToggleRemoteMic = { viewModel.audioEngine.setRemoteMicEnabled(!audioState.remoteMicEnabled) },
                        onToggleRecord = {
                            if (audioState.isRecording) viewModel.audioEngine.stopRecording()
                            else viewModel.audioEngine.startRecording("${activeChannel.rxMhzFormatted()}MHz_${activeChannel.name}")
                        },
                        onDtmfKey = viewModel::triggerDtmfKey,
                        onToneBurst1750 = { viewModel.triggerToneBurst1750(true) },
                        onPowerOff = viewModel::sendPowerOff,
                        onToggleDualWatch = viewModel::toggleDualWatchLive,
                        onToggleSquelch = viewModel::toggleSquelchLive
                    )

                    AppTab.SCAN -> ScanScreen(
                        liveState = liveState,
                        audioState = audioState,
                        sweepState = sweepState,
                        onSetMode = viewModel::setSweepMode,
                        onSetBankFilter = viewModel::setChannelBankFilter,
                        onSetHitAction = viewModel::setSweepHitAction,
                        onSelectPreset = viewModel::selectSweepPreset,
                        onSetCustomRange = viewModel::setCustomSweepRange,
                        onSetDwellMs = viewModel::setSweepDwellMs,
                        onSetThresholdDb = viewModel::setSweepThresholdDb,
                        onSetAutoNoiseFloor = viewModel::setSweepAutoNoiseFloor,
                        onSetSnrMarginDb = viewModel::setSweepSnrMarginDb,
                        onSetRfThresholdDbm = viewModel::setSweepRfThresholdDbm,
                        onSetAutoRecord = viewModel::setSweepAutoRecord,
                        onSetAutoFingerprint = viewModel::setSweepAutoFingerprint,
                        onCalibrateFloor = viewModel::calibrateSweepNoiseFloor,
                        onToggleSweep = viewModel::toggleSweep,
                        onHoldCurrentHit = {
                            viewModel.holdCurrentHitAndStop()
                            currentTab = AppTab.RADIO
                        },
                        onResumeFromPause = viewModel::resumeSweepFromPause,
                        onClearHits = viewModel::clearSweepHits,
                        onTuneHit = { hit ->
                            viewModel.tuneToSweepHit(hit)
                            currentTab = AppTab.RADIO
                        },
                        onSaveHit = viewModel::saveSweepHitToChannel,
                        onIgnoreFreq = viewModel::ignoreSweepFreq,
                        onClearIgnored = viewModel::clearIgnoredFreqs
                    )

                    AppTab.AUDIO -> AudioScreen(
                        liveState = liveState,
                        audioState = audioState,
                        activeChannel = activeChannel,
                        onTogglePlayOnPhone = viewModel::setPlayRadioOnPhoneEnabled,
                        onToggleRadioSpeakerMute = viewModel::setRadioSpeakerMuted,
                        onReconnectClassicBt = viewModel::requestClassicBtReconnect,
                        onPhoneGainChange = viewModel.audioEngine::setPhoneSpeakerGain,
                        onSelectFilterPreset = viewModel.audioEngine::setFilterPreset,
                        onToggleNoiseBlanker = viewModel.audioEngine::setNoiseBlankerEnabled,
                        onToggleAutoNotch = viewModel.audioEngine::setAutoNotchEnabled,
                        onToggleApplyFilterToRecordings = viewModel.audioEngine::setApplyFilterToRecordings,
                        onToggleRemoteMic = viewModel.audioEngine::setRemoteMicEnabled,
                        onToggleBtSco = viewModel.audioEngine::setBluetoothScoRouting,
                        onOpenBtSettings = {
                            context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
                        },
                        onToggleAutoRecordPtt = viewModel.audioEngine::setAutoRecordOnPtt,
                        onToggleAutoRecordRx = viewModel.audioEngine::setAutoRecordRxEnabled,
                        onRxRecordThresholdChange = viewModel.audioEngine::setRxRecordThresholdDb,
                        onRxRecordHangChange = viewModel.audioEngine::setRxRecordHangSec,
                        onToggleRecording = {
                            if (audioState.isRecording) viewModel.audioEngine.stopRecording()
                            else viewModel.audioEngine.startRecording("${activeChannel.rxMhzFormatted()}MHz_${activeChannel.name}")
                        },
                        onToggleVox = viewModel.audioEngine::setVoxEnabled,
                        onVoxThresholdChange = viewModel.audioEngine::setVoxThreshold,
                        onVoxHangChange = viewModel.audioEngine::setVoxHangSec,
                        onPlayRecording = viewModel.audioEngine::togglePlayRecording,
                        onShareRecording = ::shareRecording,
                        onDeleteRecording = viewModel.audioEngine::deleteRecording
                    )

                    AppTab.CHANNELS -> ChannelsScreen(
                        liveState = liveState,
                        channels = channels,
                        onReadRadio = viewModel::readFromRadio,
                        onWriteRadio = viewModel::writeToRadio,
                        onImportChirpCsv = { importCsvLauncher.launch(arrayOf("text/*", "*/*")) },
                        onExportChirpCsv = { exportCsvLauncher.launch("TID_H8_Gen4_Channels.csv") },
                        onLoadGmrsPack = viewModel::loadGmrsPresetPack,
                        onLoadNoaaPack = viewModel::loadNoaaPresetPack,
                        onLoadCbPack = viewModel::loadCbPresetPack,
                        onTuneChannel = { idx ->
                            viewModel.tuneVfoToChannel(idx)
                            currentTab = AppTab.RADIO
                        },
                        onSaveChannel = viewModel::updateChannel,
                        onClearChannel = viewModel::clearChannel
                    )

                    AppTab.SETTINGS -> SettingsScreen(
                        liveState = liveState,
                        settings = settings,
                        onUpdateSettings = viewModel::updateSettings,
                        onPullSettings = { viewModel.pullSettingsOnly(silent = false) },
                        onPushSettings = { viewModel.pushSettingsOnly(quietToast = false) },
                        onToggleAutoSync = viewModel::setAutoSyncSettings,
                        onToggleAutoOptimizeScan = viewModel::setAutoOptimizeForScan
                    )

                    AppTab.TOOLS -> ToolsScreen(
                        liveState = liveState,
                        packetLogs = packetLogs,
                        smsMessages = smsMessages,
                        onSelectServiceTarget = viewModel::setActiveServiceTarget,
                        onSelectHandshake = viewModel::setHandshakeProfile,
                        onSendAscii = viewModel::sendAsciiCommand,
                        onSendRawHex = viewModel::sendRawHex,
                        onClearLogs = viewModel::clearLogs,
                        onTransmitCw = viewModel::transmitCwBeacon,
                        onToneBurst1750 = { viewModel.triggerToneBurst1750(true) },
                        onSendOrSaveSms = viewModel::sendOrSaveSms,
                        onDeleteSms = viewModel::deleteSms,
                        onQuickTuneNoaa = { name, freqHz ->
                            viewModel.updateChannel(
                                ChannelMemory(
                                    index = 199,
                                    name = name.take(12),
                                    rxFreqHz = freqHz,
                                    txFreqHz = 0L,
                                    power = TxPower.LOW
                                )
                            )
                            viewModel.tuneVfoToChannel(199)
                            currentTab = AppTab.RADIO
                        },
                        v3DiagOutput = v3DiagOutput,
                        modemState = modemState,
                        usbFlasherState = usbFlasherState,
                        cloudUpdateState = cloudUpdateState,
                        hamState = hamState,
                        onRunV3DiagInfo = viewModel::runV3DiagInfo,
                        onRunV3BkRegRead = viewModel::runV3BkRegRead,
                        onRunV3MemRead = viewModel::runV3MemRead,
                        onRunV3SweepBench = viewModel::runV3SweepBenchmark,
                        onSetSdrRfGain = viewModel::setSdrRfGainMode,
                        onSetSdrAfMode = viewModel::setSdrAfMode,
                        onSetSdrAfGain = viewModel::setSdrAfGain,
                        onSetSdrCompander = viewModel::setSdrCompanderEnabled,
                        onSetSdrScrambler = viewModel::setSdrScramblerEnabled,
                        onSetSdrScramblerHz = viewModel::setSdrScramblerHz,
                        onSetBtTxPower = viewModel::setBtTxPowerLevel,
                        onRunSdrToneScan = viewModel::runSdrToneScan,
                        onToggleDtmfWatch = viewModel::toggleDtmfWatch,
                        onClearDtmfLogs = viewModel::clearDtmfLogs,
                        onProbeModemStatus = viewModel::probeModemStatusOnce,
                        onSelectFskPreset = viewModel::setFskPreset,
                        onSetFskSyncHex = viewModel::setCustomFskSyncHex,
                        onToggleFskSniffer = viewModel::toggleFskSniffer,
                        onClearFskPackets = viewModel::clearFskPackets,
                        onReadRadioFlashSms = viewModel::readRadioFlashSms,
                        onGrabPixelGps = viewModel::grabPixelGpsLocation,
                        onSetManualGpsPin = viewModel::setManualGpsPin,
                        onToggleMeshAutoRelay = viewModel::toggleMeshAutoRelay,
                        onToggleMeshAutoAck = viewModel::toggleMeshAutoAck,
                        onSetMeshTtlHops = viewModel::setMeshTtlHops,
                        onSetSketchPixel = viewModel::setSketchPixel,
                        onClearSketchPad = viewModel::clearSketchPad,
                        onSendMeshSketch = viewModel::sendMeshSketch,
                        onRefreshUsbFlasher = viewModel::refreshUsbFlasherDevice,
                        onRequestUsbPermission = viewModel::requestUsbFlasherPermission,
                        onProbeUsbBootloader = viewModel::probeUsbBootloader,
                        onSelectBundledFirmware = viewModel::loadBundledFirmwareAsset,
                        onPickFirmwareFile = { pickFirmwareLauncher.launch(arrayOf("*/*")) },
                        onSetUsbAutoReboot = viewModel::setUsbAutoReboot,
                        onBackupUsbFlash = {
                            viewModel.backupUsbFlash { bytes, sha ->
                                pendingBackupBytes = bytes
                                saveFlashBackupLauncher.launch("TD-H8-Gen4_backup_${sha.take(8)}.bin")
                            }
                        },
                        onStartUsbFlash = viewModel::startUsbFirmwareFlash,
                        onSetCloudRepoSlug = viewModel::setCloudRepoSlug,
                        onSetCloudAutoCheck = viewModel::setCloudAutoCheckOnLaunch,
                        onCheckGitHubUpdates = { viewModel.checkGitHubUpdates(silent = false) },
                        onDownloadAndInstallApk = { viewModel.downloadAndInstallApkUpdate(::installDownloadedApk) },
                        onDownloadCloudFirmware = viewModel::downloadCloudFirmwareForFlasher,
                        onQuickTuneFreqMhz = viewModel::setActiveFrequencyDirect,
                        onToggleAprsListen = viewModel::toggleAprsListen,
                        onToggleKissServer = viewModel::toggleKissTncServer,
                        onSetAprsCallsign = viewModel::setAprsCallsign,
                        onSetAprsPath = viewModel::setAprsPath,
                        onClearAprsPackets = viewModel::clearAprsPackets,
                        onRunAprsLoopback = viewModel::runAprsLoopbackTest,
                        onSendAprsBeacon = viewModel::sendAprsBeacon,
                        onToggleRigctld = viewModel::toggleRigctldServer,
                        onSetRigctldAllowPtt = viewModel::setRigctldAllowPtt,
                        onToggleSstvListen = viewModel::toggleSstvListen,
                        onSelectSstvMode = viewModel::setSstvMode,
                        onForceSstvSync = viewModel::forceStartSstvSync,
                        onRunSstvLoopback = viewModel::runSstvLoopbackTest,
                        onSaveSstvPng = { exportSstvPngLauncher.launch("TD-H8_SSTV_${System.currentTimeMillis() / 1000}.png") },
                        onToggleCwListen = viewModel::toggleCwListen,
                        onSetCwPitchHz = viewModel::setCwPitchHz,
                        onClearCwDecoded = viewModel::clearCwDecoded,
                        onRunCwLoopback = viewModel::runCwLoopbackTest,
                        onAddQsoLog = viewModel::addQsoLogEntry,
                        onLogAprsAsQso = viewModel::logAprsPacketAsQso,
                        onDeleteQsoLog = viewModel::deleteQsoLogEntry,
                        onExportAdif = { exportAdifLauncher.launch("H8Link_QSO_Logbook.adi") }
                    )
                }
            }
        }
    }

    if (showConnectionSheet) {
        ConnectionSheet(
            liveState = liveState,
            devices = scannedDevices,
            onDismiss = {
                viewModel.stopBleScan()
                showConnectionSheet = false
            },
            onStartScan = viewModel::startBleScan,
            onStopScan = viewModel::stopBleScan,
            onConnectBle = viewModel::connectBle,
            onConnectSpp = viewModel::connectClassicSpp,
            onEnableSimulator = viewModel::enableVirtualSimulator,
            onOpenBtSettings = {
                context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
            }
        )
    }
}
