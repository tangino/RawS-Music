package com.rawsmusic.core.ui.widget.player

import android.graphics.LinearGradient
import android.graphics.Paint as AndroidPaint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Shader
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.platform.InspectorInfo
import android.view.Choreographer
import androidx.compose.ui.graphics.graphicsLayer
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

import androidx.annotation.StringRes
import com.rawsmusic.core.ui.R

private const val MONO_BAND_COUNT = 112
private const val PARTICLE_COUNT = 280
private const val PARTICLE_TRAIL_HISTORY = 4

enum class AudioVisualizerStyle(val value: Int) {
    Spectrum(0),
    Particle(1),
    ParticleTrails(2),
    PulseRings(3),
    EnergyRibbon(4),
    Ripple(5),
    AuroraMountain(7);

    @get:StringRes
    val titleRes: Int
        get() = when (this) {
            Spectrum -> R.string.player_more_visualizer_spectrum
            Particle -> R.string.player_more_visualizer_particle
            ParticleTrails -> R.string.player_more_visualizer_particle_trails
            PulseRings -> R.string.player_more_visualizer_pulse_rings
            EnergyRibbon -> R.string.player_more_visualizer_energy_ribbon
            Ripple -> R.string.player_more_visualizer_ripple
            AuroraMountain -> R.string.player_more_visualizer_aurora_mountain
        }

    companion object {
        fun from(value: Int): AudioVisualizerStyle =
            entries.firstOrNull { it.value == value } ?: Spectrum
    }
}

enum class AudioVisualizerParticleColorMode(val value: Int) {
    White(0),
    Rainbow(1);

    companion object {
        fun from(value: Int): AudioVisualizerParticleColorMode =
            entries.firstOrNull { it.value == value } ?: White
    }
}

val LocalAudioVisualizerStyle = staticCompositionLocalOf { AudioVisualizerStyle.Spectrum }
val LocalAudioVisualizerStyleChange =
    staticCompositionLocalOf<(AudioVisualizerStyle) -> Unit> { {} }
val LocalAudioVisualizerParticleColorMode =
    staticCompositionLocalOf { AudioVisualizerParticleColorMode.White }

internal class DisplaySpectrumMotion {
    val levels = FloatArray(MONO_BAND_COUNT)
    var animationTimeSeconds: Float = 0f

    private val velocities = FloatArray(MONO_BAND_COUNT)
    private val targets = FloatArray(MONO_BAND_COUNT)
    private val spatialScratch = FloatArray(MONO_BAND_COUNT)

    fun updateTarget(source: FloatArray, enabled: Boolean) {
        val count = if (enabled) min(source.size, targets.size) else 0
        for (index in targets.indices) {
            val raw = if (index < count) source[index].coerceIn(0f, 1f) else 0f
            // Keep the display stable between adjacent logarithmic bins without hiding attacks.
            val previous = if (index > 0 && index - 1 < count) source[index - 1].coerceIn(0f, 1f) else raw
            val next = if (index + 1 < count) source[index + 1].coerceIn(0f, 1f) else raw
            spatialScratch[index] = (raw * 0.72f + previous * 0.14f + next * 0.14f)
                .coerceIn(0f, 1f)
        }
        spatialScratch.copyInto(targets)
    }

    /**
     * Critically damped second-order spring (exact analytical solution).
     *
     * Unlike first-order exponential tracking (which jumps ~40-65% on the first frame and creates
     * sharp velocity discontinuities at peaks that look choppy/low-FPS), a critically damped spring
     * keeps C1 velocity continuity across peaks and valleys with zero overshoot and identical
     * trajectories at 60/90/120 Hz.
     */
    fun advance(deltaSeconds: Float, playing: Boolean) {
        val dt = deltaSeconds.coerceIn(1f / 240f, 1f / 20f)
        animationTimeSeconds = (animationTimeSeconds + dt) % 4096f

        val omegaAttack = 42f
        val omegaRelease = if (playing) 17f else 9f
        val expAttack = exp((-omegaAttack * dt).toDouble()).toFloat()
        val expRelease = exp((-omegaRelease * dt).toDouble()).toFloat()

        for (index in levels.indices) {
            val target = targets[index]
            val level = levels[index]
            val velocity = velocities[index]
            val rising = target > level
            val omega = if (rising) omegaAttack else omegaRelease
            val decay = if (rising) expAttack else expRelease

            val disp = level - target
            val temp = velocity + omega * disp
            var nextLevel = target + (disp + temp * dt) * decay
            var nextVelocity = (velocity - temp * omega * dt) * decay

            if (nextLevel <= 0.0005f && target <= 0.0005f) {
                nextLevel = 0f
                nextVelocity = 0f
            } else if (nextLevel < 0f) {
                nextLevel = 0f
                nextVelocity = 0f
            } else if (nextLevel > 1f) {
                nextLevel = 1f
                nextVelocity = 0f
            }
            levels[index] = nextLevel
            velocities[index] = nextVelocity
        }
    }

    fun hasVisibleEnergy(): Boolean {
        for (index in levels.indices) {
            if (levels[index] > 0.002f || abs(velocities[index]) > 0.005f) return true
        }
        return false
    }
}

private class ParticleFieldLayout {
    val baseX = FloatArray(PARTICLE_COUNT)
    val depth = FloatArray(PARTICLE_COUNT)
    val floorOffsetDp = FloatArray(PARTICLE_COUNT)
    val radiusScale = FloatArray(PARTICLE_COUNT)
    val launchBias = FloatArray(PARTICLE_COUNT)
    val driftDirection = FloatArray(PARTICLE_COUNT)
    val band = IntArray(PARTICLE_COUNT)
    val heightDp = FloatArray(PARTICLE_COUNT)
    val velocityYDp = FloatArray(PARTICLE_COUNT)
    val offsetXDp = FloatArray(PARTICLE_COUNT)
    val velocityXDp = FloatArray(PARTICLE_COUNT)
    val rainbowArgb = IntArray(PARTICLE_COUNT)
    val trailHeightDp = FloatArray(PARTICLE_COUNT * PARTICLE_TRAIL_HISTORY)
    val trailOffsetXDp = FloatArray(PARTICLE_COUNT * PARTICLE_TRAIL_HISTORY)

    private val previousBandEnergy = FloatArray(MONO_BAND_COUNT)
    private var previousBass = 0f
    private var lastTimeSeconds = Float.NaN
    private val lastLaunchSeconds = FloatArray(PARTICLE_COUNT) { -10f }
    private var trailCursor = 0

    init {
        var seed = 0x5EED1234
        fun nextUnit(): Float {
            seed = seed * 1664525 + 1013904223
            return ((seed ushr 8) and 0x00FFFFFF) / 16777215f
        }
        for (index in 0 until PARTICLE_COUNT) {
            baseX[index] = nextUnit()
            depth[index] = 0.38f + nextUnit() * 0.62f
            floorOffsetDp[index] = nextUnit() * 4.2f
            radiusScale[index] = 0.70f + nextUnit() * 0.82f
            launchBias[index] = nextUnit()
            driftDirection[index] = nextUnit() * 2f - 1f
            band[index] = (baseX[index] * (MONO_BAND_COUNT - 1))
                .roundToInt()
                .coerceIn(0, MONO_BAND_COUNT - 1)
            rainbowArgb[index] = Color.hsv(
                hue = 8f + baseX[index] * 312f,
                saturation = 0.88f,
                value = 1f,
            ).toArgb()
        }
    }

    fun advance(timeSeconds: Float, levels: FloatArray, playing: Boolean) {
        val rawDt = if (lastTimeSeconds.isNaN() || timeSeconds < lastTimeSeconds) {
            1f / 60f
        } else {
            timeSeconds - lastTimeSeconds
        }
        lastTimeSeconds = timeSeconds
        val dt = rawDt.coerceIn(1f / 240f, 1f / 20f)

        var bass = 0f
        for (index in 0 until 18) bass += levels[index]
        bass = (bass / 18f).coerceIn(0f, 1f)
        val bassOnset = (bass - previousBass).coerceAtLeast(0f)
        previousBass = bass

        val gravityDpPerSecond2 = 560f
        val horizontalDrag = exp((-dt * 3.4f).toDouble()).toFloat()

        for (index in 0 until PARTICLE_COUNT) {
            val sourceBand = band[index]
            val previousIndex = (sourceBand - 1).coerceAtLeast(0)
            val nextIndex = (sourceBand + 1).coerceAtMost(MONO_BAND_COUNT - 1)
            val localEnergy = (
                levels[sourceBand] * 0.70f +
                    levels[previousIndex] * 0.15f +
                    levels[nextIndex] * 0.15f
                ).coerceIn(0f, 1f)
            val onset = (localEnergy - previousBandEnergy[sourceBand]).coerceAtLeast(0f)
            val resting = heightDp[index] <= 0.05f && velocityYDp[index] <= 0f
            val sinceLaunch = timeSeconds - lastLaunchSeconds[index]
            val threshold = 0.055f + launchBias[index] * 0.09f
            val localTrigger =
                localEnergy > threshold &&
                    (
                        onset > 0.014f + launchBias[index] * 0.026f ||
                            (sinceLaunch > 0.12f + launchBias[index] * 0.14f && localEnergy > 0.19f)
                        )
            val bassTrigger =
                sourceBand < 34 &&
                    bass > 0.11f &&
                    bassOnset > 0.025f + launchBias[index] * 0.035f

            if (playing && resting && (localTrigger || bassTrigger)) {
                val frequencyTaper = 1f - (sourceBand / (MONO_BAND_COUNT - 1f)) * 0.18f
                val jumpVelocity = (
                    64f +
                        224f * localEnergy.pow(0.68f) +
                        310f * onset +
                        if (sourceBand < 34) 72f * bass else 0f
                    ) * frequencyTaper * (0.78f + depth[index] * 0.32f)
                velocityYDp[index] = jumpVelocity.coerceIn(58f, 370f)
                velocityXDp[index] +=
                    driftDirection[index] * (10f + 56f * onset + 18f * bassOnset)
                lastLaunchSeconds[index] = timeSeconds
            } else if (
                playing &&
                !resting &&
                onset > 0.07f &&
                velocityYDp[index] > -80f
            ) {
                velocityYDp[index] += (34f + onset * 92f) * (0.7f + depth[index] * 0.3f)
                velocityXDp[index] += driftDirection[index] * onset * 20f
            }

            velocityYDp[index] -= gravityDpPerSecond2 * dt
            heightDp[index] += velocityYDp[index] * dt
            velocityXDp[index] *= horizontalDrag
            offsetXDp[index] += velocityXDp[index] * dt

            if (heightDp[index] <= 0f) {
                heightDp[index] = 0f
                if (velocityYDp[index] < 0f) velocityYDp[index] = 0f
                offsetXDp[index] *= 0.90f
            }
            if (offsetXDp[index] > 24f) {
                offsetXDp[index] = 24f
                velocityXDp[index] = -abs(velocityXDp[index]) * 0.45f
            } else if (offsetXDp[index] < -24f) {
                offsetXDp[index] = -24f
                velocityXDp[index] = abs(velocityXDp[index]) * 0.45f
            }
        }

        for (index in 0 until MONO_BAND_COUNT) {
            previousBandEnergy[index] = levels[index]
        }
        trailCursor = (trailCursor + 1) % PARTICLE_TRAIL_HISTORY
        val trailBase = trailCursor * PARTICLE_COUNT
        for (index in 0 until PARTICLE_COUNT) {
            trailHeightDp[trailBase + index] = heightDp[index]
            trailOffsetXDp[trailBase + index] = offsetXDp[index]
        }
    }

    fun trailHeight(index: Int, framesAgo: Int): Float {
        val slot = (trailCursor - framesAgo + PARTICLE_TRAIL_HISTORY) % PARTICLE_TRAIL_HISTORY
        return trailHeightDp[slot * PARTICLE_COUNT + index]
    }

    fun trailOffsetX(index: Int, framesAgo: Int): Float {
        val slot = (trailCursor - framesAgo + PARTICLE_TRAIL_HISTORY) % PARTICLE_TRAIL_HISTORY
        return trailOffsetXDp[slot * PARTICLE_COUNT + index]
    }

    fun hasMotion(): Boolean {
        for (index in 0 until PARTICLE_COUNT) {
            if (
                heightDp[index] > 0.15f ||
                abs(velocityYDp[index]) > 1f ||
                abs(velocityXDp[index]) > 1f
            ) {
                return true
            }
        }
        return false
    }
}

private const val PULSE_RING_COUNT = 7

private class PulseRingState {
    val ageSeconds = FloatArray(PULSE_RING_COUNT) { -1f }
    val strength = FloatArray(PULSE_RING_COUNT)
    val originX = FloatArray(PULSE_RING_COUNT) { 0.5f }
    val colorArgb = IntArray(PULSE_RING_COUNT) { Color.White.toArgb() }

    private var previousBass = 0f
    private var lastTimeSeconds = Float.NaN
    private var lastSpawnTimeSeconds = -10f
    private var cursor = 0

    fun advance(timeSeconds: Float, levels: FloatArray, playing: Boolean) {
        val rawDt = if (lastTimeSeconds.isNaN() || timeSeconds < lastTimeSeconds) {
            1f / 60f
        } else {
            timeSeconds - lastTimeSeconds
        }
        lastTimeSeconds = timeSeconds
        val dt = rawDt.coerceIn(1f / 240f, 1f / 20f)
        for (index in 0 until PULSE_RING_COUNT) {
            if (ageSeconds[index] >= 0f) {
                ageSeconds[index] += dt
                if (ageSeconds[index] > 1.05f) ageSeconds[index] = -1f
            }
        }
        if (!playing) {
            previousBass *= 0.92f
            return
        }

        var bass = 0f
        var strongestBand = 0
        var strongest = 0f
        val lowCount = min(28, levels.size)
        for (index in 0 until lowCount) {
            val level = levels[index].coerceIn(0f, 1f)
            bass += level
            if (level > strongest) {
                strongest = level
                strongestBand = index
            }
        }
        bass = if (lowCount > 0) bass / lowCount else 0f
        val onset = (bass - previousBass).coerceAtLeast(0f)
        previousBass = bass
        if (
            bass > 0.10f &&
            onset > 0.018f &&
            timeSeconds - lastSpawnTimeSeconds > 0.085f
        ) {
            val slot = cursor
            cursor = (cursor + 1) % PULSE_RING_COUNT
            ageSeconds[slot] = 0f
            strength[slot] = (0.32f + bass * 0.90f + onset * 2.8f).coerceIn(0.32f, 1f)
            originX[slot] = (0.22f + strongestBand / 27f * 0.56f).coerceIn(0.18f, 0.82f)
            colorArgb[slot] = Color.hsv(
                hue = 8f + strongestBand / 27f * 78f,
                saturation = 0.88f,
                value = 1f,
            ).toArgb()
            lastSpawnTimeSeconds = timeSeconds
        }
    }

    fun hasMotion(): Boolean = ageSeconds.any { it >= 0f }
}

private const val RIPPLE_EVENT_COUNT = 10

private class RippleFieldState {
    val ageSeconds = FloatArray(RIPPLE_EVENT_COUNT) { -1f }
    val strength = FloatArray(RIPPLE_EVENT_COUNT)
    val originX = FloatArray(RIPPLE_EVENT_COUNT) { 0.5f }
    val colorArgb = IntArray(RIPPLE_EVENT_COUNT) { Color.White.toArgb() }

    private val previousBandEnergy = FloatArray(MONO_BAND_COUNT)
    private var lastTimeSeconds = Float.NaN
    private var lastSpawnTimeSeconds = -10f
    private var cursor = 0

    fun advance(timeSeconds: Float, levels: FloatArray, playing: Boolean) {
        val rawDt = if (lastTimeSeconds.isNaN() || timeSeconds < lastTimeSeconds) {
            1f / 60f
        } else {
            timeSeconds - lastTimeSeconds
        }
        lastTimeSeconds = timeSeconds
        val dt = rawDt.coerceIn(1f / 240f, 1f / 20f)
        for (index in 0 until RIPPLE_EVENT_COUNT) {
            if (ageSeconds[index] >= 0f) {
                ageSeconds[index] += dt
                if (ageSeconds[index] > 0.82f) ageSeconds[index] = -1f
            }
        }
        if (!playing) {
            for (index in 0 until min(levels.size, MONO_BAND_COUNT)) {
                previousBandEnergy[index] = levels[index]
            }
            return
        }

        var strongestOnset = 0f
        var strongestBand = 0
        val count = min(levels.size, MONO_BAND_COUNT)
        for (index in 0 until count) {
            val level = levels[index].coerceIn(0f, 1f)
            val onset = (level - previousBandEnergy[index]).coerceAtLeast(0f)
            if (onset > strongestOnset && level > 0.08f) {
                strongestOnset = onset
                strongestBand = index
            }
            previousBandEnergy[index] = level
        }
        if (
            strongestOnset > 0.032f &&
            timeSeconds - lastSpawnTimeSeconds > 0.070f
        ) {
            val slot = cursor
            cursor = (cursor + 1) % RIPPLE_EVENT_COUNT
            ageSeconds[slot] = 0f
            strength[slot] = (0.30f + strongestOnset * 4.2f).coerceIn(0.30f, 1f)
            originX[slot] = strongestBand / (MONO_BAND_COUNT - 1f)
            colorArgb[slot] = Color.hsv(
                hue = 8f + originX[slot] * 312f,
                saturation = 0.86f,
                value = 1f,
            ).toArgb()
            lastSpawnTimeSeconds = timeSeconds
        }
    }

    fun hasMotion(): Boolean = ageSeconds.any { it >= 0f }
}

/**
 * Direct draw-frame owner for one visualizer surface. The old path incremented Snapshot state every
 * display frame just to invalidate Canvas, forcing Recomposer work at 90/120 Hz. Keep spectrum
 * motion as plain render data and invalidate only this DrawModifierNode from Choreographer.
 */
private class AudioVisualizerFrameNode(
    var motion: DisplaySpectrumMotion,
    var spectrum: FloatArray,
    var spectrumState: State<FloatArray>?,
    var visible: Boolean,
    var playing: Boolean,
    var extraAnimationActive: (() -> Boolean)?,
) : Modifier.Node(), DrawModifierNode, Choreographer.FrameCallback {
    override val shouldAutoInvalidate: Boolean
        get() = false

    private var choreographer: Choreographer? = null
    private var callbackPosted = false
    private var lastFrameNs = 0L

    override fun onAttach() {
        super.onAttach()
        motion.updateTarget(currentSpectrum(), enabled = visible && playing)
        invalidateDraw()
        ensureFrameCallback()
    }

    override fun onDetach() {
        cancelFrameCallback()
        super.onDetach()
    }

    fun update(
        motion: DisplaySpectrumMotion,
        spectrum: FloatArray,
        spectrumState: State<FloatArray>?,
        visible: Boolean,
        playing: Boolean,
        extraAnimationActive: (() -> Boolean)?,
    ) {
        this.motion = motion
        this.spectrum = spectrum
        this.spectrumState = spectrumState
        this.visible = visible
        this.playing = playing
        this.extraAnimationActive = extraAnimationActive
        motion.updateTarget(currentSpectrum(), enabled = visible && playing)
        invalidateDraw()
        if (shouldRun()) ensureFrameCallback() else cancelFrameCallback()
    }

    override fun ContentDrawScope.draw() = drawContent()

    override fun doFrame(frameTimeNanos: Long) {
        callbackPosted = false
        if (!isAttached || !shouldRun()) return
        val deltaSeconds = if (lastFrameNs == 0L) {
            1f / 60f
        } else {
            ((frameTimeNanos - lastFrameNs) / 1_000_000_000f).coerceIn(1f / 240f, 1f / 20f)
        }
        lastFrameNs = frameTimeNanos
        // The FFT buffer is intentionally plain mutable render data. Re-sample it on the
        // Choreographer clock so a stable FloatArray reference does not require a Snapshot write.
        // A paused stream targets zero and releases to rest instead of keeping a 120 Hz loop alive.
        motion.updateTarget(currentSpectrum(), enabled = visible && playing)
        motion.advance(deltaSeconds, playing)
        invalidateDraw()
        ensureFrameCallback()
    }

    private fun shouldRun(): Boolean =
        (visible && playing) ||
            motion.hasVisibleEnergy() ||
            (extraAnimationActive?.invoke() == true)

    private fun currentSpectrum(): FloatArray = spectrumState?.value ?: spectrum

    private fun ensureFrameCallback() {
        if (!isAttached || callbackPosted || !shouldRun()) return
        val scheduler = choreographer ?: Choreographer.getInstance().also { choreographer = it }
        callbackPosted = true
        scheduler.postFrameCallback(this)
    }

    private fun cancelFrameCallback() {
        if (callbackPosted) {
            choreographer?.removeFrameCallback(this)
            callbackPosted = false
        }
        lastFrameNs = 0L
    }
}

private data class AudioVisualizerFrameElement(
    val motion: DisplaySpectrumMotion,
    val spectrum: FloatArray,
    val spectrumState: State<FloatArray>?,
    val visible: Boolean,
    val playing: Boolean,
    val extraAnimationActive: (() -> Boolean)?,
) : ModifierNodeElement<AudioVisualizerFrameNode>() {
    override fun create() =
        AudioVisualizerFrameNode(
            motion,
            spectrum,
            spectrumState,
            visible,
            playing,
            extraAnimationActive,
        )
    override fun update(node: AudioVisualizerFrameNode) =
        node.update(
            motion,
            spectrum,
            spectrumState,
            visible,
            playing,
            extraAnimationActive,
        )
    override fun InspectorInfo.inspectableProperties() { name = "audioVisualizerFrame" }
}

internal fun Modifier.audioVisualizerFrame(
    motion: DisplaySpectrumMotion,
    spectrum: FloatArray,
    visible: Boolean,
    playing: Boolean,
    spectrumState: State<FloatArray>? = null,
    extraAnimationActive: (() -> Boolean)? = null,
): Modifier = this then AudioVisualizerFrameElement(
    motion = motion,
    spectrum = spectrum,
    spectrumState = spectrumState,
    visible = visible,
    playing = playing,
    extraAnimationActive = extraAnimationActive,
)

enum class AudioVisualizerLayer {
    BehindArtwork,
    Foreground
}

private class SpectrumBarDrawCache {
    val haloPaint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG)
    val corePaint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG)
    val axisPaint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
        style = AndroidPaint.Style.STROKE
        strokeCap = AndroidPaint.Cap.ROUND
    }
    val sourceStart = IntArray(MONO_BAND_COUNT)
    val sourceEnd = IntArray(MONO_BAND_COUNT)
    val barHalfHeight = FloatArray(MONO_BAND_COUNT)
    val barHasHalo = BooleanArray(MONO_BAND_COUNT)

    private var cachedBarCount = -1
    private var cachedAxisY = Float.NaN
    private var cachedMaxHalfHeight = Float.NaN
    private var cachedTotalAlpha = Float.NaN

    fun ensureBandMapping(barCount: Int) {
        if (cachedBarCount == barCount) return
        cachedBarCount = barCount
        for (band in 0 until barCount) {
            val start = floor(band * MONO_BAND_COUNT.toFloat() / barCount)
                .toInt()
                .coerceIn(0, MONO_BAND_COUNT - 1)
            val end = ceil((band + 1) * MONO_BAND_COUNT.toFloat() / barCount)
                .toInt()
                .coerceIn(start + 1, MONO_BAND_COUNT)
            sourceStart[band] = start
            sourceEnd[band] = end
        }
    }

    fun ensureCoreShader(axisY: Float, maximumHalfHeight: Float, totalAlpha: Float) {
        if (
            cachedAxisY == axisY &&
            cachedMaxHalfHeight == maximumHalfHeight &&
            cachedTotalAlpha == totalAlpha &&
            corePaint.shader != null
        ) {
            return
        }
        cachedAxisY = axisY
        cachedMaxHalfHeight = maximumHalfHeight
        cachedTotalAlpha = totalAlpha
        val a70 = ((0.70f * totalAlpha).coerceIn(0f, 1f) * 255f + 0.5f).toInt() shl 24 or 0x00FFFFFF
        val a88 = ((0.88f * totalAlpha).coerceIn(0f, 1f) * 255f + 0.5f).toInt() shl 24 or 0x00FFFFFF
        val a98 = ((0.98f * totalAlpha).coerceIn(0f, 1f) * 255f + 0.5f).toInt() shl 24 or 0x00FFFFFF
        corePaint.shader = LinearGradient(
            0f,
            axisY - maximumHalfHeight,
            0f,
            axisY + maximumHalfHeight,
            intArrayOf(a70, a88, a98, a88, a70),
            floatArrayOf(0.00f, 0.37f, 0.50f, 0.63f, 1.00f),
            Shader.TileMode.CLAMP,
        )
        haloPaint.color = (((0.07f * totalAlpha).coerceIn(0f, 1f) * 255f + 0.5f).toInt() shl 24) or 0x00FFFFFF
    }
}

private class ParticleDrawCache {
    val corePaint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG)
    val plusPaint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.ADD)
    }
    val drawX = FloatArray(PARTICLE_COUNT)
    val drawY = FloatArray(PARTICLE_COUNT)
    val drawRadius = FloatArray(PARTICLE_COUNT)
    val drawAlpha = FloatArray(PARTICLE_COUNT)
    val drawGlowStrength = FloatArray(PARTICLE_COUNT)
    val drawGlowRgb = IntArray(PARTICLE_COUNT)
}

private class RingStrokeDrawCache {
    val plusPaint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
        style = AndroidPaint.Style.STROKE
        xfermode = PorterDuffXfermode(PorterDuff.Mode.ADD)
    }
    val corePaint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
        style = AndroidPaint.Style.STROKE
    }
}

private inline fun argbWithAlpha(rgb: Int, alpha: Float): Int {
    val a = (alpha.coerceIn(0f, 1f) * 255f + 0.5f).toInt()
    return (a shl 24) or (rgb and 0x00FFFFFF)
}

private fun lerpRgbToWhite(rgb: Int, fraction: Float): Int {
    val t = fraction.coerceIn(0f, 1f)
    if (t <= 0.0001f) return rgb and 0x00FFFFFF
    val r = (rgb ushr 16) and 0xFF
    val g = (rgb ushr 8) and 0xFF
    val b = rgb and 0xFF
    val outR = (r + (255 - r) * t + 0.5f).toInt().coerceIn(0, 255)
    val outG = (g + (255 - g) * t + 0.5f).toInt().coerceIn(0, 255)
    val outB = (b + (255 - b) * t + 0.5f).toInt().coerceIn(0, 255)
    return (outR shl 16) or (outG shl 8) or outB
}

/**
 * Mirrored inverted FFT presentation.
 *
 * Native input is a single mono FFT. The same logarithmic spectrum is mirrored from the centre
 * toward both sides and each column expands above and below one horizontal axis. Rendering follows
 * the display Choreographer, so 90/120 Hz devices interpolate smoothly between native snapshots.
 */
@Composable
fun AlbumArtworkSpectrumOverlay(
    spectrum: FloatArray,
    spectrumState: State<FloatArray>? = null,
    visible: Boolean,
    isPlaying: Boolean,
    layer: AudioVisualizerLayer,
    modifier: Modifier = Modifier
) {
    val revealState = animateFloatAsState(
        targetValue = if (visible) 1f else 0f,
        animationSpec = tween(
            durationMillis = if (visible) 260 else 170,
            easing = FastOutSlowInEasing
        ),
        label = "album-spectrum-layer"
    )
    val motion = remember { DisplaySpectrumMotion() }
    val drawCache = remember { SpectrumBarDrawCache() }
    val shouldMount by remember(visible) {
        derivedStateOf {
            visible || revealState.value > 0.001f || motion.hasVisibleEnergy()
        }
    }

    if (!shouldMount) return
    LyricMotionFrameRateHint(enabled = visible && isPlaying)

    Box(
        modifier = modifier.graphicsLayer { alpha = revealState.value }
    ) {
        Canvas(
            modifier = Modifier
                .matchParentSize()
                .audioVisualizerFrame(
                    motion = motion,
                    spectrum = spectrum,
                    spectrumState = spectrumState,
                    visible = visible,
                    playing = isPlaying,
                )
        ) {
            if (size.width <= 0f || size.height <= 0f) return@Canvas

            val foreground = layer == AudioVisualizerLayer.Foreground

            val widthDp = size.width / density
            val barCount = (widthDp / if (foreground) 3.2f else 3.0f)
                .roundToInt()
                .coerceIn(72, MONO_BAND_COUNT)
            val availableWidth = size.width
            if (availableWidth <= 0f) return@Canvas

            val slotWidth = availableWidth / barCount
            val barWidth = (slotWidth * if (foreground) 0.34f else 0.40f)
                .coerceIn(0.55f * density, 1.15f * density)
            val haloWidth = (barWidth * 1.32f).coerceAtMost(slotWidth * 0.58f)
            val barHalfW = barWidth * 0.5f
            val haloHalfW = haloWidth * 0.5f
            val axisY = size.height * if (foreground) 0.535f else 0.555f
            val maximumHalfHeight = size.height * if (foreground) 0.465f else 0.42f
            val minimumHalfHeight = (if (foreground) 1.0f else 1.35f) * density
            val layerAlpha = if (foreground) 0.96f else 0.72f
            val pausedAlpha = if (isPlaying) 1f else 0.86f
            val totalAlpha = layerAlpha * pausedAlpha

            drawCache.ensureBandMapping(barCount)
            drawCache.ensureCoreShader(axisY, maximumHalfHeight, totalAlpha)

            val levels = motion.levels
            val sourceStarts = drawCache.sourceStart
            val sourceEnds = drawCache.sourceEnd
            val barHalfHeights = drawCache.barHalfHeight
            val barHasHalos = drawCache.barHasHalo

            for (band in 0 until barCount) {
                val sStart = sourceStarts[band]
                val sEnd = sourceEnds[band]
                var maximum = 0f
                var squareSum = 0f
                for (sourceBand in sStart until sEnd) {
                    val value = levels[sourceBand].coerceIn(0f, 1f)
                    if (value > maximum) maximum = value
                    squareSum += value * value
                }
                val count = sEnd - sStart
                val rms = if (count > 0) sqrt(squareSum / count) else 0f
                val level = (maximum * 0.76f + rms * 0.24f).coerceIn(0f, 1f)
                val gated = ((level - 0.012f) / 0.988f).coerceIn(0f, 1f)
                val shaped = gated.pow(1.05f)
                barHalfHeights[band] = minimumHalfHeight + maximumHalfHeight * shaped
                barHasHalos[band] = shaped > 0.01f
            }

            val nativeCanvas = drawContext.canvas.nativeCanvas
            val haloExtraY = 0.5f * density

            // Pass 1: 批量绘制所有 Halo，减少 Paint/Shader 状态切换
            val haloPaint = drawCache.haloPaint
            for (band in 0 until barCount) {
                if (!barHasHalos[band]) continue
                val x = (band + 0.5f) * slotWidth
                val halfH = barHalfHeights[band]
                nativeCanvas.drawRoundRect(
                    x - haloHalfW,
                    axisY - halfH - haloExtraY,
                    x + haloHalfW,
                    axisY + halfH + haloExtraY,
                    haloHalfW,
                    haloHalfW,
                    haloPaint,
                )
            }

            // Pass 2: 批量绘制所有 Core 柱体
            val corePaint = drawCache.corePaint
            for (band in 0 until barCount) {
                val x = (band + 0.5f) * slotWidth
                val halfH = barHalfHeights[band]
                nativeCanvas.drawRoundRect(
                    x - barHalfW,
                    axisY - halfH,
                    x + barHalfW,
                    axisY + halfH,
                    barHalfW,
                    barHalfW,
                    corePaint,
                )
            }

            // Pass 3: 绘制水平中轴线
            val axisPaint = drawCache.axisPaint
            axisPaint.color = argbWithAlpha(0x00FFFFFF, if (foreground) 0.16f else 0.09f)
            axisPaint.strokeWidth = 0.7f * density
            nativeCanvas.drawLine(0f, axisY, size.width, axisY, axisPaint)
        }
    }
}

/**
 * Bottom particle field driven by the same smoothed 112-band spectrum as the original visualizer.
 *
 * Particle topology is allocated once. The display hot path only samples Float arrays and issues
 * batched native Canvas draw calls split by BlendMode, keeping GPU state switches to 2 per frame.
 */
@Composable
fun BottomParticleSpectrumOverlay(
    spectrum: FloatArray,
    spectrumState: State<FloatArray>? = null,
    visible: Boolean,
    isPlaying: Boolean,
    showTrails: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val revealState = animateFloatAsState(
        targetValue = if (visible) 1f else 0f,
        animationSpec = tween(
            durationMillis = if (visible) 240 else 170,
            easing = FastOutSlowInEasing,
        ),
        label = "bottom-particle-visualizer",
    )
    val motion = remember { DisplaySpectrumMotion() }
    val particles = remember { ParticleFieldLayout() }
    val drawCache = remember { ParticleDrawCache() }
    val particleColorMode = LocalAudioVisualizerParticleColorMode.current
    val shouldMount by remember(visible) {
        derivedStateOf {
            visible || revealState.value > 0.001f || motion.hasVisibleEnergy() || particles.hasMotion()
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
                extraAnimationActive = particles::hasMotion,
            ),
    ) {
        if (size.width <= 0f || size.height <= 0f) return@Canvas

        particles.advance(
            timeSeconds = motion.animationTimeSeconds,
            levels = motion.levels,
            playing = isPlaying,
        )
        var bassSum = 0f
        for (index in 0 until 18) bassSum += motion.levels[index]
        val bass = (bassSum / 18f).coerceIn(0f, 1f)
        val baseRadius = 0.68f * density
        val floorY = size.height - 5f * density
        val isRainbow = particleColorMode == AudioVisualizerParticleColorMode.Rainbow
        val nativeCanvas = drawContext.canvas.nativeCanvas
        val corePaint = drawCache.corePaint
        val plusPaint = drawCache.plusPaint
        val drawX = drawCache.drawX
        val drawY = drawCache.drawY
        val drawRadius = drawCache.drawRadius
        val drawAlpha = drawCache.drawAlpha
        val drawGlowStrength = drawCache.drawGlowStrength
        val drawGlowRgb = drawCache.drawGlowRgb

        // Pass 1: 计算本帧粒子几何并批量绘制全部 SrcOver 粒子核心（零 BlendMode 切换）
        for (index in 0 until PARTICLE_COUNT) {
            val level = motion.levels[particles.band[index]].coerceIn(0f, 1f)
            val depth = particles.depth[index]
            val x = (
                particles.baseX[index] * size.width +
                    particles.offsetXDp[index] * density
                ).coerceIn(0f, size.width)
            val y = (
                floorY -
                    (particles.floorOffsetDp[index] + particles.heightDp[index]) * density
                ).coerceIn(0f, floorY)
            val shaped = sqrt(level)
            val airborne = (particles.heightDp[index] / 96f).coerceIn(0f, 1f)
            val radius = baseRadius *
                particles.radiusScale[index] *
                (0.88f + shaped * 1.10f + airborne * 0.10f)
            val alpha = (
                0.10f +
                    depth * 0.12f +
                    shaped * 0.38f +
                    bass * 0.045f -
                    airborne * 0.05f
                ).coerceIn(0.08f, 0.68f)
            val glowRgb = if (isRainbow) particles.rainbowArgb[index] and 0x00FFFFFF else 0x00FFFFFF
            val glowStrength = (
                shaped * 0.82f +
                    bass * 0.10f +
                    airborne * 0.08f
                ).coerceIn(0f, 1f)

            drawX[index] = x
            drawY[index] = y
            drawRadius[index] = radius
            drawAlpha[index] = alpha
            drawGlowStrength[index] = glowStrength
            drawGlowRgb[index] = glowRgb

            val coreRgb = if (isRainbow) {
                lerpRgbToWhite(glowRgb, ((glowStrength - 0.34f) / 0.54f).coerceIn(0f, 1f))
            } else {
                0x00FFFFFF
            }
            corePaint.color = argbWithAlpha(coreRgb, alpha)
            nativeCanvas.drawCircle(x, y, radius, corePaint)
        }

        // Pass 2: 批量绘制全部 BlendMode.Plus 拖尾与多层光晕（同一 ADD Xfermode，最大化 GPU 批处理）
        for (index in 0 until PARTICLE_COUNT) {
            val glowStrength = drawGlowStrength[index]
            val alpha = drawAlpha[index]
            val radius = drawRadius[index]
            val glowRgb = drawGlowRgb[index]

            if (
                showTrails &&
                particles.heightDp[index] > 4f &&
                (glowStrength > 0.12f || abs(particles.velocityYDp[index]) > 42f)
            ) {
                val particleBaseX = particles.baseX[index] * size.width
                val floorOffset = particles.floorOffsetDp[index]
                for (framesAgo in PARTICLE_TRAIL_HISTORY - 1 downTo 1) {
                    val trailAlpha =
                        alpha * (0.018f + (PARTICLE_TRAIL_HISTORY - framesAgo) * 0.020f)
                    val trailX = (
                        particleBaseX +
                            particles.trailOffsetX(index, framesAgo) * density
                        ).coerceIn(0f, size.width)
                    val trailY = (
                        floorY -
                            (floorOffset + particles.trailHeight(index, framesAgo)) * density
                        ).coerceIn(0f, floorY)
                    plusPaint.color = argbWithAlpha(glowRgb, trailAlpha)
                    nativeCanvas.drawCircle(
                        trailX,
                        trailY,
                        radius * (0.66f + framesAgo * 0.07f),
                        plusPaint,
                    )
                }
            }

            if (glowStrength > 0.13f) {
                val x = drawX[index]
                val y = drawY[index]
                if (glowStrength > 0.52f) {
                    plusPaint.color = argbWithAlpha(glowRgb, alpha * 0.018f * glowStrength)
                    nativeCanvas.drawCircle(x, y, radius * 5.20f, plusPaint)
                }
                if (glowStrength > 0.30f) {
                    plusPaint.color = argbWithAlpha(glowRgb, alpha * 0.050f * glowStrength)
                    nativeCanvas.drawCircle(x, y, radius * 3.35f, plusPaint)
                }
                plusPaint.color = argbWithAlpha(glowRgb, alpha * 0.115f * glowStrength)
                nativeCanvas.drawCircle(x, y, radius * 1.90f, plusPaint)
            }
        }
    }
}

@Composable
fun PulseRingSpectrumOverlay(
    spectrum: FloatArray,
    spectrumState: State<FloatArray>? = null,
    visible: Boolean,
    isPlaying: Boolean,
    modifier: Modifier = Modifier,
) {
    val revealState = animateFloatAsState(
        targetValue = if (visible) 1f else 0f,
        animationSpec = tween(if (visible) 180 else 150),
        label = "pulse-ring-visualizer",
    )
    val motion = remember { DisplaySpectrumMotion() }
    val rings = remember { PulseRingState() }
    val drawCache = remember { RingStrokeDrawCache() }
    val colorMode = LocalAudioVisualizerParticleColorMode.current
    val shouldMount by remember(visible) {
        derivedStateOf {
            visible || revealState.value > 0.001f || motion.hasVisibleEnergy() || rings.hasMotion()
        }
    }

    if (!shouldMount) return
    LyricMotionFrameRateHint(enabled = visible && isPlaying)

    Canvas(
        modifier = modifier
            .graphicsLayer { alpha = revealState.value }
            .audioVisualizerFrame(
                motion = motion,
                spectrum = spectrum,
                spectrumState = spectrumState,
                visible = visible,
                playing = isPlaying,
                extraAnimationActive = rings::hasMotion,
            ),
    ) {
        if (size.width <= 0f || size.height <= 0f) return@Canvas
        rings.advance(motion.animationTimeSeconds, motion.levels, isPlaying)
        val centerY = size.height - 7f * density
        val isRainbow = colorMode == AudioVisualizerParticleColorMode.Rainbow
        val nativeCanvas = drawContext.canvas.nativeCanvas
        val plusPaint = drawCache.plusPaint
        val corePaint = drawCache.corePaint

        // Pass 1: 全部 Plus 外光晕环
        for (index in 0 until PULSE_RING_COUNT) {
            val age = rings.ageSeconds[index]
            if (age < 0f) continue
            val progress = (age / 1.05f).coerceIn(0f, 1f)
            val eased = 1f - (1f - progress) * (1f - progress)
            val fade = (1f - progress).pow(1.7f)
            val strength = rings.strength[index]
            val radius = 10f * density + size.width * (0.16f + 0.60f * eased)
            val cx = rings.originX[index] * size.width
            val rgb = if (isRainbow) rings.colorArgb[index] and 0x00FFFFFF else 0x00FFFFFF
            plusPaint.color = argbWithAlpha(rgb, 0.035f * fade * strength)
            plusPaint.strokeWidth = (7.0f - progress * 3.0f) * density
            nativeCanvas.drawCircle(cx, centerY, radius, plusPaint)
        }

        // Pass 2: 全部 SrcOver 主环
        for (index in 0 until PULSE_RING_COUNT) {
            val age = rings.ageSeconds[index]
            if (age < 0f) continue
            val progress = (age / 1.05f).coerceIn(0f, 1f)
            val eased = 1f - (1f - progress) * (1f - progress)
            val fade = (1f - progress).pow(1.7f)
            val strength = rings.strength[index]
            val radius = 10f * density + size.width * (0.16f + 0.60f * eased)
            val cx = rings.originX[index] * size.width
            val rgb = if (isRainbow) {
                lerpRgbToWhite(rings.colorArgb[index] and 0x00FFFFFF, (strength * 0.42f).coerceIn(0f, 0.42f))
            } else {
                0x00FFFFFF
            }
            corePaint.color = argbWithAlpha(rgb, 0.26f * fade * strength)
            corePaint.strokeWidth = (1.15f + strength * 0.8f) * density
            nativeCanvas.drawCircle(cx, centerY, radius, corePaint)
        }
    }
}

@Composable
fun EnergyRibbonSpectrumOverlay(
    spectrum: FloatArray,
    spectrumState: State<FloatArray>? = null,
    visible: Boolean,
    isPlaying: Boolean,
    modifier: Modifier = Modifier,
) {
    val revealState = animateFloatAsState(
        targetValue = if (visible) 1f else 0f,
        animationSpec = tween(if (visible) 220 else 160),
        label = "energy-ribbon-visualizer",
    )
    val motion = remember { DisplaySpectrumMotion() }
    val path = remember { Path() }
    val colorMode = LocalAudioVisualizerParticleColorMode.current
    val rainbowBrush = remember {
        Brush.horizontalGradient(
            listOf(
                Color.hsv(8f, 0.86f, 1f),
                Color.hsv(55f, 0.84f, 1f),
                Color.hsv(126f, 0.82f, 1f),
                Color.hsv(190f, 0.84f, 1f),
                Color.hsv(252f, 0.82f, 1f),
                Color.hsv(320f, 0.84f, 1f),
            )
        )
    }
    val density = androidx.compose.ui.platform.LocalDensity.current.density
    val glowStroke = remember(density) { Stroke(width = 10f * density, cap = StrokeCap.Round) }
    val rainbowMidStroke = remember(density) { Stroke(width = 3.8f * density, cap = StrokeCap.Round) }
    val whiteMidStroke = remember(density) { Stroke(width = 3.2f * density, cap = StrokeCap.Round) }
    val coreStroke = remember(density) { Stroke(width = 0.95f * density, cap = StrokeCap.Round) }
    val shouldMount by remember(visible) {
        derivedStateOf {
            visible || revealState.value > 0.001f || motion.hasVisibleEnergy()
        }
    }

    if (!shouldMount) return
    LyricMotionFrameRateHint(enabled = visible && isPlaying)

    Canvas(
        modifier = modifier
            .graphicsLayer { alpha = revealState.value }
            .audioVisualizerFrame(
                motion = motion,
                spectrum = spectrum,
                spectrumState = spectrumState,
                visible = visible,
                playing = isPlaying,
            ),
    ) {
        if (size.width <= 0f || size.height <= 0f) return@Canvas
        val samples = 64
        val baseline = size.height * 0.79f
        val amplitude = size.height * 0.56f
        val time = motion.animationTimeSeconds
        path.reset()
        for (sample in 0 until samples) {
            val fraction = sample / (samples - 1f)
            val band = (fraction * (MONO_BAND_COUNT - 1)).roundToInt()
                .coerceIn(0, MONO_BAND_COUNT - 1)
            val level = motion.levels[band].coerceIn(0f, 1f)
            val gated = ((level - 0.010f) / 0.990f).coerceIn(0f, 1f)
            val shaped = gated.pow(0.88f)
            val microMotion = sin(time * 2.0f + sample * 0.31f) *
                2.0f * density * shaped
            val x = fraction * size.width
            val y = baseline - shaped * amplitude - microMotion
            if (sample == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }

        if (colorMode == AudioVisualizerParticleColorMode.Rainbow) {
            drawPath(
                path = path,
                brush = rainbowBrush,
                alpha = 0.055f,
                style = glowStroke,
                blendMode = BlendMode.Plus,
            )
            drawPath(
                path = path,
                brush = rainbowBrush,
                alpha = 0.32f,
                style = rainbowMidStroke,
            )
        } else {
            drawPath(
                path = path,
                color = Color.White.copy(alpha = 0.045f),
                style = glowStroke,
                blendMode = BlendMode.Plus,
            )
            drawPath(
                path = path,
                color = Color.White.copy(alpha = 0.42f),
                style = whiteMidStroke,
            )
        }
        drawPath(
            path = path,
            color = Color.White.copy(alpha = 0.60f),
            style = coreStroke,
        )
    }
}

@Composable
fun RippleSpectrumOverlay(
    spectrum: FloatArray,
    spectrumState: State<FloatArray>? = null,
    visible: Boolean,
    isPlaying: Boolean,
    modifier: Modifier = Modifier,
) {
    val revealState = animateFloatAsState(
        targetValue = if (visible) 1f else 0f,
        animationSpec = tween(if (visible) 180 else 150),
        label = "ripple-visualizer",
    )
    val motion = remember { DisplaySpectrumMotion() }
    val ripples = remember { RippleFieldState() }
    val drawCache = remember { RingStrokeDrawCache() }
    val colorMode = LocalAudioVisualizerParticleColorMode.current
    val shouldMount by remember(visible) {
        derivedStateOf {
            visible || revealState.value > 0.001f || motion.hasVisibleEnergy() || ripples.hasMotion()
        }
    }

    if (!shouldMount) return
    LyricMotionFrameRateHint(enabled = visible && isPlaying)

    Canvas(
        modifier = modifier
            .graphicsLayer { alpha = revealState.value }
            .audioVisualizerFrame(
                motion = motion,
                spectrum = spectrum,
                spectrumState = spectrumState,
                visible = visible,
                playing = isPlaying,
                extraAnimationActive = ripples::hasMotion,
            ),
    ) {
        if (size.width <= 0f || size.height <= 0f) return@Canvas
        ripples.advance(motion.animationTimeSeconds, motion.levels, isPlaying)
        val floorY = size.height - 8f * density
        val isRainbow = colorMode == AudioVisualizerParticleColorMode.Rainbow
        val nativeCanvas = drawContext.canvas.nativeCanvas
        val plusPaint = drawCache.plusPaint
        val corePaint = drawCache.corePaint
        plusPaint.strokeWidth = 5.2f * density
        corePaint.strokeWidth = 1.1f * density

        // Pass 1: 全部 Plus 外光晕波纹
        for (index in 0 until RIPPLE_EVENT_COUNT) {
            val age = ripples.ageSeconds[index]
            if (age < 0f) continue
            val progress = (age / 0.82f).coerceIn(0f, 1f)
            val fade = (1f - progress).pow(1.55f)
            val strength = ripples.strength[index]
            val cx = ripples.originX[index] * size.width
            val cy = floorY - progress * 18f * density
            val radius = (8f + progress * 92f) * density * (0.76f + strength * 0.34f)
            val rgb = if (isRainbow) ripples.colorArgb[index] and 0x00FFFFFF else 0x00FFFFFF
            plusPaint.color = argbWithAlpha(rgb, 0.045f * fade * strength)
            nativeCanvas.drawCircle(cx, cy, radius * 1.04f, plusPaint)
        }

        // Pass 2: 全部 SrcOver 主波纹
        for (index in 0 until RIPPLE_EVENT_COUNT) {
            val age = ripples.ageSeconds[index]
            if (age < 0f) continue
            val progress = (age / 0.82f).coerceIn(0f, 1f)
            val fade = (1f - progress).pow(1.55f)
            val strength = ripples.strength[index]
            val cx = ripples.originX[index] * size.width
            val cy = floorY - progress * 18f * density
            val radius = (8f + progress * 92f) * density * (0.76f + strength * 0.34f)
            val rgb = if (isRainbow) ripples.colorArgb[index] and 0x00FFFFFF else 0x00FFFFFF
            corePaint.color = argbWithAlpha(rgb, 0.31f * fade * strength)
            nativeCanvas.drawCircle(cx, cy, radius, corePaint)
        }
    }
}

@Composable
fun SharedRealtimeVisualizerOverlay(
    style: AudioVisualizerStyle,
    spectrum: FloatArray,
    spectrumState: State<FloatArray>? = null,
    visible: Boolean,
    isPlaying: Boolean,
    modifier: Modifier = Modifier,
) {
    Box(modifier = modifier) {
        BottomParticleSpectrumOverlay(
            spectrum = spectrum,
            spectrumState = spectrumState,
            visible = visible &&
                (style == AudioVisualizerStyle.Particle ||
                    style == AudioVisualizerStyle.ParticleTrails),
            isPlaying = isPlaying,
            showTrails = style == AudioVisualizerStyle.ParticleTrails,
            modifier = Modifier.matchParentSize(),
        )
        PulseRingSpectrumOverlay(
            spectrum = spectrum,
            spectrumState = spectrumState,
            visible = visible && style == AudioVisualizerStyle.PulseRings,
            isPlaying = isPlaying,
            modifier = Modifier.matchParentSize(),
        )
        EnergyRibbonSpectrumOverlay(
            spectrum = spectrum,
            spectrumState = spectrumState,
            visible = visible && style == AudioVisualizerStyle.EnergyRibbon,
            isPlaying = isPlaying,
            modifier = Modifier.matchParentSize(),
        )
        RippleSpectrumOverlay(
            spectrum = spectrum,
            spectrumState = spectrumState,
            visible = visible && style == AudioVisualizerStyle.Ripple,
            isPlaying = isPlaying,
            modifier = Modifier.matchParentSize(),
        )
        AuroraMountainSpectrumOverlay(
            spectrum = spectrum,
            spectrumState = spectrumState,
            visible = visible && style == AudioVisualizerStyle.AuroraMountain,
            isPlaying = isPlaying,
            modifier = Modifier.matchParentSize(),
        )
    }
}
