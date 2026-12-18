package com.rawsmusic.module.player.dsp

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 64-bit 双二阶 Pultec 风格低音增强处理器（对齐 Poweramp 实测低音增强频响曲线）：
 *
 * 1. Stage 1 — 高斜率低架（Low-Shelf, Q = 0.90）：
 *    在标称转折频率（默认 125 Hz）以下提供平直满额下潜与鼓点冲击力。
 * 2. Stage 2 — 浑浊区联动切口（Peaking Cut, f2 = 1.48 * f1, Q = 1.20）：
 *    仅在正向增强低音时按比例（-0.415x，最大 -5.5 dB）在 160~250 Hz 浑浊区做反向避让，
 *    消除低音鼓箱体与胸腔共鸣发闷，让低音扎实收紧且人声通透分离。
 *
 * 全程采用 64-bit Transposed Direct Form II (TDF-II) 运算，系数通过不可变快照无锁切换。
 */
internal object PultecBassBoostProcessor {

    private const val MAX_CHANNELS = 8
    private const val GAIN_EPSILON = 0.05f
    private const val LOW_SHELF_Q = 0.90
    private const val MUD_CUT_FREQ_RATIO = 1.48
    private const val MUD_CUT_Q = 1.20
    private const val MUD_CUT_GAIN_RATIO = 0.415
    private const val MUD_CUT_MAX_DB = 5.5

    private data class BiquadCoeffs(
        val b0: Double,
        val b1: Double,
        val b2: Double,
        val a1: Double,
        val a2: Double,
    )

    private data class FilterSnapshot(
        val sampleRate: Int,
        val gainDb: Float,
        val frequencyHz: Float,
        val shelf: BiquadCoeffs,
        val mudCut: BiquadCoeffs?,
    )

    @Volatile
    private var enabled: Boolean = false

    @Volatile
    private var gainDb: Float = 0f

    @Volatile
    private var frequencyHz: Float = 125f

    @Volatile
    private var snapshot: FilterSnapshot? = null

    @Volatile
    private var pendingReset: Boolean = false

    private var activeSampleRate: Int = 0
    private var activeChannels: Int = 0

    // Stage 1 (Low-Shelf) 与 Stage 2 (Mud-Cut) 的逐声道 TDF-II 状态
    private val s1z1 = DoubleArray(MAX_CHANNELS)
    private val s1z2 = DoubleArray(MAX_CHANNELS)
    private val s2z1 = DoubleArray(MAX_CHANNELS)
    private val s2z2 = DoubleArray(MAX_CHANNELS)

    fun isActive(): Boolean = enabled && abs(gainDb) >= GAIN_EPSILON

    fun updateParams(enabled: Boolean, gainDB: Float, frequency: Float) {
        val wasEnabled = this.enabled
        val safeGain = if (gainDB.isFinite()) gainDB.coerceIn(-12f, 12f) else 0f
        val safeFreq = if (frequency.isFinite()) frequency.coerceIn(50f, 500f) else 125f
        this.gainDb = safeGain
        this.frequencyHz = safeFreq
        this.enabled = enabled
        if (!wasEnabled && enabled) {
            pendingReset = true
        }
        val sr = activeSampleRate
        if (sr > 0) {
            snapshot = buildSnapshot(sr, safeGain, safeFreq)
        } else {
            snapshot = null
        }
    }

    fun resetState() {
        pendingReset = true
    }

    fun processFloat(samples: FloatArray, sampleCount: Int, channels: Int, sampleRate: Int) {
        if (!isActive() || sampleCount <= 0 || channels <= 0 || sampleRate <= 0) return
        val chCount = channels.coerceAtMost(MAX_CHANNELS)
        val snap = prepareForAudioThread(sampleRate, chCount) ?: return
        val shelf = snap.shelf
        val mud = snap.mudCut
        val frames = sampleCount / channels

        val sb0 = shelf.b0
        val sb1 = shelf.b1
        val sb2 = shelf.b2
        val sa1 = shelf.a1
        val sa2 = shelf.a2

        if (mud == null) {
            for (ch in 0 until chCount) {
                var z1 = s1z1[ch]
                var z2 = s1z2[ch]
                var idx = ch
                for (f in 0 until frames) {
                    val x = samples[idx].toDouble()
                    val y = sb0 * x + z1
                    z1 = sb1 * x - sa1 * y + z2
                    z2 = sb2 * x - sa2 * y
                    samples[idx] = y.toFloat()
                    idx += channels
                }
                s1z1[ch] = sanitizeState(z1)
                s1z2[ch] = sanitizeState(z2)
            }
        } else {
            val mb0 = mud.b0
            val mb1 = mud.b1
            val mb2 = mud.b2
            val ma1 = mud.a1
            val ma2 = mud.a2
            for (ch in 0 until chCount) {
                var z1 = s1z1[ch]
                var z2 = s1z2[ch]
                var mz1 = s2z1[ch]
                var mz2 = s2z2[ch]
                var idx = ch
                for (f in 0 until frames) {
                    val x = samples[idx].toDouble()
                    val y1 = sb0 * x + z1
                    z1 = sb1 * x - sa1 * y1 + z2
                    z2 = sb2 * x - sa2 * y1

                    val y2 = mb0 * y1 + mz1
                    mz1 = mb1 * y1 - ma1 * y2 + mz2
                    mz2 = mb2 * y1 - ma2 * y2

                    samples[idx] = y2.toFloat()
                    idx += channels
                }
                s1z1[ch] = sanitizeState(z1)
                s1z2[ch] = sanitizeState(z2)
                s2z1[ch] = sanitizeState(mz1)
                s2z2[ch] = sanitizeState(mz2)
            }
        }
    }

    fun processDouble(samples: DoubleArray, sampleCount: Int, channels: Int, sampleRate: Int) {
        if (!isActive() || sampleCount <= 0 || channels <= 0 || sampleRate <= 0) return
        val chCount = channels.coerceAtMost(MAX_CHANNELS)
        val snap = prepareForAudioThread(sampleRate, chCount) ?: return
        val shelf = snap.shelf
        val mud = snap.mudCut
        val frames = sampleCount / channels

        val sb0 = shelf.b0
        val sb1 = shelf.b1
        val sb2 = shelf.b2
        val sa1 = shelf.a1
        val sa2 = shelf.a2

        if (mud == null) {
            for (ch in 0 until chCount) {
                var z1 = s1z1[ch]
                var z2 = s1z2[ch]
                var idx = ch
                for (f in 0 until frames) {
                    val x = samples[idx]
                    val y = sb0 * x + z1
                    z1 = sb1 * x - sa1 * y + z2
                    z2 = sb2 * x - sa2 * y
                    samples[idx] = y
                    idx += channels
                }
                s1z1[ch] = sanitizeState(z1)
                s1z2[ch] = sanitizeState(z2)
            }
        } else {
            val mb0 = mud.b0
            val mb1 = mud.b1
            val mb2 = mud.b2
            val ma1 = mud.a1
            val ma2 = mud.a2
            for (ch in 0 until chCount) {
                var z1 = s1z1[ch]
                var z2 = s1z2[ch]
                var mz1 = s2z1[ch]
                var mz2 = s2z2[ch]
                var idx = ch
                for (f in 0 until frames) {
                    val x = samples[idx]
                    val y1 = sb0 * x + z1
                    z1 = sb1 * x - sa1 * y1 + z2
                    z2 = sb2 * x - sa2 * y1

                    val y2 = mb0 * y1 + mz1
                    mz1 = mb1 * y1 - ma1 * y2 + mz2
                    mz2 = mb2 * y1 - ma2 * y2

                    samples[idx] = y2
                    idx += channels
                }
                s1z1[ch] = sanitizeState(z1)
                s1z2[ch] = sanitizeState(z2)
                s2z1[ch] = sanitizeState(mz1)
                s2z2[ch] = sanitizeState(mz2)
            }
        }
    }

    private fun prepareForAudioThread(sampleRate: Int, channels: Int): FilterSnapshot? {
        if (pendingReset || sampleRate != activeSampleRate || channels != activeChannels) {
            clearStates()
            activeSampleRate = sampleRate
            activeChannels = channels
            pendingReset = false
        }
        val currentGain = gainDb
        val currentFreq = frequencyHz
        if (abs(currentGain) < GAIN_EPSILON) return null
        val existing = snapshot
        if (
            existing != null &&
            existing.sampleRate == sampleRate &&
            existing.gainDb == currentGain &&
            existing.frequencyHz == currentFreq
        ) {
            return existing
        }
        return buildSnapshot(sampleRate, currentGain, currentFreq).also { snapshot = it }
    }

    private fun clearStates() {
        s1z1.fill(0.0)
        s1z2.fill(0.0)
        s2z1.fill(0.0)
        s2z2.fill(0.0)
    }

    private fun sanitizeState(v: Double): Double =
        if (v.isFinite() && abs(v) > 1e-30) v else 0.0

    private fun buildSnapshot(sampleRate: Int, gainDb: Float, frequencyHz: Float): FilterSnapshot {
        val sr = sampleRate.coerceAtLeast(8000).toDouble()
        val nyquistLimit = sr * 0.45
        val f1 = frequencyHz.toDouble().coerceIn(50.0, minOf(500.0, nyquistLimit))
        val shelf = designLowShelf(sr, f1, LOW_SHELF_Q, gainDb.toDouble())

        val mudCut = if (gainDb > GAIN_EPSILON) {
            val f2 = (f1 * MUD_CUT_FREQ_RATIO).coerceIn(75.0, minOf(750.0, nyquistLimit))
            val dipDb = -(gainDb.toDouble() * MUD_CUT_GAIN_RATIO).coerceIn(0.0, MUD_CUT_MAX_DB)
            designPeaking(sr, f2, MUD_CUT_Q, dipDb)
        } else {
            null
        }
        return FilterSnapshot(
            sampleRate = sampleRate,
            gainDb = gainDb,
            frequencyHz = frequencyHz,
            shelf = shelf,
            mudCut = mudCut,
        )
    }

    private fun designLowShelf(sr: Double, freq: Double, q: Double, gainDb: Double): BiquadCoeffs {
        val a = 10.0.pow(gainDb / 40.0)
        val w0 = 2.0 * PI * freq / sr
        val cw = cos(w0)
        val sw = sin(w0)
        val alpha = sw / (2.0 * q)
        val twoSqrtAAlpha = 2.0 * sqrt(a) * alpha

        val b0 = a * ((a + 1.0) - (a - 1.0) * cw + twoSqrtAAlpha)
        val b1 = 2.0 * a * ((a - 1.0) - (a + 1.0) * cw)
        val b2 = a * ((a + 1.0) - (a - 1.0) * cw - twoSqrtAAlpha)
        val a0 = (a + 1.0) + (a - 1.0) * cw + twoSqrtAAlpha
        val a1 = -2.0 * ((a - 1.0) + (a + 1.0) * cw)
        val a2 = (a + 1.0) + (a - 1.0) * cw - twoSqrtAAlpha

        return BiquadCoeffs(b0 / a0, b1 / a0, b2 / a0, a1 / a0, a2 / a0)
    }

    private fun designPeaking(sr: Double, freq: Double, q: Double, gainDb: Double): BiquadCoeffs {
        val a = 10.0.pow(gainDb / 40.0)
        val w0 = 2.0 * PI * freq / sr
        val cw = cos(w0)
        val sw = sin(w0)
        val alpha = sw / (2.0 * q)

        val b0 = 1.0 + alpha * a
        val b1 = -2.0 * cw
        val b2 = 1.0 - alpha * a
        val a0 = 1.0 + alpha / a
        val a1 = -2.0 * cw
        val a2 = 1.0 - alpha / a

        return BiquadCoeffs(b0 / a0, b1 / a0, b2 / a0, a1 / a0, a2 / a0)
    }
}
