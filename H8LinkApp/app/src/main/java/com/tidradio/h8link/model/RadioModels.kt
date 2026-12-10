package com.tidradio.h8link.model

import android.graphics.Bitmap
import com.tidradio.h8link.ham.AprsPacket
import com.tidradio.h8link.ham.QsoLogEntry
import com.tidradio.h8link.ham.SstvMode
import com.tidradio.h8link.update.CloudReleaseAsset
import com.tidradio.h8link.update.GitHubReleaseUpdater
import java.util.Locale

enum class WorkMode(val code: Int, val label: String) {
    HAM(0, "HAM"),
    NORMAL(1, "NORMAL"),
    GMRS(2, "GMRS")
}

enum class TxPower(val code: Int, val label: String, val wattsLabel: String) {
    LOW(0, "Low", "2W"),
    MID(1, "Mid", "5W"),
    HIGH(2, "High", "10W")
}

enum class Bandwidth(val code: Int, val label: String) {
    WIDE(0, "Wide 25k"),
    NARROW(1, "Narrow 12.5k")
}

enum class Modulation(val code: Int, val label: String) {
    FM(0, "FM"),
    AM(1, "AM")
}

enum class SubAudioType {
    NONE, CTCSS, DCS_N, DCS_I
}

data class SubAudio(
    val type: SubAudioType = SubAudioType.NONE,
    val ctcssHz: Double = 0.0,
    val dcsCode: Int = 0
) {
    fun displayString(): String = when (type) {
        SubAudioType.NONE -> "OFF"
        SubAudioType.CTCSS -> String.format(Locale.US, "%.1f Hz", ctcssHz)
        SubAudioType.DCS_N -> String.format(Locale.US, "D%03dN", dcsCode)
        SubAudioType.DCS_I -> String.format(Locale.US, "D%03dI", dcsCode)
    }

    fun shortTag(): String = when (type) {
        SubAudioType.NONE -> ""
        SubAudioType.CTCSS -> String.format(Locale.US, "CT %.1f", ctcssHz)
        SubAudioType.DCS_N -> String.format(Locale.US, "D%03dN", dcsCode)
        SubAudioType.DCS_I -> String.format(Locale.US, "D%03dI", dcsCode)
    }
}

data class ChannelMemory(
    val index: Int, // 1..200
    val name: String = "",
    val rxFreqHz: Long = 0L, // 0 = empty channel
    val txFreqHz: Long = 0L,
    val rxSubAudio: SubAudio = SubAudio(),
    val txSubAudio: SubAudio = SubAudio(),
    val power: TxPower = TxPower.HIGH,
    val bandwidth: Bandwidth = Bandwidth.WIDE,
    val modulation: Modulation = Modulation.FM,
    val busyLock: Boolean = false,
    val scanAdd: Boolean = true,
    val scramble: Boolean = false,
    val hopping: Boolean = false,
    val pttId: Int = 0, // 0=OFF, 1=BOT, 2=EOT, 3=BOTH
    val callCode: Int = 0
) {
    val isEmpty: Boolean get() = rxFreqHz <= 0L

    fun rxMhzFormatted(): String =
        if (isEmpty) "---.-----" else String.format(Locale.US, "%3.5f", rxFreqHz / 1_000_000.0)

    fun txMhzFormatted(): String =
        if (txFreqHz <= 0L) rxMhzFormatted() else String.format(Locale.US, "%3.5f", txFreqHz / 1_000_000.0)

    fun offsetLabel(): String {
        if (isEmpty || txFreqHz <= 0L || txFreqHz == rxFreqHz) return "Simplex"
        val diffMhz = (txFreqHz - rxFreqHz) / 1_000_000.0
        return String.format(Locale.US, "%+.4f MHz", diffMhz)
    }

    fun bandCategory(): String = when {
        isEmpty -> "Empty"
        rxFreqHz in 26_960_000L..27_410_000L -> "CB"
        rxFreqHz in 108_000_000L..135_999_999L -> "Air-Band"
        rxFreqHz in 161_600_000L..162_600_000L -> "NOAA"
        rxFreqHz in 462_550_000L..467_725_000L -> "GMRS"
        rxFreqHz in 136_000_000L..299_999_999L -> "VHF"
        rxFreqHz in 300_000_000L..660_000_000L -> "UHF"
        rxFreqHz in 700_000_000L..1_000_000_000L -> "800/900"
        else -> "Other"
    }
}

enum class OdMode(val code: Int, val label: String) {
    LOCAL(0, "Local Mode"),
    FORWARD(1, "Forward Mode"),
    FULL(2, "Full Mode")
}

data class RadioSettings(
    // Work Mode & Bands
    val workMode: WorkMode = WorkMode.HAM,
    val tx200Enable: Boolean = false,
    val tx350Enable: Boolean = false,
    val tx500Enable: Boolean = false,
    val stepIndex: Int = 4, // 12.5K

    // RF & Audio
    val squelchLevel: Int = 4, // 0..9
    val voxLevel: Int = 0, // 0=OFF, 1..5
    val voxDelaySec: Int = 1, // 1..3s (EEPROM 0..2)
    val totSeconds: Int = 60, // 0=OFF, 30..210 step 30 (EEPROM 0..7)
    val dualWatch: Boolean = false, // EEPROM 0x0CA3 bit 2
    val powerSave: Int = 1, // 0=OFF, 1=(1:1)..4=(1:4)
    val talkAround: Boolean = false, // EEPROM 0x300C bit 0
    val ste: Boolean = true, // Squelch Tail Elimination (0x0CA7 bit 6)
    val fmInterrupt: Boolean = false, // EEPROM 0x0CA2 bit 3
    val toneBurst: Boolean = false,
    val toneBurstIdx: Int = 2, // 0=1000Hz, 1=1450Hz, 2=1750Hz, 3=2100Hz (0x0CA2 bits 4..5)
    val micGain: Int = 5, // 1..5 (EEPROM 0x1F20)
    val amVolLevel: Int = 3, // 1..5
    val scanMode: Int = 2, // 0=TO, 1=CO, 2=SE (0x0CA1 bits 6..7)
    val smsEnabled: Boolean = false, // EEPROM 0x3015 bit 0

    // DTMF & Signaling
    val radioId: String = "12345",
    val radioAlias: String = "TD-H8-4rd",
    val aniCode: String = "1001",
    val dtmfSideTone: Boolean = true, // EEPROM 0x0CA0 bit 1
    val dtmfSpeedIdx: Int = 3, // 0..7 -> 80ms..150ms (EEPROM 0x0C9B)
    val dtmfSpeedMs: Int = 110,
    val pttDelayIdx: Int = 0, // 0..29 -> 100ms..3000ms (EEPROM 0x300B bits 0..4)
    val pttDelayMs: Int = 100,
    val dcd: Boolean = false, // EEPROM 0x0C98
    val dHoldIdx: Int = 0, // 0=OFF, 1=5S, 2=10S, 3=15S (EEPROM 0x0C99)
    val dHoldSec: Int = 0,
    val dRsp: Int = 0, // 0=Null, 1=Ring, 2=Reply, 3=Both (EEPROM 0x0C9A)

    // Bluetooth & Odmaster (from H8 Gen 4 Bluetooth Menu — 0x1F21..0x1F26)
    val btEnabled: Boolean = true, // EEPROM 0x1F21
    val btMode: Int = 0, // 0=Receiver, 1=Emitter (EEPROM 0x1F22)
    val btName: String = "TD-H8-4rd",
    val odPtt: Boolean = false, // EEPROM 0x1F25 (0=OD, 1=OD+Analog)
    val odMode: OdMode = OdMode.LOCAL, // EEPROM 0x1F26 (0=Local, 1=Forward, 2=Full)
    val btIntMic: Boolean = true,
    val btIntSpk: Boolean = true,
    val btMicGain: Int = 3, // 1..5 (EEPROM 0x1F23)
    val btSpkGain: Int = 2, // 1..5 (EEPROM 0x1F24)
    val btPinCode: String = "0000",

    // Display, UI & Programmable Keys
    val languageIndex: Int = 0, // 0=English (EEPROM 0x1F28)
    val menuColorIndex: Int = 0, // EEPROM 0x1F2A
    val backlightSec: Int = 15, // 0=Always On, 5, 10, 15, 30 (EEPROM 0x0CAD: 0..4)
    val brightness: Int = 4, // 1..5 (EEPROM 0x0C9D = 5 - brightness)
    val breathLed: Boolean = true, // EEPROM 0x0CAF bits 4..6
    val pwrOnDisp: Int = 0, // 0=Voltage, 1=Message, 2=Picture (EEPROM 0x0CA3 bits 6..7)
    val displayMode: Int = 1, // 0=Single, 1=Dual, 2=Classic (EEPROM 0x1F29)
    val dispTypeA: Int = 0, // 0=Freq+Num, 1=Name+Num (EEPROM 0x0CA2 bit 2)
    val dispTypeB: Int = 0, // 0=Freq+Num, 1=Name+Num (EEPROM 0x0CA3 bit 4)
    val rogerBeep: Int = 1, // 0=OFF, 1=TONE1, 2=TONE2 (EEPROM 0x0CAB bits 6..7)
    val keypadBeep: Boolean = true, // EEPROM 0x0CA1 bit 2
    val keypadLock: Boolean = false, // EEPROM 0x0CA1 bit 4
    val keypadLockSec: Int = 0,
    val voicePrompt: Boolean = true, // EEPROM 0x0CA1 bit 0
    val alarmMode: Int = 0, // 0=Local, 1=TS, 2=Local+TS (EEPROM 0x300A bits 5..6)
    val pf1Short: Int = 2, // EEPROM 0x0C91
    val pf1Long: Int = 0, // EEPROM 0x0C94
    val pf2Short: Int = 1, // EEPROM 0x0C92
    val pf2Long: Int = 0, // EEPROM 0x0C95
    val topShort: Int = 6, // EEPROM 0x0C90
    val topLong: Int = 5 // EEPROM 0x0C93
)

enum class ConnectionState {
    DISCONNECTED,
    SCANNING,
    CONNECTING,
    CONNECTED_BLE,
    CONNECTED_SPP,
    SIMULATED
}

enum class BleServiceTarget(val label: String, val serviceShort: String) {
    ODMASTER_PRIMARY("Odmaster Primary (0xFF00 / FF02→FF01)", "FF00"),
    ODMASTER_SECONDARY("Odmaster Aux (0xFF00 / FF22→FF21)", "FF21"),
    JIELI_TRANSPARENT("JieLi Transparent (0xAE30 / AE01→AE02)", "AE30"),
    CUSTOM_AF00("Custom Aux (0xAF00 / AF01→AF02)", "AF00"),
    JIELI_RCSP("JieLi RCSP / OTA (0xAE00 / AE01→AE02)", "AE00")
}

enum class HandshakeProfile(val label: String, val bytes: ByteArray) {
    H8_H9_ODMASTER("H8 Gen 4 / H9 (PVOJH\\x5C\\x14)", byteArrayOf(0x50, 0x56, 0x4F, 0x4A, 0x48, 0x5C, 0x14)),
    TID_P31183("TIDRADIO P31183", byteArrayOf(0x50, 0x33, 0x31, 0x31, 0x38, 0x33, 0xFF.toByte(), 0xFF.toByte())),
    BLE_PASS_PREFIX("BLE 'pass' Handshake", "pass".toByteArray(Charsets.US_ASCII)),
    CLASSIC_PROGRAM("PROGRAM Classic", "PROGRAM".toByteArray(Charsets.US_ASCII))
}

data class BleDeviceInfo(
    val name: String,
    val address: String,
    val rssi: Int,
    val isTidRadio: Boolean,
    val isPairedClassic: Boolean = false
)

data class PacketLogEntry(
    val id: Long,
    val timestamp: String,
    val direction: String, // "TX", "RX", "SYS"
    val channel: String,   // "BLE", "SPP", "SIM", "AUDIO"
    val ascii: String,
    val hex: String
)

data class RecordingItem(
    val fileName: String,
    val filePath: String,
    val timestampLabel: String,
    val durationMs: Long,
    val sizeBytes: Long,
    val freqTag: String
)

data class SmsMessage(
    val id: Long,
    val folder: String, // "Inbox", "Sent", "Draft"
    val peerId: String,
    val text: String,
    val timestamp: String,
    val freqMhz: String,
    val gpsLat: Double? = null,
    val gpsLon: Double? = null,
    val rssiDbm: Int? = null,
    val crcOk: Boolean? = null,
    val rawHex: String = "",
    val meshMsgId: Int? = null,
    val deliveredAckRssi: Int? = null, // Non-null when remote peer ACKed delivery with RSSI!
    val hopsRemaining: Int = 0,
    val sketchBitsHex: String = "" // Optional 32x24 monochrome off-grid sketch (96 bytes = 192 hex chars)
)

data class MeshNodeInfo(
    val nodeId: String,
    val lastSeen: String,
    val rssiDbm: Int,
    val freqMhz: String,
    val lat: Double? = null,
    val lon: Double? = null,
    val packetCount: Int = 1
)

enum class FskModemPreset(
    val label: String,
    val reg58: Int,
    val reg59Rx: Int,
    val syncA: Int,
    val syncB: Int,
    val baudLabel: String
) {
    H8_SMS("TD-H8 SMS (FFSK 1200)", 0x37C3, 0x1068, 0x85CF, 0xAB45, "1200 bps"),
    FSK_1200("FSK 1200 bps", 0x0001, 0x1068, 0x85CF, 0xAB45, "1200 bps"),
    FSK_2400("FSK 2400 bps", 0x1C01, 0x1068, 0x85CF, 0xAB45, "2400 bps"),
    NOAA_SAME("NOAA SAME (521 bps)", 0x1D01, 0x1020, 0xABAB, 0xABAB, "520.8 bps")
}

data class DtmfLogEntry(
    val id: Long,
    val digits: String,
    val freqMhz: String,
    val rssiDbm: Int,
    val timestamp: String
)

data class FskPacketEntry(
    val id: Long,
    val timestamp: String,
    val freqMhz: String,
    val rssiDbm: Int,
    val crcOk: Boolean,
    val syncHex: String,
    val rawHex: String,
    val decodedText: String,
    val presetLabel: String
)

data class ModemMonitorState(
    val dtmfWatchActive: Boolean = false,
    val liveDtmfTicker: String = "",
    val lastDtmfDigit: String = "",
    val dtmfLogs: List<DtmfLogEntry> = emptyList(),
    val fskSnifferActive: Boolean = false,
    val fskPreset: FskModemPreset = FskModemPreset.H8_SMS,
    val customSyncHex: String = "85CFAB45",
    val fskSyncDetected: Boolean = false,
    val fskLastStatus: String = "Idle — tap Start to listen on BK4819 silicon",
    val fskPackets: List<FskPacketEntry> = emptyList(),
    val lastGpsLat: Double? = null,
    val lastGpsLon: Double? = null,
    val gpsStatusText: String = "",
    val meshAutoRelay: Boolean = false, // Opt-in Meshtastic-style multi-hop TTL relay (guarded >=136 MHz)
    val meshAutoAck: Boolean = true,    // Auto-reply ACK with RSSI when receiving direct H8-Mesh message
    val meshTtlHops: Int = 2,           // 0..3 hops for outgoing H8-Mesh frames
    val meshNodes: List<MeshNodeInfo> = emptyList(),
    val pendingSketchBits: BooleanArray = BooleanArray(32 * 24)
)

data class UsbFlasherState(
    val usbConnected: Boolean = false,
    val usbPermissionGranted: Boolean = false,
    val usbDeviceLabel: String = "No BR23 USB bootloader connected",
    val chipProbeSummary: String = "",
    val selectedFirmwareName: String = "",
    val selectedFirmwareFormat: String = "",
    val selectedFirmwareSha256: String = "",
    val selectedFirmwareDetails: String = "",
    val autoRebootAfterFlash: Boolean = true,
    val isBusy: Boolean = false,
    val progress: Float = 0f,
    val statusText: String = "Hold PTT while powering on TD-H8, then connect USB-C cable to phone.",
    val lastResultSuccess: Boolean? = null
)

data class CloudUpdateState(
    val repoSlug: String = GitHubReleaseUpdater.DEFAULT_REPO_SLUG,
    val installedVersion: String = "3.4.0",
    val latestTag: String = "",
    val releaseNotes: String = "",
    val releaseUrl: String = "",
    val updateAvailable: Boolean = false,
    val apkAsset: CloudReleaseAsset? = null,
    val firmwareAssets: List<CloudReleaseAsset> = emptyList(),
    val isChecking: Boolean = false,
    val isDownloading: Boolean = false,
    val downloadProgress: Float = 0f,
    val statusText: String = "Tap Check GitHub for app updates & cloud radio firmware",
    val autoCheckOnLaunch: Boolean = true
)

data class HamSuiteState(
    // 1. Bell 202 1200 bps AFSK APRS + KISS TCP TNC Server (:8001)
    val aprsListening: Boolean = false,
    val kissServerRunning: Boolean = false,
    val kissClients: Int = 0,
    val aprsCallsign: String = "N0CALL-7",
    val aprsPath: String = "WIDE1-1,WIDE2-1",
    val aprsPackets: List<AprsPacket> = emptyList(),
    val localIpAddresses: List<String> = emptyList(),
    // 2. Wireless Hamlib rigctld CAT Server (:4532)
    val rigctldRunning: Boolean = false,
    val rigctldClients: Int = 0,
    val rigctldAllowPtt: Boolean = false,
    val rigctldStatus: String = "Stopped — start for Gpredict, FLdigi, WSJT-X, or HRD",
    // 3. Live SSTV Image Decoder (Robot36 / PD120 ISS / Martin M1 / Scottie S1)
    val sstvListening: Boolean = false,
    val sstvMode: SstvMode = SstvMode.AUTO,
    val sstvStatus: String = "Idle — waiting for 1900 Hz VIS header or Force Sync",
    val sstvLine: Int = 0,
    val sstvTotalLines: Int = 240,
    val sstvBitmap: Bitmap? = null,
    val sstvRevision: Int = 0,
    // 4. Live CW Morse Goertzel Decoder
    val cwListening: Boolean = false,
    val cwPitchHz: Int = 700,
    val cwWpm: Int = 18,
    val cwDecodedText: String = "",
    // 5. ADIF v3.1.4 Logbook & Maidenhead Grid
    val myGridSquare: String = "",
    val qsoLogs: List<QsoLogEntry> = emptyList()
)

data class LiveRadioState(
    val connectionState: ConnectionState = ConnectionState.DISCONNECTED,
    val isBleConnected: Boolean = false,
    val isSppConnected: Boolean = false,
    val connectedDeviceName: String = "Not Connected",
    val connectedAddress: String = "",
    val discoveredServices: List<String> = emptyList(),
    val firmwareVersion: String = "V1.0.12",
    val hardwareVersion: String = "HW100",
    val modelName: String = "TD-H8-4rd",
    val batteryVoltage: Float = 8.18f,
    val batteryPercent: Int = 88,
    val hasLiveBatteryVoltage: Boolean = false,
    val activeVfo: Int = 0, // 0=A, 1=B
    val channelAIndex: Int = 1,
    val channelBIndex: Int = 15,
    val vfoAChannel: ChannelMemory = ChannelMemory(
        index = 0,
        name = "VFO A",
        rxFreqHz = 146_520_000L,
        txFreqHz = 146_520_000L,
        power = TxPower.HIGH,
        bandwidth = Bandwidth.WIDE,
        modulation = Modulation.FM
    ),
    val vfoBChannel: ChannelMemory = ChannelMemory(
        index = 0,
        name = "VFO B",
        rxFreqHz = 446_000_000L,
        txFreqHz = 446_000_000L,
        power = TxPower.HIGH,
        bandwidth = Bandwidth.WIDE,
        modulation = Modulation.FM
    ),
    val vfoFineTuneMode: Boolean = true, // true = live BLE VFO fine-tune, false = memory CH step
    val fineTuneStepHz: Long = 12_500L,  // 500 Hz .. 1 MHz
    val liveVfoSyncStatus: String = "",  // e.g. "Synced 146.52000 MHz"
    val isTransmitting: Boolean = false,
    val isPttLatched: Boolean = false,
    val txElapsedSec: Int = 0,
    val isReceiving: Boolean = false,
    val hasLiveHardwareRssi: Boolean = false,
    val hasFastTuneFirmware: Boolean = false,
    val hasBtAudioV21Firmware: Boolean = false,
    val hasV3DigitalSubsystem: Boolean = false,
    val v3ProtoVer: Int = 0, // 0x31 = v3.1, 0x32 = v3.2 (+EXFLASH_READ)
    val bk4819ChipId: Int = 0,
    val bkNoise: Int = 0,
    val bkGlitch: Int = 0,
    val bkAfAmp: Int = 0,
    val sdrRfGainMode: Int = 0, // 0=Auto AGC, 1=Max, 2=Med, 3=Atten, 4=Hard Atten
    val sdrAfMode: Int = 1,     // BK4819 REG_47 AF_SEL: 1=FM, 2=AM, 3=Baseband, 6=Raw Disc, 7=1kHz Tone
    val sdrAfGain: Int = 14,    // BK4819 REG_48 AF_DAC_GAIN (0..15)
    val sdrCompanderEnabled: Boolean = false, // BK4819 REG_31 bit 3
    val sdrScramblerEnabled: Boolean = false, // BK4819 REG_31 bit 1
    val sdrScramblerHz: Int = 3300,           // BK4819 REG_71 = round(hz * 10.32444)
    val btTxPowerLevel: Int = 0,              // v3.4 PARAM_BT_TX_PWR: 0=Factory, 1=Boost, 2=Max 0xA8
    val sdrToneScanResult: String = "",
    val radioSpeakerMuted: Boolean = false,
    val liveHardwareRxOpen: Boolean = false,
    val liveHardwareMrMode: Boolean = false,
    val liveHardwareChannelNum: Int = 255,
    val rssiRaw: Int = 0,
    val rssiDbm: Int = -125, // -135..-20 (BK4819 REG_67: raw/2 - 160)
    val rssiPeakDbm: Int = -125,
    val backgroundMode: Boolean = false,
    val monitorOpen: Boolean = false,
    val activeServiceTarget: BleServiceTarget = BleServiceTarget.ODMASTER_PRIMARY,
    val handshakeProfile: HandshakeProfile = HandshakeProfile.H8_H9_ODMASTER,
    val syncInProgress: Boolean = false,
    val syncProgress: Float = 0f,
    val syncStatusText: String = "",
    val settingsSyncStatus: String = "",
    val settingsLoadedFromRadio: Boolean = false,
    val autoSyncSettings: Boolean = true,
    val autoOptimizeForScan: Boolean = true
)

enum class RadioFilterPreset(val label: String, val desc: String) {
    OFF("Off", "Raw unmodified radio audio (zero filtering)"),
    VOICE("Voice", "300–3.2 kHz bandpass + light hiss reduction + soft limiter"),
    CLEAR("Clear", "300–2.8 kHz bandpass + adaptive FM hiss filter + noise gate + AGC"),
    MAX_NR("Max NR", "320–2.4 kHz tight voice filter + strong hiss NR + weak-signal AGC")
}

data class AudioEngineState(
    val bluetoothScoActive: Boolean = false,
    val isRadioClassicBtAudioDetected: Boolean = false,
    val btAudioDeviceName: String = "Phone Speaker / Mic",
    val audioOutputRouteLabel: String = "Phone Speaker",
    val playRadioOnPhoneEnabled: Boolean = false,
    val phoneSpeakerGain: Float = 1.4f,
    val filterPreset: RadioFilterPreset = RadioFilterPreset.CLEAR,
    val noiseBlankerEnabled: Boolean = true,
    val autoNotchEnabled: Boolean = true,
    val activeNotchHz: Int = 0, // Non-zero when Auto-Notch is actively suppressing a carrier whine/tone
    val applyFilterToRecordings: Boolean = true,
    val noiseReductionDb: Float = 0f,
    val remoteMicEnabled: Boolean = false,
    val autoRecordOnPtt: Boolean = true,
    val autoRecordRxEnabled: Boolean = false,
    val rxRecordThresholdDb: Float = -34f,
    val rxRecordHangSec: Float = 2.5f,
    val isAutoRxRecording: Boolean = false,
    val isRecording: Boolean = false,
    val isMonitorListening: Boolean = false,
    val recordingElapsedSec: Int = 0,
    val micLevel: Float = 0f, // 0..1
    val audioDb: Float = -80f, // -85..0 dBFS
    val audioSpectrumBins: List<Float> = List(32) { 0f }, // 32 FFT bins (200Hz..4kHz)
    val waveformHistory: List<Float> = List(36) { 0.06f },
    val voxHandsFreeEnabled: Boolean = false,
    val voxThreshold: Float = 0.35f,
    val voxHangSec: Float = 1.5f,
    val voxTriggered: Boolean = false,
    val playingFilePath: String? = null,
    val isPlayingAudio: Boolean = false,
    val playbackProgress: Float = 0f,
    val recordings: List<RecordingItem> = emptyList()
)

enum class SweepMode(val label: String) {
    CHANNEL_BANK("Channel Scan"),
    BAND_VFO("Band Scan")
}

enum class ChannelBankFilter(val label: String) {
    ALL("All Saved"),
    NOAA("NOAA"),
    GMRS("GMRS"),
    CB("CB AM"),
    HAM("2m / 70cm")
}

enum class SweepHitAction(val label: String, val desc: String) {
    PAUSE_AND_LISTEN("Hold & Listen", "Pause on active signal, auto-resume"),
    LOG_AND_CONTINUE("Log & Scan", "Log every hit & keep scanning"),
    STOP_ON_HIT("Lock First", "Stop immediately on first active hit")
}

data class BandSweepPreset(
    val id: String,
    val name: String,
    val startHz: Long,
    val endHz: Long,
    val stepHz: Long,
    val modulation: Modulation = Modulation.FM,
    val discreteFreqsHz: List<Long> = emptyList() // If non-empty, sweep exact list instead of linear range
)

fun formatSUnit(dbm: Int): String = when {
    dbm <= -127 -> "S0"
    dbm <= -121 -> "S1"
    dbm <= -115 -> "S2"
    dbm <= -109 -> "S3"
    dbm <= -103 -> "S4"
    dbm <= -97  -> "S5"
    dbm <= -91  -> "S6"
    dbm <= -85  -> "S7"
    dbm <= -79  -> "S8"
    dbm <= -73  -> "S9"
    dbm <= -63  -> "S9+10"
    dbm <= -53  -> "S9+20"
    dbm <= -43  -> "S9+30"
    else        -> "S9+40"
}

data class SweepHit(
    val freqHz: Long,
    val label: String,
    val modulation: Modulation = Modulation.FM,
    val peakDb: Float = -105f,       // Real RF dBm when hardware RSSI active, or AF dBFS fallback
    val snrDb: Float = 0f,           // dB above adaptive band noise floor
    val isHardwareRssi: Boolean = true,
    val peakNorm: Float = 0.5f,      // 0..1
    val hitCount: Int = 1,
    val activeSec: Int = 0,          // Total seconds heard active
    val lastHeard: String = "",
    val channelIndex: Int? = null,
    val savedToChannel: Int? = null,
    val detectedSubAudio: SubAudio = SubAudio(),
    val signalTypeTag: String = "",  // e.g. "VOICE", "CARRIER", "DATA", "FSK"
    val detectedDtmf: String = "",
    val fingerprinted: Boolean = false
) {
    fun freqMhzFormatted(): String = String.format(Locale.US, "%3.5f", freqHz / 1_000_000.0)
    fun sUnitLabel(): String = formatSUnit(peakDb.toInt())
}

data class SweepState(
    val isRunning: Boolean = false,
    val isPausedOnHit: Boolean = false,
    val mode: SweepMode = SweepMode.BAND_VFO,
    val bankFilter: ChannelBankFilter = ChannelBankFilter.ALL,
    val hitAction: SweepHitAction = SweepHitAction.PAUSE_AND_LISTEN,
    val selectedPresetId: String = "noaa",
    val startFreqHz: Long = 162_400_000L,
    val endFreqHz: Long = 162_550_000L,
    val stepHz: Long = 25_000L,
    val modulation: Modulation = Modulation.FM,
    val dwellMs: Long = 260L,
    val hangSec: Int = 3,
    val usingHardwareRssi: Boolean = true, // True = real BK4819 AT+RSSI? dBm; False = AF audio dBFS fallback
    val usingFastRamTune: Boolean = false, // True = zero-EEPROM AT+FREQ= RAM tuning (~10-14 ch/s)
    val usingV3BatchSweep: Boolean = false, // True = on-radio v3.1 SWEEP_BATCH (~98 ch/s!)
    val spectrumBins: List<Pair<Long, Int>> = emptyList(), // Live spectrum analyzer bins (freqHz -> dBm)
    val spectrumWaterfall: List<List<Int>> = emptyList(),  // Rolling last-18-pass dBm rows for SDR waterfall
    val autoNoiseFloor: Boolean = true,    // Strategy C+ Adaptive P35 band noise floor + SNR margin
    val snrMarginDb: Float = 10f,          // +dB above P35 floor when autoNoiseFloor=true (99.0% F1 optimum)
    val rfThresholdDbm: Float = -102f,     // Manual fixed RF dBm trigger (-128..-50 dBm) when autoNoiseFloor=false
    val rfNoiseFloorDbm: Float = -122f,    // Live estimated P35 band noise floor (dBm)
    val currentRssiDbm: Int = -135,        // Latest step BK4819 hardware dBm
    val currentChannelLabel: String = "",  // Current channel/preset name being checked
    val scanRateChPerSec: Float = 0f,      // Live measured scan speed (ch/s)
    val thresholdDb: Float = -38f,         // Audio AF fallback threshold (-70..-10 dBFS)
    val noiseFloorDb: Float = -58f,        // Audio AF fallback floor
    val autoRecordHits: Boolean = false,
    val autoFingerprintHits: Boolean = true, // Smart Signal Hunter: auto-decode CTCSS/DCS, Voice/Carrier & DTMF on new hits!
    val currentFreqHz: Long = 162_400_000L,
    val currentStepIndex: Int = 0,
    val totalSteps: Int = 7,
    val sweepPassCount: Int = 0,
    val liveSignalNorm: Float = 0f,        // 0..1 current step reading
    val hits: List<SweepHit> = emptyList(),
    val ignoredFreqsHz: Set<Long> = emptySet(),
    val statusText: String = "Pick a band or channel bank and tap Start Scan"
) {
    val effectiveRfThresholdDbm: Float
        get() = if (autoNoiseFloor) (rfNoiseFloorDbm + snrMarginDb).coerceIn(-128f, -45f) else rfThresholdDbm
}

object RadioTables {
    val SWEEP_PRESETS: List<BandSweepPreset> = listOf(
        BandSweepPreset(
            id = "noaa",
            name = "NOAA WX (7ch)",
            startHz = 162_400_000L,
            endHz = 162_550_000L,
            stepHz = 25_000L,
            modulation = Modulation.FM
        ),
        BandSweepPreset(
            id = "cb_active",
            name = "CB Active (6ch AM)",
            startHz = 27_025_000L,
            endHz = 27_385_000L,
            stepHz = 10_000L,
            modulation = Modulation.AM,
            discreteFreqsHz = listOf(
                27_025_000L, // CH 6 Super Bowl
                27_065_000L, // CH 9 Emergency
                27_165_000L, // CH 17 Truckers West
                27_185_000L, // CH 19 Highway
                27_285_000L, // CH 28 Calling
                27_385_000L  // CH 38 DX
            )
        ),
        BandSweepPreset(
            id = "cb_all",
            name = "CB 1–40 (AM)",
            startHz = 26_965_000L,
            endHz = 27_405_000L,
            stepHz = 10_000L,
            modulation = Modulation.AM,
            discreteFreqsHz = listOf(
                26_965_000L, 26_975_000L, 26_985_000L, 27_005_000L, 27_015_000L,
                27_025_000L, 27_035_000L, 27_055_000L, 27_065_000L, 27_075_000L,
                27_085_000L, 27_105_000L, 27_115_000L, 27_125_000L, 27_135_000L,
                27_155_000L, 27_165_000L, 27_175_000L, 27_185_000L, 27_205_000L,
                27_215_000L, 27_225_000L, 27_255_000L, 27_235_000L, 27_245_000L,
                27_265_000L, 27_275_000L, 27_285_000L, 27_295_000L, 27_305_000L,
                27_315_000L, 27_325_000L, 27_335_000L, 27_345_000L, 27_355_000L,
                27_365_000L, 27_375_000L, 27_385_000L, 27_395_000L, 27_405_000L
            )
        ),
        BandSweepPreset(
            id = "gmrs",
            name = "GMRS 1–22",
            startHz = 462_550_000L,
            endHz = 462_725_000L,
            stepHz = 12_500L,
            modulation = Modulation.FM,
            discreteFreqsHz = listOf(
                462_550_000L, 462_562_500L, 462_575_000L, 462_587_500L,
                462_600_000L, 462_612_500L, 462_625_000L, 462_637_500L,
                462_650_000L, 462_662_500L, 462_675_000L, 462_687_500L,
                462_700_000L, 462_712_500L, 462_725_000L
            )
        ),
        BandSweepPreset(
            id = "2m_rpt",
            name = "2m Ham 146–148",
            startHz = 146_400_000L,
            endHz = 147_600_000L,
            stepHz = 25_000L,
            modulation = Modulation.FM
        ),
        BandSweepPreset(
            id = "2m_simp",
            name = "2m Simplex",
            startHz = 146_400_000L,
            endHz = 146_595_000L,
            stepHz = 15_000L,
            modulation = Modulation.FM
        ),
        BandSweepPreset(
            id = "70cm_call",
            name = "70cm Ham 445–447",
            startHz = 445_000_000L,
            endHz = 447_000_000L,
            stepHz = 25_000L,
            modulation = Modulation.FM
        ),
        BandSweepPreset(
            id = "murs",
            name = "MURS (5ch)",
            startHz = 151_820_000L,
            endHz = 154_600_000L,
            stepHz = 25_000L,
            modulation = Modulation.FM,
            discreteFreqsHz = listOf(151_820_000L, 151_880_000L, 151_940_000L, 154_570_000L, 154_600_000L)
        ),
        BandSweepPreset(
            id = "marine",
            name = "Marine VHF",
            startHz = 156_300_000L,
            endHz = 157_000_000L,
            stepHz = 25_000L,
            modulation = Modulation.FM
        ),
        BandSweepPreset(
            id = "airband",
            name = "Airband AM",
            startHz = 118_000_000L,
            endHz = 128_000_000L,
            stepHz = 50_000L,
            modulation = Modulation.AM
        )
    )

    val STEP_SIZES = listOf("0.5K", "2.5K", "5.0K", "6.25K", "8.33K", "10K", "12.5K", "25K", "50K")

    val LANGUAGES = listOf(
        "English", "Chinese", "Turkish", "Russian", "German", "Spanish", "Italian", "French", "Thai"
    )

    val MENU_COLORS = listOf(
        "Blue", "Red", "Green", "Yellow", "Purple", "Orange",
        "L.Blue", "Cyan", "Gray", "D.Blue", "L.Green", "Brown",
        "Pink", "B.Red", "G.Blue", "L.Gray", "LG.Blue", "LB.Blue"
    )

    val PF_ACTIONS = listOf("None", "FM Radio", "Lamp", "Tone", "Alarm", "Weather", "PTT2")
    val PF_LONG_ACTIONS = listOf("PTT2", "None", "FM Radio", "Lamp", "Cancel Sq", "Tone", "Alarm", "Weather")
    val POWER_SAVE_OPTIONS = listOf("OFF", "1:1", "1:2", "1:3", "1:4")
    val BACKLIGHT_OPTIONS = listOf(0 to "Always On", 5 to "5s", 10 to "10s", 15 to "15s", 30 to "30s")
    val TOT_OPTIONS = listOf(0, 30, 60, 90, 120, 150, 180, 210)
    val ROGER_OPTIONS = listOf("OFF", "TONE1", "TONE2")
    val PWR_ON_OPTIONS = listOf("Voltage", "Message", "Picture")
    val DISPLAY_MODE_OPTIONS = listOf("Single", "Dual", "Classic")
    val DISP_TYPE_OPTIONS = listOf("Freq + Num", "Name + Num")
    val DRSP_OPTIONS = listOf("Null", "Ring", "Reply", "Both")
    val DHOLD_OPTIONS = listOf("OFF", "5s", "10s", "15s")
    val DTMF_SPEED_OPTIONS = listOf("80ms", "90ms", "100ms", "110ms", "120ms", "130ms", "140ms", "150ms")
    val TONE_BURST_OPTIONS = listOf("1000 Hz", "1450 Hz", "1750 Hz", "2100 Hz")
    val SCAN_MODE_OPTIONS = listOf("TO (Time)", "CO (Carrier)", "SE (Search)")
    val BT_MODE_OPTIONS = listOf("Receiver", "Emitter")
    val OD_PTT_OPTIONS = listOf("OD", "OD+Analog")
    val ALARM_OPTIONS = listOf("Local", "TS", "Local+TS")
    val PTT_ID_OPTIONS = listOf("OFF", "BOT", "EOT", "BOTH")

    // Official 40 US FCC Citizens Band (CB) AM Channels (Part 95D, RX-only on TD-H8 Gen 4)
    val CB_CHANNELS: List<Pair<String, Long>> = listOf(
        "CB 01" to 26_965_000L,
        "CB 02" to 26_975_000L,
        "CB 03" to 26_985_000L,
        "CB 04" to 27_005_000L,
        "CB 05" to 27_015_000L,
        "CB 06 BOWL" to 27_025_000L,
        "CB 07" to 27_035_000L,
        "CB 08" to 27_055_000L,
        "CB 09 EMERG" to 27_065_000L,
        "CB 10" to 27_075_000L,
        "CB 11" to 27_085_000L,
        "CB 12" to 27_105_000L,
        "CB 13" to 27_115_000L,
        "CB 14" to 27_125_000L,
        "CB 15" to 27_135_000L,
        "CB 16" to 27_155_000L,
        "CB 17" to 27_165_000L,
        "CB 18" to 27_175_000L,
        "CB 19 HWY" to 27_185_000L,
        "CB 20" to 27_205_000L,
        "CB 21" to 27_215_000L,
        "CB 22" to 27_225_000L,
        "CB 23" to 27_255_000L,
        "CB 24" to 27_235_000L,
        "CB 25" to 27_245_000L,
        "CB 26" to 27_265_000L,
        "CB 27" to 27_275_000L,
        "CB 28" to 27_285_000L,
        "CB 29" to 27_295_000L,
        "CB 30" to 27_305_000L,
        "CB 31" to 27_315_000L,
        "CB 32" to 27_325_000L,
        "CB 33" to 27_335_000L,
        "CB 34" to 27_345_000L,
        "CB 35" to 27_355_000L,
        "CB 36" to 27_365_000L,
        "CB 37" to 27_375_000L,
        "CB 38" to 27_385_000L,
        "CB 39" to 27_395_000L,
        "CB 40" to 27_405_000L
    )

    // Exact 11 NOAA Weather Frequencies extracted from TID-H8-4rd-Gen-1.0.12.bin @ 0x099ffc
    val NOAA_CHANNELS: List<Pair<String, Long>> = listOf(
        "NOAA 1 (WX1)" to 162_550_000L,
        "NOAA 2 (WX2)" to 162_400_000L,
        "NOAA 3 (WX3)" to 162_475_000L,
        "NOAA 4 (WX4)" to 162_425_000L,
        "NOAA 5 (WX5)" to 162_450_000L,
        "NOAA 6 (WX6)" to 162_500_000L,
        "NOAA 7 (WX7)" to 162_525_000L,
        "NOAA 8 (CAN)" to 161_650_000L,
        "NOAA 9 (CAN)" to 161_775_000L,
        "NOAA 10 (CAN)" to 161_750_000L,
        "NOAA 11 (MAR)" to 162_000_000L
    )

    // Exact 30 GMRS Frequencies extracted from TID-H8-4rd-Gen-1.0.12.bin @ 0x09b938
    val GMRS_CHANNELS: List<Triple<String, Long, Long>> = listOf(
        Triple("GMRS 1", 462_562_500L, 462_562_500L),
        Triple("GMRS 2", 462_587_500L, 462_587_500L),
        Triple("GMRS 3", 462_612_500L, 462_612_500L),
        Triple("GMRS 4", 462_637_500L, 462_637_500L),
        Triple("GMRS 5", 462_662_500L, 462_662_500L),
        Triple("GMRS 6", 462_687_500L, 462_687_500L),
        Triple("GMRS 7", 462_712_500L, 462_712_500L),
        Triple("GMRS 8", 467_562_500L, 467_562_500L),
        Triple("GMRS 9", 467_587_500L, 467_587_500L),
        Triple("GMRS 10", 467_612_500L, 467_612_500L),
        Triple("GMRS 11", 467_637_500L, 467_637_500L),
        Triple("GMRS 12", 467_662_500L, 467_662_500L),
        Triple("GMRS 13", 467_687_500L, 467_687_500L),
        Triple("GMRS 14", 467_712_500L, 467_712_500L),
        Triple("GMRS 15", 462_550_000L, 462_550_000L),
        Triple("GMRS 16", 462_575_000L, 462_575_000L),
        Triple("GMRS 17", 462_600_000L, 462_600_000L),
        Triple("GMRS 18", 462_625_000L, 462_625_000L),
        Triple("GMRS 19", 462_650_000L, 462_650_000L),
        Triple("GMRS 20", 462_675_000L, 462_675_000L),
        Triple("GMRS 21", 462_700_000L, 462_700_000L),
        Triple("GMRS 22", 462_725_000L, 462_725_000L),
        Triple("GMRS RPT1", 462_550_000L, 467_550_000L),
        Triple("GMRS RPT2", 462_575_000L, 467_575_000L),
        Triple("GMRS RPT3", 462_600_000L, 467_600_000L),
        Triple("GMRS RPT4", 462_625_000L, 467_625_000L),
        Triple("GMRS RPT5", 462_650_000L, 467_650_000L),
        Triple("GMRS RPT6", 462_675_000L, 467_675_000L),
        Triple("GMRS RPT7", 462_700_000L, 467_700_000L),
        Triple("GMRS RPT8", 462_725_000L, 467_725_000L)
    )

    val CTCSS_TONES = listOf(
        67.0, 69.3, 71.9, 74.4, 77.0, 79.7, 82.5, 85.4, 88.5, 91.5,
        94.8, 97.4, 100.0, 103.5, 107.2, 110.9, 114.8, 118.8, 123.0, 127.3,
        131.8, 136.5, 141.3, 146.2, 151.4, 156.7, 159.8, 162.2, 165.5, 167.9,
        171.3, 173.8, 177.3, 179.9, 183.5, 186.2, 189.9, 192.8, 196.6, 199.5,
        203.5, 206.5, 210.7, 218.1, 225.7, 229.1, 233.6, 241.8, 250.3, 254.1
    )

    val DCS_CODES = listOf(
        23, 25, 26, 31, 32, 36, 43, 47, 51, 53, 54, 65, 71, 72, 73, 74,
        114, 115, 116, 122, 125, 131, 132, 134, 143, 145, 152, 155, 156, 162, 165, 172, 174,
        205, 212, 223, 225, 226, 243, 244, 245, 246, 251, 252, 255, 261, 263, 265, 266, 271, 274,
        306, 311, 315, 325, 331, 332, 343, 346, 351, 356, 364, 365, 371,
        411, 412, 413, 423, 431, 432, 445, 446, 452, 454, 455, 462, 464, 465, 466,
        503, 506, 516, 523, 526, 532, 546, 565,
        606, 612, 624, 627, 631, 632, 654, 662, 664,
        703, 712, 723, 731, 732, 734, 743, 754
    )

    fun buildDefaultChannels(): List<ChannelMemory> {
        val list = MutableList(200) { idx -> ChannelMemory(index = idx + 1) }
        val starters = listOf(
            ChannelMemory(1, "2M CALL", 146_520_000L, 146_520_000L, power = TxPower.HIGH),
            ChannelMemory(2, "2M SIMP 1", 146_550_000L, 146_550_000L, power = TxPower.MID),
            ChannelMemory(3, "2M SIMP 2", 146_580_000L, 146_580_000L, power = TxPower.MID),
            ChannelMemory(4, "2M RPT -600", 146_940_000L, 146_340_000L, txSubAudio = SubAudio(SubAudioType.CTCSS, 100.0), power = TxPower.HIGH),
            ChannelMemory(5, "70CM CALL", 446_000_000L, 446_000_000L, power = TxPower.HIGH),
            ChannelMemory(6, "70CM SIMP", 446_050_000L, 446_050_000L, power = TxPower.MID),
            ChannelMemory(7, "70CM RPT +5", 444_500_000L, 449_500_000L, txSubAudio = SubAudio(SubAudioType.CTCSS, 123.0), power = TxPower.HIGH),
            ChannelMemory(8, "APRS 144.39", 144_390_000L, 144_390_000L, power = TxPower.LOW),
            ChannelMemory(9, "ISS VOICE", 145_800_000L, 145_200_000L, txSubAudio = SubAudio(SubAudioType.CTCSS, 67.0), power = TxPower.MID),
            ChannelMemory(10, "AIR GUARD", 121_500_000L, 0L, modulation = Modulation.AM, bandwidth = Bandwidth.NARROW, power = TxPower.LOW),
            ChannelMemory(11, "AIR UNICOM", 122_800_000L, 0L, modulation = Modulation.AM, bandwidth = Bandwidth.NARROW, power = TxPower.LOW),
            ChannelMemory(12, "AIR ATIS", 127_850_000L, 0L, modulation = Modulation.AM, bandwidth = Bandwidth.NARROW, power = TxPower.LOW),
            ChannelMemory(13, "MURS 1", 151_820_000L, 151_820_000L, bandwidth = Bandwidth.NARROW, power = TxPower.LOW),
            ChannelMemory(14, "MURS 4", 154_570_000L, 154_570_000L, bandwidth = Bandwidth.WIDE, power = TxPower.LOW),
            ChannelMemory(15, "GMRS 1", 462_562_500L, 462_562_500L, power = TxPower.MID),
            ChannelMemory(16, "GMRS 15", 462_550_000L, 462_550_000L, power = TxPower.HIGH),
            ChannelMemory(17, "GMRS 20", 462_675_000L, 462_675_000L, txSubAudio = SubAudio(SubAudioType.CTCSS, 141.3), power = TxPower.HIGH),
            ChannelMemory(18, "GMRS RPT1", 462_550_000L, 467_550_000L, txSubAudio = SubAudio(SubAudioType.CTCSS, 141.3), power = TxPower.HIGH),
            ChannelMemory(19, "NOAA WX1", 162_550_000L, 0L, power = TxPower.LOW),
            ChannelMemory(20, "NOAA WX2", 162_400_000L, 0L, power = TxPower.LOW)
        )
        starters.forEach { ch -> list[ch.index - 1] = ch }
        return list
    }
}
