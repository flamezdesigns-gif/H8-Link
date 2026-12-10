package com.tidradio.h8link.protocol

import com.tidradio.h8link.model.*
import java.util.Locale
import java.util.UUID

/**
 * TIDRADIO TD-H8 Gen 4 (JieLi AC695N + BK4819, Firmware V1.0.12) Protocol Definition.
 *
 * Extracted directly from TID-H8-4rd-Gen-1.0.12.bin:
 *  - BLE GATT Profile @ 0x09c544 (Services 0xFF00, 0xAE30, 0xAF00, 0xAE00)
 *  - Classic SPP UUID 00001101-0000-1000-8000-00805f9b34fb (JL_SPP)
 *  - AT & SPP Control Commands @ 0x05a02c..0x05aa50
 *  - Virtual EEPROM Map @ 0x0000..0x537F
 */
object H8Protocol {
    // Standard Bluetooth SIG Base UUID
    private fun uuid16(shortHex: String): UUID =
        UUID.fromString("0000$shortHex-0000-1000-8000-00805f9b34fb")

    val CCCD_UUID: UUID = uuid16("2902")
    val SPP_UUID: UUID = uuid16("1101")

    // Service 0xFF00: Odmaster / Primary Companion Service
    val SERVICE_FF00: UUID = uuid16("ff00")
    val CHAR_FF01_NOTIFY: UUID = uuid16("ff01") // hdl 0x000c
    val CHAR_FF02_WRITE: UUID = uuid16("ff02")  // hdl 0x000f
    val CHAR_FF21_NOTIFY: UUID = uuid16("ff21") // hdl 0x0011
    val CHAR_FF22_WRITE: UUID = uuid16("ff22")  // hdl 0x0014

    // Service 0xAE30: JieLi Transparent Data UART
    val SERVICE_AE30: UUID = uuid16("ae30")
    val CHAR_AE01_WRITE: UUID = uuid16("ae01")  // hdl 0x0006 (AE30) / 0x0082 (AE00)
    val CHAR_AE02_NOTIFY: UUID = uuid16("ae02") // hdl 0x0008 (AE30) / 0x0084 (AE00)

    // Service 0xAF00: Custom Service
    val SERVICE_AF00: UUID = uuid16("af00")
    val CHAR_AF01_WRITE: UUID = uuid16("af01")  // hdl 0x0017
    val CHAR_AF02_NOTIFY: UUID = uuid16("af02") // hdl 0x0019

    // Service 0xAE00: JieLi RCSP / OTA
    val SERVICE_AE00: UUID = uuid16("ae00")

    // Verified Live AT & SPP Control Commands (ASCII)
    const val CMD_VERSION = "AT+GMR"
    const val CMD_NAME_QUERY = "AT+NAME?"
    const val CMD_BAUD_QUERY = "AT+BAUD?"
    const val CMD_MPTT_ON = "AT+MPTT=1"
    const val CMD_MPTT_OFF = "AT+MPTT=0"
    const val CMD_BGMODE_ON = "AT+BGMODE=1"
    const val CMD_BGMODE_OFF = "AT+BGMODE=0"
    const val CMD_SPP_PTT_PRESS = "+SPP=P"
    const val CMD_SPP_PTT_RELEASE = "+SPP=R"
    const val CMD_CH_UP = "CH_KEY=+"
    const val CMD_CH_DOWN = "CH_KEY=-"
    const val CMD_POWER_OFF = "+POWER=0"

    // CPS / Virtual EEPROM Framing Commands
    const val CPS_ACK: Byte = 0x06
    const val CPS_ID_REQ: Byte = 0x02
    const val CPS_READ: Byte = 0x52  // 'R'
    const val CPS_WRITE: Byte = 0x57 // 'W'
    const val CPS_EXIT: Byte = 0x45  // 'E'

    // Virtual EEPROM Memory Map (verified live on TD-H8-4rd-8336(BLE) / TDH84GEN)
    const val MEM_CHANNELS_START = 0x0000 // Slot 0 = FF, CH 1..199 = index * 16 (0x0010..0x0C70)
    const val MEM_SETTINGS_START = 0x0C80 // Verified Gen 4 settings block 1 (0x0C80..0x0C9F: PF keys, DTMF, Brightness)
    const val MEM_SETTINGS_B2 = 0x0CA0    // Verified Gen 4 settings block 2 (0x0CA0..0x0CBF: DualWatch, SQL, TOT, PowerSave, Backlight, TX bands...)
    const val MEM_NAMES_START = 0x0D40    // Verified live: 8-byte null-terminated channel names (CH 1 = 0x0D40, CH 88 = 0x0FF8)
    const val MEM_NAMES_MAX_CH = 88
    const val MEM_EXT_SETTINGS = 0x1F20   // Verified Gen 4 settings block 3 (0x1F20..0x1F3F: MicGain, BT, OD, Lang, Display, Color)
    const val MEM_VFO_A_BLOCK = 0x1940    // 32-byte block containing VFO A at offset +16 (0x1950..0x195F)
    const val MEM_VFO_B_BLOCK = 0x1960    // 32-byte block containing VFO B at offset +0  (0x1960..0x196F)
    const val MEM_DTMF_START = 0x1C00     // DTMF / ANI / Kill / Stun
    const val MEM_BT_START = 0x3000       // Verified Gen 4 settings block 4 (0x3000..0x301F: Alarm, PTT-Delay, TalkAround, SMS)
    const val MEM_TOTAL_SIZE = 0x1A00     // Core clone range (6656 bytes = 208 blocks of 32B)
    const val BLOCK_SIZE = 0x20           // 32 bytes per BLE read/write chunk

    fun buildReadFrame(address: Int, length: Int = BLOCK_SIZE): ByteArray = byteArrayOf(
        CPS_READ,
        ((address shr 8) and 0xFF).toByte(),
        (address and 0xFF).toByte(),
        (length and 0xFF).toByte()
    )

    /**
     * Verified live on TD-H8 Gen 4 (TDH84GEN):
     * Write frame MUST be 37 bytes: [0x57, addrHi, addrLo, 0x20] + 32-byte payload + [sum(all 36 bytes) & 0xFF].
     */
    fun buildWriteFrame(address: Int, payload: ByteArray): ByteArray {
        val frame = ByteArray(5 + payload.size)
        frame[0] = CPS_WRITE
        frame[1] = ((address shr 8) and 0xFF).toByte()
        frame[2] = (address and 0xFF).toByte()
        frame[3] = (payload.size and 0xFF).toByte()
        System.arraycopy(payload, 0, frame, 4, payload.size)
        var sum = 0
        for (i in 0 until 4 + payload.size) {
            sum += frame[i].toInt() and 0xFF
        }
        frame[4 + payload.size] = (sum and 0xFF).toByte()
        return frame
    }

    /**
     * Encode a single 16-byte channel or VFO record (verified live on TD-H8 Gen 4).
     */
    fun encodeChannelRecord(ch: ChannelMemory, isVfo: Boolean = false): ByteArray {
        val rec = ByteArray(16) { 0xFF.toByte() }
        if (ch.isEmpty) return rec
        val rx = encodeBcdFreq(ch.rxFreqHz)
        val tx = if (isVfo) {
            val diff = if (ch.txFreqHz > 0L) kotlin.math.abs(ch.txFreqHz - ch.rxFreqHz) else 0L
            if (diff == 0L) byteArrayOf(0x00, 0x00, 0x00, 0x00) else encodeBcdFreq(diff)
        } else {
            encodeBcdFreq(if (ch.txFreqHz > 0L) ch.txFreqHz else ch.rxFreqHz)
        }
        System.arraycopy(rx, 0, rec, 0, 4)
        System.arraycopy(tx, 0, rec, 4, 4)
        val rxSub = encodeSubAudio(ch.rxSubAudio)
        val txSub = encodeSubAudio(ch.txSubAudio)
        rec[8] = rxSub[0]
        rec[9] = rxSub[1]
        rec[10] = txSub[0]
        rec[11] = txSub[1]
        rec[12] = 0x00
        rec[13] = 0x00
        // Flags byte 14 (verified live on TD-H8 Gen 4 GMRS CH1-7=0x20 HIGH/WIDE, CH8-14=0x08 LOW/NARROW)
        var f14 = 0x00
        when (ch.power) {
            TxPower.HIGH -> f14 = f14 or 0x20
            TxPower.MID -> f14 = f14 or 0x10
            TxPower.LOW -> { /* 0x00 */ }
        }
        if (ch.bandwidth == Bandwidth.NARROW) f14 = f14 or 0x08
        if (ch.busyLock) f14 = f14 or 0x04
        if (ch.scramble) f14 = f14 or 0x02
        if (ch.modulation == Modulation.AM) f14 = f14 or 0x80
        rec[14] = f14.toByte()
        rec[15] = 0x00
        return rec
    }

    fun decodeChannelRecord(bytes: ByteArray, offset: Int, index1Based: Int, defaultName: String = "", isVfo: Boolean = false): ChannelMemory {
        val rxHz = decodeBcdFreq(bytes, offset)
        if (rxHz !in 18_000_000L..660_000_000L) return ChannelMemory(index = index1Based)
        val rawTx = decodeBcdFreq(bytes, offset + 4)
        val txHz = when {
            rawTx in 18_000_000L..660_000_000L -> rawTx
            isVfo && rawTx in 10_000L..100_000_000L -> rxHz + rawTx
            else -> rxHz
        }
        val rxSub = decodeSubAudio(bytes, offset + 8)
        val txSub = decodeSubAudio(bytes, offset + 10)
        val f14 = bytes[offset + 14].toInt() and 0xFF
        val power = when {
            (f14 and 0x20) != 0 -> TxPower.HIGH
            (f14 and 0x10) != 0 -> TxPower.MID
            else -> TxPower.LOW
        }
        return ChannelMemory(
            index = index1Based,
            name = defaultName.ifEmpty { String.format(Locale.US, "CH%03d", index1Based) },
            rxFreqHz = rxHz,
            txFreqHz = txHz,
            rxSubAudio = rxSub,
            txSubAudio = txSub,
            power = power,
            bandwidth = if ((f14 and 0x08) != 0) Bandwidth.NARROW else Bandwidth.WIDE,
            modulation = if ((f14 and 0x80) != 0) Modulation.AM else Modulation.FM,
            busyLock = (f14 and 0x04) != 0,
            scanAdd = true,
            scramble = (f14 and 0x02) != 0
        )
    }

    /**
     * Encode 4-byte little-endian BCD frequency (standard TIDRADIO / Baofeng 10 Hz units).
     * Example: 146.52000 MHz -> 14652000 -> BCD digits 00 20 65 14
     */
    fun encodeBcdFreq(freqHz: Long): ByteArray {
        if (freqHz <= 0L) return byteArrayOf(0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte())
        val units10Hz = (freqHz / 10L).coerceIn(0L, 99_999_999L)
        val digits = String.format(Locale.US, "%08d", units10Hz)
        val out = ByteArray(4)
        // Little-endian BCD pairs: [d6d7, d4d5, d2d3, d0d1]
        for (i in 0 until 4) {
            val hi = digits[6 - i * 2] - '0'
            val lo = digits[7 - i * 2] - '0'
            out[i] = ((hi shl 4) or lo).toByte()
        }
        return out
    }

    fun decodeBcdFreq(bytes: ByteArray, offset: Int): Long {
        if (offset + 4 > bytes.size) return 0L
        if ((0 until 4).all { (bytes[offset + it].toInt() and 0xFF) == 0xFF }) return 0L
        var result = 0L
        var mult = 1L
        for (i in 0 until 4) {
            val b = bytes[offset + i].toInt() and 0xFF
            val lo = b and 0x0F
            val hi = (b shr 4) and 0x0F
            if (lo > 9 || hi > 9) return 0L
            result += lo * mult
            mult *= 10L
            result += hi * mult
            mult *= 10L
        }
        return result * 10L
    }

    private fun encodeSubAudio(sub: SubAudio): ByteArray {
        return when (sub.type) {
            SubAudioType.NONE -> byteArrayOf(0xFF.toByte(), 0xFF.toByte())
            SubAudioType.CTCSS -> {
                val tenths = (sub.ctcssHz * 10.0).toInt().coerceIn(600, 2600)
                val d = String.format(Locale.US, "%04d", tenths)
                val b0 = (((d[2] - '0') shl 4) or (d[3] - '0')).toByte()
                val b1 = (((d[0] - '0') shl 4) or (d[1] - '0')).toByte()
                byteArrayOf(b0, b1)
            }
            SubAudioType.DCS_N -> {
                val idx = RadioTables.DCS_CODES.indexOf(sub.dcsCode).coerceAtLeast(0) + 1
                byteArrayOf((idx and 0xFF).toByte(), 0x80.toByte())
            }
            SubAudioType.DCS_I -> {
                val idx = RadioTables.DCS_CODES.indexOf(sub.dcsCode).coerceAtLeast(0) + 1
                byteArrayOf((idx and 0xFF).toByte(), 0xC0.toByte())
            }
        }
    }

    private fun decodeSubAudio(bytes: ByteArray, offset: Int): SubAudio {
        if (offset + 2 > bytes.size) return SubAudio()
        val b0 = bytes[offset].toInt() and 0xFF
        val b1 = bytes[offset + 1].toInt() and 0xFF
        if ((b0 == 0xFF && b1 == 0xFF) || (b0 == 0x00 && b1 == 0x00)) return SubAudio()
        if ((b1 and 0xC0) == 0xC0) {
            val code = RadioTables.DCS_CODES.getOrElse((b0 - 1).coerceAtLeast(0)) { 23 }
            return SubAudio(SubAudioType.DCS_I, dcsCode = code)
        }
        if ((b1 and 0x80) == 0x80) {
            val code = RadioTables.DCS_CODES.getOrElse((b0 - 1).coerceAtLeast(0)) { 23 }
            return SubAudio(SubAudioType.DCS_N, dcsCode = code)
        }
        val d0 = (b1 shr 4) and 0x0F
        val d1 = b1 and 0x0F
        val d2 = (b0 shr 4) and 0x0F
        val d3 = b0 and 0x0F
        if (d0 <= 9 && d1 <= 9 && d2 <= 9 && d3 <= 9) {
            val hz = (d0 * 1000 + d1 * 100 + d2 * 10 + d3) / 10.0
            if (hz in 60.0..260.0) return SubAudio(SubAudioType.CTCSS, ctcssHz = hz)
        }
        return SubAudio()
    }

    /**
     * Pack 200 channels + radio settings into a virtual EEPROM image buffer (0x1A00 bytes).
     */
    fun encodeMemoryImage(channels: List<ChannelMemory>, settings: RadioSettings): ByteArray {
        val mem = ByteArray(MEM_TOTAL_SIZE) { 0xFF.toByte() }

        // 1. Pack 199 channels: verified live on TD-H8 Gen 4 that CH 1 = 0x0010 .. CH 199 = 0x0C70
        channels.take(199).forEach { ch ->
            if (ch.index in 1..199 && !ch.isEmpty) {
                val base = MEM_CHANNELS_START + ch.index * 16
                val rec = encodeChannelRecord(ch, isVfo = false)
                System.arraycopy(rec, 0, mem, base, 16)
            }
        }

        // 1b. Pack 8-byte null-terminated channel names @ 0x0D40..0x0FFF (verified live: GMRS1..RPT8)
        channels.take(MEM_NAMES_MAX_CH).forEach { ch ->
            if (ch.index in 1..MEM_NAMES_MAX_CH && !ch.isEmpty) {
                val nBase = MEM_NAMES_START + (ch.index - 1) * 8
                val ascii = ch.name.take(7).toByteArray(Charsets.US_ASCII)
                for (i in 0 until 8) {
                    mem[nBase + i] = if (i < ascii.size) ascii[i] else 0x00
                }
            }
        }

        // 2. Pack Global Settings using verified TD-H8 Gen 4 V1.0.12 EEPROM bitfields (0x0C80..0x0CBF)
        val b80 = patchSettingsBlock0C80(ByteArray(32), settings)
        val ba0 = patchSettingsBlock0CA0(ByteArray(32), settings)
        System.arraycopy(b80, 0, mem, MEM_SETTINGS_START, 32)
        System.arraycopy(ba0, 0, mem, MEM_SETTINGS_B2, 32)
        return mem
    }

    /**
     * Safe read-modify-write patchers for ALL 4 firmware-verified TD-H8 Gen 4 V1.0.12 settings blocks.
     * Every unmapped / factory bit in each 32-byte block is preserved untouched!
     */
    fun patchSettingsBlock0C80(orig32: ByteArray, s: RadioSettings): ByteArray {
        val out = orig32.copyOf(32)
        out[0x10] = s.topShort.coerceIn(0, 7).toByte()
        out[0x11] = s.pf1Short.coerceIn(0, 6).toByte()
        out[0x12] = s.pf2Short.coerceIn(0, 6).toByte()
        out[0x13] = s.topLong.coerceIn(0, 7).toByte()
        out[0x14] = s.pf1Long.coerceIn(0, 7).toByte()
        out[0x15] = s.pf2Long.coerceIn(0, 7).toByte()
        out[0x18] = if (s.dcd) 1 else 0
        out[0x19] = s.dHoldIdx.coerceIn(0, 3).toByte()
        out[0x1A] = s.dRsp.coerceIn(0, 3).toByte()
        out[0x1B] = s.dtmfSpeedIdx.coerceIn(0, 7).toByte()
        out[0x1D] = (5 - s.brightness.coerceIn(1, 5)).coerceIn(0, 4).toByte()
        return out
    }

    fun patchSettingsBlock0CA0(orig32: ByteArray, s: RadioSettings): ByteArray {
        val out = orig32.copyOf(32)
        fun setBits(idx: Int, mask: Int, value: Int, shift: Int) {
            val cur = out[idx].toInt() and 0xFF
            out[idx] = ((cur and mask.inv()) or ((value shl shift) and mask)).toByte()
        }
        // 0x0CA0: bit1 = DTMF Side Tone
        setBits(0x00, 0x02, if (s.dtmfSideTone) 1 else 0, 1)
        // 0x0CA1: bit0=Voice, bit2=KeypadBeep, bit4=KeypadLock, bits6..7=ScanMode
        setBits(0x01, 0x01, if (s.voicePrompt) 1 else 0, 0)
        setBits(0x01, 0x04, if (s.keypadBeep) 1 else 0, 2)
        setBits(0x01, 0x10, if (s.keypadLock) 1 else 0, 4)
        setBits(0x01, 0xC0, s.scanMode.coerceIn(0, 2), 6)
        // 0x0CA2: bit2=DispTypeA, bit3=FMInterrupt, bits4..5=ToneBurst
        setBits(0x02, 0x04, s.dispTypeA.coerceIn(0, 1), 2)
        setBits(0x02, 0x08, if (s.fmInterrupt) 1 else 0, 3)
        setBits(0x02, 0x30, s.toneBurstIdx.coerceIn(0, 3), 4)
        // 0x0CA3: bit2=DualWatch (verified live!), bit4=DispTypeB, bits6..7=PwrOnDisp
        setBits(0x03, 0x04, if (s.dualWatch) 1 else 0, 2)
        setBits(0x03, 0x10, s.dispTypeB.coerceIn(0, 1), 4)
        setBits(0x03, 0xC0, s.pwrOnDisp.coerceIn(0, 2), 6)
        // 0x0CA7: bits0..2=VOX Level, bit6=STE
        setBits(0x07, 0x07, s.voxLevel.coerceIn(0, 5), 0)
        setBits(0x07, 0x40, if (s.ste) 1 else 0, 6)
        // 0x0CA8: lower nibble = Band A Step Freq, upper nibble = Band B Step Freq (keep both bands synced)
        val stepNib = s.stepIndex.coerceIn(0, RadioTables.STEP_SIZES.lastIndex) and 0x0F
        out[0x08] = ((stepNib shl 4) or stepNib).toByte()
        // 0x0CA9: Squelch Level (0..9)
        out[0x09] = s.squelchLevel.coerceIn(0, 9).toByte()
        // 0x0CAA: TOT (0..7 -> 0..210s)
        out[0x0A] = (s.totSeconds / 30).coerceIn(0, 7).toByte()
        // 0x0CAB: bit2=500TX, bit3=350TX, bit4=200TX, bits6..7=RogerBeep
        setBits(0x0B, 0x04, if (s.tx500Enable) 1 else 0, 2)
        setBits(0x0B, 0x08, if (s.tx350Enable) 1 else 0, 3)
        setBits(0x0B, 0x10, if (s.tx200Enable) 1 else 0, 4)
        setBits(0x0B, 0xC0, s.rogerBeep.coerceIn(0, 2), 6)
        // 0x0CAC: Power Save (0..4)
        out[0x0C] = s.powerSave.coerceIn(0, 4).toByte()
        // 0x0CAD: Backlight timeout index (0..4 -> Always, 5s, 10s, 15s, 30s)
        val blIdx = RadioTables.BACKLIGHT_OPTIONS.indexOfFirst { it.first == s.backlightSec }.let { if (it < 0) 3 else it }
        out[0x0D] = blIdx.coerceIn(0, 4).toByte()
        // 0x0CAE: bits0..3=VOX Delay (0..2 -> 1s..3s)
        setBits(0x0E, 0x0F, (s.voxDelaySec - 1).coerceIn(0, 2), 0)
        // 0x0CAF: bits4..6=Breath LED (preserve lower nibble!)
        setBits(0x0F, 0x70, if (s.breathLed) 1 else 0, 4)
        return out
    }

    fun patchSettingsBlock1F20(orig32: ByteArray, s: RadioSettings): ByteArray {
        val out = orig32.copyOf(32)
        out[0x00] = s.micGain.coerceIn(1, 5).toByte()
        out[0x01] = if (s.btEnabled) 1 else 0
        out[0x02] = s.btMode.coerceIn(0, 1).toByte()
        out[0x03] = s.btMicGain.coerceIn(1, 5).toByte()
        out[0x04] = s.btSpkGain.coerceIn(1, 5).toByte()
        out[0x05] = if (s.odPtt) 1 else 0
        out[0x06] = s.odMode.code.coerceIn(0, 2).toByte()
        out[0x08] = s.languageIndex.coerceIn(0, RadioTables.LANGUAGES.lastIndex).toByte()
        out[0x09] = s.displayMode.coerceIn(0, 2).toByte()
        out[0x0A] = s.menuColorIndex.coerceIn(0, RadioTables.MENU_COLORS.lastIndex).toByte()
        return out
    }

    fun patchSettingsBlock3000(orig32: ByteArray, s: RadioSettings): ByteArray {
        val out = orig32.copyOf(32)
        fun setBits(idx: Int, mask: Int, value: Int, shift: Int) {
            val cur = out[idx].toInt() and 0xFF
            out[idx] = ((cur and mask.inv()) or ((value shl shift) and mask)).toByte()
        }
        setBits(0x0A, 0x60, s.alarmMode.coerceIn(0, 2), 5)
        setBits(0x0B, 0x1F, s.pttDelayIdx.coerceIn(0, 29), 0)
        setBits(0x0C, 0x01, if (s.talkAround) 1 else 0, 0)
        setBits(0x15, 0x01, if (s.smsEnabled) 1 else 0, 0)
        return out
    }

    /**
     * Decode all 4 verified TD-H8 Gen 4 settings EEPROM blocks (0x0C80, 0x0CA0, 0x1F20, 0x3000).
     */
    fun decodeSettingsBlocks(
        b0C80: ByteArray?,
        b0CA0: ByteArray?,
        b1F20: ByteArray?,
        b3000: ByteArray?,
        fallback: RadioSettings
    ): RadioSettings {
        var s = fallback
        if (b0C80 != null && b0C80.size >= 32) {
            fun u8(i: Int) = b0C80[i].toInt() and 0xFF
            val brightRaw = u8(0x1D).coerceIn(0, 4)
            val dtmfSpdIdx = u8(0x1B).coerceIn(0, 7)
            val dHoldIdx = u8(0x19).coerceIn(0, 3)
            s = s.copy(
                topShort = u8(0x10).coerceIn(0, 7),
                pf1Short = u8(0x11).coerceIn(0, 6),
                pf2Short = u8(0x12).coerceIn(0, 6),
                topLong = u8(0x13).coerceIn(0, 7),
                pf1Long = u8(0x14).coerceIn(0, 7),
                pf2Long = u8(0x15).coerceIn(0, 7),
                dcd = u8(0x18) != 0,
                dHoldIdx = dHoldIdx,
                dHoldSec = dHoldIdx * 5,
                dRsp = u8(0x1A).coerceIn(0, 3),
                dtmfSpeedIdx = dtmfSpdIdx,
                dtmfSpeedMs = 80 + dtmfSpdIdx * 10,
                brightness = (5 - brightRaw).coerceIn(1, 5)
            )
        }
        if (b0CA0 != null && b0CA0.size >= 32) {
            fun u8(i: Int) = b0CA0[i].toInt() and 0xFF
            val ca0 = u8(0x00)
            val ca1 = u8(0x01)
            val ca2 = u8(0x02)
            val ca3 = u8(0x03)
            val ca7 = u8(0x07)
            val ca8 = u8(0x08)
            val cab = u8(0x0B)
            val cae = u8(0x0E)
            val caf = u8(0x0F)
            val blIdx = u8(0x0D).coerceIn(0, RadioTables.BACKLIGHT_OPTIONS.lastIndex)
            val totIdx = u8(0x0A).coerceIn(0, 7)
            s = s.copy(
                dtmfSideTone = (ca0 and 0x02) != 0,
                voicePrompt = (ca1 and 0x01) != 0,
                keypadBeep = (ca1 and 0x04) != 0,
                keypadLock = (ca1 and 0x10) != 0,
                scanMode = ((ca1 shr 6) and 0x03).coerceIn(0, 2),
                dispTypeA = (ca2 shr 2) and 0x01,
                fmInterrupt = (ca2 and 0x08) != 0,
                toneBurstIdx = (ca2 shr 4) and 0x03,
                dualWatch = (ca3 and 0x04) != 0,
                dispTypeB = (ca3 shr 4) and 0x01,
                pwrOnDisp = ((ca3 shr 6) and 0x03).coerceIn(0, 2),
                voxLevel = (ca7 and 0x07).coerceIn(0, 5),
                ste = (ca7 and 0x40) != 0,
                stepIndex = (ca8 and 0x0F).coerceIn(0, RadioTables.STEP_SIZES.lastIndex),
                squelchLevel = u8(0x09).coerceIn(0, 9),
                totSeconds = totIdx * 30,
                tx500Enable = (cab and 0x04) != 0,
                tx350Enable = (cab and 0x08) != 0,
                tx200Enable = (cab and 0x10) != 0,
                rogerBeep = ((cab shr 6) and 0x03).coerceIn(0, 2),
                powerSave = u8(0x0C).coerceIn(0, 4),
                backlightSec = RadioTables.BACKLIGHT_OPTIONS[blIdx].first,
                voxDelaySec = ((cae and 0x0F) + 1).coerceIn(1, 3),
                breathLed = ((caf shr 4) and 0x07) != 0
            )
        }
        if (b1F20 != null && b1F20.size >= 32) {
            fun u8(i: Int) = b1F20[i].toInt() and 0xFF
            val odCode = u8(0x06).coerceIn(0, 2)
            s = s.copy(
                micGain = u8(0x00).coerceIn(1, 5),
                btEnabled = u8(0x01) != 0,
                btMode = u8(0x02).coerceIn(0, 1),
                btMicGain = u8(0x03).coerceIn(1, 5),
                btSpkGain = u8(0x04).coerceIn(1, 5),
                odPtt = u8(0x05) != 0,
                odMode = OdMode.entries.firstOrNull { it.code == odCode } ?: s.odMode,
                languageIndex = u8(0x08).coerceIn(0, RadioTables.LANGUAGES.lastIndex),
                displayMode = u8(0x09).coerceIn(0, 2),
                menuColorIndex = u8(0x0A).coerceIn(0, RadioTables.MENU_COLORS.lastIndex)
            )
        }
        if (b3000 != null && b3000.size >= 32) {
            fun u8(i: Int) = b3000[i].toInt() and 0xFF
            val pttIdx = u8(0x0B) and 0x1F
            s = s.copy(
                alarmMode = ((u8(0x0A) shr 5) and 0x03).coerceIn(0, 2),
                pttDelayIdx = pttIdx.coerceIn(0, 29),
                pttDelayMs = (pttIdx + 1) * 100,
                talkAround = (u8(0x0C) and 0x01) != 0,
                smsEnabled = (u8(0x15) and 0x01) != 0
            )
        }
        return s
    }

    /**
     * Decode a downloaded virtual EEPROM image back into 200 channels + RadioSettings.
     */
    fun decodeMemoryImage(mem: ByteArray, fallbackSettings: RadioSettings): Pair<List<ChannelMemory>, RadioSettings> {
        val channels = MutableList(200) { idx -> ChannelMemory(index = idx + 1) }
        if (mem.size >= MEM_CHANNELS_START + 200 * 16) {
            // Verified live on TD-H8 Gen 4: CH 1 starts at 0x0010, names start at 0x0D40 (8 bytes each)
            for (chNum in 1..199) {
                val base = MEM_CHANNELS_START + chNum * 16
                val parsedName = if (chNum <= MEM_NAMES_MAX_CH && mem.size >= MEM_NAMES_START + chNum * 8) {
                    val nBase = MEM_NAMES_START + (chNum - 1) * 8
                    val sb = StringBuilder()
                    for (i in 0 until 8) {
                        val b = mem[nBase + i].toInt() and 0xFF
                        if (b == 0x00 || b == 0xFF) break
                        if (b in 32..126) sb.append(b.toChar())
                    }
                    sb.toString().trim()
                } else ""
                channels[chNum - 1] = decodeChannelRecord(mem, base, chNum, defaultName = parsedName, isVfo = false)
            }
        }

        var s = fallbackSettings
        if (mem.size >= MEM_SETTINGS_B2 + 32) {
            val b80 = mem.copyOfRange(MEM_SETTINGS_START, MEM_SETTINGS_START + 32)
            val ba0 = mem.copyOfRange(MEM_SETTINGS_B2, MEM_SETTINGS_B2 + 32)
            s = decodeSettingsBlocks(b80, ba0, null, null, fallbackSettings)
        }
        return channels to s
    }

    /**
     * Export 200-channel bank to CHIRP-compatible CSV format.
     */
    fun exportChirpCsv(channels: List<ChannelMemory>): String {
        val sb = StringBuilder()
        sb.appendLine("Location,Name,Frequency,Duplex,Offset,Tone,rToneFreq,cToneFreq,DtcsCode,DtcsPolarity,RxDtcsCode,CrossMode,Mode,TStep,Skip,Power,Comment")
        channels.filter { !it.isEmpty }.forEach { ch ->
            val rxMhz = ch.rxFreqHz / 1_000_000.0
            val diffMhz = if (ch.txFreqHz > 0L) (ch.txFreqHz - ch.rxFreqHz) / 1_000_000.0 else 0.0
            val duplex = when {
                ch.txFreqHz <= 0L -> "off"
                diffMhz > 0.0001 -> "+"
                diffMhz < -0.0001 -> "-"
                else -> ""
            }
            val offset = kotlin.math.abs(diffMhz)
            val toneMode = when {
                ch.txSubAudio.type == SubAudioType.CTCSS && ch.rxSubAudio.type == SubAudioType.CTCSS -> "TSQL"
                ch.txSubAudio.type == SubAudioType.CTCSS -> "Tone"
                ch.txSubAudio.type == SubAudioType.DCS_N || ch.txSubAudio.type == SubAudioType.DCS_I -> "DTCS"
                else -> ""
            }
            val rTone = if (ch.txSubAudio.type == SubAudioType.CTCSS) ch.txSubAudio.ctcssHz else 88.5
            val cTone = if (ch.rxSubAudio.type == SubAudioType.CTCSS) ch.rxSubAudio.ctcssHz else 88.5
            val dtcs = if (ch.txSubAudio.dcsCode > 0) ch.txSubAudio.dcsCode else 23
            val pol = if (ch.txSubAudio.type == SubAudioType.DCS_I) "RN" else "NN"
            val mode = when {
                ch.modulation == Modulation.AM -> "AM"
                ch.bandwidth == Bandwidth.NARROW -> "NFM"
                else -> "FM"
            }
            val skip = if (ch.scanAdd) "" else "S"
            val pwr = when (ch.power) {
                TxPower.LOW -> "2.0W"
                TxPower.MID -> "5.0W"
                TxPower.HIGH -> "10.0W"
            }
            sb.appendLine(
                String.format(
                    Locale.US,
                    "%d,%s,%.6f,%s,%.6f,%s,%.1f,%.1f,%03d,%s,%03d,Tone->Tone,%s,12.50,%s,%s,H8Link",
                    ch.index,
                    ch.name.replace(",", " "),
                    rxMhz, duplex, offset, toneMode, rTone, cTone, dtcs, pol, dtcs, mode, skip, pwr
                )
            )
        }
        return sb.toString()
    }

    /**
     * Import CHIRP-compatible CSV into the 200-channel memory bank.
     */
    fun importChirpCsv(csvText: String, existing: List<ChannelMemory>): Pair<List<ChannelMemory>, Int> {
        val result = existing.toMutableList()
        var imported = 0
        val lines = csvText.lines().drop(1)
        for (line in lines) {
            if (line.isBlank()) continue
            val cols = line.split(",")
            if (cols.size < 13) continue
            val loc = cols[0].trim().toIntOrNull() ?: continue
            if (loc !in 1..200) continue
            val name = cols[1].trim().take(12)
            val freqMhz = cols[2].trim().toDoubleOrNull() ?: continue
            val rxHz = kotlin.math.round(freqMhz * 1_000_000.0).toLong()
            val duplex = cols[3].trim()
            val offsetMhz = cols[4].trim().toDoubleOrNull() ?: 0.0
            val offsetHz = kotlin.math.round(offsetMhz * 1_000_000.0).toLong()
            val txHz = when (duplex) {
                "+" -> rxHz + offsetHz
                "-" -> (rxHz - offsetHz).coerceAtLeast(0L)
                "off" -> 0L
                else -> rxHz
            }
            val toneMode = cols[5].trim()
            val rTone = cols[6].trim().toDoubleOrNull() ?: 0.0
            val cTone = cols[7].trim().toDoubleOrNull() ?: 0.0
            val dtcs = cols[8].trim().toIntOrNull() ?: 23
            val pol = cols[9].trim()
            val txSub = when (toneMode) {
                "Tone", "TSQL" -> SubAudio(SubAudioType.CTCSS, ctcssHz = rTone)
                "DTCS" -> SubAudio(if (pol.startsWith("R")) SubAudioType.DCS_I else SubAudioType.DCS_N, dcsCode = dtcs)
                else -> SubAudio()
            }
            val rxSub = when (toneMode) {
                "TSQL" -> SubAudio(SubAudioType.CTCSS, ctcssHz = cTone)
                "DTCS" -> SubAudio(if (pol.endsWith("R")) SubAudioType.DCS_I else SubAudioType.DCS_N, dcsCode = dtcs)
                else -> SubAudio()
            }
            val modeStr = cols[12].trim().uppercase(Locale.US)
            val mod = if (modeStr == "AM") Modulation.AM else Modulation.FM
            val bw = if (modeStr == "NFM") Bandwidth.NARROW else Bandwidth.WIDE
            val skip = cols.getOrNull(14)?.trim() == "S"
            val pwrStr = cols.getOrNull(15)?.trim()?.uppercase(Locale.US) ?: ""
            val pwr = when {
                pwrStr.contains("1.") || pwrStr.contains("2.") || pwrStr == "L" -> TxPower.LOW
                pwrStr.contains("4.") || pwrStr.contains("5.") || pwrStr == "M" -> TxPower.MID
                else -> TxPower.HIGH
            }
            result[loc - 1] = ChannelMemory(
                index = loc,
                name = name,
                rxFreqHz = rxHz,
                txFreqHz = txHz,
                rxSubAudio = rxSub,
                txSubAudio = txSub,
                power = pwr,
                bandwidth = bw,
                modulation = mod,
                scanAdd = !skip
            )
            imported++
        }
        return result to imported
    }

    fun bytesToHex(bytes: ByteArray): String =
        bytes.joinToString(" ") { String.format(Locale.US, "%02X", it.toInt() and 0xFF) }

    fun hexToBytes(hex: String): ByteArray? {
        val clean = hex.replace("0x", "", ignoreCase = true)
            .replace(Regex("[^0-9A-Fa-f]"), "")
        if (clean.isEmpty() || clean.length % 2 != 0) return null
        return ByteArray(clean.length / 2) { i ->
            clean.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
    }
}
