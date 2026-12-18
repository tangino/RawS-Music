package com.rawsmusic.poweramp

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.rawsmusic.core.common.utils.AppLogger
import com.rawsmusic.module.data.prefs.AppPreferences
import com.rawsmusic.module.data.prefs.PlaylistStore
import com.rawsmusic.module.online.model.OnlinePlatform
import com.rawsmusic.module.online.model.OnlineSongItem
import com.rawsmusic.module.online.repository.OnlineMusicRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Poweramp「猜你喜欢」虚拟歌单持久化与自动同步刷新管理器。
 *
 * 三大自动刷新联动：
 * 1. RawS-Music 内部刷新「猜你喜欢」时，自动同步写入本地快照并通知 Poweramp 快速增量重扫；
 * 2. 监听 Poweramp `TRACK_CHANGED` 广播，当用户在 Poweramp 播放「猜你喜欢」到最后 2 首时，
 *    自动拉取下一批不重复推荐并触发 Poweramp 快速重扫续批；
 * 3. 当用户在 Poweramp 主动点击「重新扫描」（`CALL_RESCAN`）且距上次拉取超过冷却期时，
 *    自动换一批最新推荐交付给 Poweramp。
 */
internal object PowerampGuessLikeSyncManager {

    private const val TAG = "PowerampGuessLike"
    private const val BATCH_SIZE = 30
    private const val INITIAL_FETCH_TIMEOUT_MS = 10_000L
    private const val RESCAN_REFRESH_TIMEOUT_MS = 8_000L
    /** 播放末尾自动续批冷却时间（3 分钟），避免切歌抖动反复拉取。 */
    private const val AUTO_REFRESH_COOLDOWN_MS = 3 * 60 * 1000L
    /** Poweramp 主动触发 CALL_RESCAN 时自动换批的冷却时间（5 分钟）。 */
    private const val RESCAN_REFRESH_COOLDOWN_MS = 5 * 60 * 1000L
    /** 正在播放曲目保护窗口（8 分钟）：窗口内刷新猜你喜欢时保留当前正在播放的曲目，防止 Poweramp 重扫中断播放。 */
    private const val ACTIVE_PLAYBACK_PROTECT_MS = 8 * 60 * 1000L

    data class GuessLikeBatch(
        val batchVersion: Long,
        val updatedAtMs: Long,
        val songs: List<OnlineSongItem>,
    )

    private val gson = Gson()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()
    private val installed = AtomicBoolean(false)
    private val refreshing = AtomicBoolean(false)

    @Volatile
    private var cachedBatch: GuessLikeBatch? = null

    @Volatile
    private var lastAutoRefreshTriggerAtMs: Long = 0L

    @Volatile
    private var activePlaybackAnchorSong: OnlineSongItem? = null

    @Volatile
    private var activePlaybackAnchorAtMs: Long = 0L

    @Volatile
    private var playlistSyncDebounceJob: Job? = null

    /**
     * 在 Application 启动时安装：
     * - 订阅 RawS-Music「猜你喜欢」更新回调；
     * - 订阅 RawS-Music 用户歌单变更，加歌/删歌后自动失效 Provider 缓存并通知 Poweramp 快速重扫；
     * - 动态注册 Poweramp `TRACK_CHANGED` / `TRACK_CHANGED_EXPLICIT` 广播接收器，与 `openDocument` 钩子双保险触发续批。
     */
    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    fun install(context: Context) {
        if (!installed.compareAndSet(false, true)) return
        val appContext = context.applicationContext

        OnlineMusicRepository.onGuessLikeBatchLoaded = { songs ->
            if (songs.isNotEmpty()) {
                updateBatch(
                    context = appContext,
                    songs = songs,
                    triggerPowerampRescan = true,
                    reason = "app_guess_like_refreshed",
                )
            }
        }

        // 监听 RawS-Music 本地/云同步歌单变更：仅当 Poweramp 已勾选的具体歌单发生变更时才触发增量重扫，
        // 若 Poweramp 中未勾选该具体歌单，只刷新本地缓存，绝不主动推送或自动添加到 Poweramp。
        scope.launch {
            var lastFingerprints: Map<String, String>? = null
            runCatching {
                PlaylistStore.getInstance(appContext).playlists.collect { list ->
                    val currentFingerprints = list.associate { pl ->
                        val songsHash = pl.songs.fold(1) { acc, s -> 31 * acc + s.hashCode() }
                        pl.id to "${pl.updatedAt}:${pl.songs.size}:$songsHash:${pl.name}"
                    }
                    val prev = lastFingerprints
                    if (prev == null) {
                        lastFingerprints = currentFingerprints
                        return@collect
                    }
                    if (currentFingerprints == prev) return@collect
                    val changedPlaylistIds = (currentFingerprints.keys + prev.keys).filter { id ->
                        currentFingerprints[id] != prev[id]
                    }
                    lastFingerprints = currentFingerprints
                    PowerampLibraryCatalog.invalidateCache()

                    val powerampInstalled = runCatching {
                        appContext.packageManager.getPackageInfo(
                            PowerampTrackProviderConsts.POWERAMP_PACKAGE,
                            0,
                        )
                        true
                    }.getOrDefault(false)
                    if (!powerampInstalled) {
                        return@collect
                    }

                    val changedDocIds = changedPlaylistIds.flatMap { pid ->
                        listOf(
                            "${PowerampLibraryCatalog.PREFIX_USER_PLAYLIST}$pid",
                            "${PowerampLibraryCatalog.PREFIX_USER_M3U}$pid",
                        )
                    } + listOf(
                        PowerampLibraryCatalog.DOC_DIR_USER_PLAYLISTS,
                        PowerampLibraryCatalog.DOC_DIR_PLAYLISTS,
                        PowerampLibraryCatalog.DOC_ROOT,
                    )

                    playlistSyncDebounceJob?.cancel()
                    playlistSyncDebounceJob = scope.launch {
                        delay(800L)
                        PowerampTrackProviderConsts.notifyProviderDocumentsChanged(
                            context = appContext,
                            documentIds = changedDocIds,
                        )
                        // 限定只扫描本应用 Provider（scanProviders=true + provider=authority），
                        // fastScan=false 确保新加/删除歌曲 100% 同步到 Poweramp，且不触发全机媒体库扫描。
                        PowerampTrackProviderConsts.requestPowerampRescan(
                            context = appContext,
                            fastScan = false,
                        )
                    }
                }
            }.onFailure { err ->
                AppLogger.w(TAG, "订阅歌单变更同步 Poweramp 失败: ${err.message}")
            }
        }

        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                val action = intent?.action ?: return
                if (action != PowerampTrackProviderConsts.ACTION_TRACK_CHANGED &&
                    action != PowerampTrackProviderConsts.ACTION_TRACK_CHANGED_EXPLICIT
                ) {
                    return
                }
                handlePowerampTrackChanged(appContext, intent)
            }
        }
        val filter = IntentFilter().apply {
            addAction(PowerampTrackProviderConsts.ACTION_TRACK_CHANGED)
            addAction(PowerampTrackProviderConsts.ACTION_TRACK_CHANGED_EXPLICIT)
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                appContext.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
            } else {
                appContext.registerReceiver(receiver, filter)
            }
            AppLogger.i(TAG, "已注册 Poweramp 猜你喜欢与歌单自动同步监听")
        }.onFailure { err ->
            AppLogger.w(TAG, "注册 Poweramp TRACK_CHANGED 监听失败: ${err.message}")
        }
    }

    /** 读取当前缓存的「猜你喜欢」批次；若从未加载过则尝试同步拉取一批确保首次扫描非空。 */
    fun getOrLoadBatch(context: Context, allowNetworkIfEmpty: Boolean = true): GuessLikeBatch {
        val existing = loadCachedBatch()
        if (existing.songs.isNotEmpty() || !allowNetworkIfEmpty) {
            return existing
        }
        val fetched = runBlocking(Dispatchers.IO) {
            withTimeoutOrNull(INITIAL_FETCH_TIMEOUT_MS) {
                fetchRemoteGuessLikeSongs()
            }
        }.orEmpty()
        if (fetched.isNotEmpty()) {
            return updateBatch(
                context = context,
                songs = fetched,
                triggerPowerampRescan = false,
                reason = "initial_provider_scan",
            )
        }
        return existing
    }

    /** 仅读取当前内存/MMKV 快照，不发起网络请求（用于目录时间戳与快速元数据查询）。 */
    fun loadCachedBatch(): GuessLikeBatch {
        cachedBatch?.let { return it }
        synchronized(lock) {
            cachedBatch?.let { return it }
            val loaded = readFromMmkv()
            cachedBatch = loaded
            return loaded
        }
    }

    /** 当 Poweramp 主动发起 CALL_RESCAN 时，若距上次更新超过冷却期则自动拉取新一批推荐。 */
    fun maybeRefreshOnPowerampRescan(context: Context) {
        val current = loadCachedBatch()
        val now = System.currentTimeMillis()
        if (current.songs.isNotEmpty() && now - current.updatedAtMs < RESCAN_REFRESH_COOLDOWN_MS) {
            return
        }
        if (!refreshing.compareAndSet(false, true)) return
        try {
            val fetched = runBlocking(Dispatchers.IO) {
                withTimeoutOrNull(RESCAN_REFRESH_TIMEOUT_MS) {
                    fetchRemoteGuessLikeSongs()
                }
            }.orEmpty()
            if (fetched.isNotEmpty()) {
                updateBatch(
                    context = context,
                    songs = fetched,
                    triggerPowerampRescan = false,
                    reason = "poweramp_call_rescan",
                )
            }
        } catch (t: Throwable) {
            AppLogger.w(TAG, "CALL_RESCAN 自动刷新猜你喜欢失败: ${t.message}")
        } finally {
            refreshing.set(false)
        }
    }

    /** 异步拉取下一批「猜你喜欢」并自动触发 Poweramp 快速增量重扫。 */
    fun refreshAsync(
        context: Context,
        reason: String,
        force: Boolean = false,
    ) {
        val appContext = context.applicationContext
        val now = System.currentTimeMillis()
        if (!force && now - lastAutoRefreshTriggerAtMs < AUTO_REFRESH_COOLDOWN_MS) {
            return
        }
        if (!refreshing.compareAndSet(false, true)) return
        lastAutoRefreshTriggerAtMs = now
        scope.launch {
            try {
                val fetched = withTimeoutOrNull(INITIAL_FETCH_TIMEOUT_MS) {
                    fetchRemoteGuessLikeSongs()
                }.orEmpty()
                if (fetched.isNotEmpty()) {
                    updateBatch(
                        context = appContext,
                        songs = fetched,
                        triggerPowerampRescan = true,
                        reason = reason,
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (t: Throwable) {
                AppLogger.w(TAG, "异步刷新猜你喜欢失败 reason=$reason: ${t.message}")
            } finally {
                refreshing.set(false)
            }
        }
    }

    /** 更新本地「猜你喜欢」批次快照，并按需触发 Poweramp 快速增量扫描。 */
    internal fun updateBatch(
        context: Context,
        songs: List<OnlineSongItem>,
        triggerPowerampRescan: Boolean,
        reason: String,
    ): GuessLikeBatch {
        val prev = loadCachedBatch()
        val now = System.currentTimeMillis()
        val preservedTail = resolveActivePreservedSongs(prev.songs, now)
        val mergedSongs = mergePreservingActiveSongs(
            incomingSongs = songs,
            preservedSongs = preservedTail,
            maxSize = BATCH_SIZE,
        )
        if (mergedSongs.isEmpty()) return prev
        val nextBatch = synchronized(lock) {
            val latestPrev = cachedBatch ?: readFromMmkv()
            // 保证时间戳严格递增，确保 Poweramp fastScan 识别目录变更
            val nextUpdatedAt = maxOf(now, latestPrev.updatedAtMs + 1_000L)
            val nextVersion = latestPrev.batchVersion + 1L
            val batch = GuessLikeBatch(
                batchVersion = nextVersion,
                updatedAtMs = nextUpdatedAt,
                songs = mergedSongs,
            )
            cachedBatch = batch
            writeToMmkv(batch)
            batch
        }
        PowerampLibraryCatalog.invalidateCache()
        AppLogger.i(
            TAG,
            "更新 Poweramp 猜你喜欢快照: version=${nextBatch.batchVersion}, count=${nextBatch.songs.size}, " +
                "preserved=${preservedTail.size}, reason=$reason"
        )
        if (triggerPowerampRescan &&
            PowerampLibraryCatalog.isPlaylistScannedByPoweramp(PowerampLibraryCatalog.DOC_DIR_GUESS_LIKE)
        ) {
            PowerampTrackProviderConsts.notifyProviderDocumentsChanged(
                context = context,
                documentIds = listOf(
                    PowerampLibraryCatalog.DOC_DIR_GUESS_LIKE,
                    PowerampLibraryCatalog.DOC_M3U_GUESS_LIKE,
                ),
            )
            PowerampTrackProviderConsts.requestPowerampRescan(
                context = context,
                fastScan = true,
            )
        }
        return nextBatch
    }

    /**
     * 若 Poweramp 近期（8 分钟内）正在播放猜你喜欢中的某首歌，保留该曲目及其后续最多 1 首未播曲目在队首，
     * 防止 Poweramp 重扫时因当前播放文件从目录中消失而强制中断播放。
     */
    private fun resolveActivePreservedSongs(
        previousSongs: List<OnlineSongItem>,
        nowMs: Long,
    ): List<OnlineSongItem> {
        val anchor = activePlaybackAnchorSong ?: return emptyList()
        if (nowMs - activePlaybackAnchorAtMs > ACTIVE_PLAYBACK_PROTECT_MS) return emptyList()
        val anchorIdx = previousSongs.indexOfFirst {
            it.platform == anchor.platform && it.id == anchor.id
        }
        return if (anchorIdx >= 0) {
            previousSongs.subList(anchorIdx, minOf(anchorIdx + 2, previousSongs.size))
        } else {
            listOf(anchor)
        }
    }

    internal fun mergePreservingActiveSongs(
        incomingSongs: List<OnlineSongItem>,
        preservedSongs: List<OnlineSongItem>,
        maxSize: Int = BATCH_SIZE,
    ): List<OnlineSongItem> {
        val seen = LinkedHashSet<String>()
        val result = ArrayList<OnlineSongItem>(maxSize)
        for (song in preservedSongs) {
            if (seen.add("${song.platform.id}:${song.id}")) {
                result.add(song)
                if (result.size >= maxSize) return result
            }
        }
        for (song in incomingSongs) {
            if (seen.add("${song.platform.id}:${song.id}")) {
                result.add(song)
                if (result.size >= maxSize) return result
            }
        }
        return result
    }

    /**
     * 当 Poweramp 通过 `openDocument` / `CALL_GET_URL` 打开猜你喜欢中的曲目时直接判定：
     * 1. 记录当前正在播放的锚点曲目，确保刷新时保留它不断流；
     * 2. 若播放的是当前批次的最后 2 首（1-based `trackOrder >= totalCount - 1`），立即后台拉取下一批并通知 Poweramp 重扫。
     */
    fun onGuessLikeTrackOpened(
        context: Context,
        trackDocumentId: String,
        trackOrder: Int,
        title: String,
    ) {
        val batch = loadCachedBatch()
        val openedSong = batch.songs.getOrNull(trackOrder - 1)
            ?: batch.songs.firstOrNull { it.title.equals(title, ignoreCase = true) }
        if (openedSong != null) {
            activePlaybackAnchorSong = openedSong
            activePlaybackAnchorAtMs = System.currentTimeMillis()
        }
        if (shouldTriggerAutoRefreshOnOpen(batch, trackOrder)) {
            AppLogger.i(
                TAG,
                "Poweramp 打开猜你喜欢末尾曲目 (order=$trackOrder/${batch.songs.size}, doc=$trackDocumentId, title=$title)，自动拉取下一批"
            )
            refreshAsync(
                context = context,
                reason = "poweramp_open_tail_track",
                force = false,
            )
        }
    }

    internal fun shouldTriggerAutoRefreshOnOpen(
        batch: GuessLikeBatch,
        trackOrder: Int,
    ): Boolean {
        val total = batch.songs.size
        if (total < 2 || trackOrder <= 0) return false
        return trackOrder >= total - 1
    }

    /** 解析 Poweramp 广播的曲目状态：若正在播放「猜你喜欢」且到达最后 2 首，自动拉取下一批并重扫。 */
    internal fun shouldTriggerAutoRefreshForTrack(
        batch: GuessLikeBatch,
        path: String,
        title: String,
        posInList: Int,
        listSize: Int,
    ): Boolean {
        if (batch.songs.isEmpty()) return false
        val isGuessLikePath = path.contains(PowerampLibraryCatalog.DISPLAY_DIR_GUESS_LIKE) ||
            path.contains(PowerampLibraryCatalog.PREFIX_GUESS_LIKE_TRACK) ||
            path.contains(PowerampLibraryCatalog.DOC_DIR_GUESS_LIKE)
        if (!isGuessLikePath) return false

        // 优先使用 Poweramp 广播里的精确队列位置判断（播到倒数第 2 首或最后 1 首）
        if (listSize >= 3 && posInList >= listSize - 2) {
            return true
        }
        // 兜底：若广播未带有效 listSize，则比对当前曲名是否命中当前批次末尾 2 首
        if (title.isNotBlank()) {
            val tailSongs = batch.songs.takeLast(2)
            if (tailSongs.any { it.title.equals(title.trim(), ignoreCase = true) }) {
                return true
            }
        }
        return false
    }

    private fun handlePowerampTrackChanged(context: Context, intent: Intent) {
        val trackBundle: Bundle = intent.getBundleExtra(PowerampTrackProviderConsts.EXTRA_TRACK) ?: return
        val path = trackBundle.getString("path").orEmpty()
        val title = trackBundle.getString("title").orEmpty()
        val posInList = trackBundle.getInt("posInList", -1)
        val listSize = trackBundle.getInt("listSize", 0)
        val batch = loadCachedBatch()
        if (shouldTriggerAutoRefreshForTrack(batch, path, title, posInList, listSize)) {
            AppLogger.i(
                TAG,
                "检测到 Poweramp 猜你喜欢临近末尾 (pos=$posInList/$listSize, title=$title)，自动拉取下一批"
            )
            refreshAsync(
                context = context,
                reason = "poweramp_near_end",
                force = false,
            )
        }
    }

    private suspend fun fetchRemoteGuessLikeSongs(): List<OnlineSongItem> {
        return OnlineMusicRepository.getInstance()
            .getRecommendSongs(
                platform = OnlinePlatform.QQ,
                page = 1,
                pageSize = BATCH_SIZE,
            )
            .getOrNull()
            .orEmpty()
    }

    private fun readFromMmkv(): GuessLikeBatch {
        return runCatching {
            val version = AppPreferences.Source.powerampGuessLikeBatchVersion
            val updatedAt = AppPreferences.Source.powerampGuessLikeUpdatedAtMs.coerceAtLeast(1L)
            val json = AppPreferences.Source.powerampGuessLikeSongsJson
            if (json.isBlank()) {
                GuessLikeBatch(version, updatedAt, emptyList())
            } else {
                val type = object : TypeToken<List<OnlineSongItem>>() {}.type
                val list = gson.fromJson<List<OnlineSongItem>>(json, type).orEmpty()
                GuessLikeBatch(version, updatedAt, list)
            }
        }.getOrDefault(GuessLikeBatch(0L, 1L, emptyList()))
    }

    private fun writeToMmkv(batch: GuessLikeBatch) {
        runCatching {
            AppPreferences.Source.powerampGuessLikeBatchVersion = batch.batchVersion
            AppPreferences.Source.powerampGuessLikeUpdatedAtMs = batch.updatedAtMs
            AppPreferences.Source.powerampGuessLikeSongsJson = gson.toJson(batch.songs)
        }.onFailure { err ->
            AppLogger.w(TAG, "持久化猜你喜欢快照失败: ${err.message}")
        }
    }
}
