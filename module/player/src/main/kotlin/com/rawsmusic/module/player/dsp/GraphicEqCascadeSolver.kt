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
 * 图形均衡器声学求解器（对齐 Poweramp 听感的核心 DSP 控制算法）：
 *
 * 1. 自适应比例 Q（Proportional-Q）：
 *    低频段（<= 160Hz）大幅提升时适度收紧 Q 值，减少裙边能量溢入 180~350Hz 浑浊区，
 *    提升鼓点瞬态弹性与收放速度；高频空气感频段（>= 8kHz）略放宽 Q 值，保持开阔自然。
 * 2. 级联重叠补偿（Iterative Cascade Overlap Compensation）：
 *    传统串联 RBJ Peak Biquad 在相邻频段同向拉升时会产生 +2~3.5dB 的重叠隆起并抬高相邻零增益频段，
 *    导致低频浑浊发闷。通过 6 轮阻尼 Gauss-Seidel 迭代，使真实级联频响精准贴合用户目标曲线，
 *    同时把未被提升的中低频浑浊区（如 250Hz）拉回干净的 0dB 基线。
 * 3. 真实合成峰值自动防削波（Auto Headroom）：
 *    在 20Hz..20kHz 对数频点与中心频点上评估真实级联峰值，通过 [resolvePeqHeadroom] 自动下发
 *    安全前置衰减，避免低频大动态顶入后端 Safety Limiter 造成压限泵浦与听感发闷。
 */
internal object GraphicEqCascadeSolver {
    private const val SAMPLE_RATE_DEFAULT = 48000f
    private const val CURVE_POINTS = 128
    private const val SOLVER_ITERATIONS = 6
    private const val SOLVER_DAMPING = 0.78f
    private const val ACTIVE_TARGET_EPSILON = 0.05f
    private const val ENABLE_GAIN_EPSILON = 0.08f
    private const val MAX_SOLVED_GAIN_DB = 15f
    private const val ZERO_BAND_MIN_COMP_DB = -3.0f
    private const val ZERO_BAND_MAX_COMP_DB = 2.0f

    // 温和自动余量参数：避免传统 -peak-1dB 全量扣减导致整体音量骤降，且绝不抵消用户手动 Preamp
    private const val SOFT_HEADROOM_KNEE_DB = 3.0f
    private const val SOFT_HEADROOM_RATIO = 0.35f
    private const val SOFT_HEADROOM_MAX_REDUCTION_DB = 2.5f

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

        val solvedGains = safeTargets.copyOf()
        repeat(SOLVER_ITERATIONS) {
            for (i in 0 until bandCount) {
                val centerFreq = frequencies[i]
                var actualDb = 0f
                for (j in 0 until bandCount) {
                    val g = solvedGains[j]
                    if (abs(g) < 0.01f) continue
                    actualDb += calcPeakMagnitudeDb(
                        centerFreq = frequencies[j],
                        q = qValues[j],
                        gainDb = g,
                        evalFreq = centerFreq,
                        sampleRate = sr,
                    )
                }
                val error = safeTargets[i] - actualDb
                val updated = solvedGains[i] + error * SOLVER_DAMPING
                solvedGains[i] = if (abs(safeTargets[i]) >= ACTIVE_TARGET_EPSILON) {
                    updated.coerceIn(-MAX_SOLVED_GAIN_DB, MAX_SOLVED_GAIN_DB)
                } else {
                    // 对用户置零的频段仅做温和的串扰抑制，消除低频裙边溢入中低频浑浊区
                    updated.coerceIn(ZERO_BAND_MIN_COMP_DB, ZERO_BAND_MAX_COMP_DB)
                }
            }
        }

        val solvedBands = List(bandCount) { i ->
            val gain = solvedGains[i]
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
     * 图形均衡器温和余量策略：
     * - 滤波器峰值 <= 3.0dB 时不做任何衰减，保持完整响度；
     * - 仅对超出 3.0dB 的部分做 35% 轻度补偿（封顶 2.5dB），配合后端默认开启的 AutoPeakLimiter
     *   保留低频瞬态弹性而不压暗中频音量；
     * - 始终完整叠加用户的 [requestedPreampDb]，确保手动 Preamp 滑块 1:1 灵敏生效，不会被锁死。
     */
    internal fun resolveGraphicEqHeadroom(
        requestedPreampDb: Float,
        filterPeakDb: Float,
    ): PeqHeadroomDecision {
        val requested = sanitizePeqPreamp(requestedPreampDb)
        val peak = if (filterPeakDb.isFinite()) filterPeakDb.coerceAtLeast(0f) else 0f
        val excess = (peak - SOFT_HEADROOM_KNEE_DB).coerceAtLeast(0f)
        val reduction = (excess * SOFT_HEADROOM_RATIO).coerceAtMost(SOFT_HEADROOM_MAX_REDUCTION_DB)
        val effective = sanitizePeqPreamp(requested - reduction)
        return PeqHeadroomDecision(
            requestedPreampDb = requested,
            filterPeakDb = peak,
            requestedOutputPeakDb = requested + peak,
            reductionDb = (requested - effective).coerceAtLeast(0f),
            effectivePreampDb = effective,
        )
    }

    /**
     * 计算自适应比例 Q 值：
     * - 小幅微调时保持较宽 Q 值，听感顺滑自然；
     * - 大幅增益时适度收紧 Q 值（模拟硬件 Proportional-Q），提高分离度与瞬态弹性；
     * - 低频段略微收紧以防止能量外溢至 180~350Hz 浑浊区，超高频略微放宽以增强空气感。
     */
    internal fun computeAdaptiveQ(
        baseQ: Float,
        frequency: Float,
        targetGainDb: Float,
    ): Float {
        val gainRatio = (abs(targetGainDb) / 12f).coerceIn(0f, 1f)
        val proportionalScale = 1f + gainRatio * 0.35f
        val bandScale = when {
            frequency <= 70f -> 1.08f
            frequency <= 160f -> 1.14f
            frequency <= 320f -> 1.06f
            frequency >= 8000f -> 0.92f
            else -> 1.0f
        }
        return (baseQ * proportionalScale * bandScale).coerceIn(0.6f, 6.0f)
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
