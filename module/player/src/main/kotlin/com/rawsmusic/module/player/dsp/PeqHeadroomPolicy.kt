package com.rawsmusic.module.player.dsp

const val PEQ_MIN_PREAMP_DB = -96f
const val PEQ_MAX_PREAMP_DB = 12f

internal const val PEQ_AUTO_HEADROOM_MARGIN_DB = 1.0f
internal const val PEQ_AUTO_HEADROOM_TRIGGER_DB = 0.05f

fun sanitizePeqPreamp(value: Float): Float = if (value.isFinite()) {
    value.coerceIn(PEQ_MIN_PREAMP_DB, PEQ_MAX_PREAMP_DB)
} else {
    0f
}

internal data class PeqHeadroomDecision(
    val requestedPreampDb: Float,
    val filterPeakDb: Float,
    val requestedOutputPeakDb: Float,
    val reductionDb: Float,
    val effectivePreampDb: Float,
)

/**
 * 参量均衡器余量策略（与图形均衡器及 Poweramp 对齐）：
 * - 1:1 透传用户设置的 [requestedPreampDb]（保留 AutoEq 导入自带的负 Preamp），
 *   不再在 PEQ 前端强行扣除静态负增益把频响曲线压在 0 dB 以下；
 * - 峰值防削波由 DVC/DSP 入口前置余量与后端自动压限器承担。
 */
internal fun resolvePeqHeadroom(
    requestedPreampDb: Float,
    filterPeakDb: Float,
    @Suppress("UNUSED_PARAMETER") marginDb: Float = PEQ_AUTO_HEADROOM_MARGIN_DB,
    @Suppress("UNUSED_PARAMETER") triggerDb: Float = PEQ_AUTO_HEADROOM_TRIGGER_DB,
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
