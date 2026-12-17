package com.rawsmusic.module.online.lyric

import android.util.Base64
import android.util.LruCache
import com.rawsmusic.core.common.utils.AppLogger
import com.rawsmusic.module.data.source.playback.MusicSourcePlaybackController
import com.rawsmusic.module.online.auth.PlatformAccountManager
import com.rawsmusic.module.online.model.OnlinePlatform
import com.rawsmusic.module.online.playback.OnlinePlaybackMatcher
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONObject
import java.io.IOException
import kotlin.coroutines.resume

/**
 * 在线歌词抓取与解析器
 * 1. 若已知平台与歌曲 ID，优先精确拉取；
 * 2. 兜底检索严格遵循：先独立从 QQ 音乐平台抓取（快速返回，绝不被慢平台拖死）；
 *    QQ 无结果时再通过 OkHttp 并行从 网易云 / 酷我 / 酷狗 多平台兜底（支持取消立即断流）。
 */
object OnlineLyricFetcher {

    private const val TAG = "OnlineLyricFetcher"

    private const val CONNECT_TIMEOUT_SEC = 4L
    private const val READ_TIMEOUT_SEC = 5L
    private const val QQ_PHASE_BUDGET_MS = 5_000L
    private const val FALLBACK_PHASE_BUDGET_MS = 6_000L
    private const val USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"
    private const val NETEASE_DEFAULT_COOKIE =
        "os=pc; appver=2.9.7; osver=Microsoft-Windows-10; NMTID=00O_orbit_player;"
    private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(CONNECT_TIMEOUT_SEC, TimeUnit.SECONDS)
            .readTimeout(READ_TIMEOUT_SEC, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    // 内存缓存：80 首歌曲的 LRC 字符串
    private val lyricCache = LruCache<String, String>(80)

    // 抓不到歌词的歌曲（纯音乐 / 冷门曲）短暂缓存失败，避免反复等待网络
    private const val MISS_TTL_MS = 3 * 60 * 1000L
    private val lyricMissCache = LruCache<String, Long>(80)

    /**
     * 手动匹配网络歌词时的单条候选结果。
     */
    data class ManualLyricCandidate(
        val platform: String,
        val platformLabel: String,
        val songId: String,
        val title: String,
        val artist: String,
        val album: String = "",
        val accessKey: String = "",
    )

    /**
     * 清除指定曲目的在线歌词缓存与未命中缓存（用于恢复自动匹配后立即重抓）。
     */
    fun clearCacheForSong(title: String, artist: String) {
        val cleanTitle = title.trim()
        val cleanArtist = artist.trim()
        val suffix = "|$cleanTitle|$cleanArtist"
        lyricCache.snapshot().keys.filter { it.endsWith(suffix) }.forEach { lyricCache.remove(it) }
        lyricMissCache.snapshot().keys.filter { it.endsWith(suffix) }.forEach { lyricMissCache.remove(it) }
    }

    /**
     * 手动搜索多平台候选歌词列表（不强行过滤歌手不一致项，方便用户自由选择翻唱/合唱/别名版本）。
     * @param platformFilter null 或 "all" 表示并发搜索 QQ / 网易云 / 酷我 / 酷狗；否则仅搜指定平台。
     */
    suspend fun searchManualCandidates(
        title: String,
        artist: String,
        platformFilter: String? = null,
    ): List<ManualLyricCandidate> = withContext(Dispatchers.IO) {
        val cleanTitle = title.trim()
        val cleanArtist = artist.trim()
        val query = "$cleanTitle $cleanArtist".trim()
        if (query.isEmpty()) return@withContext emptyList()

        val filter = platformFilter?.lowercase(Locale.ROOT)?.takeIf { it.isNotBlank() && it != "all" }
        val collected = withTimeoutOrNull(8_000L) {
            coroutineScope {
                val qqJob = if (filter == null || filter == "qq") {
                    async { searchQQManualCandidates(query) }
                } else null
                val neJob = if (filter == null || filter == "netease") {
                    async { searchNeteaseManualCandidates(query) }
                } else null
                val kwJob = if (filter == null || filter == "kuwo") {
                    async { searchKuwoManualCandidates(query) }
                } else null
                val kgJob = if (filter == null || filter == "kugou") {
                    async { searchKugouManualCandidates(query) }
                } else null

                buildList {
                    qqJob?.await()?.let(::addAll)
                    neJob?.await()?.let(::addAll)
                    kwJob?.await()?.let(::addAll)
                    kgJob?.await()?.let(::addAll)
                }
            }
        }.orEmpty()

        // 将与输入歌名/歌手更接近的候选项排在前面，同时保留各平台丰富结果供用户挑选
        collected.sortedByDescending { cand ->
            var score = 0
            if (cleanTitle.isNotEmpty() && OnlinePlaybackMatcher.isTitleMatched(cleanTitle, cand.title)) {
                score += 100
            } else if (cleanTitle.isNotEmpty() && cand.title.contains(cleanTitle, ignoreCase = true)) {
                score += 40
            }
            if (cleanArtist.isNotEmpty() && OnlinePlaybackMatcher.isArtistMatched(cleanArtist, cand.artist)) {
                score += 60
            } else if (cleanArtist.isNotEmpty() && cand.artist.contains(cleanArtist, ignoreCase = true)) {
                score += 25
            }
            // 同分时优先 QQ > 网易云 > 酷我 > 酷狗
            score += when (cand.platform) {
                "qq" -> 4
                "netease" -> 3
                "kuwo" -> 2
                else -> 1
            }
            score
        }
    }

    /**
     * 拉取用户选中的单个候选曲目的完整 LRC 歌词文本（用于预览与应用）。
     */
    suspend fun fetchCandidateLyric(candidate: ManualLyricCandidate): String? = withContext(Dispatchers.IO) {
        withTimeoutOrNull(6_000L) {
            when (candidate.platform.lowercase(Locale.ROOT)) {
                "qq" -> fetchQQLyric(candidate.songId)
                "netease" -> fetchNeteaseLyric(candidate.songId)
                "kuwo" -> fetchKuwoLyric(candidate.songId)
                "kugou" -> fetchKugouLyricByKey(candidate.songId, candidate.accessKey)
                else -> null
            }
        }?.takeIf { it.isNotBlank() }
    }

    /**
     * 获取在线歌曲的 LRC 歌词文本（包含翻译，格式为标准 LRC）
     */
    suspend fun fetchLyric(
        title: String,
        artist: String,
        platform: String? = null,
        songId: String? = null,
    ): String? = withContext(Dispatchers.IO) {
        val cleanTitle = title.trim()
        val cleanArtist = artist.trim()
        if (cleanTitle.isEmpty() && cleanArtist.isEmpty()) return@withContext null

        val cacheKey = buildCacheKey(cleanTitle, cleanArtist, platform, songId)
        lyricCache.get(cacheKey)?.let { return@withContext it }
        val missedAt = lyricMissCache.get(cacheKey)
        if (missedAt != null && System.currentTimeMillis() - missedAt < MISS_TTL_MS) {
            return@withContext null
        }

        // 尝试从当前正在播放的 MusicSourcePlaybackController 上下文提取平台和 ID（排除 webdav）
        // 严格校验歌名与歌手一致，避免子串包含（如《爱你一万年》误匹配《一万年》）借用到错误曲目 ID
        var targetPlatform = platform
        var targetSongId = songId
        if (targetPlatform.isNullOrBlank() || targetSongId.isNullOrBlank()) {
            val currentItem = MusicSourcePlaybackController.snapshot.value.currentItem
            if (currentItem != null &&
                !currentItem.sourceId.equals("webdav", ignoreCase = true) &&
                isLyricCandidateMatched(
                    targetTitle = cleanTitle,
                    targetArtist = cleanArtist,
                    candidateTitle = currentItem.title,
                    candidateArtist = currentItem.artists.joinToString(" / "),
                )
            ) {
                targetPlatform = currentItem.sourceId
                targetSongId = currentItem.remoteId
            }
        }

        // 1. 尝试按已知平台 + ID 精确获取
        if (!targetPlatform.isNullOrBlank() && !targetSongId.isNullOrBlank()) {
            val directLrc = withTimeoutOrNull(QQ_PHASE_BUDGET_MS) {
                fetchDirectByPlatform(targetPlatform, targetSongId)
            }?.takeIf { isUsableTimedLyric(it) }
            if (directLrc != null) {
                AppLogger.i(TAG, "Lyric hit direct: platform=$targetPlatform id=$targetSongId len=${directLrc.length}")
                lyricCache.put(cacheKey, directLrc)
                lyricMissCache.remove(cacheKey)
                return@withContext directLrc
            }
        }

        // 2. 第一优先级：独立从 QQ 音乐平台抓取（命中即刻返回，彻底避免被其他慢平台拖死超时）
        val qqLrc = withTimeoutOrNull(QQ_PHASE_BUDGET_MS) {
            searchQQLyric(cleanTitle, cleanArtist)
        }?.takeIf { isUsableTimedLyric(it) }

        if (qqLrc != null) {
            AppLogger.i(TAG, "Lyric hit QQ: title=$cleanTitle artist=$cleanArtist len=${qqLrc.length}")
            lyricCache.put(cacheKey, qqLrc)
            lyricMissCache.remove(cacheKey)
            return@withContext qqLrc
        }

        // 3. 第二优先级：QQ 无歌词时，再并发从 网易云 / 酷我 / 酷狗 多平台兜底（OkHttp 可立即取消）
        val fallbackLrc = withTimeoutOrNull(FALLBACK_PHASE_BUDGET_MS) {
            coroutineScope {
                val netease = async { searchNeteaseLyric(cleanTitle, cleanArtist) }
                val kuwo = async { searchKuwoLyric(cleanTitle, cleanArtist) }
                val kugou = async { searchKugouLyric(cleanTitle, cleanArtist) }

                val neResult = netease.await()?.takeIf { isUsableTimedLyric(it) }
                if (neResult != null) {
                    kuwo.cancel()
                    kugou.cancel()
                    return@coroutineScope "netease" to neResult
                }
                val kwResult = kuwo.await()?.takeIf { isUsableTimedLyric(it) }
                if (kwResult != null) {
                    kugou.cancel()
                    return@coroutineScope "kuwo" to kwResult
                }
                val kgResult = kugou.await()?.takeIf { isUsableTimedLyric(it) }
                if (kgResult != null) {
                    return@coroutineScope "kugou" to kgResult
                }
                null
            }
        }

        val fetched = fallbackLrc?.second
        if (fetched.isNullOrBlank()) {
            AppLogger.w(TAG, "Lyric miss on all platforms: title=$cleanTitle artist=$cleanArtist")
            lyricMissCache.put(cacheKey, System.currentTimeMillis())
            null
        } else {
            AppLogger.i(TAG, "Lyric hit ${fallbackLrc.first}: title=$cleanTitle artist=$cleanArtist len=${fetched.length}")
            lyricCache.put(cacheKey, fetched)
            lyricMissCache.remove(cacheKey)
            fetched
        }
    }

    private fun buildCacheKey(title: String, artist: String, platform: String?, songId: String?): String {
        return "${platform.orEmpty()}|${songId.orEmpty()}|$title|$artist"
    }

    private suspend fun fetchDirectByPlatform(platform: String, songId: String): String? {
        val p = platform.lowercase(Locale.ROOT)
        return when {
            p == "qq" || p == "tx" -> fetchQQLyric(songId)
            p == "netease" || p == "wy" -> fetchNeteaseLyric(songId)
            p == "kuwo" || p == "kw" -> fetchKuwoLyric(songId)
            else -> null
        }
    }

    /**
     * 歌词候选严格匹配校验：要求歌名和歌手必须同时一致才允许采用。
     * 若目标曲目带有明确歌手名（非空且非未知/群星占位），候选也必须提供匹配的歌手名，严禁空歌手蒙混过关。
     */
    internal fun isLyricCandidateMatched(
        targetTitle: String,
        targetArtist: String,
        candidateTitle: String,
        candidateArtist: String,
    ): Boolean {
        if (!OnlinePlaybackMatcher.isTitleMatched(targetTitle, candidateTitle)) {
            return false
        }
        val normTargetArtist = OnlinePlaybackMatcher.normalizeForCompare(targetArtist)
        val hasConcreteTargetArtist = normTargetArtist.isNotEmpty() &&
            normTargetArtist !in UNKNOWN_ARTIST_TOKENS
        if (hasConcreteTargetArtist) {
            val normCandidateArtist = OnlinePlaybackMatcher.normalizeForCompare(candidateArtist)
            if (normCandidateArtist.isEmpty() || normCandidateArtist in UNKNOWN_ARTIST_TOKENS) {
                return false
            }
        }
        return OnlinePlaybackMatcher.isArtistMatched(targetArtist, candidateArtist)
    }

    private val UNKNOWN_ARTIST_TOKENS = setOf("未知歌手", "群星", "variousartists", "unknown")

    private fun calculateQQGtk(key: String): Long {
        if (key.isBlank()) return 5381L
        var hash = 5381L
        for (element in key) {
            hash += (hash shl 5) + element.code.toLong()
        }
        return hash and 0x7fffffffL
    }

    private fun buildQQMusicUUrlAndHeaders(): Pair<String, Map<String, String>> {
        val qqAccount = PlatformAccountManager.getAccount(OnlinePlatform.QQ)
        val rawCookie = qqAccount?.toCookieHeader().orEmpty().replace("\r", "").replace("\n", "")
        val cleanUin = qqAccount?.userId?.replace("^o0*".toRegex(), "").orEmpty()
        val authKey = qqAccount?.cookies?.get("qm_keyst")
            ?: qqAccount?.tokens?.get("key")
            ?: qqAccount?.cookies?.get("qqmusic_key")
            ?: qqAccount?.cookies?.get("psrf_musickey_id")
            ?: ""

        val params = mutableListOf<String>()
        if (authKey.isNotBlank()) params.add("g_tk=${calculateQQGtk(authKey)}")
        if (cleanUin.isNotBlank() && cleanUin != "0") params.add("uin=$cleanUin")
        val url = if (params.isNotEmpty()) {
            "https://u.y.qq.com/cgi-bin/musicu.fcg?${params.joinToString("&")}"
        } else {
            "https://u.y.qq.com/cgi-bin/musicu.fcg"
        }

        val headers = LinkedHashMap<String, String>(2)
        headers["Origin"] = "https://y.qq.com"
        if (rawCookie.isNotBlank()) {
            headers["Cookie"] = rawCookie
        }
        return url to headers
    }

    /**
     * 免登录兜底搜索（smartbox_new.fcg）：当 musicu.fcg 未登录或 Cookie 过期返回空列表时使用。
     * 返回 Triple(mid, title, artist)。
     */
    private suspend fun fetchQQSmartboxItems(query: String): List<Triple<String, String, String>> {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val url = "https://c.y.qq.com/splcloud/fcgi-bin/smartbox_new.fcg?key=$encoded&format=json"
        val raw = httpGet(url, referer = "https://y.qq.com/") ?: return emptyList()
        val root = parseJsonObjectSafe(raw) ?: return emptyList()
        val arr = root.optJSONObject("data")?.optJSONObject("song")?.optJSONArray("itemlist") ?: return emptyList()
        return buildList {
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val mid = item.optString("mid").trim()
                val name = item.optString("name").trim()
                val singer = item.optString("singer").trim()
                if (mid.isNotEmpty() && name.isNotEmpty()) {
                    add(Triple(mid, name, singer))
                }
            }
        }
    }

    /**
     * 在 QQ 音乐通过搜索歌名歌手获取歌词（第一优先级），严格要求歌名与歌手一致，不匹配绝不兜底返回错词。
     * 优先使用带 Cookie 的 musicu.fcg，若未登录/过期返回空列表则降级到免登录 smartbox_new.fcg。
     */
    private suspend fun searchQQLyric(title: String, artist: String): String? {
        val query = "$title $artist".trim()
        if (query.isEmpty()) return null
        return try {
            val payload = JSONObject().apply {
                put("comm", JSONObject().apply {
                    put("ct", "19")
                    put("cv", "1873")
                    put("uin", "0")
                })
                put("search", JSONObject().apply {
                    put("module", "music.search.SearchCgiService")
                    put("method", "DoSearchForQQMusicDesktop")
                    put("param", JSONObject().apply {
                        put("query", query)
                        put("search_type", 0)
                        put("num_per_page", 10)
                        put("page_num", 1)
                        put("highlight", 0)
                    })
                })
            }
            val (url, headers) = buildQQMusicUUrlAndHeaders()
            val raw = httpPost(
                urlString = url,
                body = payload.toString().toRequestBody(JSON_MEDIA_TYPE),
                referer = "https://y.qq.com/",
                extraHeaders = headers,
            )
            val root = raw?.let(::parseJsonObjectSafe)
            val searchObj = root?.optJSONObject("search")
            val searchCode = searchObj?.optInt("code", 0) ?: 0
            val feedbackUrl = searchObj?.optJSONObject("data")?.optJSONObject("meta")?.optString("feedbackURL").orEmpty()
                .ifEmpty { searchObj?.optString("feedbackURL").orEmpty() }
            if (searchCode == 2001 || searchCode == 1000 || feedbackUrl.contains("common_login", ignoreCase = true)) {
                PlatformAccountManager.reportCookieExpired(OnlinePlatform.QQ)
            }

            val listArr = searchObj
                ?.optJSONObject("data")
                ?.optJSONObject("body")
                ?.optJSONObject("song")
                ?.optJSONArray("list")
                ?: root?.optJSONObject("req")
                    ?.optJSONObject("data")
                    ?.optJSONObject("body")
                    ?.optJSONObject("song")
                    ?.optJSONArray("list")

            val matchedMids = mutableListOf<String>()
            if (listArr != null && listArr.length() > 0) {
                for (i in 0 until listArr.length()) {
                    val item = listArr.optJSONObject(i) ?: continue
                    val mid = item.optString("mid").ifBlank { item.optString("songmid") }.trim()
                    if (mid.isEmpty()) continue

                    val candTitle = item.optString("name")
                        .ifBlank { item.optString("title") }
                        .ifBlank { item.optString("songname") }
                    val singersArr = item.optJSONArray("singer")
                    val candArtist = buildString {
                        if (singersArr != null) {
                            for (j in 0 until singersArr.length()) {
                                val n = singersArr.optJSONObject(j)?.optString("name").orEmpty().trim()
                                if (n.isNotEmpty()) {
                                    if (isNotEmpty()) append(" / ")
                                    append(n)
                                }
                            }
                        }
                    }
                    if (isLyricCandidateMatched(title, artist, candTitle, candArtist)) {
                        matchedMids.add(mid)
                    }
                }
            } else {
                // musicu.fcg 无结果时降级到免登录 smartbox_new.fcg
                for ((mid, candTitle, candArtist) in fetchQQSmartboxItems(query)) {
                    if (isLyricCandidateMatched(title, artist, candTitle, candArtist)) {
                        matchedMids.add(mid)
                    }
                }
            }
            for (mid in matchedMids.take(3)) {
                val lrc = fetchQQLyric(mid)
                if (isUsableTimedLyric(lrc)) return lrc
            }
            null
        } catch (e: Exception) {
            AppLogger.w(TAG, "searchQQLyric failed for query=$query: ${e.message}")
            null
        }
    }

    /**
     * 从 QQ 音乐获取歌词（原文 + 翻译）
     */
    suspend fun fetchQQLyric(songMid: String): String? {
        if (songMid.isBlank()) return null
        return try {
            val url = "https://c.y.qq.com/lyric/fcgi-bin/fcg_query_lyric_new.fcg?songmid=$songMid&format=json&nobase64=1"
            val raw = httpGet(url, referer = "https://y.qq.com/") ?: return null
            val root = parseJsonObjectSafe(raw) ?: return null
            val lyric = unescapeLyric(root.optString("lyric"))
            val trans = unescapeLyric(root.optString("trans"))

            if (lyric.isBlank()) return null
            buildString {
                append(lyric.trim())
                if (trans.isNotBlank()) {
                    if (isNotEmpty() && !endsWith("\n")) append("\n")
                    append(trans.trim())
                }
            }
        } catch (e: Exception) {
            AppLogger.w(TAG, "fetchQQLyric failed for songMid=$songMid: ${e.message}")
            null
        }
    }

    /**
     * 从网易云 API 获取歌词（原文 + 翻译）
     */
    suspend fun fetchNeteaseLyric(songId: String): String? {
        val id = songId.filter { it.isDigit() }
        if (id.isEmpty()) return null
        return try {
            val url = "https://music.163.com/api/song/lyric?id=$id&lv=1&kv=1&tv=-1"
            val raw = httpGet(url, referer = "https://music.163.com/") ?: return null
            val root = parseJsonObjectSafe(raw) ?: return null
            val lrc = root.optJSONObject("lrc")?.optString("lyric").orEmpty()
            val tlyric = root.optJSONObject("tlyric")?.optString("lyric").orEmpty()

            if (lrc.isBlank()) return null
            buildString {
                append(lrc.trim())
                if (tlyric.isNotBlank()) {
                    if (isNotEmpty() && !endsWith("\n")) append("\n")
                    append(tlyric.trim())
                }
            }
        } catch (e: Exception) {
            AppLogger.w(TAG, "fetchNeteaseLyric failed for id=$id: ${e.message}")
            null
        }
    }

    /**
     * 在网易云通过搜索歌名歌手获取歌词（严格校验歌名与歌手一致，绝不回退到不匹配的首条结果）。
     * 使用 POST /api/cloudsearch/pc 并携带模拟 PC 客户端的静态访客 Cookie，避免 /api/search/get/web 返回加密串。
     */
    private suspend fun searchNeteaseLyric(title: String, artist: String): String? {
        val query = "$title $artist".trim()
        if (query.isEmpty()) return null
        return try {
            val formBody = FormBody.Builder()
                .add("s", query)
                .add("type", "1")
                .add("offset", "0")
                .add("limit", "10")
                .add("total", "true")
                .build()
            val raw = httpPost(
                urlString = "https://music.163.com/api/cloudsearch/pc",
                body = formBody,
                referer = "https://music.163.com/",
                extraHeaders = mapOf("Cookie" to NETEASE_DEFAULT_COOKIE),
            ) ?: return null
            val root = parseJsonObjectSafe(raw) ?: return null
            val songs = root.optJSONObject("result")?.optJSONArray("songs") ?: return null
            if (songs.length() == 0) return null

            val matchedIds = mutableListOf<Long>()
            for (i in 0 until songs.length()) {
                val s = songs.optJSONObject(i) ?: continue
                val id = s.optLong("id", 0L)
                if (id <= 0L) continue
                val candTitle = s.optString("name")
                val artistsArr = s.optJSONArray("ar") ?: s.optJSONArray("artists")
                val candArtist = buildString {
                    if (artistsArr != null) {
                        for (j in 0 until artistsArr.length()) {
                            val n = artistsArr.optJSONObject(j)?.optString("name").orEmpty().trim()
                            if (n.isNotEmpty()) {
                                if (isNotEmpty()) append(" / ")
                                append(n)
                            }
                        }
                    }
                }
                if (isLyricCandidateMatched(title, artist, candTitle, candArtist)) {
                    matchedIds.add(id)
                }
            }
            for (id in matchedIds.take(3)) {
                val lrc = fetchNeteaseLyric(id.toString())
                if (isUsableTimedLyric(lrc)) return lrc
            }
            null
        } catch (e: Exception) {
            AppLogger.w(TAG, "searchNeteaseLyric failed for query=$query: ${e.message}")
            null
        }
    }

    /**
     * 从酷我 API 获取歌词
     */
    suspend fun fetchKuwoLyric(songId: String): String? {
        val normalized = songId.removePrefix("MUSIC_").trim()
        if (normalized.isEmpty()) return null
        return try {
            val url = "https://m.kuwo.cn/newh5/singles/songinfoandlrc?musicId=$normalized&httpsStatus=1"
            val raw = httpGet(url, referer = "https://m.kuwo.cn/") ?: return null
            val root = parseJsonObjectSafe(raw) ?: return null
            val dataObj = root.optJSONObject("data") ?: root
            val lrcArr = dataObj.optJSONArray("lrclist") ?: return null

            val lines = mutableListOf<String>()
            for (i in 0 until lrcArr.length()) {
                val obj = lrcArr.optJSONObject(i) ?: continue
                val text = obj.optString("lineLyric").ifEmpty { obj.optString("line") }.trim()
                val seconds = obj.optDouble("time", -1.0)
                if (text.isNotEmpty() && seconds >= 0.0) {
                    val totalMs = (seconds * 1000.0).toLong()
                    val min = totalMs / 60000
                    val sec = (totalMs % 60000) / 1000
                    val ms = (totalMs % 1000) / 10
                    lines.add(String.format(Locale.ROOT, "[%02d:%02d.%02d]%s", min, sec, ms, text))
                }
            }
            if (lines.isEmpty()) null else lines.joinToString("\n")
        } catch (e: Exception) {
            AppLogger.w(TAG, "fetchKuwoLyric failed for id=$normalized: ${e.message}")
            null
        }
    }

    /**
     * 在酷我通过搜索歌名歌手获取歌词（严格校验歌名与歌手一致，绝不回退到不匹配的首条结果）
     */
    private suspend fun searchKuwoLyric(title: String, artist: String): String? {
        val query = "$title $artist".trim()
        if (query.isEmpty()) return null
        return try {
            val encoded = URLEncoder.encode(query, "UTF-8")
            val url = "http://search.kuwo.cn/r.s?client=kt&all=$encoded&ft=music&encoding=utf8&rformat=json&pcjson=1&itemset=web_2013&vipver=1&newver=1&mobi=1&pn=0&rn=10"
            val raw = httpGet(url, referer = "https://www.kuwo.cn/") ?: return null
            val root = parseJsonObjectSafe(raw) ?: return null
            val abslist = root.optJSONArray("abslist") ?: return null
            if (abslist.length() == 0) return null

            val matchedIds = mutableListOf<String>()
            for (i in 0 until abslist.length()) {
                val item = abslist.optJSONObject(i) ?: continue
                val musicId = item.optString("MUSICRID").trim()
                if (musicId.isEmpty()) continue
                val candTitle = item.optString("SONGNAME").ifBlank { item.optString("NAME") }
                val candArtist = item.optString("ARTIST")
                if (isLyricCandidateMatched(title, artist, candTitle, candArtist)) {
                    matchedIds.add(musicId)
                }
            }
            for (musicId in matchedIds.take(3)) {
                val lrc = fetchKuwoLyric(musicId)
                if (isUsableTimedLyric(lrc)) return lrc
            }
            null
        } catch (e: Exception) {
            AppLogger.w(TAG, "searchKuwoLyric failed for query=$query: ${e.message}")
            null
        }
    }

    /**
     * 在酷狗音乐通过搜索歌名歌手获取歌词（严格校验候选的 song 与 singer 一致）
     */
    private suspend fun searchKugouLyric(title: String, artist: String): String? {
        val query = "$title $artist".trim()
        if (query.isEmpty()) return null
        return try {
            val encoded = URLEncoder.encode(query, "UTF-8")
            val searchUrl = "https://krcs.kugou.com/search?ver=1&man=yes&client=mobi&keyword=$encoded&duration=&hash="
            val searchRaw = httpGet(searchUrl, referer = "https://www.kugou.com/") ?: return null
            val candidates = parseJsonObjectSafe(searchRaw)?.optJSONArray("candidates") ?: return null
            if (candidates.length() == 0) return null

            val matchedCandidates = mutableListOf<Pair<String, String>>()
            for (i in 0 until candidates.length()) {
                val cand = candidates.optJSONObject(i) ?: continue
                val id = cand.optString("id").trim()
                val accessKey = cand.optString("accesskey").trim()
                if (id.isEmpty() || accessKey.isEmpty()) continue
                val candTitle = cand.optString("song").trim()
                val candArtist = cand.optString("singer").trim()
                if (isLyricCandidateMatched(title, artist, candTitle, candArtist)) {
                    matchedCandidates.add(id to accessKey)
                }
            }
            for ((id, accessKey) in matchedCandidates.take(3)) {
                val decoded = fetchKugouLyricByKey(id, accessKey) ?: continue
                if (isUsableTimedLyric(decoded)) return decoded
            }
            null
        } catch (e: Exception) {
            AppLogger.w(TAG, "searchKugouLyric failed for query=$query: ${e.message}")
            null
        }
    }

    private suspend fun fetchKugouLyricByKey(id: String, accessKey: String): String? {
        if (id.isBlank() || accessKey.isBlank()) return null
        return runCatching {
            val dlUrl = "https://lyrics.kugou.com/download?ver=1&client=pc&id=$id&accesskey=$accessKey&fmt=lrc&charset=utf8"
            val dlRaw = httpGet(dlUrl, referer = "https://www.kugou.com/") ?: return null
            val encodedContent = parseJsonObjectSafe(dlRaw)?.optString("content").orEmpty().trim()
            if (encodedContent.isEmpty()) return null
            String(Base64.decode(encodedContent, Base64.DEFAULT), Charsets.UTF_8).trim()
        }.getOrNull()
    }

    private suspend fun searchQQManualCandidates(query: String): List<ManualLyricCandidate> = runCatching {
        val payload = JSONObject().apply {
            put("comm", JSONObject().apply {
                put("ct", "19")
                put("cv", "1873")
                put("uin", "0")
            })
            put("search", JSONObject().apply {
                put("module", "music.search.SearchCgiService")
                put("method", "DoSearchForQQMusicDesktop")
                put("param", JSONObject().apply {
                    put("query", query)
                    put("search_type", 0)
                    put("num_per_page", 12)
                    put("page_num", 1)
                    put("highlight", 0)
                })
            })
        }
        val (url, headers) = buildQQMusicUUrlAndHeaders()
        val raw = httpPost(
            urlString = url,
            body = payload.toString().toRequestBody(JSON_MEDIA_TYPE),
            referer = "https://y.qq.com/",
            extraHeaders = headers,
        )
        val root = raw?.let(::parseJsonObjectSafe)
        val searchObj = root?.optJSONObject("search")
        val searchCode = searchObj?.optInt("code", 0) ?: 0
        val feedbackUrl = searchObj?.optJSONObject("data")?.optJSONObject("meta")?.optString("feedbackURL").orEmpty()
            .ifEmpty { searchObj?.optString("feedbackURL").orEmpty() }
        if (searchCode == 2001 || searchCode == 1000 || feedbackUrl.contains("common_login", ignoreCase = true)) {
            PlatformAccountManager.reportCookieExpired(OnlinePlatform.QQ)
        }

        val listArr = searchObj
            ?.optJSONObject("data")
            ?.optJSONObject("body")
            ?.optJSONObject("song")
            ?.optJSONArray("list")
            ?: root?.optJSONObject("req")
                ?.optJSONObject("data")
                ?.optJSONObject("body")
                ?.optJSONObject("song")
                ?.optJSONArray("list")

        if (listArr != null && listArr.length() > 0) {
            buildList {
                for (i in 0 until listArr.length()) {
                    val item = listArr.optJSONObject(i) ?: continue
                    val mid = item.optString("mid").ifBlank { item.optString("songmid") }.trim()
                    if (mid.isEmpty()) continue
                    val title = item.optString("name").ifBlank { item.optString("songname") }.trim()
                    if (title.isEmpty()) continue
                    val singers = item.optJSONArray("singer")
                    val artist = buildString {
                        if (singers != null) {
                            for (j in 0 until singers.length()) {
                                val n = singers.optJSONObject(j)?.optString("name").orEmpty().trim()
                                if (n.isNotEmpty()) {
                                    if (isNotEmpty()) append(" / ")
                                    append(n)
                                }
                            }
                        }
                    }
                    val album = item.optJSONObject("album")?.optString("name").orEmpty()
                        .ifBlank { item.optString("albumname") }
                        .trim()
                    add(ManualLyricCandidate("qq", "QQ音乐", mid, title, artist, album))
                }
            }
        } else {
            fetchQQSmartboxItems(query).map { (mid, title, artist) ->
                ManualLyricCandidate("qq", "QQ音乐", mid, title, artist, "")
            }
        }
    }.getOrDefault(emptyList())

    private suspend fun searchNeteaseManualCandidates(query: String): List<ManualLyricCandidate> = runCatching {
        val formBody = FormBody.Builder()
            .add("s", query)
            .add("type", "1")
            .add("offset", "0")
            .add("limit", "12")
            .add("total", "true")
            .build()
        val raw = httpPost(
            urlString = "https://music.163.com/api/cloudsearch/pc",
            body = formBody,
            referer = "https://music.163.com/",
            extraHeaders = mapOf("Cookie" to NETEASE_DEFAULT_COOKIE),
        ) ?: return emptyList()
        val songs = parseJsonObjectSafe(raw)
            ?.optJSONObject("result")
            ?.optJSONArray("songs")
            ?: return emptyList()
        buildList {
            for (i in 0 until songs.length()) {
                val item = songs.optJSONObject(i) ?: continue
                val id = item.optLong("id", 0L)
                if (id <= 0L) continue
                val title = item.optString("name").trim()
                if (title.isEmpty()) continue
                val artistsArr = item.optJSONArray("ar") ?: item.optJSONArray("artists")
                val artist = buildString {
                    if (artistsArr != null) {
                        for (j in 0 until artistsArr.length()) {
                            val n = artistsArr.optJSONObject(j)?.optString("name").orEmpty().trim()
                            if (n.isNotEmpty()) {
                                if (isNotEmpty()) append(" / ")
                                append(n)
                            }
                        }
                    }
                }
                val album = (item.optJSONObject("al") ?: item.optJSONObject("album"))
                    ?.optString("name").orEmpty().trim()
                add(ManualLyricCandidate("netease", "网易云", id.toString(), title, artist, album))
            }
        }
    }.getOrDefault(emptyList())

    private suspend fun searchKuwoManualCandidates(query: String): List<ManualLyricCandidate> = runCatching {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val url = "http://search.kuwo.cn/r.s?client=kt&all=$encoded&ft=music&encoding=utf8&rformat=json&pcjson=1&itemset=web_2013&vipver=1&newver=1&mobi=1&pn=0&rn=12"
        val raw = httpGet(url, referer = "https://www.kuwo.cn/") ?: return emptyList()
        val abslist = parseJsonObjectSafe(raw)?.optJSONArray("abslist") ?: return emptyList()
        buildList {
            for (i in 0 until abslist.length()) {
                val item = abslist.optJSONObject(i) ?: continue
                val musicId = item.optString("MUSICRID").trim()
                if (musicId.isEmpty()) continue
                val title = item.optString("SONGNAME").ifBlank { item.optString("NAME") }.trim()
                if (title.isEmpty()) continue
                val artist = item.optString("ARTIST").trim()
                val album = item.optString("ALBUM").trim()
                add(ManualLyricCandidate("kuwo", "酷我", musicId, title, artist, album))
            }
        }
    }.getOrDefault(emptyList())

    private suspend fun searchKugouManualCandidates(query: String): List<ManualLyricCandidate> = runCatching {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val searchUrl = "https://krcs.kugou.com/search?ver=1&man=yes&client=mobi&keyword=$encoded&duration=&hash="
        val searchRaw = httpGet(searchUrl, referer = "https://www.kugou.com/") ?: return emptyList()
        val candidates = parseJsonObjectSafe(searchRaw)?.optJSONArray("candidates") ?: return emptyList()
        buildList {
            for (i in 0 until candidates.length()) {
                val cand = candidates.optJSONObject(i) ?: continue
                val id = cand.optString("id").trim()
                val accessKey = cand.optString("accesskey").trim()
                if (id.isEmpty() || accessKey.isEmpty()) continue
                val title = cand.optString("song").trim()
                if (title.isEmpty()) continue
                val artist = cand.optString("singer").trim()
                add(ManualLyricCandidate("kugou", "酷狗", id, title, artist, "", accessKey))
            }
        }
    }.getOrDefault(emptyList())

    private val LRC_TIMESTAMP_REGEX = Regex("\\[\\d{1,3}:\\d{2}(?:[.:]\\d{1,3})?]")
    private val INVALID_LYRIC_PLACEHOLDERS = listOf(
        "纯音乐，请欣赏",
        "纯音乐,请欣赏",
        "此歌曲为没有填词的纯音乐",
        "暂无歌词",
        "没有歌词",
    )

    /**
     * 校验抓取到的 LRC 文本是否为可用的有效时间轴歌词：
     * 避免网易云等平台返回无时间戳纯文本、仅 1 行歌名/制作人信息或纯音乐占位词时提前截断其他平台并污染缓存。
     */
    internal fun isUsableTimedLyric(raw: String?): Boolean {
        if (raw.isNullOrBlank()) return false
        var timedContentLines = 0
        for (line in raw.lineSequence()) {
            if (!LRC_TIMESTAMP_REGEX.containsMatchIn(line)) continue
            val content = LRC_TIMESTAMP_REGEX.replace(line, "").trim()
            if (content.isEmpty()) continue
            if (INVALID_LYRIC_PLACEHOLDERS.any { content.contains(it, ignoreCase = true) }) {
                continue
            }
            timedContentLines++
            if (timedContentLines >= 3) return true
        }
        return false
    }

    private fun parseJsonObjectSafe(raw: String): JSONObject? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val start = trimmed.indexOf('{')
        val end = trimmed.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        val jsonSlice = trimmed.substring(start, end + 1)
        return runCatching { JSONObject(jsonSlice) }
            .getOrElse { runCatching { JSONObject(jsonSlice.replace('\'', '"')) }.getOrNull() }
    }

    private fun unescapeLyric(str: String): String {
        if (str.isEmpty()) return ""
        return str.replace("&#58;", ":")
            .replace("&#10;", "\n")
            .replace("&#13;", "\r")
            .replace("&#32;", " ")
            .replace("&#46;", ".")
            .replace("&#40;", "(")
            .replace("&#41;", ")")
            .replace("&apos;", "'")
            .replace("&quot;", "\"")
            .replace("&amp;", "&")
    }

    private suspend fun httpGet(
        urlString: String,
        referer: String,
        extraHeaders: Map<String, String> = emptyMap(),
    ): String? {
        val request = try {
            Request.Builder()
                .url(urlString)
                .get()
                .header("User-Agent", USER_AGENT)
                .header("Referer", referer)
                .header("Accept", "*/*")
                .apply {
                    extraHeaders.forEach { (k, v) -> header(k, v) }
                }
                .build()
        } catch (_: Throwable) {
            return null
        }
        return executeRequest(request)
    }

    private suspend fun httpPost(
        urlString: String,
        body: RequestBody,
        referer: String,
        extraHeaders: Map<String, String> = emptyMap(),
    ): String? {
        val request = try {
            Request.Builder()
                .url(urlString)
                .post(body)
                .header("User-Agent", USER_AGENT)
                .header("Referer", referer)
                .header("Accept", "*/*")
                .apply {
                    extraHeaders.forEach { (k, v) -> header(k, v) }
                }
                .build()
        } catch (_: Throwable) {
            return null
        }
        return executeRequest(request)
    }

    private suspend fun executeRequest(request: Request): String? =
        suspendCancellableCoroutine { cont ->
            val call = httpClient.newCall(request)
            cont.invokeOnCancellation {
                runCatching { call.cancel() }
            }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) cont.resume(null)
                }

                override fun onResponse(call: Call, response: Response) {
                    val text = try {
                        response.use { resp ->
                            if (resp.isSuccessful) resp.body?.string() else null
                        }
                    } catch (_: Throwable) {
                        null
                    }
                    if (cont.isActive) cont.resume(text)
                }
            })
        }
}
