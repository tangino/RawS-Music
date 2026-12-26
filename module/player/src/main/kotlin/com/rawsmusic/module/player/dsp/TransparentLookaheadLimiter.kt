package com.rawsmusic.module.player.dsp

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.tanh

/**
 * 64-bit / 32-bit 浮点双频段互补分频 Look-ahead 透明压限器：
 *
 * 解决重低音叠加时「宽带压限器一开就把整首歌和人声拖暗」的根本矛盾：
 * 1. **180 Hz 互补分频（Low + High = Original，零相位失真相加）**：
 *    - Low 频段（< 180 Hz）独立做 3 ms 前瞻峰值压限，稳稳压住过量超低音，绝不发炸；
 *    - High 频段（≥ 180 Hz，含全部人声与中高频细节）独立监测包络，**完全不被低频鼓点拽暗**。
 * 2. **最终相加安全锁（-0.3 dBFS）**：
 *    两段重新相加后仅对极端偶发叠峰做柔和 tanh 软封顶，保证零数字削波破音。
 * 3. **双阶段节目自适应释放**：
 *    快速释放迅速弹回瞬态，慢速释放稳住持续过载底盘，既清亮浑厚又干净耐听。
 */
internal object TransparentLookaheadLimiter {

    private const val MAX_CHANNELS = 8
    private const val LOOKAHEAD_SEC = 0.003
    private const val SPLIT_FREQ_HZ = 180.0
    private const val CEILING_DB = -0.3
    private const val CEILING_LINEAR = 0.9660508789898134 // 10^(-0.3/20)
    private const val LOW_BAND_CEILING_DB = -0.3 // 对齐最终天花板，释放 P90~P99 强鼓点动态，拉宽低音纵向空间
    private const val LOW_KNEE_WIDTH_DB = 3.0 // 适度放宽低频软拐点，避免超低音下潜硬折产生奇次谐波沙沙声
    private const val HIGH_BAND_CEILING_DB = -1.0
    private const val SUM_BAND_CEILING_DB = -0.3 // 减少总线双重挤压，同时阻挡叠加峰值撞击 tanh 产生毛刺
    private const val KNEE_WIDTH_DB = 4.0 // 高频与总线保持更圆润的软拐点，显著降低奇次谐波毛刺
    private const val MIN_LIN = 1.0e-12

    private const val LOW_ATTACK_MS = 2.5 // 仍在前瞻 3ms 窗口内，平滑压住峰值避免急拉毛刺
    private const val LOW_RELEASE_MS = 115.0 // 覆盖 20~40Hz 超低音多个完整周期，彻底消除半周包络纹波引发的沙沙声
    private const val HIGH_ATTACK_MS = 2.0
    private const val HIGH_RELEASE_MS = 65.0 // 消除高频齿音快速抽动带来的粗糙毛刺感
    private const val SUM_ATTACK_MS = 1.5
    private const val SUM_RELEASE_MS = 95.0 // 避免总线在超低音周期内抽动产生调制失真

    @Volatile
    private var enabled: Boolean = false

    @Volatile
    private var pendingReset: Boolean = false

    @Volatile
    private var currentGrDb: Float = 0f

    private var activeSampleRate: Int = 0
    private var activeChannels: Int = 0
    private var lookaheadFrames: Int = 144

    // 一阶低通互补分频系数：low = lp(x), high = x - low，相加恒等于原信号
    private var splitLpCoeff: Double = 0.0
    private val splitLowState = DoubleArray(MAX_CHANNELS)

    // 低频与高频各自独立的环形延迟线（交错存储）
    private var lowDelayLine: DoubleArray = DoubleArray(0)
    private var highDelayLine: DoubleArray = DoubleArray(0)
    private var delayWritePos: Int = 0

    // O(1) 单调递减队列：独立维护 low / high 两个频段的 lookahead 最大峰值
    private var lowDequeFrames: LongArray = LongArray(0)
    private var lowDequePeaks: DoubleArray = DoubleArray(0)
    private var lowHead: Int = 0
    private var lowTail: Int = 0

    private var highDequeFrames: LongArray = LongArray(0)
    private var highDequePeaks: DoubleArray = DoubleArray(0)
    private var highHead: Int = 0
    private var highTail: Int = 0

    // 合并总线前瞻单调队列：在两段相加前用平滑增益控制总峰值，避免频繁撞进 tanh 软削波产生毛刺
    private var sumDequeFrames: LongArray = LongArray(0)
    private var sumDequePeaks: DoubleArray = DoubleArray(0)
    private var sumHead: Int = 0
    private var sumTail: Int = 0

    private var dequeCap: Int = 0
    private var frameCounter: Long = 0L

    // 音频线程复用临时数组（零 GC 分配）
    private val scratchLow = DoubleArray(MAX_CHANNELS)
    private val scratchHigh = DoubleArray(MAX_CHANNELS)

    // 独立对数域包络（单位 dB，<= 0.0）
    private var lowEnvDb: Double = 0.0
    private var highEnvDb: Double = 0.0
    private var sumEnvDb: Double = 0.0

    private var lowAttackCoeff: Double = 0.0
    private var lowReleaseCoeff: Double = 0.0
    private var highAttackCoeff: Double = 0.0
    private var highReleaseCoeff: Double = 0.0
    private var sumAttackCoeff: Double = 0.0
    private var sumReleaseCoeff: Double = 0.0

    fun isActive(): Boolean = enabled

    fun setEnabled(enabled: Boolean) {
        val wasEnabled = this.enabled
        this.enabled = enabled
        if (wasEnabled != enabled) {
            pendingReset = true
            if (!enabled) {
                currentGrDb = 0f
            }
        }
    }

    fun resetState() {
        pendingReset = true
        currentGrDb = 0f
    }

    fun currentGainReductionDb(): Float = if (enabled) currentGrDb else 0f

    fun processDouble(samples: DoubleArray, sampleCount: Int, channels: Int, sampleRate: Int) {
        if (!enabled || sampleCount <= 0 || channels <= 0 || sampleRate <= 0) return
        val chCount = channels.coerceAtMost(MAX_CHANNELS)
        prepareForAudioThread(sampleRate, chCount)

        val frames = sampleCount / channels
        val la = lookaheadFrames
        val lLine = lowDelayLine
        val hLine = highDelayLine
        val lpA = splitLpCoeff
        val tmpLow = scratchLow
        val tmpHigh = scratchHigh
        var writePos = delayWritePos
        var lEnv = lowEnvDb
        var hEnv = highEnvDb
        var sEnv = sumEnvDb
        var maxGrThisBlock = 0.0

        for (f in 0 until frames) {
            val base = f * channels
            val idx = frameCounter++
            val minValidIdx = idx - la + 1L
            var lowPeak = 0.0
            var highPeak = 0.0
            var sumPeak = 0.0

            for (ch in 0 until chCount) {
                val raw = samples[base + ch]
                val safe = if (raw.isFinite()) raw else 0.0
                val lp = splitLowState[ch] + lpA * (safe - splitLowState[ch])
                val cleanLp = if (lp.isFinite() && abs(lp) > 1e-24) lp else 0.0
                splitLowState[ch] = cleanLp
                val hp = safe - cleanLp
                tmpLow[ch] = cleanLp
                tmpHigh[ch] = hp
                val al = abs(cleanLp)
                val ah = abs(hp)
                val aSum = abs(safe)
                if (al > lowPeak) lowPeak = al
                if (ah > highPeak) highPeak = ah
                if (aSum > sumPeak) sumPeak = aSum
            }

            val lowWinPeak = pushLowPeak(idx, minValidIdx, lowPeak)
            val highWinPeak = pushHighPeak(idx, minValidIdx, highPeak)
            val sumWinPeak = pushSumPeak(idx, minValidIdx, sumPeak)

            val targetLowGr = computeTargetGrDb(lowWinPeak, LOW_BAND_CEILING_DB, LOW_KNEE_WIDTH_DB)
            val targetHighGr = computeTargetGrDb(highWinPeak, HIGH_BAND_CEILING_DB, KNEE_WIDTH_DB)

            lEnv = if (targetLowGr < lEnv) {
                targetLowGr + lowAttackCoeff * (lEnv - targetLowGr)
            } else {
                targetLowGr + lowReleaseCoeff * (lEnv - targetLowGr)
            }
            hEnv = if (targetHighGr < hEnv) {
                targetHighGr + highAttackCoeff * (hEnv - targetHighGr)
            } else {
                targetHighGr + highReleaseCoeff * (hEnv - targetHighGr)
            }

            val gLow = if (lEnv < -0.001) 10.0.pow(lEnv / 20.0) else 1.0
            val gHigh = if (hEnv < -0.001) 10.0.pow(hEnv / 20.0) else 1.0
            // 同步补齐 64-bit 路径的总线前瞻包络，防止叠加峰值直接撞击 tanh 产生沙沙声
            val estCombinedPeak = min(sumWinPeak, lowWinPeak * gLow + highWinPeak * gHigh)
            val targetSumGr = computeTargetGrDb(estCombinedPeak, SUM_BAND_CEILING_DB, KNEE_WIDTH_DB)
            sEnv = if (targetSumGr < sEnv) {
                targetSumGr + sumAttackCoeff * (sEnv - targetSumGr)
            } else {
                targetSumGr + sumReleaseCoeff * (sEnv - targetSumGr)
            }
            val gSum = if (sEnv < -0.001) 10.0.pow(sEnv / 20.0) else 1.0

            val reportGr = max(-sEnv, max(-lEnv, -hEnv))
            if (reportGr > maxGrThisBlock) maxGrThisBlock = reportGr

            val ringOffset = writePos * chCount
            for (ch in 0 until chCount) {
                val outL = lLine[ringOffset + ch]
                val outH = hLine[ringOffset + ch]
                lLine[ringOffset + ch] = tmpLow[ch]
                hLine[ringOffset + ch] = tmpHigh[ch]
                samples[base + ch] = softSafetyClamp((outL * gLow + outH * gHigh) * gSum)
            }
            writePos++
            if (writePos >= la) writePos = 0
        }

        delayWritePos = writePos
        lowEnvDb = if (lEnv.isFinite() && abs(lEnv) > 1e-9) lEnv else 0.0
        highEnvDb = if (hEnv.isFinite() && abs(hEnv) > 1e-9) hEnv else 0.0
        sumEnvDb = if (sEnv.isFinite() && abs(sEnv) > 1e-9) sEnv else 0.0
        currentGrDb = maxGrThisBlock.toFloat().coerceIn(0f, 36f)
    }

    fun processFloat(samples: FloatArray, sampleCount: Int, channels: Int, sampleRate: Int) {
        if (!enabled || sampleCount <= 0 || channels <= 0 || sampleRate <= 0) return
        val chCount = channels.coerceAtMost(MAX_CHANNELS)
        prepareForAudioThread(sampleRate, chCount)

        val frames = sampleCount / channels
        val la = lookaheadFrames
        val lLine = lowDelayLine
        val hLine = highDelayLine
        val lpA = splitLpCoeff
        var writePos = delayWritePos
        var lEnv = lowEnvDb
        var hEnv = highEnvDb
        var sEnv = sumEnvDb
        var maxGrThisBlock = 0.0
        val tmpLow = scratchLow
        val tmpHigh = scratchHigh

        for (f in 0 until frames) {
            val base = f * channels
            val idx = frameCounter++
            val minValidIdx = idx - la + 1L
            var lowPeak = 0.0
            var highPeak = 0.0
            var sumPeak = 0.0

            for (ch in 0 until chCount) {
                val raw = samples[base + ch]
                val safe = if (raw.isFinite()) raw.toDouble() else 0.0
                val lp = splitLowState[ch] + lpA * (safe - splitLowState[ch])
                val cleanLp = if (lp.isFinite() && abs(lp) > 1e-24) lp else 0.0
                splitLowState[ch] = cleanLp
                val hp = safe - cleanLp
                tmpLow[ch] = cleanLp
                tmpHigh[ch] = hp
                val al = abs(cleanLp)
                val ah = abs(hp)
                val aSum = abs(safe)
                if (al > lowPeak) lowPeak = al
                if (ah > highPeak) highPeak = ah
                if (aSum > sumPeak) sumPeak = aSum
            }

            val lowWinPeak = pushLowPeak(idx, minValidIdx, lowPeak)
            val highWinPeak = pushHighPeak(idx, minValidIdx, highPeak)
            val sumWinPeak = pushSumPeak(idx, minValidIdx, sumPeak)

            val targetLowGr = computeTargetGrDb(lowWinPeak, LOW_BAND_CEILING_DB, LOW_KNEE_WIDTH_DB)
            val targetHighGr = computeTargetGrDb(highWinPeak, HIGH_BAND_CEILING_DB, KNEE_WIDTH_DB)

            lEnv = if (targetLowGr < lEnv) {
                targetLowGr + lowAttackCoeff * (lEnv - targetLowGr)
            } else {
                targetLowGr + lowReleaseCoeff * (lEnv - targetLowGr)
            }
            hEnv = if (targetHighGr < hEnv) {
                targetHighGr + highAttackCoeff * (hEnv - targetHighGr)
            } else {
                targetHighGr + highReleaseCoeff * (hEnv - targetHighGr)
            }

            val gLow = if (lEnv < -0.001) 10.0.pow(lEnv / 20.0) else 1.0
            val gHigh = if (hEnv < -0.001) 10.0.pow(hEnv / 20.0) else 1.0
            // 结合当前两段各自增益估算合并后的最坏前瞻峰值，提前用线性包络平滑拉回，避免撞击 tanh 产生谐波毛刺
            val estCombinedPeak = min(sumWinPeak, lowWinPeak * gLow + highWinPeak * gHigh)
            val targetSumGr = computeTargetGrDb(estCombinedPeak, SUM_BAND_CEILING_DB, KNEE_WIDTH_DB)
            sEnv = if (targetSumGr < sEnv) {
                targetSumGr + sumAttackCoeff * (sEnv - targetSumGr)
            } else {
                targetSumGr + sumReleaseCoeff * (sEnv - targetSumGr)
            }
            val gSum = if (sEnv < -0.001) 10.0.pow(sEnv / 20.0) else 1.0

            val reportGr = max(-sEnv, max(-lEnv, -hEnv))
            if (reportGr > maxGrThisBlock) maxGrThisBlock = reportGr

            val ringOffset = writePos * chCount
            for (ch in 0 until chCount) {
                val outL = lLine[ringOffset + ch]
                val outH = hLine[ringOffset + ch]
                lLine[ringOffset + ch] = tmpLow[ch]
                hLine[ringOffset + ch] = tmpHigh[ch]
                samples[base + ch] = softSafetyClamp((outL * gLow + outH * gHigh) * gSum).toFloat()
            }
            writePos++
            if (writePos >= la) writePos = 0
        }

        delayWritePos = writePos
        lowEnvDb = if (lEnv.isFinite() && abs(lEnv) > 1e-9) lEnv else 0.0
        highEnvDb = if (hEnv.isFinite() && abs(hEnv) > 1e-9) hEnv else 0.0
        sumEnvDb = if (sEnv.isFinite() && abs(sEnv) > 1e-9) sEnv else 0.0
        currentGrDb = maxGrThisBlock.toFloat().coerceIn(0f, 36f)
    }

    private fun computeTargetGrDb(peakLinear: Double, ceilingDb: Double, kneeWidthDb: Double): Double {
        if (peakLinear <= MIN_LIN) return 0.0
        val peakDb = 20.0 * log10(peakLinear)
        val kneeHalfDb = kneeWidthDb * 0.5
        val kneeStart = ceilingDb - kneeHalfDb
        val kneeEnd = ceilingDb + kneeHalfDb
        if (peakDb <= kneeStart) return 0.0
        if (peakDb >= kneeEnd) return ceilingDb - peakDb
        val over = peakDb - kneeStart
        return -(over * over) / (2.0 * kneeWidthDb)
    }

    private fun softSafetyClamp(sample: Double): Double {
        val a = abs(sample)
        if (a <= CEILING_LINEAR) return sample
        val headroom = 1.0 - CEILING_LINEAR
        val excess = a - CEILING_LINEAR
        val limited = CEILING_LINEAR + headroom * tanh(excess / headroom)
        return if (sample >= 0.0) limited else -limited
    }

    private fun pushLowPeak(idx: Long, minValidIdx: Long, peak: Double): Double {
        val cap = dequeCap
        while (lowHead != lowTail && lowDequeFrames[lowHead] < minValidIdx) {
            lowHead++
            if (lowHead == cap) lowHead = 0
        }
        while (lowHead != lowTail) {
            val lastPos = if (lowTail == 0) cap - 1 else lowTail - 1
            if (lowDequePeaks[lastPos] <= peak) lowTail = lastPos else break
        }
        lowDequeFrames[lowTail] = idx
        lowDequePeaks[lowTail] = peak
        lowTail++
        if (lowTail == cap) lowTail = 0
        return lowDequePeaks[lowHead]
    }

    private fun pushHighPeak(idx: Long, minValidIdx: Long, peak: Double): Double {
        val cap = dequeCap
        while (highHead != highTail && highDequeFrames[highHead] < minValidIdx) {
            highHead++
            if (highHead == cap) highHead = 0
        }
        while (highHead != highTail) {
            val lastPos = if (highTail == 0) cap - 1 else highTail - 1
            if (highDequePeaks[lastPos] <= peak) highTail = lastPos else break
        }
        highDequeFrames[highTail] = idx
        highDequePeaks[highTail] = peak
        highTail++
        if (highTail == cap) highTail = 0
        return highDequePeaks[highHead]
    }

    private fun pushSumPeak(idx: Long, minValidIdx: Long, peak: Double): Double {
        val cap = dequeCap
        while (sumHead != sumTail && sumDequeFrames[sumHead] < minValidIdx) {
            sumHead++
            if (sumHead == cap) sumHead = 0
        }
        while (sumHead != sumTail) {
            val lastPos = if (sumTail == 0) cap - 1 else sumTail - 1
            if (sumDequePeaks[lastPos] <= peak) sumTail = lastPos else break
        }
        sumDequeFrames[sumTail] = idx
        sumDequePeaks[sumTail] = peak
        sumTail++
        if (sumTail == cap) sumTail = 0
        return sumDequePeaks[sumHead]
    }

    private fun prepareForAudioThread(sampleRate: Int, channels: Int) {
        if (!pendingReset && sampleRate == activeSampleRate && channels == activeChannels && lowDelayLine.isNotEmpty()) {
            return
        }
        val safeSr = sampleRate.coerceAtLeast(8000)
        val la = (safeSr * LOOKAHEAD_SEC).roundToInt().coerceIn(16, 1024)
        activeSampleRate = safeSr
        activeChannels = channels
        lookaheadFrames = la

        splitLpCoeff = (1.0 - exp(-2.0 * PI * SPLIT_FREQ_HZ / safeSr.toDouble())).coerceIn(0.001, 0.5)
        splitLowState.fill(0.0)

        val neededDelay = la * channels
        if (lowDelayLine.size != neededDelay) {
            lowDelayLine = DoubleArray(neededDelay)
            highDelayLine = DoubleArray(neededDelay)
        } else {
            lowDelayLine.fill(0.0)
            highDelayLine.fill(0.0)
        }
        delayWritePos = 0

        val neededCap = la + 2
        if (dequeCap != neededCap) {
            dequeCap = neededCap
            lowDequeFrames = LongArray(neededCap)
            lowDequePeaks = DoubleArray(neededCap)
            highDequeFrames = LongArray(neededCap)
            highDequePeaks = DoubleArray(neededCap)
            sumDequeFrames = LongArray(neededCap)
            sumDequePeaks = DoubleArray(neededCap)
        }
        lowHead = 0
        lowTail = 0
        highHead = 0
        highTail = 0
        sumHead = 0
        sumTail = 0
        frameCounter = 0L

        lowEnvDb = 0.0
        highEnvDb = 0.0
        sumEnvDb = 0.0
        lowAttackCoeff = timeConstantCoeff(LOW_ATTACK_MS, safeSr)
        lowReleaseCoeff = timeConstantCoeff(LOW_RELEASE_MS, safeSr)
        highAttackCoeff = timeConstantCoeff(HIGH_ATTACK_MS, safeSr)
        highReleaseCoeff = timeConstantCoeff(HIGH_RELEASE_MS, safeSr)
        sumAttackCoeff = timeConstantCoeff(SUM_ATTACK_MS, safeSr)
        sumReleaseCoeff = timeConstantCoeff(SUM_RELEASE_MS, safeSr)
        pendingReset = false
    }

    private fun timeConstantCoeff(timeMs: Double, sampleRate: Int): Double {
        val samples = max(1.0, timeMs * sampleRate / 1000.0)
        return exp(-1.0 / samples)
    }
}
