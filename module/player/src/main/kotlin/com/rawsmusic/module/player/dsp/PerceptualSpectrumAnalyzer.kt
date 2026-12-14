package com.rawsmusic.module.player.dsp

import android.os.SystemClock
import com.rawsmusic.core.common.spectrum.AudioMotionRawFftBridge
import com.rawsmusic.module.data.prefs.AppPreferences
import kotlin.math.PI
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
 * 零堆分配的纯 Kotlin 听感加权单声道频谱分析器（参考 audioMotion-analyzer 算法）。
 *
 * 结合听感加权与 audioMotion-analyzer 的核心丝滑频谱管线：
 * - 使用 4096 帧（48 kHz，约 85.3 ms）去直流 + Hann 窗 FFT；
 * - 参照 Web Audio AnalyserNode / audioMotion 的频域指数平滑（smoothingTimeConstant），
 *   在转 dB 之前对每个 FFT bin 的幅度谱进行帧率无关的时间平滑，彻底消除帧间毛刺；
 * - 参照 audioMotion 的分数 bin 线性插值（interpolate(bin, ratio)）进行对数频段聚合，
 *   消除低频段整数 bin 稀疏导致的柱体阶梯块状联动；
 * - 对人耳不敏感的次声波（< 25 Hz）、极低频底噪/工频嗡声施加近似 A-weighting 听感衰减；
 * - 通过频域帕塞瓦尔定理在完整 FFT 窗口上计算去直流、听感加权后的 RMS；
 * - 输出包络采用连续指数响应替代线性折线步长，使峰值过渡自然丝滑。
 */
internal class PerceptualSpectrumAnalyzer(
    private val clockSeconds: () -> Double = { SystemClock.elapsedRealtimeNanos() / 1_000_000_000.0 }
) {
    companion object {
        const val BAND_COUNT = NativeStereoSpectrumAnalyzer.BAND_COUNT
        private const val DEFAULT_FFT_SIZE = 4096
        private const val MAX_FFT_SIZE = 32768
        private const val ANALYSIS_SAMPLE_RATE = 48000
        /** 覆盖 audioMotion-analyzer 完整可选频谱范围：16 Hz ~ 22000 Hz（对数标尺）。 */
        private const val MIN_FREQ_HZ = 16.0f
        private const val MAX_FREQ_HZ = 22000.0f
        private const val ANALYSIS_LOW_PASS_HZ = 22000.0f
        /** 60 dB 标准线性 dBFS 跨度（与 audioMotion 默认 -85..-25 dB 同宽），不做额外幂次扭曲。 */
        private const val NOISE_FLOOR_DB = -66.0f
        private const val SPECTRUM_CEILING_DB = -6.0f
        /** 参照 Web Audio AnalyserNode / audioMotion 的频域平滑时间常数（默认 0.70）。 */
        private const val DEFAULT_FFT_SMOOTHING = 0.68f
        /** 输出端仅保留极速抗阶梯跟踪，避免与频域平滑叠加拖慢鼓点起音。 */
        private const val BAND_ATTACK_RATE = 110.0f
        private const val BAND_RELEASE_RATE = 24.0f
        private const val SILENCE_RMS = 0.0012f
        private const val BREATH_HZ = 0.18f
        private const val ENERGY_FLOOR_DB = -48.0f
        private const val ENERGY_CEILING_DB = -18.0f
        private const val ENERGY_ATTACK_RATE = 95.0f
        private const val ENERGY_RELEASE_RATE = 18.0f

        private val TWO_PI = (2.0 * PI).toFloat()

        private fun sanitizeFftSize(raw: Int): Int = when (raw) {
            1024, 2048, 4096, 8192, 16384, 32768 -> raw
            else -> DEFAULT_FFT_SIZE
        }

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

    private val ring = FloatArray(MAX_FFT_SIZE)
    private val smoothed = FloatArray(BAND_COUNT)
    private val lastTargets = FloatArray(BAND_COUNT)
    private val scratchTargets = FloatArray(BAND_COUNT)
    private val zeroTargets = FloatArray(BAND_COUNT)
    private val bandLowBins = IntArray(BAND_COUNT)
    private val bandHighBins = IntArray(BAND_COUNT)
    private val bandLowRatios = FloatArray(BAND_COUNT)
    private val bandHighRatios = FloatArray(BAND_COUNT)
    private val bandWeightDb = FloatArray(BAND_COUNT)

    // 动态 FFT 尺寸状态与预分配工作缓冲（仅在切换 fftSize 时重建，热路径零分配）
    private var currentFftSize = DEFAULT_FFT_SIZE
    private var currentHalfFft = DEFAULT_FFT_SIZE / 2
    private var fftSmoothing = DEFAULT_FFT_SMOOTHING
    private var hann = FloatArray(DEFAULT_FFT_SIZE)
    private var binEnergyWeights = FloatArray(DEFAULT_FFT_SIZE / 2)
    private var smoothedFftMag = FloatArray(DEFAULT_FFT_SIZE / 2)
    private var webAudioSmoothedMag = FloatArray(DEFAULT_FFT_SIZE / 2)
    private var rawDbBufA = ByteArray(DEFAULT_FFT_SIZE / 2)
    private var rawDbBufB = ByteArray(DEFAULT_FFT_SIZE / 2)
    private var rawFloatDbBufA = FloatArray(DEFAULT_FFT_SIZE / 2)
    private var rawFloatDbBufB = FloatArray(DEFAULT_FFT_SIZE / 2)
    private var useRawDbBufA = true
    private var rawFftSequence = 0L
    private var fftReal = FloatArray(DEFAULT_FFT_SIZE)
    private var fftImag = FloatArray(DEFAULT_FFT_SIZE)
    private var bitReverse = IntArray(DEFAULT_FFT_SIZE)
    private var twiddleCos = FloatArray(DEFAULT_FFT_SIZE / 2)
    private var twiddleSin = FloatArray(DEFAULT_FFT_SIZE / 2)

    private var writeIndex = 0
    private var validFrames = 0
    private var sourceSampleRate = 0
    private var analysisSampleRate = ANALYSIS_SAMPLE_RATE
    private var lowPassAlpha = 1.0f
    private var resamplePhase = 0.0
    private var prevLowPassMono = 0.0f
    private var lowPassMono = 0.0f
    private var lastAnalyzeSeconds = 0.0
    private var lastPcmSeconds = 0.0
    private var lastFftRunSeconds = 0.0
    private var prefSyncCounter = 0
    private var breathPhase = 0.0f
    private var energyEnvelope = 0.0f
    private var lastInputRms = 0.0f

    init {
        configureFftSize(DEFAULT_FFT_SIZE)
    }

    private fun configureFftSize(newSize: Int) {
        val size = sanitizeFftSize(newSize)
        val half = size / 2
        currentFftSize = size
        currentHalfFft = half
        if (hann.size != size) {
            hann = FloatArray(size)
            binEnergyWeights = FloatArray(half)
            smoothedFftMag = FloatArray(half)
            webAudioSmoothedMag = FloatArray(half)
            rawDbBufA = ByteArray(half)
            rawDbBufB = ByteArray(half)
            rawFloatDbBufA = FloatArray(half)
            rawFloatDbBufB = FloatArray(half)
            fftReal = FloatArray(size)
            fftImag = FloatArray(size)
            bitReverse = IntArray(size)
            twiddleCos = FloatArray(half)
            twiddleSin = FloatArray(half)
        } else {
            binEnergyWeights.fill(0.0f)
            smoothedFftMag.fill(0.0f)
            webAudioSmoothedMag.fill(0.0f)
        }

        // 参照 W3C Web Audio AnalyserNode 使用精确 Blackman 窗（旁瓣抑制更深，底噪更干净）
        for (i in 0 until size) {
            val phase = 2.0 * PI * i / (size - 1)
            hann[i] = (0.42659071 - 0.49656062 * cos(phase) + 0.07684867 * cos(2.0 * phase)).toFloat()
        }
        val bits = Integer.numberOfTrailingZeros(size)
        for (i in 0 until size) {
            bitReverse[i] = Integer.reverse(i) ushr (32 - bits)
        }
        for (k in 0 until half) {
            val angle = -2.0 * PI * k / size
            twiddleCos[k] = cos(angle).toFloat()
            twiddleSin[k] = sin(angle).toFloat()
        }

        val effectiveRate = analysisSampleRate.coerceAtLeast(8000)
        val maxFreq = min(MAX_FREQ_HZ, effectiveRate * 0.49f)
        val ratio = (maxFreq / MIN_FREQ_HZ).toDouble()
        for (band in 0 until BAND_COUNT) {
            val lowT = band.toDouble() / BAND_COUNT
            val highT = (band + 1).toDouble() / BAND_COUNT
            val lowFreq = (MIN_FREQ_HZ * ratio.pow(lowT)).toFloat()
            val highFreq = (MIN_FREQ_HZ * ratio.pow(highT)).toFloat()
            val centerFreq = sqrt(lowFreq * highFreq)
            val exactLow = (lowFreq * size / effectiveRate)
                .coerceIn(1.0f, (half - 1).toFloat())
            val exactHigh = (highFreq * size / effectiveRate)
                .coerceIn(exactLow, (half - 1).toFloat())
            val lowBin = floor(exactLow).toInt().coerceIn(1, half - 1)
            val highBin = floor(exactHigh).toInt().coerceIn(lowBin, half - 1)
            bandLowBins[band] = lowBin
            bandHighBins[band] = highBin
            bandLowRatios[band] = (exactLow - lowBin).coerceIn(0.0f, 1.0f)
            bandHighRatios[band] = (exactHigh - highBin).coerceIn(0.0f, 1.0f)
            val subBassExtraDb = if (centerFreq < 45.0f) {
                -12.0f * (45.0f - centerFreq) / 20.0f
            } else {
                0.0f
            }
            bandWeightDb[band] = 0.32f * aWeightingDb(centerFreq) + subBassExtraDb
        }

        val binHz = effectiveRate.toFloat() / size.toFloat()
        for (bin in 1 until half) {
            val freq = bin * binHz
            if (freq < 20.0f || freq > ANALYSIS_LOW_PASS_HZ) continue
            val subBassExtraDb = if (freq < 40.0f) {
                -12.0f * (40.0f - freq) / 15.0f
            } else {
                0.0f
            }
            val weightDb = 0.40f * aWeightingDb(freq) + subBassExtraDb
            binEnergyWeights[bin] = 10.0.pow((weightDb / 10.0f).toDouble()).toFloat()
        }
    }

    private fun syncRuntimePreferencesIfNeeded() {
        if ((prefSyncCounter++ and 0x03) != 0) return
        val desiredFftSize = runCatching {
            sanitizeFftSize(AppPreferences.UI.AudioMotion.fftSize)
        }.getOrDefault(DEFAULT_FFT_SIZE)
        if (desiredFftSize != currentFftSize) {
            configureFftSize(desiredFftSize)
        }
        fftSmoothing = runCatching {
            AppPreferences.UI.AudioMotion.smoothing.coerceIn(0.0f, 0.95f)
        }.getOrDefault(DEFAULT_FFT_SMOOTHING)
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

        syncRuntimePreferencesIfNeeded()

        if (sampleRate != sourceSampleRate) {
            sourceSampleRate = sampleRate
            val targetRate = if (sampleRate <= ANALYSIS_SAMPLE_RATE) sampleRate else ANALYSIS_SAMPLE_RATE
            if (targetRate != analysisSampleRate) {
                analysisSampleRate = targetRate
                configureFftSize(currentFftSize)
            }
            val cutoff = min(ANALYSIS_LOW_PASS_HZ, targetRate * 0.44f)
            lowPassAlpha = (1.0 - exp((-2.0 * PI * cutoff / sampleRate.toDouble()))).toFloat()
            resamplePhase = 0.0
            prevLowPassMono = 0.0f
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

        val minWarmupFrames = min(currentFftSize, DEFAULT_FFT_SIZE)
        if (validFrames < minWarmupFrames) {
            smoothed.fill(0.0f)
            lastTargets.fill(0.0f)
            lastInputRms = 0.0f
            lastPcmSeconds = clockSeconds()
            copyOutput(output)
            return true
        }

        val nowSeconds = clockSeconds()
        val deltaSeconds = nextDeltaSeconds()
        val minFftInterval = when (currentFftSize) {
            32768 -> 0.028
            16384 -> 0.016
            else -> 0.0
        }
        val shouldRunFft = minFftInterval <= 0.0 ||
            lastFftRunSeconds <= 0.0 ||
            (nowSeconds - lastFftRunSeconds) >= minFftInterval

        val perceptualRms = if (shouldRunFft) {
            lastFftRunSeconds = nowSeconds
            val rms = transform(scratchTargets, deltaSeconds)
            lastInputRms = rms
            scratchTargets.copyInto(lastTargets)
            rms
        } else {
            lastTargets.copyInto(scratchTargets)
            lastInputRms
        }
        lastPcmSeconds = nowSeconds
        updateSmoothedBands(scratchTargets, perceptualRms, deltaSeconds, breatheWhenSilent = true)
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
        smoothedFftMag.fill(0.0f)
        webAudioSmoothedMag.fill(0.0f)
        AudioMotionRawFftBridge.latestSnapshot = null
        writeIndex = 0
        validFrames = 0
        sourceSampleRate = 0
        analysisSampleRate = ANALYSIS_SAMPLE_RATE
        lowPassAlpha = 1.0f
        resamplePhase = 0.0
        prevLowPassMono = 0.0f
        lowPassMono = 0.0f
        lastAnalyzeSeconds = 0.0
        lastPcmSeconds = 0.0
        lastFftRunSeconds = 0.0
        prefSyncCounter = 0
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
        // <= 48kHz（如 44.1kHz / 48kHz）零重采样原样直通，彻底消除零阶保持重采样产生的高频伪噪声泄漏
        if (srcRate <= ANALYSIS_SAMPLE_RATE) {
            ring[writeIndex] = safeMono
            writeIndex = (writeIndex + 1) and (MAX_FFT_SIZE - 1)
            if (validFrames < MAX_FFT_SIZE) validFrames++
            return
        }
        // > 48kHz Hi-Res 音频采用低通 + 线性插值降采样至 48kHz
        prevLowPassMono = lowPassMono
        lowPassMono += lowPassAlpha * (safeMono - lowPassMono)
        val step = ANALYSIS_SAMPLE_RATE.toDouble() / srcRate.toDouble()
        resamplePhase += step
        while (resamplePhase >= 1.0) {
            resamplePhase -= 1.0
            val frac = (1.0 - resamplePhase / step).coerceIn(0.0, 1.0).toFloat()
            val sample = prevLowPassMono + (lowPassMono - prevLowPassMono) * frac
            ring[writeIndex] = sample
            writeIndex = (writeIndex + 1) and (MAX_FFT_SIZE - 1)
            if (validFrames < MAX_FFT_SIZE) validFrames++
        }
    }

    private fun interpolateMag(bin: Int, ratio: Float): Float {
        val current = smoothedFftMag[bin]
        return if (bin < currentHalfFft - 1 && ratio > 0.0f) {
            current + (smoothedFftMag[bin + 1] - current) * ratio
        } else {
            current
        }
    }

    private fun transform(targetBands: FloatArray, deltaSeconds: Float): Float {
        val fftSize = currentFftSize
        val halfFft = currentHalfFft
        val usableFrames = min(validFrames, fftSize)
        var mean = 0.0
        val start = (writeIndex - usableFrames + MAX_FFT_SIZE) and (MAX_FFT_SIZE - 1)
        for (i in 0 until usableFrames) {
            mean += ring[(start + i) and (MAX_FFT_SIZE - 1)]
        }
        val dc = if (usableFrames > 0) (mean / usableFrames).toFloat() else 0.0f

        val zeroPadding = fftSize - usableFrames
        for (i in 0 until fftSize) {
            val value = if (i >= zeroPadding) {
                val validIndex = i - zeroPadding
                ring[(start + validIndex) and (MAX_FFT_SIZE - 1)] - dc
            } else {
                0.0f
            }
            val rev = bitReverse[i]
            fftReal[rev] = value * hann[i]
            fftImag[rev] = 0.0f
        }

        fftRadix2()

        // Blackman 窗相干增益为 0.42（Hann 为 0.50），补偿 0.50/0.42 保持 dBFS 标定一致
        val magnitudeScale = (4.0f * (0.50f / 0.42f)) / fftSize.toFloat()
        // 参照 Web Audio AnalyserNode / audioMotion 的帧率无关频域指数平滑（0.00~0.95 全范围有效）
        val clampedFftSmooth = fftSmoothing.coerceIn(0.0f, 0.95f)
        val fftRetention = if (clampedFftSmooth <= 0.001f) {
            0.0f
        } else {
            clampedFftSmooth.toDouble()
                .pow((deltaSeconds * 60.0f).toDouble())
                .toFloat()
                .coerceIn(0.0f, 0.985f)
        }
        // 低/中平滑度时保持极速起音卡点；高平滑度 (>0.70) 时渐进柔和起音，使滑块全程差异明显
        val attackRatio = if (clampedFftSmooth <= 0.70f) {
            0.25f
        } else {
            0.25f + ((clampedFftSmooth - 0.70f) / 0.25f) * 0.55f
        }
        val fftAttackRetention = (fftRetention * attackRatio).coerceIn(0.0f, 0.90f)
        val fftReleaseInject = 1.0f - fftRetention
        val fftAttackInject = 1.0f - fftAttackRetention

        val publishRawAudioMotion = AudioMotionRawFftBridge.active
        val rawDbOut: ByteArray?
        val rawFloatDbOut: FloatArray?
        if (publishRawAudioMotion) {
            if (useRawDbBufA) {
                rawDbOut = rawDbBufA
                rawFloatDbOut = rawFloatDbBufA
            } else {
                rawDbOut = rawDbBufB
                rawFloatDbOut = rawFloatDbBufB
            }
            useRawDbBufA = !useRawDbBufA
        } else {
            rawDbOut = null
            rawFloatDbOut = null
        }
        // 1:1 对齐 W3C Web Audio AnalyserNode（Chromium RealtimeAnalyser.cpp）：
        // 1. Blackman 窗 + 实数 FFT 后幅值按 1 / fftSize 归一化（audioMotion 默认 -85..-25 dB 正是为此标定）；
        // 2. 采用标准对称一阶指数平滑：smooth = s * prev + (1 - s) * mag（以 60Hz 帧率做时间无关换算），
        //    去除此前非对称 Attack=0.12 带来的瞬态尖刺与底噪抬升，恢复 PC 浏览器端干净有规律的人声与节奏起伏。
        val webAudioInvN = 1.0f / fftSize.toFloat()
        val webAudioRet = fftRetention
        val webAudioInj = 1.0f - webAudioRet

        if (rawDbOut != null) {
            rawDbOut[0] = 0
            rawFloatDbOut?.set(0, -128.0f)
        }

        var weightedPowerSum = 0.0
        for (bin in 1 until halfFft) {
            val rawBinHypot = hypot(fftReal[bin], fftImag[bin])
            val rawMag = rawBinHypot * magnitudeScale
            val prevMag = smoothedFftMag[bin]
            val smoothMag = if (rawMag > prevMag) {
                prevMag * fftAttackRetention + rawMag * fftAttackInject
            } else {
                prevMag * fftRetention + rawMag * fftReleaseInject
            }
            smoothedFftMag[bin] = smoothMag

            if (rawDbOut != null) {
                val waMag = rawBinHypot * webAudioInvN
                val waPrev = webAudioSmoothedMag[bin]
                val waSmooth = waPrev * webAudioRet + waMag * webAudioInj
                webAudioSmoothedMag[bin] = waSmooth
                val waDb = if (waSmooth < 1.5e-5f) {
                    -128.0f
                } else {
                    20.0f * log10(waSmooth)
                }
                rawFloatDbOut?.set(bin, waDb)
                // 0.5 dB 精度量化至 u8（-128.0 dB ~ -0.5 dB），供 WebView Base64 传输
                val q = ((waDb + 128.0f) * 2.0f).toInt().coerceIn(0, 255)
                rawDbOut[bin] = q.toByte()
            }

            val weight = binEnergyWeights[bin]
            if (weight > 0.0f) {
                weightedPowerSum += (smoothMag * smoothMag).toDouble() * weight.toDouble()
            }
        }
        if (rawDbOut != null) {
            AudioMotionRawFftBridge.latestSnapshot = AudioMotionRawFftBridge.RawFftSnapshot(
                quantizedDb = rawDbOut,
                binCount = halfFft,
                fftSize = fftSize,
                sampleRate = analysisSampleRate,
                sequence = ++rawFftSequence,
                floatDb = rawFloatDbOut,
            )
        }
        val perceptualRms = sqrt(weightedPowerSum / 3.0).toFloat()

        // 亚 bin 线性插值聚合：低频少 bin 保持峰值锐度，中高频多 bin 提高 RMS 权重避免安静歌曲残响虚高
        val dbSpan = SPECTRUM_CEILING_DB - NOISE_FLOOR_DB
        for (band in 0 until BAND_COUNT) {
            val lowBin = bandLowBins[band]
            val highBin = bandHighBins[band]
            val loMag = interpolateMag(lowBin, bandLowRatios[band])
            val hiMag = interpolateMag(highBin, bandHighRatios[band])
            var peakMag = max(loMag, hiMag)
            var energy = loMag * loMag + hiMag * hiMag
            var count = 2
            for (bin in (lowBin + 1) until highBin) {
                val mag = smoothedFftMag[bin]
                if (mag > peakMag) peakMag = mag
                energy += mag * mag
                count++
            }
            val rmsMag = sqrt(energy / count)
            // 保持 audioMotion 风格峰值敏锐度，仅在超宽频段做轻微 RMS 平衡
            val peakWeight = (0.82f / (1.0f + (count - 2) * 0.025f)).coerceIn(0.45f, 0.82f)
            val magnitude = peakMag * peakWeight + rmsMag * (1.0f - peakWeight)
            val db = 20.0f * log10(max(magnitude, 1.0e-9f)) + bandWeightDb[band]
            // 纯线性 dB 归一（不做额外 pow 压制），交由显示层按 audioMotion 官方 _normalizedB 1:1 映射
            targetBands[band] = ((db - NOISE_FLOOR_DB) / dbSpan).coerceIn(0.0f, 1.0f)
        }
        return perceptualRms
    }

    private fun fftRadix2() {
        val fftSize = currentFftSize
        var length = 2
        while (length <= fftSize) {
            val half = length ushr 1
            val step = fftSize / length
            var base = 0
            while (base < fftSize) {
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
        val attackAlpha = (1.0 - exp((-BAND_ATTACK_RATE * deltaSeconds).toDouble())).toFloat()
        val releaseAlpha = (1.0 - exp((-BAND_RELEASE_RATE * deltaSeconds).toDouble())).toFloat()

        val inputDb = 20.0f * log10(max(inputRms, 1.0e-7f))
        val energyTarget = ((inputDb - ENERGY_FLOOR_DB) / (ENERGY_CEILING_DB - ENERGY_FLOOR_DB))
            .coerceIn(0.0f, 1.0f)
        val energyRate = if (energyTarget > energyEnvelope) ENERGY_ATTACK_RATE else ENERGY_RELEASE_RATE
        val energyAlpha = (1.0 - exp((-energyRate * deltaSeconds).toDouble())).toFloat()
        energyEnvelope += (energyTarget - energyEnvelope) * energyAlpha

        val energyScale = energyEnvelope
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
            val alpha = if (target > current) attackAlpha else releaseAlpha
            val next = current + (target - current) * alpha
            smoothed[band] = if (next < 0.0005f && target <= 0.0005f) 0.0f else next.coerceIn(0.0f, 1.0f)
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
