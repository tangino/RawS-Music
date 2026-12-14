package com.rawsmusic.core.common.spectrum

import java.util.concurrent.atomic.AtomicInteger

/**
 * 轻量无锁桥接：将音频分析线程算出的 W3C Web Audio AnalyserNode 标准原始 dBFS FFT
 * （512 ~ 16384 个真实频点，0.5 dB 量化精度）直接推送给全屏频谱渲染引擎
 * （官方 `audioMotion-analyzer.js` WebView 与安卓原生 1:1 Canvas 引擎共用同一份数据）。
 *
 * 使用引用计数管理活跃状态，仅在至少有一个视图订阅时发布快照，关闭后零额外开销。
 */
object AudioMotionRawFftBridge {
    class RawFftSnapshot(
        val quantizedDb: ByteArray,
        val binCount: Int,
        val fftSize: Int,
        val sampleRate: Int,
        val sequence: Long,
        /** 连续 32-bit 浮点 dBFS 频谱（供同进程 Android 原生 Canvas 引擎直读，彻底消除 0.5 dB 量化台阶感）。 */
        val floatDb: FloatArray? = null,
    )

    private val subscriberCount = AtomicInteger(0)

    val active: Boolean
        get() = subscriberCount.get() > 0

    @Volatile
    var latestSnapshot: RawFftSnapshot? = null

    fun acquire() {
        subscriberCount.incrementAndGet()
    }

    fun release() {
        val remaining = subscriberCount.decrementAndGet()
        if (remaining <= 0) {
            subscriberCount.set(0)
            latestSnapshot = null
        }
    }
}
