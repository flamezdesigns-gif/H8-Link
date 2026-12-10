package com.tidradio.h8link.protocol

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * H8-Link v3.0 Unified Digital Binary Protocol (`AA 55 <cmd> <seq> <payload...>`)
 * Runs over BLE 0xFF22 -> 0xFF21 alongside stock Odmaster/AT compatibility.
 *
 * Delivers 32-byte full live radio RAM + BK4819 snapshots in ~30-45ms with ZERO CPS Clone Mode
 * and ZERO RX audio cutouts, plus direct live RAM parameter control, on-radio batch spectrum sweep,
 * and live hardware diagnostic introspection (BK4819 registers, RAM, MMIO peripherals, GPIOs).
 */
object H8V3Protocol {
    const val MAGIC_0: Byte = 0xAA.toByte()
    const val MAGIC_1: Byte = 0x55.toByte()

    const val CMD_GET_STATE: Int      = 0x01
    const val CMD_SET_FREQ: Int       = 0x02
    const val CMD_SET_PARAM: Int      = 0x03
    const val CMD_SWEEP_BATCH: Int    = 0x04
    const val CMD_BK_REG_RW: Int      = 0x05
    const val CMD_DIAG_MEM_READ: Int  = 0x06
    const val CMD_DIAG_MEM_WRITE: Int = 0x07
    const val CMD_DIAG_INFO: Int      = 0x08
    const val CMD_EXFLASH_READ: Int   = 0x09
    const val CMD_EXFLASH_WRITE: Int  = 0x0A // v3.4: Guarded zero-dropout SPI1 flash writer (0x900000 & 0xB00000 ONLY)
    const val CMD_FSK_XFER: Int       = 0x0B // v3.4: Atomic BK4819 FSK RX poll (sub=0), arm (sub=1), guarded TX 32B (sub=2)
    const val CMD_HUNT_FINGERPRINT: Int = 0x0C // v3.4: Single-shot on-radio CTCSS/DCS + DTMF + FSK + Voice fingerprint

    const val EXFLASH_CPS_BASE: Int   = 0x00900000 // Live CPS 0x0000..0x3FFF database on P25Q128H!
    const val EXFLASH_LOG_BASE: Int   = 0x00B00000 // Blank 1MB Black-Box / Mesh log partition on P25Q128H!

    const val FSK_SUB_RX_POLL: Int    = 0
    const val FSK_SUB_ARM_RX: Int     = 1
    const val FSK_SUB_TX_32B: Int     = 2

    const val REPLY_ERROR: Int        = 0xFF

    // SET_PARAM IDs
    const val PARAM_SQUELCH: Int      = 1 // 0..9 (0 = SQL OFF / OPEN)
    const val PARAM_DUAL_WATCH: Int   = 2 // 0|1
    const val PARAM_SPEAKER_AMP: Int  = 3 // 0=MUTE, 1=ON (NS8002 active-high SHDN)
    const val PARAM_BK4819_AF: Int    = 4 // 0|1
    const val PARAM_POWER_SAVE: Int   = 5 // 0..4
    const val PARAM_BT_RECONNECT: Int = 6 // triggers stock 0x060206(0)
    const val PARAM_ACTIVE_BAND: Int  = 7 // 0=A, 1=B
    const val PARAM_MODULATION: Int   = 8 // 0=FM, 1=AM
    const val PARAM_SCO_LINEIN: Int   = 9 // v3.3+: 0=stock MIC, 8=PA4 LINEIN0_R
    const val PARAM_BT_TX_PWR: Int    = 10 // v3.4+: 0=stock ramp, 1=range boost, 2=max flat 0xA8

    data class RadioV3State(
        val activeFreqHz: Long,
        val vfoAFreqHz: Long,
        val vfoBFreqHz: Long,
        val rssiRaw: Int,
        val rssiDbm: Int,
        val bkNoise: Int,
        val bkGlitch: Int,
        val bkAfAmp: Int,
        val squelchLevel: Int,
        val activeBand: Int,     // 0=A, 1=B
        val rxOpen: Boolean,
        val modAm: Boolean,
        val dualWatch: Boolean,
        val mrModeA: Boolean,
        val mrModeB: Boolean,
        val spkOn: Boolean,
        val bkAfFlag: Boolean,
        val chA: Int,
        val chB: Int,
        val stepIdx: Int,
        val powerSave: Int,
        val brightness: Int,
        val protoVer: Int
    )

    data class DiagInfo(
        val protoVer: Int,
        val featureFlags: Int,
        val bk4819Id: Int,
        val gpio0: Int,
        val portAIn: Int,
        val portBIn: Int,
        val portCIn: Int,
        val portDIn: Int,
        val caveAddr: Int
    )

    data class FskPollResult(
        val reg02: Int,
        val reg0B: Int,
        val rssiRaw: Int,
        val rssiDbm: Int,
        val rxBytes: ByteArray
    ) {
        val dtmfFound: Boolean get() = (reg02 and 0x0800) != 0
        val dtmfCode: Int get() = (reg0B shr 8) and 0x0F
        val fskSync: Boolean get() = (reg02 and 0x1000) != 0 || (reg0B and 0x00C0) != 0
        val crcOk: Boolean get() = (reg0B and 0x0010) != 0
    }

    data class HuntFingerprintResult(
        val rssiRaw: Int,
        val rssiDbm: Int,
        val noise: Int,
        val glitch: Int,
        val afAmp: Int,
        val reg68: Int,
        val reg69: Int,
        val reg6A: Int,
        val reg02: Int,
        val reg0B: Int
    )

    fun isV3Packet(bytes: ByteArray): Boolean =
        bytes.size >= 4 && bytes[0] == MAGIC_0 && bytes[1] == MAGIC_1

    fun buildFrame(cmd: Int, seq: Int, payload: ByteArray = ByteArray(0)): ByteArray {
        val out = ByteArray(4 + payload.size)
        out[0] = MAGIC_0
        out[1] = MAGIC_1
        out[2] = (cmd and 0xFF).toByte()
        out[3] = (seq and 0xFF).toByte()
        if (payload.isNotEmpty()) System.arraycopy(payload, 0, out, 4, payload.size)
        return out
    }

    fun buildGetState(seq: Int): ByteArray = buildFrame(CMD_GET_STATE, seq)

    fun buildSetFreq(seq: Int, freqHz: Long, modCode: Int, bandCode: Int = 2): ByteArray {
        val f10 = (freqHz / 10L).coerceIn(1_800_000L, 99_900_000L).toInt()
        val buf = ByteBuffer.allocate(6).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(f10)
        buf.put((modCode and 0xFF).toByte())
        buf.put((bandCode and 0xFF).toByte())
        return buildFrame(CMD_SET_FREQ, seq, buf.array())
    }

    fun buildSetParam(seq: Int, paramId: Int, value: Int): ByteArray =
        buildFrame(CMD_SET_PARAM, seq, byteArrayOf((paramId and 0xFF).toByte(), (value and 0xFF).toByte()))

    fun buildSweepBatch(
        seq: Int,
        startFreqHz: Long,
        stepHz: Long,
        count: Int,
        modAm: Boolean,
        restoreOrig: Boolean = true
    ): ByteArray {
        val buf = ByteBuffer.allocate(11).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt((startFreqHz / 10L).toInt())
        buf.putInt((stepHz / 10L).toInt())
        buf.put(count.coerceIn(1, 64).toByte())
        buf.put((if (modAm) 1 else 0).toByte())
        buf.put((if (restoreOrig) 1 else 0).toByte())
        return buildFrame(CMD_SWEEP_BATCH, seq, buf.array())
    }

    fun buildBkRegRead(seq: Int, reg: Int): ByteArray =
        buildFrame(CMD_BK_REG_RW, seq, byteArrayOf(0, (reg and 0x7F).toByte(), 0, 0))

    fun buildBkRegWrite(seq: Int, reg: Int, value16: Int): ByteArray {
        val buf = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN)
        buf.put(1.toByte())
        buf.put((reg and 0x7F).toByte())
        buf.putShort((value16 and 0xFFFF).toShort())
        return buildFrame(CMD_BK_REG_RW, seq, buf.array())
    }

    fun buildExflashRead(seq: Int, offset: Int, len: Int): ByteArray {
        val buf = ByteBuffer.allocate(5).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(offset)
        buf.put(len.coerceIn(1, 112).toByte())
        return buildFrame(CMD_EXFLASH_READ, seq, buf.array())
    }

    fun buildDiagMemRead(seq: Int, addr: Int, len: Int): ByteArray {
        val buf = ByteBuffer.allocate(5).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(addr)
        buf.put(len.coerceIn(1, 64).toByte())
        return buildFrame(CMD_DIAG_MEM_READ, seq, buf.array())
    }

    fun buildDiagInfo(seq: Int): ByteArray = buildFrame(CMD_DIAG_INFO, seq)

    fun buildExflashWrite(seq: Int, offset: Int, data: ByteArray): ByteArray {
        val len = data.size.coerceIn(1, 96)
        val buf = ByteBuffer.allocate(5 + len).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(offset)
        buf.put(len.toByte())
        buf.put(data, 0, len)
        return buildFrame(CMD_EXFLASH_WRITE, seq, buf.array())
    }

    fun buildFskRxPoll(seq: Int): ByteArray =
        buildFrame(CMD_FSK_XFER, seq, byteArrayOf(FSK_SUB_RX_POLL.toByte()))

    fun buildFskArmRx(seq: Int, reg58: Int, reg59Rx: Int, syncA: Int, syncB: Int): ByteArray {
        val buf = ByteBuffer.allocate(9).order(ByteOrder.LITTLE_ENDIAN)
        buf.put(FSK_SUB_ARM_RX.toByte())
        buf.putShort(reg58.toShort())
        buf.putShort(reg59Rx.toShort())
        buf.putShort(syncA.toShort())
        buf.putShort(syncB.toShort())
        return buildFrame(CMD_FSK_XFER, seq, buf.array())
    }

    fun buildFskTx32(seq: Int, payload32: ByteArray): ByteArray {
        val out = ByteArray(33)
        out[0] = FSK_SUB_TX_32B.toByte()
        System.arraycopy(payload32, 0, out, 1, minOf(32, payload32.size))
        return buildFrame(CMD_FSK_XFER, seq, out)
    }

    fun buildHuntFingerprint(seq: Int, freqHz: Long = 0L, modAm: Boolean = false): ByteArray {
        val buf = ByteBuffer.allocate(5).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(if (freqHz > 0L) (freqHz / 10L).toInt() else 0)
        buf.put((if (modAm) 1 else 0).toByte())
        return buildFrame(CMD_HUNT_FINGERPRINT, seq, buf.array())
    }

    fun parseFskPoll(pkt: ByteArray): FskPollResult? {
        if (!isV3Packet(pkt) || pkt.size < 12 || (pkt[2].toInt() and 0xFF) != (CMD_FSK_XFER or 0x80)) return null
        if ((pkt[4].toInt() and 0xFF) != FSK_SUB_RX_POLL) return null
        val bb = ByteBuffer.wrap(pkt, 5, 7).order(ByteOrder.LITTLE_ENDIAN)
        val r02 = bb.short.toInt() and 0xFFFF
        val r0b = bb.short.toInt() and 0xFFFF
        val rssiRaw = bb.short.toInt() and 0xFFFF
        val rxLen = (bb.get().toInt() and 0xFF).coerceIn(0, 32)
        val rxBytes = if (rxLen > 0 && pkt.size >= 12 + rxLen) pkt.copyOfRange(12, 12 + rxLen) else ByteArray(0)
        val dbm = ((rssiRaw / 2) - 160).coerceIn(-135, -20)
        return FskPollResult(r02, r0b, rssiRaw, dbm, rxBytes)
    }

    fun parseHuntFingerprint(pkt: ByteArray): HuntFingerprintResult? {
        if (!isV3Packet(pkt) || pkt.size < 22 || (pkt[2].toInt() and 0xFF) != (CMD_HUNT_FINGERPRINT or 0x80)) return null
        val bb = ByteBuffer.wrap(pkt, 4, 18).order(ByteOrder.LITTLE_ENDIAN)
        val rssiRaw = bb.short.toInt() and 0xFFFF
        val noise = bb.short.toInt() and 0xFFFF
        val glitch = bb.short.toInt() and 0xFFFF
        val afAmp = bb.short.toInt() and 0xFFFF
        val r68 = bb.short.toInt() and 0xFFFF
        val r69 = bb.short.toInt() and 0xFFFF
        val r6a = bb.short.toInt() and 0xFFFF
        val r02 = bb.short.toInt() and 0xFFFF
        val r0b = bb.short.toInt() and 0xFFFF
        val dbm = ((rssiRaw / 2) - 160).coerceIn(-135, -20)
        return HuntFingerprintResult(rssiRaw, dbm, noise, glitch, afAmp, r68, r69, r6a, r02, r0b)
    }

    fun parseGetState(pkt: ByteArray): RadioV3State? {
        if (!isV3Packet(pkt) || pkt.size < 32 || (pkt[2].toInt() and 0xFF) != (CMD_GET_STATE or 0x80)) return null
        val bb = ByteBuffer.wrap(pkt, 4, 28).order(ByteOrder.LITTLE_ENDIAN)
        val act10 = bb.int.toLong() and 0xFFFFFFFFL
        val vfoA10 = bb.int.toLong() and 0xFFFFFFFFL
        val vfoB10 = bb.int.toLong() and 0xFFFFFFFFL
        val rssiRaw = bb.short.toInt() and 0xFFFF
        val noise = bb.short.toInt() and 0xFFFF
        val glitch = bb.short.toInt() and 0xFFFF
        val afAmp = bb.short.toInt() and 0xFFFF
        val sql = (bb.get().toInt() and 0xFF).coerceIn(0, 9)
        val flags = bb.get().toInt() and 0xFF
        val chA = bb.get().toInt() and 0xFF
        val chB = bb.get().toInt() and 0xFF
        val step = bb.get().toInt() and 0xFF
        val ps = bb.get().toInt() and 0xFF
        val bri = bb.get().toInt() and 0xFF
        val pver = bb.get().toInt() and 0xFF
        val dbm = ((rssiRaw / 2) - 160).coerceIn(-135, -20)
        return RadioV3State(
            activeFreqHz = act10 * 10L,
            vfoAFreqHz = vfoA10 * 10L,
            vfoBFreqHz = vfoB10 * 10L,
            rssiRaw = rssiRaw,
            rssiDbm = dbm,
            bkNoise = noise,
            bkGlitch = glitch,
            bkAfAmp = afAmp,
            squelchLevel = sql,
            activeBand = if ((flags and 0x01) != 0) 1 else 0,
            rxOpen = (flags and 0x02) != 0,
            modAm = (flags and 0x04) != 0,
            dualWatch = (flags and 0x08) != 0,
            mrModeA = (flags and 0x10) != 0,
            mrModeB = (flags and 0x20) != 0,
            spkOn = (flags and 0x40) != 0,
            bkAfFlag = (flags and 0x80) != 0,
            chA = chA,
            chB = chB,
            stepIdx = step,
            powerSave = ps,
            brightness = bri,
            protoVer = pver
        )
    }

    fun parseDiagInfo(pkt: ByteArray): DiagInfo? {
        if (!isV3Packet(pkt) || pkt.size < 32 || (pkt[2].toInt() and 0xFF) != (CMD_DIAG_INFO or 0x80)) return null
        val bb = ByteBuffer.wrap(pkt, 4, 28).order(ByteOrder.LITTLE_ENDIAN)
        val proto = bb.get().toInt() and 0xFF
        val feat = bb.get().toInt() and 0xFF
        val bkId = bb.short.toInt() and 0xFFFF
        return DiagInfo(
            protoVer = proto,
            featureFlags = feat,
            bk4819Id = bkId,
            gpio0 = bb.int,
            portAIn = bb.int,
            portBIn = bb.int,
            portCIn = bb.int,
            portDIn = bb.int,
            caveAddr = bb.int
        )
    }
}
