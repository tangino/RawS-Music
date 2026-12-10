package com.rawsmusic.module.data.source.playback

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import com.rawsmusic.core.common.utils.AppLogger
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

/**
 * 外部 32-bit Float PCM DSP 桥接契约：由 `:module:player` 注入，
 * 直接将 Media3 解码出的 PCM 升格为高精度浮点送入 RawS 原生 `NativeDSPEngine` 执行单次处理，
 * 避开重复叠跑 DSP 与位深标志错配导致的失真。
 */
interface ExternalPcmDspHook {
    fun onConfigure(sampleRate: Int, channels: Int)
    /** 当前底层原生 DSP 引擎是否处于已初始化可用状态；若被本地停播释放则触发自动重配。 */
    fun isEngineReady(): Boolean = true
    fun hasActiveEffects(): Boolean = true
    fun processFloat(samples: FloatArray, sampleCount: Int, channels: Int, sampleRate: Int)
    /** 当 Media3 ExoPlayer 音频会话 ID 创建/变化或释放（0）时回调，用于对齐系统级音效会话。 */
    fun onAudioSessionIdChanged(audioSessionId: Int) = Unit
    /** 当前是否存在活跃的实时频谱消费者（如播放页可视化或列表柱状频谱）。 */
    fun wantsWaveformFrames(): Boolean = false
    /** 将 Media3 输出的 PCM 帧旁路推送给实时频谱管线（不改动原音频输出）。 */
    fun onWaveformPcmFrame(
        buffer: ByteArray,
        read: Int,
        channels: Int,
        sampleRate: Int,
        validBitsPerSample: Int,
        sampleEncoding: Int,
    ) = Unit
}

/**
 * 挂载在 Media3 `DefaultAudioSink` 上的自定义 `AudioProcessor`。
 *
 * 1. 未开启任何音效/均衡器时，零转换原样字节直通（Bit-exact Bypass），不引入任何量化误差；
 * 2. 开启效果器时，统一无损升格为 32-bit Float 交给 [ExternalPcmDspHook.processFloat] 单次处理，
 *    再采用正负对称缩放 + TPDF 三角分布抖动精准写回原编码格式；
 * 3. 复用内部 `FloatArray`（零每帧分配）。
 */
@OptIn(UnstableApi::class)
internal class OnlineMedia3DspAudioProcessor(
    private val hookProvider: () -> ExternalPcmDspHook?,
) : BaseAudioProcessor() {

    private var scratchFloats = FloatArray(0)
    private var scratchWaveformBytes = ByteArray(0)
    // 轻量级 xorshift32 伪随机数状态，用于整型回写时的零分配 TPDF 抖动
    private var ditherSeed: Int = 0x5A17_9C3D
    private var loggedActiveFrameForConfig: Boolean = false

    private fun nextTpdfDither(): Float {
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
        return r1 - r2 // [-1.0, +1.0] 三角分布 TPDF
    }

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        val encoding = inputAudioFormat.encoding
        val supported = encoding == C.ENCODING_PCM_16BIT ||
            encoding == C.ENCODING_PCM_24BIT ||
            encoding == C.ENCODING_PCM_32BIT ||
            encoding == C.ENCODING_PCM_FLOAT
        if (!supported || inputAudioFormat.sampleRate <= 0 || inputAudioFormat.channelCount <= 0) {
            return AudioProcessor.AudioFormat.NOT_SET
        }
        loggedActiveFrameForConfig = false
        val hook = hookProvider()
        runCatching {
            hook?.onConfigure(inputAudioFormat.sampleRate, inputAudioFormat.channelCount)
        }.onFailure { err ->
            AppLogger.w(TAG, "onConfigure DSP hook failed: ${err.message}")
        }
        AppLogger.i(
            TAG,
            "onConfigure: sr=${inputAudioFormat.sampleRate}, ch=${inputAudioFormat.channelCount}, " +
                "enc=$encoding, hookAttached=${hook != null}, activeEffects=${hook?.hasActiveEffects() == true}"
        )
        // 保持与输入完全一致的编码格式输出，避免 Media3 下游 AudioProcessor 拒收 ENCODING_PCM_FLOAT
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining <= 0) return

        val hook = hookProvider()
        if (hook == null) {
            val out = replaceOutputBuffer(remaining)
            out.put(inputBuffer)
            out.flip()
            return
        }
        // 若原生 DSP 引擎被本地停播异步释放，先自动重建并恢复均衡器参数，防止 hasActiveEffects() 永久返回 false 导致直通死锁
        if (!hook.isEngineReady() && inputAudioFormat.sampleRate > 0 && inputAudioFormat.channelCount > 0) {
            runCatching {
                hook.onConfigure(inputAudioFormat.sampleRate, inputAudioFormat.channelCount)
            }.onFailure { err ->
                AppLogger.w(TAG, "lazy reconfigure DSP hook failed: ${err.message}")
            }
        }
        // 用户未开启任何效果器时，原样字节直通（Bit-exact Bypass），杜绝无谓的整型↔浮点往返失真
        if (!hook.hasActiveEffects()) {
            val out = replaceOutputBuffer(remaining)
            out.put(inputBuffer)
            out.flip()
            dispatchWaveformToHook(hook, out)
            return
        }
        if (!loggedActiveFrameForConfig) {
            loggedActiveFrameForConfig = true
            AppLogger.i(
                TAG,
                "DSP active processing started: sr=${inputAudioFormat.sampleRate}, " +
                    "ch=${inputAudioFormat.channelCount}, enc=${inputAudioFormat.encoding}"
            )
        }

        val encoding = inputAudioFormat.encoding
        val bytesPerSample = when (encoding) {
            C.ENCODING_PCM_16BIT -> 2
            C.ENCODING_PCM_24BIT -> 3
            C.ENCODING_PCM_32BIT, C.ENCODING_PCM_FLOAT -> 4
            else -> return
        }
        val sampleCount = remaining / bytesPerSample
        if (sampleCount <= 0) return

        if (scratchFloats.size < sampleCount) {
            scratchFloats = FloatArray(sampleCount)
        }

        val startPos = inputBuffer.position()
        when (encoding) {
            C.ENCODING_PCM_16BIT -> {
                var pos = startPos
                for (i in 0 until sampleCount) {
                    val lo = inputBuffer.get(pos).toInt() and 0xFF
                    val hi = inputBuffer.get(pos + 1).toInt()
                    val sample = (hi shl 8) or lo
                    scratchFloats[i] = sample * INV_INT16
                    pos += 2
                }
            }
            C.ENCODING_PCM_24BIT -> {
                var pos = startPos
                for (i in 0 until sampleCount) {
                    var value = (inputBuffer.get(pos).toInt() and 0xFF) or
                        ((inputBuffer.get(pos + 1).toInt() and 0xFF) shl 8) or
                        ((inputBuffer.get(pos + 2).toInt() and 0xFF) shl 16)
                    if ((value and 0x00800000) != 0) {
                        value = value or -0x01000000
                    }
                    scratchFloats[i] = value * INV_INT24
                    pos += 3
                }
            }
            C.ENCODING_PCM_32BIT -> {
                var pos = startPos
                for (i in 0 until sampleCount) {
                    val value = (inputBuffer.get(pos).toInt() and 0xFF) or
                        ((inputBuffer.get(pos + 1).toInt() and 0xFF) shl 8) or
                        ((inputBuffer.get(pos + 2).toInt() and 0xFF) shl 16) or
                        ((inputBuffer.get(pos + 3).toInt() and 0xFF) shl 24)
                    scratchFloats[i] = (value.toDouble() * INV_INT32).toFloat()
                    pos += 4
                }
            }
            C.ENCODING_PCM_FLOAT -> {
                val view = inputBuffer.slice().order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
                view.get(scratchFloats, 0, sampleCount)
            }
        }
        inputBuffer.position(startPos + sampleCount * bytesPerSample)

        runCatching {
            hook.processFloat(
                samples = scratchFloats,
                sampleCount = sampleCount,
                channels = inputAudioFormat.channelCount,
                sampleRate = inputAudioFormat.sampleRate,
            )
        }.onFailure { err ->
            AppLogger.w(TAG, "processFloat failed, bypassing frame: ${err.message}")
        }

        val outBytes = sampleCount * bytesPerSample
        val out = replaceOutputBuffer(outBytes)
        out.order(ByteOrder.LITTLE_ENDIAN)
        when (encoding) {
            C.ENCODING_PCM_16BIT -> {
                for (i in 0 until sampleCount) {
                    val f = scratchFloats[i]
                    val clamped = if (f.isFinite()) f.coerceIn(-1.0f, 1.0f) else 0f
                    // 正负半周对称缩放 + TPDF 三角抖动，消除偶次谐波失真与高频量化毛刺
                    val scaled = clamped * 32768.0f + nextTpdfDither()
                    val s = scaled.roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
                    out.putShort(s)
                }
            }
            C.ENCODING_PCM_24BIT -> {
                for (i in 0 until sampleCount) {
                    val f = scratchFloats[i]
                    val clamped = if (f.isFinite()) f.coerceIn(-1.0f, 1.0f) else 0f
                    val scaled = clamped * 8388608.0f + nextTpdfDither()
                    val v = scaled.roundToInt().coerceIn(-8388608, 8388607)
                    out.put((v and 0xFF).toByte())
                    out.put(((v shr 8) and 0xFF).toByte())
                    out.put(((v shr 16) and 0xFF).toByte())
                }
            }
            C.ENCODING_PCM_32BIT -> {
                for (i in 0 until sampleCount) {
                    val f = scratchFloats[i]
                    val clamped = if (f.isFinite()) f.coerceIn(-1.0f, 1.0f).toDouble() else 0.0
                    val scaled = clamped * 2147483648.0
                    val v = scaled.toLong().coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt()
                    out.putInt(v)
                }
            }
            C.ENCODING_PCM_FLOAT -> {
                for (i in 0 until sampleCount) {
                    val f = scratchFloats[i]
                    out.putFloat(if (f.isFinite()) f.coerceIn(-1.0f, 1.0f) else 0f)
                }
            }
        }
        out.flip()
        dispatchWaveformToHook(hook, out)
    }

    private fun dispatchWaveformToHook(hook: ExternalPcmDspHook, outBuffer: ByteBuffer) {
        if (!hook.wantsWaveformFrames()) return
        val length = outBuffer.remaining()
        if (length <= 0) return
        val encoding = inputAudioFormat.encoding
        val validBits = when (encoding) {
            C.ENCODING_PCM_16BIT -> 16
            C.ENCODING_PCM_24BIT -> 24
            C.ENCODING_PCM_32BIT, C.ENCODING_PCM_FLOAT -> 32
            else -> return
        }
        val androidEncoding = when (encoding) {
            C.ENCODING_PCM_16BIT -> android.media.AudioFormat.ENCODING_PCM_16BIT
            C.ENCODING_PCM_24BIT -> 21 // ENCODING_PCM_24BIT_PACKED
            C.ENCODING_PCM_32BIT -> 22 // ENCODING_PCM_32BIT
            C.ENCODING_PCM_FLOAT -> android.media.AudioFormat.ENCODING_PCM_FLOAT
            else -> return
        }
        if (scratchWaveformBytes.size < length) {
            scratchWaveformBytes = ByteArray(length)
        }
        val dup = outBuffer.duplicate()
        dup.get(scratchWaveformBytes, 0, length)
        runCatching {
            hook.onWaveformPcmFrame(
                buffer = scratchWaveformBytes,
                read = length,
                channels = inputAudioFormat.channelCount,
                sampleRate = inputAudioFormat.sampleRate,
                validBitsPerSample = validBits,
                sampleEncoding = androidEncoding,
            )
        }
    }

    override fun onReset() {
        scratchFloats = FloatArray(0)
        scratchWaveformBytes = ByteArray(0)
    }

    private companion object {
        const val TAG = "OnlineMedia3Dsp"
        const val INV_INT16 = 1.0f / 32768.0f
        const val INV_INT24 = 1.0f / 8388608.0f
        const val INV_INT32 = 1.0 / 2147483648.0
        const val INV_24BIT_RNG = 1.0f / 16777216.0f
    }
}
