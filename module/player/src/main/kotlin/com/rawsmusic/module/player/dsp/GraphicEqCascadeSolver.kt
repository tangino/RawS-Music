package com.rawsmusic.module.player.dsp

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 图形均衡器单个频段经过声学优化后的原生滤波器参数。
 */
internal data class SolvedGraphicEqBand(
    val index: Int,
    val frequency: Float,
    val gainDB: Float,
    val q: Float,
    val enabled: Boolean,
)

/**
 * 图形均衡器整体求解结果，包含每段解耦后的滤波器参数与自动防削波余量决策。
 */
internal data class GraphicEqSolveResult(
    val bands: List<SolvedGraphicEqBand>,
    val filterPeakDb: Float,
    val headroomDecision: PeqHeadroomDecision,
)

/**
 * 图形均衡器声学求解器（按 Poweramp 实测频响与动态特征对齐）：
 *
 * 1. 经典平滑级联（Natural Octave Cascade）：
 *    相邻同向增益频段（如 31 / 62 / 125Hz）自然平滑叠加，不再做反叠加解耦削峰，
 *    也不对零增益频段强行倒扣，确保低频能量与厚实包围感与 Poweramp 10 段 GEQ 一致。
 * 2. 恒定倍频程平滑 Q 值：
 *    以 1 倍频程常数 Q 为基准，低频与超高频略微放宽以增强衔接顺滑度与空气感。
 * 3. 零静态压暗（1:1 透传用户 Preamp）：
 *    防削波保护交由后端自动压限器（AutoPeakLimiter）与 DVC 硬件余量承担，
 *    不再在 GEQ 前端静态扣除负 Preamp，彻底避免开 EQ 后中高频变暗、动态变扁。
 */
internal object GraphicEqCascadeSolver {
    private const val SAMPLE_RATE_DEFAULT = 48000f
    private const val CURVE_POINTS = 128
    private const val ACTIVE_TARGET_EPSILON = 0.05f
    private const val ENABLE_GAIN_EPSILON = 0.05f

    private val evaluationFrequencies: FloatArray = FloatArray(CURVE_POINTS) { index ->
        val minLog = ln(20.0)
        val maxLog = ln(20000.0)
        val ratio = index.toDouble() / (CURVE_POINTS - 1).toDouble()
        kotlin.math.exp(minLog + ratio * (maxLog - minLog)).toFloat()
    }

    fun solve(
        frequencies: FloatArray,
        targetGains: List<Float>,
        requestedPreampDb: Float,
        sampleRate: Float = SAMPLE_RATE_DEFAULT,
    ): GraphicEqSolveResult {
        val bandCount = minOf(frequencies.size, targetGains.size)
        if (bandCount <= 0) {
            val headroom = resolvePeqHeadroom(requestedPreampDb = requestedPreampDb, filterPeakDb = 0f)
            return GraphicEqSolveResult(
                bands = emptyList(),
                filterPeakDb = 0f,
                headroomDecision = headroom,
            )
        }

        val safeTargets = FloatArray(bandCount) { i ->
            val raw = targetGains[i]
            if (raw.isFinite()) raw.coerceIn(-12f, 12f) else 0f
        }

        val hasAnyTarget = safeTargets.any { abs(it) >= ACTIVE_TARGET_EPSILON }
        if (!hasAnyTarget) {
            val baseQ = PEQFilter.qForGraphicBand(bandCount)
            val flatBands = List(bandCount) { i ->
                SolvedGraphicEqBand(
                    index = i,
                    frequency = frequencies[i],
                    gainDB = 0f,
                    q = baseQ,
                    enabled = false,
                )
            }
            val headroom = resolvePeqHeadroom(requestedPreampDb = requestedPreampDb, filterPeakDb = 0f)
            return GraphicEqSolveResult(
                bands = flatBands,
                filterPeakDb = 0f,
                headroomDecision = headroom,
            )
        }

        val sr = sampleRate.coerceIn(22050f, 384000f)
        val baseQ = PEQFilter.qForGraphicBand(bandCount)
        val qValues = FloatArray(bandCount) { i ->
            computeAdaptiveQ(
                baseQ = baseQ,
                frequency = frequencies[i],
                targetGainDb = safeTargets[i],
            )
        }

        // 经典平滑级联：直接使用用户各段目标增益，零增益段彻底旁路，保留相邻低频自然叠加量感
        val solvedBands = List(bandCount) { i ->
            val gain = safeTargets[i]
            val enabled = abs(gain) >= ENABLE_GAIN_EPSILON
            SolvedGraphicEqBand(
                index = i,
                frequency = frequencies[i],
                gainDB = if (enabled) gain else 0f,
                q = qValues[i],
                enabled = enabled,
            )
        }

        val activeBands = solvedBands.filter { it.enabled }
        val filterPeakDb = computeCompositePeakDb(activeBands, frequencies, sr)
        val headroomDecision = resolveGraphicEqHeadroom(
            requestedPreampDb = requestedPreampDb,
            filterPeakDb = filterPeakDb,
        )

        return GraphicEqSolveResult(
            bands = solvedBands,
            filterPeakDb = filterPeakDb,
            headroomDecision = headroomDecision,
        )
    }

    /**
     * 图形均衡器余量策略（对齐 Poweramp 行为）：
     * - 不再在 GEQ 前端扣除静态负 Preamp（避免开 EQ 后中高频变暗、动态发瘪）；
     * - 1:1 透传用户的 [requestedPreampDb]，峰值削波保护交由后端压限器与 DVC 硬件余量完成。
     */
    internal fun resolveGraphicEqHeadroom(
        requestedPreampDb: Float,
        filterPeakDb: Float,
    ): PeqHeadroomDecision {
        val requested = sanitizePeqPreamp(requestedPreampDb)
        val peak = if (filterPeakDb.isFinite()) filterPeakDb.coerceAtLeast(0f) else 0f
        return PeqHeadroomDecision(
            requestedPreampDb = requested,
            filterPeakDb = peak,
            requestedOutputPeakDb = requested + peak,
            reductionDb = 0f,
            effectivePreampDb = requested,
        )
    }

    /**
     * 计算恒定倍频程平滑 Q 值（依据 pa_low_geq.wav vs raws_low_geq.wav 实测频响对齐）：
     * - 低频与 125–200 Hz 过渡带适当放宽 Q 值（10 段等效 Q ≈ 1.02~1.10），消除相邻频段间的 -3 dB 凹谷；
     * - 中频与超高频适度放宽（等效 Q ≈ 1.13~1.22），补平 1.6k/2.5k/5k 过渡带并保持开阔空气感。
     */
    internal fun computeAdaptiveQ(
        baseQ: Float,
        frequency: Float,
        targetGainDb: Float,
    ): Float {
        val bandScale = when {
            frequency <= 160f -> 0.72f
            frequency <= 300f -> 0.78f
            frequency >= 8000f -> 0.80f
            else -> 0.86f
        }
        return (baseQ * bandScale).coerceIn(0.6f, 6.0f)
    }

    private fun computeCompositePeakDb(
        activeBands: List<SolvedGraphicEqBand>,
        centerFrequencies: FloatArray,
        sampleRate: Float,
    ): Float {
        if (activeBands.isEmpty()) return 0f

        var peakDb = 0f
        for (freq in evaluationFrequencies) {
            val total = evaluateCompositeMagnitudeDb(activeBands, freq, sampleRate)
            if (total > peakDb) peakDb = total
        }
        for (freq in centerFrequencies) {
            val total = evaluateCompositeMagnitudeDb(activeBands, freq, sampleRate)
            if (total > peakDb) peakDb = total
        }
        return max(0f, peakDb)
    }

    internal fun evaluateCompositeMagnitudeDb(
        bands: List<SolvedGraphicEqBand>,
        evalFreq: Float,
        sampleRate: Float = SAMPLE_RATE_DEFAULT,
    ): Float {
        var totalDb = 0f
        for (band in bands) {
            if (!band.enabled) continue
            totalDb += calcPeakMagnitudeDb(
                centerFreq = band.frequency,
                q = band.q,
                gainDb = band.gainDB,
                evalFreq = evalFreq,
                sampleRate = sampleRate,
            )
        }
        return totalDb
    }

    /**
     * 与原生 `BiQuad::setPEQ_RBJ` + `BiQuad::calcMagnitude` 完全一致的复数频响计算。
     */
    internal fun calcPeakMagnitudeDb(
        centerFreq: Float,
        q: Float,
        gainDb: Float,
        evalFreq: Float,
        sampleRate: Float = SAMPLE_RATE_DEFAULT,
    ): Float {
        if (abs(gainDb) < 1e-5f) return 0f
        val a = 10.0.pow(gainDb / 40.0)
        val w0 = (2.0 * PI * centerFreq / sampleRate).coerceIn(1e-8, 3.0013)
        val sinW0 = sin(w0)
        val cosW0 = cos(w0)
        val alpha = sinW0 / (2.0 * q.coerceAtLeast(1e-5f))

        val b0 = 1.0 + alpha * a
        val b1 = -2.0 * cosW0
        val b2 = 1.0 - alpha * a
        val a0 = 1.0 + alpha / a
        val a1 = -2.0 * cosW0
        val a2 = 1.0 - alpha / a

        val nb0 = b0 / a0
        val nb1 = b1 / a0
        val nb2 = b2 / a0
        val na1 = a1 / a0
        val na2 = a2 / a0

        val w = 2.0 * PI * evalFreq / sampleRate
        val cosW = cos(w)
        val sinW = sin(w)
        val cos2W = cos(2.0 * w)
        val sin2W = sin(2.0 * w)

        val numRe = nb0 + nb1 * cosW + nb2 * cos2W
        val numIm = -(nb1 * sinW + nb2 * sin2W)
        val denRe = 1.0 + na1 * cosW + na2 * cos2W
        val denIm = -(na1 * sinW + na2 * sin2W)

        val numMag = sqrt(numRe * numRe + numIm * numIm)
        val denMag = sqrt(denRe * denRe + denIm * denIm)
        if (denMag < 1e-30) return 0f
        return (20.0 * log10(numMag / denMag)).toFloat()
    }
}
