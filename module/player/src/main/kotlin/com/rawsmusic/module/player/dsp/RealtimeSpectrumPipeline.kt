package com.rawsmusic.module.player.dsp

import android.os.SystemClock
import java.io.Closeable
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.ThreadFactory
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Continuous 125 Hz sub-chunk paced realtime mono spectrum pipeline.
 *
 * Audio playback engines typically write large PCM blocks (46–93 ms per block on AudioTrack /
 * OpenSL ES / USB). Consuming an entire block in one FFT call produces 10–21 Hz stepped jumps
 * followed by long idle holds. Instead, [submit] appends incoming PCM into a bounded lock-protected
 * ring buffer, and [tickOnce] slices out one display-aligned ~8 ms window (e.g. 384 frames at
 * 48 kHz) every 8 ms so the FFT slides continuously at 125 Hz with smooth low-latency pacing.
 */
class RealtimeSpectrumPipeline(
    private val onSpectrum: (FloatArray) -> Unit
) : Closeable {
    companion object {
        private const val FRAME_PERIOD_MS = 8L
        private const val RING_CAPACITY_BYTES = 512 * 1024
        private const val MAX_BUFFERED_MS = 160
        private const val TRIM_TARGET_MS = 110
        private const val CATCHUP_THRESHOLD_MS = 65f
        private const val INITIAL_SLICE_BYTES = 16 * 1024
    }

    private val frameLock = ReentrantLock()
    private val lifecycleLock = Any()
    private val analyzerLock = Any()
    private val analyzer = PerceptualSpectrumAnalyzer()
    private val executor = ScheduledThreadPoolExecutor(
        1,
        ThreadFactory { runnable ->
            Thread(runnable, "RawSMusic-Spectrum").apply {
                priority = Thread.NORM_PRIORITY
                isDaemon = true
            }
        }
    ).apply {
        removeOnCancelPolicy = true
        setExecuteExistingDelayedTasksAfterShutdownPolicy(false)
        setContinueExistingPeriodicTasksAfterShutdownPolicy(false)
    }

    // 连续 PCM 环形缓冲（零每帧分配）
    private val ringBuffer = ByteArray(RING_CAPACITY_BYTES)
    private var ringHead = 0
    private var ringTail = 0
    private var ringCount = 0

    // 当前环形缓冲的音频格式元数据
    private var streamChannels = 0
    private var streamSampleRate = 0
    private var streamSampleEncoding = 0
    private var streamValidBitsPerSample = 0
    private var streamFrameBytes = 0

    // 单次 8ms 切片读取缓冲（仅在分析线程使用）
    private var sliceBuffer = ByteArray(INITIAL_SLICE_BYTES)
    private var lastTickNs = 0L

    // 双缓冲输出数组，消除每次回调的 FloatArray 堆分配
    private val outputA = FloatArray(NativeStereoSpectrumAnalyzer.OUTPUT_SIZE)
    private val outputB = FloatArray(NativeStereoSpectrumAnalyzer.OUTPUT_SIZE)
    private var useBufferA = true

    @Volatile
    private var active = false
    @Volatile
    private var playing = false
    @Volatile
    private var closed = false
    private var ticker: ScheduledFuture<*>? = null

    private fun nextOutputBuffer(): FloatArray {
        val buf = if (useBufferA) outputA else outputB
        useBufferA = !useBufferA
        return buf
    }

    private fun clearRingLocked() {
        ringHead = 0
        ringTail = 0
        ringCount = 0
    }

    private fun dropOldestLocked(bytesToDrop: Int) {
        val drop = bytesToDrop.coerceIn(0, ringCount)
        if (drop <= 0) return
        ringHead = (ringHead + drop) % RING_CAPACITY_BYTES
        ringCount -= drop
        if (ringCount == 0) {
            ringHead = 0
            ringTail = 0
        }
    }

    fun setActive(value: Boolean) {
        if (closed) return
        synchronized(lifecycleLock) {
            if (active == value) return
            active = value
            if (value) {
                ticker?.cancel(false)
                frameLock.withLock {
                    clearRingLocked()
                    streamChannels = 0
                    streamSampleRate = 0
                    streamSampleEncoding = 0
                    streamValidBitsPerSample = 0
                    streamFrameBytes = 0
                }
                lastTickNs = 0L
                executor.execute {
                    synchronized(analyzerLock) {
                        analyzer.reset()
                    }
                    val buf = nextOutputBuffer()
                    buf.fill(0f)
                    onSpectrum(buf)
                }
                ticker = executor.scheduleAtFixedRate(
                    { tickOnce() },
                    FRAME_PERIOD_MS,
                    FRAME_PERIOD_MS,
                    TimeUnit.MILLISECONDS
                )
            } else {
                ticker?.cancel(false)
                ticker = null
                frameLock.withLock {
                    clearRingLocked()
                }
                lastTickNs = 0L
                executor.execute {
                    synchronized(analyzerLock) {
                        analyzer.reset()
                    }
                    val buf = nextOutputBuffer()
                    buf.fill(0f)
                    onSpectrum(buf)
                }
            }
        }
    }

    fun setPlaying(value: Boolean) {
        playing = value
        if (!value) {
            frameLock.withLock {
                clearRingLocked()
            }
        }
    }

    fun submit(
        buffer: ByteArray,
        read: Int,
        channels: Int,
        sampleRate: Int,
        sampleEncoding: Int,
        validBitsPerSample: Int
    ) {
        if (!active || closed || read <= 0 || channels <= 0 || sampleRate <= 0) return
        val bytesPerSample = when (sampleEncoding) {
            NativeStereoSpectrumAnalyzer.PCM_S16_LE -> 2
            NativeStereoSpectrumAnalyzer.PCM_S24_PACKED_LE -> 3
            NativeStereoSpectrumAnalyzer.PCM_S32_LE,
            NativeStereoSpectrumAnalyzer.PCM_FLOAT32_LE -> 4
            else -> return
        }
        val frameBytes = (bytesPerSample * channels).coerceAtLeast(1)
        val safeRead = read.coerceAtMost(buffer.size)
        val alignedRead = safeRead - (safeRead % frameBytes)
        if (alignedRead <= 0) return

        // 如果音频线程拿不到锁（极少发生），直接跳过以避免阻塞音频播放线程
        if (!frameLock.tryLock()) return
        try {
            if (!active || closed) return
            if (
                streamChannels != channels ||
                streamSampleRate != sampleRate ||
                streamSampleEncoding != sampleEncoding ||
                streamValidBitsPerSample != validBitsPerSample ||
                streamFrameBytes != frameBytes
            ) {
                clearRingLocked()
                streamChannels = channels
                streamSampleRate = sampleRate
                streamSampleEncoding = sampleEncoding
                streamValidBitsPerSample = validBitsPerSample
                streamFrameBytes = frameBytes
            }

            // 最多只保留最近 RING_CAPACITY_BYTES 的尾部，确保对齐 frameBytes
            val maxWrite = RING_CAPACITY_BYTES - (RING_CAPACITY_BYTES % frameBytes)
            val copyBytes = min(alignedRead, maxWrite)
            val sourceOffset = alignedRead - copyBytes

            val freeSpace = RING_CAPACITY_BYTES - ringCount
            if (copyBytes > freeSpace) {
                val overflow = copyBytes - freeSpace
                val alignedDrop = ((overflow + frameBytes - 1) / frameBytes) * frameBytes
                dropOldestLocked(alignedDrop)
            }

            val firstPart = min(copyBytes, RING_CAPACITY_BYTES - ringTail)
            System.arraycopy(buffer, sourceOffset, ringBuffer, ringTail, firstPart)
            val secondPart = copyBytes - firstPart
            if (secondPart > 0) {
                System.arraycopy(buffer, sourceOffset + firstPart, ringBuffer, 0, secondPart)
            }
            ringTail = (ringTail + copyBytes) % RING_CAPACITY_BYTES
            ringCount += copyBytes

            // 控制缓冲上限在 <= 160ms，超限时平滑裁掉最旧部分至 ~110ms，保证音画同步
            val bytesPerSecond = sampleRate.toLong() * frameBytes.toLong()
            val maxBufferedBytes = ((bytesPerSecond * MAX_BUFFERED_MS) / 1000L)
                .coerceAtMost(maxWrite.toLong()).toInt()
            if (ringCount > maxBufferedBytes && maxBufferedBytes > frameBytes) {
                val targetBytes = ((bytesPerSecond * TRIM_TARGET_MS) / 1000L)
                    .coerceIn(frameBytes.toLong(), maxBufferedBytes.toLong()).toInt()
                val excess = ringCount - targetBytes
                val alignedExcess = (excess / frameBytes) * frameBytes
                dropOldestLocked(alignedExcess)
            }
        } finally {
            frameLock.unlock()
        }
    }

    private fun tickOnce() {
        if (!active || closed) return

        val nowNs = SystemClock.elapsedRealtimeNanos()
        val dtSeconds = if (lastTickNs == 0L) {
            FRAME_PERIOD_MS / 1000f
        } else {
            ((nowNs - lastTickNs) / 1_000_000_000f).coerceIn(0.004f, 0.032f)
        }
        lastTickNs = nowNs

        var sliceBytes = 0
        var channels = 0
        var sampleRate = 0
        var sampleEncoding = 0
        var validBitsPerSample = 0

        if (playing) {
            frameLock.withLock {
                val fBytes = streamFrameBytes
                val sRate = streamSampleRate
                if (ringCount >= fBytes && fBytes > 0 && sRate > 0) {
                    val bytesPerSecond = sRate.toFloat() * fBytes.toFloat()
                    val bufferedMs = (ringCount.toFloat() / bytesPerSecond) * 1000f
                    // 缓冲略多时轻微加速平滑追赶，防止滞后堆积；正常时按真实 dt 精准切片
                    val paceScale = if (bufferedMs > CATCHUP_THRESHOLD_MS) {
                        1f + ((bufferedMs - CATCHUP_THRESHOLD_MS) / 100f).coerceIn(0f, 0.65f)
                    } else {
                        1f
                    }
                    val desiredFrames = (sRate * dtSeconds * paceScale).roundToInt().coerceAtLeast(1)
                    val availableFrames = ringCount / fBytes
                    val takeFrames = min(desiredFrames, availableFrames)
                    sliceBytes = takeFrames * fBytes

                    if (sliceBuffer.size < sliceBytes) {
                        sliceBuffer = ByteArray(sliceBytes)
                    }
                    val firstPart = min(sliceBytes, RING_CAPACITY_BYTES - ringHead)
                    System.arraycopy(ringBuffer, ringHead, sliceBuffer, 0, firstPart)
                    val secondPart = sliceBytes - firstPart
                    if (secondPart > 0) {
                        System.arraycopy(ringBuffer, 0, sliceBuffer, firstPart, secondPart)
                    }
                    ringHead = (ringHead + sliceBytes) % RING_CAPACITY_BYTES
                    ringCount -= sliceBytes
                    if (ringCount == 0) {
                        ringHead = 0
                        ringTail = 0
                    }

                    channels = streamChannels
                    sampleRate = sRate
                    sampleEncoding = streamSampleEncoding
                    validBitsPerSample = streamValidBitsPerSample
                }
            }
        }

        val outBuf = nextOutputBuffer()
        val updated = synchronized(analyzerLock) {
            if (sliceBytes > 0) {
                analyzer.analyze(
                    buffer = sliceBuffer,
                    read = sliceBytes,
                    channels = channels,
                    sampleRate = sampleRate,
                    sampleEncoding = sampleEncoding,
                    validBitsPerSample = validBitsPerSample,
                    output = outBuf
                )
            } else {
                analyzer.tick(paused = !playing, output = outBuf)
            }
        }
        if (updated && active && !closed) {
            onSpectrum(outBuf)
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        synchronized(lifecycleLock) {
            active = false
            ticker?.cancel(false)
            ticker = null
        }
        executor.shutdownNow()
        synchronized(analyzerLock) {
            analyzer.reset()
        }
    }
}
