package com.tidradio.h8link.audio

import com.tidradio.h8link.model.RadioFilterPreset
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Real-time 16 kHz two-way radio audio cleanup DSP chain:
 *  1. 4th-order Butterworth voice bandpass filter (cascaded 2nd-order HPF + LPF)
 *     - Strips CTCSS/DCS sub-audible tones (<300 Hz) & high-frequency FM discriminator hiss (>2.4-3.2 kHz)
 *  2. 256-point STFT Overlap-Add (50% hop = 8 ms latency, sqrt-Hann exact COLA)
 *     - Smoothed periodogram + Spectral Flatness (Wiener entropy) speech-vs-hiss discriminator
 *     - Unbiased adaptive noise floor tracker + frequency-weighted Ephraim-Malah / Wiener hiss suppressor
 *     - Removes FM/AM hiss both between words AND underneath speech without musical-noise warble
 *  3. Speech-aware soft expander / hiss gate (attenuates even loud unsquelched FM hiss!)
 *  4. Speech-gated gentle voice AGC + soft tanh peak limiter (never boosts pure static!)
 *
 * Pre-allocates all scratch buffers so hot-loop processing produces zero GC allocations.
 */
class RadioAudioDsp(private val sampleRate: Int = 16_000) {

    private val n = 256
    private val hop = 128
    private val halfN = n / 2 // 128 -> 129 unique real-FFT bins (0..128)

    private var activePreset: RadioFilterPreset = RadioFilterPreset.CLEAR

    // 4th-order Butterworth cascaded biquads (2x HPF, 2x LPF)
    private val hp1 = Biquad()
    private val hp2 = Biquad()
    private val lp1 = Biquad()
    private val lp2 = Biquad()

    // STFT overlap-add buffers
    private val sqrtHann = DoubleArray(n) { i ->
        sqrt(0.5 * (1.0 - cos(2.0 * PI * i / n)))
    }
    private val inFifo = DoubleArray(n)
    private val outOverlap = DoubleArray(hop)
    private val outFifo = DoubleArray(n * 4)
    private var inFifoCount = 0
    private var outFifoRead = 0
    private var outFifoWrite = 0
    private var outFifoCount = 0

    // Radix-2 FFT buffers
    private val fftRe = DoubleArray(n)
    private val fftIm = DoubleArray(n)
    private val bitRev = IntArray(n)

    // Spectral denoiser + auto-notch state (bins 0..128)
    private val smoothedPsd = DoubleArray(halfN + 1) { 1e-8 }
    private val noisePsd = DoubleArray(halfN + 1) { 1e-6 }
    private val prevGain = DoubleArray(halfN + 1) { 1.0 }
    private val prevPostSnr = DoubleArray(halfN + 1) { 1.0 }
    private val rawGain = DoubleArray(halfN + 1) { 1.0 }
    private val smoothGain = DoubleArray(halfN + 1) { 1.0 }
    private val notchConfidence = DoubleArray(halfN + 1) { 0.0 }
    private var stftFramesSeen = 0

    // Pre-filter AM/CB impulse noise blanker state
    private var nbEnv = 0.015
    private var nbPrevClean = 0.0
    private var nbSpikeRun = 0

    // Speech detector + Stage 3 & 4 gate / AGC state
    private var speechProb = 0.0
    private var gateGain = 1.0
    private var agcGain = 1.0
    private var smoothedReductionDb = 0f

    @Volatile
    var lastNoiseReductionDb: Float = 0f
        private set

    @Volatile
    var activeNotchHz: Int = 0
        private set

    init {
        val bits = 8
        for (i in 0 until n) {
            var rev = 0
            var x = i
            for (b in 0 until bits) {
                rev = (rev shl 1) or (x and 1)
                x = x shr 1
            }
            bitRev[i] = rev
        }
        configurePreset(activePreset)
    }

    fun reset() {
        hp1.reset()
        hp2.reset()
        lp1.reset()
        lp2.reset()
        inFifo.fill(0.0)
        outOverlap.fill(0.0)
        outFifo.fill(0.0)
        inFifoCount = 0
        outFifoRead = 0
        outFifoWrite = 0
        outFifoCount = 0
        smoothedPsd.fill(1e-8)
        noisePsd.fill(1e-6)
        prevGain.fill(1.0)
        prevPostSnr.fill(1.0)
        rawGain.fill(1.0)
        smoothGain.fill(1.0)
        notchConfidence.fill(0.0)
        stftFramesSeen = 0
        nbEnv = 0.015
        nbPrevClean = 0.0
        nbSpikeRun = 0
        speechProb = 0.0
        gateGain = 1.0
        agcGain = 1.0
        smoothedReductionDb = 0f
        lastNoiseReductionDb = 0f
        activeNotchHz = 0
    }

    private fun configurePreset(preset: RadioFilterPreset) {
        activePreset = preset
        val (hpHz, lpHz) = when (preset) {
            RadioFilterPreset.OFF -> 300.0 to 3200.0
            RadioFilterPreset.VOICE -> 300.0 to 3200.0
            RadioFilterPreset.CLEAR -> 300.0 to 2800.0
            RadioFilterPreset.MAX_NR -> 320.0 to 2400.0
        }
        // 4th-order Butterworth Q cascade: 0.54119610, 1.30656296
        hp1.setHighPass(sampleRate.toDouble(), hpHz, 0.54119610)
        hp2.setHighPass(sampleRate.toDouble(), hpHz, 1.30656296)
        lp1.setLowPass(sampleRate.toDouble(), lpHz, 0.54119610)
        lp2.setLowPass(sampleRate.toDouble(), lpHz, 1.30656296)
    }

    /**
     * Processes [count] 16-bit PCM samples from [input] into [output].
     * When [preset] is [RadioFilterPreset.OFF], copies raw PCM bit-for-bit.
     */
    fun processFrame(
        input: ShortArray,
        output: ShortArray,
        count: Int,
        preset: RadioFilterPreset,
        noiseBlankerEnabled: Boolean = true,
        autoNotchEnabled: Boolean = true
    ) {
        if (preset == RadioFilterPreset.OFF) {
            if (activePreset != RadioFilterPreset.OFF) {
                activePreset = RadioFilterPreset.OFF
                reset()
            }
            System.arraycopy(input, 0, output, 0, count)
            lastNoiseReductionDb = 0f
            activeNotchHz = 0
            return
        }

        if (preset != activePreset) {
            configurePreset(preset)
            stftFramesSeen = min(stftFramesSeen, 2)
        }

        val (oversub, gainFloor, gateThreshDb, gateFloor, agcMaxGain) = when (preset) {
            RadioFilterPreset.VOICE -> PresetParams(1.35, 0.22, -56.0, 0.55, 1.25)
            RadioFilterPreset.CLEAR -> PresetParams(2.10, 0.10, -48.0, 0.22, 1.65)
            RadioFilterPreset.MAX_NR -> PresetParams(2.90, 0.05, -44.0, 0.12, 2.10)
            RadioFilterPreset.OFF -> PresetParams(0.0, 1.0, -90.0, 1.0, 1.0)
        }

        var rawEnergySq = 0.0
        // 1. Pre-filter AM/CB Impulse Noise Blanker + Bandpass -> STFT overlap-add processor
        for (i in 0 until count) {
            var raw = input[i].toDouble() / 32768.0
            rawEnergySq += raw * raw

            if (noiseBlankerEnabled) {
                val mag = abs(raw)
                val spikeThresh = max(0.055, nbEnv * 4.2)
                if (mag > spikeThresh && nbSpikeRun < 20) {
                    // Short impulse click (<1.25ms, e.g. ignition/QRN static pop): smoothly blank before bandpass ringing!
                    nbSpikeRun++
                    raw = nbPrevClean * 0.65
                } else {
                    if (mag <= spikeThresh) {
                        nbSpikeRun = 0
                        nbEnv = nbEnv * 0.96 + mag * 0.04
                    } else {
                        // Sustained loud voice syllable (>1.25ms): adapt envelope quickly so speech passes untouched
                        nbEnv = nbEnv * 0.85 + mag * 0.15
                    }
                    nbPrevClean = raw
                }
            }

            var x = hp1.process(raw)
            x = hp2.process(x)
            x = lp1.process(x)
            x = lp2.process(x)

            inFifo[inFifoCount++] = x
            if (inFifoCount == n) {
                processStftHop(oversub, gainFloor, autoNotchEnabled)
                System.arraycopy(inFifo, hop, inFifo, 0, hop)
                inFifoCount = hop
            }
        }

        // 2. Pull STFT-cleaned samples
        var sumSq = 0.0
        for (i in 0 until count) {
            val s = if (outFifoCount > 0) {
                val v = outFifo[outFifoRead]
                outFifoRead = (outFifoRead + 1) % outFifo.size
                outFifoCount--
                v
            } else {
                0.0
            }
            sumSq += s * s
            output[i] = (s.coerceIn(-1.0, 1.0) * 32767.0).toInt().toShort()
        }

        // 3. Speech-aware soft expander / hiss gate
        val rms = sqrt(sumSq / count.coerceAtLeast(1))
        val rmsDb = 20.0 * log10(rms.coerceAtLeast(1e-6))

        // Gate opens smoothly on detected speech OR strong tonal signal; closes smoothly on pure hiss/silence
        val speechOpen = (speechProb * 1.4).coerceIn(0.0, 1.0)
        val levelOpen = when {
            rmsDb >= gateThreshDb + 6.0 -> 1.0
            rmsDb <= gateThreshDb - 6.0 -> 0.0
            else -> (rmsDb - (gateThreshDb - 6.0)) / 12.0
        }
        val openFrac = (speechOpen * levelOpen).coerceIn(0.0, 1.0)
        val targetGate = gateFloor + (1.0 - gateFloor) * openFrac
        val gateAlpha = if (targetGate > gateGain) 0.60 else 0.16 // fast attack (~20ms), smooth release (~140ms)
        gateGain += (targetGate - gateGain) * gateAlpha

        // 4. Speech-gated AGC: ONLY amplifies when real voice is present (never boosts static/hiss!)
        val targetAgc = if (speechProb > 0.35 && rms > 0.008) {
            (0.18 / rms).coerceIn(0.65, agcMaxGain)
        } else {
            1.0
        }
        val agcAlpha = if (targetAgc < agcGain) 0.25 else 0.06
        agcGain += (targetAgc - agcGain) * agcAlpha

        val totalGain = gateGain * agcGain
        var outEnergySq = 0.0
        for (i in 0 until count) {
            val v = (output[i].toDouble() / 32768.0) * totalGain
            val limited = if (abs(v) > 0.85) {
                val sign = if (v >= 0.0) 1.0 else -1.0
                sign * (0.85 + 0.145 * tanh((abs(v) - 0.85) / 0.145))
            } else {
                v
            }
            outEnergySq += limited * limited
            output[i] = (limited * 32767.0).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }

        // Update live reported noise reduction meter (dB attenuation during noise/hiss, or spectral NR during speech)
        val rawRms = sqrt(rawEnergySq / count.coerceAtLeast(1))
        val outRms = sqrt(outEnergySq / count.coerceAtLeast(1))
        if (rawRms > 0.0005 && speechProb < 0.45) {
            val frameAttenDb = (20.0 * log10(rawRms / outRms.coerceAtLeast(1e-6))).toFloat().coerceIn(0f, 32f)
            smoothedReductionDb = smoothedReductionDb * 0.85f + frameAttenDb * 0.15f
            lastNoiseReductionDb = smoothedReductionDb
        }
    }

    private fun processStftHop(oversub: Double, gainFloor: Double, autoNotchEnabled: Boolean) {
        // Analysis window: sqrt(Hann)
        for (i in 0 until n) {
            fftRe[i] = inFifo[i] * sqrtHann[i]
            fftIm[i] = 0.0
        }
        fft(fftRe, fftIm, inverse = false)

        stftFramesSeen++

        // 1. Update smoothed periodogram & compute voice-band Spectral Flatness (Wiener entropy)
        //    Bins 5..40 = 312 Hz .. 2500 Hz (core voice band)
        var arithSum = 0.0
        var logSum = 0.0
        var voiceEnergy = 0.0
        var voiceNoise = 0.0
        val voiceBins = 36 // bins 5..40

        for (k in 0..halfN) {
            val psd = fftRe[k] * fftRe[k] + fftIm[k] * fftIm[k]
            smoothedPsd[k] = if (stftFramesSeen == 1) psd else (0.65 * smoothedPsd[k] + 0.35 * psd)
            if (k in 5..40) {
                val p = smoothedPsd[k].coerceAtLeast(1e-12)
                arithSum += p
                logSum += ln(p)
                voiceEnergy += p
                voiceNoise += noisePsd[k]
            }
        }

        val arithMean = (arithSum / voiceBins).coerceAtLeast(1e-12)
        val geomMean = exp(logSum / voiceBins)
        // Spectral flatness in [0, 1]: white/FM hiss is flat (~0.55..0.90), human speech/tones are peaky (~0.02..0.38)
        val flatness = (geomMean / arithMean).coerceIn(0.0, 1.0)
        val bandSnr = voiceEnergy / (voiceNoise + 1e-12)

        // Combine tonal sharpness (low flatness) + excess energy over tracked noise floor
        val tonalScore = ((0.52 - flatness) / 0.28).coerceIn(0.0, 1.0)
        val snrScore = ((bandSnr - 1.7) / 2.8).coerceIn(0.0, 1.0)
        val instantSpeech = when {
            voiceEnergy < 1e-6 -> 0.0 // digital silence / squelch closed
            tonalScore > 0.35 && bandSnr > 1.5 -> max(tonalScore, snrScore)
            bandSnr > 5.0 && flatness < 0.55 -> snrScore
            else -> tonalScore * snrScore
        }.coerceIn(0.0, 1.0)
        val spAlpha = if (instantSpeech > speechProb) 0.45 else 0.12
        speechProb += (instantSpeech - speechProb) * spAlpha

        val isNoiseFrame = speechProb < 0.25 && flatness > 0.40

        var hissGainSum = 0.0
        var hissBinCount = 0

        for (k in 0..halfN) {
            val psd = smoothedPsd[k]

            // Unbiased adaptive noise floor tracker
            if (stftFramesSeen <= 8) {
                noisePsd[k] = if (stftFramesSeen == 1) psd.coerceAtLeast(1e-9) else (0.75 * noisePsd[k] + 0.25 * psd)
            } else if (isNoiseFrame) {
                // Symmetric tracking on confirmed hiss/noise frames -> unbiased mean estimate!
                noisePsd[k] = 0.90 * noisePsd[k] + 0.10 * psd
            } else {
                // During speech: freeze upward tracking so voice harmonics are NEVER absorbed into noise floor
                if (psd < noisePsd[k]) {
                    noisePsd[k] = 0.94 * noisePsd[k] + 0.06 * psd
                }
            }
            if (noisePsd[k] < 1e-10) noisePsd[k] = 1e-10

            // Frequency-weighted FM hiss oversubtraction (stronger >1.6 kHz where FM discriminator noise rises)
            val freqHz = k * (sampleRate.toDouble() / n)
            val freqWeight = when {
                freqHz < 300.0 -> 1.40
                freqHz < 1600.0 -> 0.85
                freqHz < 4000.0 -> 0.85 + 0.70 * ((freqHz - 1600.0) / 2400.0)
                else -> 1.55
            }
            val beta = oversub * freqWeight

            // Decision-directed Ephraim-Malah / Wiener gain (zero musical-noise warble)
            val postSnr = (psd / noisePsd[k]).coerceIn(0.0, 1000.0)
            val priorSnr = (
                0.90 * prevGain[k] * prevGain[k] * prevPostSnr[k] +
                    0.10 * max(postSnr - 1.15, 0.0)
                ).coerceIn(0.0, 1000.0)

            val g = (priorSnr / (priorSnr + beta)).coerceIn(gainFloor, 1.0)
            rawGain[k] = g
            prevPostSnr[k] = postSnr
        }

        // Gentle 3-bin spectral smoothing on the gain mask
        smoothGain[0] = rawGain[0]
        smoothGain[halfN] = rawGain[halfN]
        for (k in 1 until halfN) {
            val sg = 0.2 * rawGain[k - 1] + 0.6 * rawGain[k] + 0.2 * rawGain[k + 1]
            smoothGain[k] = sg
            prevGain[k] = sg
            if (k in 24..64) { // 1.5..4.0 kHz FM hiss band
                hissGainSum += sg
                hissBinCount++
            }
        }
        prevGain[0] = smoothGain[0]
        prevGain[halfN] = smoothGain[halfN]

        // Spectral Auto-Notch Filter (bins 6..56 = 375..3500 Hz):
        // Detects stationary narrowband heterodyne whines / repeater hum tones (>14 dB above flanking shoulders
        // persisting >= ~100ms) and notches them out by ~28 dB without harming moving speech formants!
        if (autoNotchEnabled) {
            var strongestNotchBin = 0
            var strongestConf = 0.0
            for (k in 6..56) {
                val shoulder = 0.25 * (smoothedPsd[k - 4] + smoothedPsd[k - 3] + smoothedPsd[k + 3] + smoothedPsd[k + 4]) + 1e-11
                val ratio = smoothedPsd[k] / shoulder
                val isStationaryTone = ratio > 16.0 && smoothedPsd[k] > 1e-6
                if (isStationaryTone) {
                    notchConfidence[k] = min(1.0, notchConfidence[k] + 0.09)
                } else {
                    notchConfidence[k] = max(0.0, notchConfidence[k] - 0.06)
                }
                if (notchConfidence[k] > strongestConf) {
                    strongestConf = notchConfidence[k]
                    strongestNotchBin = k
                }
            }
            for (k in 6..56) {
                val conf = notchConfidence[k]
                if (conf > 0.35) {
                    val strength = ((conf - 0.35) / 0.65).coerceIn(0.0, 1.0)
                    val notchMul = 1.0 - 0.96 * strength // ~28 dB suppression at full lock
                    val sideMul = 1.0 - 0.55 * strength
                    smoothGain[k] *= notchMul
                    smoothGain[k - 1] *= sideMul
                    smoothGain[k + 1] *= sideMul
                }
            }
            activeNotchHz = if (strongestConf > 0.45 && strongestNotchBin > 0) {
                (strongestNotchBin * sampleRate) / n
            } else {
                0
            }
        } else {
            activeNotchHz = 0
        }

        // Apply symmetric real-signal gain mask
        fftRe[0] *= smoothGain[0]
        fftIm[0] *= smoothGain[0]
        fftRe[halfN] *= smoothGain[halfN]
        fftIm[halfN] *= smoothGain[halfN]
        for (k in 1 until halfN) {
            val g = smoothGain[k]
            fftRe[k] *= g
            fftIm[k] *= g
            val mirror = n - k
            fftRe[mirror] *= g
            fftIm[mirror] *= g
        }

        // Inverse FFT + sqrt(Hann) synthesis window + 50% overlap-add
        fft(fftRe, fftIm, inverse = true)
        for (i in 0 until hop) {
            val y = outOverlap[i] + fftRe[i] * sqrtHann[i]
            outFifo[outFifoWrite] = y
            outFifoWrite = (outFifoWrite + 1) % outFifo.size
            if (outFifoCount < outFifo.size) outFifoCount++
            outOverlap[i] = fftRe[i + hop] * sqrtHann[i + hop]
        }

        // During speech, report active hiss-band spectral attenuation
        if (hissBinCount > 0 && speechProb >= 0.45) {
            val avgGain = (hissGainSum / hissBinCount).coerceIn(0.03, 1.0)
            val attenDb = (-20.0 * log10(avgGain)).toFloat().coerceIn(0f, 30f)
            smoothedReductionDb = smoothedReductionDb * 0.85f + attenDb * 0.15f
            lastNoiseReductionDb = smoothedReductionDb
        }
    }

    private fun fft(re: DoubleArray, im: DoubleArray, inverse: Boolean) {
        for (i in 0 until n) {
            val j = bitRev[i]
            if (i < j) {
                val tr = re[i]; re[i] = re[j]; re[j] = tr
                val ti = im[i]; im[i] = im[j]; im[j] = ti
            }
        }
        val sign = if (inverse) 1.0 else -1.0
        var len = 2
        while (len <= n) {
            val ang = sign * 2.0 * PI / len
            val wLenRe = cos(ang)
            val wLenIm = sin(ang)
            val half = len shr 1
            var i = 0
            while (i < n) {
                var wRe = 1.0
                var wIm = 0.0
                for (k in 0 until half) {
                    val uRe = re[i + k]
                    val uIm = im[i + k]
                    val vRe = re[i + k + half] * wRe - im[i + k + half] * wIm
                    val vIm = re[i + k + half] * wIm + im[i + k + half] * wRe
                    re[i + k] = uRe + vRe
                    im[i + k] = uIm + vIm
                    re[i + k + half] = uRe - vRe
                    im[i + k + half] = uIm - vIm
                    val nextWRe = wRe * wLenRe - wIm * wLenIm
                    wIm = wRe * wLenIm + wIm * wLenRe
                    wRe = nextWRe
                }
                i += len
            }
            len = len shl 1
        }
        if (inverse) {
            val invN = 1.0 / n
            for (i in 0 until n) {
                re[i] *= invN
                im[i] *= invN
            }
        }
    }

    private data class PresetParams(
        val oversub: Double,
        val gainFloor: Double,
        val gateThreshDb: Double,
        val gateFloor: Double,
        val agcMaxGain: Double
    )

    private class Biquad {
        private var b0 = 1.0
        private var b1 = 0.0
        private var b2 = 0.0
        private var a1 = 0.0
        private var a2 = 0.0
        private var z1 = 0.0
        private var z2 = 0.0

        fun reset() {
            z1 = 0.0
            z2 = 0.0
        }

        fun setHighPass(fs: Double, fc: Double, q: Double) {
            val w0 = 2.0 * PI * fc / fs
            val c = cos(w0)
            val alpha = sin(w0) / (2.0 * q)
            val a0 = 1.0 + alpha
            b0 = ((1.0 + c) * 0.5) / a0
            b1 = (-(1.0 + c)) / a0
            b2 = ((1.0 + c) * 0.5) / a0
            a1 = (-2.0 * c) / a0
            a2 = (1.0 - alpha) / a0
        }

        fun setLowPass(fs: Double, fc: Double, q: Double) {
            val w0 = 2.0 * PI * fc / fs
            val c = cos(w0)
            val alpha = sin(w0) / (2.0 * q)
            val a0 = 1.0 + alpha
            b0 = ((1.0 - c) * 0.5) / a0
            b1 = (1.0 - c) / a0
            b2 = ((1.0 - c) * 0.5) / a0
            a1 = (-2.0 * c) / a0
            a2 = (1.0 - alpha) / a0
        }

        fun process(x: Double): Double {
            val y = b0 * x + z1
            z1 = b1 * x - a1 * y + z2
            z2 = b2 * x - a2 * y
            return y
        }
    }
}
