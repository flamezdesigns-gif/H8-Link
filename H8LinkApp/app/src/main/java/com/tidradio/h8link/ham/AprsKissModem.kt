package com.tidradio.h8link.ham

import kotlinx.coroutines.*
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.*

/**
 * Pure-Kotlin Open-Standard Bell 202 1200 bps AFSK + AX.25 / APRS Modem & KISS TCP TNC Server (:8001).
 *
 * Compatible with:
 *   - Live VHF APRS (144.390 MHz NA / 144.800 MHz EU) & ISS Digipeater (145.825 MHz)
 *   - APRSdroid, WoAD (Winlink), YAAC, & PinPoint APRS via standard KISS over TCP (127.0.0.1:8001)
 */
data class AprsPacket(
    val id: Long,
    val timestamp: String,
    val source: String,
    val dest: String,
    val path: String,
    val info: String,
    val rawAx25: ByteArray,
    val lat: Double? = null,
    val lon: Double? = null,
    val gridSquare: String = "",
    val packetKind: String = "INFO", // POS, MSG, WX, TELEM, INFO
    val direction: String = "RX"     // RX or TX
)

object Ax25Codec {
    /** Reflected CCITT CRC-16 (poly 0x8408, init 0xFFFF, final XOR 0xFFFF) per AX.25 v2.2 spec. */
    fun fcs(data: ByteArray, len: Int = data.size): Int {
        var crc = 0xFFFF
        for (i in 0 until len) {
            var b = data[i].toInt() and 0xFF
            repeat(8) {
                val mix = (crc xor b) and 0x01
                crc = crc ushr 1
                if (mix != 0) crc = crc xor 0x8408
                b = b ushr 1
            }
        }
        return (crc xor 0xFFFF) and 0xFFFF
    }

    fun verifyFcs(frameWithFcs: ByteArray): Boolean {
        if (frameWithFcs.size < 18) return false // 14B addr + ctrl + pid + 2B FCS min
        val payloadLen = frameWithFcs.size - 2
        val calc = fcs(frameWithFcs, payloadLen)
        val rx = (frameWithFcs[payloadLen].toInt() and 0xFF) or
            ((frameWithFcs[payloadLen + 1].toInt() and 0xFF) shl 8)
        return calc == rx
    }

    private fun encodeCallsign(call: String, isLast: Boolean, hasBeenRepeated: Boolean = false): ByteArray {
        val parts = call.trim().uppercase(Locale.US).split("-")
        val base = parts[0].take(6).padEnd(6, ' ')
        val ssid = parts.getOrNull(1)?.toIntOrNull()?.coerceIn(0, 15) ?: 0
        val out = ByteArray(7)
        for (i in 0 until 6) out[i] = ((base[i].code and 0x7F) shl 1).toByte()
        var s = 0x60 or ((ssid and 0x0F) shl 1)
        if (isLast) s = s or 0x01
        if (hasBeenRepeated) s = s or 0x80
        out[6] = s.toByte()
        return out
    }

    private fun decodeCallsign(buf: ByteArray, off: Int): Pair<String, Boolean> {
        val sb = StringBuilder(6)
        for (i in 0 until 6) {
            val ch = ((buf[off + i].toInt() and 0xFF) ushr 1).toChar()
            if (ch != ' ' && ch.code in 33..126) sb.append(ch)
        }
        val ssidByte = buf[off + 6].toInt() and 0xFF
        val ssid = (ssidByte ushr 1) and 0x0F
        val isLast = (ssidByte and 0x01) != 0
        val call = if (ssid > 0) "${sb}-$ssid" else sb.toString()
        return call to isLast
    }

    /** Builds a complete AX.25 UI frame (WITHOUT FCS — KISS sends without FCS; AFSK modulator appends FCS). */
    fun buildUiFrame(src: String, dest: String = "APZ0H8", path: List<String> = listOf("WIDE1-1", "WIDE2-1"), info: String): ByteArray {
        val out = ByteArrayOutputStream()
        val cleanPath = path.map { it.trim() }.filter { it.isNotEmpty() }
        out.write(encodeCallsign(dest, isLast = false))
        out.write(encodeCallsign(src.ifBlank { "N0CALL" }, isLast = cleanPath.isEmpty()))
        cleanPath.forEachIndexed { idx, p ->
            out.write(encodeCallsign(p, isLast = idx == cleanPath.lastIndex))
        }
        out.write(0x03) // UI frame control
        out.write(0xF0) // No Layer 3 PID
        out.write(info.toByteArray(Charsets.US_ASCII))
        return out.toByteArray()
    }

    fun parseUiFrame(ax25NoFcs: ByteArray, id: Long, timestamp: String, direction: String = "RX"): AprsPacket? {
        if (ax25NoFcs.size < 16) return null
        val (dest, destLast) = decodeCallsign(ax25NoFcs, 0)
        if (destLast) return null
        val (src, srcLast) = decodeCallsign(ax25NoFcs, 7)
        var off = 14
        val pathList = mutableListOf<String>()
        var done = srcLast
        while (!done && off + 7 <= ax25NoFcs.size && pathList.size < 8) {
            val (digi, last) = decodeCallsign(ax25NoFcs, off)
            pathList.add(digi)
            done = last
            off += 7
        }
        if (off + 2 > ax25NoFcs.size) return null
        off += 2 // skip Control (0x03) & PID (0xF0)
        val info = ax25NoFcs.copyOfRange(off, ax25NoFcs.size)
            .map { b -> val c = b.toInt() and 0xFF; if (c in 32..126) c.toChar() else ' ' }
            .joinToString("").trim()

        val (lat, lon) = parseAprsLatLon(info)
        val grid = if (lat != null && lon != null) MaidenheadGrid.toGridSquare(lat, lon) else ""
        val kind = when {
            info.startsWith(":") -> "MSG"
            info.contains("g0") && info.contains("t0") || info.startsWith("_") -> "WX"
            lat != null && lon != null -> "POS"
            info.startsWith("T#") -> "TELEM"
            else -> "INFO"
        }
        return AprsPacket(
            id = id,
            timestamp = timestamp,
            source = src.ifBlank { "UNKNOWN" },
            dest = dest,
            path = pathList.joinToString(","),
            info = info,
            rawAx25 = ax25NoFcs,
            lat = lat,
            lon = lon,
            gridSquare = grid,
            packetKind = kind,
            direction = direction
        )
    }

    /** Parses standard uncompressed APRS position format `DDMM.MMN/DDDMM.MMW`. */
    fun parseAprsLatLon(info: String): Pair<Double?, Double?> {
        val rx = Regex("""(\d{2})(\d{2}\.\d{2})([NS]).(\d{3})(\d{2}\.\d{2})([EW])""")
        val m = rx.find(info) ?: return null to null
        val latDeg = m.groupValues[1].toDoubleOrNull() ?: return null to null
        val latMin = m.groupValues[2].toDoubleOrNull() ?: return null to null
        val latHem = if (m.groupValues[3] == "S") -1.0 else 1.0
        val lonDeg = m.groupValues[4].toDoubleOrNull() ?: return null to null
        val lonMin = m.groupValues[5].toDoubleOrNull() ?: return null to null
        val lonHem = if (m.groupValues[6] == "W") -1.0 else 1.0
        val lat = latHem * (latDeg + latMin / 60.0)
        val lon = lonHem * (lonDeg + lonMin / 60.0)
        return if (lat in -90.0..90.0 && lon in -180.0..180.0) lat to lon else null to null
    }

    fun formatAprsPosition(lat: Double, lon: Double, comment: String = "H8-Link TD-H8 Gen4"): String {
        val latAbs = abs(lat)
        val latD = latAbs.toInt()
        val latM = (latAbs - latD) * 60.0
        val latH = if (lat >= 0) 'N' else 'S'
        val lonAbs = abs(lon)
        val lonD = lonAbs.toInt()
        val lonM = (lonAbs - lonD) * 60.0
        val lonH = if (lon >= 0) 'E' else 'W'
        return String.format(Locale.US, "!%02d%05.2f%c/%03d%05.2f%c>%s", latD, latM, latH, lonD, lonM, lonH, comment.take(43))
    }
}

/**
 * Pure-Kotlin Bell 202 1200 bps AFSK Modulator & Streaming Demodulator (16,000 Hz PCM).
 * Uses dual quadrature correlators (1200 Hz Mark vs 2200 Hz Space) + PLL clock recovery + HDLC/FCS-16.
 */
class Bell202Modem(
    private val sampleRate: Int = 16_000,
    private val onValidAx25Frame: (ByteArray) -> Unit
) {
    private val spb = sampleRate.toDouble() / 1200.0 // 13.3333 samples/bit
    private val corrLen = 13

    // Ring buffer for 13-sample matched quadrature filters at 1200 Hz (Mark) and 2200 Hz (Space)
    private val ring = FloatArray(corrLen)
    private var ringIdx = 0
    private val cosMark = FloatArray(corrLen) { i -> cos(2.0 * PI * 1200.0 * i / sampleRate).toFloat() }
    private val sinMark = FloatArray(corrLen) { i -> sin(2.0 * PI * 1200.0 * i / sampleRate).toFloat() }
    private val cosSpace = FloatArray(corrLen) { i -> cos(2.0 * PI * 2200.0 * i / sampleRate).toFloat() }
    private val sinSpace = FloatArray(corrLen) { i -> sin(2.0 * PI * 2200.0 * i / sampleRate).toFloat() }

    // PLL & HDLC receiver state
    private var prevDemodBit = 1
    private var pllPhase = 0.0
    private var lastNrziTone = 1
    private var shiftReg = 0
    private var inFrame = false
    private var onesCount = 0
    private var bitAcc = 0
    private var bitCount = 0
    private val frameBuf = ByteArrayOutputStream(360)

    fun reset() {
        ring.fill(0f)
        ringIdx = 0
        prevDemodBit = 1
        pllPhase = 0.0
        lastNrziTone = 1
        shiftReg = 0
        inFrame = false
        onesCount = 0
        bitAcc = 0
        bitCount = 0
        frameBuf.reset()
    }

    /** Feed live 16 kHz mono PCM samples. Valid CRC-checked AX.25 frames (without FCS) invoke callback. */
    fun feedSamples(samples: ShortArray, count: Int = samples.size) {
        val phaseStep = 1.0 / spb
        for (i in 0 until count) {
            ring[ringIdx] = samples[i] / 32768f
            ringIdx = (ringIdx + 1) % corrLen

            var mi = 0f; var mq = 0f; var si = 0f; var sq = 0f
            var idx = ringIdx
            for (k in 0 until corrLen) {
                val v = ring[idx]
                mi += v * cosMark[k]; mq += v * sinMark[k]
                si += v * cosSpace[k]; sq += v * sinSpace[k]
                idx++; if (idx == corrLen) idx = 0
            }
            val markEnergy = mi * mi + mq * mq
            val spaceEnergy = si * si + sq * sq
            val curBit = if (markEnergy >= spaceEnergy) 1 else 0

            // Digital PLL edge tracking: nudge phase toward 0.5 on tone transitions
            if (curBit != prevDemodBit) {
                pllPhase += if (pllPhase < 0.5) 0.14 else -0.14
                prevDemodBit = curBit
            }
            pllPhase += phaseStep
            if (pllPhase >= 1.0) {
                pllPhase -= 1.0
                val nrziBit = if (curBit == lastNrziTone) 1 else 0
                lastNrziTone = curBit
                onDecodedBit(nrziBit)
            }
        }
    }

    private fun onDecodedBit(bit: Int) {
        shiftReg = ((shiftReg ushr 1) or (bit shl 7)) and 0xFF
        if (shiftReg == 0x7E) {
            // HDLC Flag!
            if (inFrame && frameBuf.size() >= 18) {
                val raw = frameBuf.toByteArray()
                if (Ax25Codec.verifyFcs(raw)) {
                    onValidAx25Frame(raw.copyOf(raw.size - 2))
                }
            }
            frameBuf.reset()
            inFrame = true
            onesCount = 0
            bitAcc = 0
            bitCount = 0
            return
        }
        if (!inFrame) return

        if (bit == 1) {
            onesCount++
            if (onesCount >= 7) {
                // Abort sequence
                inFrame = false
                frameBuf.reset()
                return
            }
        } else {
            if (onesCount == 5) {
                // Stuffed zero — discard!
                onesCount = 0
                return
            }
            onesCount = 0
        }

        bitAcc = (bitAcc ushr 1) or (bit shl 7)
        bitCount++
        if (bitCount == 8) {
            if (frameBuf.size() < 350) {
                frameBuf.write(bitAcc and 0xFF)
            } else {
                inFrame = false
                frameBuf.reset()
            }
            bitCount = 0
            bitAcc = 0
        }
    }

    companion object {
        /** Synthesize phase-continuous 1200 bps Bell 202 AFSK audio (16 kHz PCM) from an AX.25 frame (no FCS). */
        fun modulateAx25ToPcm(ax25NoFcs: ByteArray, sampleRate: Int = 16_000, preambleFlags: Int = 25, tailFlags: Int = 4): ShortArray {
            val fcs = Ax25Codec.fcs(ax25NoFcs)
            val full = ByteArray(ax25NoFcs.size + 2)
            System.arraycopy(ax25NoFcs, 0, full, 0, ax25NoFcs.size)
            full[ax25NoFcs.size] = (fcs and 0xFF).toByte()
            full[ax25NoFcs.size + 1] = ((fcs shr 8) and 0xFF).toByte()

            val bits = ArrayList<Int>(full.size * 10 + (preambleFlags + tailFlags) * 8)
            fun emitFlag() {
                // 0x7E LSB-first: 0,1,1,1,1,1,1,0
                val f = 0x7E
                for (b in 0 until 8) bits.add((f ushr b) and 1)
            }
            repeat(preambleFlags) { emitFlag() }
            var ones = 0
            for (byteVal in full) {
                val v = byteVal.toInt() and 0xFF
                for (b in 0 until 8) {
                    val bit = (v ushr b) and 1
                    bits.add(bit)
                    if (bit == 1) {
                        ones++
                        if (ones == 5) {
                            bits.add(0) // HDLC bit-stuffing
                            ones = 0
                        }
                    } else {
                        ones = 0
                    }
                }
            }
            repeat(tailFlags) { emitFlag() }

            val spb = sampleRate.toDouble() / 1200.0
            val totalSamples = ceil(bits.size * spb).toInt() + 64
            val pcm = ShortArray(totalSamples)
            var phase = 0.0
            var markTone = true
            var bitCursor = 0
            var nextBitSample = spb

            for (i in 0 until totalSamples) {
                if (i >= nextBitSample && bitCursor < bits.size) {
                    val bit = bits[bitCursor++]
                    if (bit == 0) markTone = !markTone // NRZI toggle on '0'
                    nextBitSample += spb
                }
                val freq = if (markTone) 1200.0 else 2200.0
                phase += 2.0 * PI * freq / sampleRate
                if (phase >= 2.0 * PI) phase -= 2.0 * PI
                pcm[i] = (sin(phase) * 22000.0).toInt().toShort()
            }
            return pcm
        }
    }
}

/**
 * Standard TAPR KISS TNC over TCP Server (default port 8001).
 * Works directly with APRSdroid ("TCP/IP KISS"), WoAD (Winlink), YAAC, and Direwolf-compatible clients!
 */
class KissTncServer(
    private val scope: CoroutineScope,
    private val port: Int = 8001,
    private val onClientCountChanged: (Int) -> Unit,
    private val onTxKissFrame: (ByteArray) -> Unit
) {
    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null
    private val clients = CopyOnWriteArrayList<Socket>()

    val isRunning: Boolean get() = acceptJob?.isActive == true

    fun start() {
        if (isRunning) return
        acceptJob = scope.launch(Dispatchers.IO) {
            try {
                val ss = ServerSocket(port)
                serverSocket = ss
                while (isActive) {
                    val sock = try { ss.accept() } catch (_: Exception) { break }
                    clients.add(sock)
                    onClientCountChanged(clients.size)
                    launch(Dispatchers.IO) { handleClient(sock) }
                }
            } catch (_: Exception) {
            } finally {
                stop()
            }
        }
    }

    fun stop() {
        acceptJob?.cancel()
        acceptJob = null
        try { serverSocket?.close() } catch (_: Exception) {}
        serverSocket = null
        clients.forEach { try { it.close() } catch (_: Exception) {} }
        clients.clear()
        onClientCountChanged(0)
    }

    fun broadcastAx25ToClients(ax25NoFcs: ByteArray) {
        if (clients.isEmpty()) return
        val kiss = encodeKiss(ax25NoFcs)
        scope.launch(Dispatchers.IO) {
            val dead = mutableListOf<Socket>()
            for (s in clients) {
                try {
                    s.getOutputStream().write(kiss)
                    s.getOutputStream().flush()
                } catch (_: Exception) {
                    dead.add(s)
                }
            }
            if (dead.isNotEmpty()) {
                dead.forEach { try { it.close() } catch (_: Exception) {} }
                clients.removeAll(dead.toSet())
                onClientCountChanged(clients.size)
            }
        }
    }

    private fun handleClient(sock: Socket) {
        try {
            val inp: InputStream = sock.getInputStream()
            val buf = ByteArrayOutputStream()
            var inFrame = false
            var escaped = false
            while (!sock.isClosed) {
                val b = inp.read()
                if (b < 0) break
                when {
                    b == 0xC0 -> { // FEND
                        if (inFrame && buf.size() >= 2) {
                            val raw = buf.toByteArray()
                            val cmd = raw[0].toInt() and 0x0F
                            if (cmd == 0x00) {
                                onTxKissFrame(raw.copyOfRange(1, raw.size))
                            }
                        }
                        buf.reset()
                        inFrame = true
                        escaped = false
                    }
                    !inFrame -> {}
                    escaped -> {
                        when (b) {
                            0xDC -> buf.write(0xC0)
                            0xDD -> buf.write(0xDB)
                            else -> buf.write(b)
                        }
                        escaped = false
                    }
                    b == 0xDB -> escaped = true
                    else -> if (buf.size() < 512) buf.write(b)
                }
            }
        } catch (_: Exception) {
        } finally {
            try { sock.close() } catch (_: Exception) {}
            clients.remove(sock)
            onClientCountChanged(clients.size)
        }
    }

    companion object {
        fun encodeKiss(ax25NoFcs: ByteArray): ByteArray {
            val out = ByteArrayOutputStream(ax25NoFcs.size + 8)
            out.write(0xC0) // FEND
            out.write(0x00) // Port 0, Data Frame
            for (b in ax25NoFcs) {
                when (val v = b.toInt() and 0xFF) {
                    0xC0 -> { out.write(0xDB); out.write(0xDC) }
                    0xDB -> { out.write(0xDB); out.write(0xDD) }
                    else -> out.write(v)
                }
            }
            out.write(0xC0) // FEND
            return out.toByteArray()
        }

        fun getLocalIpAddresses(): List<String> {
            val list = mutableListOf<String>()
            try {
                val ifaces = NetworkInterface.getNetworkInterfaces()
                while (ifaces.hasMoreElements()) {
                    val iface = ifaces.nextElement()
                    if (!iface.isUp || iface.isLoopback) continue
                    val addrs = iface.inetAddresses
                    while (addrs.hasMoreElements()) {
                        val a = addrs.nextElement()
                        if (a is Inet4Address && !a.isLoopbackAddress) {
                            a.hostAddress?.let { list.add(it) }
                        }
                    }
                }
            } catch (_: Exception) {
            }
            return list
        }
    }
}
