package com.tidradio.h8link.ham

import com.tidradio.h8link.update.GitHubReleaseUpdater
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.*
import org.junit.Test
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.PrintWriter
import java.net.Socket

class HamSuiteDspTest {

    @Test
    fun bell202AfskAx25Loopback_decodesExactAprsPositionAndGrid() {
        val info = Ax25Codec.formatAprsPosition(37.7749, -122.4194, "H8-Link DSP Test")
        val ax25 = Ax25Codec.buildUiFrame(
            src = "W6H8-7",
            dest = "APZ0H8",
            path = listOf("WIDE1-1", "WIDE2-1"),
            info = info
        )
        val pcm = Bell202Modem.modulateAx25ToPcm(ax25, sampleRate = 16_000, preambleFlags = 30, tailFlags = 5)
        val decodedFrames = mutableListOf<ByteArray>()
        val demod = Bell202Modem(sampleRate = 16_000) { frame ->
            decodedFrames.add(frame)
        }
        demod.feedSamples(pcm, pcm.size)

        assertTrue("Expected at least 1 CRC-valid AX.25 frame from Bell 202 loopback", decodedFrames.isNotEmpty())
        assertArrayEquals("Decoded AX.25 payload must match transmitted bytes bit-for-bit", ax25, decodedFrames.first())

        val pkt = Ax25Codec.parseUiFrame(decodedFrames.first(), 1L, "12:00:00", "RX")
        assertNotNull(pkt)
        assertEquals("W6H8-7", pkt!!.source)
        assertEquals("APZ0H8", pkt.dest)
        assertEquals("WIDE1-1,WIDE2-1", pkt.path)
        assertEquals("POS", pkt.packetKind)
        assertNotNull(pkt.lat)
        assertNotNull(pkt.lon)
        assertEquals(37.7749, pkt.lat!!, 0.01)
        assertEquals(-122.4194, pkt.lon!!, 0.01)
        assertEquals("CM87ss", pkt.gridSquare)
    }

    @Test
    fun kissEscaping_handlesFendAndFesc() {
        val raw = byteArrayOf(0x01, 0xC0.toByte(), 0xDB.toByte(), 0x42)
        val kiss = KissTncServer.encodeKiss(raw)
        assertEquals(0xC0.toByte(), kiss.first())
        assertEquals(0x00.toByte(), kiss[1])
        assertEquals(0xC0.toByte(), kiss.last())
        // 0xC0 -> 0xDB 0xDC, 0xDB -> 0xDB 0xDD
        val expected = byteArrayOf(
            0xC0.toByte(), 0x00,
            0x01,
            0xDB.toByte(), 0xDC.toByte(),
            0xDB.toByte(), 0xDD.toByte(),
            0x42,
            0xC0.toByte()
        )
        assertArrayEquals(expected, kiss)
    }

    @Test
    fun cwMorseGoertzelLoopback_decodesCleanText() {
        val sb = StringBuilder()
        val dec = CwMorseDecoder(sampleRate = 16_000, pitchHz = 700) { token ->
            sb.append(token)
        }
        val pcm = CwMorseDecoder.synthesizeCwPcm("CQ DE H8LINK K", wpm = 18, pitchHz = 700, sampleRate = 16_000)
        dec.feedSamples(pcm, pcm.size)
        val decoded = sb.toString().trim().replace(Regex("\\s+"), " ")
        assertEquals("CQ DE H8LINK K", decoded)
        assertTrue("Estimated WPM should be near 18 WPM, got ${dec.estimatedWpm()}", dec.estimatedWpm() in 14..22)
    }

    @Test
    fun sstvRobot36VisLoopback_locksVis8AndDecodesLines() {
        var detectedMode: SstvMode? = null
        var maxLine = 0
        var lastStatus = ""
        val dec = SstvImageDecoder(sampleRate = 16_000) { status, mode, line, _, _ ->
            lastStatus = status
            detectedMode = mode
            if (line > maxLine) maxLine = line
        }
        val pcm = SstvImageDecoder.synthesizeRobot36TestBarPcm(lines = 30, sampleRate = 16_000)
        dec.feedSamples(pcm, pcm.size)
        assertEquals("Expected VIS=8 -> Robot36 (status=$lastStatus)", SstvMode.ROBOT36, detectedMode)
        assertTrue("Expected >= 24 decoded scanlines, got $maxLine (status=$lastStatus)", maxLine >= 24)
    }

    @Test
    fun adifLogbookAndMaidenheadGrid_matchStandardFormat() {
        assertEquals("CM87ss", MaidenheadGrid.toGridSquare(37.7749, -122.4194))
        val entry = QsoLogEntry(
            id = 1L,
            callsign = "ISS",
            freqMhz = "145.82500",
            mode = "PKT",
            rstSent = "59",
            rstRcvd = "59",
            gridSquare = "FN31pr",
            myGridSquare = "CM87ss",
            qsoDateUtc = "20261210",
            timeOnUtc = "183000",
            comment = "ISS Digipeater"
        )
        val adif = AdifLogbook.exportAdif(listOf(entry), stationCallsign = "W6H8")
        assertTrue(adif.contains("<ADIF_VER:5>3.1.4"))
        assertTrue(adif.contains("<EOH>"))
        assertTrue(adif.contains("<CALL:3>ISS"))
        assertTrue(adif.contains("<FREQ:9>145.82500"))
        assertTrue(adif.contains("<MODE:3>PKT"))
        assertTrue(adif.contains("<MY_GRIDSQUARE:6>CM87ss"))
        assertTrue(adif.contains("<EOR>"))
    }

    @Test
    fun rigctldServer_handlesFreqModeRssiAndRxOnlyPttLock() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        var freqHz = 144_390_000L
        var isAm = false
        var ptt = false
        val server = RigctldServer(
            scope = scope,
            port = 14532,
            getFreqHz = { freqHz },
            setFreqHz = { freqHz = it },
            getIsAmMode = { isAm },
            setIsAmMode = { isAm = it },
            getRssiDbm = { -82 },
            getPtt = { ptt },
            setPtt = { ptt = it },
            isCatPttAllowed = { false },
            onStatusChanged = { _, _ -> }
        )
        try {
            server.start()
            Thread.sleep(150)
            Socket("127.0.0.1", 14532).use { sock ->
                sock.soTimeout = 2000
                val out = PrintWriter(sock.getOutputStream(), true)
                val inp = BufferedReader(InputStreamReader(sock.getInputStream()))

                out.println("f")
                assertEquals("144390000", inp.readLine())

                out.println("F 145825000")
                assertEquals("RPRT 0", inp.readLine())
                assertEquals(145_825_000L, freqHz)

                out.println("M AM 12500")
                assertEquals("RPRT 0", inp.readLine())
                assertTrue(isAm)

                out.println("m")
                assertEquals("AM", inp.readLine())
                assertEquals("12500", inp.readLine())

                out.println("T 1")
                assertEquals("RPRT -11", inp.readLine())
                assertFalse("RX-only lock must prevent CAT PTT", ptt)

                out.println("l STRENGTH")
                assertEquals("-9", inp.readLine()) // -82 + 73 = -9 dB over S9
            }
        } finally {
            server.stop()
            scope.cancel()
        }
    }

    @Test
    fun githubUpdater_semverAndSha256SumsParsing() {
        assertTrue(GitHubReleaseUpdater.isNewerVersion("v3.5.0", "3.4.0"))
        assertTrue(GitHubReleaseUpdater.isNewerVersion("v3.4.1", "3.4.0"))
        assertFalse(GitHubReleaseUpdater.isNewerVersion("v3.4.0", "3.4.0"))
        assertFalse(GitHubReleaseUpdater.isNewerVersion("v3.3.9", "3.4.0"))

        val sums = """
            c29dcc54a03bb10f2af55eb663b461cecd50664c14f64085f0999ba56ac5eb35  TID-H8-4rd-Gen-1.0.12-v3.4-master.fw
            aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa *H8Link-v3.4.0.apk
        """.trimIndent()
        val parsed = GitHubReleaseUpdater.parseSha256Sums(sums)
        assertEquals(
            "C29DCC54A03BB10F2AF55EB663B461CECD50664C14F64085F0999BA56AC5EB35",
            parsed["TID-H8-4rd-Gen-1.0.12-v3.4-master.fw"]
        )
        assertEquals(
            "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA",
            parsed["H8Link-v3.4.0.apk"]
        )
    }
}
