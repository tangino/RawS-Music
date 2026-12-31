package com.rawsmusic.core.ui.widget.player

import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint as AndroidPaint
import android.graphics.Path as AndroidPath
import android.graphics.Shader
import androidx.annotation.StringRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.rawsmusic.core.common.spectrum.AudioMotionRawFftBridge
import com.rawsmusic.core.ui.R
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

private const val SOURCE_MIN_FREQ_HZ = 16.0
private const val SOURCE_MAX_FREQ_HZ = 22000.0
private val SOURCE_LOG_MIN = log2(SOURCE_MIN_FREQ_HZ)
private val SOURCE_LOG_SPAN = log2(SOURCE_MAX_FREQ_HZ) - SOURCE_LOG_MIN

/** 1:1 对应 `audiomotion.app` 的 Frequency Range 最低/最高频率官方选项列表。 */
val AUDIOMOTION_MIN_FREQ_OPTIONS: List<Int> = listOf(16, 20, 25, 30, 40, 50, 60, 100, 250, 500, 1000, 2000)
val AUDIOMOTION_MAX_FREQ_OPTIONS: List<Int> = listOf(1000, 2000, 4000, 8000, 12000, 16000, 20000, 22000)
val AUDIOMOTION_FFT_SIZE_OPTIONS: List<Pair<Int, String>> = listOf(
    1024 to "1k",
    2048 to "2k",
    4096 to "4k",
    8192 to "8k",
    16384 to "16k",
    32768 to "32k",
)

fun formatAudioMotionFreqLabel(freqHz: Int): String =
    if (freqHz >= 1000) "${freqHz / 1000}kHz" else "${freqHz}Hz"

/** 参照 audioMotion-analyzer.js 的 C 音八度频率标尺（Log 模式）。 */
private val AUDIOMOTION_SCALE_X_LOG_LABELS: List<Pair<Float, String>> = listOf(
    16.352f to "16",
    32.703f to "32",
    65.406f to "65",
    130.813f to "130",
    261.626f to "261",
    523.251f to "523",
    1046.502f to "1k",
    2093.005f to "2k",
    4186.009f to "4.1k",
    8372.018f to "8.3k",
    16744.036f to "16.7k",
)

/** 参照 audioMotion-analyzer.js 第 1652-1658 行的非对数频率标尺（Bark / Mel / Linear）。 */
private val AUDIOMOTION_SCALE_X_STANDARD_LABELS: List<Pair<Float, String>> = listOf(
    16f to "16",
    31.5f to "31",
    63f to "63",
    125f to "125",
    250f to "250",
    500f to "500",
    1000f to "1k",
    2000f to "2k",
    4000f to "4k",
    6000f to "6k",
    8000f to "8k",
    10000f to "10k",
    12000f to "12k",
    14000f to "14k",
    16000f to "16k",
    18000f to "18k",
    20000f to "20k",
    22000f to "22k",
)

/**
 * 1:1 对应 `audiomotion.app` 的 Frequency Scale：Bark / Linear / Log / Mel。
 * 正/反变换公式直接对照 `audioMotion-analyzer.js` 第 1447-1456 行与第 2475-2486 行。
 */
enum class AudioMotionFrequencyScale(
    val value: Int,
    val displayName: String,
) {
    Bark(0, "Bark"),
    Linear(1, "Linear"),
    Log(2, "Log"),
    Mel(3, "Mel");

    fun forward(freqHz: Double): Double {
        val f = freqHz.coerceAtLeast(1.0)
        return when (this) {
            Log -> log2(f)
            Bark -> (26.81 * f) / (1960.0 + f) - 0.53
            Mel -> log2(1.0 + f / 700.0)
            Linear -> f
        }
    }

    fun inverse(scaled: Double): Double = when (this) {
        Log -> 2.0.pow(scaled)
        Bark -> {
            val denom = (26.81 / (scaled + 0.53)) - 1.0
            if (denom <= 1e-6) SOURCE_MAX_FREQ_HZ else (1960.0 / denom)
        }
        Mel -> 700.0 * (2.0.pow(scaled) - 1.0)
        Linear -> scaled
    }.coerceIn(SOURCE_MIN_FREQ_HZ, SOURCE_MAX_FREQ_HZ)

    companion object {
        fun from(value: Int): AudioMotionFrequencyScale =
            entries.firstOrNull { it.value == value } ?: Log
    }
}

/**
 * 1:1 对应 `audiomotion.app` 的三大显示样式：Bars / FFT / Graph。
 */
enum class AudioMotionDrawMode(
    val value: Int,
    @param:StringRes val titleRes: Int,
) {
    Bars(0, R.string.audiomotion_mode_bars),
    Fft(1, R.string.audiomotion_mode_fft),
    Graph(2, R.string.audiomotion_mode_graph);

    companion object {
        fun from(value: Int): AudioMotionDrawMode =
            entries.firstOrNull { it.value == value } ?: Bars
    }
}

/**
 * 1:1 对应 `audiomotion.app` 的 Bar Color Mode：Gradient / Index / Level。
 */
enum class AudioMotionBarColorMode(
    val value: Int,
    @param:StringRes val titleRes: Int,
) {
    Gradient(0, R.string.audiomotion_bar_color_gradient),
    Index(1, R.string.audiomotion_bar_color_index),
    Level(2, R.string.audiomotion_bar_color_level);

    companion object {
        fun from(value: Int): AudioMotionBarColorMode =
            entries.firstOrNull { it.value == value } ?: Gradient
    }
}

/**
 * 1:1 对应 `audiomotion.app` 的灵敏度预设（默认 Medium）。
 * - Low:    { min: -70,  max: -20, boost: 1.0 }
 * - Medium: { min: -85,  max: -25, boost: 1.6 }
 * - High:   { min: -100, max: -30, boost: 2.4 }
 */
enum class AudioMotionSensitivity(
    val value: Int,
    @param:StringRes val titleRes: Int,
) {
    Low(0, R.string.audiomotion_sensitivity_low),
    Medium(1, R.string.audiomotion_sensitivity_medium),
    High(2, R.string.audiomotion_sensitivity_high);

    companion object {
        fun from(value: Int): AudioMotionSensitivity =
            entries.firstOrNull { it.value == value } ?: Medium
    }
}

/**
 * 1:1 复刻 `hvianna/audioMotion.js`（`audiomotion.app`）全部 17 套官方 Gradients 精确色板，
 * 并附带「跟随封面」选项。
 */
enum class AudioMotionGradient(
    val id: String,
    val displayName: String,
    val isHorizontal: Boolean,
    val colors: List<Color>,
    val stops: List<Float>? = null,
    /** Level 模式对应的电平阈值（由高到低，对应 audioMotion-analyzer colorStops.level）。 */
    val levelThresholds: List<Float>? = null,
) {
    Apple(
        id = "apple",
        displayName = "Apple ][",
        isHorizontal = false,
        colors = listOf(
            Color(0xFF61BB46),
            Color(0xFFFDB827),
            Color(0xFFF5821F),
            Color(0xFFE03A3E),
            Color(0xFF963D97),
            Color(0xFF009DDC),
        ),
        stops = listOf(0.1667f, 0.3333f, 0.50f, 0.6667f, 0.8333f, 1.0f),
    ),
    Aurora(
        id = "aurora",
        displayName = "Aurora",
        isHorizontal = false,
        colors = listOf(
            Color(0xFF00FF00), // hsl(120, 100%, 50%)
            Color(0xFF0066FF), // hsl(216, 100%, 50%)
        ),
        stops = listOf(0.10f, 1.0f),
    ),
    Borealis(
        id = "borealis",
        displayName = "Borealis",
        isHorizontal = false,
        colors = listOf(
            Color(0xFF00FF00), // hsl(120, 100%, 50%)
            Color(0xFF00ADCC), // hsl(189, 100%, 40%)
            Color(0xFF8F29A3), // hsl(290, 60%, 40%)
        ),
        stops = listOf(0.10f, 0.50f, 1.0f),
    ),
    Candy(
        id = "candy",
        displayName = "Candy",
        isHorizontal = false,
        colors = listOf(
            Color(0xFFFFAF7B),
            Color(0xFFD76D77),
            Color(0xFF3A1C71),
        ),
        stops = listOf(0.10f, 0.50f, 1.0f),
    ),
    Classic(
        id = "classic",
        displayName = "Classic",
        isHorizontal = false,
        colors = listOf(
            Color(0xFFFF0000),
            Color(0xFFFFFF00),
            Color(0xFF00FF00),
        ),
        stops = listOf(0.0f, 0.60f, 1.0f),
        levelThresholds = listOf(1.0f, 0.85f, 0.475f),
    ),
    Cool(
        id = "cool",
        displayName = "Cool",
        isHorizontal = false,
        colors = listOf(
            Color(0xFFFFFFFF), // hsl(208, 0%, 100%)
            Color(0xFF005FA8), // hsl(208, 100%, 35%)
        ),
        stops = listOf(0.0f, 1.0f),
    ),
    Dusk(
        id = "dusk",
        displayName = "Dusk",
        isHorizontal = false,
        colors = listOf(
            Color(0xFFFFEA00), // hsl(55, 100%, 50%)
            Color(0xFFFF4400), // hsl(16, 100%, 50%)
        ),
        stops = listOf(0.20f, 1.0f),
    ),
    Miami(
        id = "miami",
        displayName = "Miami",
        isHorizontal = false,
        colors = listOf(
            Color(0xFFFBC606),
            Color(0xFFE0525F),
            Color(0xFFC24E9A),
            Color(0xFF20ADBE),
            Color(0xFF169E5F),
        ),
        stops = listOf(0.024f, 0.283f, 0.462f, 0.794f, 1.0f),
    ),
    Orient(
        id = "orient",
        displayName = "Orient",
        isHorizontal = false,
        colors = listOf(
            Color(0xFFFF0000),
            Color(0xFF660000),
        ),
        stops = listOf(0.10f, 1.0f),
    ),
    Outrun(
        id = "outrun",
        displayName = "Outrun",
        isHorizontal = false,
        colors = listOf(
            Color(0xFFFFDF43),
            Color(0xFFFA5476),
            Color(0xFFC63BF3),
            Color(0xFF8550FF),
            Color(0xFF4A68F7),
            Color(0xFF23D2FF),
        ),
        stops = listOf(0.0f, 0.182f, 0.364f, 0.525f, 0.688f, 1.0f),
    ),
    PacificDream(
        id = "pacific",
        displayName = "Pacific Dream",
        isHorizontal = false,
        colors = listOf(
            Color(0xFF34E89E),
            Color(0xFF0F3443),
        ),
        stops = listOf(0.10f, 1.0f),
    ),
    Prism(
        id = "prism",
        displayName = "Prism",
        isHorizontal = false,
        colors = listOf(
            Color(0xFFAA3355),
            Color(0xFFCC6666),
            Color(0xFFEE9944),
            Color(0xFFEEDD00),
            Color(0xFF99DD55),
            Color(0xFF44DD88),
            Color(0xFF22CCBB),
            Color(0xFF00BBCC),
            Color(0xFF0099CC),
            Color(0xFF3366BB),
        ),
    ),
    Rainbow(
        id = "rainbow",
        displayName = "Rainbow",
        isHorizontal = true,
        colors = listOf(
            Color(0xFF881177),
            Color(0xFFAA3355),
            Color(0xFFCC6666),
            Color(0xFFEE9944),
            Color(0xFFEEDD00),
            Color(0xFF99DD55),
            Color(0xFF44DD88),
            Color(0xFF22CCBB),
            Color(0xFF00BBCC),
            Color(0xFF0099CC),
            Color(0xFF3366BB),
            Color(0xFF663399),
        ),
    ),
    Shahabi(
        id = "shahabi",
        displayName = "Shahabi",
        isHorizontal = false,
        colors = listOf(
            Color(0xFF66FF00),
            Color(0xFFA80077),
        ),
        stops = listOf(0.10f, 1.0f),
    ),
    Summer(
        id = "summer",
        displayName = "Summer",
        isHorizontal = false,
        colors = listOf(
            Color(0xFFFDBB2D),
            Color(0xFF22C1C3),
        ),
        stops = listOf(0.10f, 1.0f),
    ),
    Sunset(
        id = "sunset",
        displayName = "Sunset",
        isHorizontal = false,
        colors = listOf(
            Color(0xFFF56217),
            Color(0xFF0B486B),
        ),
        stops = listOf(0.10f, 1.0f),
    ),
    TieDye(
        id = "tiedye",
        displayName = "Tie Dye",
        isHorizontal = false,
        colors = listOf(
            Color(0xFF0FD1A5),
            Color(0xFF0F9DD1),
            Color(0xFF850DE6),
            Color(0xFFE60DCA),
            Color(0xFFF2B46B),
        ),
        stops = listOf(0.038f, 0.208f, 0.519f, 0.731f, 0.941f),
    ),
    FollowCover(
        id = "follow_cover",
        displayName = "",
        isHorizontal = false,
        colors = listOf(Color.White, Color.White),
    );

    companion object {
        fun fromId(id: String?): AudioMotionGradient =
            entries.firstOrNull { it.id == id } ?: Prism
    }
}

/**
 * 参照 `hvianna/audioMotion-analyzer` 的全屏频谱平滑、灵敏度与物理重力峰值引擎。
 */
internal class AudioMotionFullScreenEngine(private val capacity: Int = 256) {
    val barValues = FloatArray(capacity)
    val peakValues = FloatArray(capacity)
    private val peakHoldRemaining = FloatArray(capacity)
    private val peakFallElapsed = FloatArray(capacity)
    private val spatialScratch = FloatArray(capacity)

    fun reset() {
        barValues.fill(0f)
        peakValues.fill(0f)
        peakHoldRemaining.fill(0f)
        peakFallElapsed.fill(0f)
        spatialScratch.fill(0f)
    }

    // 预计算各柱频率边界表（仅在柱数/频率范围/标尺变化时更新，消除每帧数百次 pow() 运算）
    private var cachedBandCount = -1
    private var cachedMinFreq = -1
    private var cachedMaxFreq = -1
    private var cachedFreqScale: AudioMotionFrequencyScale? = null
    private val cachedFreqLo = DoubleArray(capacity)
    private val cachedFreqHi = DoubleArray(capacity)

    private fun ensureFrequencyTable(
        count: Int,
        minFreqHz: Int,
        maxFreqHz: Int,
        frequencyScale: AudioMotionFrequencyScale,
    ) {
        if (cachedBandCount == count &&
            cachedMinFreq == minFreqHz &&
            cachedMaxFreq == maxFreqHz &&
            cachedFreqScale == frequencyScale
        ) {
            return
        }
        val safeMinFreq = minFreqHz.coerceIn(16, 20000).toDouble()
        val safeMaxFreq = maxFreqHz.coerceIn(safeMinFreq.toInt() + 100, 22000).toDouble()
        val scaleMin = frequencyScale.forward(safeMinFreq)
        val scaleSpan = (frequencyScale.forward(safeMaxFreq) - scaleMin).coerceAtLeast(1e-6)
        for (i in 0 until count) {
            val t0 = i.toDouble() / count.toDouble()
            val t1 = (i + 1).toDouble() / count.toDouble()
            cachedFreqLo[i] = frequencyScale.inverse(scaleMin + t0 * scaleSpan)
            cachedFreqHi[i] = frequencyScale.inverse(scaleMin + t1 * scaleSpan)
        }
        cachedBandCount = count
        cachedMinFreq = minFreqHz
        cachedMaxFreq = maxFreqHz
        cachedFreqScale = frequencyScale
    }

    fun advance(
        dt: Float,
        sourceLevels: FloatArray,
        rawFft: AudioMotionRawFftBridge.RawFftSnapshot?,
        activeCount: Int,
        smoothing: Float,
        sensitivity: AudioMotionSensitivity,
        minFreqHz: Int,
        maxFreqHz: Int,
        frequencyScale: AudioMotionFrequencyScale,
        linearAmplitude: Boolean,
        playing: Boolean,
    ) {
        val count = activeCount.coerceIn(1, capacity)
        val sourceSize = sourceLevels.size
        val hasRawFft = rawFft != null && rawFft.binCount > 2 && rawFft.sampleRate >= 8000 && rawFft.fftSize >= 512

        ensureFrequencyTable(count, minFreqHz, maxFreqHz, frequencyScale)

        val safeSmoothing = smoothing.coerceIn(0f, 0.95f)
        val pauseDecay = 0.62.pow((dt * 60f).toDouble()).toFloat()
        val fallbackRelease = if (safeSmoothing <= 0.001f) 0f else (safeSmoothing * 0.85f).toDouble().pow((dt * 60f).toDouble()).toFloat()
        // 根据用户设置的 smoothing 动态计算平滑阻尼（主/分屏各自独立生效）：
        // - 上升沿保持极速响应（12ms 亚帧插值），起音干脆卡点；
        // - 下降沿严格遵循 smoothing（0.0=极速瞬断，0.70=均衡丝滑，0.95=长尾缓慢回落）。
        val attackBlend = (1.0 - kotlin.math.exp((-dt / 0.012f).toDouble())).toFloat().coerceIn(0.18f, 1f)
        val rawFftReleaseKeep = if (safeSmoothing <= 0.001f) {
            0f
        } else {
            (safeSmoothing * 0.92f).toDouble().pow((dt * 60f).toDouble()).toFloat()
        }

        // 对齐 audioMotion-analyzer.js 默认物理重力峰值（gravity = 3.8, peakHoldTime = 500ms 体感节奏）
        val gravityAccel = 3.8f
        val peakHoldSeconds = 0.28f

        for (i in 0 until count) {
            val target = if (playing) {
                val f0 = cachedFreqLo[i]
                val f1 = cachedFreqHi[i]
                if (hasRawFft) {
                    val db = sampleRawFftDb(rawFft, f0, f1)
                    normalizeRawDb(db, sensitivity, linearAmplitude)
                } else if (sourceSize > 0) {
                    val raw = sampleByFrequencyRange(sourceLevels, f0, f1)
                    applyLevelScaleAndSensitivity(raw, sensitivity, linearAmplitude)
                } else {
                    0f
                }
            } else {
                0f
            }

            val current = barValues[i]
            val updated = when {
                !playing -> current * pauseDecay
                hasRawFft -> {
                    if (target >= current) {
                        current + (target - current) * attackBlend
                    } else {
                        current * rawFftReleaseKeep + target * (1f - rawFftReleaseKeep)
                    }
                }
                target >= current -> target
                else -> current * fallbackRelease + target * (1f - fallbackRelease)
            }
            val cleaned = if (updated < 0.0015f && target <= 0.0015f) 0f else updated.coerceIn(0f, 1f)
            barValues[i] = cleaned

            // audioMotion 物理重力峰值：短促滞留后抛物线重力加速下落
            if (cleaned >= peakValues[i]) {
                peakValues[i] = cleaned
                peakHoldRemaining[i] = peakHoldSeconds
                peakFallElapsed[i] = 0f
            } else if (peakValues[i] > 0f) {
                if (peakHoldRemaining[i] > 0f) {
                    peakHoldRemaining[i] -= dt
                } else {
                    peakFallElapsed[i] += dt
                    val drop = gravityAccel * peakFallElapsed[i] * dt
                    val nextPeak = peakValues[i] - drop
                    peakValues[i] = max(nextPeak, cleaned)
                    if (peakValues[i] < 0.002f) {
                        peakValues[i] = 0f
                        peakFallElapsed[i] = 0f
                    }
                }
            }
        }
    }

    /**
     * 直接从 W3C Web Audio AnalyserNode 标准原始 dBFS FFT 快照聚合 [freqLo, freqHi] 区间 dB 峰值，
     * 1:1 复刻 `audioMotion-analyzer.js` 的分数 bin 插值与频段取峰行为。
     */
    private fun sampleRawFftDb(
        snap: AudioMotionRawFftBridge.RawFftSnapshot,
        freqLo: Double,
        freqHi: Double,
    ): Double {
        val floatBins = snap.floatDb
        val bins = snap.quantizedDb
        val binCount = if (floatBins != null) {
            min(snap.binCount, floatBins.size)
        } else {
            min(snap.binCount, bins.size)
        }
        if (binCount <= 2) return -128.0
        val binHz = snap.sampleRate.toDouble() / snap.fftSize.toDouble()
        if (binHz <= 0.0) return -128.0

        val exactLo = (freqLo / binHz).coerceIn(1.0, (binCount - 1).toDouble())
        val exactHi = (freqHi / binHz).coerceIn(exactLo, (binCount - 1).toDouble())

        fun dbAt(idx: Int): Double = if (floatBins != null) {
            floatBins[idx].toDouble()
        } else {
            -128.0 + (bins[idx].toInt() and 0xFF) * 0.5
        }

        fun interpDb(pos: Double): Double {
            val i0 = floor(pos).toInt().coerceIn(1, binCount - 1)
            val i1 = min(i0 + 1, binCount - 1)
            val frac = pos - i0
            val d0 = dbAt(i0)
            val d1 = dbAt(i1)
            return d0 + (d1 - d0) * frac
        }

        val iLo = floor(exactLo).toInt().coerceIn(1, binCount - 1)
        val iHi = floor(exactHi).toInt().coerceIn(iLo, binCount - 1)
        if (iHi <= iLo) {
            return interpDb((exactLo + exactHi) * 0.5)
        }
        var maxDb = max(interpDb(exactLo), interpDb(exactHi))
        for (b in (iLo + 1)..iHi) {
            val d = dbAt(b)
            if (d > maxDb) maxDb = d
        }
        return maxDb
    }

    /**
     * 严格 1:1 复刻 `audioMotion-analyzer.js` 第 2580-2596 行 `_normalizedB(value)` 与
     * `audiomotion.app` 三档灵敏度预设：
     * - Low:    { min: -70,  max: -20, boost: 1.0 }
     * - Medium: { min: -85,  max: -25, boost: 1.6 }
     * - High:   { min: -100, max: -30, boost: 2.4 }
     */
    private fun normalizeRawDb(
        dB: Double,
        sensitivity: AudioMotionSensitivity,
        linearAmplitude: Boolean,
    ): Float {
        if (!dB.isFinite() || dB <= -127.5) return 0f
        val (minDb, maxDb, boost) = when (sensitivity) {
            AudioMotionSensitivity.Low -> Triple(-70.0, -20.0, 1.0)
            AudioMotionSensitivity.Medium -> Triple(-85.0, -25.0, 1.6)
            AudioMotionSensitivity.High -> Triple(-100.0, -30.0, 2.4)
        }
        if (!linearAmplitude) {
            return ((dB - minDb) / (maxDb - minDb)).toFloat().coerceIn(0f, 1f)
        }
        val maxVal = 10.0.pow(maxDb / 20.0)
        val minVal = 10.0.pow(minDb / 20.0)
        val curVal = 10.0.pow(dB / 20.0).coerceIn(minVal, maxVal)
        val ratio = ((curVal - minVal) / (maxVal - minVal)).coerceIn(0.0, 1.0)
        return ratio.pow(1.0 / boost).toFloat().coerceIn(0f, 1f)
    }

    private fun applyLevelScaleAndSensitivity(
        raw: Float,
        sensitivity: AudioMotionSensitivity,
        linearAmplitude: Boolean,
    ): Float {
        if (raw <= 0.0001f) return 0f
        val dB = -85.0 + raw.coerceIn(0f, 1f).toDouble() * 60.0
        return normalizeRawDb(dB, sensitivity, linearAmplitude)
    }

    private fun sampleByFrequencyRange(source: FloatArray, freqLo: Double, freqHi: Double): Float {
        val n = source.size
        if (n <= 0) return 0f
        val u0 = (((log2(freqLo.coerceIn(SOURCE_MIN_FREQ_HZ, SOURCE_MAX_FREQ_HZ)) - SOURCE_LOG_MIN) / SOURCE_LOG_SPAN) * (n - 1))
            .coerceIn(0.0, (n - 1).toDouble())
        val u1 = (((log2(freqHi.coerceIn(SOURCE_MIN_FREQ_HZ, SOURCE_MAX_FREQ_HZ)) - SOURCE_LOG_MIN) / SOURCE_LOG_SPAN) * (n - 1))
            .coerceIn(u0, (n - 1).toDouble())

        fun interp(u: Double): Float {
            val i0 = floor(u).toInt().coerceIn(0, n - 1)
            val i1 = min(i0 + 1, n - 1)
            val frac = (u - i0).toFloat()
            return (source[i0] + (source[i1] - source[i0]) * frac).coerceIn(0f, 1f)
        }

        val v0 = interp(u0)
        val v1 = interp(u1)
        var peak = max(v0, v1)
        var sumSq = v0 * v0 + v1 * v1
        var samples = 2
        val startIdx = floor(u0).toInt() + 1
        val endIdx = floor(u1).toInt()
        for (k in startIdx..endIdx) {
            if (k in 0 until n) {
                val v = source[k].coerceIn(0f, 1f)
                if (v > peak) peak = v
                sumSq += v * v
                samples++
            }
        }
        val rms = sqrt(sumSq / samples)
        return (peak * 0.68f + rms * 0.32f).coerceIn(0f, 1f)
    }
}

private class FullScreenAudioMotionDrawCache(private val capacity: Int = 240) {
    // 轴对齐矩形/直线类画笔关闭抗锯齿，显著降低低配车机 GPU/CPU 光栅化开销
    val barPaint = AndroidPaint().apply {
        style = AndroidPaint.Style.FILL
    }
    val solidBarPaint = AndroidPaint().apply {
        style = AndroidPaint.Style.FILL
    }
    val reflexPaint = AndroidPaint().apply {
        style = AndroidPaint.Style.FILL
    }
    val solidReflexPaint = AndroidPaint().apply {
        style = AndroidPaint.Style.FILL
    }
    val unlitLedPaint = AndroidPaint().apply {
        style = AndroidPaint.Style.FILL
        color = 0x1A9098A4
    }
    val peakPaint = AndroidPaint().apply {
        style = AndroidPaint.Style.FILL
    }
    val solidPeakPaint = AndroidPaint().apply {
        style = AndroidPaint.Style.FILL
    }
    val strokePaint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
        style = AndroidPaint.Style.STROKE
        strokeCap = AndroidPaint.Cap.ROUND
        strokeJoin = AndroidPaint.Join.ROUND
    }
    val reflexStrokePaint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
        style = AndroidPaint.Style.STROKE
        strokeCap = AndroidPaint.Cap.ROUND
        strokeJoin = AndroidPaint.Join.ROUND
    }
    val baselinePaint = AndroidPaint().apply {
        style = AndroidPaint.Style.STROKE
    }
    val progressGlowPaint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
        style = AndroidPaint.Style.STROKE
        strokeCap = AndroidPaint.Cap.ROUND
    }
    val progressLinePaint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
        style = AndroidPaint.Style.STROKE
        strokeCap = AndroidPaint.Cap.ROUND
    }
    val progressDotPaint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
        style = AndroidPaint.Style.FILL
    }
    val gridLinePaint = AndroidPaint().apply {
        style = AndroidPaint.Style.STROKE
        color = 0x2AFFFFFF
    }
    val scaleLabelPaint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
        textAlign = AndroidPaint.Align.CENTER
        color = 0xAAFFFFFF.toInt()
    }
    val scaleYLeftPaint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
        textAlign = AndroidPaint.Align.LEFT
        color = 0x88FFFFFF.toInt()
    }
    val scaleYRightPaint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
        textAlign = AndroidPaint.Align.RIGHT
        color = 0x88FFFFFF.toInt()
    }
    val scaleTickPaint = AndroidPaint().apply {
        style = AndroidPaint.Style.STROKE
        color = 0x33FFFFFF
    }

    val areaPath = AndroidPath()
    val strokePath = AndroidPath()
    val reflexAreaPath = AndroidPath()
    val reflexStrokePath = AndroidPath()

    private val discreteCapacity: Int = 768
    val pointX = FloatArray(capacity)
    val pointY = FloatArray(capacity)
    val reflexPointY = FloatArray(capacity)
    val peakPointY = FloatArray(capacity)
    val discreteNormX = FloatArray(discreteCapacity)
    var discreteCount: Int = 0
        private set

    // FFT 离散细线批量提交缓冲（含镜像最大 2 倍 × 每线段 4 float），全程零 GC 分配
    val fftLinePts = FloatArray(discreteCapacity * 2 * 4)
    val fftReflPts = FloatArray(discreteCapacity * 2 * 4)
    val fftPeakPts = FloatArray(discreteCapacity * 2 * 4)

    var resolvedArgbs: IntArray = intArrayOf(0xFFFFFFFF.toInt())
        private set
    var resolvedLevels: FloatArray = floatArrayOf(1.0f)
        private set

    private var cachedDiscreteWidth = Float.NaN
    private var cachedDiscreteFftSize = -1
    private var cachedDiscreteMinFreq = -1
    private var cachedDiscreteMaxFreq = -1
    private var cachedDiscreteScale: AudioMotionFrequencyScale? = null
    private var cachedWidth = Float.NaN
    private var cachedTop = Float.NaN
    private var cachedBaseline = Float.NaN
    private var cachedReflexBottom = Float.NaN
    private var cachedGradient: AudioMotionGradient? = null
    private var cachedMode: AudioMotionDrawMode? = null
    private var cachedBrightArgb = 0
    private var cachedAccentArgb = 0

    /**
     * 参照 `audioMotion-analyzer.js` mode 0（Discrete frequencies）：
     * 按当前 `fftSize`（1k..32k @ 48kHz）与 `[minFreq, maxFreq]` + `frequencyScale`
     * 生成离散频点 X 位置，切换 FFT Size 或频率标尺时实时反映疏密变化。
     */
    fun ensureDiscreteLayout(
        widthPx: Float,
        density: Float,
        fftSize: Int,
        minFreqHz: Int,
        maxFreqHz: Int,
        frequencyScale: AudioMotionFrequencyScale,
    ) {
        if (
            cachedDiscreteWidth == widthPx &&
            cachedDiscreteFftSize == fftSize &&
            cachedDiscreteMinFreq == minFreqHz &&
            cachedDiscreteMaxFreq == maxFreqHz &&
            cachedDiscreteScale == frequencyScale &&
            discreteCount > 0
        ) {
            return
        }
        cachedDiscreteWidth = widthPx
        cachedDiscreteFftSize = fftSize
        cachedDiscreteMinFreq = minFreqHz
        cachedDiscreteMaxFreq = maxFreqHz
        cachedDiscreteScale = frequencyScale

        val safeFft = fftSize.coerceIn(1024, 32768)
        val halfFft = safeFft / 2
        val binHz = 48000.0 / safeFft.toDouble()
        val safeMin = minFreqHz.coerceIn(16, 20000).toDouble()
        val safeMax = maxFreqHz.coerceIn(safeMin.toInt() + 100, 22000).toDouble()
        val scaleMin = frequencyScale.forward(safeMin)
        val scaleSpan = (frequencyScale.forward(safeMax) - scaleMin).coerceAtLeast(1e-6)

        // 放宽亚像素最小间距至 1.0dp，消除低配车机与分屏半宽窗口下的重复像素覆盖
        val minSpacingPx = max(1.0f * density, widthPx / (discreteCapacity - 1).coerceAtLeast(1))
        var count = 0
        var lastX = -1000f
        var bin = max(1, floor(safeMin / binHz).toInt())
        while (bin < halfFft && count < discreteCapacity) {
            val freq = bin * binHz
            if (freq > safeMax) break
            if (freq >= safeMin) {
                val normX = ((frequencyScale.forward(freq) - scaleMin) / scaleSpan)
                    .toFloat()
                    .coerceIn(0f, 1f)
                val xPx = normX * widthPx
                if (xPx - lastX >= minSpacingPx) {
                    discreteNormX[count++] = normX
                    lastX = xPx
                }
            }
            bin++
        }
        discreteCount = count.coerceAtLeast(12)
    }

    /**
     * 参照 `audioMotion-analyzer.js` 第 2096-2106 行 `setBarColor(value, barIndex)`：
     * - Index 模式：`colorStops[barIndex % colorCount]`
     * - Level 模式：找到满足 `value <= item.level` 的最后一个色阶（由高电平到低电平排布）
     */
    fun resolveDiscreteBarArgb(
        colorMode: AudioMotionBarColorMode,
        value: Float,
        barIndex: Int,
    ): Int {
        val argbs = resolvedArgbs
        if (argbs.isEmpty()) return 0xFFFFFFFF.toInt()
        return when (colorMode) {
            AudioMotionBarColorMode.Index -> {
                argbs[barIndex % argbs.size]
            }
            AudioMotionBarColorMode.Level -> {
                val levels = resolvedLevels
                var selected = 0
                for (idx in levels.lastIndex downTo 0) {
                    if (value <= levels[idx]) {
                        selected = idx
                        break
                    }
                }
                argbs[selected.coerceIn(0, argbs.lastIndex)]
            }
            AudioMotionBarColorMode.Gradient -> argbs[0]
        }
    }

    fun ensureShaders(
        width: Float,
        analyzerTop: Float,
        baselineY: Float,
        reflexBottomY: Float,
        density: Float,
        mode: AudioMotionDrawMode,
        gradient: AudioMotionGradient,
        brightColor: Color,
        accentColor: Color,
    ) {
        val brightArgb = brightColor.toArgb()
        val accentArgb = accentColor.toArgb()
        if (
            cachedWidth == width &&
            cachedTop == analyzerTop &&
            cachedBaseline == baselineY &&
            cachedReflexBottom == reflexBottomY &&
            cachedGradient == gradient &&
            cachedMode == mode &&
            cachedBrightArgb == brightArgb &&
            cachedAccentArgb == accentArgb &&
            barPaint.shader != null
        ) {
            return
        }
        cachedWidth = width
        cachedTop = analyzerTop
        cachedBaseline = baselineY
        cachedReflexBottom = reflexBottomY
        cachedGradient = gradient
        cachedMode = mode
        cachedBrightArgb = brightArgb
        cachedAccentArgb = accentArgb

        val baseColors: List<Color>
        val stops: FloatArray?
        if (gradient == AudioMotionGradient.FollowCover) {
            val topColor = lerp(brightColor.copy(alpha = 1f), Color.White, 0.28f)
            val midColor = brightColor.copy(alpha = 0.96f)
            val bottomColor = lerp(brightColor.copy(alpha = 1f), accentColor.copy(alpha = 1f), 0.34f)
                .copy(alpha = 0.86f)
            baseColors = listOf(topColor, midColor, bottomColor)
            stops = floatArrayOf(0f, 0.45f, 1f)
        } else {
            baseColors = gradient.colors
            stops = gradient.stops?.toFloatArray()
        }

        val mainArgbs = IntArray(baseColors.size) { i -> baseColors[i].toArgb() }
        resolvedArgbs = mainArgbs
        // 计算 Level 模式色阶阈值（由高 1.0 到低 ~0.15，对应 audioMotion registerGradient 逻辑）
        resolvedLevels = gradient.levelThresholds?.toFloatArray() ?: FloatArray(baseColors.size) { i ->
            if (baseColors.size <= 1) 1.0f
            else 1.0f - (i.toFloat() / baseColors.size.toFloat())
        }

        val isHorizontal = gradient.isHorizontal
        val areaFillArgbs = IntArray(baseColors.size) { i ->
            baseColors[i].copy(alpha = baseColors[i].alpha * 0.35f).toArgb()
        }

        val mainShader = if (isHorizontal) {
            LinearGradient(0f, 0f, width, 0f, mainArgbs, stops, Shader.TileMode.CLAMP)
        } else {
            LinearGradient(0f, analyzerTop, 0f, baselineY, mainArgbs, stops, Shader.TileMode.CLAMP)
        }
        val areaFillShader = if (isHorizontal) {
            LinearGradient(0f, 0f, width, 0f, areaFillArgbs, stops, Shader.TileMode.CLAMP)
        } else {
            LinearGradient(0f, analyzerTop, 0f, baselineY, areaFillArgbs, stops, Shader.TileMode.CLAMP)
        }

        barPaint.shader = if (mode == AudioMotionDrawMode.Graph) areaFillShader else mainShader
        strokePaint.shader = mainShader
        strokePaint.strokeWidth = 1.9f * density

        if (gradient == AudioMotionGradient.FollowCover) {
            peakPaint.shader = null
            peakPaint.color = lerp(brightColor.copy(alpha = 1f), Color.White, 0.55f).toArgb()
        } else {
            peakPaint.shader = mainShader
        }

        val reflexColors = if (isHorizontal) {
            IntArray(baseColors.size) { i ->
                baseColors[i].copy(alpha = 0.24f).toArgb()
            }
        } else {
            val reversed = baseColors.reversed()
            IntArray(reversed.size) { i ->
                val fade = (1f - i.toFloat() / max(1, reversed.size - 1)) * 0.28f + 0.02f
                reversed[i].copy(alpha = fade).toArgb()
            }
        }
        val reflexShader = if (isHorizontal) {
            LinearGradient(0f, 0f, width, 0f, reflexColors, stops, Shader.TileMode.CLAMP)
        } else {
            LinearGradient(0f, baselineY, 0f, reflexBottomY, reflexColors, null, Shader.TileMode.CLAMP)
        }
        reflexPaint.shader = reflexShader
        reflexStrokePaint.shader = reflexShader
        reflexStrokePaint.strokeWidth = 1.4f * density

        baselinePaint.color = Color.White.copy(alpha = 0.14f).toArgb()
        baselinePaint.strokeWidth = 0.8f * density
        progressGlowPaint.color = brightColor.copy(alpha = 0.28f).toArgb()
        progressGlowPaint.strokeWidth = 4.0f * density
        progressLinePaint.color = brightColor.copy(alpha = 0.92f).toArgb()
        progressLinePaint.strokeWidth = 1.8f * density
        progressDotPaint.color = Color.White.copy(alpha = 0.96f).toArgb()
        gridLinePaint.strokeWidth = 0.7f * density
        gridLinePaint.pathEffect = DashPathEffect(floatArrayOf(2.0f * density, 3.5f * density), 0f)
        scaleLabelPaint.textSize = 9.5f * density
        scaleYLeftPaint.textSize = 9.5f * density
        scaleYRightPaint.textSize = 9.5f * density
        scaleTickPaint.strokeWidth = 0.7f * density
    }
}

/**
 * 播放页全屏 audioMotion 频谱视图（1:1 复刻 `audiomotion.app`）。
 *
 * 支持 Bars（含 LED / 圆顶 / Bar Color Mode: Gradient·Index·Level）、
 * FFT（图 3 离散高频针状 + 离散微点峰值）、Graph（图 4 面积曲线 + 离散微点峰值）、
 * 17 套官方 Gradients + 跟随封面、Low/Medium/High 三档灵敏度、
 * 20 Hz ~ 22 kHz 对数频率标尺、居中镜像展开与底部镜面倒影。
 */
@Composable
internal fun FullScreenAudioMotionSpectrumView(
    audioSpectrum: FloatArray,
    audioSpectrumState: State<FloatArray>?,
    isPlaying: Boolean,
    brightColor: Color,
    accentColor: Color,
    topPadding: Dp,
    drawMode: AudioMotionDrawMode = AudioMotionDrawMode.Bars,
    barColorMode: AudioMotionBarColorMode = AudioMotionBarColorMode.Gradient,
    sensitivity: AudioMotionSensitivity = AudioMotionSensitivity.Medium,
    gradient: AudioMotionGradient = AudioMotionGradient.Prism,
    minFreqHz: Int = 20,
    maxFreqHz: Int = 20000,
    frequencyScale: AudioMotionFrequencyScale = AudioMotionFrequencyScale.Log,
    linearAmplitude: Boolean = true,
    fftSize: Int = 4096,
    ledBars: Boolean = false,
    roundBars: Boolean = false,
    barWidthDp: Float = 7.5f,
    showPeakCaps: Boolean = true,
    showReflection: Boolean = true,
    showScaleX: Boolean = true,
    showScaleY: Boolean = true,
    showProgressBar: Boolean = true,
    playbackProgress: Float = 0f,
    mirrorMode: Int = 0,
    smoothing: Float = 0.70f,
    targetFps: Int = 0,
    vinylProgress: Float = 0f,
    resetTrigger: Any? = null,
    onDoubleTap: () -> Unit,
    onLongPress: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val maxBars = 240
    LyricMotionFrameRateHint(enabled = isPlaying && (targetFps == 0 || targetFps >= 90))
    val engine = remember { AudioMotionFullScreenEngine(maxBars) }
    val drawCache = remember { FullScreenAudioMotionDrawCache(maxBars) }
    val animationTickState = remember { mutableLongStateOf(0L) }

    DisposableEffect(Unit) {
        AudioMotionRawFftBridge.acquire()
        onDispose {
            AudioMotionRawFftBridge.release()
        }
    }

    var lastResetTrigger by remember { mutableStateOf(resetTrigger) }
    LaunchedEffect(resetTrigger) {
        if (lastResetTrigger != resetTrigger) {
            engine.reset()
            lastResetTrigger = resetTrigger
        }
    }

    val latestIsPlaying by rememberUpdatedState(isPlaying)
    val latestSpectrum by rememberUpdatedState(audioSpectrum)
    val latestSpectrumState by rememberUpdatedState(audioSpectrumState)
    val latestDrawMode by rememberUpdatedState(drawMode)
    val latestBarColorMode by rememberUpdatedState(barColorMode)
    val latestSensitivity by rememberUpdatedState(sensitivity)
    val latestGradient by rememberUpdatedState(gradient)
    val latestMinFreqHz by rememberUpdatedState(minFreqHz)
    val latestMaxFreqHz by rememberUpdatedState(maxFreqHz)
    val latestFrequencyScale by rememberUpdatedState(frequencyScale)
    val latestLinearAmplitude by rememberUpdatedState(linearAmplitude)
    val latestFftSize by rememberUpdatedState(fftSize)
    val latestLedBars by rememberUpdatedState(ledBars)
    val latestRoundBars by rememberUpdatedState(roundBars)
    val latestShowPeakCaps by rememberUpdatedState(showPeakCaps)
    val latestShowReflection by rememberUpdatedState(showReflection)
    val latestShowScaleX by rememberUpdatedState(showScaleX)
    val latestShowScaleY by rememberUpdatedState(showScaleY)
    val latestShowProgressBar by rememberUpdatedState(showProgressBar)
    val latestPlaybackProgress by rememberUpdatedState(playbackProgress.coerceIn(0f, 1f))
    val latestMirrorMode by rememberUpdatedState(mirrorMode.coerceIn(-1, 1))
    val latestSmoothing by rememberUpdatedState(smoothing)
    val latestTargetFps by rememberUpdatedState(targetFps)
    val latestOnDoubleTap by rememberUpdatedState(onDoubleTap)
    val latestOnLongPress by rememberUpdatedState(onLongPress)

    val vp = vinylProgress.coerceIn(0f, 1f)
    val startPad = (12f + 4f * vp).dp
    val endPad = (12f - 4f * vp).dp
    val topPad = topPadding + (8f + 26f * vp).dp
    // 不显示横坐标频率数字时，底部边距归零让频谱直接贴底
    val bottomPad = if (showScaleX) (8f + 40f * vp).dp else (0f + 40f * vp).dp

    BoxWithConstraints(
        modifier = modifier
            .pointerInput(Unit) {
                detectTapGestures(
                    onDoubleTap = { latestOnDoubleTap() },
                    onLongPress = { latestOnLongPress() },
                )
            }
            .padding(
                start = startPad,
                end = endPad,
                top = topPad,
                bottom = bottomPad,
            ),
        contentAlignment = Alignment.Center,
    ) {
        val clampedBarWidthDp = barWidthDp.coerceIn(3f, 16f)
        val spacingDp = (clampedBarWidthDp * 0.34f).coerceIn(1.5f, 5.0f)
        val barStepDp = clampedBarWidthDp + spacingDp
        val availableWidthDp = maxWidth.value

        val totalDisplayCount = when (drawMode) {
            AudioMotionDrawMode.Fft -> {
                if (availableWidthDp > 0f) {
                    (availableWidthDp / 2.1f).roundToInt().coerceIn(80, maxBars)
                } else {
                    144
                }
            }
            AudioMotionDrawMode.Graph -> {
                if (availableWidthDp > 0f) {
                    (availableWidthDp / 4.2f).roundToInt().coerceIn(64, 140)
                } else {
                    96
                }
            }
            AudioMotionDrawMode.Bars -> {
                if (availableWidthDp > 0f) {
                    ((availableWidthDp + spacingDp) / barStepDp).toInt().coerceIn(14, 160)
                } else {
                    48
                }
            }
        }
        val clampedMirrorMode = mirrorMode.coerceIn(-1, 1)
        val sourceBandCount = if (clampedMirrorMode != 0) {
            max(8, totalDisplayCount / 2)
        } else {
            totalDisplayCount
        }
        val currentSourceBandCount by rememberUpdatedState(sourceBandCount)

        LaunchedEffect(Unit) {
            var lastTime = withFrameNanos { it }
            while (true) {
                val now = withFrameNanos { it }
                val fpsCap = latestTargetFps
                if (fpsCap > 0) {
                    val minIntervalNs = (1_000_000_000L / fpsCap) - 1_500_000L
                    if (now - lastTime < minIntervalNs) continue
                }
                val dt = ((now - lastTime) / 1_000_000_000f).coerceIn(1f / 240f, 1f / 15f)
                lastTime = now

                val spectrum = latestSpectrumState?.value ?: latestSpectrum
                val rawFft = AudioMotionRawFftBridge.latestSnapshot
                engine.advance(
                    dt = dt,
                    sourceLevels = spectrum,
                    rawFft = rawFft,
                    activeCount = currentSourceBandCount,
                    smoothing = latestSmoothing,
                    sensitivity = latestSensitivity,
                    minFreqHz = latestMinFreqHz,
                    maxFreqHz = latestMaxFreqHz,
                    frequencyScale = latestFrequencyScale,
                    linearAmplitude = latestLinearAmplitude,
                    playing = latestIsPlaying,
                )
                animationTickState.longValue = now
            }
        }

        Canvas(modifier = Modifier.fillMaxSize()) {
            @Suppress("UNUSED_VARIABLE")
            val tick = animationTickState.longValue
            val totalW = size.width
            val totalH = size.height
            if (totalW <= 1f || totalH <= 1f) return@Canvas

            val mode = latestDrawMode
            val colorMode = latestBarColorMode
            val grad = latestGradient
            val isLed = latestLedBars
            val isRound = latestRoundBars
            val showPeaks = latestShowPeakCaps
            val showRefl = latestShowReflection
            val showX = latestShowScaleX
            val showY = latestShowScaleY
            val mirror = latestMirrorMode
            val srcCount = sourceBandCount

            val topMargin = 4f * density
            val scaleBandHeight = if (showX) 16f * density else 0f
            val usableH = (totalH - scaleBandHeight).coerceAtLeast(32f * density)
            // 与官方 audioMotion.js reflexRatio=0.25 严格对齐；不显示横坐标数字且无倒影时贴底
            val baselineY = when {
                showRefl -> usableH * 0.75f
                showX -> usableH * 0.96f
                else -> usableH
            }
            val analyzerHeight = (baselineY - topMargin).coerceAtLeast(16f * density)
            val reflexHeight = if (showRefl) (usableH - baselineY).coerceAtLeast(0f) else 0f
            val reflexBottomY = baselineY + reflexHeight

            drawCache.ensureShaders(
                width = totalW,
                analyzerTop = topMargin,
                baselineY = baselineY,
                reflexBottomY = reflexBottomY,
                density = density,
                mode = mode,
                gradient = grad,
                brightColor = brightColor,
                accentColor = accentColor,
            )

            val nativeCanvas = drawContext.canvas.nativeCanvas

            // 1:1 复刻 audioMotion.js 纵坐标水平虚线网格 + 左右数值刻度（Linear: 20..100 / Decibels: dB）
            if (showY) {
                drawAudioMotionScaleY(
                    canvas = nativeCanvas,
                    cache = drawCache,
                    totalW = totalW,
                    baselineY = baselineY,
                    analyzerHeight = analyzerHeight,
                    sensitivity = latestSensitivity,
                    linearAmplitude = latestLinearAmplitude,
                    mirrorMode = mirror,
                    density = density,
                )
            }

            when (mode) {
                AudioMotionDrawMode.Fft -> {
                    drawCache.ensureDiscreteLayout(
                        widthPx = if (mirror != 0) totalW * 0.5f else totalW,
                        density = density,
                        fftSize = latestFftSize,
                        minFreqHz = latestMinFreqHz,
                        maxFreqHz = latestMaxFreqHz,
                        frequencyScale = latestFrequencyScale,
                    )
                    drawFullScreenFftLines(
                        canvas = nativeCanvas,
                        cache = drawCache,
                        engine = engine,
                        sourceBandCount = srcCount,
                        totalW = totalW,
                        baselineY = baselineY,
                        analyzerHeight = analyzerHeight,
                        reflexHeight = reflexHeight,
                        density = density,
                        colorMode = colorMode,
                        showPeaks = showPeaks,
                        showReflection = showRefl,
                        mirrorMode = mirror,
                    )
                }
                AudioMotionDrawMode.Graph -> {
                    drawFullScreenGraph(
                        canvas = nativeCanvas,
                        cache = drawCache,
                        engine = engine,
                        sourceBandCount = srcCount,
                        totalW = totalW,
                        baselineY = baselineY,
                        analyzerHeight = analyzerHeight,
                        reflexHeight = reflexHeight,
                        density = density,
                        showPeaks = showPeaks,
                        showReflection = showRefl,
                        mirrorMode = mirror,
                    )
                }
                AudioMotionDrawMode.Bars -> {
                    if (isLed) {
                        drawFullScreenLedBars(
                            canvas = nativeCanvas,
                            cache = drawCache,
                            engine = engine,
                            sourceBandCount = srcCount,
                            totalW = totalW,
                            baselineY = baselineY,
                            analyzerHeight = analyzerHeight,
                            reflexHeight = reflexHeight,
                            spacingPx = spacingDp * density,
                            density = density,
                            colorMode = colorMode,
                            showPeaks = showPeaks,
                            showReflection = showRefl,
                            mirrorMode = mirror,
                        )
                    } else {
                        drawFullScreenSolidBars(
                            canvas = nativeCanvas,
                            cache = drawCache,
                            engine = engine,
                            sourceBandCount = srcCount,
                            totalW = totalW,
                            baselineY = baselineY,
                            analyzerHeight = analyzerHeight,
                            reflexHeight = reflexHeight,
                            clampedBarWidthDp = clampedBarWidthDp,
                            spacingPx = spacingDp * density,
                            density = density,
                            rounded = isRound,
                            colorMode = colorMode,
                            showPeaks = showPeaks,
                            showReflection = showRefl,
                            mirrorMode = mirror,
                        )
                    }
                }
            }

            val drawBaselineProgress = latestShowProgressBar
            if ((showRefl && reflexHeight > 2f) || drawBaselineProgress) {
                nativeCanvas.drawLine(0f, baselineY, totalW, baselineY, drawCache.baselinePaint)
            }
            if (drawBaselineProgress) {
                val progress = latestPlaybackProgress
                if (progress > 0.0005f) {
                    val progressX = (totalW * progress).coerceIn(0f, totalW)
                    nativeCanvas.drawLine(0f, baselineY, progressX, baselineY, drawCache.progressGlowPaint)
                    nativeCanvas.drawLine(0f, baselineY, progressX, baselineY, drawCache.progressLinePaint)
                    nativeCanvas.drawCircle(progressX, baselineY, 2.6f * density, drawCache.progressDotPaint)
                }
            }

            // 根据用户开关决定是否绘制底部横坐标频率数字
            if (showX) {
                drawAudioMotionScaleX(
                    canvas = nativeCanvas,
                    cache = drawCache,
                    totalW = totalW,
                    scaleTopY = usableH + 1f * density,
                    scaleBaselineY = totalH - 2f * density,
                    minFreqHz = latestMinFreqHz,
                    maxFreqHz = latestMaxFreqHz,
                    frequencyScale = latestFrequencyScale,
                    mirrorMode = mirror,
                    density = density,
                )
            }
        }
    }
}

/**
 * 1:1 复刻 `audioMotion-analyzer.js` 第 2016-2065 行 `drawScaleY()`：
 * - Linear 模式：显示 20 / 40 / 60 / 80 / 100 刻度与虚线网格；
 * - Decibels 模式：按 10 dB 步进显示 `minDecibels..maxDecibels` 刻度与虚线网格；
 * - 镜像模式：`mirrorMode == 0` 左右两侧均显示；`mirrorMode == -1`（左镜像）左侧显示；`mirrorMode == 1`（右镜像）右侧显示。
 */
private fun drawAudioMotionScaleY(
    canvas: android.graphics.Canvas,
    cache: FullScreenAudioMotionDrawCache,
    totalW: Float,
    baselineY: Float,
    analyzerHeight: Float,
    sensitivity: AudioMotionSensitivity,
    linearAmplitude: Boolean,
    mirrorMode: Int,
    density: Float,
) {
    val drawLeft = mirrorMode != 1
    val drawRight = mirrorMode != -1
    val labelMarginX = 3f * density
    val labelOffsetY = 3.5f * density

    if (linearAmplitude) {
        val steps = intArrayOf(20, 40, 60, 80, 100)
        for (v in steps) {
            val y = baselineY - analyzerHeight * (v / 100f)
            canvas.drawLine(0f, y, totalW, y, cache.gridLinePaint)
            val text = v.toString()
            val textY = (y + labelOffsetY).coerceAtLeast(10f * density)
            if (drawLeft) {
                canvas.drawText(text, labelMarginX, textY, cache.scaleYLeftPaint)
            }
            if (drawRight) {
                canvas.drawText(text, totalW - labelMarginX, textY, cache.scaleYRightPaint)
            }
        }
    } else {
        val (minDb, maxDb) = when (sensitivity) {
            AudioMotionSensitivity.Low -> -70 to -20
            AudioMotionSensitivity.Medium -> -85 to -25
            AudioMotionSensitivity.High -> -100 to -30
        }
        val span = (maxDb - minDb).coerceAtLeast(10).toFloat()
        val firstTick = ((minDb / 10) * 10) + 10
        var db = firstTick
        while (db <= maxDb) {
            val frac = ((db - minDb) / span).coerceIn(0f, 1f)
            val y = baselineY - analyzerHeight * frac
            canvas.drawLine(0f, y, totalW, y, cache.gridLinePaint)
            val text = db.toString()
            val textY = (y + labelOffsetY).coerceAtLeast(10f * density)
            if (drawLeft) {
                canvas.drawText(text, labelMarginX, textY, cache.scaleYLeftPaint)
            }
            if (drawRight) {
                canvas.drawText(text, totalW - labelMarginX, textY, cache.scaleYRightPaint)
            }
            db += 10
        }
    }
}

/**
 * 1:1 对照 `audioMotion-analyzer.js` 的 `mirror` 选项（-1 / 0 / 1）：
 * - `0`（关闭）：左低频 → 右高频；
 * - `-1`（左镜像）：中心低频 → 左右两侧高频；
 * - `1`（右镜像）：左右两侧低频 → 中心高频。
 */
private fun fullScreenMappedBand(
    displayIndex: Int,
    totalCount: Int,
    sourceBandCount: Int,
    mirrorMode: Int,
): Int {
    if (mirrorMode == 0) return displayIndex.coerceIn(0, sourceBandCount - 1)
    val half = totalCount / 2
    val fromCenter = if (displayIndex < half) {
        half - 1 - displayIndex
    } else {
        displayIndex - half
    }
    return if (mirrorMode < 0) {
        // 左镜像：低频在中心，高频在两侧
        fromCenter.coerceIn(0, sourceBandCount - 1)
    } else {
        // 右镜像：低频在两侧，高频在中心
        (sourceBandCount - 1 - fromCenter).coerceIn(0, sourceBandCount - 1)
    }
}

private fun withAlphaArgb(argb: Int, alphaFraction: Float): Int {
    val a = (alphaFraction.coerceIn(0f, 1f) * 255f).roundToInt().coerceIn(0, 255)
    return (a shl 24) or (argb and 0x00FFFFFF)
}

private fun drawFullScreenSolidBars(
    canvas: android.graphics.Canvas,
    cache: FullScreenAudioMotionDrawCache,
    engine: AudioMotionFullScreenEngine,
    sourceBandCount: Int,
    totalW: Float,
    baselineY: Float,
    analyzerHeight: Float,
    reflexHeight: Float,
    clampedBarWidthDp: Float,
    spacingPx: Float,
    density: Float,
    rounded: Boolean,
    colorMode: AudioMotionBarColorMode,
    showPeaks: Boolean,
    showReflection: Boolean,
    mirrorMode: Int,
) {
    val totalBars = if (mirrorMode != 0) sourceBandCount * 2 else sourceBandCount
    if (totalBars <= 0) return
    val barW = ((totalW - (totalBars - 1) * spacingPx) / totalBars).coerceAtLeast(1.5f)
    val step = barW + spacingPx
    val cornerPx = if (rounded) barW * 0.5f else 0f
    val capHeight = (2.0f * density).coerceIn(1.8f, 3.2f)
    val capGap = 1.6f * density
    val minBarH = 1.2f * density
    val reflGap = 2.0f * density

    val useGradient = colorMode == AudioMotionBarColorMode.Gradient
    val barPaint = if (useGradient) cache.barPaint else cache.solidBarPaint
    val reflexPaint = if (useGradient) cache.reflexPaint else cache.solidReflexPaint
    val peakPaint = if (useGradient) cache.peakPaint else cache.solidPeakPaint

    for (i in 0 until totalBars) {
        val srcIdx = fullScreenMappedBand(i, totalBars, sourceBandCount, mirrorMode)
        val value = engine.barValues[srcIdx]
        val peak = engine.peakValues[srcIdx]
        val x = i * step
        val barH = (value * analyzerHeight).coerceAtLeast(minBarH)
        val top = baselineY - barH

        if (!useGradient) {
            val barArgb = cache.resolveDiscreteBarArgb(colorMode, value, srcIdx)
            barPaint.color = barArgb
            reflexPaint.color = withAlphaArgb(barArgb, 0.24f)
            val peakArgb = if (colorMode == AudioMotionBarColorMode.Level) {
                cache.resolveDiscreteBarArgb(colorMode, peak, srcIdx)
            } else {
                barArgb
            }
            peakPaint.color = peakArgb
        }

        val useFastRect = cornerPx <= 0.5f || barW < 5f
        if (useFastRect) {
            canvas.drawRect(x, top, x + barW, baselineY, barPaint)
        } else {
            canvas.drawRoundRect(x, top, x + barW, baselineY, cornerPx, cornerPx, barPaint)
        }

        if (showReflection && reflexHeight > reflGap + 1f) {
            val rH = (value * (reflexHeight - reflGap)).coerceAtLeast(0f)
            if (rH > 1f) {
                if (useFastRect) {
                    canvas.drawRect(
                        x,
                        baselineY + reflGap,
                        x + barW,
                        baselineY + reflGap + rH,
                        reflexPaint,
                    )
                } else {
                    canvas.drawRoundRect(
                        x,
                        baselineY + reflGap,
                        x + barW,
                        baselineY + reflGap + rH,
                        cornerPx,
                        cornerPx,
                        reflexPaint,
                    )
                }
            }
        }

        if (showPeaks && peak > 0.02f) {
            val peakH = (peak * analyzerHeight).coerceAtLeast(barH)
            val peakTop = (baselineY - peakH - capHeight - capGap).coerceAtLeast(0f)
            if (useFastRect) {
                canvas.drawRect(x, peakTop, x + barW, peakTop + capHeight, peakPaint)
            } else {
                val capRadius = cornerPx.coerceAtMost(capHeight * 0.5f)
                canvas.drawRoundRect(
                    x,
                    peakTop,
                    x + barW,
                    peakTop + capHeight,
                    capRadius,
                    capRadius,
                    peakPaint,
                )
            }
        }
    }
}

private fun drawFullScreenLedBars(
    canvas: android.graphics.Canvas,
    cache: FullScreenAudioMotionDrawCache,
    engine: AudioMotionFullScreenEngine,
    sourceBandCount: Int,
    totalW: Float,
    baselineY: Float,
    analyzerHeight: Float,
    reflexHeight: Float,
    spacingPx: Float,
    density: Float,
    colorMode: AudioMotionBarColorMode,
    showPeaks: Boolean,
    showReflection: Boolean,
    mirrorMode: Int,
) {
    val totalBars = if (mirrorMode != 0) sourceBandCount * 2 else sourceBandCount
    if (totalBars <= 0) return
    val barW = ((totalW - (totalBars - 1) * spacingPx) / totalBars).coerceAtLeast(2.0f)
    val step = barW + spacingPx

    val ledGapV = (2.4f * density).coerceAtLeast(1.8f)
    val targetLedH = (4.2f * density).coerceAtLeast(3.0f)
    // 限制单列最大 LED 段数为 26，并用 drawRect 替代抗锯齿 drawRoundRect，低配车机可提速 3~5 倍
    val ledCount = (analyzerHeight / (targetLedH + ledGapV)).toInt().coerceIn(10, 26)
    val stepV = analyzerHeight / ledCount
    val ledH = (stepV - ledGapV).coerceAtLeast(1.6f)

    val useGradient = colorMode == AudioMotionBarColorMode.Gradient
    val barPaint = if (useGradient) cache.barPaint else cache.solidBarPaint
    val reflexPaint = if (useGradient) cache.reflexPaint else cache.solidReflexPaint
    val unlitPaint = cache.unlitLedPaint
    val peakPaint = if (useGradient) cache.peakPaint else cache.solidPeakPaint

    for (i in 0 until totalBars) {
        val srcIdx = fullScreenMappedBand(i, totalBars, sourceBandCount, mirrorMode)
        val value = engine.barValues[srcIdx]
        val peak = engine.peakValues[srcIdx]
        val left = i * step
        val right = left + barW

        if (!useGradient) {
            val barArgb = cache.resolveDiscreteBarArgb(colorMode, value, srcIdx)
            barPaint.color = barArgb
            reflexPaint.color = withAlphaArgb(barArgb, 0.24f)
            val peakArgb = if (colorMode == AudioMotionBarColorMode.Level) {
                cache.resolveDiscreteBarArgb(colorMode, peak, srcIdx)
            } else {
                barArgb
            }
            peakPaint.color = peakArgb
        }

        val litCount = (value * ledCount).toInt().coerceIn(0, ledCount)
        for (seg in litCount until ledCount) {
            val bottom = baselineY - seg * stepV
            val top = bottom - ledH
            canvas.drawRect(left, top, right, bottom, unlitPaint)
        }
        for (seg in 0 until litCount) {
            val bottom = baselineY - seg * stepV
            val top = bottom - ledH
            canvas.drawRect(left, top, right, bottom, barPaint)
        }
        if (showPeaks && peak > 0.025f) {
            val peakSeg = (peak * ledCount).toInt().coerceIn(0, ledCount - 1)
            if (peakSeg >= litCount) {
                val bottom = baselineY - peakSeg * stepV
                val top = bottom - ledH
                canvas.drawRect(left, top, right, bottom, peakPaint)
            }
        }
        if (showReflection && reflexHeight > 3f && litCount > 0) {
            val reflStep = reflexHeight / ledCount
            val reflLedH = (reflStep - ledGapV * 0.55f).coerceAtLeast(1.2f)
            val reflLit = min(litCount, max(1, (ledCount * 0.72f).toInt()))
            for (seg in 0 until reflLit) {
                val top = baselineY + 2f + seg * reflStep
                val bottom = top + reflLedH
                if (bottom > baselineY + reflexHeight) break
                canvas.drawRect(left, top, right, bottom, reflexPaint)
            }
        }
    }
}

/**
 * 1:1 复刻图 3：FFT 离散高解析针状频谱 + 离散微小峰值点。
 */
private fun drawFullScreenFftLines(
    canvas: android.graphics.Canvas,
    cache: FullScreenAudioMotionDrawCache,
    engine: AudioMotionFullScreenEngine,
    sourceBandCount: Int,
    totalW: Float,
    baselineY: Float,
    analyzerHeight: Float,
    reflexHeight: Float,
    density: Float,
    colorMode: AudioMotionBarColorMode,
    showPeaks: Boolean,
    showReflection: Boolean,
    mirrorMode: Int,
) {
    val discreteCount = cache.discreteCount
    if (discreteCount <= 0 || sourceBandCount <= 0) return
    // 1:1 对齐 audioMotion-analyzer.js mode=0（barWidth=1 物理/逻辑细线，高频呈现纤细绵密针状）
    val lineW = (0.55f * density).coerceIn(1.0f, 1.8f)
    val halfLineW = lineW * 0.5f
    val peakH = (1.0f * density).coerceIn(1.2f, 2.2f)
    val reflGap = 1.6f * density
    val canReflect = showReflection && reflexHeight > reflGap + 1f
    val usableReflH = reflexHeight - reflGap

    val useGradient = colorMode == AudioMotionBarColorMode.Gradient
    val barPaint = if (useGradient) cache.barPaint else cache.solidBarPaint
    val reflexPaint = if (useGradient) cache.reflexPaint else cache.solidReflexPaint
    val peakPaint = if (useGradient) cache.peakPaint else cache.solidPeakPaint
    val normXs = cache.discreteNormX
    val barValues = engine.barValues
    val peakValues = engine.peakValues
    val maxBand = sourceBandCount - 1
    val isMirror = mirrorMode != 0
    val centerX = totalW * 0.5f
    val isLeftMirror = mirrorMode < 0

    if (useGradient) {
        // 渐变模式：将主针、倒影、峰值点全部打包进复用 FloatArray，单帧仅做最多 3 次 canvas.drawLines 批量提交
        val linePts = cache.fftLinePts
        val reflPts = cache.fftReflPts
        val peakPts = cache.fftPeakPts
        val maxFloats = linePts.size - 8
        var lineOffset = 0
        var reflOffset = 0
        var peakOffset = 0

        for (i in 0 until discreteCount) {
            val normX = normXs[i]
            val pos = normX.coerceIn(0f, 1f) * maxBand
            val i0 = floor(pos).toInt().coerceIn(0, maxBand)
            val i1 = min(i0 + 1, maxBand)
            val frac = pos - i0
            val value = (barValues[i0] + (barValues[i1] - barValues[i0]) * frac).coerceIn(0f, 1f)
            val barH = value * analyzerHeight
            val peak = if (showPeaks) {
                (peakValues[i0] + (peakValues[i1] - peakValues[i0]) * frac).coerceIn(0f, 1f)
            } else {
                0f
            }
            if (barH < 0.8f && (!showPeaks || peak <= 0.012f)) continue

            val x1: Float
            val x2: Float
            if (isMirror) {
                if (isLeftMirror) {
                    val dx = normX * centerX
                    x1 = centerX + dx
                    x2 = centerX - dx
                } else {
                    val xLeft = normX * centerX
                    x1 = xLeft
                    x2 = totalW - xLeft
                }
            } else {
                x1 = normX * totalW
                x2 = Float.NaN
            }

            if (barH >= 0.8f && lineOffset <= maxFloats) {
                val topY = baselineY - barH
                linePts[lineOffset] = x1
                linePts[lineOffset + 1] = topY
                linePts[lineOffset + 2] = x1
                linePts[lineOffset + 3] = baselineY
                lineOffset += 4
                if (isMirror) {
                    linePts[lineOffset] = x2
                    linePts[lineOffset + 1] = topY
                    linePts[lineOffset + 2] = x2
                    linePts[lineOffset + 3] = baselineY
                    lineOffset += 4
                }

                if (canReflect && reflOffset <= maxFloats) {
                    val rH = value * usableReflH
                    if (rH >= 0.8f) {
                        val rTop = baselineY + reflGap
                        val rBottom = rTop + rH
                        reflPts[reflOffset] = x1
                        reflPts[reflOffset + 1] = rTop
                        reflPts[reflOffset + 2] = x1
                        reflPts[reflOffset + 3] = rBottom
                        reflOffset += 4
                        if (isMirror) {
                            reflPts[reflOffset] = x2
                            reflPts[reflOffset + 1] = rTop
                            reflPts[reflOffset + 2] = x2
                            reflPts[reflOffset + 3] = rBottom
                            reflOffset += 4
                        }
                    }
                }
            }

            if (showPeaks && peak > 0.012f && peakOffset <= maxFloats) {
                val peakTop = (baselineY - peak * analyzerHeight - peakH).coerceAtLeast(0f)
                val peakBottom = peakTop + peakH
                peakPts[peakOffset] = x1
                peakPts[peakOffset + 1] = peakTop
                peakPts[peakOffset + 2] = x1
                peakPts[peakOffset + 3] = peakBottom
                peakOffset += 4
                if (isMirror) {
                    peakPts[peakOffset] = x2
                    peakPts[peakOffset + 1] = peakTop
                    peakPts[peakOffset + 2] = x2
                    peakPts[peakOffset + 3] = peakBottom
                    peakOffset += 4
                }
            }
        }

        if (lineOffset > 0) {
            val prevW = barPaint.strokeWidth
            barPaint.strokeWidth = lineW
            canvas.drawLines(linePts, 0, lineOffset, barPaint)
            barPaint.strokeWidth = prevW
        }
        if (reflOffset > 0) {
            val prevW = reflexPaint.strokeWidth
            reflexPaint.strokeWidth = lineW
            canvas.drawLines(reflPts, 0, reflOffset, reflexPaint)
            reflexPaint.strokeWidth = prevW
        }
        if (peakOffset > 0) {
            val prevW = peakPaint.strokeWidth
            peakPaint.strokeWidth = lineW
            canvas.drawLines(peakPts, 0, peakOffset, peakPaint)
            peakPaint.strokeWidth = prevW
        }
        return
    }

    // 离散色模式：镜像模式下每个频点仅计算一次颜色与高度，左右对称直接绘制
    for (i in 0 until discreteCount) {
        val normX = normXs[i]
        val pos = normX.coerceIn(0f, 1f) * maxBand
        val i0 = floor(pos).toInt().coerceIn(0, maxBand)
        val i1 = min(i0 + 1, maxBand)
        val frac = pos - i0
        val value = (barValues[i0] + (barValues[i1] - barValues[i0]) * frac).coerceIn(0f, 1f)
        val barH = value * analyzerHeight
        val peak = if (showPeaks) {
            (peakValues[i0] + (peakValues[i1] - peakValues[i0]) * frac).coerceIn(0f, 1f)
        } else {
            0f
        }
        if (barH < 0.8f && (!showPeaks || peak <= 0.012f)) continue

        val barArgb = cache.resolveDiscreteBarArgb(colorMode, value, i)
        barPaint.color = barArgb
        val reflArgb = withAlphaArgb(barArgb, 0.24f)
        reflexPaint.color = reflArgb
        val peakArgb = if (colorMode == AudioMotionBarColorMode.Level) {
            cache.resolveDiscreteBarArgb(colorMode, peak, i)
        } else {
            barArgb
        }
        peakPaint.color = peakArgb

        val x1: Float
        val x2: Float
        if (isMirror) {
            if (isLeftMirror) {
                val dx = normX * centerX
                x1 = centerX + dx
                x2 = centerX - dx
            } else {
                val xLeft = normX * centerX
                x1 = xLeft
                x2 = totalW - xLeft
            }
        } else {
            x1 = normX * totalW
            x2 = Float.NaN
        }

        if (barH >= 0.8f) {
            val topY = baselineY - barH
            canvas.drawRect(x1 - halfLineW, topY, x1 + halfLineW, baselineY, barPaint)
            if (isMirror) {
                canvas.drawRect(x2 - halfLineW, topY, x2 + halfLineW, baselineY, barPaint)
            }
            if (canReflect) {
                val rH = value * usableReflH
                if (rH >= 0.8f) {
                    val rTop = baselineY + reflGap
                    val rBottom = rTop + rH
                    canvas.drawRect(x1 - halfLineW, rTop, x1 + halfLineW, rBottom, reflexPaint)
                    if (isMirror) {
                        canvas.drawRect(x2 - halfLineW, rTop, x2 + halfLineW, rBottom, reflexPaint)
                    }
                }
            }
        }
        if (showPeaks && peak > 0.012f) {
            val peakTop = (baselineY - peak * analyzerHeight - peakH).coerceAtLeast(0f)
            val peakBottom = peakTop + peakH
            canvas.drawRect(x1 - halfLineW, peakTop, x1 + halfLineW, peakBottom, peakPaint)
            if (isMirror) {
                canvas.drawRect(x2 - halfLineW, peakTop, x2 + halfLineW, peakBottom, peakPaint)
            }
        }
    }
}

/**
 * 1:1 复刻图 4：Graph 连续面积曲线 + 半透明梯度填充 + 漂浮离散微点峰值。
 */
private fun drawFullScreenGraph(
    canvas: android.graphics.Canvas,
    cache: FullScreenAudioMotionDrawCache,
    engine: AudioMotionFullScreenEngine,
    sourceBandCount: Int,
    totalW: Float,
    baselineY: Float,
    analyzerHeight: Float,
    reflexHeight: Float,
    density: Float,
    showPeaks: Boolean,
    showReflection: Boolean,
    mirrorMode: Int,
) {
    val totalPoints = (if (mirrorMode != 0) sourceBandCount * 2 else sourceBandCount)
        .coerceIn(2, cache.pointX.size)
    val stepX = totalW / (totalPoints - 1)

    val px = cache.pointX
    val py = cache.pointY
    val rPy = cache.reflexPointY
    val peakPy = cache.peakPointY

    for (i in 0 until totalPoints) {
        val srcIdx = fullScreenMappedBand(i, totalPoints, sourceBandCount, mirrorMode)
        val value = engine.barValues[srcIdx]
        val peak = engine.peakValues[srcIdx]
        px[i] = i * stepX
        py[i] = baselineY - value * analyzerHeight
        rPy[i] = baselineY + value * reflexHeight
        peakPy[i] = baselineY - peak * analyzerHeight
    }

    val areaPath = cache.areaPath
    val strokePath = cache.strokePath
    areaPath.reset()
    strokePath.reset()

    strokePath.moveTo(px[0], py[0])
    areaPath.moveTo(0f, baselineY)
    areaPath.lineTo(px[0], py[0])
    for (i in 1 until totalPoints) {
        strokePath.lineTo(px[i], py[i])
        areaPath.lineTo(px[i], py[i])
    }
    areaPath.lineTo(totalW, baselineY)
    areaPath.close()

    canvas.drawPath(areaPath, cache.barPaint)
    canvas.drawPath(strokePath, cache.strokePaint)

    // 1:1 复刻图 4：漂浮在曲线上方的离散微点峰值（非粗连线）
    if (showPeaks) {
        val dotHalf = (1.15f * density).coerceAtLeast(1.2f)
        val peakPaint = cache.peakPaint
        for (i in 0 until totalPoints) {
            val srcIdx = fullScreenMappedBand(i, totalPoints, sourceBandCount, mirrorMode)
            if (engine.peakValues[srcIdx] > 0.015f) {
                val x = px[i]
                val y = peakPy[i].coerceAtLeast(dotHalf)
                canvas.drawRect(x - dotHalf, y - dotHalf, x + dotHalf, y + dotHalf, peakPaint)
            }
        }
    }

    if (showReflection && reflexHeight > 2f) {
        val rArea = cache.reflexAreaPath
        val rStroke = cache.reflexStrokePath
        rArea.reset()
        rStroke.reset()
        rStroke.moveTo(px[0], rPy[0])
        rArea.moveTo(0f, baselineY)
        rArea.lineTo(px[0], rPy[0])
        for (i in 1 until totalPoints) {
            rStroke.lineTo(px[i], rPy[i])
            rArea.lineTo(px[i], rPy[i])
        }
        rArea.lineTo(totalW, baselineY)
        rArea.close()
        canvas.drawPath(rArea, cache.reflexPaint)
        canvas.drawPath(rStroke, cache.reflexStrokePaint)
    }
}

private fun drawAudioMotionScaleX(
    canvas: android.graphics.Canvas,
    cache: FullScreenAudioMotionDrawCache,
    totalW: Float,
    scaleTopY: Float,
    scaleBaselineY: Float,
    minFreqHz: Int,
    maxFreqHz: Int,
    frequencyScale: AudioMotionFrequencyScale,
    mirrorMode: Int,
    density: Float,
) {
    val labelPaint = cache.scaleLabelPaint
    val tickPaint = cache.scaleTickPaint
    val minGap = 28f * density
    val marginX = 12f * density
    val safeMin = minFreqHz.coerceIn(16, 20000).toDouble()
    val safeMax = maxFreqHz.coerceIn(safeMin.toInt() + 100, 22000).toDouble()
    val scaleMin = frequencyScale.forward(safeMin)
    val scaleSpan = (frequencyScale.forward(safeMax) - scaleMin).coerceAtLeast(1e-6)
    val labels = if (frequencyScale == AudioMotionFrequencyScale.Log) {
        AUDIOMOTION_SCALE_X_LOG_LABELS
    } else {
        AUDIOMOTION_SCALE_X_STANDARD_LABELS
    }

    if (mirrorMode == 0) {
        var lastLabelX = -1000f
        for ((freq, label) in labels) {
            val f = freq.toDouble()
            if (f < safeMin || f > safeMax) continue
            val normX = ((frequencyScale.forward(f) - scaleMin) / scaleSpan)
                .toFloat()
                .coerceIn(0f, 1f)
            val x = normX * totalW
            if (x < marginX || x > totalW - marginX) continue
            if (x - lastLabelX < minGap) continue
            canvas.drawLine(x, scaleTopY, x, scaleTopY + 3f * density, tickPaint)
            canvas.drawText(label, x, scaleBaselineY, labelPaint)
            lastLabelX = x
        }
    } else if (mirrorMode < 0) {
        // 左镜像（mirror=-1）：低频在中心，高频在两侧
        val centerX = totalW * 0.5f
        var lastRightX = centerX - minGap * 0.5f
        for ((freq, label) in labels) {
            val f = freq.toDouble()
            if (f < safeMin || f > safeMax) continue
            val normX = ((frequencyScale.forward(f) - scaleMin) / scaleSpan)
                .toFloat()
                .coerceIn(0f, 1f)
            val dx = normX * centerX
            val rightX = centerX + dx
            if (rightX > totalW - marginX) continue
            if (rightX - lastRightX < minGap) continue
            canvas.drawText(label, rightX, scaleBaselineY, labelPaint)
            val leftX = centerX - dx
            if (leftX >= marginX && dx > minGap * 0.5f) {
                canvas.drawText(label, leftX, scaleBaselineY, labelPaint)
            }
            lastRightX = rightX
        }
    } else {
        // 右镜像（mirror=+1）：低频在两侧，高频在中心
        val centerX = totalW * 0.5f
        var lastLeftX = -1000f
        for ((freq, label) in labels) {
            val f = freq.toDouble()
            if (f < safeMin || f > safeMax) continue
            val normX = ((frequencyScale.forward(f) - scaleMin) / scaleSpan)
                .toFloat()
                .coerceIn(0f, 1f)
            val leftX = normX * centerX
            if (leftX < marginX || leftX > centerX - marginX * 0.5f) continue
            if (leftX - lastLeftX < minGap) continue
            canvas.drawText(label, leftX, scaleBaselineY, labelPaint)
            val rightX = totalW - leftX
            if (rightX <= totalW - marginX && (rightX - leftX) > minGap) {
                canvas.drawText(label, rightX, scaleBaselineY, labelPaint)
            }
            lastLeftX = leftX
        }
    }
}
