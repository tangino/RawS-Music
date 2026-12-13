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
        private const val MIN_MAX_BUFFERED_MS = 96L
        private const val MAX_ADAPTIVE_BUFFERED_MS = 520L
        private const val MIN_TRIM_TARGET_MS = 48L
        private const val MAX_ADAPTIVE_TRIM_TARGET_MS = 380L
        private const val BURST_GROUP_GAP_NS = 18_000_000L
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
    // 动态跟踪当前曲目的真实投喂窗口（兼容本地 FFmpeg 均匀 46ms 写块与网络 Media3 250ms 突击灌水）：
    // Media3 DefaultAudioSink 会在几毫秒内连续突击回调 queueInput 吐出 200~300ms PCM，随后等待 AudioTrack 消耗；
    // 只有让缓冲上限自适应容纳完整突击窗口，tickOnce 才能以恒定 125Hz 与 AudioTrack 同步匀速消化，彻底杜绝断流卡顿。
    private var observedWindowMs = 0f
    private var currentBurstMs = 0f
    private var lastSubmitNs = 0L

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
        observedWindowMs = 0f
        currentBurstMs = 0f
        lastSubmitNs = 0L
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

            // 根据当前播放源的真实突击窗口自适应缓冲上限与裁剪目标：
            // - 本地 FFmpeg（均匀 ~23-46ms 投喂）：窗口小，保持超低延迟；
            // - 网络 Media3（200-300ms 突击灌水 + 等待 AudioTrack 消耗）：完整保留整批突击 PCM，
            //   按 1.0x 真实音频时钟匀速 125Hz 切片，与扬声器输出同步且全程零断流卡顿。
            val bytesPerSecond = sampleRate.toLong() * frameBytes.toLong()
            if (bytesPerSecond > 0L) {
                val nowSubmitNs = SystemClock.elapsedRealtimeNanos()
                val chunkMs = (copyBytes.toFloat() * 1000f) / bytesPerSecond.toFloat()
                val prevSubmitNs = lastSubmitNs
                lastSubmitNs = nowSubmitNs
                if (prevSubmitNs > 0L) {
                    val gapNs = nowSubmitNs - prevSubmitNs
                    if (gapNs <= BURST_GROUP_GAP_NS) {
                        // 同一轮连续突击灌水，累加本批总时长
                        currentBurstMs = (currentBurstMs + chunkMs).coerceAtMost(420f)
                    } else {
                        // 新一轮到达：结合上一轮突击总量与静默间隔更新窗口
                        val gapMs = (gapNs / 1_000_000f).coerceIn(0f, 380f)
                        val sampleWindowMs = maxOf(currentBurstMs, gapMs, chunkMs)
                        observedWindowMs = if (observedWindowMs <= 0f) {
                            sampleWindowMs
                        } else if (sampleWindowMs > observedWindowMs) {
                            observedWindowMs * 0.25f + sampleWindowMs * 0.75f
                        } else {
                            observedWindowMs * 0.94f + sampleWindowMs * 0.06f
                        }.coerceIn(20f, 360f)
                        currentBurstMs = chunkMs
                    }
                } else {
                    currentBurstMs = chunkMs
                    observedWindowMs = chunkMs.coerceIn(20f, 360f)
                }

                val effectiveWindowMs = maxOf(observedWindowMs, currentBurstMs)
                val adaptiveTrimMs = (effectiveWindowMs.toLong() + 36L)
                    .coerceIn(MIN_TRIM_TARGET_MS, MAX_ADAPTIVE_TRIM_TARGET_MS)
                val adaptiveMaxMs = (effectiveWindowMs.toLong() + 140L)
                    .coerceIn(maxOf(MIN_MAX_BUFFERED_MS, adaptiveTrimMs + 48L), MAX_ADAPTIVE_BUFFERED_MS)

                val maxBufferedBytes = ((bytesPerSecond * adaptiveMaxMs) / 1000L)
                    .coerceAtMost(maxWrite.toLong()).toInt()
                if (ringCount > maxBufferedBytes && maxBufferedBytes > frameBytes) {
                    val targetBytes = ((bytesPerSecond * adaptiveTrimMs) / 1000L)
                        .coerceIn(frameBytes.toLong(), maxBufferedBytes.toLong()).toInt()
                    val excess = ringCount - targetBytes
                    val alignedExcess = (excess / frameBytes) * frameBytes
                    dropOldestLocked(alignedExcess)
                }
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
                    // 追赶阈值随真实投喂窗口自适应：仅在缓冲明显超过完整突击窗口时才温和追赶，
                    // 绝不在 Media3 250ms 突击窗口内提前抽干导致后半段断流卡顿。
                    val effectiveWindowMs = maxOf(observedWindowMs, currentBurstMs)
                    val catchupThresholdMs = (effectiveWindowMs + 45f).coerceIn(55f, 380f)
                    val paceScale = if (bufferedMs > catchupThresholdMs) {
                        1f + ((bufferedMs - catchupThresholdMs) / 180f).coerceIn(0f, 0.35f)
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
