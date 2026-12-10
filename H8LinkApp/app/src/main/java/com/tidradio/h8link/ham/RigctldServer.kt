package com.tidradio.h8link.ham

import kotlinx.coroutines.*
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.PrintWriter
import java.net.ServerSocket
import java.net.Socket
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Standard Hamlib `rigctld` Network CAT Control Server (TCP port 4532).
 *
 * Allows desktop ham suites — Gpredict (live ISS satellite Doppler tracking!),
 * FLdigi, WSJT-X, GridTracker, and Ham Radio Deluxe — to control the TD-H8 Gen 4
 * wirelessly over Wi-Fi or Tailscale through H8 Link!
 */
class RigctldServer(
    private val scope: CoroutineScope,
    private val port: Int = 4532,
    private val getFreqHz: () -> Long,
    private val setFreqHz: (Long) -> Unit,
    private val getIsAmMode: () -> Boolean,
    private val setIsAmMode: (Boolean) -> Unit,
    private val getRssiDbm: () -> Int,
    private val getPtt: () -> Boolean,
    private val setPtt: (Boolean) -> Unit,
    private val isCatPttAllowed: () -> Boolean,
    private val onStatusChanged: (clientCount: Int, lastCmd: String) -> Unit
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
                onStatusChanged(0, "Listening on TCP :$port")
                while (isActive) {
                    val sock = try { ss.accept() } catch (_: Exception) { break }
                    clients.add(sock)
                    onStatusChanged(clients.size, "Client connected (${sock.inetAddress.hostAddress})")
                    launch(Dispatchers.IO) { handleClient(sock) }
                }
            } catch (e: Exception) {
                onStatusChanged(0, "rigctld error: ${e.message}")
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
        onStatusChanged(0, "Stopped")
    }

    private fun handleClient(sock: Socket) {
        try {
            val reader = BufferedReader(InputStreamReader(sock.getInputStream()))
            val writer = PrintWriter(sock.getOutputStream(), true)
            while (!sock.isClosed) {
                val line = reader.readLine() ?: break
                val trimmed = line.trim()
                if (trimmed.isEmpty()) continue
                val parts = trimmed.split(Regex("\\s+"))
                val cmd = parts[0]
                val reply = when (cmd) {
                    "f", "\\get_freq" -> "${getFreqHz()}\n"
                    "F", "\\set_freq" -> {
                        val hz = parts.getOrNull(1)?.toDoubleOrNull()?.toLong()
                        if (hz != null && hz in 18_000_000L..999_999_990L) {
                            setFreqHz(hz)
                            onStatusChanged(clients.size, String.format(Locale.US, "CAT SET %.5f MHz", hz / 1e6))
                            "RPRT 0\n"
                        } else {
                            "RPRT -1\n"
                        }
                    }
                    "m", "\\get_mode" -> {
                        val mode = if (getIsAmMode()) "AM" else "FM"
                        val bw = if (getIsAmMode()) 12500 else 25000
                        "$mode\n$bw\n"
                    }
                    "M", "\\set_mode" -> {
                        val m = parts.getOrNull(1)?.uppercase(Locale.US) ?: ""
                        when (m) {
                            "AM" -> { setIsAmMode(true); onStatusChanged(clients.size, "CAT MODE AM"); "RPRT 0\n" }
                            "FM", "NFM", "WFM", "PKTFM" -> { setIsAmMode(false); onStatusChanged(clients.size, "CAT MODE $m"); "RPRT 0\n" }
                            else -> "RPRT -1\n"
                        }
                    }
                    "t", "\\get_ptt" -> "${if (getPtt()) 1 else 0}\n"
                    "T", "\\set_ptt" -> {
                        val v = parts.getOrNull(1)?.toIntOrNull() ?: 0
                        if (v == 0) {
                            setPtt(false)
                            onStatusChanged(clients.size, "CAT PTT OFF")
                            "RPRT 0\n"
                        } else if (isCatPttAllowed() && getFreqHz() in 136_000_000L..520_000_000L) {
                            setPtt(true)
                            onStatusChanged(clients.size, "CAT PTT ON")
                            "RPRT 0\n"
                        } else {
                            onStatusChanged(clients.size, "CAT PTT blocked (RX-only lock)")
                            "RPRT -11\n"
                        }
                    }
                    "l", "\\get_level" -> {
                        val lvl = parts.getOrNull(1)?.uppercase(Locale.US) ?: "STRENGTH"
                        if (lvl == "STRENGTH") {
                            // Hamlib convention: dB relative to S9 (-73 dBm)
                            val relS9 = (getRssiDbm() + 73).coerceIn(-60, 60)
                            "$relS9\n"
                        } else {
                            "0.0\n"
                        }
                    }
                    "v", "\\get_vfo" -> "VFOA\n"
                    "s", "\\get_split_vfo" -> "0\nVFOA\n"
                    "\\chk_vfo" -> "0\n"
                    "\\dump_state" -> buildString {
                        append("0\n2\n2\n")
                        append("18000000.000000 999999990.000000 0x24 -1 -1 0x1 0x0\n0 0 0 0 0 0 0\n")
                        append("136000000.000000 520000000.000000 0x20 2000 10000 0x1 0x0\n0 0 0 0 0 0 0\n")
                        append("0x24 12500\n0 0\n0x24 25000\n0 0\n0\n0\n0\n0\n")
                        append("0x0\n0x0\n0x0\n0x0\n0x0\n0x0\n")
                    }
                    "\\get_info" -> "TIDRADIO TD-H8 Gen 4 (H8-Link v3.4 rigctld)\n"
                    "q", "Q" -> break
                    else -> "RPRT 0\n"
                }
                writer.print(reply)
                writer.flush()
            }
        } catch (_: Exception) {
        } finally {
            try { sock.close() } catch (_: Exception) {}
            clients.remove(sock)
            onStatusChanged(clients.size, "Client disconnected")
        }
    }
}
