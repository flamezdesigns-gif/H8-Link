package com.tidradio.h8link.ham

import android.graphics.Bitmap
import java.util.Locale
import kotlin.math.*

/**
 * Live CW (Morse Code) Goertzel Decoder (16 kHz mono PCM) with Adaptive Threshold & WPM Tracking.
 */
class CwMorseDecoder(
    private val sampleRate: Int = 16_000,
    pitchHz: Int = 700,
    private val onDecodedText: (String) -> Unit
) {
    private val blockSize = 160 // 10 ms analysis blocks
    private var targetHz = pitchHz.coerceIn(450, 1100)
    private var coeff = computeCoeff(targetHz)

    private val blockBuf = FloatArray(blockSize)
    private var blockPos = 0

    private var noiseFloor = 0.004f
    private var peakLevel = 0.05f
    private var toneOn = false
    private var runMs = 0
    private var dotMs = 66f // ~18 WPM initial estimate
    private val symbolBuf = StringBuilder()
    private var wordSpaceEmitted = true

    private fun computeCoeff(hz: Int): Float =
        (2.0 * cos(2.0 * PI * hz / sampleRate)).toFloat()

    fun setPitchHz(hz: Int) {
        targetHz = hz.coerceIn(450, 1100)
        coeff = computeCoeff(targetHz)
    }

    fun reset() {
        blockPos = 0
        noiseFloor = 0.004f
        peakLevel = 0.05f
        toneOn = false
        runMs = 0
        dotMs = 66f
        symbolBuf.clear()
        wordSpaceEmitted = true
    }

    fun estimatedWpm(): Int = (1200f / dotMs.coerceIn(30f, 240f)).roundToInt().coerceIn(5, 40)

    fun feedSamples(samples: ShortArray, count: Int = samples.size) {
        for (i in 0 until count) {
            blockBuf[blockPos++] = samples[i] / 32768f
            if (blockPos == blockSize) {
                processBlock10ms()
                blockPos = 0
            }
        }
    }

    private fun processBlock10ms() {
        var s0 = 0f; var s1 = 0f; var s2 = 0f
        val c = coeff
        for (i in 0 until blockSize) {
            s0 = blockBuf[i] + c * s1 - s2
            s2 = s1
            s1 = s0
        }
        val mag = sqrt(max(0f, s1 * s1 + s2 * s2 - c * s1 * s2)) / (blockSize * 0.5f)
        if (mag > peakLevel) peakLevel = peakLevel * 0.85f + mag * 0.15f else peakLevel = max(0.02f, peakLevel * 0.996f)
        if (mag < noiseFloor * 2f) noiseFloor = noiseFloor * 0.96f + mag * 0.04f else noiseFloor = noiseFloor * 0.999f + mag * 0.001f

        val threshold = max(noiseFloor * 3.0f, peakLevel * 0.36f).coerceAtLeast(0.015f)
        val isHigh = mag >= threshold

        if (isHigh == toneOn) {
            runMs += 10
            if (!toneOn && symbolBuf.isNotEmpty() && runMs >= (dotMs * 2.3f).toInt()) {
                val ch = MORSE_TABLE[symbolBuf.toString()] ?: "?"
                symbolBuf.clear()
                wordSpaceEmitted = false
                onDecodedText(ch)
            } else if (!toneOn && !wordSpaceEmitted && runMs >= (dotMs * 5.8f).toInt()) {
                wordSpaceEmitted = true
                onDecodedText(" ")
            }
        } else {
            if (toneOn && runMs >= 20) {
                val isDash = runMs >= (dotMs * 2.0f).toInt()
                symbolBuf.append(if (isDash) '-' else '.')
                // Adapt dot duration smoothly
                val estDot = if (isDash) runMs / 3f else runMs.toFloat()
                dotMs = (dotMs * 0.82f + estDot.coerceIn(32f, 220f) * 0.18f)
            }
            toneOn = isHigh
            runMs = 10
        }
    }

    companion object {
        private val MORSE_TABLE = mapOf(
            ".-" to "A", "-..." to "B", "-.-." to "C", "-.." to "D", "." to "E",
            "..-." to "F", "--." to "G", "...." to "H", ".." to "I", ".---" to "J",
            "-.-" to "K", ".-.." to "L", "--" to "M", "-." to "N", "---" to "O",
            ".--." to "P", "--.-" to "Q", ".-." to "R", "..." to "S", "-" to "T",
            "..-" to "U", "...-" to "V", ".--" to "W", "-..-" to "X", "-.--" to "Y",
            "--.." to "Z",
            "-----" to "0", ".----" to "1", "..---" to "2", "...--" to "3", "....-" to "4",
            "....." to "5", "-...." to "6", "--..." to "7", "---.." to "8", "----." to "9",
            "-..-." to "/", "..--.." to "?", ".-.-." to "+", "-...-" to "=", ".-.-.-" to "."
        )

        private val CHAR_TO_MORSE = MORSE_TABLE.entries.associate { (k, v) -> v[0] to k }

        /** Generates clean 16 kHz CW PCM audio for loopback verification. */
        fun synthesizeCwPcm(text: String, wpm: Int = 18, pitchHz: Int = 700, sampleRate: Int = 16_000): ShortArray {
            val dotSamples = (sampleRate * 1.2 / wpm).toInt()
            val out = ArrayList<Short>(sampleRate * 4)
            var phase = 0.0
            val dPhase = 2.0 * PI * pitchHz / sampleRate
            fun emit(samples: Int, on: Boolean) {
                for (i in 0 until samples) {
                    val v = if (on) (sin(phase) * 20000.0).toInt().toShort() else 0
                    phase += dPhase
                    if (phase >= 2.0 * PI) phase -= 2.0 * PI
                    out.add(v)
                }
            }
            emit(dotSamples * 3, false)
            for (ch in text.uppercase(Locale.US)) {
                if (ch == ' ') {
                    emit(dotSamples * 5, false)
                    continue
                }
                val code = CHAR_TO_MORSE[ch] ?: continue
                for (sym in code) {
                    emit(if (sym == '-') dotSamples * 3 else dotSamples, true)
                    emit(dotSamples, false)
                }
                emit(dotSamples * 2, false)
            }
            emit(dotSamples * 7, false)
            return out.toShortArray()
        }
    }
}

/**
 * Live SSTV (Slow-Scan Television) Image Decoder (16 kHz mono PCM -> Android Bitmap).
 *
 * Supports the top VHF/ISS FM modes:
 *   - Robot36 Color (VIS 8, 320x240, 150ms/line, Y/Cr/Cb)
 *   - PD120 (VIS 95, 320x248 scaled from 640x496 — exact ISS 145.800 MHz mode!)
 *   - Martin M1 (VIS 44, 320x256, G-B-R)
 *   - Scottie S1 (VIS 60, 320x256, G-B-R)
 */
enum class SstvMode(val label: String, val visCode: Int, val width: Int, val height: Int) {
    AUTO("Auto (VIS)", -1, 320, 240),
    ROBOT36("Robot36", 8, 320, 240),
    PD120("PD120 (ISS)", 95, 320, 248),
    MARTIN_M1("Martin M1", 44, 320, 256),
    SCOTTIE_S1("Scottie S1", 60, 320, 256)
}

class SstvImageDecoder(
    private val sampleRate: Int = 16_000,
    private val onProgress: (status: String, mode: SstvMode, line: Int, totalLines: Int, bitmap: Bitmap?) -> Unit
) {
    private enum class State { SEARCH_LEADER, VIS_BREAK, VIS_BITS, DECODE_LINES }

    private var state = State.SEARCH_LEADER
    private var activeMode = SstvMode.ROBOT36
    private var requestedMode = SstvMode.AUTO

    // Quadrature baseband FM discriminator centered at 1900 Hz (covers 1100..2500 Hz cleanly!)
    // Uses an 11-tap linear-phase cascaded boxcar FIR (zeros at 3200 Hz & 4000 Hz) to crush
    // the 2*f_LO (3100..4200 Hz) mixer image by >45 dB!
    private var loPhase = 0.0
    private val loStep = 2.0 * PI * 1900.0 / sampleRate
    private val firWeights = doubleArrayOf(1.0, 3.0, 6.0, 10.0, 13.0, 14.0, 13.0, 10.0, 6.0, 3.0, 1.0)
        .let { w -> val s = w.sum(); DoubleArray(w.size) { i -> w[i] / s } }
    private val iRing = DoubleArray(11)
    private val qRing = DoubleArray(11)
    private var iqRingPos = 0
    private var prevI = 1.0; private var prevQ = 0.0
    private var smoothFreq = 1900.0

    // VIS detector state
    private var leaderSamples = 0
    private var breakSamples = 0
    private var visBitSamplePos = 0
    private var visBitIdx = 0
    private var visFreqSum = 0.0
    private var visCodeAccum = 0

    // Scanline image buffer
    private var lineFreqs = FloatArray(12_000)
    private var linePos = 0
    private var curLine = 0
    private var totalLines = 240
    private var samplesPerLine = 2400 // Robot36: 150ms @ 16kHz = 2400 samples
    private var imgPixels = IntArray(320 * 256)
    private var prevCbRow = IntArray(320) { 128 }
    private var prevCrRow = IntArray(320) { 128 }
    private var curBitmap: Bitmap? = null

    fun setRequestedMode(mode: SstvMode) {
        requestedMode = mode
    }

    fun reset() {
        state = State.SEARCH_LEADER
        leaderSamples = 0
        breakSamples = 0
        visBitSamplePos = 0
        visBitIdx = 0
        visFreqSum = 0.0
        visCodeAccum = 0
        linePos = 0
        curLine = 0
        loPhase = 0.0
        iRing.fill(0.0); qRing.fill(0.0); iqRingPos = 0
        prevI = 1.0; prevQ = 0.0
        smoothFreq = 1900.0
        prevCbRow.fill(128)
        prevCrRow.fill(128)
    }

    /** Manually start decoding immediately without waiting for a VIS header (mid-broadcast catch-up!). */
    fun forceStartMode(mode: SstvMode) {
        val m = if (mode == SstvMode.AUTO) SstvMode.ROBOT36 else mode
        startImageDecode(m, "Manual sync -> ${m.label}")
    }

    private fun startImageDecode(mode: SstvMode, reason: String) {
        activeMode = mode
        totalLines = mode.height
        samplesPerLine = when (mode) {
            SstvMode.ROBOT36 -> (0.150 * sampleRate).roundToInt()       // 150.0 ms/line
            SstvMode.PD120 -> (0.50848 * sampleRate).roundToInt()       // 508.48 ms per 2 lines -> 248 pairs!
            SstvMode.MARTIN_M1 -> (0.446446 * sampleRate).roundToInt()  // 446.45 ms/line
            SstvMode.SCOTTIE_S1 -> (0.428223 * sampleRate).roundToInt() // 428.22 ms/line
            SstvMode.AUTO -> (0.150 * sampleRate).roundToInt()
        }
        if (lineFreqs.size < samplesPerLine + 64) lineFreqs = FloatArray(samplesPerLine + 64)
        imgPixels = IntArray(mode.width * mode.height) { 0xFF000000.toInt() }
        prevCbRow.fill(128)
        prevCrRow.fill(128)
        curBitmap = try {
            Bitmap.createBitmap(mode.width, mode.height, Bitmap.Config.ARGB_8888)
        } catch (_: Throwable) {
            null
        }
        linePos = 0
        curLine = 0
        state = State.DECODE_LINES
        onProgress("$reason (0/$totalLines)", activeMode, 0, totalLines, curBitmap)
    }

    fun feedSamples(samples: ShortArray, count: Int = samples.size) {
        val firLen = firWeights.size
        for (i in 0 until count) {
            val s = samples[i] / 32768.0
            iRing[iqRingPos] = s * cos(loPhase)
            qRing[iqRingPos] = -s * sin(loPhase)
            iqRingPos++
            if (iqRingPos == firLen) iqRingPos = 0
            loPhase += loStep
            if (loPhase >= 2.0 * PI) loPhase -= 2.0 * PI

            var lpI = 0.0
            var lpQ = 0.0
            var idx = iqRingPos
            for (k in 0 until firLen) {
                val w = firWeights[k]
                lpI += iRing[idx] * w
                lpQ += qRing[idx] * w
                idx++; if (idx == firLen) idx = 0
            }

            // Cross-product instantaneous frequency discriminator
            val cross = prevI * lpQ - prevQ * lpI
            val dot = prevI * lpI + prevQ * lpQ
            prevI = lpI; prevQ = lpQ
            val dAngle = atan2(cross, dot)
            val instHz = (1900.0 + dAngle * (sampleRate / (2.0 * PI))).coerceIn(900.0, 2600.0)
            smoothFreq = smoothFreq * 0.55 + instHz * 0.45

            when (state) {
                State.SEARCH_LEADER -> {
                    if (smoothFreq in 1820.0..1980.0) {
                        leaderSamples++
                    } else if (leaderSamples >= (0.16 * sampleRate).toInt() && smoothFreq in 1120.0..1280.0) {
                        state = State.VIS_BREAK
                        breakSamples = 1
                    } else if (leaderSamples > 0) {
                        leaderSamples = max(0, leaderSamples - 4)
                    }
                }
                State.VIS_BREAK -> {
                    if (smoothFreq in 1120.0..1280.0) {
                        breakSamples++
                    } else if (breakSamples >= (0.022 * sampleRate).toInt()) {
                        // Start reading 8 VIS bits (30ms each = 480 samples; first 7 bits = VIS code, bit 7 = parity)
                        state = State.VIS_BITS
                        visBitSamplePos = 0
                        visBitIdx = 0
                        visFreqSum = 0.0
                        visCodeAccum = 0
                    } else {
                        state = State.SEARCH_LEADER
                        leaderSamples = 0
                    }
                }
                State.VIS_BITS -> {
                    val bitSamples = (0.030 * sampleRate).toInt() // 480 samples/bit
                    if (visBitSamplePos in (bitSamples / 4)..(bitSamples * 3 / 4)) {
                        visFreqSum += smoothFreq
                    }
                    visBitSamplePos++
                    if (visBitSamplePos >= bitSamples) {
                        val avgHz = visFreqSum / (bitSamples / 2)
                        val bit = if (avgHz < 1200.0) 1 else 0 // 1100 Hz = '1', 1300 Hz = '0'
                        if (visBitIdx < 7 && bit == 1) {
                            visCodeAccum = visCodeAccum or (1 shl visBitIdx)
                        }
                        visBitIdx++
                        visBitSamplePos = 0
                        visFreqSum = 0.0
                        if (visBitIdx >= 9) { // 7 data + 1 parity + 1 stop bit
                            val detected = when (visCodeAccum) {
                                8 -> SstvMode.ROBOT36
                                95 -> SstvMode.PD120
                                44 -> SstvMode.MARTIN_M1
                                60 -> SstvMode.SCOTTIE_S1
                                else -> if (requestedMode != SstvMode.AUTO) requestedMode else SstvMode.ROBOT36
                            }
                            startImageDecode(detected, "VIS=$visCodeAccum -> ${detected.label}")
                        }
                    }
                }
                State.DECODE_LINES -> {
                    lineFreqs[linePos++] = smoothFreq.toFloat()
                    if (linePos >= samplesPerLine) {
                        decodeScanline(curLine)
                        linePos = 0
                        curLine++
                        if (curLine % 6 == 0 || curLine >= totalLines) {
                            curBitmap?.setPixels(imgPixels, 0, activeMode.width, 0, 0, activeMode.width, activeMode.height)
                            val done = curLine >= totalLines
                            onProgress(
                                if (done) "Decoded ${activeMode.label} (${activeMode.width}×${activeMode.height})!" else "${activeMode.label}: line $curLine / $totalLines",
                                activeMode,
                                curLine.coerceAtMost(totalLines),
                                totalLines,
                                curBitmap
                            )
                            if (done) {
                                state = State.SEARCH_LEADER
                                leaderSamples = 0
                            }
                        }
                    }
                }
            }
        }
    }

    private fun freqToByte(hz: Float): Int = (((hz - 1500f) / 800f) * 255f).roundToInt().coerceIn(0, 255)

    private fun argb(r: Int, g: Int, b: Int): Int =
        (0xFF shl 24) or ((r and 0xFF) shl 16) or ((g and 0xFF) shl 8) or (b and 0xFF)

    private fun ycrcbToRgb(y: Int, cr: Int, cb: Int): Int {
        val yf = y.toFloat()
        val crf = cr - 128f
        val cbf = cb - 128f
        val r = (yf + 1.402f * crf).roundToInt().coerceIn(0, 255)
        val g = (yf - 0.344136f * cbf - 0.714136f * crf).roundToInt().coerceIn(0, 255)
        val b = (yf + 1.772f * cbf).roundToInt().coerceIn(0, 255)
        return argb(r, g, b)
    }

    private fun sampleRange(startMs: Double, durMs: Double, px: Int, width: Int): Int {
        val s0 = ((startMs + (px.toDouble() / width) * durMs) * sampleRate / 1000.0).toInt()
            .coerceIn(0, samplesPerLine - 1)
        return freqToByte(lineFreqs[s0])
    }

    private fun decodeScanline(row: Int) {
        val w = activeMode.width
        if (row >= activeMode.height) return
        when (activeMode) {
            SstvMode.ROBOT36 -> {
                // Robot36 line = 9ms sync + 3ms porch + 88ms Y + 4.5ms sep + 1.5ms porch + 44ms Cr(even)/Cb(odd)
                val isEven = (row % 2) == 0
                for (x in 0 until w) {
                    val yVal = sampleRange(12.0, 88.0, x, w)
                    val cVal = sampleRange(106.0, 44.0, x, w)
                    if (isEven) prevCrRow[x] = cVal else prevCbRow[x] = cVal
                    imgPixels[row * w + x] = ycrcbToRgb(yVal, prevCrRow[x], prevCbRow[x])
                }
            }
            SstvMode.MARTIN_M1 -> {
                // Martin M1: 4.862ms sync + 0.572ms porch + 146.432ms G + sep + 146.432ms B + sep + 146.432ms R
                for (x in 0 until w) {
                    val g = sampleRange(5.434, 146.432, x, w)
                    val b = sampleRange(152.438, 146.432, x, w)
                    val r = sampleRange(299.442, 146.432, x, w)
                    imgPixels[row * w + x] = argb(r, g, b)
                }
            }
            SstvMode.SCOTTIE_S1 -> {
                // Scottie S1: G, B, sync, R
                for (x in 0 until w) {
                    val g = sampleRange(1.5, 138.24, x, w)
                    val b = sampleRange(141.24, 138.24, x, w)
                    val r = sampleRange(290.0, 138.24, x, w)
                    imgPixels[row * w + x] = argb(r, g, b)
                }
            }
            SstvMode.PD120 -> {
                // PD120 (ISS!): 20ms sync + 2.08ms porch + 121.6ms Y0 + 121.6ms Cr + 121.6ms Cb + 121.6ms Y1
                for (x in 0 until w) {
                    val y0 = sampleRange(22.08, 121.6, x, w)
                    val cr = sampleRange(143.68, 121.6, x, w)
                    val cb = sampleRange(265.28, 121.6, x, w)
                    imgPixels[row * w + x] = ycrcbToRgb(y0, cr, cb)
                }
            }
            SstvMode.AUTO -> {}
        }
    }

    companion object {
        /** Synthesizes a valid Robot36 SSTV VIS + 8-bar color test image (16 kHz PCM) for end-to-end loopback test. */
        fun synthesizeRobot36TestBarPcm(lines: Int = 60, sampleRate: Int = 16_000): ShortArray {
            val out = ArrayList<Short>(sampleRate * 12)
            var phase = 0.0
            fun emitTone(hz: Double, ms: Double) {
                val n = (ms * sampleRate / 1000.0).roundToInt()
                val step = 2.0 * PI * hz / sampleRate
                for (i in 0 until n) {
                    out.add((sin(phase) * 20000.0).toInt().toShort())
                    phase += step
                    if (phase >= 2.0 * PI) phase -= 2.0 * PI
                }
            }
            // VIS Leader + Break + Leader + Start + 7 bits of VIS=8 (0001000) + parity(1) + stop
            emitTone(1900.0, 300.0)
            emitTone(1200.0, 10.0)
            emitTone(1900.0, 300.0)
            emitTone(1200.0, 30.0)
            val vis = 8 // Robot36 = 0b0001000 (1 odd bit -> even parity bit = 1)
            for (b in 0 until 7) {
                val bit = (vis shr b) and 1
                emitTone(if (bit == 1) 1100.0 else 1300.0, 30.0)
            }
            emitTone(1100.0, 30.0) // parity
            emitTone(1200.0, 30.0) // stop

            // Color bars (Y, Cr, Cb)
            val barsY = doubleArrayOf(235.0, 210.0, 170.0, 145.0, 106.0, 81.0, 41.0, 16.0)
            val barsCr = doubleArrayOf(128.0, 146.0, 16.0, 34.0, 222.0, 240.0, 110.0, 128.0)
            val barsCb = doubleArrayOf(128.0, 16.0, 166.0, 54.0, 202.0, 90.0, 240.0, 128.0)
            fun valToHz(v: Double) = 1500.0 + (v / 255.0) * 800.0

            for (row in 0 until lines) {
                emitTone(1200.0, 9.0)
                emitTone(1500.0, 3.0)
                for (b in 0 until 8) emitTone(valToHz(barsY[b]), 11.0) // 88ms Y
                val even = (row % 2) == 0
                emitTone(if (even) 1500.0 else 2300.0, 4.5)
                emitTone(1900.0, 1.5)
                for (b in 0 until 8) emitTone(valToHz(if (even) barsCr[b] else barsCb[b]), 5.5) // 44ms Cr/Cb
            }
            return out.toShortArray()
        }
    }
}
