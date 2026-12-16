package com.rawsmusic.module.player.dsp

import android.os.SystemClock
import com.rawsmusic.module.data.prefs.AppPreferences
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
        // 1.5 MB 环形缓冲（48kHz 16-bit 立体声可容纳 >8 秒 PCM），覆盖最大 800ms 同步延迟 + 突击缓冲
        private const val RING_CAPACITY_BYTES = 1536 * 1024
        private const val MAX_CHUNK_QUEUE = 512
        private const val INITIAL_SLICE_BYTES = 16 * 1024
        private const val DEFAULT_SYNC_OFFSET_MS = 300
        private const val MAX_SYNC_OFFSET_MS = 800
        private const val MAX_STREAM_LEAD_NS = 1_400_000_000L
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

    // 分片音频时间戳队列：记录每一批入队 PCM 的字节数与连续音频流逻辑起始时刻（单调纳秒），
    // 确保每一毫秒 PCM 严格在送入 AudioTrack 后精确等待 syncOffsetMs 再进入 FFT，彻底根治频谱抢跑。
    private val chunkByteCounts = IntArray(MAX_CHUNK_QUEUE)
    private val chunkStartNs = LongArray(MAX_CHUNK_QUEUE)
    private var chunkHead = 0
    private var chunkTail = 0
    private var chunkCount = 0
    private var streamClockEndNs = 0L

    // 当前环形缓冲的音频格式元数据
    private var streamChannels = 0
    private var streamSampleRate = 0
    private var streamSampleEncoding = 0
    private var streamValidBitsPerSample = 0
    private var streamFrameBytes = 0

    // 单次 8ms 切片读取缓冲（仅在分析线程使用）
    private var sliceBuffer = ByteArray(INITIAL_SLICE_BYTES)
    private var lastTickNs = 0L
    @Volatile
    private var cachedSyncOffsetMs: Int = DEFAULT_SYNC_OFFSET_MS
    private var syncPrefCounter: Int = 0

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
        chunkHead = 0
        chunkTail = 0
        chunkCount = 0
        streamClockEndNs = 0L
    }

    private fun dropOldestChunkLocked() {
        if (chunkCount <= 0) {
            clearRingLocked()
            return
        }
        val bytes = chunkByteCounts[chunkHead].coerceIn(0, ringCount)
        chunkHead = (chunkHead + 1) % MAX_CHUNK_QUEUE
        chunkCount--
        if (bytes > 0) {
            ringHead = (ringHead + bytes) % RING_CAPACITY_BYTES
            ringCount -= bytes
        }
        if (ringCount <= 0 || chunkCount <= 0) {
            clearRingLocked()
        }
    }

    private fun consumeChunkBytesLocked(consumedBytes: Int, bytesPerSecond: Long) {
        var remaining = consumedBytes
        while (remaining > 0 && chunkCount > 0) {
            val headBytes = chunkByteCounts[chunkHead]
            if (remaining >= headBytes) {
                remaining -= headBytes
                chunkHead = (chunkHead + 1) % MAX_CHUNK_QUEUE
                chunkCount--
            } else {
                chunkByteCounts[chunkHead] = headBytes - remaining
                if (bytesPerSecond > 0L) {
                    val advanceNs = (remaining.toLong() * 1_000_000_000L) / bytesPerSecond
                    chunkStartNs[chunkHead] += advanceNs
                }
                remaining = 0
            }
        }
        if (ringCount <= 0 || chunkCount <= 0) {
            ringHead = 0
            ringTail = 0
            ringCount = 0
            chunkHead = 0
            chunkTail = 0
            chunkCount = 0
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
        val changed = playing != value
        playing = value
        if (!value) {
            frameLock.withLock {
                clearRingLocked()
            }
            lastTickNs = 0L
        } else if (changed) {
            // 暂停恢复播放时重置帧间隔基准，避免首帧时间差跳变导致频谱卡顿或冻结
            lastTickNs = 0L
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

            while ((RING_CAPACITY_BYTES - ringCount) < copyBytes && chunkCount > 0) {
                dropOldestChunkLocked()
            }
            if (chunkCount >= MAX_CHUNK_QUEUE) {
                dropOldestChunkLocked()
            }
            if ((RING_CAPACITY_BYTES - ringCount) < copyBytes) {
                clearRingLocked()
            }

            val firstPart = min(copyBytes, RING_CAPACITY_BYTES - ringTail)
            System.arraycopy(buffer, sourceOffset, ringBuffer, ringTail, firstPart)
            val secondPart = copyBytes - firstPart
            if (secondPart > 0) {
                System.arraycopy(buffer, sourceOffset + firstPart, ringBuffer, 0, secondPart)
            }
            ringTail = (ringTail + copyBytes) % RING_CAPACITY_BYTES
            ringCount += copyBytes

            // 连续音频流逻辑时间戳：同一轮 Media3 突击灌水的多个块按各自音频时长顺延铺开，
            // 保证块内每 1 毫秒音频都能精确匹配对应的扬声器发声时刻。
            val bytesPerSecond = sampleRate.toLong() * frameBytes.toLong()
            val nowSubmitNs = SystemClock.elapsedRealtimeNanos()
            val chunkDurationNs = if (bytesPerSecond > 0L) {
                (copyBytes.toLong() * 1_000_000_000L) / bytesPerSecond
            } else {
                0L
            }
            val logicalStartNs = when {
                streamClockEndNs <= 0L -> nowSubmitNs
                streamClockEndNs > nowSubmitNs + MAX_STREAM_LEAD_NS -> nowSubmitNs
                streamClockEndNs > nowSubmitNs -> streamClockEndNs
                else -> nowSubmitNs
            }
            streamClockEndNs = logicalStartNs + chunkDurationNs

            chunkByteCounts[chunkTail] = copyBytes
            chunkStartNs[chunkTail] = logicalStartNs
            chunkTail = (chunkTail + 1) % MAX_CHUNK_QUEUE
            chunkCount++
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

        if ((syncPrefCounter++ and 0x07) == 0) {
            cachedSyncOffsetMs = runCatching {
                AppPreferences.UI.AudioMotion.syncOffsetMs.coerceIn(0, MAX_SYNC_OFFSET_MS)
            }.getOrDefault(DEFAULT_SYNC_OFFSET_MS)
        }

        if (playing) {
            frameLock.withLock {
                val fBytes = streamFrameBytes
                val sRate = streamSampleRate
                if (ringCount >= fBytes && chunkCount > 0 && fBytes > 0 && sRate > 0) {
                    val bytesPerSecond = sRate.toLong() * fBytes.toLong()
                    val delayNs = cachedSyncOffsetMs.toLong().coerceIn(0L, MAX_SYNC_OFFSET_MS.toLong()) * 1_000_000L
                    val headDueNs = chunkStartNs[chunkHead] + delayNs

                    if (nowNs < headDueNs) {
                        // 队头音频尚未到达扬声器发声时刻：严格等待，绝不提前抢跑
                        sliceBytes = 0
                    } else {
                        val lagMs = ((nowNs - headDueNs) / 1_000_000f).coerceAtLeast(0f)
                        // 若滞后超过 260ms（如用户刚把同步延迟从 500ms 快速拉低到 100ms），直接平滑跳齐多余积压
                        if (lagMs > 260f && bytesPerSecond > 0L) {
                            val skipMs = (lagMs - 40f).coerceAtLeast(0f)
                            val skipFrames = ((sRate * skipMs) / 1000f).toInt()
                            val maxSkipFrames = (ringCount / fBytes) - (sRate * dtSeconds).roundToInt().coerceAtLeast(1)
                            val actualSkipBytes = skipFrames.coerceIn(0, maxSkipFrames.coerceAtLeast(0)) * fBytes
                            if (actualSkipBytes > 0) {
                                ringHead = (ringHead + actualSkipBytes) % RING_CAPACITY_BYTES
                                ringCount -= actualSkipBytes
                                consumeChunkBytesLocked(actualSkipBytes, bytesPerSecond)
                            }
                        }

                        // 正常跟随真实音频时钟 1.0x 匀速消耗；轻微滞后时温和微调追齐
                        val paceScale = if (lagMs > 28f) {
                            1f + ((lagMs - 28f) / 140f).coerceIn(0f, 0.40f)
                        } else {
                            1f
                        }
                        val desiredFrames = (sRate * dtSeconds * paceScale).roundToInt().coerceAtLeast(1)
                        val availableFrames = ringCount / fBytes
                        val takeFrames = min(desiredFrames, availableFrames)
                        sliceBytes = takeFrames * fBytes

                        if (sliceBytes > 0) {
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
                            consumeChunkBytesLocked(sliceBytes, bytesPerSecond)

                            channels = streamChannels
                            sampleRate = sRate
                            sampleEncoding = streamSampleEncoding
                            validBitsPerSample = streamValidBitsPerSample
                        }
                    }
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
