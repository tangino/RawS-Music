package com.rawsmusic.core.ui.widget.player

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.rawsmusic.module.data.prefs.AppPreferences
import kotlin.math.exp
import kotlin.math.max

/**
 * 经典柱状 + 悬浮缓降峰值物理运动管理器。
 *
 * 移植物理参数（对应 AGENTS §6.4 / OrBit PowerampSpectrumVisualizer）：
 * - Attack 极速响应（36 s⁻¹ / 约 0.82 响应）
 * - Decay 优雅阻尼（14 s⁻¹ / 约 0.68 响应）
 * - 峰值滞留：120ms（0.12s）
 * - 峰值自由落体：加速度 2.4 / 保持峰值不低于柱高
 */
internal class BarsWithPeaksMotion(private val capacity: Int = 128) {
    val displayBars = FloatArray(capacity)
    val displayPeaks = FloatArray(capacity)
    private val peakVelocities = FloatArray(capacity)
    private val peakHoldTimes = FloatArray(capacity)
    private var lastTimeSeconds = Float.NaN

    fun advance(
        timeSeconds: Float,
        sourceLevels: FloatArray,
        activeCount: Int,
        playing: Boolean,
    ) {
        val dt = if (lastTimeSeconds.isNaN() || timeSeconds < lastTimeSeconds) {
            1f / 60f
        } else {
            (timeSeconds - lastTimeSeconds).coerceIn(0.001f, 0.05f)
        }
        lastTimeSeconds = timeSeconds

        val attackFactor = (1f - exp((-36f * dt).toDouble())).toFloat().coerceIn(0f, 1f)
        val decayFactor = (1f - exp((-14f * dt).toDouble())).toFloat().coerceIn(0f, 1f)
        val sourceSize = sourceLevels.size

        for (i in 0 until activeCount.coerceAtMost(capacity)) {
            val targetMag = if (playing && sourceSize > 0) {
                val pos = (i.toFloat() / (activeCount - 1).coerceAtLeast(1)) * (sourceSize - 1)
                val i0 = pos.toInt().coerceIn(0, sourceSize - 1)
                val i1 = (i0 + 1).coerceIn(0, sourceSize - 1)
                val frac = pos - i0
                (sourceLevels[i0] * (1f - frac) + sourceLevels[i1] * frac).coerceIn(0f, 1f)
            } else 0f

            val currentBar = displayBars[i]
            if (targetMag > currentBar) {
                displayBars[i] = currentBar + (targetMag - currentBar) * attackFactor
            } else {
                displayBars[i] = currentBar + (targetMag - currentBar) * decayFactor
            }
            if (displayBars[i] < 0.002f) displayBars[i] = 0f

            val updatedBar = displayBars[i]
            if (updatedBar >= displayPeaks[i]) {
                displayPeaks[i] = updatedBar
                peakVelocities[i] = 0f
                peakHoldTimes[i] = 0.12f // 顶峰滞留 120ms
            } else {
                if (peakHoldTimes[i] > 0f) {
                    peakHoldTimes[i] -= dt
                } else {
                    peakVelocities[i] += 2.4f * dt // 自由落体重力加速度
                    val newPeak = displayPeaks[i] - peakVelocities[i] * dt
                    displayPeaks[i] = max(newPeak, updatedBar)
                }
            }
            if (displayPeaks[i] < 0.002f) displayPeaks[i] = 0f
        }
    }

    fun hasMotion(): Boolean {
        for (i in displayBars.indices) {
            if (displayBars[i] > 0.002f || displayPeaks[i] > 0.002f) return true
        }
        return false
    }
}

private data class AuroraVisualizerConfig(
    val barAlpha: Float,
    val peakDecayEnabled: Boolean,
    val primaryColor: Color,
    val secondaryColor: Color,
    val peakColor: Color,
)

private fun readAuroraVisualizerConfig(): AuroraVisualizerConfig {
    val barAlpha = AppPreferences.UI.Visualizer.barAlpha.coerceIn(0.1f, 1f)
    val singleColor = AppPreferences.UI.Visualizer.singleColor
    val customColor = AppPreferences.UI.Visualizer.customColorArgb
    val customColor2 = AppPreferences.UI.Visualizer.customColor2Argb
    val peakDecayEnabled = AppPreferences.UI.Visualizer.peakDecayEnabled
    val colorScheme = VisualizerColorScheme.fromId(AppPreferences.UI.Visualizer.colorSchemeId)
    val (primaryColor, secondaryColor, peakColor) = colorScheme.resolveColors(
        isSingleColor = singleColor,
        customColorArgb = customColor,
        customColor2Argb = customColor2,
    )
    return AuroraVisualizerConfig(
        barAlpha = barAlpha,
        peakDecayEnabled = peakDecayEnabled,
        primaryColor = primaryColor,
        secondaryColor = secondaryColor,
        peakColor = peakColor,
    )
}

private class AuroraDrawCache(count: Int) {
    val path = Path()
    val fillPath = Path()
    val pointX = FloatArray(count)
    val pointY = FloatArray(count)

    private var cachedHeight = Float.NaN
    private var cachedConfig: AuroraVisualizerConfig? = null
    private var cachedDensity = Float.NaN

    var fillBrush: Brush? = null
        private set
    var strokeBrush: Brush? = null
        private set
    var strokeStyle: Stroke? = null
        private set
    var peakDrawColor: Color = Color.White
        private set

    fun ensure(totalH: Float, density: Float, config: AuroraVisualizerConfig) {
        if (cachedHeight != totalH || cachedConfig != config) {
            val effectiveAlpha = config.barAlpha
            fillBrush = Brush.verticalGradient(
                colors = listOf(
                    config.secondaryColor.copy(alpha = 0.50f * effectiveAlpha),
                    config.primaryColor.copy(alpha = 0.20f * effectiveAlpha),
                    Color.Transparent,
                ),
                startY = 0f,
                endY = totalH,
            )
            strokeBrush = Brush.horizontalGradient(
                colors = listOf(
                    config.primaryColor.copy(alpha = effectiveAlpha),
                    config.peakColor.copy(alpha = effectiveAlpha),
                    config.secondaryColor.copy(alpha = effectiveAlpha),
                ),
            )
            peakDrawColor = config.peakColor.copy(alpha = effectiveAlpha)
            cachedHeight = totalH
            cachedConfig = config
        }
        if (cachedDensity != density || strokeStyle == null) {
            strokeStyle = Stroke(
                width = 2.6f * density,
                cap = StrokeCap.Round,
            )
            cachedDensity = density
        }
    }
}

/**
 * 形态 7：平滑极光山脉波形 (AuroraMountain)。
 * 基于三次贝塞尔平滑流光曲线拟合 + 底部渐变填充 + 峰值星点。
 */
@Composable
fun AuroraMountainSpectrumOverlay(
    spectrum: FloatArray,
    spectrumState: State<FloatArray>? = null,
    visible: Boolean,
    isPlaying: Boolean,
    modifier: Modifier = Modifier,
) {
    val revealState = animateFloatAsState(
        targetValue = if (visible) 1f else 0f,
        animationSpec = tween(
            durationMillis = if (visible) 240 else 170,
            easing = FastOutSlowInEasing,
        ),
        label = "aurora-mountain-visualizer",
    )
    val motion = remember { DisplaySpectrumMotion() }
    val barsMotion = remember { BarsWithPeaksMotion(64) }
    val count = 48
    val drawCache = remember { AuroraDrawCache(count) }

    val context = LocalContext.current
    var config by remember { mutableStateOf(readAuroraVisualizerConfig()) }
    DisposableEffect(context) {
        val receiver = object : android.content.BroadcastReceiver() {
            override fun onReceive(ctx: android.content.Context?, intent: android.content.Intent?) {
                if (intent?.action == "com.rawsmusic.action.AUDIO_VISUALIZER_SETTING_CHANGED") {
                    config = readAuroraVisualizerConfig()
                }
            }
        }
        val filter = android.content.IntentFilter("com.rawsmusic.action.AUDIO_VISUALIZER_SETTING_CHANGED")
        ContextCompat.registerReceiver(
            context,
            receiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        onDispose {
            context.unregisterReceiver(receiver)
        }
    }

    val shouldMount by remember(visible) {
        derivedStateOf {
            visible || revealState.value > 0.001f || motion.hasVisibleEnergy() || barsMotion.hasMotion()
        }
    }
    if (!shouldMount) {
        return
    }
    LyricMotionFrameRateHint(enabled = visible && isPlaying)

    Canvas(
        modifier = modifier
            .graphicsLayer { alpha = revealState.value }
            .audioVisualizerFrame(
                motion = motion,
                spectrum = spectrum,
                visible = visible,
                playing = isPlaying,
                spectrumState = spectrumState,
                extraAnimationActive = barsMotion::hasMotion,
            ),
    ) {
        if (size.width <= 0f || size.height <= 0f) return@Canvas

        val totalW = size.width
        val totalH = size.height

        barsMotion.advance(
            timeSeconds = motion.animationTimeSeconds,
            sourceLevels = motion.levels,
            activeCount = count,
            playing = isPlaying,
        )

        val currentConfig = config
        drawCache.ensure(totalH = totalH, density = density, config = currentConfig)

        val stepX = totalW / (count - 1)
        val topPaddingPx = 8f * density
        val usableH = totalH - topPaddingPx
        val pointX = drawCache.pointX
        val pointY = drawCache.pointY
        for (i in 0 until count) {
            val mag = barsMotion.displayBars[i]
            pointX[i] = i * stepX
            pointY[i] = totalH - (mag * usableH).coerceAtLeast(3f)
        }

        val path = drawCache.path
        val fillPath = drawCache.fillPath
        path.reset()
        fillPath.reset()

        path.moveTo(pointX[0], pointY[0])
        fillPath.moveTo(0f, totalH)
        fillPath.lineTo(pointX[0], pointY[0])

        for (i in 0 until count - 1) {
            val x0 = pointX[i]
            val y0 = pointY[i]
            val x1 = pointX[i + 1]
            val y1 = pointY[i + 1]
            val cx = (x0 + x1) * 0.5f
            path.cubicTo(cx, y0, cx, y1, x1, y1)
            fillPath.cubicTo(cx, y0, cx, y1, x1, y1)
        }

        fillPath.lineTo(totalW, totalH)
        fillPath.close()

        // 1. 底部半透明垂直渐变填充
        drawCache.fillBrush?.let { brush ->
            drawPath(
                path = fillPath,
                brush = brush,
            )
        }

        // 2. 顶部平滑流光描边光带
        val strokeBrush = drawCache.strokeBrush
        val strokeStyle = drawCache.strokeStyle
        if (strokeBrush != null && strokeStyle != null) {
            drawPath(
                path = path,
                brush = strokeBrush,
                style = strokeStyle,
            )
        }

        // 3. 极值浮标星点 (Peak Points)
        if (currentConfig.peakDecayEnabled) {
            val peakOffsetPx = 4f * density
            val peakRadiusPx = 2.0f * density
            val peakColor = drawCache.peakDrawColor
            for (i in 0 until count step 2) {
                val peak = barsMotion.displayPeaks[i]
                if (peak > 0.05f) {
                    val peakY = (totalH - (peak * usableH) - peakOffsetPx).coerceAtLeast(2f)
                    drawCircle(
                        color = peakColor,
                        radius = peakRadiusPx,
                        center = Offset(pointX[i], peakY),
                    )
                }
            }
        }
    }
}
