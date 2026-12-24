package com.rawsmusic.module.online.source.qq

import com.rawsmusic.core.common.utils.AppLogger
import com.rawsmusic.module.data.prefs.AppPreferences
import com.rawsmusic.module.online.auth.PlatformAccountManager
import com.rawsmusic.module.online.model.OnlinePlatform
import com.rawsmusic.module.online.model.OnlinePlaylist
import com.rawsmusic.module.online.model.OnlineSongItem
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject

/**
 * 外部部署的 `qq-music-api` 原生 Kotlin 客户端，逻辑对齐 Folia：
 * - `sources/qq/core/qqTransport.ts`
 * - `sources/qq/core/qqNormalize.ts`
 * - `sources/qq/core/qqRecommendations.ts`
 * - `sources/qq/core/qqGuessYouLike.ts`
 *
 * 与原有 [QQMusicSource] 内部直连实现严格隔离：
 * - 当 [AppPreferences.Source.qqUseExternalApi] 开启时，猜你喜欢/私人 FM 与推荐歌单完全走本实现；
 * - 当 [AppPreferences.Source.qqUseExternalApi] 关闭时，走原有内部实现。
 */
object QqMusicApiClient {

    private const val TAG = "QqMusicApiClient"

    // 对齐 qqNormalize.ts 的封面基地址
    private const val ALBUM_COVER_BASE = "https://y.gtimg.cn/music/photo_new/T002R300x300M000"

    // 对齐 qqRecommendations.ts 的常量
    private const val PERSONAL_FM_LAST_PAGE = 100
    private const val RECOMMEND_PLAYLISTS_MAX = 60

    // 对齐 qqGuessYouLike.ts 的常量
    private const val DEFAULT_MODE_POOL = "1000"
    private const val CATALOG_TTL_MS = 10 * 60_000L
    private const val COVER_BATCH_TTL_MS = 5 * 60_000L
    private const val FAMILIAR_NAME = "熟悉"
    private const val EXPLORE_NAME = "探索"

    /** 请求结果分类，对齐 Folia qqTransport.ts 的错误语义。 */
    private sealed class ApiResult {
        data class Ok(val json: JSONObject) : ApiResult()
        /** HTTP 404 或旧 Serverless 501（路由未实现） */
        data object Unsupported : ApiResult()
        /** HTTP 422（上游成功但没有数据） */
        data object Empty : ApiResult()
        /** HTTP 401（会话失效或未登录） */
        data object AuthRequired : ApiResult()
        /** 其余网络错误或非预期响应 */
        data class Failed(val message: String) : ApiResult()
    }

    /** 猜你喜欢电台模式目录缓存（对应 qqGuessYouLike.ts 的 QqStationPools）。 */
    private data class StationPools(
        val familiar: String? = null,
        val explore: String? = null,
        val cover: String? = null,
        val fetchedAtMs: Long = 0L,
    )

    private data class CoverBatchCache(
        val songs: List<OnlineSongItem>,
        val fetchedAtMs: Long,
    )

    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    // 私人 FM 页码状态机（对应 qqRecommendations.ts）
    private val personalFmPage = AtomicInteger(1)
    private val personalFmGeneration = AtomicInteger(0)

    // 匿名雷达页码（对应 qqExplore.ts 的 radar）
    private val radarPage = AtomicInteger(1)

    // 猜你喜欢模式目录与封面批次缓存（对应 qqGuessYouLike.ts）
    private val guessGeneration = AtomicLong(0L)
    @Volatile
    private var lastAccountKey: String? = null
    @Volatile
    private var stationPoolsCache: StationPools? = null
    @Volatile
    private var coverBatchCache: CoverBatchCache? = null

    private const val SESSION_COOKIE_NAME = "qqmusic_session"

    /** 当前是否存在可用的 qq-music-api 专用会话（只认 `qqmusic_session=`，不混用 RawS 原生 Cookie）。 */
    fun hasUsableSession(): Boolean {
        val raw = AppPreferences.Source.qqApiSessionCookie
        return extractSessionToken(raw).isNotBlank()
    }

    private fun extractSessionToken(cookie: String): String {
        if (cookie.isBlank()) return ""
        for (entry in cookie.split(';')) {
            val sep = entry.indexOf('=')
            if (sep <= 0) continue
            if (entry.substring(0, sep).trim() == SESSION_COOKIE_NAME) {
                return entry.substring(sep + 1).trim()
            }
        }
        return ""
    }

    /** 退出外部 qq-music-api 会话并重置分页缓存（不影响 RawS 内部 QQ 账号）。 */
    fun logoutApiSession() {
        AppPreferences.Source.qqApiSessionCookie = ""
        lastAccountKey = null
        resetState()
    }

    /** 换账号或登出时自动重置分页与缓存，防止上一个账号的数据串到下一个账号。 */
    private fun ensureSessionGeneration() {
        val token = extractSessionToken(AppPreferences.Source.qqApiSessionCookie)
        val currentKey = token.takeIf { it.isNotBlank() }?.hashCode()?.toString()
        if (currentKey != lastAccountKey) {
            synchronized(this) {
                if (currentKey != lastAccountKey) {
                    lastAccountKey = currentKey
                    resetState()
                }
            }
        }
    }

    /** 重置私人 FM 页码、猜你喜欢模式目录与封面批次缓存。 */
    fun resetState() {
        personalFmGeneration.incrementAndGet()
        personalFmPage.set(1)
        radarPage.set(1)
        guessGeneration.incrementAndGet()
        stationPoolsCache = null
        coverBatchCache = null
    }

    private fun normalizeBaseUrl(raw: String): String {
        val trimmed = raw.trim().trimEnd('/')
        if (trimmed.isBlank()) return AppPreferences.Source.DEFAULT_QQ_API_BASE_URL
        return if (trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true)
        ) {
            trimmed
        } else {
            "https://$trimmed"
        }
    }

    private fun buildUrl(
        baseUrl: String,
        path: String,
        params: Map<String, String> = emptyMap(),
        cookieHeader: String = "",
    ): String {
        val allParams = LinkedHashMap<String, String>(params.size + 2)
        allParams.putAll(params)
        if (cookieHeader.isNotBlank()) {
            allParams["cookie"] = cookieHeader
        }
        // 对齐 qqTransport.ts：一律带 timestamp 避免中间缓存
        allParams["timestamp"] = System.currentTimeMillis().toString()
        val query = "?" + allParams.entries.joinToString("&") { (k, v) ->
            "${URLEncoder.encode(k, "UTF-8")}=${URLEncoder.encode(v, "UTF-8")}"
        }
        val cleanPath = if (path.startsWith('/')) path else "/$path"
        return "$baseUrl$cleanPath$query"
    }

    private suspend fun requestGet(
        path: String,
        params: Map<String, String> = emptyMap(),
        includeAuth: Boolean = true,
        overrideBaseUrl: String? = null,
    ): ApiResult = withContext(Dispatchers.IO) {
        val baseUrl = normalizeBaseUrl(overrideBaseUrl ?: AppPreferences.Source.qqApiBaseUrl)
        val cookieHeader = if (includeAuth) {
            AppPreferences.Source.qqApiSessionCookie.takeIf { extractSessionToken(it).isNotBlank() }.orEmpty()
        } else {
            ""
        }
        val url = buildUrl(baseUrl, path, params, cookieHeader)
        val request = Request.Builder()
            .url(url)
            .get()
            .header("Accept", "application/json")
            .build()
        try {
            client.newCall(request).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    val jsonBody = runCatching { JSONObject(body) }.getOrNull()
                    val msg = jsonBody?.optString("message").orEmpty()
                    val missingServerlessRoute = resp.code == 501 && (
                        msg.endsWith(" is not implemented by the serverless runtime.") ||
                            msg.endsWith(" is not implemented by the serverless runtime. See /login/channels for what this deployment serves.")
                        )
                    return@withContext when {
                        resp.code == 401 -> {
                            AppLogger.w(TAG, "GET $path returned 401 (login required)")
                            ApiResult.AuthRequired
                        }
                        resp.code == 404 || missingServerlessRoute -> {
                            AppLogger.w(TAG, "GET $path unsupported (HTTP ${resp.code})")
                            ApiResult.Unsupported
                        }
                        resp.code == 422 -> ApiResult.Empty
                        else -> {
                            AppLogger.w(TAG, "GET $path failed: HTTP ${resp.code} ${msg.take(120)}")
                            ApiResult.Failed("HTTP ${resp.code}${if (msg.isNotBlank()) ": $msg" else ""}")
                        }
                    }
                }
                if (body.isBlank()) return@withContext ApiResult.Failed("empty body")
                val json = runCatching { JSONObject(body) }.getOrNull()
                    ?: return@withContext ApiResult.Failed("invalid json")
                ApiResult.Ok(json)
            }
        } catch (e: Throwable) {
            AppLogger.w(TAG, "GET $path error: ${e.message}")
            ApiResult.Failed(e.message ?: "network error")
        }
    }

    /** 测试 `qq-music-api` 连通性（调用 `/login/channels`）。 */
    suspend fun testConnection(baseUrl: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val result = requestGet("/login/channels", includeAuth = false, overrideBaseUrl = baseUrl)
            val json = when (result) {
                is ApiResult.Ok -> result.json
                is ApiResult.Failed -> error(result.message)
                ApiResult.Unsupported -> error("服务不支持 /login/channels")
                ApiResult.Empty -> error("服务返回为空")
                ApiResult.AuthRequired -> error("服务要求鉴权")
            }
            val code = json.optInt("code", 0)
            if (code != 200) error("服务返回异常 code=$code")
            val data = json.optJSONObject("data")
            val channels = data?.optJSONArray("channels")
            val list = buildList {
                if (channels != null) {
                    for (i in 0 until channels.length()) {
                        val c = channels.optString(i)
                        if (c.isNotBlank()) add(c)
                    }
                }
            }
            val mode = data?.optString("sessionMode").orEmpty().ifBlank { "default" }
            "连接成功（模式: $mode，通道: ${list.joinToString("/").ifBlank { "无" }}）"
        }
    }

    /** 扫码登录：检查结果。 */
    data class ApiQrCheck(
        val code: Int,
        val message: String,
        val sessionSaved: Boolean = false,
    )

    /** 扫码登录 Step 1：申请二维码 key（`/login/qr/key?channel=qq|wechat`，对齐 Folia）。 */
    suspend fun createQrKey(channel: String = "qq"): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val res = requestGet("/login/qr/key", mapOf("channel" to channel), includeAuth = false)
            val json = when (res) {
                is ApiResult.Ok -> res.json
                is ApiResult.Failed -> error(res.message)
                ApiResult.Unsupported -> error("服务不支持 /login/qr/key")
                ApiResult.Empty -> error("返回为空")
                ApiResult.AuthRequired -> error("鉴权异常")
            }
            val key = json.optJSONObject("data")?.optString("unikey").orEmpty().trim()
            if (key.isBlank()) error("未获取到二维码 key")
            key
        }
    }

    /** 扫码登录 Step 2：获取二维码 base64 图片（`/login/qr/create?key=...`，对齐 Folia）。 */
    suspend fun createQrImage(key: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val res = requestGet(
                "/login/qr/create",
                mapOf("key" to key),
                includeAuth = false,
            )
            val json = when (res) {
                is ApiResult.Ok -> res.json
                is ApiResult.Failed -> error(res.message)
                ApiResult.Unsupported -> error("服务不支持 /login/qr/create")
                ApiResult.Empty -> error("返回为空")
                ApiResult.AuthRequired -> error("鉴权异常")
            }
            val data = json.optJSONObject("data")
            val qrImg = data?.optString("qrimg").orEmpty().trim()
            if (qrImg.isBlank()) error("未获取到二维码图片")
            qrImg
        }
    }

    /** 扫码登录 Step 3：轮询扫码状态（`/login/qr/check?key=...`，code=803 时保存 `qqmusic_session`）。 */
    suspend fun checkQrStatus(key: String): ApiQrCheck = withContext(Dispatchers.IO) {
        val res = requestGet(
            "/login/qr/check",
            mapOf("key" to key),
            includeAuth = false,
        )
        val json = when (res) {
            is ApiResult.Ok -> res.json
            is ApiResult.Failed -> return@withContext ApiQrCheck(code = -1, message = res.message)
            ApiResult.Unsupported -> return@withContext ApiQrCheck(code = -1, message = "服务不支持 /login/qr/check")
            ApiResult.Empty -> return@withContext ApiQrCheck(code = -1, message = "返回为空")
            ApiResult.AuthRequired -> return@withContext ApiQrCheck(code = 401, message = "鉴权异常")
        }
        val code = json.optInt("code", 0)
        val message = json.optString("message").orEmpty()
        var saved = false
        if (code == 803) {
            val cookie = json.optString("cookie").orEmpty().trim()
            if (extractSessionToken(cookie).isNotBlank()) {
                AppPreferences.Source.qqApiSessionCookie = cookie
                lastAccountKey = null
                resetState()
                saved = true
            }
        }
        ApiQrCheck(code = code, message = message, sessionSaved = saved)
    }

    /**
     * 推荐歌单（对齐 Folia `qqRecommendations.ts#getRecommendedPlaylists`）：
     * - 请求 `/recommend/playlists?limit=1..60`；有 `qqmusic_session` 带凭证，无会话匿名读；
     * - 当传入 `refreshSeed` 时在最多 60 条结果中按批次轮换偏移，确保点击「换一批」可见新歌单；
     * - 按 `normalizeQqCollection` 规范化字段并过滤无 id/title 条目；
     * - 404/422 当成空结果，失败只记 warn 返回空列表。
     */
    suspend fun getRecommendedPlaylists(
        limit: Int = 25,
        refreshSeed: Int = 0,
        pageSize: Int = 12,
    ): List<OnlinePlaylist> {
        ensureSessionGeneration()
        val safeLimit = limit.coerceIn(1, RECOMMEND_PLAYLISTS_MAX)
        val json = when (val res = requestGet("/recommend/playlists", mapOf("limit" to safeLimit.toString()))) {
            is ApiResult.Ok -> res.json
            ApiResult.Empty, ApiResult.Unsupported -> return emptyList()
            ApiResult.AuthRequired, is ApiResult.Failed -> return emptyList()
        }
        val arr = json.optJSONArray("playlists") ?: return emptyList()
        val result = ArrayList<OnlinePlaylist>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val playlist = normalizeCollection(obj) ?: continue
            result.add(playlist)
            if (result.size >= safeLimit) break
        }
        if (result.isEmpty()) return emptyList()
        val takeCount = pageSize.coerceIn(1, result.size)
        if (refreshSeed <= 0 || result.size <= takeCount) {
            return result.take(takeCount)
        }
        val offset = (refreshSeed * 6) % result.size
        val rotated = result.drop(offset) + result.take(offset)
        return rotated.take(takeCount)
    }

    /**
     * 私人 FM 一批（对齐 Folia `qqRecommendations.ts#loadPersonalFmBatch` + `getPersonalFm`）：
     * - 仅在有会话时发送请求；
     * - 内部维护 `personalFmPage`（1..100 循环），只有成功返回非空歌曲才推进页码；
     * - 若后端 404/501（`unsupported`），按 Folia 回退到 `/user/guess-you-like`；
     * - 批内按 songmid（`id`）去重。
     */
    suspend fun getPersonalFm(): List<OnlineSongItem> {
        ensureSessionGeneration()
        if (!hasUsableSession()) return emptyList()
        val page = personalFmPage.get()
        val gen = personalFmGeneration.get()
        return when (val res = requestGet("/user/personal-fm", mapOf("page" to page.toString()))) {
            is ApiResult.Ok -> {
                if (gen != personalFmGeneration.get()) return emptyList()
                val songs = parseSongs(res.json).distinctBy { it.id }
                if (songs.isNotEmpty() && personalFmPage.get() == page) {
                    personalFmPage.set(if (page >= PERSONAL_FM_LAST_PAGE) 1 else page + 1)
                }
                songs
            }
            ApiResult.Unsupported -> {
                if (gen != personalFmGeneration.get()) return emptyList()
                getGuessYouLike()
            }
            ApiResult.Empty, ApiResult.AuthRequired, is ApiResult.Failed -> emptyList()
        }
    }

    /**
     * 猜你喜欢一批（对齐 Folia `qqGuessYouLike.ts#getQqGuessYouLikeBatch`）：
     * - 默认模式带 `pool=1000` 请求 `/user/guess-you-like/tracks?pool=1000`；
     * - `SCENE_RCMD` 直接带数字 `submode` 作为 `pool`；
     * - `FAMILIAR` / `EXPLORE` 通过 10 分钟缓存的 `/user/guess-you-like/modes` 目录解析 `poolId`；
     * - 命中 5 分钟内封面批次缓存时优先消费，不白耗一批；
     * - 按 pool 取不到时回退到 `/user/guess-you-like`。
     */
    suspend fun getGuessYouLikeBatch(
        mode: String = "DEFAULT",
        submode: String? = null,
    ): List<OnlineSongItem> {
        ensureSessionGeneration()
        if (!hasUsableSession()) return emptyList()

        val pool = resolvePoolId(mode, submode)
        val cached = coverBatchCache
        if ((pool == null || pool == DEFAULT_MODE_POOL) &&
            cached != null &&
            System.currentTimeMillis() - cached.fetchedAtMs < COVER_BATCH_TTL_MS
        ) {
            coverBatchCache = null
            return cached.songs.distinctBy { it.id }
        }

        if (pool != null) {
            val poolRes = requestGet("/user/guess-you-like/tracks", mapOf("pool" to pool))
            if (poolRes is ApiResult.Ok) {
                val songs = parseSongs(poolRes.json).distinctBy { it.id }
                if (songs.isNotEmpty()) return songs
                AppLogger.i(TAG, "guess-you-like-pool($pool): empty, falling back to default batch")
            } else if (poolRes !is ApiResult.Unsupported) {
                AppLogger.w(TAG, "guess-you-like-pool($pool): failed, falling back to default batch")
            }
        }
        return getGuessYouLike()
    }

    /** 猜你喜欢默认一批（`/user/guess-you-like`）。 */
    suspend fun getGuessYouLike(): List<OnlineSongItem> {
        ensureSessionGeneration()
        if (!hasUsableSession()) return emptyList()
        val json = when (val res = requestGet("/user/guess-you-like")) {
            is ApiResult.Ok -> res.json
            ApiResult.Empty, ApiResult.Unsupported, ApiResult.AuthRequired, is ApiResult.Failed -> return emptyList()
        }
        return parseSongs(json).distinctBy { it.id }
    }

    /** 每日 30 首（`/user/daily-songs`）。 */
    suspend fun getDailySongs(): List<OnlineSongItem> {
        ensureSessionGeneration()
        if (!hasUsableSession()) return emptyList()
        val json = when (val res = requestGet("/user/daily-songs")) {
            is ApiResult.Ok -> res.json
            ApiResult.Empty, ApiResult.Unsupported, ApiResult.AuthRequired, is ApiResult.Failed -> return emptyList()
        }
        return parseSongs(json)
    }

    /**
     * 刷歌模式 / 雷达（对齐 Folia `qqExplore.ts` 的 `RADAR`）：
     * - 有 `qqmusic_session` 时自动携带会话返回个性化雷达；无会话时匿名请求公共雷达；
     * - 维护 `radarPage`（按页递进，无更多时归零重读）。
     */
    suspend fun getRadarSongs(page: Int? = null): List<OnlineSongItem> {
        ensureSessionGeneration()
        val currentPage = (page ?: radarPage.get()).coerceIn(1, PERSONAL_FM_LAST_PAGE)
        val json = when (val res = requestGet("/recommend/radar", mapOf("page" to currentPage.toString()), includeAuth = true)) {
            is ApiResult.Ok -> res.json
            ApiResult.Empty, ApiResult.Unsupported, ApiResult.AuthRequired, is ApiResult.Failed -> return emptyList()
        }
        val songs = parseSongs(json).distinctBy { it.id }
        if (page == null) {
            val hasMore = json.optBoolean("more", false)
            if (songs.isNotEmpty() && hasMore) {
                radarPage.set(if (currentPage >= PERSONAL_FM_LAST_PAGE) 1 else currentPage + 1)
            } else if (!hasMore) {
                radarPage.set(1)
            }
        }
        return songs
    }

    private suspend fun resolvePoolId(mode: String, submode: String?): String? {
        return when (mode) {
            "DEFAULT" -> DEFAULT_MODE_POOL
            "SCENE_RCMD" -> {
                val scene = submode.orEmpty().trim()
                if (Regex("^[1-9]\\d{0,9}$").matches(scene)) scene else null
            }
            "FAMILIAR", "EXPLORE" -> {
                val pools = readStationPools()
                if (mode == "FAMILIAR") pools.familiar else pools.explore
            }
            else -> null
        }
    }

    private suspend fun readStationPools(): StationPools {
        val now = System.currentTimeMillis()
        val cached = stationPoolsCache
        if (cached != null && now - cached.fetchedAtMs < CATALOG_TTL_MS) return cached
        val mine = guessGeneration.get()
        val res = requestGet("/user/guess-you-like/modes")
        if (res !is ApiResult.Ok) return StationPools(fetchedAtMs = 0L)
        val answer = res.json
        val primaryModes = answer.optJSONArray("primaryModes") ?: JSONArray()
        var familiar: String? = null
        var explore: String? = null
        var cover: String? = null
        var defaultCover: String? = null
        for (i in 0 until primaryModes.length()) {
            val entry = primaryModes.optJSONObject(i) ?: continue
            val name = entry.optString("name").trim().removeSuffix("模式")
            val entryCover = entry.optString("cover").trim().takeIf { it.isNotBlank() }
            if (cover == null && entryCover != null) cover = entryCover
            if (defaultCover == null && name == "默认" && entryCover != null) defaultCover = entryCover
            val pool = entry.optLong("poolId", -1L).takeIf { it > 0L }?.toString() ?: continue
            if (name == FAMILIAR_NAME && familiar == null) familiar = pool
            if (name == EXPLORE_NAME && explore == null) explore = pool
        }
        val pools = StationPools(
            familiar = familiar,
            explore = explore,
            cover = defaultCover ?: cover,
            fetchedAtMs = now,
        )
        if (mine == guessGeneration.get()) {
            stationPoolsCache = pools
        }
        return pools
    }

    /** 对齐 Folia `qqNormalize.ts#normalizeQqCollection`（歌单分支）。 */
    private fun normalizeCollection(item: JSONObject): OnlinePlaylist? {
        val tid = pickText(item, "tid")
        val dirId = pickText(item, "dirId", "dirid")
        val dissid = pickText(item, "dissid")
        val rawId = pickText(item, "id")
        val id = tid.ifBlank { dissid }.ifBlank { rawId }.ifBlank { dirId }
        val title = pickText(item, "dirName", "dirname", "dissname", "title", "name")
        if (id.isBlank() || title.isBlank()) return null

        val coverUrl = normalizeHttps(pickText(item, "bigpicUrl", "picUrl", "picurl", "coverUrl"))
        val description = pickText(item, "desc", "description").takeIf { it.isNotBlank() }
        val trackCount = pickPositiveInt(item, "songNum", "songnum", "trackCount")
        val playCount = pickPositiveLong(item, "play_cnt", "listennum", "playCount")
        val creatorObj = item.optJSONObject("creator")
        val creatorName = if (creatorObj != null) {
            pickText(creatorObj, "nick", "nickname", "name").takeIf { it.isNotBlank() }
        } else {
            item.optString("creator").trim().takeIf { it.isNotBlank() }
        }

        return OnlinePlaylist(
            id = id,
            platform = OnlinePlatform.QQ,
            title = title,
            coverUrl = coverUrl,
            playCount = playCount,
            trackCount = trackCount,
            creatorName = creatorName,
            description = description,
        )
    }

    /** 对齐 Folia `qqNormalize.ts#normalizeQqSong`（并过滤无 songmid 的条目）。 */
    private fun parseSongs(json: JSONObject?): List<OnlineSongItem> {
        val arr = json?.optJSONArray("songs") ?: return emptyList()
        val result = ArrayList<OnlineSongItem>(arr.length())
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val songMid = pickText(item, "mid", "songmid", "qqMid")
            // 对齐 Folia：`.filter(song => Boolean(song.lyricIds?.qq))`
            if (songMid.isBlank()) continue

            val title = pickText(item, "title", "name", "songname").ifBlank { "Unknown Song" }
            val artist = parseArtists(item).ifBlank { "未知歌手" }

            val albumObj = item.optJSONObject("album")
            val albumName = if (albumObj != null) {
                pickText(albumObj, "name", "title", "albumname")
            } else {
                pickText(item, "albumname")
            }
            val albumMid = (if (albumObj != null) {
                pickText(albumObj, "mid", "albummid", "albumMid", "albumMID")
            } else {
                ""
            }).ifBlank { pickText(item, "albummid", "albumMid") }

            val rawDurationMs = item.optLong("durationMs", 0L)
            val intervalSec = item.optLong("interval", item.optLong("duration", 0L))
            val durationMs = if (rawDurationMs > 0L) rawDurationMs else if (intervalSec > 0L) intervalSec * 1000L else 0L

            val explicitCover = if (albumObj != null) {
                normalizeHttps(pickText(albumObj, "coverUrl", "picUrl"))
            } else {
                ""
            }
            val coverUrl = explicitCover.ifBlank {
                if (albumMid.isNotBlank()) "$ALBUM_COVER_BASE$albumMid.jpg?max_age=2592000" else ""
            }.takeIf { it.isNotBlank() }

            val payObj = item.optJSONObject("pay")
            val isVip = (payObj?.optInt("pay_play", payObj.optInt("payplay", 0)) ?: 0) == 1

            result.add(
                OnlineSongItem(
                    id = songMid,
                    platform = OnlinePlatform.QQ,
                    title = title,
                    artist = artist,
                    album = albumName,
                    albumId = albumMid.takeIf { it.isNotBlank() },
                    durationMs = durationMs,
                    coverUrl = coverUrl,
                    isVip = isVip,
                )
            )
        }
        return result
    }

    private fun parseArtists(item: JSONObject): String {
        val singers = item.optJSONArray("singer")
            ?: item.optJSONArray("singers")
            ?: item.optJSONArray("artists")
            ?: return pickText(item, "artist")
        val names = ArrayList<String>(singers.length())
        for (i in 0 until singers.length()) {
            val s = singers.optJSONObject(i) ?: continue
            val name = pickText(s, "name", "title", "singername")
            if (name.isNotBlank()) names.add(name)
        }
        return names.joinToString(" / ")
    }

    private fun pickText(obj: JSONObject, vararg keys: String): String {
        for (key in keys) {
            if (!obj.has(key) || obj.isNull(key)) continue
            val raw = obj.opt(key)?.toString()?.trim().orEmpty()
            if (raw.isNotEmpty()) return raw
        }
        return ""
    }

    private fun pickPositiveInt(obj: JSONObject, vararg keys: String): Int {
        for (key in keys) {
            if (!obj.has(key) || obj.isNull(key)) continue
            val v = obj.optInt(key, -1)
            if (v >= 0) return v
        }
        return 0
    }

    private fun pickPositiveLong(obj: JSONObject, vararg keys: String): Long {
        for (key in keys) {
            if (!obj.has(key) || obj.isNull(key)) continue
            val v = obj.optLong(key, -1L)
            if (v >= 0L) return v
        }
        return 0L
    }

    private fun normalizeHttps(raw: String): String {
        val t = raw.trim()
        return when {
            t.startsWith("http://", ignoreCase = true) -> "https://" + t.substring(7)
            t.startsWith("//") -> "https:$t"
            else -> t
        }
    }
}
