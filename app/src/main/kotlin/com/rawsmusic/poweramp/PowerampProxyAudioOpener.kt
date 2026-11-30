package com.rawsmusic.poweramp

import android.content.Context
import android.os.Build
import android.os.CancellationSignal
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.os.ProxyFileDescriptorCallback
import android.os.storage.StorageManager
import android.system.ErrnoException
import android.system.OsConstants
import androidx.annotation.RequiresApi
import com.rawsmusic.core.common.utils.AppLogger
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileNotFoundException
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * 基于 Android 8+ `StorageManager.openProxyFileDescriptor` 的“单连接边下边播 + 断点续传 + 本地缓存”代理流。
 *
 * 设计要点：
 * 1. **1 首歌只用 1 条顺序 HTTP 长连接**持续写入本地临时文件，避免频繁发起上百次零碎 Range 请求触发 CDN 限流或连接重置；
 * 2. **严格校验 `206 Partial Content` 与 `Content-Range` 起始偏移**：绝不把返回 `200 OK` 的文件头误写到中间偏移，
 *    彻底根除 `libffmpeg: invalid sync code / invalid frame header / decode_frame() failed`；
 * 3. **中途断流自动 Range 续传（最多 3 次）**，网络短时抖动不会导致播到一半跳过下一首；
 * 4. **完整下载后自动归档到 LRU 磁盘缓存（上限 300 MB）**，重播同一首歌直接返回本地只读 FD，零延迟秒开。
 */
internal object PowerampProxyAudioOpener {

    private const val TAG = "PowerampProxy"
    private const val INITIAL_PROBE_BYTES = 64 * 1024 // 首包校验 64 KB
    private const val STREAM_IO_BUFFER_BYTES = 64 * 1024 // 顺序下载缓冲 64 KB
    private const val DIRECT_FILE_WAIT_MS = 4_500L // 优先等待最多 4.5s 整曲落盘，直接返回真实本地 FD 绕开 FUSE
    private const val MAX_RESUME_RETRIES = 3
    private const val WAIT_DATA_TIMEOUT_MS = 20_000L
    private const val MAX_CACHE_BYTES = 300L * 1024L * 1024L // 300 MB
    private const val HANDLER_POOL_SIZE = 3

    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .retryOnConnectionFailure(true)
            .build()
    }

    private val handlerRoundRobin = AtomicInteger(0)
    private val proxyHandlers: Array<Handler> by lazy {
        Array(HANDLER_POOL_SIZE) { idx ->
            val thread = HandlerThread("PowerampProxyIO-$idx").apply { start() }
            Handler(thread.looper)
        }
    }

    private fun nextHandler(): Handler {
        val index = Math.floorMod(handlerRoundRobin.getAndIncrement(), HANDLER_POOL_SIZE)
        return proxyHandlers[index]
    }

    @Throws(FileNotFoundException::class)
    fun openRemoteTrack(
        context: Context,
        track: PowerampLibraryCatalog.CatalogTrack,
        signal: CancellationSignal?,
    ): ParcelFileDescriptor {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            throw FileNotFoundException("ProxyFileDescriptor requires Android 8.0+")
        }
        if (signal?.isCanceled == true) {
            throw FileNotFoundException("Cancelled before resolve")
        }

        val cacheDir = File(context.cacheDir, "poweramp_stream_cache").apply { mkdirs() }
        val cacheKey = sha256Short("${track.sourceKind.name}:${track.rawPath}")
        val doneFile = File(cacheDir, "$cacheKey.done")
        if (doneFile.isFile && doneFile.length() > INITIAL_PROBE_BYTES) {
            doneFile.setLastModified(System.currentTimeMillis())
            AppLogger.i(TAG, "命中完整本地缓存直接播放 title=${track.title} size=${doneFile.length()}")
            return ParcelFileDescriptor.open(doneFile, ParcelFileDescriptor.MODE_READ_ONLY)
        }

        val resolved = PowerampLibraryCatalog.resolveDynamicUrl(context, track)
            ?: throw FileNotFoundException("无法解析播放直链: ${track.title}")

        val storageManager = context.getSystemService(StorageManager::class.java)
            ?: throw FileNotFoundException("StorageManager unavailable")

        val partFile = File(cacheDir, "${cacheKey}_${System.nanoTime()}.part")
        val session = ProgressiveDownloadSession(
            title = track.title,
            resolved = resolved,
            partFile = partFile,
            doneFile = doneFile,
            cacheDir = cacheDir,
        )

        if (!session.startAndAwaitReady(signal)) {
            session.close()
            throw FileNotFoundException("远端音频不可用或首包校验失败: ${track.title}")
        }

        // 若在快速窗口内已整曲下载完成，直接返回真实本地文件 FD：
        // Poweramp 走纯内核本地文件读取，彻底绕开 FUSE 与后台进程限频，播放稳定性与本地歌曲 100% 一致！
        session.takeCompletedLocalFile()?.let { localDone ->
            session.close()
            AppLogger.i(TAG, "整曲快速落盘完成，返回本地 FD title=${track.title} size=${localDone.length()}")
            return ParcelFileDescriptor.open(localDone, ParcelFileDescriptor.MODE_READ_ONLY)
        }

        val callback = ProgressiveProxyCallback(session)
        return try {
            storageManager.openProxyFileDescriptor(
                ParcelFileDescriptor.MODE_READ_ONLY,
                callback,
                nextHandler(),
            )
        } catch (t: Throwable) {
            session.close()
            AppLogger.e(TAG, "openProxyFileDescriptor 失败 title=${track.title}", t)
            throw FileNotFoundException("openProxyFileDescriptor failed: ${t.message}")
        }
    }

    internal fun parseTotalLength(
        contentRangeHeader: String?,
        contentLengthHeader: String?,
        isPartial: Boolean,
    ): Long {
        if (!contentRangeHeader.isNullOrBlank()) {
            // 格式示例: bytes 0-65535/12345678
            val slashIdx = contentRangeHeader.lastIndexOf('/')
            if (slashIdx > 0 && slashIdx < contentRangeHeader.lastIndex) {
                val totalStr = contentRangeHeader.substring(slashIdx + 1).trim()
                totalStr.toLongOrNull()?.takeIf { it > 0L }?.let { return it }
            }
        }
        if (!isPartial) {
            contentLengthHeader?.trim()?.toLongOrNull()?.takeIf { it > 0L }?.let { return it }
        }
        return -1L
    }

    internal fun parseContentRangeStart(contentRangeHeader: String?): Long? {
        if (contentRangeHeader.isNullOrBlank()) return null
        // 格式示例: bytes 1024-2047/12345678
        val trimmed = contentRangeHeader.trim()
        if (!trimmed.startsWith("bytes", ignoreCase = true)) return null
        val rangePart = trimmed.substringAfter(' ', "").substringBefore('/').trim()
        val startStr = rangePart.substringBefore('-', "").trim()
        return startStr.toLongOrNull()?.takeIf { it >= 0L }
    }

    internal fun looksLikeErrorDocument(bytes: ByteArray): Boolean {
        if (bytes.size < 8) return false
        val prefix = String(bytes, 0, minOf(bytes.size, 64), Charsets.UTF_8).trimStart()
        return prefix.startsWith("<!DOCTYPE", ignoreCase = true) ||
            prefix.startsWith("<html", ignoreCase = true) ||
            prefix.startsWith("<?xml", ignoreCase = true) ||
            (prefix.startsWith("{") && prefix.contains("\"code\""))
    }

    private fun buildRequest(
        resolved: PowerampLibraryCatalog.ResolvedPlayableUrl,
        rangeStart: Long? = null,
        rangeEnd: Long? = null,
    ): Request {
        val builder = Request.Builder().url(resolved.url)
        var hasUserAgent = false
        resolved.headers.forEach { (k, v) ->
            val key = k.trim()
            val value = v.replace("\r", "").replace("\n", "").trim()
            if (key.isNotEmpty() && value.isNotEmpty()) {
                if (key.equals("User-Agent", ignoreCase = true)) hasUserAgent = true
                builder.header(key, value)
            }
        }
        if (!hasUserAgent) {
            val ua = resolved.userAgent?.takeIf { it.isNotBlank() } ?: "Mozilla/5.0 (Android)"
            builder.header("User-Agent", ua)
        }
        if (rangeStart != null && rangeStart >= 0L) {
            val rangeHeader = if (rangeEnd != null && rangeEnd >= rangeStart) {
                "bytes=$rangeStart-$rangeEnd"
            } else {
                "bytes=$rangeStart-"
            }
            builder.header("Range", rangeHeader)
        }
        return builder.build()
    }

    private fun sha256Short(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        return digest.take(12).joinToString("") { "%02x".format(it) }
    }

    private fun trimStreamCache(cacheDir: File) {
        runCatching {
            val files = cacheDir.listFiles { f -> f.isFile && f.name.endsWith(".done") }
                ?.sortedBy { it.lastModified() }
                ?: return
            var total = files.sumOf { it.length() }
            for (f in files) {
                if (total <= MAX_CACHE_BYTES) break
                val len = f.length()
                if (f.delete()) {
                    total -= len
                }
            }
        }
    }

    /**
     * 单连接顺序下载会话：后台线程将音频流连续写入 [partFile]，下载完成后原子重命名为 [doneFile]。
     */
    private class ProgressiveDownloadSession(
        val title: String,
        private val resolved: PowerampLibraryCatalog.ResolvedPlayableUrl,
        private val partFile: File,
        private val doneFile: File,
        private val cacheDir: File,
    ) {
        private val lock = Object()

        @Volatile
        var totalSize: Long = -1L
            private set

        @Volatile
        var downloadedBytes: Long = 0L
            private set

        @Volatile
        var supportsRange: Boolean = false
            private set

        @Volatile
        private var headerReady: Boolean = false

        @Volatile
        private var completed: Boolean = false

        @Volatile
        private var failed: Boolean = false

        @Volatile
        private var closed: Boolean = false

        @Volatile
        private var activeCall: Call? = null

        private var readerRaf: RandomAccessFile? = null

        fun startAndAwaitReady(signal: CancellationSignal?): Boolean {
            signal?.setOnCancelListener { close() }
            val worker = Thread({ runDownloadLoop() }, "PowerampStream-$title")
            worker.isDaemon = true
            worker.start()

            val headerDeadline = System.currentTimeMillis() + 12_000L
            synchronized(lock) {
                while (!headerReady && !failed && !closed) {
                    val remaining = headerDeadline - System.currentTimeMillis()
                    if (remaining <= 0L) break
                    lock.wait(minOf(remaining, 200L))
                }
            }
            if (!headerReady || totalSize <= 0L || closed) {
                return false
            }

            // 首包就绪后再最多等待 DIRECT_FILE_WAIT_MS，让常见 MP3/FLAC 直接整曲落盘，
            // 从而直接向 Poweramp 返回真实本地文件 FD，彻底避免 FUSE 后台限频导致的音频 Underrun 卡顿。
            val completeDeadline = System.currentTimeMillis() + DIRECT_FILE_WAIT_MS
            synchronized(lock) {
                while (!completed && !failed && !closed) {
                    val remaining = completeDeadline - System.currentTimeMillis()
                    if (remaining <= 0L) break
                    lock.wait(minOf(remaining, 100L))
                }
            }
            if (closed) return false
            if (completed && doneFile.isFile && doneFile.length() == totalSize) {
                return true
            }
            return runCatching {
                readerRaf = RandomAccessFile(partFile, "r")
                true
            }.getOrDefault(false)
        }

        fun takeCompletedLocalFile(): File? {
            if (!completed) return null
            return doneFile.takeIf { it.isFile && it.length() > INITIAL_PROBE_BYTES }
        }

        fun readAt(offset: Long, size: Int, out: ByteArray): Int {
            if (closed) return -1
            val expectedTotal = totalSize
            if (expectedTotal <= 0L || offset >= expectedTotal) return 0
            val toRead = minOf(size.toLong(), expectedTotal - offset).toInt()
            if (toRead <= 0) return 0

            // 若用户拖动进度条跳到很后面（超过当前已下载 2MB），且服务器支持 Range，则直接做一次精确 206 读取
            val currentDownloaded = downloadedBytes
            if (supportsRange && !completed && offset > currentDownloaded + 2L * 1024L * 1024L) {
                val direct = fetchExactRange(offset, offset + toRead - 1L)
                if (direct != null && direct.isNotEmpty()) {
                    val copied = minOf(toRead, direct.size)
                    System.arraycopy(direct, 0, out, 0, copied)
                    return copied
                }
            }

            // 常规顺序播放或小范围 Seek：等待单连接顺序下载推进到 offset + 1（至少有可读字节）
            val deadline = System.currentTimeMillis() + WAIT_DATA_TIMEOUT_MS
            synchronized(lock) {
                while (downloadedBytes <= offset && !completed && !failed && !closed) {
                    val remaining = deadline - System.currentTimeMillis()
                    if (remaining <= 0L) break
                    lock.wait(minOf(remaining, 200L))
                }
            }

            val available = downloadedBytes - offset
            if (available <= 0L) {
                return if (completed) 0 else -1
            }

            val raf = readerRaf ?: return -1
            val canRead = minOf(toRead.toLong(), available).toInt()
            return synchronized(raf) {
                raf.seek(offset)
                val n = raf.read(out, 0, canRead)
                if (n < 0) 0 else n
            }
        }

        fun close() {
            closed = true
            runCatching { activeCall?.cancel() }
            activeCall = null
            synchronized(lock) {
                lock.notifyAll()
            }
            runCatching { readerRaf?.close() }
            readerRaf = null
            if (!completed) {
                runCatching { partFile.delete() }
            }
        }

        private fun runDownloadLoop() {
            var writerRaf: RandomAccessFile? = null
            try {
                writerRaf = RandomAccessFile(partFile, "rw")
                var retryCount = 0
                val ioBuf = ByteArray(STREAM_IO_BUFFER_BYTES)

                while (!closed && !completed) {
                    val resumeOffset = downloadedBytes
                    val req = if (resumeOffset > 0L) {
                        buildRequest(resolved, rangeStart = resumeOffset, rangeEnd = null)
                    } else {
                        // 首次请求直接不带 Range 结束边界，使用单条长连接顺流下载全曲
                        buildRequest(resolved, rangeStart = 0L, rangeEnd = null)
                    }
                    val call = httpClient.newCall(req)
                    activeCall = call

                    var shouldRetry = false
                    try {
                        call.execute().use { resp ->
                            val code = resp.code
                            if (code != 200 && code != 206) {
                                AppLogger.w(TAG, "流下载 HTTP $code title=$title offset=$resumeOffset")
                                shouldRetry = true
                                return@use
                            }
                            val contentType = resp.header("Content-Type").orEmpty().lowercase()
                            if (contentType.contains("text/html") ||
                                contentType.contains("application/json") ||
                                contentType.contains("text/plain") ||
                                contentType.contains("application/xml")
                            ) {
                                AppLogger.w(TAG, "拦截非音频响应 Content-Type=$contentType title=$title")
                                failed = true
                                return@use
                            }

                            // 断点续传必须严格校验 206 及起始偏移，绝不把 200 的文件头写入中间偏移！
                            if (resumeOffset > 0L) {
                                if (code != 206) {
                                    AppLogger.w(TAG, "续传返回非 206(code=$code)，拒绝写入避免帧错位 title=$title")
                                    failed = true
                                    return@use
                                }
                                val actualStart = parseContentRangeStart(resp.header("Content-Range"))
                                if (actualStart != null && actualStart != resumeOffset) {
                                    AppLogger.w(TAG, "续传偏移不匹配 expected=$resumeOffset actual=$actualStart title=$title")
                                    failed = true
                                    return@use
                                }
                            } else {
                                supportsRange = code == 206 ||
                                    resp.header("Accept-Ranges").orEmpty().contains("bytes", ignoreCase = true)
                                val parsedLen = parseTotalLength(
                                    contentRangeHeader = resp.header("Content-Range"),
                                    contentLengthHeader = resp.header("Content-Length"),
                                    isPartial = code == 206,
                                )
                                if (parsedLen <= 0L) {
                                    AppLogger.w(TAG, "无法获取有效文件大小 code=$code title=$title")
                                    failed = true
                                    return@use
                                }
                                totalSize = parsedLen
                            }

                            val stream = resp.body?.byteStream()
                            if (stream == null) {
                                shouldRetry = true
                                return@use
                            }

                            val activeWriter = writerRaf ?: run {
                                failed = true
                                return@use
                            }
                            activeWriter.seek(resumeOffset)
                            var firstChunkChecked = resumeOffset > 0L
                            while (!closed) {
                                val n = stream.read(ioBuf)
                                if (n < 0) break
                                if (n == 0) continue

                                if (!firstChunkChecked) {
                                    firstChunkChecked = true
                                    val sample = if (n == ioBuf.size) ioBuf else ioBuf.copyOf(n)
                                    if (looksLikeErrorDocument(sample)) {
                                        AppLogger.w(TAG, "首包内容为错误页，拒绝播放 title=$title")
                                        failed = true
                                        return@use
                                    }
                                }

                                activeWriter.write(ioBuf, 0, n)
                                val newDownloaded = downloadedBytes + n
                                downloadedBytes = newDownloaded

                                if (!headerReady && (newDownloaded >= INITIAL_PROBE_BYTES || newDownloaded >= totalSize)) {
                                    headerReady = true
                                    synchronized(lock) { lock.notifyAll() }
                                } else {
                                    synchronized(lock) { lock.notifyAll() }
                                }
                            }

                            if (downloadedBytes >= totalSize && totalSize > 0L) {
                                // 先关闭写句柄并立即原子落盘 doneFile，再设置 completed 并唤醒等待线程
                                runCatching { activeWriter.close() }
                                writerRaf = null
                                runCatching {
                                    if (partFile.isFile && partFile.length() == totalSize) {
                                        if (!partFile.renameTo(doneFile)) {
                                            partFile.copyTo(doneFile, overwrite = true)
                                            partFile.delete()
                                        }
                                        trimStreamCache(cacheDir)
                                    }
                                }
                                completed = true
                                headerReady = true
                                synchronized(lock) { lock.notifyAll() }
                            } else if (!closed && !failed) {
                                // 连接提前 EOF，尝试断点续传
                                shouldRetry = true
                            }
                        }
                    } catch (t: Throwable) {
                        if (!closed) {
                            AppLogger.w(TAG, "流下载中断 title=$title offset=$downloadedBytes: ${t.message}")
                            shouldRetry = true
                        }
                    } finally {
                        if (activeCall === call) activeCall = null
                    }

                    if (completed || failed || closed) break
                    if (shouldRetry && supportsRange && downloadedBytes > 0L && retryCount < MAX_RESUME_RETRIES) {
                        retryCount += 1
                        AppLogger.i(TAG, "尝试断点续传($retryCount/$MAX_RESUME_RETRIES) title=$title offset=$downloadedBytes")
                        Thread.sleep(300L * retryCount)
                    } else {
                        failed = true
                        break
                    }
                }
            } catch (t: Throwable) {
                if (!closed) {
                    AppLogger.e(TAG, "流下载会话异常 title=$title", t)
                    failed = true
                }
            } finally {
                runCatching { writerRaf?.close() }
                if (completed && partFile.isFile && partFile.length() == totalSize) {
                    runCatching {
                        if (!doneFile.exists()) {
                            partFile.copyTo(doneFile, overwrite = true)
                            trimStreamCache(cacheDir)
                        }
                    }
                }
                if (closed) {
                    runCatching { partFile.delete() }
                }
                synchronized(lock) { lock.notifyAll() }
            }
        }

        private fun fetchExactRange(start: Long, endInclusive: Long): ByteArray? {
            if (closed) return null
            val req = buildRequest(resolved, rangeStart = start, rangeEnd = endInclusive)
            return runCatching {
                httpClient.newCall(req).execute().use { resp ->
                    if (resp.code != 206) return null
                    val actualStart = parseContentRangeStart(resp.header("Content-Range"))
                    if (actualStart != null && actualStart != start) return null
                    resp.body?.bytes()
                }
            }.getOrNull()
        }
    }

    @RequiresApi(Build.VERSION_CODES.O)
    private class ProgressiveProxyCallback(
        private val session: ProgressiveDownloadSession,
    ) : ProxyFileDescriptorCallback() {

        override fun onGetSize(): Long = session.totalSize.coerceAtLeast(0L)

        @Throws(ErrnoException::class)
        override fun onRead(offset: Long, size: Int, data: ByteArray): Int {
            val n = session.readAt(offset, size, data)
            if (n < 0) {
                throw ErrnoException("onRead", OsConstants.EIO)
            }
            return n
        }

        override fun onFsync() = Unit

        override fun onRelease() {
            session.close()
        }
    }
}
