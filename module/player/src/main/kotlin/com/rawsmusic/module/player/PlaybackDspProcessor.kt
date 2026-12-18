package com.rawsmusic.module.player

import com.rawsmusic.core.common.utils.AppLogger
import com.rawsmusic.module.player.dsp.NativeDSPEngine
import com.rawsmusic.module.player.dsp.PultecBassBoostProcessor
import com.rawsmusic.module.player.dsp.StereoWidenModule
import com.rawsmusic.module.player.dsp.TransparentLookaheadLimiter
import java.nio.Buffer
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Owns the playback DSP chain used by FfmpegAudioPlayer.
 *
 * This keeps NativeDSPEngine lifecycle, Kotlin stereo-widen fallback and temporary
 * PCM conversion buffers out of the playback loop. The caller still decides when
 * bit-perfect USB playback must bypass DSP entirely.
 */
class PlaybackDspProcessor(
    private val isBitPerfectBypassActive: () -> Boolean,
    private val reportBitPerfectBypass: (Long, String) -> Unit,
    private val isFloatOutputActive: () -> Boolean,
    private val isPacked24OutputActive: () -> Boolean,
    private val isRegularAndroidOutputActive: () -> Boolean
) {
    companion object {
        private const val TAG = "PlaybackDspProcessor"
        private const val USB_BIT_PERFECT_BYPASS_BIT_DSP = 1L shl 0
        private const val INV_24BIT_RNG = 1.0 / 16777216.0
    }

    private var ditherSeed: Int = 0x3C6E_F372

    private fun nextTpdfDither(): Double {
        var x = ditherSeed
        x = x xor (x shl 13)
        x = x xor (x ushr 17)
        x = x xor (x shl 5)
        val r1 = (x ushr 8) * INV_24BIT_RNG
        x = x xor (x shl 13)
        x = x xor (x ushr 17)
        x = x xor (x shl 5)
        ditherSeed = x
        val r2 = (x ushr 8) * INV_24BIT_RNG
        return r1 - r2
    }

    private val stereoWidenModule = StereoWidenModule()
    private var nativeDspEngine: NativeDSPEngine? = null
    private var useNativeDsp = false
    private var dspShortArray: ShortArray? = null
    private var dspByteBuffer: ByteBuffer? = null
    private var dspFloatArray: FloatArray? = null
    private var dspFloatByteBuffer: ByteBuffer? = null
    private var dspDoubleArray: DoubleArray? = null

    @Volatile
    var internalDoublePrecisionProcessing: Boolean = false
        set(value) {
            field = value
            nativeDspEngine?.setDoublePrecisionProcessing(value)
        }

    @Volatile
    var androidBinauralSpatialRequested: Boolean = false
        set(value) {
            field = value
            applyAndroidBinauralState(force = true)
        }

    @Volatile
    var androidBinauralSpatialIntensity: Float = 55f
        set(value) {
            field = value.coerceIn(0f, 100f)
            applyAndroidBinauralState(force = true)
        }

    @Volatile
    var androidBinauralSpatialRoom: Float = 18f
        set(value) {
            field = value.coerceIn(0f, 100f)
            applyAndroidBinauralState(force = true)
        }

    @Volatile
    var androidBinauralBrirEnabled: Boolean = true
        set(value) {
            field = value
            applyAndroidBinauralState(force = true)
        }

    @Volatile
    var androidBinauralSeparation: Float = 72f
        set(value) {
            field = value.coerceIn(0f, 100f)
            applyAndroidBinauralState(force = true)
        }

    @Volatile
    var androidBinauralHeadSizeCentimeters: Float = 57f
        set(value) {
            field = value.coerceIn(48f, 68f)
            applyAndroidBinauralState(force = true)
        }

    @Volatile
    var androidBinauralPinnaDetail: Float = 55f
        set(value) {
            field = value.coerceIn(0f, 100f)
            applyAndroidBinauralState(force = true)
        }

    @Volatile
    var androidBinauralHeadTrackingEnabled: Boolean = false
        set(value) {
            field = value
            applyAndroidHeadPose(force = true)
        }

    @Volatile private var headQuaternionX: Float = 0f
    @Volatile private var headQuaternionY: Float = 0f
    @Volatile private var headQuaternionZ: Float = 0f
    @Volatile private var headQuaternionW: Float = 1f

    private var appliedAndroidBinauralEnabled: Boolean? = null
    private var appliedAndroidBinauralIntensity: Float = Float.NaN
    private var appliedAndroidBinauralRoom: Float = Float.NaN
    private var appliedAndroidBinauralBrirEnabled: Boolean? = null
    private var appliedAndroidBinauralSeparation: Float = Float.NaN
    private var appliedAndroidBinauralHeadSize: Float = Float.NaN
    private var appliedAndroidBinauralPinna: Float = Float.NaN
    private var appliedHeadTrackingEnabled: Boolean? = null
    private var appliedHeadQuaternionX: Float = Float.NaN
    private var appliedHeadQuaternionY: Float = Float.NaN
    private var appliedHeadQuaternionZ: Float = Float.NaN
    private var appliedHeadQuaternionW: Float = Float.NaN

    @Volatile
    var realtimeStemEnabled: Boolean = false
        set(value) {
            field = value
            nativeDspEngine?.setRealtimeStemEnabled(value)
            AppLogger.i(TAG, "AI_REALTIME_STEM enabled=$value")
        }

    @Volatile
    var realtimeStemMode: Int = 0
        set(value) {
            field = value.coerceIn(0, 1)
            nativeDspEngine?.setRealtimeStemMode(field)
            AppLogger.i(TAG, "AI_REALTIME_STEM mode=$field")
        }

    @Volatile
    var realtimeStemStrength: Float = 1f
        set(value) {
            field = value.coerceIn(0f, 1f)
            nativeDspEngine?.setRealtimeStemStrength(field)
        }

    @Volatile
    var androidDvcEnabled: Boolean = false
        set(value) {
            field = value
            applyAndroidDvcState()
        }

    @Volatile
    var androidDvcGain: Float = 1f
        set(value) {
            field = value.coerceIn(0f, 1f)
            applyAndroidDvcState()
        }

    @Volatile
    var androidNoDvcHeadroomDb: Float = -10f
        set(value) {
            field = value.coerceIn(-24f, 0f)
            applyAndroidDvcState()
        }

    @Volatile
    var stereoWidenFactor: Float = 0f
        set(value) {
            field = value
            stereoWidenModule.factor = value
            try {
                nativeDspEngine?.setStereoWiden(value)
            } catch (t: Throwable) {
                AppLogger.w(TAG, "DSP: setStereoWiden failed, factor=$value", t)
            }
        }

    /** Exposed for PEQ / bass / treble / surround controllers. */
    val engine: NativeDSPEngine? get() = nativeDspEngine

    /** Called after NativeDSPEngine has been initialized again, so controllers can reconnect. */
    var onEngineReinit: (() -> Unit)? = null

    @Volatile
    private var dspLogTick = 0L

    fun init(sampleRate: Int, channels: Int) {
        val existing = nativeDspEngine
        if (existing == null) {
            try {
                val engine = NativeDSPEngine()
                engine.init(sampleRate, channels)
                engine.setDoublePrecisionProcessing(internalDoublePrecisionProcessing)
                engine.setStereoWiden(stereoWidenFactor)
                nativeDspEngine = engine
                PultecBassBoostProcessor.resetState()
                TransparentLookaheadLimiter.resetState()
                applyAndroidDvcState()
                applyRealtimeStemState()
                resetAppliedAndroidBinauralState()
                applyAndroidBinauralState(force = true)
                useNativeDsp = true
                AppLogger.d(TAG, "DSP: NativeDSPEngine initialized, sr=$sampleRate, ch=$channels")
                notifyEngineReinit()
            } catch (t: Throwable) {
                AppLogger.w(TAG, "DSP: NativeDSPEngine init failed, fallback to StereoWidenModule", t)
                nativeDspEngine = null
                useNativeDsp = false
            }
            return
        }

        try {
            existing.release()
            existing.init(sampleRate, channels)
            existing.setDoublePrecisionProcessing(internalDoublePrecisionProcessing)
            existing.setStereoWiden(stereoWidenFactor)
            PultecBassBoostProcessor.resetState()
            TransparentLookaheadLimiter.resetState()
            applyAndroidDvcState()
            applyRealtimeStemState()
            resetAppliedAndroidBinauralState()
            applyAndroidBinauralState(force = true)
            useNativeDsp = true
            AppLogger.d(TAG, "DSP: NativeDSPEngine reinitialized, sr=$sampleRate, ch=$channels")
            notifyEngineReinit()
        } catch (t: Throwable) {
            AppLogger.w(TAG, "DSP: NativeDSPEngine reinit failed, fallback to StereoWidenModule", t)
            nativeDspEngine = null
            useNativeDsp = false
        }
    }

    private fun notifyEngineReinit() {
        try {
            onEngineReinit?.invoke()
        } catch (t: Throwable) {
            AppLogger.w(TAG, "DSP: onEngineReinit callback failed", t)
        }
    }

    private fun applyRealtimeStemState() {
        val engine = nativeDspEngine ?: return
        if (!engine.isInitialized()) return
        try {
            engine.setRealtimeStemMode(realtimeStemMode)
            engine.setRealtimeStemStrength(realtimeStemStrength)
            engine.setRealtimeStemEnabled(realtimeStemEnabled)
        } catch (t: Throwable) {
            AppLogger.w(TAG, "AI_REALTIME_STEM apply failed", t)
        }
    }

    private fun applyAndroidDvcState() {
        val regularOutput = isRegularAndroidOutputActive()
        nativeDspEngine?.setAndroidDvc(
            enabled = androidDvcEnabled && regularOutput,
            gain = androidDvcGain,
            noDvcHeadroomDb = if (regularOutput) androidNoDvcHeadroomDb else 0f,
        )
    }

    fun release() {
        val engine = nativeDspEngine
        nativeDspEngine = null
        useNativeDsp = false
        resetAppliedAndroidBinauralState()
        try {
            engine?.release()
        } catch (t: Throwable) {
            AppLogger.w(TAG, "DSP: NativeDSPEngine release failed", t)
        }
    }

    fun process(buffer: ByteArray, read: Int, channels: Int, sampleRate: Int, bitsPerSample: Int): Int =
        processInternal(buffer, read, channels, sampleRate, bitsPerSample, realtimeAlreadyProcessed = false)

    fun processAfterRealtime(
        buffer: ByteArray,
        read: Int,
        channels: Int,
        sampleRate: Int,
        bitsPerSample: Int,
    ): Int = processInternal(
        buffer,
        read,
        channels,
        sampleRate,
        bitsPerSample,
        realtimeAlreadyProcessed = true,
    )

    private fun processInternal(
        buffer: ByteArray,
        read: Int,
        channels: Int,
        sampleRate: Int,
        bitsPerSample: Int,
        realtimeAlreadyProcessed: Boolean,
    ): Int {
        if (bitsPerSample <= 1) {
            return read
        }
        if (isBitPerfectBypassActive()) {
            reportBitPerfectBypass(USB_BIT_PERFECT_BYPASS_BIT_DSP, "DSP")
            return read
        }
        val processedRead = if (!realtimeAlreadyProcessed && isRegularAndroidOutputActive()) {
            RealtimePlaybackPcmProcessorRegistry.process(
                buffer = buffer,
                byteCount = read,
                channels = channels,
                sampleRate = sampleRate,
                bitsPerSample = bitsPerSample,
                floatEncoding = isFloatOutputActive(),
            )
        } else {
            read
        }
        if (processedRead <= 0) {
            return 0
        }
        if (dspLogTick % 200L == 0L) {
            AppLogger.w(
                TAG,
                "DSP: active, factor=$stereoWidenFactor, native=$useNativeDsp, " +
                    "engine=${nativeDspEngine != null}, ch=$channels, bits=$bitsPerSample, " +
                    "rawSpatialRequested=$androidBinauralSpatialRequested, " +
                    "regularAndroid=${isRegularAndroidOutputActive()}, " +
                    "packed24=${isPacked24OutputActive()}, float=${isFloatOutputActive()}, " +
                    "double=${internalDoublePrecisionProcessing}"
            )
        }
        dspLogTick++

        val engine = nativeDspEngine
        if (!useNativeDsp || engine == null) {
            stereoWidenModule.process(buffer, processedRead, channels, sampleRate, bitsPerSample)
            return processedRead
        }
        applyAndroidBinauralState(force = false)
        val hasNativeEffects = engine.hasActiveEffects()
        val hasPultecBass = PultecBassBoostProcessor.isActive()
        val hasLimiter = TransparentLookaheadLimiter.isActive()
        if (!hasNativeEffects && !hasPultecBass && !hasLimiter) {
            return processedRead
        }

        when {
            isPacked24OutputActive() -> {
                processNativePacked24(engine, buffer, processedRead, channels, sampleRate, hasNativeEffects, hasPultecBass, hasLimiter)
            }
            bitsPerSample == 16 -> {
                processNativeShort(engine, buffer, processedRead, channels, sampleRate, hasNativeEffects, hasPultecBass, hasLimiter)
            }
            bitsPerSample > 16 -> {
                processNativeFloatOrInt32(engine, buffer, processedRead, channels, sampleRate, hasNativeEffects, hasPultecBass, hasLimiter)
            }
        }
        return processedRead
    }

    private fun resetAppliedAndroidBinauralState() {
        appliedAndroidBinauralEnabled = null
        appliedAndroidBinauralIntensity = Float.NaN
        appliedAndroidBinauralRoom = Float.NaN
        appliedAndroidBinauralBrirEnabled = null
        appliedAndroidBinauralSeparation = Float.NaN
        appliedAndroidBinauralHeadSize = Float.NaN
        appliedAndroidBinauralPinna = Float.NaN
        appliedHeadTrackingEnabled = null
        appliedHeadQuaternionX = Float.NaN
        appliedHeadQuaternionY = Float.NaN
        appliedHeadQuaternionZ = Float.NaN
        appliedHeadQuaternionW = Float.NaN
    }

    private fun applyAndroidBinauralState(force: Boolean) {
        val engine = nativeDspEngine ?: return
        if (!engine.isInitialized()) return

        val enabled = androidBinauralSpatialRequested && isRegularAndroidOutputActive()
        val intensity = androidBinauralSpatialIntensity.coerceIn(0f, 100f)
        val room = androidBinauralSpatialRoom.coerceIn(0f, 100f)

        if (force || intensity != appliedAndroidBinauralIntensity || room != appliedAndroidBinauralRoom) {
            engine.setAndroidBinauralSpatialParameters(intensity, room)
            appliedAndroidBinauralIntensity = intensity
            appliedAndroidBinauralRoom = room
        }
        val brirEnabled = androidBinauralBrirEnabled
        val separation = androidBinauralSeparation.coerceIn(0f, 100f)
        val headSize = androidBinauralHeadSizeCentimeters.coerceIn(48f, 68f)
        val pinna = androidBinauralPinnaDetail.coerceIn(0f, 100f)
        if (
            force ||
            brirEnabled != appliedAndroidBinauralBrirEnabled ||
            separation != appliedAndroidBinauralSeparation ||
            headSize != appliedAndroidBinauralHeadSize ||
            pinna != appliedAndroidBinauralPinna
        ) {
            engine.setAndroidBinauralSpatialAdvancedParameters(
                brirEnabled,
                separation,
                headSize,
                pinna
            )
            appliedAndroidBinauralBrirEnabled = brirEnabled
            appliedAndroidBinauralSeparation = separation
            appliedAndroidBinauralHeadSize = headSize
            appliedAndroidBinauralPinna = pinna
        }
        applyAndroidHeadPose(force)
        if (force || enabled != appliedAndroidBinauralEnabled) {
            engine.setAndroidBinauralSpatialEnabled(enabled)
            appliedAndroidBinauralEnabled = enabled
            AppLogger.i(
                TAG,
                "Android binaural spatial state: requested=$androidBinauralSpatialRequested " +
                    "androidOutput=${isRegularAndroidOutputActive()} enabled=$enabled " +
                    "intensity=$intensity room=$room separation=$separation brir=$brirEnabled " +
                    "headSize=$headSize pinna=$pinna headTracking=$androidBinauralHeadTrackingEnabled " +
                    "packed24=${isPacked24OutputActive()} float=${isFloatOutputActive()}"
            )
        }
    }

    fun setAndroidBinauralHeadPose(
        quaternionX: Float,
        quaternionY: Float,
        quaternionZ: Float,
        quaternionW: Float
    ) {
        headQuaternionX = quaternionX
        headQuaternionY = quaternionY
        headQuaternionZ = quaternionZ
        headQuaternionW = quaternionW
        applyAndroidHeadPose(force = false)
    }

    private fun applyAndroidHeadPose(force: Boolean) {
        val engine = nativeDspEngine ?: return
        if (!engine.isInitialized()) return
        val enabled = androidBinauralHeadTrackingEnabled &&
            androidBinauralSpatialRequested &&
            isRegularAndroidOutputActive()
        val x = headQuaternionX
        val y = headQuaternionY
        val z = headQuaternionZ
        val w = headQuaternionW
        if (
            force ||
            enabled != appliedHeadTrackingEnabled ||
            x != appliedHeadQuaternionX ||
            y != appliedHeadQuaternionY ||
            z != appliedHeadQuaternionZ ||
            w != appliedHeadQuaternionW
        ) {
            engine.setAndroidBinauralHeadPose(enabled, x, y, z, w)
            appliedHeadTrackingEnabled = enabled
            appliedHeadQuaternionX = x
            appliedHeadQuaternionY = y
            appliedHeadQuaternionZ = z
            appliedHeadQuaternionW = w
        }
    }

    private fun processNativeShort(
        engine: NativeDSPEngine,
        buffer: ByteArray,
        read: Int,
        channels: Int,
        sampleRate: Int,
        hasNativeEffects: Boolean,
        hasPultecBass: Boolean,
        hasLimiter: Boolean,
    ) {
        val shortCount = read / 2
        var shortArr = dspShortArray
        if (shortArr == null || shortArr.size < shortCount) {
            shortArr = ShortArray(shortCount)
            dspShortArray = shortArr
        }
        var bb = dspByteBuffer
        if (bb == null || bb.capacity() < read) {
            bb = ByteBuffer.allocate(read).order(ByteOrder.LITTLE_ENDIAN)
            dspByteBuffer = bb
        }
        (bb as Buffer).clear()
        bb.order(ByteOrder.LITTLE_ENDIAN)
        bb.put(buffer, 0, read)
        bb.position(0)
        bb.asShortBuffer().get(shortArr, 0, shortCount)
        var result = 0
        if (internalDoublePrecisionProcessing) {
            var doubleArr = dspDoubleArray
            if (doubleArr == null || doubleArr.size < shortCount) {
                doubleArr = DoubleArray(shortCount)
                dspDoubleArray = doubleArr
            }
            for (i in 0 until shortCount) {
                doubleArr[i] = shortArr[i].toDouble() / 32768.0
            }
            if (hasPultecBass) {
                PultecBassBoostProcessor.processDouble(doubleArr, shortCount, channels, sampleRate)
            }
            result = if (hasNativeEffects) {
                engine.processDouble(doubleArr, shortCount, channels)
            } else {
                0
            }
            if (result == 0) {
                if (hasLimiter) {
                    TransparentLookaheadLimiter.processDouble(doubleArr, shortCount, channels, sampleRate)
                }
                for (i in 0 until shortCount) {
                    val raw = doubleArr[i]
                    val sample = if (raw.isFinite()) raw.coerceIn(-1.0, 1.0) else 0.0
                    // 正负半周对称缩放 + TPDF 三角抖动，消除偶次谐波失真与高频量化毛刺
                    val quantized = Math.round(sample * 32768.0 + nextTpdfDither())
                        .coerceIn(Short.MIN_VALUE.toLong(), Short.MAX_VALUE.toLong())
                    shortArr[i] = quantized.toInt().toShort()
                }
            } else {
                AppLogger.w(TAG, "DSP: Native double process failed (result=$result)")
            }
        } else if (hasPultecBass || hasLimiter) {
            var floatArr = dspFloatArray
            if (floatArr == null || floatArr.size < shortCount) {
                floatArr = FloatArray(shortCount)
                dspFloatArray = floatArr
            }
            for (i in 0 until shortCount) {
                floatArr[i] = shortArr[i].toFloat() / 32768.0f
            }
            if (hasPultecBass) {
                PultecBassBoostProcessor.processFloat(floatArr, shortCount, channels, sampleRate)
            }
            result = if (hasNativeEffects) {
                engine.processFloat(floatArr, shortCount, channels)
            } else {
                0
            }
            if (result == 0) {
                if (hasLimiter) {
                    TransparentLookaheadLimiter.processFloat(floatArr, shortCount, channels, sampleRate)
                }
                for (i in 0 until shortCount) {
                    val raw = floatArr[i]
                    val sample = if (raw.isFinite()) raw.toDouble().coerceIn(-1.0, 1.0) else 0.0
                    val quantized = Math.round(sample * 32768.0 + nextTpdfDither())
                        .coerceIn(Short.MIN_VALUE.toLong(), Short.MAX_VALUE.toLong())
                    shortArr[i] = quantized.toInt().toShort()
                }
            } else {
                AppLogger.w(TAG, "DSP: Native float process failed (result=$result)")
            }
        } else {
            result = engine.process(shortArr, shortCount, channels)
            if (result != 0) {
                AppLogger.w(TAG, "DSP: Native short process failed (result=$result)")
                return
            }
        }
        if (result == 0) {
            bb.position(0)
            bb.asShortBuffer().put(shortArr, 0, shortCount)
            bb.position(0)
            bb.get(buffer, 0, read)
        }
    }


    private fun processNativePacked24(
        engine: NativeDSPEngine,
        buffer: ByteArray,
        read: Int,
        channels: Int,
        sampleRate: Int,
        hasNativeEffects: Boolean,
        hasPultecBass: Boolean,
        hasLimiter: Boolean,
    ) {
        val sampleCount = read / 3
        if (sampleCount <= 0) return

        var floatArr = dspFloatArray
        if (floatArr == null || floatArr.size < sampleCount) {
            floatArr = FloatArray(sampleCount)
            dspFloatArray = floatArr
        }

        var sourceOffset = 0
        for (i in 0 until sampleCount) {
            var value =
                (buffer[sourceOffset].toInt() and 0xff) or
                    ((buffer[sourceOffset + 1].toInt() and 0xff) shl 8) or
                    ((buffer[sourceOffset + 2].toInt() and 0xff) shl 16)
            if ((value and 0x00800000) != 0) {
                value = value or -0x01000000
            }
            floatArr[i] = value.toFloat() / 8388608.0f
            sourceOffset += 3
        }

        val result = if (internalDoublePrecisionProcessing) {
            var doubleArr = dspDoubleArray
            if (doubleArr == null || doubleArr.size < sampleCount) {
                doubleArr = DoubleArray(sampleCount)
                dspDoubleArray = doubleArr
            }
            for (i in 0 until sampleCount) doubleArr[i] = floatArr[i].toDouble()
            if (hasPultecBass) {
                PultecBassBoostProcessor.processDouble(doubleArr, sampleCount, channels, sampleRate)
            }
            val doubleResult = if (hasNativeEffects) {
                engine.processDouble(doubleArr, sampleCount, channels)
            } else {
                0
            }
            if (doubleResult == 0) {
                if (hasLimiter) {
                    TransparentLookaheadLimiter.processDouble(doubleArr, sampleCount, channels, sampleRate)
                }
                for (i in 0 until sampleCount) floatArr[i] = doubleArr[i].toFloat()
            }
            doubleResult
        } else {
            if (hasPultecBass) {
                PultecBassBoostProcessor.processFloat(floatArr, sampleCount, channels, sampleRate)
            }
            val floatResult = if (hasNativeEffects) {
                engine.processFloat(floatArr, sampleCount, channels)
            } else {
                0
            }
            if (floatResult == 0 && hasLimiter) {
                TransparentLookaheadLimiter.processFloat(floatArr, sampleCount, channels, sampleRate)
            }
            floatResult
        }
        if (result != 0) {
            AppLogger.w(TAG, "DSP: Native packed-24 process failed (result=$result)")
            return
        }

        var destinationOffset = 0
        for (i in 0 until sampleCount) {
            val raw = floatArr[i]
            val sample = if (raw.isFinite()) raw.toDouble().coerceIn(-1.0, 1.0) else 0.0
            val scaled = Math.round(sample * 8388608.0 + nextTpdfDither())
                .coerceIn(-8388608L, 8388607L)
                .toInt()

            buffer[destinationOffset] = (scaled and 0xff).toByte()
            buffer[destinationOffset + 1] = ((scaled ushr 8) and 0xff).toByte()
            buffer[destinationOffset + 2] = ((scaled ushr 16) and 0xff).toByte()
            destinationOffset += 3
        }
    }

    private fun processNativeFloatOrInt32(
        engine: NativeDSPEngine,
        buffer: ByteArray,
        read: Int,
        channels: Int,
        sampleRate: Int,
        hasNativeEffects: Boolean,
        hasPultecBass: Boolean,
        hasLimiter: Boolean,
    ) {
        val sampleCount = read / 4
        var floatArr = dspFloatArray
        if (floatArr == null || floatArr.size < sampleCount) {
            floatArr = FloatArray(sampleCount)
            dspFloatArray = floatArr
        }
        var fbb = dspFloatByteBuffer
        if (fbb == null || fbb.capacity() < read) {
            fbb = ByteBuffer.allocate(read).order(ByteOrder.LITTLE_ENDIAN)
            dspFloatByteBuffer = fbb
        }
        (fbb as Buffer).clear()
        fbb.order(ByteOrder.LITTLE_ENDIAN)
        fbb.put(buffer, 0, read)
        fbb.position(0)

        val isFloatEncoding = isFloatOutputActive()
        if (isFloatEncoding) {
            fbb.asFloatBuffer().get(floatArr, 0, sampleCount)
        } else {
            for (i in 0 until sampleCount) {
                floatArr[i] = fbb.getInt(i * 4).toFloat() / 2147483648.0f
            }
        }

        val result = if (internalDoublePrecisionProcessing) {
            var doubleArr = dspDoubleArray
            if (doubleArr == null || doubleArr.size < sampleCount) {
                doubleArr = DoubleArray(sampleCount)
                dspDoubleArray = doubleArr
            }
            for (i in 0 until sampleCount) doubleArr[i] = floatArr[i].toDouble()
            if (hasPultecBass) {
                PultecBassBoostProcessor.processDouble(doubleArr, sampleCount, channels, sampleRate)
            }
            val doubleResult = if (hasNativeEffects) {
                engine.processDouble(doubleArr, sampleCount, channels)
            } else {
                0
            }
            if (doubleResult == 0) {
                if (hasLimiter) {
                    TransparentLookaheadLimiter.processDouble(doubleArr, sampleCount, channels, sampleRate)
                }
                for (i in 0 until sampleCount) floatArr[i] = doubleArr[i].toFloat()
            }
            doubleResult
        } else {
            if (hasPultecBass) {
                PultecBassBoostProcessor.processFloat(floatArr, sampleCount, channels, sampleRate)
            }
            val floatResult = if (hasNativeEffects) {
                engine.processFloat(floatArr, sampleCount, channels)
            } else {
                0
            }
            if (floatResult == 0 && hasLimiter) {
                TransparentLookaheadLimiter.processFloat(floatArr, sampleCount, channels, sampleRate)
            }
            floatResult
        }
        if (result == 0) {
            fbb.position(0)
            if (isFloatEncoding) {
                fbb.asFloatBuffer().put(floatArr, 0, sampleCount)
            } else {
                for (i in 0 until sampleCount) {
                    val raw = floatArr[i]
                    val sample = if (raw.isFinite()) raw.toDouble().coerceIn(-1.0, 1.0) else 0.0
                    val v = Math.round(sample * 2147483648.0)
                        .coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong())
                        .toInt()
                    fbb.putInt(i * 4, v)
                }
            }
            fbb.position(0)
            fbb.get(buffer, 0, read)
        } else {
            AppLogger.w(TAG, "DSP: Native float process failed (result=$result)")
        }
    }
}
