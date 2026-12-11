package com.tidradio.h8link.ui.screens

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tidradio.h8link.ham.AprsPacket
import com.tidradio.h8link.ham.SstvMode
import com.tidradio.h8link.model.*
import com.tidradio.h8link.protocol.H8MeshCodec
import com.tidradio.h8link.protocol.H8Protocol
import com.tidradio.h8link.ui.components.StatusPill
import com.tidradio.h8link.ui.theme.H8Colors
import com.tidradio.h8link.update.CloudReleaseAsset
import java.util.Locale

@Composable
fun ToolsScreen(
    liveState: LiveRadioState,
    packetLogs: List<PacketLogEntry>,
    smsMessages: List<SmsMessage>,
    onSelectServiceTarget: (BleServiceTarget) -> Unit,
    onSelectHandshake: (HandshakeProfile) -> Unit,
    onSendAscii: (String) -> Unit,
    onSendRawHex: (String) -> Unit,
    onClearLogs: () -> Unit,
    onTransmitCw: (String, Int, Double, Boolean) -> Unit,
    onToneBurst1750: () -> Unit,
    onSendOrSaveSms: (String, String, Boolean, Double?, Double?) -> Unit,
    onDeleteSms: (Long) -> Unit,
    onQuickTuneNoaa: (String, Long) -> Unit,
    v3DiagOutput: String = "",
    modemState: ModemMonitorState = ModemMonitorState(),
    usbFlasherState: UsbFlasherState = UsbFlasherState(),
    cloudUpdateState: CloudUpdateState = CloudUpdateState(),
    hamState: HamSuiteState = HamSuiteState(),
    onRunV3DiagInfo: () -> Unit = {},
    onRunV3BkRegRead: (String) -> Unit = {},
    onRunV3MemRead: (String, Int) -> Unit = { _, _ -> },
    onRunV3SweepBench: () -> Unit = {},
    onSetSdrRfGain: (Int) -> Unit = {},
    onSetSdrAfMode: (Int) -> Unit = {},
    onSetSdrAfGain: (Int) -> Unit = {},
    onSetSdrCompander: (Boolean) -> Unit = {},
    onSetSdrScrambler: (Boolean) -> Unit = {},
    onSetSdrScramblerHz: (Int) -> Unit = {},
    onSetBtTxPower: (Int) -> Unit = {},
    onRunSdrToneScan: () -> Unit = {},
    onToggleDtmfWatch: () -> Unit = {},
    onClearDtmfLogs: () -> Unit = {},
    onProbeModemStatus: () -> Unit = {},
    onSelectFskPreset: (FskModemPreset) -> Unit = {},
    onSetFskSyncHex: (String) -> Unit = {},
    onToggleFskSniffer: () -> Unit = {},
    onClearFskPackets: () -> Unit = {},
    onReadRadioFlashSms: () -> Unit = {},
    onGrabPixelGps: () -> Unit = {},
    onSetManualGpsPin: (Double?, Double?) -> Unit = { _, _ -> },
    onToggleMeshAutoRelay: (Boolean) -> Unit = {},
    onToggleMeshAutoAck: (Boolean) -> Unit = {},
    onSetMeshTtlHops: (Int) -> Unit = {},
    onSetSketchPixel: (Int, Int, Boolean) -> Unit = { _, _, _ -> },
    onClearSketchPad: () -> Unit = {},
    onSendMeshSketch: (String, Boolean) -> Unit = { _, _ -> },
    onRefreshUsbFlasher: () -> Unit = {},
    onRequestUsbPermission: () -> Unit = {},
    onProbeUsbBootloader: () -> Unit = {},
    onSelectBundledFirmware: (String, String) -> Unit = { _, _ -> },
    onPickFirmwareFile: () -> Unit = {},
    onSetUsbAutoReboot: (Boolean) -> Unit = {},
    onBackupUsbFlash: () -> Unit = {},
    onStartUsbFlash: () -> Unit = {},
    onSetCloudRepoSlug: (String) -> Unit = {},
    onSetCloudAutoCheck: (Boolean) -> Unit = {},
    onCheckGitHubUpdates: () -> Unit = {},
    onDownloadAndInstallApk: () -> Unit = {},
    onDownloadCloudFirmware: (CloudReleaseAsset) -> Unit = {},
    onQuickTuneFreqMhz: (Double) -> Unit = {},
    onToggleAprsListen: () -> Unit = {},
    onToggleKissServer: () -> Unit = {},
    onSetAprsCallsign: (String) -> Unit = {},
    onSetAprsPath: (String) -> Unit = {},
    onClearAprsPackets: () -> Unit = {},
    onRunAprsLoopback: () -> Unit = {},
    onSendAprsBeacon: (String, Boolean) -> Unit = { _, _ -> },
    onToggleRigctld: () -> Unit = {},
    onSetRigctldAllowPtt: (Boolean) -> Unit = {},
    onToggleSstvListen: () -> Unit = {},
    onSelectSstvMode: (SstvMode) -> Unit = {},
    onForceSstvSync: () -> Unit = {},
    onRunSstvLoopback: () -> Unit = {},
    onSaveSstvPng: () -> Unit = {},
    onToggleCwListen: () -> Unit = {},
    onSetCwPitchHz: (Int) -> Unit = {},
    onClearCwDecoded: () -> Unit = {},
    onRunCwLoopback: () -> Unit = {},
    onAddQsoLog: (String, String, String, String, String, String) -> Unit = { _, _, _, _, _, _ -> },
    onLogAprsAsQso: (AprsPacket) -> Unit = {},
    onDeleteQsoLog: (Long) -> Unit = {},
    onExportAdif: () -> Unit = {}
) {
    var activeToolTab by remember { mutableIntStateOf(0) }
    val toolTabs = listOf("Protocol Lab", "Ham Suite", "Modem & DTMF", "RF Mesh / SMS", "USB Flasher", "CW / Tones", "NOAA & Bands")

    Column(modifier = Modifier.fillMaxSize()) {
        // Sub-tab selector
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            toolTabs.forEachIndexed { idx, label ->
                FilterChip(
                    selected = activeToolTab == idx,
                    onClick = { activeToolTab = idx },
                    label = { Text(label, fontWeight = FontWeight.SemiBold) }
                )
            }
        }

        when (activeToolTab) {
            0 -> ProtocolLabSection(
                liveState = liveState,
                packetLogs = packetLogs,
                v3DiagOutput = v3DiagOutput,
                onRunV3DiagInfo = onRunV3DiagInfo,
                onRunV3BkRegRead = onRunV3BkRegRead,
                onRunV3MemRead = onRunV3MemRead,
                onRunV3SweepBench = onRunV3SweepBench,
                onSetSdrRfGain = onSetSdrRfGain,
                onSetSdrAfMode = onSetSdrAfMode,
                onSetSdrAfGain = onSetSdrAfGain,
                onSetSdrCompander = onSetSdrCompander,
                onSetSdrScrambler = onSetSdrScrambler,
                onSetSdrScramblerHz = onSetSdrScramblerHz,
                onSetBtTxPower = onSetBtTxPower,
                onRunSdrToneScan = onRunSdrToneScan,
                onSelectServiceTarget = onSelectServiceTarget,
                onSelectHandshake = onSelectHandshake,
                onSendAscii = onSendAscii,
                onSendRawHex = onSendRawHex,
                onClearLogs = onClearLogs
            )
            1 -> HamSuiteSection(
                hamState = hamState,
                modemState = modemState,
                onQuickTuneFreqMhz = onQuickTuneFreqMhz,
                onGrabPixelGps = onGrabPixelGps,
                onToggleAprsListen = onToggleAprsListen,
                onToggleKissServer = onToggleKissServer,
                onSetAprsCallsign = onSetAprsCallsign,
                onSetAprsPath = onSetAprsPath,
                onClearAprsPackets = onClearAprsPackets,
                onRunAprsLoopback = onRunAprsLoopback,
                onSendAprsBeacon = onSendAprsBeacon,
                onToggleRigctld = onToggleRigctld,
                onSetRigctldAllowPtt = onSetRigctldAllowPtt,
                onToggleSstvListen = onToggleSstvListen,
                onSelectSstvMode = onSelectSstvMode,
                onForceSstvSync = onForceSstvSync,
                onRunSstvLoopback = onRunSstvLoopback,
                onSaveSstvPng = onSaveSstvPng,
                onToggleCwListen = onToggleCwListen,
                onSetCwPitchHz = onSetCwPitchHz,
                onClearCwDecoded = onClearCwDecoded,
                onRunCwLoopback = onRunCwLoopback,
                onAddQsoLog = onAddQsoLog,
                onLogAprsAsQso = onLogAprsAsQso,
                onDeleteQsoLog = onDeleteQsoLog,
                onExportAdif = onExportAdif
            )
            2 -> ModemAndDtmfSection(
                liveState = liveState,
                modemState = modemState,
                onToggleDtmfWatch = onToggleDtmfWatch,
                onClearDtmfLogs = onClearDtmfLogs,
                onProbeModemStatus = onProbeModemStatus,
                onRunSdrToneScan = onRunSdrToneScan,
                onSelectFskPreset = onSelectFskPreset,
                onSetFskSyncHex = onSetFskSyncHex,
                onToggleFskSniffer = onToggleFskSniffer,
                onClearFskPackets = onClearFskPackets,
                onReadRadioFlashSms = onReadRadioFlashSms
            )
            3 -> RfSmsSection(
                liveState = liveState,
                modemState = modemState,
                smsMessages = smsMessages,
                onToggleFskSniffer = onToggleFskSniffer,
                onGrabPixelGps = onGrabPixelGps,
                onSetManualGpsPin = onSetManualGpsPin,
                onToggleMeshAutoRelay = onToggleMeshAutoRelay,
                onToggleMeshAutoAck = onToggleMeshAutoAck,
                onSetMeshTtlHops = onSetMeshTtlHops,
                onSetSketchPixel = onSetSketchPixel,
                onClearSketchPad = onClearSketchPad,
                onSendMeshSketch = onSendMeshSketch,
                onSendOrSaveSms = onSendOrSaveSms,
                onDeleteSms = onDeleteSms
            )
            4 -> UsbFlasherSection(
                state = usbFlasherState,
                cloudState = cloudUpdateState,
                onRefreshUsb = onRefreshUsbFlasher,
                onRequestUsbPermission = onRequestUsbPermission,
                onProbeChip = onProbeUsbBootloader,
                onSelectBundled = onSelectBundledFirmware,
                onPickFile = onPickFirmwareFile,
                onSetAutoReboot = onSetUsbAutoReboot,
                onBackupFlash = onBackupUsbFlash,
                onStartFlash = onStartUsbFlash,
                onSetCloudRepoSlug = onSetCloudRepoSlug,
                onSetCloudAutoCheck = onSetCloudAutoCheck,
                onCheckGitHubUpdates = onCheckGitHubUpdates,
                onDownloadAndInstallApk = onDownloadAndInstallApk,
                onDownloadCloudFirmware = onDownloadCloudFirmware
            )
            5 -> CwAndTonesSection(
                onTransmitCw = onTransmitCw,
                onToneBurst1750 = onToneBurst1750
            )
            6 -> NoaaAndBandPlanSection(
                onQuickTuneNoaa = onQuickTuneNoaa
            )
        }
    }
}

@Composable
private fun ProtocolLabSection(
    liveState: LiveRadioState,
    packetLogs: List<PacketLogEntry>,
    v3DiagOutput: String,
    onRunV3DiagInfo: () -> Unit,
    onRunV3BkRegRead: (String) -> Unit,
    onRunV3MemRead: (String, Int) -> Unit,
    onRunV3SweepBench: () -> Unit,
    onSetSdrRfGain: (Int) -> Unit,
    onSetSdrAfMode: (Int) -> Unit,
    onSetSdrAfGain: (Int) -> Unit,
    onSetSdrCompander: (Boolean) -> Unit,
    onSetSdrScrambler: (Boolean) -> Unit,
    onSetSdrScramblerHz: (Int) -> Unit,
    onSetBtTxPower: (Int) -> Unit,
    onRunSdrToneScan: () -> Unit,
    onSelectServiceTarget: (BleServiceTarget) -> Unit,
    onSelectHandshake: (HandshakeProfile) -> Unit,
    onSendAscii: (String) -> Unit,
    onSendRawHex: (String) -> Unit,
    onClearLogs: () -> Unit
) {
    var cmdInput by remember { mutableStateOf("AT+GMR") }
    var hexMode by remember { mutableStateOf(false) }
    var bkRegInput by remember { mutableStateOf("67") }
    var memAddrInput by remember { mutableStateOf("00010F6D") }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // H8-Link v3.1 Digital Hardware Diagnostics & Introspection Deck
        item {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = H8Colors.SurfaceCard,
                border = BorderStroke(1.dp, if (liveState.hasV3DigitalSubsystem) H8Colors.CyanTelemetry.copy(alpha = 0.55f) else H8Colors.BorderSubtle),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "H8-LINK v3 HARDWARE DIAGNOSTICS",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = H8Colors.CyanTelemetry,
                            letterSpacing = 1.sp
                        )
                        StatusPill(
                            text = if (liveState.hasV3DigitalSubsystem) String.format(Locale.US, "BK 0x%04X", liveState.bk4819ChipId) else "OFFLINE",
                            textColor = if (liveState.hasV3DigitalSubsystem) H8Colors.BgObsidian else H8Colors.TextMuted,
                            bgColor = if (liveState.hasV3DigitalSubsystem) H8Colors.CyanTelemetry else H8Colors.SurfaceElevated
                        )
                    }
                    if (liveState.hasV3DigitalSubsystem) {
                        Text(
                            String.format(
                                Locale.US,
                                "LIVE BK4819: RSSI %d dBm • Noise %d • Glitch %d • AF_AMP %d",
                                liveState.rssiDbm, liveState.bkNoise, liveState.bkGlitch, liveState.bkAfAmp
                            ),
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            color = H8Colors.RxGreen
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        AssistChip(onClick = onRunV3DiagInfo, label = { Text("DIAG_INFO", fontFamily = FontFamily.Monospace, fontSize = 11.sp) })
                        AssistChip(onClick = { onRunV3BkRegRead("67") }, label = { Text("BK REG_67", fontFamily = FontFamily.Monospace, fontSize = 11.sp) })
                        AssistChip(onClick = { onRunV3BkRegRead("30") }, label = { Text("BK REG_30", fontFamily = FontFamily.Monospace, fontSize = 11.sp) })
                        AssistChip(onClick = { onRunV3MemRead("00010F6D", 16) }, label = { Text("RAM Settings", fontFamily = FontFamily.Monospace, fontSize = 11.sp) })
                        AssistChip(onClick = { onRunV3MemRead("001E19C0", 16) }, label = { Text("JL_ADDA", fontFamily = FontFamily.Monospace, fontSize = 11.sp) })
                        AssistChip(onClick = onRunV3SweepBench, label = { Text("32ch Sweep", fontFamily = FontFamily.Monospace, fontSize = 11.sp) })
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedTextField(
                            value = bkRegInput,
                            onValueChange = { bkRegInput = it.take(4) },
                            label = { Text("BK Reg", fontSize = 10.sp) },
                            singleLine = true,
                            modifier = Modifier.weight(0.75f)
                        )
                        FilledTonalButton(onClick = { onRunV3BkRegRead(bkRegInput) }, shape = RoundedCornerShape(10.dp)) {
                            Text("Read", fontSize = 11.sp)
                        }
                        OutlinedTextField(
                            value = memAddrInput,
                            onValueChange = { memAddrInput = it.take(10) },
                            label = { Text("RAM/MMIO", fontSize = 10.sp) },
                            singleLine = true,
                            modifier = Modifier.weight(1.25f)
                        )
                        FilledTonalButton(onClick = { onRunV3MemRead(memAddrInput, 16) }, shape = RoundedCornerShape(10.dp)) {
                            Text("Peek", fontSize = 11.sp)
                        }
                    }
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = H8Colors.LcdBackground,
                        border = BorderStroke(1.dp, H8Colors.BorderSubtle),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = v3DiagOutput,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp,
                            color = H8Colors.CyanTelemetry,
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                }
            }
        }

        // SDR-Style BK4819 Live DSP Controls (RF Gain/Atten, Tone Scanner, AF Demod Router & DAC Trim)
        item {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = H8Colors.SurfaceCard,
                border = BorderStroke(1.dp, if (liveState.hasV3DigitalSubsystem) H8Colors.RxGreen.copy(alpha = 0.5f) else H8Colors.BorderSubtle),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "SDR / BK4819 LIVE DSP CONTROLS",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = H8Colors.RxGreen,
                            letterSpacing = 1.sp
                        )
                        FilledTonalButton(
                            onClick = onRunSdrToneScan,
                            enabled = liveState.hasV3DigitalSubsystem,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.height(30.dp)
                        ) {
                            Text("Scan CTCSS/DCS", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                    if (liveState.sdrToneScanResult.isNotBlank()) {
                        Text(
                            liveState.sdrToneScanResult,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            color = H8Colors.AmberPrimary
                        )
                    }
                    Text("RF Gain / Front-End Attenuator (REG_10..13):", fontSize = 11.sp, color = H8Colors.TextSecondary)
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        listOf(0 to "Auto AGC", 1 to "Max DX", 2 to "Med -12dB", 3 to "Atten -24dB", 4 to "Hard -36dB").forEach { (id, lbl) ->
                            FilterChip(
                                selected = liveState.sdrRfGainMode == id,
                                onClick = { onSetSdrRfGain(id) },
                                enabled = liveState.hasV3DigitalSubsystem,
                                label = { Text(lbl, fontSize = 11.sp) }
                            )
                        }
                    }
                    Text("AF Demod Output Route (REG_47):", fontSize = 11.sp, color = H8Colors.TextSecondary)
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        listOf(1 to "FM", 2 to "AM", 3 to "Baseband", 6 to "Raw Disc", 7 to "1kHz Tone").forEach { (id, lbl) ->
                            FilterChip(
                                selected = liveState.sdrAfMode == id,
                                onClick = { onSetSdrAfMode(id) },
                                enabled = liveState.hasV3DigitalSubsystem,
                                label = { Text(lbl, fontSize = 11.sp) }
                            )
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("BK4819 AF DAC Trim (REG_48):", fontSize = 11.sp, color = H8Colors.TextSecondary)
                        Text("${liveState.sdrAfGain} / 15", fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = H8Colors.AmberPrimary)
                    }
                    Slider(
                        value = liveState.sdrAfGain.toFloat(),
                        onValueChange = { onSetSdrAfGain(it.toInt()) },
                        valueRange = 0f..15f,
                        steps = 14,
                        enabled = liveState.hasV3DigitalSubsystem
                    )
                    HorizontalDivider(color = H8Colors.BorderSubtle)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("AF Compander (REG_31)", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = H8Colors.TextPrimary)
                            Text("Hardware dynamic range companding", fontSize = 10.sp, color = H8Colors.TextMuted)
                        }
                        Switch(
                            checked = liveState.sdrCompanderEnabled,
                            onCheckedChange = onSetSdrCompander,
                            enabled = liveState.hasV3DigitalSubsystem
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("RX Voice Descrambler (REG_31 / 71)", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = H8Colors.TextPrimary)
                            Text("Frequency-inversion carrier: ${liveState.sdrScramblerHz} Hz", fontFamily = FontFamily.Monospace, fontSize = 10.sp, color = H8Colors.CyanTelemetry)
                        }
                        Switch(
                            checked = liveState.sdrScramblerEnabled,
                            onCheckedChange = onSetSdrScrambler,
                            enabled = liveState.hasV3DigitalSubsystem
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        listOf(2600, 2800, 3000, 3200, 3300, 3500).forEach { hz ->
                            FilterChip(
                                selected = liveState.sdrScramblerHz == hz,
                                onClick = { onSetSdrScramblerHz(hz) },
                                enabled = liveState.hasV3DigitalSubsystem,
                                label = { Text("${hz}Hz", fontFamily = FontFamily.Monospace, fontSize = 10.sp) }
                            )
                        }
                    }
                    HorizontalDivider(color = H8Colors.BorderSubtle)
                    Text("Bluetooth RF TX Power Ramp (v3.4 • RAM 0xBC26):", fontSize = 11.sp, color = H8Colors.TextSecondary)
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        listOf(0 to "Factory", 1 to "Range Boost", 2 to "Max 0xA8").forEach { (lvl, lbl) ->
                            FilterChip(
                                selected = liveState.btTxPowerLevel == lvl,
                                onClick = { onSetBtTxPower(lvl) },
                                enabled = liveState.hasV3DigitalSubsystem && liveState.v3ProtoVer >= 0x34,
                                label = { Text(lbl, fontSize = 11.sp) }
                            )
                        }
                    }
                }
            }
        }
        // Discovered GATT Services & Target Selector
        item {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = H8Colors.SurfaceCard,
                border = BorderStroke(1.dp, H8Colors.BorderSubtle),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("BLE GATT TARGET & CPS HANDSHAKE", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = H8Colors.AmberPrimary, letterSpacing = 1.sp)
                    if (liveState.discoveredServices.isNotEmpty()) {
                        Text(
                            "Discovered: ${liveState.discoveredServices.joinToString(" • ")}",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            color = H8Colors.CyanTelemetry
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        BleServiceTarget.entries.forEach { target ->
                            FilterChip(
                                selected = liveState.activeServiceTarget == target,
                                onClick = { onSelectServiceTarget(target) },
                                label = { Text("0x${target.serviceShort}", fontFamily = FontFamily.Monospace, fontSize = 11.sp) }
                            )
                        }
                    }
                    Text("EEPROM Clone Handshake Profile:", fontSize = 11.sp, color = H8Colors.TextSecondary)
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        HandshakeProfile.entries.forEach { prof ->
                            FilterChip(
                                selected = liveState.handshakeProfile == prof,
                                onClick = { onSelectHandshake(prof) },
                                label = { Text(prof.label, fontSize = 11.sp) }
                            )
                        }
                    }
                }
            }
        }

        // Quick-send Firmware AT Commands + Raw Terminal
        item {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = H8Colors.SurfaceCard,
                border = BorderStroke(1.dp, H8Colors.BorderSubtle),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("LIVE COMMAND CONSOLE", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = H8Colors.CyanTelemetry, letterSpacing = 1.sp)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(if (hexMode) "HEX" else "ASCII", fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = H8Colors.AmberPrimary)
                            Spacer(Modifier.width(6.dp))
                            Switch(checked = hexMode, onCheckedChange = { hexMode = it })
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        listOf(
                            H8Protocol.CMD_VERSION,
                            H8Protocol.CMD_NAME_QUERY,
                            H8Protocol.CMD_BAUD_QUERY,
                            H8Protocol.CMD_MPTT_ON,
                            H8Protocol.CMD_MPTT_OFF,
                            H8Protocol.CMD_BGMODE_ON,
                            H8Protocol.CMD_BGMODE_OFF,
                            H8Protocol.CMD_CH_UP,
                            H8Protocol.CMD_CH_DOWN,
                            H8Protocol.CMD_SPP_PTT_PRESS,
                            H8Protocol.CMD_SPP_PTT_RELEASE
                        ).forEach { cmd ->
                            AssistChip(
                                onClick = { onSendAscii(cmd) },
                                label = { Text(cmd, fontFamily = FontFamily.Monospace, fontSize = 11.sp) }
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedTextField(
                            value = cmdInput,
                            onValueChange = { cmdInput = it },
                            placeholder = { Text(if (hexMode) "e.g. 50 56 4F 4A 48 5C 14" else "e.g. AT+GMR") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        Button(
                            onClick = {
                                if (hexMode) onSendRawHex(cmdInput) else onSendAscii(cmdInput)
                            },
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Icon(Icons.AutoMirrored.Rounded.Send, contentDescription = "Send", modifier = Modifier.size(18.dp))
                        }
                    }
                }
            }
        }

        // Packet Log Header
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("TRAFFIC MONITOR (${packetLogs.size})", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = H8Colors.TextSecondary, letterSpacing = 1.sp)
                TextButton(onClick = onClearLogs) { Text("Clear Log") }
            }
        }

        items(packetLogs, key = { it.id }) { entry ->
            val dirColor = when (entry.direction) {
                "TX" -> H8Colors.AmberPrimary
                "RX" -> H8Colors.RxGreen
                else -> H8Colors.CyanTelemetry
            }
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = H8Colors.LcdBackground,
                border = BorderStroke(0.5.dp, H8Colors.BorderSubtle),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            StatusPill(entry.direction, dirColor, dirColor.copy(alpha = 0.16f))
                            Text(entry.channel, fontFamily = FontFamily.Monospace, fontSize = 10.sp, color = H8Colors.TextSecondary)
                        }
                        Text(entry.timestamp, fontFamily = FontFamily.Monospace, fontSize = 10.sp, color = H8Colors.TextMuted)
                    }
                    Spacer(Modifier.height(3.dp))
                    Text(entry.ascii, fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = H8Colors.TextPrimary)
                    if (entry.hex.isNotEmpty()) {
                        Text(entry.hex, fontFamily = FontFamily.Monospace, fontSize = 10.sp, color = H8Colors.TextSecondary)
                    }
                }
            }
        }

        item { Spacer(Modifier.height(16.dp)) }
    }
}

@Composable
private fun ModemAndDtmfSection(
    liveState: LiveRadioState,
    modemState: ModemMonitorState,
    onToggleDtmfWatch: () -> Unit,
    onClearDtmfLogs: () -> Unit,
    onProbeModemStatus: () -> Unit,
    onRunSdrToneScan: () -> Unit,
    onSelectFskPreset: (FskModemPreset) -> Unit,
    onSetFskSyncHex: (String) -> Unit,
    onToggleFskSniffer: () -> Unit,
    onClearFskPackets: () -> Unit,
    onReadRadioFlashSms: () -> Unit
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // 1. Hardware DTMF / Repeater Control Decoder
        item {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = H8Colors.SurfaceCard,
                border = BorderStroke(1.dp, if (modemState.dtmfWatchActive) H8Colors.RxGreen else H8Colors.BorderSubtle),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("BK4819 HARDWARE DTMF DECODER", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = H8Colors.AmberPrimary, letterSpacing = 1.sp)
                            Text("Decodes 0–9, A–D, *, # directly in RF silicon (REG_24 / REG_0B)", fontSize = 10.sp, color = H8Colors.TextMuted)
                        }
                        Switch(
                            checked = modemState.dtmfWatchActive,
                            onCheckedChange = { onToggleDtmfWatch() },
                            enabled = liveState.hasV3DigitalSubsystem
                        )
                    }

                    // Live LCD DTMF Ticker Tape
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = H8Colors.LcdBackground,
                        border = BorderStroke(1.dp, if (modemState.dtmfWatchActive) H8Colors.RxGreen.copy(alpha = 0.6f) else H8Colors.BorderSubtle),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text(
                                    if (modemState.dtmfWatchActive) "LISTENING • ${liveState.rssiDbm} dBm" else "STANDBY",
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 10.sp,
                                    color = if (modemState.dtmfWatchActive) H8Colors.RxGreen else H8Colors.TextMuted
                                )
                                if (modemState.lastDtmfDigit.isNotBlank()) {
                                    Text("LAST: ${modemState.lastDtmfDigit}", fontFamily = FontFamily.Monospace, fontSize = 10.sp, color = H8Colors.AmberPrimary)
                                }
                            }
                            Text(
                                text = modemState.liveDtmfTicker.ifBlank { if (modemState.dtmfWatchActive) "_ waiting for DTMF tones..." else "Toggle ON to decode live repeater/node tones" },
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.ExtraBold,
                                fontSize = if (modemState.liveDtmfTicker.isNotBlank()) 22.sp else 12.sp,
                                color = if (modemState.liveDtmfTicker.isNotBlank()) H8Colors.AmberPrimary else H8Colors.TextSecondary,
                                letterSpacing = if (modemState.liveDtmfTicker.isNotBlank()) 3.sp else 0.sp
                            )
                        }
                    }

                    Row(modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilledTonalButton(
                            onClick = onProbeModemStatus,
                            enabled = liveState.hasV3DigitalSubsystem,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            modifier = Modifier.height(32.dp)
                        ) { Text("Modem Snapshot", fontSize = 11.sp) }
                        FilledTonalButton(
                            onClick = onRunSdrToneScan,
                            enabled = liveState.hasV3DigitalSubsystem,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            modifier = Modifier.height(32.dp)
                        ) { Text("Scan CTCSS/DCS", fontSize = 11.sp) }
                        if (modemState.dtmfLogs.isNotEmpty() || modemState.liveDtmfTicker.isNotBlank()) {
                            OutlinedButton(
                                onClick = onClearDtmfLogs,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                modifier = Modifier.height(32.dp)
                            ) { Text("Clear", fontSize = 11.sp) }
                        }
                    }

                    if (liveState.sdrToneScanResult.isNotBlank()) {
                        Text(liveState.sdrToneScanResult, fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = H8Colors.CyanTelemetry)
                    }

                    if (modemState.dtmfLogs.isNotEmpty()) {
                        HorizontalDivider(color = H8Colors.BorderSubtle)
                        Text("DECODED DTMF LOG (${modemState.dtmfLogs.size})", fontSize = 10.sp, fontWeight = FontWeight.Bold, color = H8Colors.TextSecondary)
                        modemState.dtmfLogs.take(12).forEach { entry ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(entry.digits, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 14.sp, color = H8Colors.AmberPrimary)
                                Text("${entry.freqMhz} MHz • ${entry.rssiDbm} dBm • ${entry.timestamp}", fontFamily = FontFamily.Monospace, fontSize = 10.sp, color = H8Colors.TextMuted)
                            }
                        }
                    }
                }
            }
        }

        // 2. Hardware BK4819 FSK / FFSK Packet Sniffer
        item {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = H8Colors.SurfaceCard,
                border = BorderStroke(1.dp, if (modemState.fskSnifferActive) H8Colors.CyanTelemetry else H8Colors.BorderSubtle),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("BK4819 FSK / FFSK PACKET SNIFFER", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = H8Colors.CyanTelemetry, letterSpacing = 1.sp)
                            Text("Reads hardware 128B FSK FIFO (REG_58..5F) — zero audio wiring", fontSize = 10.sp, color = H8Colors.TextMuted)
                        }
                        Switch(
                            checked = modemState.fskSnifferActive,
                            onCheckedChange = { onToggleFskSniffer() },
                            enabled = liveState.hasV3DigitalSubsystem
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        FskModemPreset.entries.forEach { preset ->
                            FilterChip(
                                selected = modemState.fskPreset == preset,
                                onClick = { onSelectFskPreset(preset) },
                                label = { Text(preset.label, fontSize = 10.sp) }
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedTextField(
                            value = modemState.customSyncHex,
                            onValueChange = onSetFskSyncHex,
                            label = { Text("4-Byte Sync Hex", fontSize = 10.sp) },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        StatusPill(
                            text = if (modemState.fskSyncDetected) "SYNC LOCK" else if (modemState.fskSnifferActive) "RX ARMED" else "IDLE",
                            textColor = if (modemState.fskSyncDetected) H8Colors.BgObsidian else H8Colors.CyanTelemetry,
                            bgColor = if (modemState.fskSyncDetected) H8Colors.RxGreen else H8Colors.CyanDim
                        )
                    }

                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilledTonalButton(
                            onClick = onReadRadioFlashSms,
                            enabled = liveState.hasV3DigitalSubsystem && liveState.v3ProtoVer >= 0x32,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            modifier = Modifier.height(32.dp)
                        ) { Text("Scan Flash SMS (0xA00000)", fontSize = 11.sp) }
                        if (modemState.fskPackets.isNotEmpty()) {
                            OutlinedButton(
                                onClick = onClearFskPackets,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                modifier = Modifier.height(32.dp)
                            ) { Text("Clear (${modemState.fskPackets.size})", fontSize = 11.sp) }
                        }
                    }

                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = H8Colors.LcdBackground,
                        border = BorderStroke(1.dp, H8Colors.BorderSubtle),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = modemState.fskLastStatus,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp,
                            color = H8Colors.CyanTelemetry,
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                }
            }
        }

        items(modemState.fskPackets, key = { it.id }) { pkt ->
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = H8Colors.SurfaceCard,
                border = BorderStroke(1.dp, if (pkt.crcOk) H8Colors.RxGreen.copy(alpha = 0.5f) else H8Colors.BorderSubtle),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            StatusPill(if (pkt.crcOk) "CRC OK" else "RAW", if (pkt.crcOk) H8Colors.BgObsidian else H8Colors.AmberPrimary, if (pkt.crcOk) H8Colors.RxGreen else H8Colors.AmberDim)
                            Text("${pkt.freqMhz} MHz • ${pkt.rssiDbm} dBm", fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = H8Colors.TextPrimary)
                        }
                        Text(pkt.timestamp, fontFamily = FontFamily.Monospace, fontSize = 10.sp, color = H8Colors.TextMuted)
                    }
                    Text(pkt.decodedText, fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = H8Colors.AmberPrimary)
                    Text(pkt.rawHex, fontFamily = FontFamily.Monospace, fontSize = 9.sp, color = H8Colors.TextSecondary)
                }
            }
        }

        item { Spacer(Modifier.height(16.dp)) }
    }
}

@Composable
private fun RfSmsSection(
    liveState: LiveRadioState,
    modemState: ModemMonitorState,
    smsMessages: List<SmsMessage>,
    onToggleFskSniffer: () -> Unit,
    onGrabPixelGps: () -> Unit,
    onSetManualGpsPin: (Double?, Double?) -> Unit,
    onToggleMeshAutoRelay: (Boolean) -> Unit,
    onToggleMeshAutoAck: (Boolean) -> Unit,
    onSetMeshTtlHops: (Int) -> Unit,
    onSetSketchPixel: (Int, Int, Boolean) -> Unit,
    onClearSketchPad: () -> Unit,
    onSendMeshSketch: (String, Boolean) -> Unit,
    onSendOrSaveSms: (String, String, Boolean, Double?, Double?) -> Unit,
    onDeleteSms: (Long) -> Unit
) {
    val context = LocalContext.current
    var peerId by remember { mutableStateOf("ALL") }
    var text by remember { mutableStateOf("") }
    var folderFilter by remember { mutableStateOf("All") }
    var showManualGpsDialog by remember { mutableStateOf(false) }
    var showSketchPad by remember { mutableStateOf(false) }

    val filtered = remember(smsMessages, folderFilter) {
        if (folderFilter == "All") smsMessages else smsMessages.filter { it.folder == folderFilter }
    }
    val estBytes = 12 + peerId.length + text.length + if (modemState.lastGpsLat != null) 22 else 0
    val estMs = (estBytes * 8 * 1000) / 1200

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Live BK4819 FSK RX Listener Banner
        item {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = H8Colors.SurfaceCard,
                border = BorderStroke(1.dp, if (modemState.fskSnifferActive) H8Colors.RxGreen else H8Colors.BorderSubtle),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            if (modemState.fskSnifferActive) "LIVE FSK INBOX LISTENING" else "OFF-GRID FSK RX LISTENER",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (modemState.fskSnifferActive) H8Colors.RxGreen else H8Colors.CyanTelemetry,
                            letterSpacing = 0.8.sp
                        )
                        Text(
                            "SYNC ${modemState.customSyncHex} • ${modemState.fskPreset.baudLabel} • Auto-decodes texts & GPS pins",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp,
                            color = H8Colors.TextMuted
                        )
                    }
                    Switch(
                        checked = modemState.fskSnifferActive,
                        onCheckedChange = { onToggleFskSniffer() },
                        enabled = liveState.hasV3DigitalSubsystem
                    )
                }
            }
        }

        // H8-Mesh Routing Controls (Auto-ACK, Multi-Hop Relay TTL, & Heard Nodes)
        item {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = H8Colors.SurfaceCard,
                border = BorderStroke(1.dp, H8Colors.BorderSubtle),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        FilterChip(
                            selected = modemState.meshAutoAck,
                            onClick = { onToggleMeshAutoAck(!modemState.meshAutoAck) },
                            label = { Text("Auto-ACK", fontSize = 10.sp) }
                        )
                        FilterChip(
                            selected = modemState.meshAutoRelay,
                            onClick = { onToggleMeshAutoRelay(!modemState.meshAutoRelay) },
                            label = { Text("Mesh Relay", fontSize = 10.sp) }
                        )
                        Text("TTL:", fontFamily = FontFamily.Monospace, fontSize = 10.sp, color = H8Colors.TextMuted)
                        listOf(0, 1, 2, 3).forEach { hops ->
                            FilterChip(
                                selected = modemState.meshTtlHops == hops,
                                onClick = { onSetMeshTtlHops(hops) },
                                label = { Text("${hops}h", fontFamily = FontFamily.Monospace, fontSize = 10.sp) }
                            )
                        }
                    }
                    if (modemState.meshNodes.isNotEmpty()) {
                        Text("HEARD MESH NODES (${modemState.meshNodes.size}) — tap to DM:", fontSize = 10.sp, fontWeight = FontWeight.Bold, color = H8Colors.CyanTelemetry)
                        Row(
                            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            modemState.meshNodes.forEach { node ->
                                AssistChip(
                                    onClick = { peerId = node.nodeId },
                                    label = {
                                        Text(
                                            "ID ${node.nodeId} • ${node.rssiDbm}dBm${if (node.lat != null) " • GPS" else ""}",
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 10.sp
                                        )
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }

        // Compose Off-Grid Text & GPS Pin Card
        item {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = H8Colors.SurfaceCard,
                border = BorderStroke(1.dp, H8Colors.BorderSubtle),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text("OFF-GRID TEXT & GPS PIN (BK4819 FSK)", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = H8Colors.AmberPrimary, letterSpacing = 1.sp)
                        StatusPill("${estBytes}B • ~${estMs}ms", H8Colors.CyanTelemetry, H8Colors.CyanDim)
                    }
                    OutlinedTextField(
                        value = peerId,
                        onValueChange = { if (it.length <= 8) peerId = it },
                        label = { Text("Recipient Radio ID (or ALL)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = text,
                        onValueChange = { if (it.length <= 96) text = it },
                        label = { Text("Message (${text.length}/96)") },
                        minLines = 2,
                        maxLines = 4,
                        modifier = Modifier.fillMaxWidth()
                    )

                    // GPS Pin Attachment Bar
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        AssistChip(
                            onClick = onGrabPixelGps,
                            leadingIcon = { Icon(Icons.Rounded.MyLocation, contentDescription = null, modifier = Modifier.size(16.dp)) },
                            label = { Text("Attach Pixel GPS", fontSize = 11.sp) }
                        )
                        AssistChip(
                            onClick = { showManualGpsDialog = true },
                            leadingIcon = { Icon(Icons.Rounded.EditLocationAlt, contentDescription = null, modifier = Modifier.size(16.dp)) },
                            label = { Text("Manual Pin", fontSize = 11.sp) }
                        )
                        if (modemState.lastGpsLat != null && modemState.lastGpsLon != null) {
                            AssistChip(
                                onClick = { onSetManualGpsPin(null, null) },
                                label = { Text("Clear Pin ×", fontSize = 11.sp, color = H8Colors.TxRed) }
                            )
                        }
                    }
                    if (modemState.gpsStatusText.isNotBlank()) {
                        Text(modemState.gpsStatusText, fontFamily = FontFamily.Monospace, fontSize = 10.sp, color = H8Colors.RxGreen)
                    }

                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = {
                                onSendOrSaveSms(peerId, text, true, modemState.lastGpsLat, modemState.lastGpsLon)
                                text = ""
                            },
                            modifier = Modifier.weight(1f)
                        ) { Text("Save Draft") }
                        Button(
                            onClick = {
                                onSendOrSaveSms(peerId, text, false, modemState.lastGpsLat, modemState.lastGpsLon)
                                text = ""
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.AutoMirrored.Rounded.Send, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(if (liveState.v3ProtoVer >= 0x34) "Send Mesh" else "Frame FSK", fontWeight = FontWeight.Bold)
                        }
                    }
                    OutlinedButton(
                        onClick = { showSketchPad = !showSketchPad },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Rounded.Draw, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(if (showSketchPad) "Hide 32×24 Off-Grid Sketch Pad" else "Open 32×24 Off-Grid Sketch Pad (5 FSK bursts)", fontSize = 11.sp)
                    }
                    if (showSketchPad) {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = H8Colors.LcdBackground,
                            border = BorderStroke(1.dp, H8Colors.AmberPrimary.copy(alpha = 0.6f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("DRAW WITH FINGER (32×24 • 96 bytes over BK4819 FSK):", fontFamily = FontFamily.Monospace, fontSize = 10.sp, color = H8Colors.AmberPrimary)
                                Canvas(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(180.dp)
                                        .pointerInput(Unit) {
                                            detectTapGestures { offset ->
                                                val x = ((offset.x / size.width) * H8MeshCodec.SKETCH_W).toInt().coerceIn(0, H8MeshCodec.SKETCH_W - 1)
                                                val y = ((offset.y / size.height) * H8MeshCodec.SKETCH_H).toInt().coerceIn(0, H8MeshCodec.SKETCH_H - 1)
                                                onSetSketchPixel(x, y, true)
                                            }
                                        }
                                        .pointerInput(Unit) {
                                            detectDragGestures { change, _ ->
                                                change.consume()
                                                val x = ((change.position.x / size.width) * H8MeshCodec.SKETCH_W).toInt().coerceIn(0, H8MeshCodec.SKETCH_W - 1)
                                                val y = ((change.position.y / size.height) * H8MeshCodec.SKETCH_H).toInt().coerceIn(0, H8MeshCodec.SKETCH_H - 1)
                                                onSetSketchPixel(x, y, true)
                                            }
                                        }
                                ) {
                                    val cellW = size.width / H8MeshCodec.SKETCH_W
                                    val cellH = size.height / H8MeshCodec.SKETCH_H
                                    for (y in 0 until H8MeshCodec.SKETCH_H) {
                                        for (x in 0 until H8MeshCodec.SKETCH_W) {
                                            val on = modemState.pendingSketchBits[y * H8MeshCodec.SKETCH_W + x]
                                            drawRect(
                                                color = if (on) Color(0xFFFFB300) else Color(0xFF0A1624),
                                                topLeft = Offset(x * cellW + 0.5f, y * cellH + 0.5f),
                                                size = Size((cellW - 1f).coerceAtLeast(1f), (cellH - 1f).coerceAtLeast(1f))
                                            )
                                        }
                                    }
                                }
                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedButton(onClick = onClearSketchPad, modifier = Modifier.weight(0.8f)) { Text("Clear", fontSize = 11.sp) }
                                    FilledTonalButton(onClick = { onSendMeshSketch(peerId, true) }, modifier = Modifier.weight(1f)) { Text("Save Draft", fontSize = 11.sp) }
                                    Button(onClick = { onSendMeshSketch(peerId, false) }, modifier = Modifier.weight(1.1f)) { Text("Send Sketch", fontSize = 11.sp, fontWeight = FontWeight.Bold) }
                                }
                            }
                        }
                    }
                }
            }
        }

        item {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("All", "Inbox", "Sent", "Draft").forEach { f ->
                    FilterChip(selected = folderFilter == f, onClick = { folderFilter = f }, label = { Text(f) })
                }
            }
        }

        items(filtered, key = { it.id }) { msg ->
            val pillColor = when (msg.folder) {
                "Inbox" -> H8Colors.RxGreen
                "Sent" -> H8Colors.CyanTelemetry
                else -> H8Colors.AmberPrimary
            }
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = H8Colors.SurfaceCard,
                border = BorderStroke(1.dp, H8Colors.BorderSubtle),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            StatusPill(msg.folder.uppercase(Locale.US), pillColor, pillColor.copy(alpha = 0.16f))
                            Text("ID: ${msg.peerId}", fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                            Text("${msg.freqMhz} MHz", fontFamily = FontFamily.Monospace, fontSize = 10.sp, color = H8Colors.TextSecondary)
                            if (msg.rssiDbm != null) {
                                Text("${msg.rssiDbm} dBm", fontFamily = FontFamily.Monospace, fontSize = 10.sp, color = H8Colors.RxGreen)
                            }
                        }
                        IconButton(onClick = { onDeleteSms(msg.id) }, modifier = Modifier.size(28.dp)) {
                            Icon(Icons.Rounded.DeleteOutline, contentDescription = "Delete", tint = H8Colors.TxRed, modifier = Modifier.size(18.dp))
                        }
                    }
                    Text(msg.text, style = MaterialTheme.typography.bodyMedium)
                    if (msg.deliveredAckRssi != null || msg.hopsRemaining > 0) {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (msg.deliveredAckRssi != null) {
                                StatusPill("✓ ACK ${msg.deliveredAckRssi} dBm", H8Colors.BgObsidian, H8Colors.RxGreen)
                            }
                            if (msg.hopsRemaining > 0) {
                                StatusPill("TTL ${msg.hopsRemaining}", H8Colors.CyanTelemetry, H8Colors.CyanDim)
                            }
                        }
                    }
                    if (msg.sketchBitsHex.length == H8MeshCodec.SKETCH_BYTES * 2) {
                        val decodedBits = remember(msg.sketchBitsHex) {
                            val raw = ByteArray(H8MeshCodec.SKETCH_BYTES) { i ->
                                msg.sketchBitsHex.substring(i * 2, i * 2 + 2).toIntOrNull(16)?.toByte() ?: 0
                            }
                            H8MeshCodec.sketchBytesToBits(raw)
                        }
                        Canvas(modifier = Modifier.fillMaxWidth().height(120.dp)) {
                            val cw = size.width / H8MeshCodec.SKETCH_W
                            val ch = size.height / H8MeshCodec.SKETCH_H
                            for (y in 0 until H8MeshCodec.SKETCH_H) {
                                for (x in 0 until H8MeshCodec.SKETCH_W) {
                                    val on = decodedBits[y * H8MeshCodec.SKETCH_W + x]
                                    drawRect(
                                        color = if (on) Color(0xFF00E676) else Color(0xFF06101B),
                                        topLeft = Offset(x * cw, y * ch),
                                        size = Size((cw - 0.5f).coerceAtLeast(1f), (ch - 0.5f).coerceAtLeast(1f))
                                    )
                                }
                            }
                        }
                    }
                    if (msg.gpsLat != null && msg.gpsLon != null) {
                        FilledTonalButton(
                            onClick = {
                                try {
                                    val uri = Uri.parse(String.format(Locale.US, "geo:%.5f,%.5f?q=%.5f,%.5f(H8+Pin)", msg.gpsLat, msg.gpsLon, msg.gpsLat, msg.gpsLon))
                                    context.startActivity(Intent(Intent.ACTION_VIEW, uri))
                                } catch (_: Exception) {}
                            },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            modifier = Modifier.height(30.dp)
                        ) {
                            Icon(Icons.Rounded.Place, contentDescription = null, modifier = Modifier.size(14.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(String.format(Locale.US, "Open Map: %.5f, %.5f", msg.gpsLat, msg.gpsLon), fontFamily = FontFamily.Monospace, fontSize = 10.sp)
                        }
                    }
                    if (msg.rawHex.isNotBlank()) {
                        Text("FSK: ${msg.rawHex.take(72)}${if (msg.rawHex.length > 72) "…" else ""}", fontFamily = FontFamily.Monospace, fontSize = 9.sp, color = H8Colors.TextMuted)
                    }
                    Text(msg.timestamp, fontSize = 10.sp, color = H8Colors.TextMuted, fontFamily = FontFamily.Monospace)
                }
            }
        }
        item { Spacer(Modifier.height(16.dp)) }
    }

    if (showManualGpsDialog) {
        var latIn by remember { mutableStateOf(modemState.lastGpsLat?.let { String.format(Locale.US, "%.5f", it) } ?: "37.77490") }
        var lonIn by remember { mutableStateOf(modemState.lastGpsLon?.let { String.format(Locale.US, "%.5f", it) } ?: "-122.41940") }
        AlertDialog(
            onDismissRequest = { showManualGpsDialog = false },
            title = { Text("Attach GPS Pin") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = latIn, onValueChange = { latIn = it }, label = { Text("Latitude") }, singleLine = true)
                    OutlinedTextField(value = lonIn, onValueChange = { lonIn = it }, label = { Text("Longitude") }, singleLine = true)
                }
            },
            confirmButton = {
                Button(onClick = {
                    val lat = latIn.toDoubleOrNull()
                    val lon = lonIn.toDoubleOrNull()
                    if (lat != null && lon != null && lat in -90.0..90.0 && lon in -180.0..180.0) {
                        onSetManualGpsPin(lat, lon)
                    }
                    showManualGpsDialog = false
                }) { Text("Attach") }
            },
            dismissButton = { TextButton(onClick = { showManualGpsDialog = false }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun UsbFlasherSection(
    state: UsbFlasherState,
    cloudState: CloudUpdateState = CloudUpdateState(),
    onRefreshUsb: () -> Unit,
    onRequestUsbPermission: () -> Unit,
    onProbeChip: () -> Unit,
    onSelectBundled: (String, String) -> Unit,
    onPickFile: () -> Unit,
    onSetAutoReboot: (Boolean) -> Unit,
    onBackupFlash: () -> Unit,
    onStartFlash: () -> Unit,
    onSetCloudRepoSlug: (String) -> Unit = {},
    onSetCloudAutoCheck: (Boolean) -> Unit = {},
    onCheckGitHubUpdates: () -> Unit = {},
    onDownloadAndInstallApk: () -> Unit = {},
    onDownloadCloudFirmware: (CloudReleaseAsset) -> Unit = {}
) {
    var showConfirmDialog by remember { mutableStateOf(false) }
    var repoInput by remember(cloudState.repoSlug) { mutableStateOf(cloudState.repoSlug) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // 0. GitHub OTA Auto-Updater & Cloud Firmware Catalog (Flash from Anywhere!)
        item {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = H8Colors.SurfaceCard,
                border = BorderStroke(
                    1.dp,
                    if (cloudState.updateAvailable) H8Colors.RxGreen.copy(alpha = 0.7f) else H8Colors.CyanTelemetry.copy(alpha = 0.35f)
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                "GITHUB AUTO-UPDATE & CLOUD FIRMWARE",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                color = H8Colors.CyanTelemetry,
                                letterSpacing = 1.sp
                            )
                            Text(
                                "Installed H8 Link v${cloudState.installedVersion}${if (cloudState.latestTag.isNotBlank()) " • Latest ${cloudState.latestTag}" else ""}",
                                fontSize = 11.sp,
                                color = H8Colors.TextSecondary
                            )
                        }
                        StatusPill(
                            text = when {
                                cloudState.isChecking -> "CHECKING"
                                cloudState.isDownloading -> "DOWNLOADING"
                                cloudState.updateAvailable -> "UPDATE READY"
                                cloudState.latestTag.isNotBlank() -> "UP TO DATE"
                                else -> "GITHUB OTA"
                            },
                            textColor = H8Colors.BgObsidian,
                            bgColor = if (cloudState.updateAvailable) H8Colors.RxGreen else H8Colors.CyanTelemetry
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedTextField(
                            value = repoInput,
                            onValueChange = {
                                repoInput = it
                                onSetCloudRepoSlug(it)
                            },
                            label = { Text("GitHub Repo (owner/repo)", fontSize = 11.sp) },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        FilledTonalButton(
                            onClick = onCheckGitHubUpdates,
                            enabled = !cloudState.isChecking && !cloudState.isDownloading
                        ) {
                            Icon(Icons.Rounded.CloudSync, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Check", fontSize = 12.sp)
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Auto-check GitHub on app launch", fontSize = 12.sp, color = H8Colors.TextSecondary)
                        Switch(checked = cloudState.autoCheckOnLaunch, onCheckedChange = onSetCloudAutoCheck)
                    }

                    Text(
                        cloudState.statusText,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        color = if (cloudState.updateAvailable) H8Colors.RxGreen else H8Colors.TextSecondary
                    )

                    if (cloudState.isDownloading) {
                        LinearProgressIndicator(
                            progress = { cloudState.downloadProgress.coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }

                    if (cloudState.apkAsset != null) {
                        Button(
                            onClick = onDownloadAndInstallApk,
                            enabled = !cloudState.isDownloading,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (cloudState.updateAvailable) H8Colors.RxGreen else H8Colors.AmberPrimary,
                                contentColor = H8Colors.BgObsidian
                            ),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Rounded.SystemUpdate, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(
                                if (cloudState.updateAvailable) "Download & Install H8 Link ${cloudState.latestTag}"
                                else "Reinstall ${cloudState.apkAsset.name}",
                                fontWeight = FontWeight.Bold,
                                fontSize = 12.sp
                            )
                        }
                    }

                    if (cloudState.firmwareAssets.isNotEmpty()) {
                        Text(
                            "CLOUD RADIO FIRMWARE (${cloudState.latestTag}) — FLASH FROM ANYWHERE",
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            color = H8Colors.AmberPrimary
                        )
                        cloudState.firmwareAssets.forEach { fw ->
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = H8Colors.SurfaceElevated,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(fw.name, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, fontFamily = FontFamily.Monospace)
                                        Text(
                                            "${fw.sizeBytes / 1024} KB${if (fw.expectedSha256.isNotBlank()) " • SHA256 ${fw.expectedSha256.take(10)}…" else ""}",
                                            fontSize = 10.sp,
                                            color = H8Colors.TextSecondary,
                                            fontFamily = FontFamily.Monospace
                                        )
                                    }
                                    FilledTonalButton(
                                        onClick = { onDownloadCloudFirmware(fw) },
                                        enabled = !cloudState.isDownloading && !state.isBusy,
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                                    ) {
                                        Text("Fetch & Load", fontSize = 11.sp)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // 1. USB-C OTG Bootloader Connection Card
        item {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = H8Colors.SurfaceCard,
                border = BorderStroke(
                    1.dp,
                    when {
                        state.usbConnected && state.usbPermissionGranted -> H8Colors.RxGreen
                        state.usbConnected -> H8Colors.AmberPrimary
                        else -> H8Colors.BorderSubtle
                    }
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("USB-C OTG BR23 FLASHER", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = H8Colors.CyanTelemetry, letterSpacing = 1.sp)
                        StatusPill(
                            text = when {
                                state.usbConnected && state.usbPermissionGranted -> "USB READY"
                                state.usbConnected -> "NEED PERM"
                                else -> "NO USB"
                            },
                            textColor = if (state.usbConnected) H8Colors.BgObsidian else H8Colors.TextMuted,
                            bgColor = when {
                                state.usbConnected && state.usbPermissionGranted -> H8Colors.RxGreen
                                state.usbConnected -> H8Colors.AmberPrimary
                                else -> H8Colors.SurfaceElevated
                            }
                        )
                    }
                    Text(state.usbDeviceLabel, fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = H8Colors.TextPrimary)
                    if (state.chipProbeSummary.isNotBlank()) {
                        Text(state.chipProbeSummary, fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = H8Colors.RxGreen)
                    }
                    Text(
                        "How to enter flashing mode: Power OFF radio → hold PTT while turning ON → plug USB-C to USB-C cable into your Pixel.",
                        fontSize = 11.sp,
                        color = H8Colors.TextSecondary
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        FilledTonalButton(
                            onClick = if (state.usbConnected && !state.usbPermissionGranted) onRequestUsbPermission else onRefreshUsb,
                            enabled = !state.isBusy,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            modifier = Modifier.height(34.dp)
                        ) {
                            Icon(Icons.Rounded.Usb, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(if (state.usbConnected && !state.usbPermissionGranted) "Grant USB" else "Detect USB", fontSize = 11.sp)
                        }
                        FilledTonalButton(
                            onClick = onProbeChip,
                            enabled = !state.isBusy && state.usbConnected,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            modifier = Modifier.height(34.dp)
                        ) { Text("Probe Chip", fontSize = 11.sp) }
                        OutlinedButton(
                            onClick = onBackupFlash,
                            enabled = !state.isBusy && state.usbConnected,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            modifier = Modifier.height(34.dp)
                        ) { Text("Backup Flash", fontSize = 11.sp) }
                    }
                }
            }
        }

        // 2. Firmware Image Picker & 7-CRC Validator Card
        item {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = H8Colors.SurfaceCard,
                border = BorderStroke(1.dp, H8Colors.BorderSubtle),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("FIRMWARE IMAGE (.fw OR 0x5000 .bin)", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = H8Colors.AmberPrimary, letterSpacing = 1.sp)
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        FilterChip(
                            selected = state.selectedFirmwareName.contains("v3.4"),
                            onClick = { onSelectBundled("TID-H8-4rd-Gen-1.0.12-v3.4-master.fw", "H8-Link v3.4 Master (Bundled)") },
                            enabled = !state.isBusy,
                            label = { Text("v3.4 Master (Bundled)", fontSize = 11.sp) }
                        )
                        FilterChip(
                            selected = state.selectedFirmwareName.contains("Stock"),
                            onClick = { onSelectBundled("TID-H8-4rd-Gen-1.0.12-stock.fw", "Stock V1.0.12 (Recovery)") },
                            enabled = !state.isBusy,
                            label = { Text("Stock V1.0.12 Recovery", fontSize = 11.sp) }
                        )
                        AssistChip(
                            onClick = onPickFile,
                            enabled = !state.isBusy,
                            leadingIcon = { Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(16.dp)) },
                            label = { Text("Pick .fw / .bin", fontSize = 11.sp) }
                        )
                    }

                    if (state.selectedFirmwareName.isNotBlank()) {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = H8Colors.LcdBackground,
                            border = BorderStroke(1.dp, H8Colors.RxGreen.copy(alpha = 0.45f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                    Text(state.selectedFirmwareName, fontWeight = FontWeight.Bold, fontSize = 13.sp, color = H8Colors.AmberPrimary)
                                    StatusPill(state.selectedFirmwareFormat, H8Colors.BgObsidian, H8Colors.RxGreen)
                                }
                                Text(state.selectedFirmwareDetails, fontFamily = FontFamily.Monospace, fontSize = 10.sp, color = H8Colors.TextSecondary)
                                Text("SHA-256: ${state.selectedFirmwareSha256}", fontFamily = FontFamily.Monospace, fontSize = 9.sp, color = H8Colors.CyanTelemetry)
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Auto-Reboot After 100% SHA-256 Verify", fontSize = 12.sp, color = H8Colors.TextPrimary)
                            Text("uboot.boot (0x0000..0x4FFF) & calibration (0xBF000+) are NEVER modified", fontSize = 10.sp, color = H8Colors.RxGreen)
                        }
                        Switch(checked = state.autoRebootAfterFlash, onCheckedChange = onSetAutoReboot, enabled = !state.isBusy)
                    }

                    Button(
                        onClick = { showConfirmDialog = true },
                        enabled = !state.isBusy && state.usbConnected && state.selectedFirmwareSha256.isNotBlank(),
                        colors = ButtonDefaults.buttonColors(containerColor = H8Colors.AmberPrimary, contentColor = Color.Black),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth().height(46.dp)
                    ) {
                        Icon(Icons.Rounded.SystemUpdateAlt, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(if (state.isBusy) "FLASHING IN PROGRESS..." else "FLASH & VERIFY SHA-256", fontWeight = FontWeight.ExtraBold)
                    }

                    if (state.isBusy || state.progress > 0f) {
                        LinearProgressIndicator(
                            progress = { state.progress.coerceIn(0f, 1f) },
                            color = if (state.lastResultSuccess == false) H8Colors.TxRed else H8Colors.RxGreen,
                            trackColor = H8Colors.LcdBackground,
                            modifier = Modifier.fillMaxWidth().height(6.dp)
                        )
                    }

                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = H8Colors.LcdBackground,
                        border = BorderStroke(
                            1.dp,
                            when (state.lastResultSuccess) {
                                true -> H8Colors.RxGreen
                                false -> H8Colors.TxRed
                                null -> H8Colors.BorderSubtle
                            }
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = state.statusText,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp,
                            color = when (state.lastResultSuccess) {
                                true -> H8Colors.RxGreen
                                false -> H8Colors.TxRed
                                null -> H8Colors.CyanTelemetry
                            },
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                }
            }
        }
        item { Spacer(Modifier.height(16.dp)) }
    }

    if (showConfirmDialog) {
        AlertDialog(
            onDismissRequest = { showConfirmDialog = false },
            title = { Text("Flash TD-H8 Gen 4 over USB-C?") },
            text = {
                Text(
                    "Image: ${state.selectedFirmwareName}\n" +
                    "Region: 0x005000..0x0BF000 (761,856 B)\n" +
                    "SHA-256: ${state.selectedFirmwareSha256.take(24)}…\n\n" +
                    "uboot.boot and BT pairings are untouched. Full SHA-256 readback verification runs automatically. Keep USB-C cable connected until 100% done."
                )
            },
            confirmButton = {
                Button(onClick = {
                    showConfirmDialog = false
                    onStartFlash()
                }) { Text("Flash Now", fontWeight = FontWeight.Bold) }
            },
            dismissButton = { TextButton(onClick = { showConfirmDialog = false }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun CwAndTonesSection(
    onTransmitCw: (String, Int, Double, Boolean) -> Unit,
    onToneBurst1750: () -> Unit
) {
    var cwMessage by remember { mutableStateOf("CQ CQ DE H8GEN4 K") }
    var wpm by remember { mutableFloatStateOf(18f) }
    var pitchHz by remember { mutableFloatStateOf(700f) }
    var autoKeyPtt by remember { mutableStateOf(false) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = H8Colors.SurfaceCard,
                border = BorderStroke(1.dp, H8Colors.BorderSubtle),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("CW / MORSE CODE BEACON GENERATOR", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = H8Colors.AmberPrimary, letterSpacing = 1.sp)
                    OutlinedTextField(
                        value = cwMessage,
                        onValueChange = { cwMessage = it },
                        label = { Text("Morse Text (Callsign / CQ / ID)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Speed: ${wpm.toInt()} WPM", fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = H8Colors.CyanTelemetry)
                        Text("Pitch: ${pitchHz.toInt()} Hz", fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = H8Colors.AmberPrimary)
                    }
                    Slider(value = wpm, onValueChange = { wpm = it }, valueRange = 8f..30f)
                    Slider(value = pitchHz, onValueChange = { pitchHz = it }, valueRange = 450f..1000f)

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Auto-Key PTT via Bluetooth", fontWeight = FontWeight.Medium)
                            Text("Sends AT+MPTT=1 before Morse & releases when done", style = MaterialTheme.typography.bodySmall)
                        }
                        Switch(checked = autoKeyPtt, onCheckedChange = { autoKeyPtt = it })
                    }

                    Button(
                        onClick = { onTransmitCw(cwMessage, wpm.toInt(), pitchHz.toDouble(), autoKeyPtt) },
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth().height(48.dp)
                    ) {
                        Icon(Icons.Rounded.GraphicEq, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text(if (autoKeyPtt) "Key PTT & Transmit CW" else "Play Morse Tone", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

        item {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = H8Colors.SurfaceCard,
                border = BorderStroke(1.dp, H8Colors.BorderSubtle),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("REPEATER TONE BURST", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = H8Colors.CyanTelemetry, letterSpacing = 1.sp)
                    Text("Generates a clean 1750 Hz tone burst (650 ms) for repeater access.", style = MaterialTheme.typography.bodySmall)
                    OutlinedButton(
                        onClick = onToneBurst1750,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Rounded.Waves, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text("Send 1750 Hz Tone Burst")
                    }
                }
            }
        }
    }
}

@Composable
private fun NoaaAndBandPlanSection(
    onQuickTuneNoaa: (String, Long) -> Unit
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        item {
            Text(
                "FIRMWARE NOAA WEATHER CHANNELS (11)",
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                color = H8Colors.CyanTelemetry,
                letterSpacing = 1.sp
            )
        }
        items(RadioTables.NOAA_CHANNELS) { (name, freqHz) ->
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = H8Colors.SurfaceCard,
                border = BorderStroke(1.dp, H8Colors.BorderSubtle),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(name, fontWeight = FontWeight.Bold)
                        Text(
                            String.format(Locale.US, "%.4f MHz • RX ONLY FM", freqHz / 1_000_000.0),
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.sp,
                            color = H8Colors.AmberPrimary
                        )
                    }
                    FilledTonalButton(
                        onClick = { onQuickTuneNoaa(name, freqHz) },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                    ) { Text("Load & Tune", fontSize = 12.sp) }
                }
            }
        }

        item {
            Spacer(Modifier.height(6.dp))
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = H8Colors.SurfaceCard,
                border = BorderStroke(1.dp, H8Colors.BorderSubtle),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("TD-H8 GEN 4 BAND PLAN & REPEATER OFFSETS", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = H8Colors.AmberPrimary, letterSpacing = 1.sp)
                    BandRefRow("Broadcast FM", "87.5 – 108.0 MHz", "RX Only (AC695N)")
                    BandRefRow("Aviation Air-Band", "108.0 – 136.0 MHz", "AM RX • 8.33 kHz")
                    BandRefRow("2m Amateur (VHF)", "144.0 – 148.0 MHz", "±0.600 MHz offset")
                    BandRefRow("1.25m Band (200TX)", "200.0 – 260.0 MHz", "-1.600 MHz offset")
                    BandRefRow("350 Band (350TX)", "300.0 – 400.0 MHz", "Wideband RX/TX")
                    BandRefRow("70cm Amateur (UHF)", "420.0 – 450.0 MHz", "±5.000 MHz offset")
                    BandRefRow("GMRS / FRS", "462.55 – 467.725 MHz", "+5.000 MHz (RPT)")
                    BandRefRow("Air-Copy Clone", "422.0000 MHz", "BK4819 FSK Sync")
                }
            }
        }
        item { Spacer(Modifier.height(16.dp)) }
    }
}

@Composable
private fun BandRefRow(band: String, range: String, notes: String) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(band, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
            Text(notes, fontSize = 11.sp, color = H8Colors.TextSecondary)
        }
        Text(range, fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = H8Colors.CyanTelemetry)
    }
}

@Composable
private fun HamSuiteSection(
    hamState: HamSuiteState,
    modemState: ModemMonitorState,
    onQuickTuneFreqMhz: (Double) -> Unit,
    onGrabPixelGps: () -> Unit,
    onToggleAprsListen: () -> Unit,
    onToggleKissServer: () -> Unit,
    onSetAprsCallsign: (String) -> Unit,
    onSetAprsPath: (String) -> Unit,
    onClearAprsPackets: () -> Unit,
    onRunAprsLoopback: () -> Unit,
    onSendAprsBeacon: (String, Boolean) -> Unit,
    onToggleRigctld: () -> Unit,
    onSetRigctldAllowPtt: (Boolean) -> Unit,
    onToggleSstvListen: () -> Unit,
    onSelectSstvMode: (SstvMode) -> Unit,
    onForceSstvSync: () -> Unit,
    onRunSstvLoopback: () -> Unit,
    onSaveSstvPng: () -> Unit,
    onToggleCwListen: () -> Unit,
    onSetCwPitchHz: (Int) -> Unit,
    onClearCwDecoded: () -> Unit,
    onRunCwLoopback: () -> Unit,
    onAddQsoLog: (String, String, String, String, String, String) -> Unit,
    onLogAprsAsQso: (AprsPacket) -> Unit,
    onDeleteQsoLog: (Long) -> Unit,
    onExportAdif: () -> Unit
) {
    val context = LocalContext.current
    var beaconComment by remember { mutableStateOf("H8-Link TD-H8 Gen4") }
    var qsoCall by remember { mutableStateOf("") }
    var qsoMode by remember { mutableStateOf("FM") }
    var qsoRstSent by remember { mutableStateOf("59") }
    var qsoRstRcvd by remember { mutableStateOf("59") }
    var qsoGrid by remember { mutableStateOf("") }
    var qsoComment by remember { mutableStateOf("") }
    val primaryIp = hamState.localIpAddresses.firstOrNull() ?: "127.0.0.1"

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // 1. APRS Bell 202 Modem & KISS TNC Server (:8001)
        item {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = H8Colors.SurfaceCard,
                border = BorderStroke(
                    1.dp,
                    if (hamState.aprsListening || hamState.kissServerRunning) H8Colors.CyanTelemetry.copy(alpha = 0.6f) else H8Colors.BorderSubtle
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                "APRS 1200 BPS BELL 202 + KISS TNC",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                color = H8Colors.CyanTelemetry,
                                letterSpacing = 1.sp
                            )
                            Text(
                                "Live AX.25 modem & TCP :8001 bridge for APRSdroid / WoAD Winlink",
                                fontSize = 11.sp,
                                color = H8Colors.TextSecondary
                            )
                        }
                        StatusPill(
                            text = if (hamState.kissServerRunning) "KISS :8001 (${hamState.kissClients})" else if (hamState.aprsListening) "RX LIVE" else "IDLE",
                            textColor = if (hamState.kissServerRunning || hamState.aprsListening) H8Colors.BgObsidian else H8Colors.TextMuted,
                            bgColor = if (hamState.kissServerRunning) H8Colors.RxGreen else if (hamState.aprsListening) H8Colors.CyanTelemetry else H8Colors.SurfaceElevated
                        )
                    }

                    // Quick tune VHF APRS / ISS channels
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        listOf(
                            "144.390 NA APRS" to 144.390,
                            "145.825 ISS APRS" to 145.825,
                            "145.800 ISS SSTV" to 145.800,
                            "144.800 EU APRS" to 144.800
                        ).forEach { (label, mhz) ->
                            AssistChip(
                                onClick = { onQuickTuneFreqMhz(mhz) },
                                label = { Text(label, fontSize = 11.sp, fontFamily = FontFamily.Monospace) }
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Listen Bell 202 AFSK (16 kHz)", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                            Text("Demodulates 1200/2200 Hz from cable, SCO, or Phone Mic", fontSize = 11.sp, color = H8Colors.TextSecondary)
                        }
                        Switch(checked = hamState.aprsListening, onCheckedChange = { onToggleAprsListen() })
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("KISS TCP TNC Server (:8001)", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                            Text(
                                "APRSdroid/WoAD on phone: 127.0.0.1:8001 • LAN: $primaryIp:8001",
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                                color = H8Colors.AmberPrimary
                            )
                        }
                        Switch(checked = hamState.kissServerRunning, onCheckedChange = { onToggleKissServer() })
                    }

                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = hamState.aprsCallsign,
                            onValueChange = onSetAprsCallsign,
                            label = { Text("Callsign-SSID", fontSize = 11.sp) },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = hamState.aprsPath,
                            onValueChange = onSetAprsPath,
                            label = { Text("Digipeater Path", fontSize = 11.sp) },
                            singleLine = true,
                            modifier = Modifier.weight(1.2f)
                        )
                    }

                    OutlinedTextField(
                        value = beaconComment,
                        onValueChange = { beaconComment = it.take(43) },
                        label = {
                            Text(
                                if (modemState.lastGpsLat != null) "APRS Beacon Comment (GPS Attached!)" else "APRS Comment (tap GPS to attach coords)",
                                fontSize = 11.sp
                            )
                        },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilledTonalButton(onClick = onRunAprsLoopback) {
                            Icon(Icons.Rounded.Verified, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Loopback Test", fontSize = 12.sp)
                        }
                        OutlinedButton(onClick = onGrabPixelGps) {
                            Icon(Icons.Rounded.MyLocation, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("GPS Pin", fontSize = 12.sp)
                        }
                        OutlinedButton(onClick = { onSendAprsBeacon(beaconComment, false) }) {
                            Text("Audio Preview", fontSize = 12.sp)
                        }
                        Button(
                            onClick = { onSendAprsBeacon(beaconComment, true) },
                            colors = ButtonDefaults.buttonColors(containerColor = H8Colors.AmberPrimary, contentColor = H8Colors.BgObsidian)
                        ) {
                            Text("TX Beacon", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                    }

                    if (hamState.aprsPackets.isNotEmpty()) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("DECODED APRS PACKETS (${hamState.aprsPackets.size})", fontSize = 10.sp, fontWeight = FontWeight.Bold, color = H8Colors.TextSecondary)
                            TextButton(onClick = onClearAprsPackets, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)) {
                                Text("Clear", fontSize = 11.sp)
                            }
                        }
                        hamState.aprsPackets.take(8).forEach { pkt ->
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = H8Colors.SurfaceElevated,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            "${pkt.source} → ${pkt.dest}",
                                            fontWeight = FontWeight.Bold,
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 12.sp,
                                            color = H8Colors.AmberPrimary
                                        )
                                        Text(
                                            "${pkt.direction} • ${pkt.packetKind} • ${pkt.timestamp}",
                                            fontSize = 10.sp,
                                            color = H8Colors.TextSecondary
                                        )
                                    }
                                    if (pkt.path.isNotBlank()) {
                                        Text("Path: ${pkt.path}", fontSize = 10.sp, color = H8Colors.TextMuted, fontFamily = FontFamily.Monospace)
                                    }
                                    Text(pkt.info, fontSize = 12.sp, fontFamily = FontFamily.Monospace, color = H8Colors.TextPrimary)
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                        if (pkt.gridSquare.isNotBlank()) {
                                            StatusPill(text = "Grid ${pkt.gridSquare}", textColor = H8Colors.BgObsidian, bgColor = H8Colors.CyanTelemetry)
                                        }
                                        if (pkt.lat != null && pkt.lon != null) {
                                            OutlinedButton(
                                                onClick = {
                                                    val uri = Uri.parse(String.format(Locale.US, "geo:%.5f,%.5f?q=%.5f,%.5f(%s)", pkt.lat, pkt.lon, pkt.lat, pkt.lon, Uri.encode(pkt.source)))
                                                    try { context.startActivity(Intent(Intent.ACTION_VIEW, uri)) } catch (_: Exception) {}
                                                },
                                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp)
                                            ) { Text("Map Pin", fontSize = 11.sp) }
                                        }
                                        FilledTonalButton(
                                            onClick = { onLogAprsAsQso(pkt) },
                                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp)
                                        ) { Text("+ Log QSO", fontSize = 11.sp) }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // 2. Wireless Hamlib rigctld CAT Server (:4532)
        item {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = H8Colors.SurfaceCard,
                border = BorderStroke(1.dp, if (hamState.rigctldRunning) H8Colors.RxGreen.copy(alpha = 0.6f) else H8Colors.BorderSubtle),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("HAMLIB RIGCTLD CAT SERVER (:4532)", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = H8Colors.RxGreen, letterSpacing = 1.sp)
                            Text("Wireless Doppler & CAT for Gpredict, FLdigi, WSJT-X, HRD", fontSize = 11.sp, color = H8Colors.TextSecondary)
                        }
                        StatusPill(
                            text = if (hamState.rigctldRunning) "ONLINE (${hamState.rigctldClients})" else "OFF",
                            textColor = if (hamState.rigctldRunning) H8Colors.BgObsidian else H8Colors.TextMuted,
                            bgColor = if (hamState.rigctldRunning) H8Colors.RxGreen else H8Colors.SurfaceElevated
                        )
                    }
                    Text(
                        "Connect PC/Mac over Wi-Fi or Tailscale → $primaryIp:4532 (Hamlib NET rigctl #2)",
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        color = H8Colors.CyanTelemetry
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Enable rigctld TCP :4532", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                        Switch(checked = hamState.rigctldRunning, onCheckedChange = { onToggleRigctld() })
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Allow Remote CAT / KISS PTT", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                            Text("Safety lock OFF by default (RX-only until armed; blocked <136 MHz)", fontSize = 11.sp, color = H8Colors.TextSecondary)
                        }
                        Switch(checked = hamState.rigctldAllowPtt, onCheckedChange = onSetRigctldAllowPtt)
                    }
                    Text(hamState.rigctldStatus, fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = H8Colors.TextSecondary)
                }
            }
        }

        // 3. Live SSTV Image Decoder (Robot36 / PD120 ISS / Martin M1 / Scottie S1)
        item {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = H8Colors.SurfaceCard,
                border = BorderStroke(1.dp, if (hamState.sstvListening) H8Colors.AmberPrimary.copy(alpha = 0.6f) else H8Colors.BorderSubtle),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("LIVE SSTV IMAGE DECODER", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = H8Colors.AmberPrimary, letterSpacing = 1.sp)
                            Text("Robot36 • PD120 (ISS 145.800 MHz) • Martin M1 • Scottie S1", fontSize = 11.sp, color = H8Colors.TextSecondary)
                        }
                        Switch(checked = hamState.sstvListening, onCheckedChange = { onToggleSstvListen() })
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        SstvMode.entries.forEach { m ->
                            FilterChip(
                                selected = hamState.sstvMode == m,
                                onClick = { onSelectSstvMode(m) },
                                label = { Text(m.label, fontSize = 11.sp) }
                            )
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalButton(onClick = onForceSstvSync) {
                            Text("Force Sync", fontSize = 12.sp)
                        }
                        OutlinedButton(onClick = onRunSstvLoopback) {
                            Text("Color-Bar Test", fontSize = 12.sp)
                        }
                        if (hamState.sstvBitmap != null) {
                            Button(onClick = onSaveSstvPng) {
                                Text("Save PNG", fontSize = 12.sp)
                            }
                        }
                    }

                    Text(hamState.sstvStatus, fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = H8Colors.CyanTelemetry)
                    if (hamState.sstvLine > 0 && hamState.sstvTotalLines > 0) {
                        LinearProgressIndicator(
                            progress = { (hamState.sstvLine.toFloat() / hamState.sstvTotalLines).coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }

                    val bmp = hamState.sstvBitmap
                    if (bmp != null) {
                        key(hamState.sstvRevision) {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = Color.Black,
                                border = BorderStroke(1.dp, H8Colors.BorderSubtle),
                                modifier = Modifier.fillMaxWidth().height(210.dp)
                            ) {
                                Image(
                                    bitmap = bmp.asImageBitmap(),
                                    contentDescription = "Decoded SSTV Image",
                                    contentScale = ContentScale.Fit,
                                    modifier = Modifier.fillMaxSize()
                                )
                            }
                        }
                    }
                }
            }
        }

        // 4. Live CW Morse Goertzel Decoder
        item {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = H8Colors.SurfaceCard,
                border = BorderStroke(1.dp, if (hamState.cwListening) H8Colors.CyanTelemetry.copy(alpha = 0.6f) else H8Colors.BorderSubtle),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("LIVE CW MORSE DECODER", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = H8Colors.CyanTelemetry, letterSpacing = 1.sp)
                            Text("16 kHz Goertzel tone detector • adaptive WPM tracking", fontSize = 11.sp, color = H8Colors.TextSecondary)
                        }
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            StatusPill(text = "${hamState.cwWpm} WPM", textColor = H8Colors.BgObsidian, bgColor = H8Colors.AmberPrimary)
                            Switch(checked = hamState.cwListening, onCheckedChange = { onToggleCwListen() })
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        listOf(600, 700, 800, 900).forEach { hz ->
                            FilterChip(
                                selected = hamState.cwPitchHz == hz,
                                onClick = { onSetCwPitchHz(hz) },
                                label = { Text("${hz} Hz", fontSize = 11.sp) }
                            )
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalButton(onClick = onRunCwLoopback) { Text("CW Loopback Test", fontSize = 12.sp) }
                        OutlinedButton(onClick = onClearCwDecoded) { Text("Clear", fontSize = 12.sp) }
                    }

                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = H8Colors.BgObsidian,
                        border = BorderStroke(1.dp, H8Colors.BorderSubtle),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)
                    ) {
                        Text(
                            text = hamState.cwDecodedText.ifBlank { "Waiting for CW Morse tone at ${hamState.cwPitchHz} Hz..." },
                            fontFamily = FontFamily.Monospace,
                            fontSize = 13.sp,
                            color = if (hamState.cwDecodedText.isBlank()) H8Colors.TextMuted else H8Colors.RxGreen,
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                }
            }
        }

        // 5. ADIF v3.1.4 QSO Logbook & Maidenhead Grid
        item {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = H8Colors.SurfaceCard,
                border = BorderStroke(1.dp, H8Colors.BorderSubtle),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("ADIF v3.1.4 QSO LOGBOOK", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = H8Colors.AmberPrimary, letterSpacing = 1.sp)
                            Text("Standard .adi export for QRZ, LoTW, GridTracker, HRD", fontSize = 11.sp, color = H8Colors.TextSecondary)
                        }
                        StatusPill(
                            text = if (hamState.myGridSquare.isNotBlank()) "GRID ${hamState.myGridSquare}" else "NO GPS GRID",
                            textColor = if (hamState.myGridSquare.isNotBlank()) H8Colors.BgObsidian else H8Colors.TextMuted,
                            bgColor = if (hamState.myGridSquare.isNotBlank()) H8Colors.CyanTelemetry else H8Colors.SurfaceElevated
                        )
                    }

                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = qsoCall,
                            onValueChange = { qsoCall = it.uppercase(Locale.US).take(12) },
                            label = { Text("Callsign", fontSize = 11.sp) },
                            singleLine = true,
                            modifier = Modifier.weight(1.2f)
                        )
                        OutlinedTextField(
                            value = qsoGrid,
                            onValueChange = { qsoGrid = it.take(6) },
                            label = { Text("Grid", fontSize = 11.sp) },
                            singleLine = true,
                            modifier = Modifier.weight(0.8f)
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        listOf("FM", "AM", "PKT", "SSTV", "CW", "FSK").forEach { m ->
                            FilterChip(
                                selected = qsoMode == m,
                                onClick = { qsoMode = m },
                                label = { Text(m, fontSize = 11.sp) }
                            )
                        }
                    }

                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = qsoRstSent,
                            onValueChange = { qsoRstSent = it.take(4) },
                            label = { Text("RST S", fontSize = 11.sp) },
                            singleLine = true,
                            modifier = Modifier.weight(0.6f)
                        )
                        OutlinedTextField(
                            value = qsoRstRcvd,
                            onValueChange = { qsoRstRcvd = it.take(4) },
                            label = { Text("RST R", fontSize = 11.sp) },
                            singleLine = true,
                            modifier = Modifier.weight(0.6f)
                        )
                        OutlinedTextField(
                            value = qsoComment,
                            onValueChange = { qsoComment = it.take(60) },
                            label = { Text("Notes", fontSize = 11.sp) },
                            singleLine = true,
                            modifier = Modifier.weight(1.4f)
                        )
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = {
                                if (qsoCall.isNotBlank()) {
                                    onAddQsoLog(qsoCall, qsoMode, qsoRstSent, qsoRstRcvd, qsoGrid, qsoComment)
                                    qsoCall = ""
                                    qsoGrid = ""
                                    qsoComment = ""
                                }
                            }
                        ) { Text("Log QSO", fontSize = 12.sp) }
                        FilledTonalButton(
                            onClick = onExportAdif,
                            enabled = hamState.qsoLogs.isNotEmpty()
                        ) {
                            Icon(Icons.Rounded.FileDownload, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Export .adi (${hamState.qsoLogs.size})", fontSize = 12.sp)
                        }
                    }

                    hamState.qsoLogs.take(10).forEach { q ->
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = H8Colors.SurfaceElevated,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        "${q.callsign} • ${q.freqMhz} MHz ${q.mode} (${q.rstSent}/${q.rstRcvd})",
                                        fontWeight = FontWeight.Bold,
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 12.sp,
                                        color = H8Colors.AmberPrimary
                                    )
                                    Text(
                                        "${q.qsoDateUtc} ${q.timeOnUtc}Z${if (q.gridSquare.isNotBlank()) " • ${q.gridSquare}" else ""}${if (q.comment.isNotBlank()) " • ${q.comment}" else ""}",
                                        fontSize = 10.sp,
                                        color = H8Colors.TextSecondary
                                    )
                                }
                                IconButton(onClick = { onDeleteQsoLog(q.id) }, modifier = Modifier.size(28.dp)) {
                                    Icon(Icons.Rounded.DeleteOutline, contentDescription = "Delete QSO", tint = H8Colors.TextMuted, modifier = Modifier.size(18.dp))
                                }
                            }
                        }
                    }
                }
            }
        }
        item { Spacer(Modifier.height(16.dp)) }
    }
}
