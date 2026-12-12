package com.rawsmusic.module.player.dsp

import android.os.SystemClock
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 零堆分配的纯 Kotlin 听感加权单声道频谱分析器。
 *
 * 与 `stereo_spectrum_analyzer.cpp` 保持同构算法，用于在预编译 `.so` 模式下也能生效：
 * - 使用 4096 帧（48 kHz，约 85.3 ms）去直流 + Hann 窗 FFT；
 * - 对人耳不敏感的次声波（< 25 Hz）、极低频底噪/工频嗡声施加近似 A-weighting 听感衰减；
 * - 通过频域帕塞瓦尔定理在完整 FFT 窗口上计算去直流、听感加权后的 RMS，彻底消除
 *   8 ms 切片相位抖动与直流/次声干扰；
 * - 收紧底噪门限（-56 dBFS）与静音门限（-58.4 dBFS），使安静歌曲的频谱更贴近真实听感。
 */
internal class PerceptualSpectrumAnalyzer(
    private val clockSeconds: () -> Double = { SystemClock.elapsedRealtimeNanos() / 1_000_000_000.0 }
) {
    companion object {
        const val BAND_COUNT = NativeStereoSpectrumAnalyzer.BAND_COUNT
        private const val FFT_SIZE = 4096
        private const val HALF_FFT = FFT_SIZE / 2
        private const val ANALYSIS_SAMPLE_RATE = 48000
        private const val MIN_FREQ_HZ = 25.0f
        private const val MAX_FREQ_HZ = 20000.0f
        private const val ANALYSIS_LOW_PASS_HZ = 18500.0f
        private const val NOISE_FLOOR_DB = -56.0f
        private const val SPECTRUM_CEILING_DB = -6.0f
        private const val RISE_PER_SECOND = 20.0f
        private const val FALL_PER_SECOND = 4.5f
        private const val SILENCE_RMS = 0.0012f
        private const val BREATH_HZ = 0.18f
        private const val ENERGY_FLOOR_DB = -38.0f
        private const val ENERGY_CEILING_DB = -10.0f
        private const val ENERGY_RISE_PER_SECOND = 18.0f
        private const val ENERGY_FALL_PER_SECOND = 4.5f

        private val TWO_PI = (2.0 * PI).toFloat()

        private fun aWeightingDb(frequencyHz: Float): Float {
            val f = max(frequencyHz, 1.0f).toDouble()
            val f2 = f * f
            val num = 12194.0 * 12194.0 * f2 * f2
            val den = (f2 + 20.6 * 20.6) *
                sqrt((f2 + 107.7 * 107.7) * (f2 + 737.9 * 737.9)) *
                (f2 + 12194.0 * 12194.0)
            if (den <= 0.0) return -80.0f
            return (20.0 * log10(num / den) + 2.0).toFloat()
        }

        private fun bytesPerSampleForEncoding(encoding: Int): Int = when (encoding) {
            NativeStereoSpectrumAnalyzer.PCM_S16_LE -> 2
            NativeStereoSpectrumAnalyzer.PCM_S24_PACKED_LE -> 3
            NativeStereoSpectrumAnalyzer.PCM_S32_LE,
            NativeStereoSpectrumAnalyzer.PCM_FLOAT32_LE -> 4
            else -> 0
        }
    }

    private val ring = FloatArray(FFT_SIZE)
    private val smoothed = FloatArray(BAND_COUNT)
    private val lastTargets = FloatArray(BAND_COUNT)
    private val scratchTargets = FloatArray(BAND_COUNT)
    private val zeroTargets = FloatArray(BAND_COUNT)
    private val hann = FloatArray(FFT_SIZE)
    private val bandLowBins = IntArray(BAND_COUNT)
    private val bandHighBins = IntArray(BAND_COUNT)
    private val bandWeightDb = FloatArray(BAND_COUNT)
    private val binEnergyWeights = FloatArray(HALF_FFT)

    // 预分配 FFT 工作缓冲与位反转/旋转因子表（零热路径堆分配）
    private val fftReal = FloatArray(FFT_SIZE)
    private val fftImag = FloatArray(FFT_SIZE)
    private val bitReverse = IntArray(FFT_SIZE)
    private val twiddleCos = FloatArray(HALF_FFT)
    private val twiddleSin = FloatArray(HALF_FFT)

    private var writeIndex = 0
    private var validFrames = 0
    private var sourceSampleRate = 0
    private var lowPassAlpha = 1.0f
    private var resampleAccumulator = 0L
    private var lowPassMono = 0.0f
    private var lastAnalyzeSeconds = 0.0
    private var lastPcmSeconds = 0.0
    private var breathPhase = 0.0f
    private var energyEnvelope = 0.0f
    private var lastInputRms = 0.0f

    init {
        for (i in 0 until FFT_SIZE) {
            hann[i] = (0.5 - 0.5 * cos(2.0 * PI * i / (FFT_SIZE - 1))).toFloat()
        }
        val bits = Integer.numberOfTrailingZeros(FFT_SIZE)
        for (i in 0 until FFT_SIZE) {
            bitReverse[i] = Integer.reverse(i) ushr (32 - bits)
        }
        for (k in 0 until HALF_FFT) {
            val angle = -2.0 * PI * k / FFT_SIZE
            twiddleCos[k] = cos(angle).toFloat()
            twiddleSin[k] = sin(angle).toFloat()
        }

        val maxFreq = min(MAX_FREQ_HZ, ANALYSIS_SAMPLE_RATE * 0.49f)
        val ratio = (maxFreq / MIN_FREQ_HZ).toDouble()
        for (band in 0 until BAND_COUNT) {
            val lowT = band.toDouble() / BAND_COUNT
            val highT = (band + 1).toDouble() / BAND_COUNT
            val lowFreq = (MIN_FREQ_HZ * ratio.pow(lowT)).toFloat()
            val highFreq = (MIN_FREQ_HZ * ratio.pow(highT)).toFloat()
            val centerFreq = sqrt(lowFreq * highFreq)
            val lowBin = floor(lowFreq * FFT_SIZE / ANALYSIS_SAMPLE_RATE)
                .toInt().coerceIn(1, HALF_FFT - 1)
            val highBin = ceil(highFreq * FFT_SIZE / ANALYSIS_SAMPLE_RATE)
                .toInt().coerceIn(lowBin, HALF_FFT - 1)
            bandLowBins[band] = lowBin
            bandHighBins[band] = highBin
            val subBassExtraDb = if (centerFreq < 45.0f) {
                -12.0f * (45.0f - centerFreq) / 20.0f
            } else {
                0.0f
            }
            bandWeightDb[band] = 0.32f * aWeightingDb(centerFreq) + subBassExtraDb
        }

        val binHz = ANALYSIS_SAMPLE_RATE.toFloat() / FFT_SIZE.toFloat()
        for (bin in 1 until HALF_FFT) {
            val freq = bin * binHz
            if (freq < MIN_FREQ_HZ || freq > ANALYSIS_LOW_PASS_HZ) continue
            val subBassExtraDb = if (freq < 40.0f) {
                -12.0f * (40.0f - freq) / 15.0f
            } else {
                0.0f
            }
            val weightDb = 0.40f * aWeightingDb(freq) + subBassExtraDb
            binEnergyWeights[bin] = 10.0.pow((weightDb / 10.0f).toDouble()).toFloat()
        }
    }

    fun analyze(
        buffer: ByteArray,
        read: Int,
        channels: Int,
        sampleRate: Int,
        sampleEncoding: Int,
        validBitsPerSample: Int,
        output: FloatArray
    ): Boolean {
        val bytesPerSample = bytesPerSampleForEncoding(sampleEncoding)
        val safeRead = read.coerceIn(0, buffer.size)
        if (safeRead <= 0 || channels <= 0 || sampleRate <= 0 ||
            bytesPerSample <= 0 || output.size < BAND_COUNT
        ) {
            return false
        }
        val frameBytes = bytesPerSample * channels
        val frameCount = safeRead / frameBytes
        if (frameCount <= 0) return false

        if (sampleRate != sourceSampleRate) {
            sourceSampleRate = sampleRate
            val cutoff = min(ANALYSIS_LOW_PASS_HZ, sampleRate * 0.42f)
            lowPassAlpha = (1.0 - exp((-2.0 * PI * cutoff / sampleRate.toDouble()))).toFloat()
            resampleAccumulator = 0L
            lowPassMono = 0.0f
        }

        val invChannels = 1.0 / channels.toDouble()
        for (frame in 0 until frameCount) {
            val base = frame * frameBytes
            var mixed = 0.0
            for (ch in 0 until channels) {
                mixed += decodeSample(buffer, base + ch * bytesPerSample, sampleEncoding, validBitsPerSample)
            }
            appendSourceFrame((mixed * invChannels).toFloat(), sampleRate)
        }

        if (validFrames < FFT_SIZE) {
            smoothed.fill(0.0f)
            lastTargets.fill(0.0f)
            lastInputRms = 0.0f
            lastPcmSeconds = clockSeconds()
            copyOutput(output)
            return true
        }

        val perceptualRms = transform(scratchTargets)
        lastInputRms = perceptualRms
        scratchTargets.copyInto(lastTargets)
        lastPcmSeconds = clockSeconds()
        updateSmoothedBands(scratchTargets, perceptualRms, nextDeltaSeconds(), breatheWhenSilent = true)
        copyOutput(output)
        return true
    }

    fun tick(paused: Boolean, output: FloatArray): Boolean {
        if (output.size < BAND_COUNT) return false
        val holdLatestTarget = !paused && lastPcmSeconds > 0.0 &&
            (clockSeconds() - lastPcmSeconds) < 0.090
        updateSmoothedBands(
            targets = if (holdLatestTarget) lastTargets else zeroTargets,
            inputRms = if (holdLatestTarget) lastInputRms else 0.0f,
            deltaSeconds = nextDeltaSeconds(),
            breatheWhenSilent = paused
        )
        copyOutput(output)
        return true
    }

    fun reset() {
        ring.fill(0.0f)
        smoothed.fill(0.0f)
        lastTargets.fill(0.0f)
        writeIndex = 0
        validFrames = 0
        sourceSampleRate = 0
        lowPassAlpha = 1.0f
        resampleAccumulator = 0L
        lowPassMono = 0.0f
        lastAnalyzeSeconds = 0.0
        lastPcmSeconds = 0.0
        breathPhase = 0.0f
        energyEnvelope = 0.0f
        lastInputRms = 0.0f
    }

    private fun decodeSample(
        data: ByteArray,
        offset: Int,
        sampleEncoding: Int,
        @Suppress("UNUSED_PARAMETER") validBitsPerSample: Int
    ): Float = when (sampleEncoding) {
        NativeStereoSpectrumAnalyzer.PCM_S16_LE -> {
            val lo = data[offset].toInt() and 0xFF
            val hi = data[offset + 1].toInt()
            ((hi shl 8) or lo).toFloat() / 32768.0f
        }
        NativeStereoSpectrumAnalyzer.PCM_S24_PACKED_LE -> {
            var value = (data[offset].toInt() and 0xFF) or
                ((data[offset + 1].toInt() and 0xFF) shl 8) or
                ((data[offset + 2].toInt() and 0xFF) shl 16)
            if ((value and 0x00800000) != 0) {
                value = value or -0x01000000
            }
            value.toFloat() / 8388608.0f
        }
        NativeStereoSpectrumAnalyzer.PCM_FLOAT32_LE -> {
            val bits = (data[offset].toInt() and 0xFF) or
                ((data[offset + 1].toInt() and 0xFF) shl 8) or
                ((data[offset + 2].toInt() and 0xFF) shl 16) or
                ((data[offset + 3].toInt() and 0xFF) shl 24)
            val value = Float.fromBits(bits)
            if (value.isFinite()) value.coerceIn(-1.25f, 1.25f) else 0.0f
        }
        NativeStereoSpectrumAnalyzer.PCM_S32_LE -> {
            val value = (data[offset].toInt() and 0xFF) or
                ((data[offset + 1].toInt() and 0xFF) shl 8) or
                ((data[offset + 2].toInt() and 0xFF) shl 16) or
                ((data[offset + 3].toInt() and 0xFF) shl 24)
            value.toFloat() / 2147483648.0f
        }
        else -> 0.0f
    }

    private fun appendSourceFrame(mono: Float, srcRate: Int) {
        val safeMono = if (mono.isFinite()) mono else 0.0f
        lowPassMono += lowPassAlpha * (safeMono - lowPassMono)
        resampleAccumulator += ANALYSIS_SAMPLE_RATE.toLong()
        val srcRateLong = srcRate.toLong()
        while (resampleAccumulator >= srcRateLong) {
            resampleAccumulator -= srcRateLong
            ring[writeIndex] = lowPassMono
            writeIndex = (writeIndex + 1) and (FFT_SIZE - 1)
            if (validFrames < FFT_SIZE) validFrames++
        }
    }

    private fun transform(targetBands: FloatArray): Float {
        var mean = 0.0
        val start = (writeIndex - validFrames + FFT_SIZE) and (FFT_SIZE - 1)
        for (i in 0 until validFrames) {
            mean += ring[(start + i) and (FFT_SIZE - 1)]
        }
        val dc = if (validFrames > 0) (mean / validFrames).toFloat() else 0.0f

        val zeroPadding = FFT_SIZE - validFrames
        for (i in 0 until FFT_SIZE) {
            val value = if (i >= zeroPadding) {
                val validIndex = i - zeroPadding
                ring[(start + validIndex) and (FFT_SIZE - 1)] - dc
            } else {
                0.0f
            }
            val rev = bitReverse[i]
            fftReal[rev] = value * hann[i]
            fftImag[rev] = 0.0f
        }

        fftRadix2()

        val magnitudeScale = 4.0f / FFT_SIZE.toFloat()
        var weightedPowerSum = 0.0
        for (bin in 1 until HALF_FFT) {
            val weight = binEnergyWeights[bin]
            if (weight <= 0.0f) continue
            val re = fftReal[bin] * magnitudeScale
            val im = fftImag[bin] * magnitudeScale
            weightedPowerSum += (re * re + im * im).toDouble() * weight.toDouble()
        }
        val perceptualRms = sqrt(weightedPowerSum / 3.0).toFloat()

        val dbSpan = SPECTRUM_CEILING_DB - NOISE_FLOOR_DB
        for (band in 0 until BAND_COUNT) {
            val lowBin = bandLowBins[band]
            val highBin = bandHighBins[band]
            var peakMag = 0.0f
            var energy = 0.0f
            var count = 0
            for (bin in lowBin..highBin) {
                val mag = hypot(fftReal[bin], fftImag[bin]) * magnitudeScale
                if (mag > peakMag) peakMag = mag
                energy += mag * mag
                count++
            }
            val rmsMag = if (count > 0) sqrt(energy / count) else 0.0f
            val magnitude = peakMag * 0.55f + rmsMag * 0.45f
            val db = 20.0f * log10(max(magnitude, 1.0e-9f)) + bandWeightDb[band]
            val normalized = ((db - NOISE_FLOOR_DB) / dbSpan).coerceIn(0.0f, 1.0f)
            targetBands[band] = normalized.pow(1.45f).coerceIn(0.0f, 1.0f)
        }
        return perceptualRms
    }

    private fun fftRadix2() {
        var length = 2
        while (length <= FFT_SIZE) {
            val half = length ushr 1
            val step = FFT_SIZE / length
            var base = 0
            while (base < FFT_SIZE) {
                var twIndex = 0
                for (i in 0 until half) {
                    val wr = twiddleCos[twIndex]
                    val wi = twiddleSin[twIndex]
                    val idxEven = base + i
                    val idxOdd = idxEven + half
                    val or = fftReal[idxOdd]
                    val oi = fftImag[idxOdd]
                    val tr = or * wr - oi * wi
                    val ti = or * wi + oi * wr
                    val er = fftReal[idxEven]
                    val ei = fftImag[idxEven]
                    fftReal[idxEven] = er + tr
                    fftImag[idxEven] = ei + ti
                    fftReal[idxOdd] = er - tr
                    fftImag[idxOdd] = ei - ti
                    twIndex += step
                }
                base += length
            }
            length = length shl 1
        }
    }

    private fun updateSmoothedBands(
        targets: FloatArray,
        inputRms: Float,
        deltaSeconds: Float,
        breatheWhenSilent: Boolean
    ) {
        val silent = inputRms < SILENCE_RMS
        breathPhase = (breathPhase + TWO_PI * BREATH_HZ * deltaSeconds) % TWO_PI
        val riseStep = RISE_PER_SECOND * deltaSeconds
        val fallStep = FALL_PER_SECOND * deltaSeconds

        val inputDb = 20.0f * log10(max(inputRms, 1.0e-7f))
        val energyTarget = ((inputDb - ENERGY_FLOOR_DB) / (ENERGY_CEILING_DB - ENERGY_FLOOR_DB))
            .coerceIn(0.0f, 1.0f)
            .pow(1.65f)
        val energyStep = (if (energyTarget > energyEnvelope) ENERGY_RISE_PER_SECOND else ENERGY_FALL_PER_SECOND) * deltaSeconds
        energyEnvelope = if (energyTarget > energyEnvelope) {
            min(energyTarget, energyEnvelope + energyStep)
        } else {
            max(energyTarget, energyEnvelope - energyStep)
        }

        val energyScale = 1.05f * energyEnvelope
        for (band in 0 until BAND_COUNT) {
            val target = if (silent) {
                if (breatheWhenSilent) {
                    val bandPhase = band * 0.13f
                    0.009f + 0.009f * (0.5f + 0.5f * sin(breathPhase + bandPhase))
                } else {
                    0.0f
                }
            } else {
                (targets[band] * energyScale).coerceIn(0.0f, 1.0f)
            }
            val current = smoothed[band]
            smoothed[band] = if (target > current) {
                min(target, current + riseStep)
            } else {
                max(target, current - fallStep)
            }
        }
    }

    private fun nextDeltaSeconds(): Float {
        val now = clockSeconds()
        val delta = if (lastAnalyzeSeconds > 0.0) {
            (now - lastAnalyzeSeconds).coerceIn(0.004, 0.050).toFloat()
        } else {
            1.0f / 60.0f
        }
        lastAnalyzeSeconds = now
        return delta
    }

    private fun copyOutput(output: FloatArray) {
        smoothed.copyInto(output, 0, 0, BAND_COUNT)
    }
}
