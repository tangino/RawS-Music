package com.rawsmusic.module.player.dsp

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.tanh

/**
 * 64-bit / 32-bit 浮点 Look-ahead 透明双阶段自动压限器（接管旧版无前瞻硬压限器）：
 *
 * 1. 3 ms 短前瞻缓冲（Look-ahead）+ O(1) 单调递减队列峰值窗口：
 *    提前 3 ms 预判鼓点前沿并平滑下压增益，既杜绝削波破音，又保留瞬态圆润清晰度。
 * 2. 柔和软拐点（Soft-Knee 2.4 dB）+ -0.3 dBFS 天花板：
 *    -1.5 dBFS 以下 100% 无损直通；接近满幅柔和过渡，留出 0.3 dB 防止 DAC 间采样削波（ISP）。
 * 3. 双阶段节目自适应释放（Dual-Stage Program-Dependent Release）：
 *    - 短促鼓点尖峰走快速释放（38 ms），鼓点过后迅速弹回，绝不把人声和中高频拖暗；
 *    - 持续大动态过载由慢速包络（35 ms 启动 / 180 ms 释放）稳住底盘，避免低频泵浦抽搐。
 */
internal object TransparentLookaheadLimiter {

    private const val MAX_CHANNELS = 8
    private const val LOOKAHEAD_SEC = 0.003
    private const val CEILING_DB = -0.3
    private const val CEILING_LINEAR = 0.9660508789898134 // 10^(-0.3/20)
    private const val KNEE_WIDTH_DB = 2.4
    private const val KNEE_HALF_DB = KNEE_WIDTH_DB * 0.5
    private const val KNEE_START_DB = CEILING_DB - KNEE_HALF_DB // -1.5 dBFS
    private const val KNEE_END_DB = CEILING_DB + KNEE_HALF_DB   // +0.9 dBFS

    private const val FAST_ATTACK_MS = 1.2
    private const val FAST_RELEASE_MS = 38.0
    private const val SLOW_ATTACK_MS = 35.0
    private const val SLOW_RELEASE_MS = 180.0
    private const val MIN_LIN = 1.0e-12

    @Volatile
    private var enabled: Boolean = false

    @Volatile
    private var pendingReset: Boolean = false

    @Volatile
    private var currentGrDb: Float = 0f

    private var activeSampleRate: Int = 0
    private var activeChannels: Int = 0
    private var lookaheadFrames: Int = 144

    // 环形延迟线（交错存储，大小 = lookaheadFrames * activeChannels）
    private var delayLine: DoubleArray = DoubleArray(0)
    private var delayWritePos: Int = 0

    // O(1) 单调递减队列，用于实时维护 lookaheadFrames 窗口内的最大帧峰值
    private var dequeFrames: LongArray = LongArray(0)
    private var dequePeaks: DoubleArray = DoubleArray(0)
    private var dequeHead: Int = 0
    private var dequeTail: Int = 0
    private var dequeCap: Int = 0
    private var frameCounter: Long = 0L

    // 双阶段对数域包络状态（单位 dB，<= 0.0）
    private var fastEnvDb: Double = 0.0
    private var slowEnvDb: Double = 0.0

    // 指数平滑系数
    private var fastAttackCoeff: Double = 0.0
    private var fastReleaseCoeff: Double = 0.0
    private var slowAttackCoeff: Double = 0.0
    private var slowReleaseCoeff: Double = 0.0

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
        val dLine = delayLine
        var writePos = delayWritePos
        var fEnv = fastEnvDb
        var sEnv = slowEnvDb
        var maxGrThisBlock = 0.0

        for (f in 0 until frames) {
            val base = f * channels
            var framePeak = 0.0
            for (ch in 0 until chCount) {
                val raw = samples[base + ch]
                val safe = if (raw.isFinite()) raw else 0.0
                val a = abs(safe)
                if (a > framePeak) framePeak = a
            }

            // 推入前瞻峰值窗口，获取未来 lookahead 窗口内的最大峰值
            val windowPeak = pushWindowPeak(framePeak, la)
            val targetGrDb = computeTargetGrDb(windowPeak)

            // 快速瞬态包络（处理短促鼓点，鼓点过后快速释放不拖累人声）
            fEnv = if (targetGrDb < fEnv) {
                targetGrDb + fastAttackCoeff * (fEnv - targetGrDb)
            } else {
                targetGrDb + fastReleaseCoeff * (fEnv - targetGrDb)
            }

            // 慢速底盘包络（仅持续过载时平滑下沉，防止低频泵浦）
            sEnv = if (targetGrDb < sEnv) {
                targetGrDb + slowAttackCoeff * (sEnv - targetGrDb)
            } else {
                targetGrDb + slowReleaseCoeff * (sEnv - targetGrDb)
            }

            val appliedGrDb = min(fEnv, sEnv)
            if (-appliedGrDb > maxGrThisBlock) maxGrThisBlock = -appliedGrDb
            val gainLinear = if (appliedGrDb < -0.001) {
                10.0.pow(appliedGrDb / 20.0)
            } else {
                1.0
            }

            val ringOffset = writePos * chCount
            for (ch in 0 until chCount) {
                val delayed = dLine[ringOffset + ch]
                val incoming = samples[base + ch]
                dLine[ringOffset + ch] = if (incoming.isFinite()) incoming else 0.0
                samples[base + ch] = softSafetyClamp(delayed * gainLinear)
            }
            writePos++
            if (writePos >= la) writePos = 0
        }

        delayWritePos = writePos
        fastEnvDb = if (fEnv.isFinite() && abs(fEnv) > 1e-9) fEnv else 0.0
        slowEnvDb = if (sEnv.isFinite() && abs(sEnv) > 1e-9) sEnv else 0.0
        currentGrDb = maxGrThisBlock.toFloat().coerceIn(0f, 36f)
    }

    fun processFloat(samples: FloatArray, sampleCount: Int, channels: Int, sampleRate: Int) {
        if (!enabled || sampleCount <= 0 || channels <= 0 || sampleRate <= 0) return
        val chCount = channels.coerceAtMost(MAX_CHANNELS)
        prepareForAudioThread(sampleRate, chCount)

        val frames = sampleCount / channels
        val la = lookaheadFrames
        val dLine = delayLine
        var writePos = delayWritePos
        var fEnv = fastEnvDb
        var sEnv = slowEnvDb
        var maxGrThisBlock = 0.0

        for (f in 0 until frames) {
            val base = f * channels
            var framePeak = 0.0
            for (ch in 0 until chCount) {
                val raw = samples[base + ch]
                val safe = if (raw.isFinite()) raw.toDouble() else 0.0
                val a = abs(safe)
                if (a > framePeak) framePeak = a
            }

            val windowPeak = pushWindowPeak(framePeak, la)
            val targetGrDb = computeTargetGrDb(windowPeak)

            fEnv = if (targetGrDb < fEnv) {
                targetGrDb + fastAttackCoeff * (fEnv - targetGrDb)
            } else {
                targetGrDb + fastReleaseCoeff * (fEnv - targetGrDb)
            }

            sEnv = if (targetGrDb < sEnv) {
                targetGrDb + slowAttackCoeff * (sEnv - targetGrDb)
            } else {
                targetGrDb + slowReleaseCoeff * (sEnv - targetGrDb)
            }

            val appliedGrDb = min(fEnv, sEnv)
            if (-appliedGrDb > maxGrThisBlock) maxGrThisBlock = -appliedGrDb
            val gainLinear = if (appliedGrDb < -0.001) {
                10.0.pow(appliedGrDb / 20.0)
            } else {
                1.0
            }

            val ringOffset = writePos * chCount
            for (ch in 0 until chCount) {
                val delayed = dLine[ringOffset + ch]
                val incoming = samples[base + ch]
                dLine[ringOffset + ch] = if (incoming.isFinite()) incoming.toDouble() else 0.0
                samples[base + ch] = softSafetyClamp(delayed * gainLinear).toFloat()
            }
            writePos++
            if (writePos >= la) writePos = 0
        }

        delayWritePos = writePos
        fastEnvDb = if (fEnv.isFinite() && abs(fEnv) > 1e-9) fEnv else 0.0
        slowEnvDb = if (sEnv.isFinite() && abs(sEnv) > 1e-9) sEnv else 0.0
        currentGrDb = maxGrThisBlock.toFloat().coerceIn(0f, 36f)
    }

    /** 计算软拐点目标衰减量（<= 0.0 dB）。 */
    private fun computeTargetGrDb(peakLinear: Double): Double {
        if (peakLinear <= MIN_LIN) return 0.0
        val peakDb = 20.0 * log10(peakLinear)
        if (peakDb <= KNEE_START_DB) return 0.0
        if (peakDb >= KNEE_END_DB) return CEILING_DB - peakDb
        val over = peakDb - KNEE_START_DB
        return -(over * over) / (2.0 * KNEE_WIDTH_DB)
    }

    /** 仅对极端未预料残余尖峰做柔和 tanh 封顶，平时 <= -0.3 dBFS 100% 线性无损直通。 */
    private fun softSafetyClamp(sample: Double): Double {
        val a = abs(sample)
        if (a <= CEILING_LINEAR) return sample
        val headroom = 1.0 - CEILING_LINEAR // ~0.03395
        val excess = a - CEILING_LINEAR
        val limited = CEILING_LINEAR + headroom * tanh(excess / headroom)
        return if (sample >= 0.0) limited else -limited
    }

    /** O(1) 单调递减队列维护 lookahead 滑动窗口内的最大峰值。 */
    private fun pushWindowPeak(peak: Double, windowLen: Int): Double {
        val idx = frameCounter++
        val minValidIdx = idx - windowLen + 1L
        val cap = dequeCap

        while (dequeHead != dequeTail && dequeFrames[dequeHead] < minValidIdx) {
            dequeHead++
            if (dequeHead == cap) dequeHead = 0
        }

        while (dequeHead != dequeTail) {
            val lastPos = if (dequeTail == 0) cap - 1 else dequeTail - 1
            if (dequePeaks[lastPos] <= peak) {
                dequeTail = lastPos
            } else {
                break
            }
        }

        dequeFrames[dequeTail] = idx
        dequePeaks[dequeTail] = peak
        dequeTail++
        if (dequeTail == cap) dequeTail = 0

        return dequePeaks[dequeHead]
    }

    private fun prepareForAudioThread(sampleRate: Int, channels: Int) {
        if (!pendingReset && sampleRate == activeSampleRate && channels == activeChannels && delayLine.isNotEmpty()) {
            return
        }
        val safeSr = sampleRate.coerceAtLeast(8000)
        val la = (safeSr * LOOKAHEAD_SEC).roundToInt().coerceIn(16, 1024)
        activeSampleRate = safeSr
        activeChannels = channels
        lookaheadFrames = la

        val neededDelay = la * channels
        if (delayLine.size != neededDelay) {
            delayLine = DoubleArray(neededDelay)
        } else {
            delayLine.fill(0.0)
        }
        delayWritePos = 0

        val neededCap = la + 2
        if (dequeCap != neededCap) {
            dequeCap = neededCap
            dequeFrames = LongArray(neededCap)
            dequePeaks = DoubleArray(neededCap)
        }
        dequeHead = 0
        dequeTail = 0
        frameCounter = 0L

        fastEnvDb = 0.0
        slowEnvDb = 0.0
        fastAttackCoeff = timeConstantCoeff(FAST_ATTACK_MS, safeSr)
        fastReleaseCoeff = timeConstantCoeff(FAST_RELEASE_MS, safeSr)
        slowAttackCoeff = timeConstantCoeff(SLOW_ATTACK_MS, safeSr)
        slowReleaseCoeff = timeConstantCoeff(SLOW_RELEASE_MS, safeSr)
        pendingReset = false
    }

    private fun timeConstantCoeff(timeMs: Double, sampleRate: Int): Double {
        val samples = max(1.0, timeMs * sampleRate / 1000.0)
        return exp(-1.0 / samples)
    }
}
