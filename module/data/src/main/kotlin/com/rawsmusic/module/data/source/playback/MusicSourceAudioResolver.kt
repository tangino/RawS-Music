package com.rawsmusic.module.data.source.playback

import android.content.Context
import com.rawsmusic.core.common.source.RawResolvedAudioSource
import com.rawsmusic.core.common.source.RawSourceMediaItem
import com.rawsmusic.core.common.source.RawSourceQuality
import com.rawsmusic.core.common.utils.AppLogger
import com.rawsmusic.core.common.utils.OnlinePlaybackDiagnostics
import android.os.SystemClock
import com.rawsmusic.module.data.source.InstalledLxSource
import com.rawsmusic.module.data.source.LxSourcePluginStore
import com.rawsmusic.module.data.source.MusicSourcePluginStore
import com.rawsmusic.module.data.source.SourcePlatformBindingStore
import com.rawsmusic.module.data.source.kuwo.KuwoCarAudioEngine
import com.rawsmusic.module.data.source.runtime.LxCatalogSearchService
import com.rawsmusic.module.data.source.runtime.MusicSourceRuntimeClient
import kotlinx.coroutines.CancellationException

/** Shared resolver used by independent online playback and download flows. */
object MusicSourceAudioResolver {
    val qualityOrderHighToLow: List<RawSourceQuality> = listOf(
        RawSourceQuality.HiRes,
        RawSourceQuality.Lossless,
        RawSourceQuality.Super,
        RawSourceQuality.High,
        RawSourceQuality.Standard,
    )

    val qualityOrderLowToHigh: List<RawSourceQuality> = qualityOrderHighToLow.reversed()

    fun preferredQuality(
        item: RawSourceMediaItem,
        preferred: RawSourceQuality,
    ): RawSourceQuality {
        val available = item.availableQualities.ifEmpty { setOf(RawSourceQuality.Standard) }
        if (preferred in available) return preferred
        return qualityCandidates(item, preferred).firstOrNull() ?: RawSourceQuality.Standard
    }

    fun qualityCandidates(
        item: RawSourceMediaItem,
        preferred: RawSourceQuality,
    ): List<RawSourceQuality> {
        val available = item.availableQualities.ifEmpty { setOf(RawSourceQuality.Standard) }
        val preferredIndex = qualityOrderLowToHigh.indexOf(preferred).coerceAtLeast(0)
        val atOrBelow = qualityOrderLowToHigh
            .take(preferredIndex + 1)
            .asReversed()
            .filter { it in available }
        if (atOrBelow.isNotEmpty()) return atOrBelow

        // This only happens when a restored preference is not advertised by the current source.
        return qualityOrderLowToHigh
            .drop(preferredIndex + 1)
            .filter { it in available }
            .ifEmpty { listOf(RawSourceQuality.Standard) }
    }

    interface OnlineAudioFallbackResolver {
        suspend fun resolveOnline(
            context: Context,
            item: RawSourceMediaItem,
            requestedQuality: RawSourceQuality,
        ): RawResolvedAudioSource?

        fun peekCachedSource(
            item: RawSourceMediaItem,
            requestedQuality: RawSourceQuality,
        ): RawResolvedAudioSource? = null

        fun onResolvedSource(
            item: RawSourceMediaItem,
            requestedQuality: RawSourceQuality,
            source: RawResolvedAudioSource,
        ) {}
    }

    fun interface AudioUrlValidator {
        suspend fun validate(
            url: String,
            expectedDurationMs: Long,
            sourceId: String,
            expectedBitrateKbps: Int,
        ): Pair<String, Long>?
    }

    fun interface QuickJsLxAudioResolver {
        suspend fun resolveQuickJs(
            context: Context,
            source: InstalledLxSource,
            item: RawSourceMediaItem,
            quality: RawSourceQuality,
        ): RawResolvedAudioSource?
    }

    @Volatile
    var onlineFallbackResolver: OnlineAudioFallbackResolver? = null

    @Volatile
    var audioUrlValidator: AudioUrlValidator? = null

    @Volatile
    var quickJsLxAudioResolver: QuickJsLxAudioResolver? = null

    private data class CachedResolvedSource(val source: RawResolvedAudioSource, val expireAtMs: Long)
    private val memorySourceCache = android.util.LruCache<String, CachedResolvedSource>(200)

    /** 供在线广场解析成功后反向写入共享内存缓存，让本地歌单播放直接 0ms 复用。 */
    fun putCachedSource(
        item: RawSourceMediaItem,
        requestedQuality: RawSourceQuality,
        source: RawResolvedAudioSource,
        ttlMs: Long = 15 * 60 * 1000L,
    ) {
        if (source.url.isBlank() || !source.url.startsWith("http", ignoreCase = true)) return
        val cacheKey = buildCacheKey(item, requestedQuality)
        memorySourceCache.put(cacheKey, CachedResolvedSource(source, System.currentTimeMillis() + ttlMs))
    }

    init {
        // 歌手/单曲寻源平台绑定发生变更时，立即失效内存解析缓存，保证下次播放立刻按新平台寻源
        SourcePlatformBindingStore.addOnChangedListener {
            memorySourceCache.evictAll()
        }
    }

    private fun buildCacheKey(item: RawSourceMediaItem, quality: RawSourceQuality): String {
        val identity = item.remoteId.ifBlank { item.stableIdentity }
        val pref = com.rawsmusic.module.data.prefs.AppPreferences.Source.preferredQuality
        val boundPlatform = SourcePlatformBindingStore.resolveBoundPlatformId(
            title = item.title,
            artist = item.artists.joinToString("/"),
        ).orEmpty()
        return "${item.sourceId}:$identity:${quality.name}:$pref:$boundPlatform"
    }

    fun peekMemoryCache(item: RawSourceMediaItem, quality: RawSourceQuality): RawResolvedAudioSource? {
        val cacheKey = buildCacheKey(item, quality)
        val now = System.currentTimeMillis()
        val cached = memorySourceCache.get(cacheKey)
        if (cached != null && cached.expireAtMs > now) {
            return cached.source
        }
        return onlineFallbackResolver?.peekCachedSource(item, quality)
    }

    fun evictCache(item: RawSourceMediaItem, quality: RawSourceQuality? = null) {
        if (quality != null) {
            memorySourceCache.remove(buildCacheKey(item, quality))
        } else {
            RawSourceQuality.entries.forEach { q ->
                memorySourceCache.remove(buildCacheKey(item, q))
            }
        }
    }

    suspend fun resolve(
        context: Context,
        item: RawSourceMediaItem,
        requestedQuality: RawSourceQuality,
        skipKuwoCar: Boolean = false,
    ): RawResolvedAudioSource {
        val startedAt = SystemClock.elapsedRealtime()
        val cacheKey = buildCacheKey(item, requestedQuality)
        val now = System.currentTimeMillis()
        if (!skipKuwoCar) {
            val cached = memorySourceCache.get(cacheKey)
            if (cached != null && cached.expireAtMs > now) {
                AppLogger.i(
                    TAG,
                    "${OnlinePlaybackDiagnostics.PREFIX} RESOLVE_HIT_MEMORY cacheKey=$cacheKey " +
                        "quality=${cached.source.quality} url=${OnlinePlaybackDiagnostics.safeUrl(cached.source.url)}"
                )
                return cached.source
            }
            // 同步探测在线广场的共享 URL 缓存，一次解析成功两边 0ms 复用
            val sharedCached = onlineFallbackResolver?.peekCachedSource(item, requestedQuality)
            if (sharedCached != null && sharedCached.url.isNotBlank()) {
                memorySourceCache.put(cacheKey, CachedResolvedSource(sharedCached, now + 15 * 60 * 1000L))
                AppLogger.i(
                    TAG,
                    "${OnlinePlaybackDiagnostics.PREFIX} RESOLVE_HIT_SHARED_MEMORY cacheKey=$cacheKey " +
                        "quality=${sharedCached.quality} url=${OnlinePlaybackDiagnostics.safeUrl(sharedCached.url)}"
                )
                return sharedCached
            }
        }

        val isKuwoOrigin = item.sourceId.equals("kuwo", ignoreCase = true) ||
            item.sourceId.equals("kw", ignoreCase = true)
        val artistText = item.artists.joinToString("/")
        val explicitSongBinding = SourcePlatformBindingStore.findSongBinding(
            title = item.title,
            artist = artistText,
        )
        val boundPlatformId = SourcePlatformBindingStore.resolveBoundPlatformId(
            title = item.title,
            artist = artistText,
        )
        // 通过酷我车载搜索添加到歌单的歌曲，默认直接走酷我车载匹配（除非用户对该单曲显式绑定了其他平台）；
        // 其他来源歌曲若绑定了非酷我平台，则跳过默认酷我车载抢跑。
        val effectiveSkipKuwoCar = if (isKuwoOrigin) {
            skipKuwoCar || (explicitSongBinding != null && explicitSongBinding.platformId != "kw")
        } else {
            skipKuwoCar || (boundPlatformId != null && boundPlatformId != "kw")
        }
        if (boundPlatformId != null) {
            AppLogger.i(
                TAG,
                "${OnlinePlaybackDiagnostics.PREFIX} RESOLVE_BOUND_MATCH title=${item.title} " +
                    "artist=$artistText bound=$boundPlatformId skipKuwoCar=$effectiveSkipKuwoCar"
            )
        }

        // 1. 优先尝试酷我车载非加密直链引擎（音质统一由 Configure Sources 页面偏好控制）；未命中或明确跳过时沿用原平台/多源寻源规则
        if (!effectiveSkipKuwoCar && item.mediaType == com.rawsmusic.core.common.source.RawSourceMediaType.Music) {
            val configuredQuality = KuwoCarAudioEngine.qualityFromSourcePreference()
            resolveViaKuwoCarEngine(item, configuredQuality)?.let { kwResolved ->
                memorySourceCache.put(cacheKey, CachedResolvedSource(kwResolved, now + 15 * 60 * 1000L))
                onlineFallbackResolver?.onResolvedSource(item, requestedQuality, kwResolved)
                AppLogger.i(
                    TAG,
                    "${OnlinePlaybackDiagnostics.PREFIX} RESOLVE_OK primary=kuwo_car sourceId=${item.sourceId} " +
                        "configured=$configuredQuality quality=${kwResolved.quality} url=${OnlinePlaybackDiagnostics.safeUrl(kwResolved.url)} " +
                        "elapsedMs=${SystemClock.elapsedRealtime() - startedAt}"
                )
                return kwResolved
            }
        }

        val musicFreeSource = MusicSourcePluginStore.sources.value.firstOrNull {
            it.id == item.sourceId && it.enabled
        }
        val lxSource = LxSourcePluginStore.sources.value.firstOrNull {
            it.id == item.sourceId && it.enabled
        }
        val backend = when {
            musicFreeSource != null -> "musicfree"
            lxSource != null -> "lx"
            else -> "missing"
        }
        AppLogger.i(
            TAG,
            "${OnlinePlaybackDiagnostics.PREFIX} RESOLVE_START sourceId=${item.sourceId} " +
                "remoteId=${item.remoteId.take(160)} backend=$backend requested=$requestedQuality " +
                "available=${item.availableQualities.joinToString()}"
        )
        if (musicFreeSource == null && lxSource == null) {
            val fallback = onlineFallbackResolver
            if (fallback != null) {
                try {
                    val resolved = fallback.resolveOnline(context, item, requestedQuality)
                    if (resolved != null) {
                        memorySourceCache.put(cacheKey, CachedResolvedSource(resolved, now + 15 * 60 * 1000L))
                        AppLogger.i(
                            TAG,
                            "${OnlinePlaybackDiagnostics.PREFIX} RESOLVE_OK fallback=online sourceId=${item.sourceId} " +
                                "quality=${resolved.quality} url=${OnlinePlaybackDiagnostics.safeUrl(resolved.url)} " +
                                "elapsedMs=${SystemClock.elapsedRealtime() - startedAt}"
                        )
                        return resolved
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (e: Throwable) {
                    AppLogger.w(TAG, "onlineFallbackResolver failed for ${item.title}: ${e.message}")
                }
            }
            AppLogger.e(
                TAG,
                "${OnlinePlaybackDiagnostics.PREFIX} RESOLVE_FAIL stage=source_lookup " +
                    "sourceId=${item.sourceId} elapsedMs=${SystemClock.elapsedRealtime() - startedAt}"
            )
            throw IllegalStateException("对应音源不存在或已停用")
        }

        return try {
            val resolved = when {
                musicFreeSource != null -> resolveMusicFree(context, musicFreeSource.id, item, requestedQuality)
                lxSource != null -> resolveLx(context, lxSource.id, item, requestedQuality)
                else -> error("对应音源不存在或已停用")
            }
            musicFreeSource?.let { MusicSourcePluginStore.setLastError(it.id, "") }
            lxSource?.let { LxSourcePluginStore.setLastError(it.id, "") }
            memorySourceCache.put(cacheKey, CachedResolvedSource(resolved, now + 15 * 60 * 1000L))
            AppLogger.i(
                TAG,
                "${OnlinePlaybackDiagnostics.PREFIX} RESOLVE_OK sourceId=${item.sourceId} " +
                    "quality=${resolved.quality} headers=${OnlinePlaybackDiagnostics.headerNames(resolved.headers)} " +
                    "ua=${!resolved.userAgent.isNullOrBlank()} url=${OnlinePlaybackDiagnostics.safeUrl(resolved.url)} " +
                    "elapsedMs=${SystemClock.elapsedRealtime() - startedAt}"
            )
            resolved
        } catch (cancelled: CancellationException) {
            AppLogger.w(
                TAG,
                "${OnlinePlaybackDiagnostics.PREFIX} RESOLVE_CANCEL sourceId=${item.sourceId} " +
                    "elapsedMs=${SystemClock.elapsedRealtime() - startedAt}"
            )
            throw cancelled
        } catch (error: Throwable) {
            // 当插件解析失败或因返回试听短音频被拦截时，唤起全网多源并发搜救兜底
            val fallback = onlineFallbackResolver
            if (fallback != null) {
                try {
                    val resolvedFallback = fallback.resolveOnline(context, item, requestedQuality)
                    if (resolvedFallback != null) {
                        memorySourceCache.put(cacheKey, CachedResolvedSource(resolvedFallback, now + 15 * 60 * 1000L))
                        AppLogger.i(
                            TAG,
                            "${OnlinePlaybackDiagnostics.PREFIX} RESOLVE_OK fallback=online after plugin failure sourceId=${item.sourceId} " +
                                "quality=${resolvedFallback.quality} url=${OnlinePlaybackDiagnostics.safeUrl(resolvedFallback.url)} " +
                                "elapsedMs=${SystemClock.elapsedRealtime() - startedAt}"
                        )
                        return resolvedFallback
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (e: Throwable) {
                    AppLogger.w(TAG, "onlineFallbackResolver failed after plugin failure for ${item.title}: ${e.message}")
                }
            }

            val message = error.message.orEmpty().ifBlank { "音频地址解析失败" }.take(1_024)
            musicFreeSource?.let { MusicSourcePluginStore.setLastError(it.id, message) }
            lxSource?.let { LxSourcePluginStore.setLastError(it.id, message) }
            AppLogger.e(
                TAG,
                "${OnlinePlaybackDiagnostics.PREFIX} RESOLVE_FAIL sourceId=${item.sourceId} " +
                    "backend=$backend error=${OnlinePlaybackDiagnostics.errorSummary(error)} " +
                    "elapsedMs=${SystemClock.elapsedRealtime() - startedAt}",
                error,
            )
            throw error
        }
    }

    /**
     * 酷我车载非加密直链兜底（2000k/4000k FLAC 或 320k/128k MP3/OGG），可直接交由播放器流式秒开。
     */
    private suspend fun resolveViaKuwoCarEngine(
        item: RawSourceMediaItem,
        requestedQuality: RawSourceQuality,
    ): RawResolvedAudioSource? {
        if (item.title.isBlank()) return null
        return runCatching {
            val isKuwoOrigin = item.sourceId.equals("kuwo", ignoreCase = true) ||
                item.sourceId.equals("kw", ignoreCase = true)
            val artist = if (isKuwoOrigin) {
                item.artists.joinToString("&")
            } else {
                item.artists.joinToString(" & ")
            }
            var verifiedUrl = ""
            val validator: suspend (KuwoCarAudioEngine.KuwoSongMatch, KuwoCarAudioEngine.KuwoDownloadResource) -> Boolean =
                { match, candidate ->
                    val validated = KuwoCarAudioEngine.validateCarStreamUrl(
                        match = match,
                        resource = candidate,
                        expectedDurationMs = item.durationMs,
                    )
                    if (validated != null) {
                        verifiedUrl = validated.first
                        true
                    } else {
                        false
                    }
                }
            val directRid = if (isKuwoOrigin) item.remoteId.substringAfter(':', item.remoteId).trim() else ""
            val pair = (if (directRid.isNotBlank()) {
                KuwoCarAudioEngine.resolveValidatedByRid(
                    rid = directRid,
                    title = item.title,
                    artist = artist,
                    expectedDurationMs = item.durationMs,
                    expectedAlbum = item.album,
                    requestedQuality = requestedQuality,
                    allowEncrypted = false,
                    urlValidator = validator,
                )
            } else {
                null
            }) ?: KuwoCarAudioEngine.resolveValidatedSongResource(
                title = item.title,
                artist = artist,
                expectedDurationMs = item.durationMs,
                expectedAlbum = item.album,
                requestedQuality = requestedQuality,
                allowEncrypted = false,
                maxRidCandidates = 3,
                useRawQuery = isKuwoOrigin,
                urlValidator = validator,
            ) ?: return null
            val resource = pair.second
            val finalUrl = verifiedUrl.ifBlank { resource.downloadUrl }
            val quality = when {
                resource.bitrate >= 4000 -> RawSourceQuality.HiRes
                resource.bitrate >= 1000 -> RawSourceQuality.Lossless
                resource.bitrate >= 300 -> RawSourceQuality.High
                else -> RawSourceQuality.Standard
            }
            RawResolvedAudioSource(
                url = finalUrl,
                quality = quality,
                headers = mapOf("Referer" to "http://www.kuwo.cn/"),
                userAgent = "okhttp/4.10.0",
                platform = "kuwo_car",
                sourceName = "酷我车载",
            )
        }.onFailure { err ->
            if (err is CancellationException) throw err
            AppLogger.w(TAG, "KuwoCarAudioEngine fallback failed for ${item.title}: ${err.message}")
        }.getOrNull()
    }

    private suspend fun resolveMusicFree(
        context: Context,
        sourceId: String,
        item: RawSourceMediaItem,
        requestedQuality: RawSourceQuality,
    ): RawResolvedAudioSource {
        val source = MusicSourcePluginStore.sources.value.firstOrNull { it.id == sourceId }
            ?: throw IllegalStateException("对应音源已被删除")
        var lastError: Throwable? = null
        for (quality in qualityCandidates(item, requestedQuality)) {
            val startedAt = SystemClock.elapsedRealtime()
            AppLogger.i(
                TAG,
                "${OnlinePlaybackDiagnostics.PREFIX} RESOLVE_ATTEMPT backend=musicfree " +
                    "sourceId=$sourceId quality=$quality"
            )
            try {
                val resolved = MusicSourceRuntimeClient.resolveAudio(context, source, item, quality)
                val validator = audioUrlValidator
                if (validator != null && item.durationMs > 0L) {
                    val validatedPair = validator.validate(resolved.url, item.durationMs, sourceId, 0)
                    if (validatedPair == null) {
                        AppLogger.w(
                            TAG,
                            "${OnlinePlaybackDiagnostics.PREFIX} RESOLVE_ATTEMPT_REJECTED backend=musicfree " +
                                "sourceId=$sourceId quality=$quality url=${OnlinePlaybackDiagnostics.safeUrl(resolved.url)} - 疑似试听片段或时长不一致"
                        )
                        throw IllegalStateException("解析的音频流未通过时长或完整性校验（疑似试听片段）")
                    }
                    return resolved.copy(url = validatedPair.first)
                }
                return resolved
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                lastError = error
                AppLogger.w(
                    TAG,
                    "${OnlinePlaybackDiagnostics.PREFIX} RESOLVE_ATTEMPT_FAIL backend=musicfree " +
                        "sourceId=$sourceId quality=$quality error=${OnlinePlaybackDiagnostics.errorSummary(error)} " +
                        "elapsedMs=${SystemClock.elapsedRealtime() - startedAt}",
                    error,
                )
            }
        }
        throw lastError ?: IllegalStateException("音源没有返回可用播放地址")
    }

    private suspend fun resolveLx(
        context: Context,
        sourceId: String,
        item: RawSourceMediaItem,
        requestedQuality: RawSourceQuality,
    ): RawResolvedAudioSource {
        val source = LxSourcePluginStore.sources.value.firstOrNull { it.id == sourceId }
            ?: throw IllegalStateException("对应 LX 解析源已被删除")
        var lastError: Throwable? = null
        for (quality in qualityCandidates(item, requestedQuality)) {
            val startedAt = SystemClock.elapsedRealtime()
            AppLogger.i(
                TAG,
                "${OnlinePlaybackDiagnostics.PREFIX} RESOLVE_ATTEMPT backend=lx " +
                    "sourceId=$sourceId quality=$quality"
            )
            try {
                val qjsResolver = quickJsLxAudioResolver
                val resolved = qjsResolver?.resolveQuickJs(context, source, item, quality)
                    ?: MusicSourceRuntimeClient.resolveLxAudio(context, source, item, quality)
                val validator = audioUrlValidator
                if (validator != null && item.durationMs > 0L) {
                    val validatedPair = validator.validate(resolved.url, item.durationMs, sourceId, 0)
                    if (validatedPair == null) {
                        AppLogger.w(
                            TAG,
                            "${OnlinePlaybackDiagnostics.PREFIX} RESOLVE_ATTEMPT_REJECTED backend=lx " +
                                "sourceId=$sourceId quality=$quality url=${OnlinePlaybackDiagnostics.safeUrl(resolved.url)} - 疑似试听片段或时长不一致"
                        )
                        throw IllegalStateException("解析的音频流未通过时长或完整性校验（疑似试听片段）")
                    }
                    return resolved.copy(url = validatedPair.first)
                }
                return resolved
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                lastError = error
                AppLogger.w(
                    TAG,
                    "${OnlinePlaybackDiagnostics.PREFIX} RESOLVE_ATTEMPT_FAIL backend=lx " +
                        "sourceId=$sourceId quality=$quality error=${OnlinePlaybackDiagnostics.errorSummary(error)} " +
                        "elapsedMs=${SystemClock.elapsedRealtime() - startedAt}",
                    error,
                )
            }
        }
        try {
            return LxCatalogSearchService.resolveFallback(item, requestedQuality)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (fallbackError: Throwable) {
            val resolverMessage = lastError?.message.orEmpty()
            val fallbackMessage = fallbackError.message.orEmpty()
            throw IllegalStateException(
                listOf(resolverMessage, fallbackMessage)
                    .filter(String::isNotBlank)
                    .joinToString("；")
                    .ifBlank { "LX 解析源没有返回可用播放地址" },
                fallbackError,
            )
        }
    }
    private const val TAG = "MusicSourceResolver"
}
