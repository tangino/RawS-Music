package com.rawsmusic.module.online.repository

import android.util.LruCache
import com.rawsmusic.core.common.utils.AppLogger
import com.rawsmusic.module.online.model.OnlineLeaderboard
import com.rawsmusic.module.online.model.OnlinePlatform
import com.rawsmusic.module.online.model.OnlinePlaylist
import com.rawsmusic.module.online.model.OnlinePlaylistTag
import com.rawsmusic.module.online.model.OnlineSongItem
import com.rawsmusic.module.online.recommend.GuessLikeOptimizer
import com.rawsmusic.module.online.source.OnlinePlatformSource
import com.rawsmusic.module.online.source.netease.NeteaseMusicSource
import com.rawsmusic.module.online.source.qq.QQMusicSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.CancellationException

/**
 * 在线公共歌单数据仓库（单例）
 * 负责音源管理、多平台路由分发、内存 LRU 缓存与防抖
 */
class OnlineMusicRepository private constructor() {

    companion object {
        private const val TAG = "OnlineMusicRepository"

        @Volatile
        private var instance: OnlineMusicRepository? = null

        /** 当「猜你喜欢」成功拉取到新一批推荐歌曲时回调（供 Poweramp Track Provider 同步刷新）。 */
        @Volatile
        var onGuessLikeBatchLoaded: ((List<OnlineSongItem>) -> Unit)? = null

        fun getInstance(): OnlineMusicRepository {
            return instance ?: synchronized(this) {
                instance ?: OnlineMusicRepository().also { instance = it }
            }
        }
    }

    private val neteaseSource = NeteaseMusicSource()
    private val qqSource = QQMusicSource()
    private val kugouSource = com.rawsmusic.module.online.source.kugou.KugouMusicSource()
    private val kuwoSource = com.rawsmusic.module.online.source.kuwo.KuwoMusicSource()
    private val miguSource = com.rawsmusic.module.online.source.migu.MiguMusicSource()

    // 平台实例映射表
    private val sources = mapOf<OnlinePlatform, OnlinePlatformSource>(
        OnlinePlatform.NETEASE to neteaseSource,
        OnlinePlatform.QQ to qqSource,
        OnlinePlatform.KUGOU to kugouSource,
        OnlinePlatform.KUWO to kuwoSource,
        OnlinePlatform.MIGU to miguSource
    )

    init {
        // 注册惰性凭据提供者：lambda 仅在发起网络请求时执行，避免单例构造期产生循环依赖
        qqSource.setCookieProvider {
            com.rawsmusic.module.online.auth.PlatformAccountManager.getCookieHeader(OnlinePlatform.QQ)
        }
        kugouSource.setCookieProvider {
            com.rawsmusic.module.online.auth.PlatformAccountManager.getCookieHeader(OnlinePlatform.KUGOU)
        }
        kugouSource.setAccountProvider {
            com.rawsmusic.module.online.auth.PlatformAccountManager.getAccount(OnlinePlatform.KUGOU)
        }
    }

    fun getQQMusicSource(): QQMusicSource = qqSource

    /**
     * 绑定平台账号提供者，使音源网络请求自动携带登录 Cookie。
     *
     * 这里刻意不直接依赖 PlatformAccountManager：它的凭据存储要按决策 D7 改成 MMKV + Keystore
     * 加密（见 P2-08），尚未移植。改用函数注入让仓库层与账号存储层解耦，P2-08 完成后直接接上即可。
     */
    fun bindAuthProviders(
        cookieProvider: (OnlinePlatform) -> String,
        accountProvider: (OnlinePlatform) -> com.rawsmusic.module.online.auth.model.PlatformAccount?,
    ) {
        qqSource.setCookieProvider { cookieProvider(OnlinePlatform.QQ) }
        kugouSource.setAccountProvider { accountProvider(OnlinePlatform.KUGOU) }
        kugouSource.setCookieProvider { cookieProvider(OnlinePlatform.KUGOU) }
    }

    // 当前选中的平台
    private val _currentPlatform = MutableStateFlow(OnlinePlatform.NETEASE)
    val currentPlatform: StateFlow<OnlinePlatform> = _currentPlatform.asStateFlow()

    // 内存 LRU 缓存：歌单详情 (key: "platform_playlistId")
    private val detailCache = LruCache<String, Pair<OnlinePlaylist, List<OnlineSongItem>>>(50)
    // 内存缓存：分类标签 (key: platform)
    private val tagsCache = mutableMapOf<OnlinePlatform, List<OnlinePlaylistTag>>()
    // 内存缓存：排行榜 (key: platform)
    private val leaderboardCache = mutableMapOf<OnlinePlatform, List<OnlineLeaderboard>>()

    fun switchPlatform(platform: OnlinePlatform) {
        _currentPlatform.value = platform
    }

    private fun getSource(platform: OnlinePlatform = _currentPlatform.value): OnlinePlatformSource {
        return sources[platform] ?: neteaseSource
    }

    /**
     * 获取指定平台的分类标签
     */
    suspend fun getTags(platform: OnlinePlatform = _currentPlatform.value): Result<List<OnlinePlaylistTag>> {
        return resultOf {
            tagsCache[platform]?.let { return@resultOf it }
            val tags = getSource(platform).getTags()
            tagsCache[platform] = tags
            tags
        }
    }

    /**
     * 获取指定平台的歌单列表
     */
    suspend fun getPlaylists(
        tagId: String = "全部",
        page: Int = 1,
        pageSize: Int = 30,
        platform: OnlinePlatform = _currentPlatform.value,
        sortId: String = "",
    ): Result<List<OnlinePlaylist>> {
        return resultOf {
            getSource(platform).getPlaylists(tagId, page, pageSize, sortId)
        }
    }

    /**
     * 获取官方排行榜
     */
    suspend fun getLeaderboards(platform: OnlinePlatform = _currentPlatform.value): Result<List<OnlineLeaderboard>> {
        return resultOf {
            leaderboardCache[platform]?.let { return@resultOf it }
            val list = getSource(platform).getLeaderboards()
            leaderboardCache[platform] = list
            list
        }
    }

    /**
     * 获取个性化推荐 / 猜你喜欢歌曲列表（借鉴 QTMusic 多轮召回与动态种子补全机制）。
     * 自动拦截已曝光歌曲，并在单次召回不足时动态轮转种子进行多轮并发补齐，确保 0% 界面重复率。
     */
    suspend fun getRecommendSongs(
        page: Int = 1,
        pageSize: Int = 20,
        platform: OnlinePlatform = _currentPlatform.value,
        seedSongMids: List<String> = emptyList(),
        favSongMids: List<String> = emptyList(),
    ): Result<List<OnlineSongItem>> {
        return resultOf {
            val collected = mutableListOf<OnlineSongItem>()
            val collectedIds = HashSet<String>()
            val source = getSource(platform)
            var currentSeedList = seedSongMids
            val usedSeedMids = HashSet<String>()

            // 最多执行 5 轮动态召回补齐：每轮拿到新曲后立即写入曝光池，使下一轮请求携带最新数字 song_ids 给服务端从源头排重
            var attempt = 0
            while (collected.size < pageSize && attempt < 5) {
                attempt++
                val dynamicFavSeeds = if (favSongMids.isNotEmpty() && attempt == 1) {
                    favSongMids
                } else {
                    GuessLikeOptimizer.getDynamicFavoriteSeeds(count = 10, excludeMids = usedSeedMids)
                }
                usedSeedMids.addAll(dynamicFavSeeds)

                // 仅当调用方显式指定单曲锚点（如“以此歌开启电台”）时才传 EntranceSongs，避免常规猜你喜欢被随机曲目拉偏画像
                val effectiveSeeds = if (attempt == 1) currentSeedList else seedSongMids

                val rawBatch = try {
                    source.getRecommendSongs(
                        page = page + attempt - 1,
                        pageSize = (pageSize - collected.size).coerceIn(10, pageSize),
                        seedSongMids = effectiveSeeds,
                        favSongMids = dynamicFavSeeds,
                    )
                } catch (e: Exception) {
                    AppLogger.w(TAG, "第 $attempt 轮推荐召回异常: ${e.message}")
                    emptyList()
                }

                if (rawBatch.isEmpty() && collected.isNotEmpty()) break

                // 多轮探索期间严格禁止中途放宽曝光去重，确保只收割真正的新歌
                val optimized = GuessLikeOptimizer.optimizeRecommendations(
                    candidates = rawBatch,
                    currentSeedId = effectiveSeeds.firstOrNull(),
                    filterExposed = true,
                    allowRelaxFallback = false,
                )

                val roundAdded = mutableListOf<OnlineSongItem>()
                for (song in optimized) {
                    if (collectedIds.add(song.id)) {
                        collected.add(song)
                        roundAdded.add(song)
                        if (collected.size >= pageSize) break
                    }
                }
                // 关键：立刻将本轮返回的所有候选写入曝光滑窗，下一轮请求 MbTrackRadioSvr 时服务端即可直接通过 song_ids 排重
                if (rawBatch.isNotEmpty()) {
                    GuessLikeOptimizer.recordSongsExposed(rawBatch)
                }
                if (roundAdded.isEmpty() && rawBatch.isNotEmpty() && attempt >= 3) {
                    // 连续多轮无新增时，适度切换收藏种子探索，避免空转
                    currentSeedList = dynamicFavSeeds.take(2)
                }
            }

            // 兜底：若 5 轮召回后仍不足一半，才放宽已曝光限制补齐余量
            if (collected.size < pageSize / 2) {
                val fallbackRaw = source.getRecommendSongs(page + 5, pageSize, emptyList(), GuessLikeOptimizer.getDynamicFavoriteSeeds(10))
                val fallbackOptimized = GuessLikeOptimizer.optimizeRecommendations(
                    candidates = fallbackRaw,
                    currentSeedId = seedSongMids.firstOrNull(),
                    filterExposed = false,
                    allowRelaxFallback = true,
                )
                for (song in fallbackOptimized) {
                    if (collectedIds.add(song.id)) {
                        collected.add(song)
                        if (collected.size >= pageSize) break
                    }
                }
            }

            // 再次确认本批次展示结果均已落盘曝光
            GuessLikeOptimizer.recordSongsExposed(collected)
            if (collected.isNotEmpty()) {
                runCatching { onGuessLikeBatchLoaded?.invoke(collected) }
            }
            collected
        }
    }

    /**
     * 获取歌单详情（优先读缓存）
     */
    suspend fun getPlaylistDetail(
        playlistId: String,
        platform: OnlinePlatform = _currentPlatform.value,
        forceRefresh: Boolean = false
    ): Result<Pair<OnlinePlaylist, List<OnlineSongItem>>> {
        val cacheKey = "${platform.id}_$playlistId"
        if (!forceRefresh) {
            detailCache.get(cacheKey)?.let { cached ->
                if (cached.second.isNotEmpty()) {
                    return Result.success(cached)
                }
            }
        }
        return resultOf {
            val detail = getSource(platform).getPlaylistDetail(playlistId)
            if (detail.second.isNotEmpty()) {
                detailCache.put(cacheKey, detail)
            }
            detail
        }
    }

    /**
     * 搜索歌单
     */
    suspend fun searchPlaylists(
        keyword: String,
        page: Int = 1,
        pageSize: Int = 20,
        platform: OnlinePlatform = _currentPlatform.value
    ): Result<List<OnlinePlaylist>> {
        return resultOf {
            getSource(platform).searchPlaylists(keyword, page, pageSize)
        }
    }

    /**
     * 搜索指定平台的单曲歌曲
     */
    suspend fun searchSongs(
        keyword: String,
        page: Int = 1,
        pageSize: Int = 30,
        platform: OnlinePlatform = _currentPlatform.value
    ): Result<List<OnlineSongItem>> {
        return resultOf {
            getSource(platform).searchSongs(keyword, page, pageSize)
        }
    }

    /**
     * 并发搜索全部网络平台的单曲歌曲（按平台映射返回结果）
     */
    suspend fun searchSongsAllPlatforms(
        keyword: String,
        page: Int = 1,
        pageSize: Int = 20
    ): Map<OnlinePlatform, Result<List<OnlineSongItem>>> = coroutineScope {
        if (keyword.isBlank()) return@coroutineScope emptyMap()
        // 全网搜歌优先展示酷我（已走酷我车载线路），保持其余平台顺延。
        val allPlatforms = listOf(
            OnlinePlatform.KUWO,
            OnlinePlatform.NETEASE,
            OnlinePlatform.QQ,
            OnlinePlatform.KUGOU,
            OnlinePlatform.MIGU,
        )
        val deferredList = allPlatforms.map { plat ->
            plat to async(Dispatchers.IO) {
                resultOf {
                    getSource(plat).searchSongs(keyword, page, pageSize)
                }
            }
        }
        deferredList.associate { pair ->
            pair.first to pair.second.await()
        }
    }

    /**
     * 全网歌曲聚合搜索（支持歌名、歌手/用户名，或两者组合搜索）
     * 自动交叉交织（Round-robin Interleaving）各平台返回的匹配歌曲，使全网多平台歌曲均匀呈现
     */
    suspend fun searchSongsAggregated(
        title: String = "",
        artist: String = "",
        page: Int = 1,
        pageSize: Int = 20
    ): List<OnlineSongItem> = coroutineScope {
        val t = title.trim()
        val a = artist.trim()
        val query = when {
            t.isNotBlank() && a.isNotBlank() -> "$t $a"
            t.isNotBlank() -> t
            a.isNotBlank() -> a
            else -> ""
        }
        if (query.isBlank()) return@coroutineScope emptyList()

        val resultsMap = searchSongsAllPlatforms(query, page, pageSize)
        val platformLists = resultsMap.values.mapNotNull { it.getOrNull()?.filter { s -> s.title.isNotBlank() } }

        val aggregated = mutableListOf<OnlineSongItem>()
        var maxIndex = 0
        for (list in platformLists) {
            if (list.size > maxIndex) maxIndex = list.size
        }

        for (i in 0 until maxIndex) {
            for (list in platformLists) {
                if (i < list.size) {
                    val item = list[i]
                    // 平台内部按 id 去重，避免重复加入
                    if (aggregated.none { it.id == item.id && it.platform == item.platform }) {
                        aggregated.add(item)
                    }
                }
            }
        }

        aggregated
    }

    /**
     * 获取歌手分类标签
     */
    suspend fun getArtistCategories(platform: OnlinePlatform = _currentPlatform.value): Result<List<com.rawsmusic.module.online.model.OnlineArtistCategory>> {
        return resultOf {
            getSource(platform).getArtistCategories()
        }
    }

    /**
     * 分页获取歌手列表
     */
    suspend fun getArtists(
        category: String = "全部",
        page: Int = 1,
        pageSize: Int = 30,
        platform: OnlinePlatform = _currentPlatform.value
    ): Result<List<com.rawsmusic.module.online.model.OnlineArtist>> {
        return resultOf {
            getSource(platform).getArtists(category, page, pageSize)
        }
    }

    /**
     * 搜索歌手
     */
    suspend fun searchArtists(
        keyword: String,
        page: Int = 1,
        pageSize: Int = 20,
        platform: OnlinePlatform = _currentPlatform.value
    ): Result<List<com.rawsmusic.module.online.model.OnlineArtist>> {
        return resultOf {
            getSource(platform).searchArtists(keyword, page, pageSize)
        }
    }

    /**
     * 获取歌手详情（含热门歌曲与专辑概览）
     */
    suspend fun getArtistDetail(
        artistId: String,
        platform: OnlinePlatform = _currentPlatform.value
    ): Result<com.rawsmusic.module.online.model.OnlineArtistDetail> {
        return resultOf {
            getSource(platform).getArtistDetail(artistId)
        }
    }

    /**
     * 分页获取歌手歌曲列表
     */
    suspend fun getArtistSongs(
        artistId: String,
        page: Int = 1,
        pageSize: Int = 50,
        platform: OnlinePlatform = _currentPlatform.value
    ): Result<List<OnlineSongItem>> {
        return resultOf {
            getSource(platform).getArtistSongs(artistId, page, pageSize)
        }
    }

    /**
     * 分页获取歌手专辑列表
     */
    suspend fun getArtistAlbums(
        artistId: String,
        page: Int = 1,
        pageSize: Int = 30,
        platform: OnlinePlatform = _currentPlatform.value
    ): Result<List<com.rawsmusic.module.online.model.OnlineAlbum>> {
        return resultOf {
            getSource(platform).getArtistAlbums(artistId, page, pageSize)
        }
    }

    /**
     * 获取专辑详情及曲目列表
     */
    suspend fun getAlbumDetail(
        albumId: String,
        platform: OnlinePlatform = _currentPlatform.value
    ): Result<Pair<com.rawsmusic.module.online.model.OnlineAlbum, List<OnlineSongItem>>> {
        return resultOf {
            getSource(platform).getAlbumDetail(albumId)
        }
    }

    /**
     * 智能解析并获取专辑详情（支持通过 albumId 直连或按专辑名+歌手名自动回退检索）
     */
    suspend fun resolveAlbumDetail(
        platform: OnlinePlatform,
        albumId: String?,
        albumTitle: String,
        artist: String,
        defaultCover: String? = null
    ): Result<Pair<com.rawsmusic.module.online.model.OnlineAlbum, List<OnlineSongItem>>> {
        return resultOf {
            // 1. 若有明确 albumId，优先直接拉取
            if (!albumId.isNullOrBlank() && albumId != "0" && albumId != "00000000000000") {
                try {
                    val direct = getSource(platform).getAlbumDetail(albumId)
                    if (direct.second.isNotEmpty()) {
                        return@resultOf direct
                    }
                } catch (_: Exception) {}
            }

            // 2. 尝试通过专辑名或歌手搜索歌曲，寻找该专辑的其他曲目
            val searchKey = if (albumTitle.isNotBlank() && albumTitle != "单曲" && albumTitle != "未知专辑") {
                "$albumTitle $artist".trim()
            } else {
                artist.ifEmpty { albumTitle }
            }

            if (searchKey.isNotBlank()) {
                try {
                    val searchList = getSource(platform).searchSongs(searchKey, 1, 30)
                    // 尝试匹配同专辑 ID 或同专辑名称的歌曲
                    val matchedByAlbum = if (albumTitle.isNotBlank() && albumTitle != "单曲" && albumTitle != "未知专辑") {
                        searchList.filter { it.album.equals(albumTitle, ignoreCase = true) }
                    } else emptyList()

                    val targetList = matchedByAlbum.ifEmpty { searchList }
                    val foundAlbumId = targetList.firstOrNull { !it.albumId.isNullOrBlank() }?.albumId

                    if (!foundAlbumId.isNullOrBlank() && foundAlbumId != albumId) {
                        try {
                            val albumRes = getSource(platform).getAlbumDetail(foundAlbumId)
                            if (albumRes.second.isNotEmpty()) {
                                return@resultOf albumRes
                            }
                        } catch (_: Exception) {}
                    }

                    if (targetList.isNotEmpty()) {
                        val first = targetList.first()
                        val resolvedAlbum = com.rawsmusic.module.online.model.OnlineAlbum(
                            id = foundAlbumId ?: albumId ?: "virtual_${platform.id}_${System.currentTimeMillis()}",
                            platform = platform,
                            title = if (albumTitle.isNotBlank() && albumTitle != "单曲") albumTitle else first.album,
                            coverUrl = first.coverUrl ?: defaultCover ?: "",
                            artist = if (artist.isNotBlank() && artist != "未知歌手") artist else first.artist,
                            songCount = targetList.size,
                            description = "收录匹配曲目的专属精选专辑"
                        )
                        return@resultOf Pair(resolvedAlbum, targetList)
                    }
                } catch (_: Exception) {}
            }

            // 3. 兜底返回单曲构成的独立专辑
            val fallbackAlbum = com.rawsmusic.module.online.model.OnlineAlbum(
                id = albumId ?: "album_${System.currentTimeMillis()}",
                platform = platform,
                title = albumTitle.ifEmpty { "单曲精选" },
                coverUrl = defaultCover ?: "",
                artist = artist.ifEmpty { "未知歌手" },
                songCount = 1
            )
            Pair(fallbackAlbum, emptyList())
        }
    }

    /**
     * 尝试从链接或输入文本中自动识别平台并提取歌单 ID
     * @return Pair<OnlinePlatform, PlaylistId> 或者 null
     */
    fun parseLinkOrText(text: String): Pair<OnlinePlatform, String>? {
        val trimmed = text.trim()
        if (trimmed.contains("qq.com") || trimmed.contains("y.qq.com")) {
            qqSource.extractPlaylistId(trimmed)?.let {
                return Pair(OnlinePlatform.QQ, it)
            }
        }
        if (trimmed.contains("163.com") || trimmed.contains("163cn.tv")) {
            neteaseSource.extractPlaylistId(trimmed)?.let {
                return Pair(OnlinePlatform.NETEASE, it)
            }
        }
        if (trimmed.contains("kugou.com")) {
            kugouSource.extractPlaylistId(trimmed)?.let {
                return Pair(OnlinePlatform.KUGOU, it)
            }
        }
        if (trimmed.contains("kuwo.cn")) {
            kuwoSource.extractPlaylistId(trimmed)?.let {
                return Pair(OnlinePlatform.KUWO, it)
            }
        }
        if (trimmed.contains("migu.cn")) {
            miguSource.extractPlaylistId(trimmed)?.let {
                return Pair(OnlinePlatform.MIGU, it)
            }
        }
        // 若没有识别到域名，尝试用当前平台的正则提取数字 ID
        val current = _currentPlatform.value
        getSource(current).extractPlaylistId(trimmed)?.let {
            return Pair(current, it)
        }
        return null
    }

    /**
     * 清理缓存
     */
    fun clearCache() {
        detailCache.evictAll()
        tagsCache.clear()
        leaderboardCache.clear()
        dailyRecommendCache = null
    }

    @Volatile
    private var dailyRecommendCache: Pair<String, com.rawsmusic.module.online.model.DailyRecommendData>? = null

    /**
     * 获取 QQ 音乐每日30首（今日私享）聚合数据（支持当日内存缓存与强制刷新）
     */
    suspend fun getDailyRecommendData(forceRefresh: Boolean = false): com.rawsmusic.module.online.model.DailyRecommendData {
        val todayStr = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.getDefault()).format(java.util.Date())
        if (!forceRefresh) {
            dailyRecommendCache?.let { (cachedDay, data) ->
                if (cachedDay == todayStr && data.songs.isNotEmpty()) {
                    return data
                }
            }
        }
        val freshData = qqSource.getDailyRecommendData()
        if (freshData.songs.isNotEmpty()) {
            dailyRecommendCache = Pair(todayStr, freshData)
        }
        return freshData
    }
}


/**
 * 与 [runCatching] 相同，但**不吞掉 [CancellationException]**。
 *
 * 为什么不能用 `runCatching`：它捕获 `Throwable`，会把「协程被取消」也变成
 * `Result.failure`。于是在用户切平台、切分类或退出页面时，被取消的旧请求会伪装成
 * 网络失败，在界面上闪出一个并不存在的错误提示。
 *
 * `AGENTS.MD` §5.3 要求 `CancellationException` 必须原样抛出；RawS 既有的
 * `MusicSourceAudioResolver` 也是显式 rethrow 的写法。这里统一走这个helper。
 */
private inline fun <T> resultOf(block: () -> T): Result<T> = try {
    Result.success(block())
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (error: Throwable) {
    Result.failure(error)
}