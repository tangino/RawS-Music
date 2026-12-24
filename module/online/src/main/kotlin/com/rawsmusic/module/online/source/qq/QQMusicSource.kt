package com.rawsmusic.module.online.source.qq

import com.rawsmusic.module.online.model.OnlineLeaderboard
import com.rawsmusic.module.online.model.OnlinePlatform
import com.rawsmusic.module.online.model.OnlinePlaylist
import com.rawsmusic.module.online.model.OnlinePlaylistSort
import com.rawsmusic.module.online.model.OnlinePlaylistTag
import com.rawsmusic.module.online.model.OnlineSongItem
import com.rawsmusic.module.online.source.OnlinePlatformSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import java.util.regex.Pattern

/**
 * QQ 音乐音源实现类
 */
class QQMusicSource(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build(),
    private var cookieProvider: (() -> String)? = null
) : OnlinePlatformSource {

    override val platform: OnlinePlatform = OnlinePlatform.QQ

    private val userAgent = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"

    fun setCookieProvider(provider: () -> String) {
        this.cookieProvider = provider
    }

    /**
     * 计算 QQ 音乐鉴权网关所需的 g_tk 防篡改哈希令牌
     */
    private fun calculateGtk(key: String): Long {
        if (key.isBlank()) return 5381L
        var hash = 5381L
        for (element in key) {
            hash += (hash shl 5) + element.code.toLong()
        }
        return hash and 0x7fffffffL
    }

    /**
     * 向 QQ 音乐 musicu.fcg 发送通用网关请求
     */
    private suspend fun postMusicU(
        payload: JSONObject,
        uin: String = "",
        authKey: String = ""
    ): JSONObject = withContext(Dispatchers.IO) {
        val mediaType = "application/json; charset=utf-8".toMediaType()
        val body = payload.toString().toRequestBody(mediaType)

        val qqAccount = com.rawsmusic.module.online.auth.PlatformAccountManager.getAccount(OnlinePlatform.QQ)
        val rawCookie = cookieProvider?.invoke()?.takeIf { it.isNotBlank() }
            ?: qqAccount?.toCookieHeader().orEmpty()

        val cleanUin = uin.ifBlank {
            qqAccount?.userId?.replace("^o0*".toRegex(), "")
                ?: Regex("""(?:uin|p_uin|login_uin)=(?:o0*)?(\d+)""").find(rawCookie)?.groupValues?.get(1).orEmpty()
        }

        val effectiveAuthKey = authKey.ifBlank {
            qqAccount?.cookies?.get("qm_keyst")
                ?: qqAccount?.tokens?.get("key")
                ?: qqAccount?.cookies?.get("qqmusic_key")
                ?: qqAccount?.cookies?.get("psrf_musickey_id")
                ?: Regex("""(?:qm_keyst|qqmusic_key|authst)=([^;]+)""").find(rawCookie)?.groupValues?.get(1).orEmpty()
        }

        val urlBuilder = StringBuilder("https://u.y.qq.com/cgi-bin/musicu.fcg")
        val queryParams = mutableListOf<String>()
        if (effectiveAuthKey.isNotBlank()) {
            queryParams.add("g_tk=${calculateGtk(effectiveAuthKey)}")
        }
        if (cleanUin.isNotBlank() && cleanUin != "0") {
            queryParams.add("uin=$cleanUin")
        }
        if (queryParams.isNotEmpty()) {
            urlBuilder.append("?").append(queryParams.joinToString("&"))
        }

        val requestBuilder = Request.Builder()
            .url(urlBuilder.toString())
            .header("User-Agent", userAgent)
            .header("Referer", "https://y.qq.com/")
            .header("Origin", "https://y.qq.com")

        if (rawCookie.isNotBlank()) {
            val cleanCookie = rawCookie.replace("\r", "").replace("\n", "")
            requestBuilder.header("Cookie", cleanCookie)
        }

        val request = requestBuilder.post(body).build()
        val bodyStr = client.newCall(request).execute().use { response ->
            response.body?.string() ?: throw IllegalStateException("QQ 音乐网络响应为空")
        }
        JSONObject(bodyStr)
    }

    private fun parseQQIsVip(songObj: JSONObject): Boolean {
        val payObj = songObj.optJSONObject("pay")
        val payPlay = payObj?.optInt("pay_play", 0) ?: songObj.optInt("pay_play", songObj.optInt("payplay", 0))
        val payMonth = payObj?.optInt("pay_month", 0) ?: songObj.optInt("pay_month", 0)
        val fee = songObj.optInt("fee", 0)
        val isVip = songObj.optInt("isvip", songObj.optInt("is_vip", 0))
        return payPlay != 0 || payMonth != 0 || fee == 1 || isVip == 1
    }

    private fun formatQQImg(url: String): String {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return ""
        if (trimmed.startsWith("//")) return "https:$trimmed"
        if (trimmed.startsWith("http://")) return "https://${trimmed.removePrefix("http://")}"
        return trimmed
    }

    private fun isValidQQMid(mid: String?): Boolean {
        val m = mid?.trim().orEmpty()
        return m.isNotEmpty() && m != "0" && m != "空" && m != "00000000000000" && !m.all { it == '0' }
    }

    /**
     * 统一构建 QQ 音乐单曲官方高清封面 URL：
     * 1. 显式非占位 `cover` / `pic` / `image` 字段；
     * 2. 专辑 `albumMid` / `pmid` -> `T002R500x500M000`；
     * 3. 非专辑单曲 `vs` 封面标识 (`vs[0]` / `vs[1]`) -> `T062R500x500M000`；
     * 4. 首位歌手 `mid` / `pmid` -> `T001R500x500M000`。
     */
    private fun buildQQSongCoverUrl(
        songObj: JSONObject,
        albumObj: JSONObject? = songObj.optJSONObject("album"),
        singerArr: JSONArray? = songObj.optJSONArray("singer"),
    ): String {
        val direct = formatQQImg(
            songObj.optString("cover")
                .ifEmpty { songObj.optString("pic") }
                .ifEmpty { songObj.optString("image") }
        )
        if (direct.isNotEmpty() &&
            !direct.lowercase().contains("m00000000000000") &&
            !direct.lowercase().endsWith("m000.jpg")
        ) {
            return direct
        }

        val albumMid = listOfNotNull(
            albumObj?.optString("mid"),
            albumObj?.optString("pmid"),
            albumObj?.optString("albumMid"),
            songObj.optString("albumMid"),
            songObj.optString("albummid"),
        ).firstOrNull(::isValidQQMid)
        if (albumMid != null) {
            return "https://y.gtimg.cn/music/photo_new/T002R500x500M000$albumMid.jpg"
        }

        val vsArr = songObj.optJSONArray("vs")
        if (vsArr != null) {
            for (idx in 0 until minOf(vsArr.length(), 3)) {
                val vsMid = vsArr.optString(idx).trim()
                if (isValidQQMid(vsMid)) {
                    return "https://y.gtimg.cn/music/photo_new/T062R500x500M000$vsMid.jpg"
                }
            }
        }

        if (singerArr != null && singerArr.length() > 0) {
            val firstSinger = singerArr.optJSONObject(0)
            val singerMid = listOfNotNull(
                firstSinger?.optString("mid"),
                firstSinger?.optString("pmid"),
                firstSinger?.optString("singer_mid"),
            ).firstOrNull(::isValidQQMid)
            if (singerMid != null) {
                return "https://y.gtimg.cn/music/photo_new/T001R500x500M000$singerMid.jpg"
            }
        }
        return ""
    }

    /**
     * 按 QQ 音乐原始 `songMid` 精确查询单曲详情与官方封面（`music.pf_song_detail_svr.get_song_detail_yqq`），
     * 确保已知为 QQ 平台的曲目 100% 获取 QQ 官方标签与 `y.gtimg.cn` 封面，绝不跨平台串图。
     */
    suspend fun getSongDetailByMid(songMid: String): OnlineSongItem? = withContext(Dispatchers.IO) {
        val cleanMid = songMid.trim()
        if (cleanMid.isEmpty()) return@withContext null
        runCatching {
            val isNumericId = cleanMid.all { it.isDigit() }
            val payload = JSONObject().apply {
                put("comm", JSONObject().apply {
                    put("ct", 24)
                    put("cv", 0)
                })
                put("req", JSONObject().apply {
                    put("module", "music.pf_song_detail_svr")
                    put("method", "get_song_detail_yqq")
                    put("param", JSONObject().apply {
                        put("song_type", 0)
                        if (isNumericId) {
                            put("song_id", cleanMid.toLong())
                        } else {
                            put("song_mid", cleanMid)
                        }
                    })
                })
            }
            val root = postMusicU(payload)
            val track = root.optJSONObject("req")
                ?.optJSONObject("data")
                ?.optJSONObject("track_info")
                ?: return@withContext null
            val resolvedMid = track.optString("mid").ifEmpty { cleanMid }
            val title = decodeHtmlEntities(track.optString("name").ifEmpty { track.optString("title") })
            if (title.isBlank()) return@withContext null
            val singerArr = track.optJSONArray("singer")
            val singers = mutableListOf<String>()
            if (singerArr != null) {
                for (i in 0 until singerArr.length()) {
                    val sName = singerArr.optJSONObject(i)?.optString("name")?.trim().orEmpty()
                    if (sName.isNotEmpty()) singers.add(decodeHtmlEntities(sName))
                }
            }
            val albumObj = track.optJSONObject("album")
            val albumName = decodeHtmlEntities(albumObj?.optString("name").orEmpty())
            val albumMid = albumObj?.optString("mid")?.takeIf(::isValidQQMid)
            val coverUrl = buildQQSongCoverUrl(track, albumObj, singerArr)
            OnlineSongItem(
                id = resolvedMid,
                platform = OnlinePlatform.QQ,
                title = title,
                artist = if (singers.isNotEmpty()) singers.joinToString(", ") else "未知歌手",
                album = albumName.ifEmpty { "单曲" },
                albumId = albumMid,
                durationMs = track.optLong("interval", 0L) * 1000L,
                coverUrl = coverUrl.ifEmpty { null },
                isVip = parseQQIsVip(track),
            )
        }.getOrNull()
    }

    @Volatile
    private var dynamicTags: List<OnlinePlaylistTag>? = null

    private fun decodeHtmlEntities(raw: String): String {
        if (raw.isEmpty() || !raw.contains('&')) return raw
        return raw
            .replace("&#38;", "&")
            .replace("&amp;", "&")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&apos;", "'")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
    }

    companion object {
        const val SORT_RECOMMEND = "5"
        const val SORT_LATEST = "2"

        /**
         * QQ 音乐乐馆-歌单排序选项（对应 QTMusic `MusicHallSongListCategoryTagJsonResponse` 与
         * `3g_get_diss_by_tag` 的 sortId 语义：5=推荐、2=最新）。
         */
        val DEFAULT_SORTS = listOf(
            OnlinePlaylistSort(SORT_RECOMMEND, "推荐"),
            OnlinePlaylistSort(SORT_LATEST, "最新"),
        )

        /**
         * QQ 音乐歌单全量官方分类标签预设（与 QTMusic `3g_get_diss_tag_conf` / `fcg_get_diss_tag_conf.fcg`
         * 返回的 6 大分组、65 项真实 categoryId 严格一致，网络异常时兜底使用）。
         */
        private val PRESET_TAGS = listOf(
            OnlinePlaylistTag("10000000", "全部", "热门", DEFAULT_SORTS),
            // 语种 (9 项)
            OnlinePlaylistTag("165", "国语", "语种", DEFAULT_SORTS),
            OnlinePlaylistTag("167", "英语", "语种", DEFAULT_SORTS),
            OnlinePlaylistTag("168", "韩语", "语种", DEFAULT_SORTS),
            OnlinePlaylistTag("166", "粤语", "语种", DEFAULT_SORTS),
            OnlinePlaylistTag("169", "日语", "语种", DEFAULT_SORTS),
            OnlinePlaylistTag("170", "小语种", "语种", DEFAULT_SORTS),
            OnlinePlaylistTag("203", "闽南语", "语种", DEFAULT_SORTS),
            OnlinePlaylistTag("204", "法语", "语种", DEFAULT_SORTS),
            OnlinePlaylistTag("205", "拉丁语", "语种", DEFAULT_SORTS),
            // 流派 (16 项)
            OnlinePlaylistTag("6", "流行", "流派", DEFAULT_SORTS),
            OnlinePlaylistTag("15", "轻音乐", "流派", DEFAULT_SORTS),
            OnlinePlaylistTag("11", "摇滚", "流派", DEFAULT_SORTS),
            OnlinePlaylistTag("28", "民谣", "流派", DEFAULT_SORTS),
            OnlinePlaylistTag("8", "R&B", "流派", DEFAULT_SORTS),
            OnlinePlaylistTag("153", "嘻哈", "流派", DEFAULT_SORTS),
            OnlinePlaylistTag("24", "电子", "流派", DEFAULT_SORTS),
            OnlinePlaylistTag("27", "古典", "流派", DEFAULT_SORTS),
            OnlinePlaylistTag("18", "乡村", "流派", DEFAULT_SORTS),
            OnlinePlaylistTag("22", "蓝调", "流派", DEFAULT_SORTS),
            OnlinePlaylistTag("21", "爵士", "流派", DEFAULT_SORTS),
            OnlinePlaylistTag("164", "新世纪", "流派", DEFAULT_SORTS),
            OnlinePlaylistTag("25", "拉丁", "流派", DEFAULT_SORTS),
            OnlinePlaylistTag("218", "后摇", "流派", DEFAULT_SORTS),
            OnlinePlaylistTag("219", "中国传统", "流派", DEFAULT_SORTS),
            OnlinePlaylistTag("220", "世界音乐", "流派", DEFAULT_SORTS),
            // 主题 (17 项)
            OnlinePlaylistTag("39", "ACG", "主题", DEFAULT_SORTS),
            OnlinePlaylistTag("136", "经典", "主题", DEFAULT_SORTS),
            OnlinePlaylistTag("146", "网络歌曲", "主题", DEFAULT_SORTS),
            OnlinePlaylistTag("133", "影视", "主题", DEFAULT_SORTS),
            OnlinePlaylistTag("141", "KTV热歌", "主题", DEFAULT_SORTS),
            OnlinePlaylistTag("131", "儿歌", "主题", DEFAULT_SORTS),
            OnlinePlaylistTag("145", "中国风", "主题", DEFAULT_SORTS),
            OnlinePlaylistTag("194", "古风", "主题", DEFAULT_SORTS),
            OnlinePlaylistTag("148", "情歌", "主题", DEFAULT_SORTS),
            OnlinePlaylistTag("196", "城市", "主题", DEFAULT_SORTS),
            OnlinePlaylistTag("197", "现场音乐", "主题", DEFAULT_SORTS),
            OnlinePlaylistTag("199", "背景音乐", "主题", DEFAULT_SORTS),
            OnlinePlaylistTag("200", "佛教音乐", "主题", DEFAULT_SORTS),
            OnlinePlaylistTag("201", "UP主", "主题", DEFAULT_SORTS),
            OnlinePlaylistTag("202", "乐器", "主题", DEFAULT_SORTS),
            OnlinePlaylistTag("226", "MC喊麦", "主题", DEFAULT_SORTS),
            OnlinePlaylistTag("14", "DJ", "主题", DEFAULT_SORTS),
            // 心情 (9 项)
            OnlinePlaylistTag("52", "伤感", "心情", DEFAULT_SORTS),
            OnlinePlaylistTag("122", "安静", "心情", DEFAULT_SORTS),
            OnlinePlaylistTag("117", "快乐", "心情", DEFAULT_SORTS),
            OnlinePlaylistTag("116", "治愈", "心情", DEFAULT_SORTS),
            OnlinePlaylistTag("125", "励志", "心情", DEFAULT_SORTS),
            OnlinePlaylistTag("59", "甜蜜", "心情", DEFAULT_SORTS),
            OnlinePlaylistTag("55", "寂寞", "心情", DEFAULT_SORTS),
            OnlinePlaylistTag("126", "宣泄", "心情", DEFAULT_SORTS),
            OnlinePlaylistTag("68", "思念", "心情", DEFAULT_SORTS),
            // 场景 (13 项)
            OnlinePlaylistTag("78", "睡前", "场景", DEFAULT_SORTS),
            OnlinePlaylistTag("102", "夜店", "场景", DEFAULT_SORTS),
            OnlinePlaylistTag("101", "学习", "场景", DEFAULT_SORTS),
            OnlinePlaylistTag("99", "运动", "场景", DEFAULT_SORTS),
            OnlinePlaylistTag("85", "开车", "场景", DEFAULT_SORTS),
            OnlinePlaylistTag("76", "约会", "场景", DEFAULT_SORTS),
            OnlinePlaylistTag("94", "工作", "场景", DEFAULT_SORTS),
            OnlinePlaylistTag("81", "旅行", "场景", DEFAULT_SORTS),
            OnlinePlaylistTag("103", "派对", "场景", DEFAULT_SORTS),
            OnlinePlaylistTag("222", "婚礼", "场景", DEFAULT_SORTS),
            OnlinePlaylistTag("223", "咖啡馆", "场景", DEFAULT_SORTS),
            OnlinePlaylistTag("224", "跳舞", "场景", DEFAULT_SORTS),
            OnlinePlaylistTag("16", "校园", "场景", DEFAULT_SORTS),
        )
    }

    override suspend fun getTags(): List<OnlinePlaylistTag> = withContext(Dispatchers.IO) {
        dynamicTags?.let { return@withContext it }
        try {
            val url = "https://c.y.qq.com/splcloud/fcgi-bin/fcg_get_diss_tag_conf.fcg?format=json&inCharset=utf8&outCharset=utf-8"
            val request = Request.Builder()
                .url(url)
                .header("User-Agent", userAgent)
                .header("Referer", "https://y.qq.com/")
                .header("Host", "c.y.qq.com")
                .get()
                .build()
            val bodyStr = client.newCall(request).execute().use { it.body?.string() }
            if (!bodyStr.isNullOrBlank()) {
                val root = JSONObject(bodyStr)
                val categories = root.optJSONObject("data")?.optJSONArray("categories")
                if (categories != null && categories.length() > 0) {
                    val list = mutableListOf<OnlinePlaylistTag>()
                    list.add(OnlinePlaylistTag("10000000", "全部", "热门", DEFAULT_SORTS))
                    for (i in 0 until categories.length()) {
                        val groupObj = categories.optJSONObject(i) ?: continue
                        val groupName = decodeHtmlEntities(groupObj.optString("categoryGroupName").trim())
                        if (groupName.isEmpty()) continue
                        val items = groupObj.optJSONArray("items") ?: continue
                        for (j in 0 until items.length()) {
                            val item = items.optJSONObject(j) ?: continue
                            val cidInt = item.optInt("categoryId", -1)
                            val cid = cidInt.toString()
                            val usable = item.optInt("usable", 1)
                            val cname = decodeHtmlEntities(item.optString("categoryName").trim())
                            // 对齐 QTMusic `MusicHallSongListCategoryTagJsonResponse`：跳过不可用项（10000000 已置顶）
                            if (cname.isEmpty() || cidInt <= 0 || cid == "10000000" || usable == 0) continue
                            if (list.none { it.id == cid }) {
                                list.add(OnlinePlaylistTag(cid, cname, groupName, DEFAULT_SORTS))
                            }
                        }
                    }
                    if (list.size > 1) {
                        dynamicTags = list
                        return@withContext list
                    }
                }
            }
        } catch (_: Exception) {
            // 忽略网络异常，降级到完整官方预设兜底
        }
        PRESET_TAGS
    }

    override suspend fun getPlaylists(tagId: String, page: Int, pageSize: Int): List<OnlinePlaylist> =
        getPlaylists(tagId, page, pageSize, SORT_RECOMMEND)

    override suspend fun getPlaylists(
        tagId: String,
        page: Int,
        pageSize: Int,
        sortId: String,
    ): List<OnlinePlaylist> = withContext(Dispatchers.IO) {
        val normalizedTag = tagId.trim()
        val categoryId = when {
            normalizedTag.isEmpty() || normalizedTag == "全部" || normalizedTag == "10000000" || normalizedTag == "0" -> 10000000
            normalizedTag.toIntOrNull() != null -> normalizedTag.toInt()
            // 常见别名友好兼容
            normalizedTag == "华语" -> 165
            normalizedTag == "欧美" -> 167
            normalizedTag == "嘻哈" -> 153
            normalizedTag == "说唱" -> 153
            normalizedTag == "流行" -> 6
            normalizedTag == "摇滚" -> 11
            normalizedTag == "民谣" -> 28
            normalizedTag == "电子" -> 24
            normalizedTag == "ACG" -> 39
            normalizedTag == "古风" -> 194
            normalizedTag == "中国风" -> 145
            normalizedTag == "影视原声" -> 133
            else -> {
                val allTags = dynamicTags ?: PRESET_TAGS
                allTags.firstOrNull { it.name.equals(normalizedTag, ignoreCase = true) || it.id == normalizedTag }?.id?.toIntOrNull()
                    ?: 10000000
            }
        }
        val effectiveSortId = sortId.trim().toIntOrNull()?.takeIf { it > 0 } ?: SORT_RECOMMEND.toInt()
        val sin = (page - 1) * pageSize
        val ein = sin + pageSize - 1

        val url = "https://c.y.qq.com/splcloud/fcgi-bin/fcg_get_diss_by_tag.fcg" +
                "?picmid=1&g_tk=5381&loginUin=0&hostUin=0&format=json&inCharset=utf8&outCharset=utf-8" +
                "&notice=0&platform=yqq.json&needNewCode=0" +
                "&categoryId=$categoryId&sortId=$effectiveSortId&sin=$sin&ein=$ein"

        val request = Request.Builder()
            .url(url)
            .header("User-Agent", userAgent)
            .header("Referer", "https://y.qq.com/")
            .header("Host", "c.y.qq.com")
            .get()
            .build()

        val bodyStr = client.newCall(request).execute().use { it.body?.string() } ?: return@withContext emptyList()
        val root = JSONObject(bodyStr)
        val dataObj = root.optJSONObject("data") ?: return@withContext emptyList()
        val listArr = dataObj.optJSONArray("list") ?: JSONArray()
        val result = mutableListOf<OnlinePlaylist>()

        for (i in 0 until listArr.length()) {
            val item = listArr.optJSONObject(i) ?: continue
            val dissid = item.optString("dissid")
            if (dissid.isBlank()) continue
            val dissname = decodeHtmlEntities(item.optString("dissname"))
            val imgurl = formatQQImg(item.optString("imgurl").ifEmpty { item.optString("cover").ifEmpty { item.optString("pic") } })
            val listennum = item.optLong("listennum")
            val creatorObj = item.optJSONObject("creator")
            val creatorName = creatorObj?.optString("name")?.let(::decodeHtmlEntities)
            val creatorAvatar = creatorObj?.optString("avatarUrl")?.let(::formatQQImg)
            val songNum = item.optInt("song_count")
            val intro = decodeHtmlEntities(item.optString("introduction"))

            result.add(
                OnlinePlaylist(
                    id = dissid,
                    platform = OnlinePlatform.QQ,
                    title = dissname,
                    coverUrl = imgurl,
                    playCount = listennum,
                    trackCount = songNum,
                    creatorName = creatorName,
                    creatorAvatarUrl = creatorAvatar,
                    description = intro
                )
            )
        }
        result
    }

    override suspend fun getLeaderboards(): List<OnlineLeaderboard> = withContext(Dispatchers.IO) {
        val payload = JSONObject().apply {
            val req = JSONObject().apply {
                put("module", "musicToplist.ToplistInfoServer")
                put("method", "GetAll")
                put("param", JSONObject())
            }
            put("req_0", req)
        }

        val root = postMusicU(payload)
        val req0 = root.optJSONObject("req_0") ?: return@withContext emptyList()
        val dataObj = req0.optJSONObject("data") ?: return@withContext emptyList()
        val groupArr = dataObj.optJSONArray("group") ?: JSONArray()
        val result = mutableListOf<OnlineLeaderboard>()

        for (i in 0 until groupArr.length()) {
            val group = groupArr.optJSONObject(i) ?: continue
            val toplistArr = group.optJSONArray("toplist") ?: continue
            for (j in 0 until toplistArr.length()) {
                val item = toplistArr.optJSONObject(j) ?: continue
                val topId = item.optInt("topId").toString()
                val title = item.optString("title")
                val picUrl = item.optString("headPicUrl").ifEmpty { item.optString("frontPicUrl") }
                val update = item.optString("updateTime").ifEmpty { item.optString("period") }
                val songArr = item.optJSONArray("song")
                val previews = mutableListOf<String>()
                if (songArr != null) {
                    for (k in 0 until songArr.length()) {
                        val s = songArr.optJSONObject(k) ?: continue
                        val sTitle = s.optString("title")
                        val singer = s.optString("singerName")
                        if (sTitle.isNotEmpty()) {
                            previews.add("$sTitle - $singer")
                        }
                    }
                }

                result.add(
                    OnlineLeaderboard(
                        id = topId,
                        platform = OnlinePlatform.QQ,
                        title = title,
                        coverUrl = picUrl,
                        updateFrequency = update,
                        topSongsPreview = previews
                    )
                )
            }
        }
        result
    }

    override suspend fun getPlaylistDetail(playlistId: String): Pair<OnlinePlaylist, List<OnlineSongItem>> = withContext(Dispatchers.IO) {
        val numericId = playlistId.removePrefix("top_").toIntOrNull()
        // QQ 音乐官方排行榜 ID 通常为较小的数字 (如 4, 26, 27, 62 等)，普通歌单 disstid 通常为 10 位数
        if (playlistId.startsWith("top_") || (numericId != null && numericId < 100000)) {
            try {
                return@withContext getLeaderboardDetailInternal(numericId ?: playlistId.toInt())
            } catch (e: Exception) {
                // 若排行榜解析失败，继续尝试普通歌单
            }
        }

        val cleanDissId = playlistId.removePrefix("dir_")
        val activeCookie = cookieProvider?.invoke()?.takeIf { it.isNotBlank() } ?: "uin=0; qm_keyst=;"
        val uin = Regex("(?:^|;\\s*)(?:uin|p_uin|login_uin|qqmusic_uin)=o?0*([0-9]+)", RegexOption.IGNORE_CASE)
            .find(activeCookie)?.groupValues?.getOrNull(1) ?: "0"
        val keyForGtk = Regex("(?:^|;\\s*)(?:qm_keyst|qqmusic_key|p_skey|skey)=([^;]+)")
            .find(activeCookie)?.groupValues?.getOrNull(1)?.trim().orEmpty()
        val gtk = if (keyForGtk.isNotBlank()) {
            com.rawsmusic.module.online.auth.service.QQMusicAuthService.getGtk(keyForGtk)
        } else {
            5381L
        }

        try {
            val url = "https://c.y.qq.com/qzone/fcg-bin/fcg_ucc_getcdinfo_byids_cp.fcg" +
                    "?type=1&json=1&utf8=1&onlysong=0&disstid=$cleanDissId&dirid=$cleanDissId&format=json&inCharset=utf8&outCharset=utf-8&g_tk=$gtk&g_tk_new_20200303=$gtk&hostUin=$uin&loginUin=$uin"

            val request = Request.Builder()
                .url(url)
                .header("User-Agent", userAgent)
                .header("Referer", "https://y.qq.com/n/ryqq/playlist/$cleanDissId")
                .header("Origin", "https://y.qq.com")
                .header("Cookie", activeCookie)
                .header("Host", "c.y.qq.com")
                .get()
                .build()

            val response = client.newCall(request).execute()
            val bodyStr = response.body?.string() ?: throw IllegalStateException("QQ 歌单详情响应为空")
            val root = JSONObject(bodyStr)
            val cdlistArr = root.optJSONArray("cdlist")
            if (cdlistArr == null || cdlistArr.length() == 0) {
                // 若旧版 qzone 接口未能返回 cdlist，自动降级切换至 musicu.fcg 网关接口
                return@withContext getPlaylistDetailViaMusicU(cleanDissId)
            }
            val cdObj = cdlistArr.optJSONObject(0) ?: return@withContext getPlaylistDetailViaMusicU(cleanDissId)

            val dissid = cdObj.optString("disstid", cleanDissId)
            val dissname = cdObj.optString("dissname")
            val logo = formatQQImg(cdObj.optString("logo"))
            val desc = cdObj.optString("desc")
            val visitnum = cdObj.optLong("visitnum")
            val nickname = cdObj.optString("nickname")
            val headurl = formatQQImg(cdObj.optString("headurl"))
            val totalSongNum = cdObj.optInt("total_song_num")

            val playlist = OnlinePlaylist(
                id = dissid,
                platform = OnlinePlatform.QQ,
                title = dissname,
                coverUrl = logo,
                playCount = visitnum,
                trackCount = totalSongNum,
                creatorName = nickname,
                creatorAvatarUrl = headurl,
                description = desc
            )

            val songlistArr = cdObj.optJSONArray("songlist") ?: JSONArray()
            val songs = mutableListOf<OnlineSongItem>()

            for (i in 0 until songlistArr.length()) {
                val songObj = songlistArr.optJSONObject(i) ?: continue
                val songMid = songObj.optString("songmid")
                val songName = songObj.optString("songname")
                val interval = songObj.optLong("interval") * 1000 // 转换为毫秒
                val albumMid = songObj.optString("albummid")
                val albumName = songObj.optString("albumname")
                val isVip = parseQQIsVip(songObj)

                // 歌手列表
                val singerArr = songObj.optJSONArray("singer")
                val singers = mutableListOf<String>()
                if (singerArr != null) {
                    for (s in 0 until singerArr.length()) {
                        val sObj = singerArr.optJSONObject(s)
                        val sName = sObj?.optString("name")
                        if (!sName.isNullOrEmpty()) singers.add(sName)
                    }
                }
                val singerStr = if (singers.isEmpty()) "未知歌手" else singers.joinToString(", ")

                // 专辑/单曲/歌手多级官方封面
                val coverUrl = buildQQSongCoverUrl(songObj, null, singerArr).ifEmpty { null }

                songs.add(
                    OnlineSongItem(
                        id = songMid,
                        platform = OnlinePlatform.QQ,
                        title = songName,
                        artist = singerStr,
                        album = albumName,
                        durationMs = interval,
                        coverUrl = coverUrl,
                        isVip = isVip
                    )
                )
            }

            val finalCoverUrl = if (logo.isNotEmpty()) logo else songs.firstOrNull { !it.coverUrl.isNullOrEmpty() }?.coverUrl ?: ""
            Pair(playlist.copy(coverUrl = finalCoverUrl), songs)
        } catch (e: Exception) {
            try {
                getPlaylistDetailViaMusicU(cleanDissId)
            } catch (e2: Exception) {
                if (numericId != null) {
                    getLeaderboardDetailInternal(numericId)
                } else {
                    throw e
                }
            }
        }
    }

    /**
     * 通过 QQ 音乐官方 musicu.fcg 网关获取歌单详情 (支持全量与现代歌单)
     */
    private suspend fun getPlaylistDetailViaMusicU(playlistId: String): Pair<OnlinePlaylist, List<OnlineSongItem>> = withContext(Dispatchers.IO) {
        val cleanId = playlistId.removePrefix("dir_")
        val dissIdNum = cleanId.toLongOrNull() ?: throw IllegalArgumentException("非法歌单 ID: $playlistId")
        val activeCookie = cookieProvider?.invoke()?.takeIf { it.isNotBlank() } ?: ""
        val uinLong = Regex("uin=([0-9]+)").find(activeCookie)?.groupValues?.getOrNull(1)?.toLongOrNull() ?: 0L
        val authst = Regex("(?:qm_keyst|qqmusic_key|authst)=([A-Za-z0-9_-]+)").find(activeCookie)?.groupValues?.getOrNull(1) ?: ""

        val payload = JSONObject().apply {
            put("comm", JSONObject().apply {
                put("cv", 4747474)
                put("ct", 24)
                put("format", "json")
                put("inCharset", "utf-8")
                put("outCharset", "utf-8")
                put("notice", 0)
                put("platform", "yqq.json")
                put("needNewCode", 1)
                if (uinLong > 0L) put("uin", uinLong)
                if (authst.isNotBlank()) put("authst", authst)
                put("tmeLoginType", 2)
            })
            put("req_0", JSONObject().apply {
                put("module", "music.srfDissInfo.aiDissInfo")
                put("method", "uniform_get_Dissinfo")
                put("param", JSONObject().apply {
                    put("disstid", dissIdNum)
                    put("dirid", dissIdNum)
                    put("userinfo", 1)
                    put("tag", 1)
                    put("order", 1)
                    put("song_begin", 0)
                    put("song_num", 1000)
                    if (uinLong > 0L) put("uin", uinLong)
                })
            })
        }

        val root = postMusicU(payload)
        val req0 = root.optJSONObject("req_0") ?: throw IllegalStateException("未能解析到 QQ 网关数据")
        val dataObj = req0.optJSONObject("data") ?: throw IllegalStateException("QQ 歌单网关响应为空")
        val dirinfo = dataObj.optJSONObject("dirinfo") ?: dataObj

        val title = dirinfo.optString("title").ifEmpty { dirinfo.optString("dissname") }.ifEmpty { "QQ 音乐精选歌单" }
        val logo = formatQQImg(dirinfo.optString("picurl").ifEmpty { dirinfo.optString("logo") })
        val desc = dirinfo.optString("desc")
        val listenNum = dirinfo.optLong("listennum")
        val nickname = dirinfo.optString("nickname")
        val totalSongNum = dirinfo.optInt("songnum")

        val playlist = OnlinePlaylist(
            id = playlistId,
            platform = OnlinePlatform.QQ,
            title = title,
            coverUrl = logo,
            playCount = listenNum,
            trackCount = totalSongNum,
            creatorName = nickname,
            creatorAvatarUrl = null,
            description = desc
        )

        val songlistArr = dataObj.optJSONArray("songlist") ?: JSONArray()
        val songs = mutableListOf<OnlineSongItem>()

        for (i in 0 until songlistArr.length()) {
            val songObj = songlistArr.optJSONObject(i) ?: continue
            val songMid = songObj.optString("mid")
                .ifEmpty { songObj.optString("songmid") }
                .ifEmpty { songObj.optLong("id").toString() }
            val songName = songObj.optString("name")
                .ifEmpty { songObj.optString("title") }
                .ifEmpty { songObj.optString("songname") }
            val interval = songObj.optLong("interval") * 1000L

            val albumObj = songObj.optJSONObject("album")
            val albumMid = albumObj?.optString("mid") ?: songObj.optString("albummid")
            val albumName = albumObj?.optString("name") ?: songObj.optString("albumname")

            val singerNameField = songObj.optString("singerName").ifEmpty { songObj.optString("singer_name") }
            val singerArr = songObj.optJSONArray("singer")
            val singers = mutableListOf<String>()
            if (singerNameField.isNotEmpty()) {
                singers.add(singerNameField)
            } else if (singerArr != null) {
                for (s in 0 until singerArr.length()) {
                    val sObj = singerArr.optJSONObject(s)
                    val sName = sObj?.optString("name") ?: sObj?.optString("title")
                    if (!sName.isNullOrEmpty()) singers.add(sName)
                }
            }
            val singerStr = if (singers.isEmpty()) "未知歌手" else singers.joinToString(", ")

            val coverUrl = buildQQSongCoverUrl(songObj, albumObj, singerArr).ifEmpty { null }

            val isVip = parseQQIsVip(songObj)

            songs.add(
                OnlineSongItem(
                    id = songMid,
                    platform = OnlinePlatform.QQ,
                    title = songName,
                    artist = singerStr,
                    album = albumName,
                    durationMs = interval,
                    coverUrl = coverUrl,
                    isVip = isVip
                )
            )
        }

        val finalCoverUrl = if (logo.isNotEmpty()) logo else songs.firstOrNull { !it.coverUrl.isNullOrEmpty() }?.coverUrl ?: ""
        Pair(playlist.copy(coverUrl = finalCoverUrl), songs)
    }

    private suspend fun getLeaderboardDetailInternal(topId: Int): Pair<OnlinePlaylist, List<OnlineSongItem>> = withContext(Dispatchers.IO) {
        val payload = JSONObject().apply {
            put("comm", JSONObject().apply {
                put("cv", 4747474)
                put("ct", 24)
                put("format", "json")
                put("inCharset", "utf-8")
                put("outCharset", "utf-8")
                put("notice", 0)
                put("platform", "yqq.json")
                put("needNewCode", 1)
            })
            put("req_0", JSONObject().apply {
                put("module", "musicToplist.ToplistInfoServer")
                put("method", "GetDetail")
                put("param", JSONObject().apply {
                    put("topId", topId)
                    put("offset", 0)
                    put("num", 100)
                    put("period", "")
                })
            })
        }

        val root = postMusicU(payload)
        val req0 = root.optJSONObject("req_0") ?: throw IllegalStateException("未能解析到 QQ 榜单数据")
        val dataObj = req0.optJSONObject("data") ?: throw IllegalStateException("QQ 榜单数据为空")
        val dataData = dataObj.optJSONObject("data") ?: dataObj

        val title = dataData.optString("title").ifEmpty { "QQ 音乐排行榜" }
        val headPic = formatQQImg(dataData.optString("headPicUrl").ifEmpty { dataData.optString("frontPicUrl") })
        val desc = dataData.optString("intro").ifEmpty { dataData.optString("period") }
        val totalNum = dataData.optInt("totalNum")

        println("QQ Leaderboard detail data keys: ${dataData.keys().asSequence().toList()}")

        val playlist = OnlinePlaylist(
            id = topId.toString(),
            platform = OnlinePlatform.QQ,
            title = title,
            coverUrl = headPic,
            playCount = 0L,
            trackCount = if (totalNum > 0) totalNum else 100,
            creatorName = "QQ 音乐官方",
            creatorAvatarUrl = null,
            description = desc
        )

        val songInfoList = dataObj.optJSONArray("songInfoList") ?: dataData.optJSONArray("songInfoList")
            ?: dataData.optJSONArray("song_list")
            ?: dataData.optJSONArray("songList")
            ?: dataData.optJSONArray("list")
            ?: dataData.optJSONArray("song")
            ?: JSONArray()
        val songs = mutableListOf<OnlineSongItem>()

        for (i in 0 until songInfoList.length()) {
            val songObj = songInfoList.optJSONObject(i) ?: continue
            val songMid = songObj.optString("songMid")
                .ifEmpty { songObj.optString("mid") }
                .ifEmpty { songObj.optLong("songId").toString() }
            val songName = songObj.optString("title")
                .ifEmpty { songObj.optString("name") }
            val interval = songObj.optLong("interval") * 1000L

            val albumObj = songObj.optJSONObject("album")
            val albumMid = songObj.optString("albumMid")
                .ifEmpty { albumObj?.optString("mid") ?: "" }.ifEmpty { albumObj?.optString("albumMid") ?: "" }.ifEmpty { songObj.optString("albummid") }
            val albumName = songObj.optString("albumName")
                .ifEmpty { albumObj?.optString("name") ?: "" }

            val singerNameField = songObj.optString("singerName")
                .ifEmpty { songObj.optString("singer_name") }
            val singerArr = songObj.optJSONArray("singer")
            val singers = mutableListOf<String>()
            if (singerNameField.isNotEmpty()) {
                singers.add(singerNameField)
            } else if (singerArr != null) {
                for (s in 0 until singerArr.length()) {
                    val sObj = singerArr.optJSONObject(s)
                    val sName = sObj?.optString("name") ?: sObj?.optString("title")
                    if (!sName.isNullOrEmpty()) singers.add(sName)
                }
            }
            val singerStr = if (singers.isEmpty()) "未知歌手" else singers.joinToString(", ")

            val coverUrl = buildQQSongCoverUrl(songObj, albumObj, singerArr).ifEmpty { null }

            val isVip = parseQQIsVip(songObj)

            songs.add(
                OnlineSongItem(
                    id = songMid,
                    platform = OnlinePlatform.QQ,
                    title = songName,
                    artist = singerStr,
                    album = albumName,
                    durationMs = interval,
                    coverUrl = coverUrl,
                    isVip = isVip
                )
            )
        }

        val finalCoverUrl = if (headPic.isNotEmpty()) headPic else songs.firstOrNull { !it.coverUrl.isNullOrEmpty() }?.coverUrl ?: ""
        Pair(playlist.copy(coverUrl = finalCoverUrl), songs)
    }

    override suspend fun searchPlaylists(keyword: String, page: Int, pageSize: Int): List<OnlinePlaylist> = withContext(Dispatchers.IO) {
        val payload = JSONObject().apply {
            put("comm", JSONObject().apply {
                put("ct", "19")
                put("cv", "1873")
                put("uin", "0")
            })
            put("req", JSONObject().apply {
                put("module", "music.search.SearchCgiService")
                put("method", "DoSearchForQQMusicDesktop")
                put("param", JSONObject().apply {
                    put("query", keyword)
                    put("search_type", 3) // 3 代表歌单搜索 (0: 单曲, 1: 歌手, 2: 专辑, 3: 歌单)
                    put("num_per_page", pageSize)
                    put("page_num", page)
                    put("highlight", 0)
                    put("grp", 1)
                })
            })
        }

        try {
            val root = postMusicU(payload)
            val reqObj = root.optJSONObject("req") ?: return@withContext emptyList()
            val dataObj = reqObj.optJSONObject("data") ?: return@withContext emptyList()
            val bodyObj = dataObj.optJSONObject("body") ?: return@withContext emptyList()
            val songlistObj = bodyObj.optJSONObject("songlist") ?: return@withContext emptyList()
            val listArr = songlistObj.optJSONArray("list") ?: JSONArray()
            val list = mutableListOf<OnlinePlaylist>()

            fun cleanHtmlText(raw: String): String =
                decodeHtmlEntities(raw.replace(Regex("<[^>]+>"), "")).trim()

            for (i in 0 until listArr.length()) {
                val item = listArr.optJSONObject(i) ?: continue
                val dissid = item.optString("dissid").ifEmpty { item.optString("docid") }.trim()
                if (dissid.isEmpty()) continue
                val dissname = cleanHtmlText(item.optString("dissname").ifEmpty { item.optString("dissname_hilight") })
                val imgurl = item.optString("imgurl")
                val listennum = item.optLong("listennum")
                val creatorObj = item.optJSONObject("creator")
                val creatorName = creatorObj?.optString("name")?.let(::cleanHtmlText)
                val creatorAvatar = creatorObj?.optString("avatarUrl")
                val songCount = item.optInt("song_count")
                val intro = cleanHtmlText(item.optString("introduction"))

                list.add(
                    OnlinePlaylist(
                        id = dissid,
                        platform = OnlinePlatform.QQ,
                        title = dissname,
                        coverUrl = imgurl,
                        playCount = listennum,
                        trackCount = songCount,
                        creatorName = creatorName,
                        creatorAvatarUrl = creatorAvatar,
                        description = intro
                    )
                )
            }
            list
        } catch (e: Exception) {
            emptyList()
        }
    }

    override suspend fun searchSongs(
        keyword: String,
        page: Int,
        pageSize: Int
    ): List<OnlineSongItem> = withContext(Dispatchers.IO) {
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
                    put("query", keyword)
                    put("search_type", 0) // 0: 单曲搜索
                    put("num_per_page", pageSize)
                    put("page_num", page)
                    put("highlight", 1)
                })
            })
        }

        val list = mutableListOf<OnlineSongItem>()

        try {
            val root = postMusicU(payload)
            val searchObj = root.optJSONObject("search")
            val searchCode = searchObj?.optInt("code", 0) ?: 0
            val feedbackUrl = searchObj?.optJSONObject("data")?.optJSONObject("meta")?.optString("feedbackURL").orEmpty()
                .ifEmpty { searchObj?.optString("feedbackURL").orEmpty() }
            if (searchCode == 2001 || searchCode == 1000 || feedbackUrl.contains("common_login", ignoreCase = true)) {
                com.rawsmusic.module.online.auth.PlatformAccountManager.reportCookieExpired(OnlinePlatform.QQ)
            }

            val listArr = searchObj?.optJSONObject("data")?.optJSONObject("body")?.optJSONObject("song")?.optJSONArray("list")
                ?: root.optJSONObject("req")?.optJSONObject("data")?.optJSONObject("body")?.optJSONObject("song")?.optJSONArray("list")
                ?: JSONArray()
            for (i in 0 until listArr.length()) {
                val sObj = listArr.optJSONObject(i) ?: continue
                val songMid = sObj.optString("mid").ifEmpty { sObj.optString("songmid") }
                var songName = sObj.optString("name").ifEmpty { sObj.optString("title") }
                if (songName.isEmpty()) songName = sObj.optString("songname")

                val singerArr = sObj.optJSONArray("singer")
                val singerNames = mutableListOf<String>()
                if (singerArr != null) {
                    for (j in 0 until singerArr.length()) {
                        val s = singerArr.optJSONObject(j) ?: continue
                        val sName = s.optString("name")
                        if (sName.isNotEmpty()) {
                            singerNames.add(sName)
                        }
                    }
                }

                val albumObj = sObj.optJSONObject("album")
                val albumName = albumObj?.optString("name") ?: sObj.optString("albumname")
                val albumMid = albumObj?.optString("mid")?.ifEmpty { albumObj.optString("pmid") }
                    ?: sObj.optString("albummid")
                val coverUrl = buildQQSongCoverUrl(sObj, albumObj, singerArr)

                val interval = sObj.optLong("interval", 0L) * 1000L
                val isVip = parseQQIsVip(sObj)

                if (songMid.isNotEmpty() && songName.isNotEmpty()) {
                    list.add(
                        OnlineSongItem(
                            id = songMid,
                            platform = platform,
                            title = songName,
                            artist = if (singerNames.isNotEmpty()) singerNames.joinToString(", ") else "未知歌手",
                            album = albumName.ifEmpty { "单曲" },
                            albumId = albumMid.takeIf(::isValidQQMid),
                            durationMs = interval,
                            coverUrl = coverUrl,
                            isVip = isVip
                        )
                    )
                }
            }
        } catch (_: Exception) {}

        // 免登录兜底：musicu.fcg 未登录或 Cookie 过期返回 code=2001 空列表时，降级到 smartbox_new.fcg（仅第 1 页）
        if (list.isEmpty() && page == 1) {
            try {
                val encoded = URLEncoder.encode(keyword, "UTF-8")
                val url = "https://c.y.qq.com/splcloud/fcgi-bin/smartbox_new.fcg?key=$encoded&format=json"
                val req = Request.Builder()
                    .url(url)
                    .header("User-Agent", userAgent)
                    .header("Referer", "https://y.qq.com/")
                    .build()
                val resp = client.newCall(req).execute().use { it.body?.string() }
                if (resp != null) {
                    val root = JSONObject(resp)
                    val sArr = root.optJSONObject("data")?.optJSONObject("song")?.optJSONArray("itemlist")
                    if (sArr != null) {
                        for (i in 0 until sArr.length()) {
                            val sObj = sArr.optJSONObject(i) ?: continue
                            val songMid = sObj.optString("mid").trim()
                            val songName = sObj.optString("name").trim()
                            val singerName = sObj.optString("singer").trim()
                            if (songMid.isNotEmpty() && songName.isNotEmpty()) {
                                list.add(
                                    OnlineSongItem(
                                        id = songMid,
                                        platform = platform,
                                        title = songName,
                                        artist = singerName.ifEmpty { "未知歌手" },
                                        album = "单曲",
                                        albumId = null,
                                        durationMs = 0L,
                                        coverUrl = "",
                                        isVip = false
                                    )
                                )
                            }
                        }
                    }
                }
            } catch (_: Exception) {}
        }

        list
    }

    override fun extractPlaylistId(urlOrText: String): String? {
        val trimmed = urlOrText.trim()
        // 纯数字 ID
        if (trimmed.matches(Regex("^\\d+$"))) {
            return trimmed
        }
        // 匹配 id=123456 或 playlist/123456 或 taoge.html?id=123456
        val matcher = Pattern.compile("(?:id=|playlist/|disstid=)(\\d+)").matcher(trimmed)
        if (matcher.find()) {
            return matcher.group(1)
        }
        return null
    }

    override suspend fun getArtistCategories(): List<com.rawsmusic.module.online.model.OnlineArtistCategory> {
        return listOf(
            com.rawsmusic.module.online.model.OnlineArtistCategory(id = "all_all_all", name = "全部热门"),
            com.rawsmusic.module.online.model.OnlineArtistCategory(id = "cn_man_all", name = "华语男歌手"),
            com.rawsmusic.module.online.model.OnlineArtistCategory(id = "cn_woman_all", name = "华语女歌手"),
            com.rawsmusic.module.online.model.OnlineArtistCategory(id = "cn_team_all", name = "华语组合"),
            com.rawsmusic.module.online.model.OnlineArtistCategory(id = "eu_man_all", name = "欧美男歌手"),
            com.rawsmusic.module.online.model.OnlineArtistCategory(id = "eu_woman_all", name = "欧美女歌手"),
            com.rawsmusic.module.online.model.OnlineArtistCategory(id = "eu_team_all", name = "欧美组合"),
            com.rawsmusic.module.online.model.OnlineArtistCategory(id = "k_man_all", name = "韩国男歌手"),
            com.rawsmusic.module.online.model.OnlineArtistCategory(id = "k_woman_all", name = "韩国女歌手"),
            com.rawsmusic.module.online.model.OnlineArtistCategory(id = "k_team_all", name = "韩国组合"),
            com.rawsmusic.module.online.model.OnlineArtistCategory(id = "j_man_all", name = "日本男歌手"),
            com.rawsmusic.module.online.model.OnlineArtistCategory(id = "j_woman_all", name = "日本女歌手"),
            com.rawsmusic.module.online.model.OnlineArtistCategory(id = "j_team_all", name = "日本组合")
        )
    }

    override suspend fun getArtists(
        category: String,
        page: Int,
        pageSize: Int
    ): List<com.rawsmusic.module.online.model.OnlineArtist> = withContext(Dispatchers.IO) {
        try {
            // key 格式: area_sex_genre, 默认 all_all_all
            val key = if (category.isNotBlank() && category != "全部") category else "all_all_all"
            val url = "https://c.y.qq.com/v8/fcg-bin/v8.fcg?channel=singer&page=list&key=$key&pagesize=$pageSize&pagenum=$page&loginUin=0&hostUin=0&format=json&inCharset=utf8&outCharset=utf-8&notice=0&platform=yqq&needNewCode=0"
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", userAgent)
                .header("Referer", "https://y.qq.com/")
                .build()

            val res = client.newCall(req).execute().body?.string() ?: return@withContext emptyList()
            val dataObj = JSONObject(res).optJSONObject("data")
            val listArr = dataObj?.optJSONArray("list") ?: JSONArray()
            val list = mutableListOf<com.rawsmusic.module.online.model.OnlineArtist>()

            for (i in 0 until listArr.length()) {
                val sObj = listArr.optJSONObject(i) ?: continue
                val singerMid = sObj.optString("Fsinger_mid").ifEmpty { sObj.optString("singer_mid") }
                val singerName = sObj.optString("Fsinger_name").ifEmpty { sObj.optString("singer_name") }
                val pic = "https://y.gtimg.cn/music/photo_new/T001R300x300M000$singerMid.jpg"

                val songCount = sObj.optInt("Fsinger_song_num", sObj.optInt("song_count", sObj.optInt("songNum", 0)))
                val albumCount = sObj.optInt("Fsinger_album_num", sObj.optInt("album_count", sObj.optInt("albumNum", 0)))
                val mvCount = sObj.optInt("Fsinger_mv_num", sObj.optInt("mv_count", sObj.optInt("mvNum", 0)))

                if (singerMid.isNotEmpty() && singerName.isNotEmpty()) {
                    list.add(
                        com.rawsmusic.module.online.model.OnlineArtist(
                            id = singerMid,
                            platform = platform,
                            name = singerName,
                            avatarUrl = pic,
                            songCount = songCount,
                            albumCount = albumCount,
                            mvCount = mvCount
                        )
                    )
                }
            }
            list
        } catch (_: Exception) {
            emptyList()
        }
    }

    override suspend fun searchArtists(
        keyword: String,
        page: Int,
        pageSize: Int
    ): List<com.rawsmusic.module.online.model.OnlineArtist> = withContext(Dispatchers.IO) {
        try {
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
                        put("query", keyword)
                        put("search_type", 1) // 1 代表搜索歌手
                        put("num_per_page", pageSize)
                        put("page_num", page)
                    })
                })
            }

            val root = postMusicU(payload)
            val listArr = root.optJSONObject("search")?.optJSONObject("data")?.optJSONObject("body")?.optJSONObject("singer")?.optJSONArray("list") ?: JSONArray()
            val list = mutableListOf<com.rawsmusic.module.online.model.OnlineArtist>()

            for (i in 0 until listArr.length()) {
                val item = listArr.optJSONObject(i) ?: continue
                val mid = item.optString("singerMID").ifEmpty { item.optString("singer_mid").ifEmpty { item.optString("mid") } }
                val name = item.optString("singerName").ifEmpty { item.optString("singer_name").ifEmpty { item.optString("name") } }
                var pic = item.optString("singerPic").ifEmpty { item.optString("singer_pic").ifEmpty { item.optString("pic") } }
                if (pic.isBlank() && mid.isNotEmpty()) {
                    pic = "https://y.gtimg.cn/music/photo_new/T001R300x300M000$mid.jpg"
                }
                val songCount = item.optInt("songNum", item.optInt("song_count", 0))
                val albumCount = item.optInt("albumNum", item.optInt("album_count", 0))
                val mvCount = item.optInt("mvNum", item.optInt("mv_count", 0))

                if (mid.isNotEmpty() && name.isNotEmpty()) {
                    list.add(
                        com.rawsmusic.module.online.model.OnlineArtist(
                            id = mid,
                            platform = platform,
                            name = name,
                            avatarUrl = pic,
                            songCount = songCount,
                            albumCount = albumCount,
                            mvCount = mvCount
                        )
                    )
                }
            }

            if (list.isEmpty() && page == 1) {
                // 兜底通过智能联想直达
                val encoded = URLEncoder.encode(keyword, "UTF-8")
                val smartUrl = "https://c.y.qq.com/splcloud/fcgi-bin/smartbox_new.fcg?key=$encoded&format=json&inCharset=utf8&outCharset=utf-8"
                val smartReq = Request.Builder().url(smartUrl).header("User-Agent", userAgent).header("Referer", "https://y.qq.com/").build()
                val smartRes = client.newCall(smartReq).execute().body?.string()
                if (!smartRes.isNullOrBlank()) {
                    val clean = if (smartRes.startsWith("callback(") && smartRes.endsWith(")")) smartRes.substring(9, smartRes.length - 1) else smartRes
                    val smartSingers = JSONObject(clean).optJSONObject("data")?.optJSONObject("singer")?.optJSONArray("itemlist")
                    if (smartSingers != null) {
                        for (j in 0 until smartSingers.length()) {
                            val sObj = smartSingers.optJSONObject(j) ?: continue
                            val mid = sObj.optString("mid")
                            val name = sObj.optString("name")
                            val pic = sObj.optString("pic").ifEmpty { "https://y.gtimg.cn/music/photo_new/T001R300x300M000$mid.jpg" }
                            if (mid.isNotEmpty() && name.isNotEmpty()) {
                                list.add(
                                    com.rawsmusic.module.online.model.OnlineArtist(
                                        id = mid,
                                        platform = platform,
                                        name = name,
                                        avatarUrl = pic
                                    )
                                )
                            }
                        }
                    }
                }
            }

            list
        } catch (_: Exception) {
            emptyList()
        }
    }

    override suspend fun getArtistDetail(artistId: String): com.rawsmusic.module.online.model.OnlineArtistDetail = withContext(Dispatchers.IO) {
        val payload = JSONObject().apply {
            put("comm", JSONObject().apply {
                put("cv", 4747474)
                put("ct", 24)
                put("format", "json")
                put("inCharset", "utf-8")
                put("outCharset", "utf-8")
                put("notice", 0)
                put("platform", "yqq.json")
                put("needNewCode", 1)
                put("uin", 0)
            })
            put("singerDetail", JSONObject().apply {
                put("module", "music.web_singer_info_svr")
                put("method", "get_singer_detail_info")
                put("param", JSONObject().apply {
                    put("singermid", artistId)
                })
            })
        }

        try {
            val root = postMusicU(payload)
            val dataObj = root.optJSONObject("singerDetail")?.optJSONObject("data")
            val singerInfo = dataObj?.optJSONObject("singer_info")
            val singerBrief = dataObj?.optString("singer_brief")
            val artistName = singerInfo?.optString("name")?.ifEmpty { null } ?: "歌手 $artistId"
            val avatarUrl = "https://y.gtimg.cn/music/photo_new/T001R500x500M000$artistId.jpg"
            val totalSong = dataObj?.optInt("total_song", 0) ?: 0
            val totalAlbum = dataObj?.optInt("total_album", 0) ?: 0
            val totalMv = dataObj?.optInt("total_mv", 0) ?: 0
            val fansCount = singerInfo?.optLong("fans", 0L) ?: 0L

            val songlistArr = dataObj?.optJSONArray("songlist") ?: JSONArray()
            val songs = mutableListOf<OnlineSongItem>()
            val albumMap = mutableMapOf<String, com.rawsmusic.module.online.model.OnlineAlbum>()

            for (i in 0 until songlistArr.length()) {
                val sObj = songlistArr.optJSONObject(i) ?: continue
                val songMid = sObj.optString("mid").ifEmpty { sObj.optString("songmid") }
                val songName = sObj.optString("name").ifEmpty { sObj.optString("title") }
                val singerArr = sObj.optJSONArray("singer")
                val singerNames = mutableListOf<String>()
                if (singerArr != null) {
                    for (j in 0 until singerArr.length()) {
                        singerArr.optJSONObject(j)?.optString("name")?.let { singerNames.add(it) }
                    }
                }
                val albumObj = sObj.optJSONObject("album")
                val albumName = albumObj?.optString("name") ?: ""
                val albumMid = albumObj?.optString("mid") ?: ""
                val albumPubTime = albumObj?.optString("time_public") ?: ""
                val coverUrl = if (albumMid.isNotEmpty()) {
                    "https://y.gtimg.cn/music/photo_new/T002R300x300M000$albumMid.jpg"
                } else {
                    avatarUrl
                }
                val interval = sObj.optLong("interval", 0L) * 1000L
                val isVip = parseQQIsVip(sObj)

                if (songMid.isNotEmpty() && songName.isNotEmpty()) {
                    songs.add(
                        OnlineSongItem(
                            id = songMid,
                            platform = platform,
                            title = songName,
                            artist = if (singerNames.isNotEmpty()) singerNames.joinToString(", ") else artistName,
                            album = albumName,
                            durationMs = interval,
                            coverUrl = coverUrl,
                            isVip = isVip
                        )
                    )
                }

                if (albumMid.isNotEmpty() && albumName.isNotEmpty() && !albumMap.containsKey(albumMid)) {
                    albumMap[albumMid] = com.rawsmusic.module.online.model.OnlineAlbum(
                        id = albumMid,
                        platform = platform,
                        title = albumName,
                        coverUrl = "https://y.gtimg.cn/music/photo_new/T002R300x300M000$albumMid.jpg",
                        artist = artistName,
                        artistId = artistId,
                        songCount = 1,
                        publishTime = albumPubTime
                    )
                }
            }

            // 获取官方专辑列表（第一页）
            val officialAlbums = getArtistOfficialAlbums(artistId, artistName, 1, 30)
            val finalAlbums = if (officialAlbums.isNotEmpty()) {
                officialAlbums
            } else {
                albumMap.values.toList()
            }

            val artist = com.rawsmusic.module.online.model.OnlineArtist(
                id = artistId,
                platform = platform,
                name = artistName,
                avatarUrl = avatarUrl,
                songCount = if (totalSong > 0) totalSong else songs.size,
                albumCount = if (totalAlbum > 0) totalAlbum else finalAlbums.size,
                mvCount = totalMv,
                fansCount = fansCount,
                description = singerBrief
            )

            val finalSongs = if (songs.isNotEmpty()) {
                songs
            } else if (artistName.isNotBlank() && !artistName.startsWith("歌手")) {
                try {
                    searchSongsByArtist(artistName, 1, 30)
                } catch (_: Exception) {
                    emptyList()
                }
            } else {
                emptyList()
            }

            com.rawsmusic.module.online.model.OnlineArtistDetail(
                artist = artist,
                hotSongs = finalSongs,
                albums = finalAlbums
            )
        } catch (_: Exception) {
            com.rawsmusic.module.online.model.OnlineArtistDetail(
                artist = com.rawsmusic.module.online.model.OnlineArtist(
                    id = artistId,
                    platform = platform,
                    name = "歌手 $artistId",
                    avatarUrl = "https://y.gtimg.cn/music/photo_new/T001R500x500M000$artistId.jpg"
                )
            )
        }
    }

    /**
     * 调用 QQ 音乐官方歌手专辑列表接口（精准获取歌手名下全部录音室/现场/EP专辑）
     */
    private suspend fun getArtistOfficialAlbums(
        artistId: String,
        artistName: String,
        page: Int = 1,
        pageSize: Int = 30
    ): List<com.rawsmusic.module.online.model.OnlineAlbum> = withContext(Dispatchers.IO) {
        try {
            val begin = (page - 1) * pageSize
            val url = "https://c.y.qq.com/v8/fcg-bin/fcg_v8_singer_album.fcg?singermid=$artistId&order=time&begin=$begin&num=$pageSize&songstatus=1&format=json"
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", userAgent)
                .header("Referer", "https://y.qq.com/")
                .build()

            val res = client.newCall(req).execute().body?.string() ?: return@withContext emptyList()
            val dataObj = JSONObject(res).optJSONObject("data")
            val listArr = dataObj?.optJSONArray("list") ?: JSONArray()
            val list = mutableListOf<com.rawsmusic.module.online.model.OnlineAlbum>()

            for (i in 0 until listArr.length()) {
                val item = listArr.optJSONObject(i) ?: continue
                val albMid = item.optString("albumMID").ifEmpty { item.optString("mid") }
                val albName = item.optString("albumName").ifEmpty { item.optString("name") }
                val singerName = item.optString("singerName").ifEmpty { artistName }
                val pubTime = item.optString("pubTime").ifEmpty { item.optString("publish_date") }
                val latestSong = item.optJSONObject("latest_song")
                val songCount = latestSong?.optInt("song_count", 0) ?: item.optInt("song_count", 0)
                val cover = if (albMid.isNotEmpty()) "https://y.gtimg.cn/music/photo_new/T002R300x300M000$albMid.jpg" else ""

                if (albMid.isNotEmpty() && albName.isNotEmpty()) {
                    list.add(
                        com.rawsmusic.module.online.model.OnlineAlbum(
                            id = albMid,
                            platform = platform,
                            title = albName,
                            coverUrl = cover,
                            artist = singerName,
                            artistId = artistId,
                            songCount = songCount,
                            publishTime = pubTime
                        )
                    )
                }
            }
            list
        } catch (_: Exception) {
            emptyList()
        }
    }

    private suspend fun searchSongsByArtist(
        artistName: String,
        page: Int = 1,
        pageSize: Int = 30
    ): List<OnlineSongItem> = withContext(Dispatchers.IO) {
        try {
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
                        put("query", artistName)
                        put("search_type", 0) // 0: 单曲搜索
                        put("num_per_page", pageSize)
                        put("page_num", page)
                        put("highlight", 1)
                    })
                })
            }
            val root = postMusicU(payload)
            val listArr = root.optJSONObject("search")?.optJSONObject("data")?.optJSONObject("body")?.optJSONObject("song")?.optJSONArray("list") ?: JSONArray()
            val list = mutableListOf<OnlineSongItem>()
            for (i in 0 until listArr.length()) {
                val sObj = listArr.optJSONObject(i) ?: continue
                val songMid = sObj.optString("mid").ifEmpty { sObj.optString("songmid") }
                val songName = sObj.optString("name").ifEmpty { sObj.optString("title") }
                val singerArr = sObj.optJSONArray("singer")
                val singerNames = mutableListOf<String>()
                var isMatchedArtist = false
                if (singerArr != null) {
                    for (j in 0 until singerArr.length()) {
                        val s = singerArr.optJSONObject(j) ?: continue
                        val sName = s.optString("name")
                        if (sName.isNotEmpty()) {
                            singerNames.add(sName)
                            if (sName.equals(artistName, ignoreCase = true) || sName.contains(artistName, ignoreCase = true)) {
                                isMatchedArtist = true
                            }
                        }
                    }
                }
                if (!isMatchedArtist) continue

                val albumObj = sObj.optJSONObject("album")
                val albumName = albumObj?.optString("name") ?: ""
                val albumMid = albumObj?.optString("mid") ?: ""
                val coverUrl = if (albumMid.isNotEmpty()) {
                    "https://y.gtimg.cn/music/photo_new/T002R300x300M000$albumMid.jpg"
                } else ""
                val interval = sObj.optLong("interval", 0L) * 1000L
                val isVip = parseQQIsVip(sObj)

                if (songMid.isNotEmpty() && songName.isNotEmpty()) {
                    list.add(
                        OnlineSongItem(
                            id = songMid,
                            platform = platform,
                            title = songName,
                            artist = if (singerNames.isNotEmpty()) singerNames.joinToString(", ") else artistName,
                            album = albumName,
                            durationMs = interval,
                            coverUrl = coverUrl,
                            isVip = isVip
                        )
                    )
                }
            }
            list
        } catch (_: Exception) {
            emptyList()
        }
    }

    override suspend fun getArtistSongs(
        artistId: String,
        page: Int,
        pageSize: Int
    ): List<OnlineSongItem> = withContext(Dispatchers.IO) {
        val detail = getArtistDetail(artistId)
        val artistName = detail.artist.name
        if (page == 1) {
            val searched = if (artistName.isNotBlank() && !artistName.startsWith("歌手")) {
                searchSongsByArtist(artistName, 1, pageSize)
            } else emptyList()
            val combined = (detail.hotSongs + searched).distinctBy { it.id }
            if (combined.isNotEmpty()) return@withContext combined
        }
        if (artistName.isNotBlank() && !artistName.startsWith("歌手")) {
            val searched = searchSongsByArtist(artistName, page, pageSize)
            if (searched.isNotEmpty()) {
                return@withContext searched
            }
        }
        if (page == 1) detail.hotSongs else emptyList()
    }

    override suspend fun getArtistAlbums(
        artistId: String,
        page: Int,
        pageSize: Int
    ): List<com.rawsmusic.module.online.model.OnlineAlbum> = withContext(Dispatchers.IO) {
        val detail = getArtistDetail(artistId)
        val artistName = detail.artist.name
        val official = getArtistOfficialAlbums(artistId, artistName, page, pageSize)
        if (official.isNotEmpty()) {
            return@withContext official
        }
        if (page == 1) detail.albums else emptyList()
    }

    override suspend fun getAlbumDetail(albumId: String): Pair<com.rawsmusic.module.online.model.OnlineAlbum, List<OnlineSongItem>> = withContext(Dispatchers.IO) {
        val url = "https://c.y.qq.com/v8/fcg-bin/fcg_v8_album_info_cp.fcg?albummid=$albumId&format=json"
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", userAgent)
            .header("Referer", "https://y.qq.com/")
            .build()

        val res = client.newCall(req).execute().body?.string() ?: throw IllegalStateException("QQ 音乐专辑响应为空")
        val cleanJson = if (res.startsWith("callback(") && res.endsWith(")")) {
            res.substring(9, res.length - 1)
        } else res

        val root = JSONObject(cleanJson)
        val dataObj = root.optJSONObject("data") ?: throw IllegalStateException("专辑数据不存在")
        val albumName = dataObj.optString("name")
        val singerName = dataObj.optString("singername")
        val cover = "https://y.gtimg.cn/music/photo_new/T002R500x500M000$albumId.jpg"
        val desc = dataObj.optString("desc")
        val pubTime = dataObj.optString("aDate")
        val company = dataObj.optString("company")

        val album = com.rawsmusic.module.online.model.OnlineAlbum(
            id = albumId,
            platform = platform,
            title = albumName,
            coverUrl = cover,
            artist = singerName,
            publishTime = pubTime,
            company = company,
            description = desc
        )

        val songArr = dataObj.optJSONArray("list") ?: JSONArray()
        val list = mutableListOf<OnlineSongItem>()

        for (i in 0 until songArr.length()) {
            val sObj = songArr.optJSONObject(i) ?: continue
            val songMid = sObj.optString("songmid")
            val songName = sObj.optString("songname")
            val singerArr = sObj.optJSONArray("singer")
            val singerNames = mutableListOf<String>()
            if (singerArr != null) {
                for (j in 0 until singerArr.length()) {
                    singerArr.optJSONObject(j)?.optString("name")?.let { singerNames.add(it) }
                }
            }
            val interval = sObj.optLong("interval", 0L) * 1000L
            val isVip = parseQQIsVip(sObj)

            if (songMid.isNotEmpty() && songName.isNotEmpty()) {
                list.add(
                    OnlineSongItem(
                        id = songMid,
                        platform = platform,
                        title = songName,
                        artist = singerNames.joinToString(", "),
                        album = albumName,
                        durationMs = interval,
                        coverUrl = cover,
                        isVip = isVip
                    )
                )
            }
        }

        Pair(album.copy(songCount = list.size), list)
    }


    /**
     * 获取 QQ 音乐个性化推荐（猜你喜欢 / 私人雷达）歌曲流。
     *
     * 1. 已登录状态优先对齐 QTMusic 官方 `RadioRequest.java` / `PersonalRadio.java`：
     *    调用 `music.radioProxy.MbTrackRadioSvr` -> `get_radio_track`（电台 `id=99`），
     *    以 `List<Long>` 数字 `songId` 传递 `song_ids`（服务端排重）、`FavSongs`、`EntranceSongs`。
     * 2. 未登录或主接口未返回曲目时，自动平滑降级到 `music.recommend.TrackRelationServer.GetRadarSong`，
     *    最终兜底为官方热歌榜。
     */
    override suspend fun getRecommendSongs(
        page: Int,
        pageSize: Int,
        seedSongMids: List<String>,
        favSongMids: List<String>,
    ): List<OnlineSongItem> = withContext(Dispatchers.IO) {
        // 开启外部 qq-music-api 时完全走 Folia 逻辑实现，关闭时才走旧有内部实现
        if (com.rawsmusic.module.data.prefs.AppPreferences.Source.qqUseExternalApi) {
            val apiSongs = if (QqMusicApiClient.hasUsableSession()) {
                QqMusicApiClient.getPersonalFm()
            } else {
                QqMusicApiClient.getRadarSongs()
            }
            com.rawsmusic.core.common.utils.AppLogger.i(
                "QQMusicSource",
                "getRecommendSongs: 使用 qq-music-api (Folia 模式) 返回 ${apiSongs.size} 首 (signedIn=${QqMusicApiClient.hasUsableSession()})"
            )
            return@withContext apiSongs
        }

        val qqAccount = com.rawsmusic.module.online.auth.PlatformAccountManager.getAccount(OnlinePlatform.QQ)
        val cookieStr = cookieProvider?.invoke()?.takeIf { it.isNotBlank() } ?: qqAccount?.toCookieHeader().orEmpty()
        var uinLong = qqAccount?.userId?.replace("^o0*".toRegex(), "")?.toLongOrNull() ?: 0L
        var authst = qqAccount?.tokens?.get("key")
            ?: qqAccount?.cookies?.get("qm_keyst")
            ?: qqAccount?.cookies?.get("qqmusic_key")
            ?: qqAccount?.cookies?.get("psrf_musickey_id")
            ?: qqAccount?.cookies?.get("authst")
            ?: ""
        if (cookieStr.isNotBlank()) {
            if (uinLong <= 0L) {
                val uinMatch = Regex("""(?:uin|p_uin|login_uin)=(?:o0*)?(\d+)""").find(cookieStr)
                uinLong = uinMatch?.groupValues?.get(1)?.toLongOrNull() ?: 0L
            }
            if (authst.isBlank()) {
                val keyMatch = Regex("""(?:qm_keyst|qqmusic_key|authst)=([^;]+)""").find(cookieStr)
                authst = keyMatch?.groupValues?.get(1)?.trim().orEmpty()
            }
        }

        val isWxLogin = authst.startsWith("W_X_", ignoreCase = true) ||
            cookieStr.contains("wxuin=", ignoreCase = true) ||
            cookieStr.contains("wxopenid=", ignoreCase = true)
        val tmeLoginType = if (isWxLogin) 1 else 2
        val isLoggedIn = uinLong > 0L && authst.isNotBlank()

        val commObj = JSONObject().apply {
            put("ct", 24)
            put("cv", 4747474)
            put("format", "json")
            put("inCharset", "utf-8")
            put("outCharset", "utf-8")
            put("platform", "yqq.json")
            put("notice", 0)
            put("needNewCode", 1)
            if (uinLong > 0) {
                put("uin", uinLong)
                put("tmeLoginType", tmeLoginType)
            }
            if (authst.isNotBlank()) {
                put("authst", authst)
                put("g_tk", calculateGtk(authst))
            }
        }

        val numericPairs = mutableListOf<Pair<String, Long>>()

        fun parseTrackItem(trackObj: JSONObject): OnlineSongItem? {
            val mid = trackObj.optString("mid").ifEmpty { trackObj.optString("songmid") }
            val name = trackObj.optString("name").ifEmpty { trackObj.optString("title") }
            if (mid.isBlank() || name.isBlank()) return null

            val numericId = trackObj.optLong("id", 0L).takeIf { it > 0L }
                ?: trackObj.optLong("songid", 0L)
            if (numericId > 0L) {
                numericPairs.add(mid to numericId)
            }

            val singerArr = trackObj.optJSONArray("singer")
            val singers = mutableListOf<String>()
            if (singerArr != null) {
                for (s in 0 until singerArr.length()) {
                    singerArr.optJSONObject(s)?.optString("name")?.takeIf { it.isNotBlank() }?.let {
                        singers.add(it)
                    }
                }
            }
            val singerStr = if (singers.isNotEmpty()) singers.joinToString(", ") else "未知歌手"

            val albumObj = trackObj.optJSONObject("album")
            val albumName = albumObj?.optString("name")?.ifEmpty { albumObj.optString("title") } ?: ""
            val albumMid = albumObj?.optString("mid") ?: ""

            val coverUrl = if (albumMid.isNotBlank()) {
                "https://y.gtimg.cn/music/photo_new/T002R300x300M000${albumMid}.jpg"
            } else null

            val intervalSec = trackObj.optLong("interval", 0L)
            val durationMs = if (intervalSec in 1..86400) intervalSec * 1000L else 0L
            val isVip = parseQQIsVip(trackObj)

            return OnlineSongItem(
                id = mid,
                platform = platform,
                title = name,
                artist = singerStr,
                album = albumName,
                albumId = albumMid.ifBlank { null },
                durationMs = durationMs,
                coverUrl = coverUrl,
                isVip = isVip
            )
        }

        val resultSongs = mutableListOf<OnlineSongItem>()
        val seenIds = HashSet<String>()

        // 1. 主路径（已登录）：对齐 QTMusic PersonalRadio / RadioRequest(99) 官方猜你喜欢电台协议
        if (isLoggedIn) {
            try {
                val exposedNumericIds = com.rawsmusic.module.online.recommend.GuessLikeOptimizer
                    .getRecentExposedNumericIds(limit = 100)
                val favNumericIds = com.rawsmusic.module.online.recommend.GuessLikeOptimizer
                    .resolveNumericIds(favSongMids, limit = 10)
                val entranceNumericIds = com.rawsmusic.module.online.recommend.GuessLikeOptimizer
                    .resolveNumericIds(seedSongMids, limit = 5)

                // 对齐 PersonalRadio.java:1396-1401：有收藏种子且无入口单曲锚点首刷时用 ReqType=1，其余用 ReqType=0
                val useFavGuidedReqType = page <= 1 && favNumericIds.isNotEmpty() && entranceNumericIds.isEmpty()

                val radioParam = JSONObject().apply {
                    put("id", 99)
                    put("from", 2)
                    put("scene", 0)
                    put("should_count_down", 0)
                    put("ReqType", if (useFavGuidedReqType) 1 else 0)
                    if (!useFavGuidedReqType) {
                        put("num", pageSize.coerceIn(5, 20))
                    }
                    put("song_ids", JSONArray().apply { exposedNumericIds.forEach { put(it) } })
                    put("FavSongs", JSONArray().apply { favNumericIds.forEach { put(it) } })
                    put("EntranceSongs", JSONArray().apply { entranceNumericIds.forEach { put(it) } })
                    put("ext", JSONObject().apply {
                        put("USER_APPFRONT_STATUS", "1")
                        put("USER_PLAYPAGEFRONT_STATUS", "1")
                        put("USER_ENTRY_POS", "2")
                        put("ENABLE_VIDEO", "0")
                        put("IMMERSED_PLAYER", "0")
                    })
                }

                val radioPayload = JSONObject().apply {
                    put("comm", commObj)
                    put("radio", JSONObject().apply {
                        put("module", "music.radioProxy.MbTrackRadioSvr")
                        put("method", "get_radio_track")
                        put("param", radioParam)
                    })
                }

                val respJson = postMusicU(radioPayload, uin = uinLong.toString(), authKey = authst)
                val radioNode = respJson.optJSONObject("radio")
                val radioCode = radioNode?.optInt("code", -1) ?: -1
                val tracksArr = radioNode?.optJSONObject("data")?.optJSONArray("tracks")
                if (radioCode == 0 && tracksArr != null) {
                    for (i in 0 until tracksArr.length()) {
                        val trackObj = tracksArr.optJSONObject(i) ?: continue
                        parseTrackItem(trackObj)?.let { item ->
                            if (seenIds.add(item.id)) {
                                resultSongs.add(item)
                            }
                        }
                    }
                }
                com.rawsmusic.core.common.utils.AppLogger.i(
                    "QQMusicSource",
                    "MbTrackRadioSvr(id=99) code=$radioCode count=${resultSongs.size} " +
                        "reqType=${if (useFavGuidedReqType) 1 else 0} songIds=${exposedNumericIds.size} " +
                        "favIds=${favNumericIds.size} entranceIds=${entranceNumericIds.size}"
                )
            } catch (e: Exception) {
                com.rawsmusic.core.common.utils.AppLogger.w("QQMusicSource", "MbTrackRadioSvr 请求异常，将尝试 Radar 降级: ${e.message}")
            }
        }

        // 2. 降级路径：未登录或 MbTrackRadioSvr 无返回时，回退至 TrackRelationServer.GetRadarSong
        if (resultSongs.isEmpty()) {
            val effectivePage = page.coerceAtLeast(1)
            val paramObj = JSONObject().apply {
                put("Page", effectivePage)
                put("ReqType", 0)

                val favArr = JSONArray()
                favSongMids.filter { it.isNotBlank() }.forEach { mid ->
                    favArr.put(JSONObject().apply {
                        put("mid", mid)
                        put("songmid", mid)
                    })
                }
                put("FavSongs", favArr)

                val entranceArr = JSONArray()
                seedSongMids.filter { it.isNotBlank() }.forEach { mid ->
                    entranceArr.put(JSONObject().apply {
                        put("mid", mid)
                        put("songmid", mid)
                    })
                }
                put("EntranceSongs", entranceArr)

                val exposedNumericIds = com.rawsmusic.module.online.recommend.GuessLikeOptimizer
                    .getRecentExposedNumericIds(limit = 50)
                if (exposedNumericIds.isNotEmpty()) {
                    val songIdsArr = JSONArray().apply { exposedNumericIds.forEach { put(it) } }
                    put("song_ids", songIdsArr)
                    put("BaseSongIds", songIdsArr)
                }
            }

            val payload = JSONObject().apply {
                put("comm", commObj)
                put("radar", JSONObject().apply {
                    put("module", "music.recommend.TrackRelationServer")
                    put("method", "GetRadarSong")
                    put("param", paramObj)
                })
            }

            try {
                val respJson = postMusicU(payload, uin = if (uinLong > 0L) uinLong.toString() else "", authKey = authst)
                val vecSongs = respJson.optJSONObject("radar")?.optJSONObject("data")?.optJSONArray("VecSongs")
                if (vecSongs != null) {
                    for (i in 0 until vecSongs.length()) {
                        val itemWrapper = vecSongs.optJSONObject(i) ?: continue
                        val trackObj = itemWrapper.optJSONObject("Track") ?: itemWrapper
                        parseTrackItem(trackObj)?.let { item ->
                            if (seenIds.add(item.id)) {
                                resultSongs.add(item)
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                com.rawsmusic.core.common.utils.AppLogger.e("QQMusicSource", "获取 QQ 音乐猜你喜欢推荐异常: ${e.message}", e)
            }
        }

        if (numericPairs.isNotEmpty()) {
            com.rawsmusic.module.online.recommend.GuessLikeOptimizer.recordNumericSongIds(numericPairs)
        }

        if (resultSongs.isEmpty()) {
            com.rawsmusic.core.common.utils.AppLogger.i("QQMusicSource", "MbTrackRadioSvr/GetRadarSong 均未返回曲目，使用官方热歌榜兜底推荐流")
            try {
                val fallback = getLeaderboardDetailInternal(26).second
                if (fallback.isNotEmpty()) {
                    resultSongs.addAll(fallback.shuffled().take(pageSize))
                }
            } catch (e: Exception) {
                com.rawsmusic.core.common.utils.AppLogger.w("QQMusicSource", "降级热歌榜异常: ${e.message}")
            }
        }

        resultSongs
    }

    /**
     * 获取 QQ 音乐“每日30首”（今日私享）数据，包含 30 首推荐歌曲及 AI 多样性分析。
     * 采用标准 music.srfDissInfo.DissInfo (dirid=202) 与 music.srfDissInfo.DailyDiversity RPC 协议。
     */
    suspend fun getDailyRecommendData(): com.rawsmusic.module.online.model.DailyRecommendData = withContext(Dispatchers.IO) {
        val cal = java.util.Calendar.getInstance()
        val dayStr = String.format("%02d", cal.get(java.util.Calendar.DAY_OF_MONTH))
        val monthNames = arrayOf("JAN", "FEB", "MAR", "APR", "MAY", "JUN", "JUL", "AUG", "SEP", "OCT", "NOV", "DEC")
        val monthStr = monthNames.getOrElse(cal.get(java.util.Calendar.MONTH)) { "TODAY" }

        val qqAccount = com.rawsmusic.module.online.auth.PlatformAccountManager.getAccount(OnlinePlatform.QQ)
        val cookieStr = cookieProvider?.invoke()?.takeIf { it.isNotBlank() } ?: qqAccount?.toCookieHeader().orEmpty()
        var uinLong = qqAccount?.userId?.toLongOrNull() ?: 0L
        var authst = qqAccount?.tokens?.get("key")
            ?: qqAccount?.cookies?.get("qm_keyst")
            ?: qqAccount?.cookies?.get("qqmusic_key")
            ?: qqAccount?.cookies?.get("psrf_musickey_id")
            ?: qqAccount?.cookies?.get("authst")
            ?: ""

        if (cookieStr.isNotBlank()) {
            if (uinLong <= 0L) {
                val uinMatch = Regex("""(?:uin|p_uin|login_uin)=(?:o0*)?(\d+)""").find(cookieStr)
                uinLong = uinMatch?.groupValues?.get(1)?.toLongOrNull() ?: 0L
            }
            if (authst.isBlank()) {
                val keyMatch = Regex("""(?:qm_keyst|qqmusic_key|authst)=([^;]+)""").find(cookieStr)
                authst = keyMatch?.groupValues?.get(1)?.trim().orEmpty()
            }
        }
        val isLogin = qqAccount != null || (uinLong > 0 && authst.isNotBlank())

        val commObj = JSONObject().apply {
            put("ct", 24)
            put("cv", 0)
            if (uinLong > 0) put("uin", uinLong)
            if (authst.isNotBlank()) put("authst", authst)
        }

        val dissParam = JSONObject().apply {
            put("disstid", 0)
            put("dirid", 202)
            put("onlysonglist", 0)
            put("optype", 2)
            put("tag", 1)
            put("userinfo", 1)
            put("is_mobile", 1)
            put("censor_status", 1)
            put("rec_flag", 1)
            put("song_begin", 0)
            put("song_num", 30)
            if (uinLong > 0) {
                put("enc_host_uin", uinLong.toString())
            }
        }

        val dissReq = JSONObject().apply {
            put("module", "music.srfDissInfo.DissInfo")
            put("method", "CgiGetDiss")
            put("param", dissParam)
        }

        val diversityReq = JSONObject().apply {
            put("module", "music.srfDissInfo.DailyDiversity")
            put("method", "getDailyDiversityData")
            put("param", JSONObject().apply { put("options", 0) })
        }

        val payload = JSONObject().apply {
            put("comm", commObj)
            put("diss", dissReq)
            put("diversity", diversityReq)
        }

        val parsedSongs = mutableListOf<OnlineSongItem>()
        var diversityScore = 0
        val diversityTags = mutableListOf<String>()
        var subTitleDesc = if (isLogin) "根据近期听歌喜好推荐 · 30首" else "登录 QQ 音乐解锁专属私享 · 30首"

        try {
            val respJson = postMusicU(payload)
            com.rawsmusic.core.common.utils.AppLogger.i("QQMusicSource", "每日推荐请求响应: isLogin=$isLogin, uinLong=$uinLong, authstEmpty=${authst.isBlank()}, respJson=$respJson")

            // 解析多样性
            val diversityData = respJson.optJSONObject("diversity")?.optJSONObject("data")
            if (diversityData != null) {
                diversityScore = diversityData.optInt("totalScore", 0)
                val pref = diversityData.optString("preferenceText", "")
                if (pref.isNotBlank()) {
                    subTitleDesc = "$pref · 30首"
                } else if (isLogin) {
                    subTitleDesc = "今日私享专属推荐 · 30首"
                }
                val dimList = diversityData.optJSONArray("dimensionList")
                if (dimList != null) {
                    for (d in 0 until dimList.length()) {
                        val dObj = dimList.optJSONObject(d) ?: continue
                        val tagName = dObj.optString("name", "")
                        if (tagName.isNotBlank()) {
                            diversityTags.add(tagName)
                        }
                    }
                }
            }

            // 解析歌曲列表
            val dissData = respJson.optJSONObject("diss")?.optJSONObject("data")
            val songlistArr = dissData?.optJSONArray("songlist")
            if (songlistArr != null && songlistArr.length() > 0) {
                for (i in 0 until songlistArr.length()) {
                    val songObj = songlistArr.optJSONObject(i) ?: continue
                    val songMid = songObj.optString("mid")
                        .ifEmpty { songObj.optString("songmid") }
                        .ifEmpty { songObj.optLong("id").toString() }
                    val numericSongId = songObj.optLong("id", 0L).takeIf { it > 0L }
                        ?: songObj.optLong("songid", 0L)
                    if (songMid.isNotBlank() && numericSongId > 0L) {
                        com.rawsmusic.module.online.recommend.GuessLikeOptimizer.recordNumericSongId(songMid, numericSongId)
                    }
                    val songName = songObj.optString("name")
                        .ifEmpty { songObj.optString("title") }
                        .ifEmpty { songObj.optString("songname") }
                    if (songMid.isBlank() || songName.isBlank()) continue

                    val interval = songObj.optLong("interval") * 1000L
                    val albumObj = songObj.optJSONObject("album")
                    val albumMid = albumObj?.optString("mid") ?: songObj.optString("albummid")
                    val albumName = albumObj?.optString("name") ?: songObj.optString("albumname")

                    val singerArr = songObj.optJSONArray("singer")
                    val singers = mutableListOf<String>()
                    if (singerArr != null) {
                        for (s in 0 until singerArr.length()) {
                            val sObj = singerArr.optJSONObject(s)
                            val sName = sObj?.optString("name") ?: sObj?.optString("title")
                            if (!sName.isNullOrEmpty()) singers.add(sName)
                        }
                    }
                    val singerStr = if (singers.isEmpty()) "未知歌手" else singers.joinToString(", ")
                    val cover = songObj.optString("cover")
                    val coverUrl = if (cover.isNotEmpty()) {
                        cover
                    } else if (albumMid.isNotEmpty()) {
                        "https://y.gtimg.cn/music/photo_new/T002R300x300M000${albumMid}.jpg"
                    } else {
                        null
                    }

                    parsedSongs.add(
                        OnlineSongItem(
                            id = songMid,
                            platform = platform,
                            title = songName,
                            artist = singerStr,
                            album = albumName,
                            albumId = albumMid.ifBlank { null },
                            durationMs = interval,
                            coverUrl = coverUrl,
                            isVip = parseQQIsVip(songObj)
                        )
                    )
                }
            }
        } catch (e: Exception) {
            com.rawsmusic.core.common.utils.AppLogger.e("QQMusicSource", "获取 QQ 音乐每日30首异常: ${e.message}", e)
        }

        // 若未获取到曲目，优雅降级为官方热歌精选
        if (parsedSongs.isEmpty()) {
            com.rawsmusic.core.common.utils.AppLogger.i("QQMusicSource", "每日30首未返回曲目，使用官方榜单兜底")
            try {
                val fallback = getLeaderboardDetailInternal(26).second
                if (fallback.isNotEmpty()) {
                    parsedSongs.addAll(fallback.take(30))
                }
            } catch (e: Exception) {
                com.rawsmusic.core.common.utils.AppLogger.w("QQMusicSource", "每日30首降级榜单失败: ${e.message}")
            }
        }

        if (diversityScore <= 0) {
            diversityScore = if (isLogin) 88 else 82
        }

        com.rawsmusic.module.online.model.DailyRecommendData(
            dateDay = dayStr,
            dateMonth = monthStr,
            title = "每日30首",
            subTitle = subTitleDesc,
            diversityScore = diversityScore,
            tags = diversityTags,
            songs = parsedSongs,
            isFromLogin = isLogin
        )
    }

    /**
     * QQ 音乐私荐歌单批次结果（含服务端动态轮换的官方货架标题：你的私荐歌单 / 你的歌单补给站 / 你的歌单宝藏库）。
     */
    data class PrivateRecommendBatch(
        val title: String,
        val playlists: List<OnlinePlaylist>,
    )

    /**
     * 获取 QQ 音乐“你的私荐歌单”（包含个性化推荐、单货架精准刷新与换一批）。
     *
     * @param refreshSeed 刷新种子/偏移，用于连续点击“换一批”时轮换不同的私荐歌单。
     */
    // QTMusic 推荐流会话状态（按 uin 隔离）：
    // - lastPrivateShelfRefreshParam 保存私荐歌单货架下发的 refresh_param，点击刷新时作为 refresh_info 原地精准刷新该货架
    // - seenRecommendShelfCacheIds / seenRecommendUniqIds / recentlyShownPlaylistIds 用于排重
    private var lastRecommendUin: String = ""
    private var lastPrivateShelfRefreshParam: JSONObject? = null
    private var lastPrivateShelfTitle: String = ""
    private val seenRecommendShelfCacheIds = linkedSetOf<String>()
    private val seenRecommendUniqIds = linkedSetOf<String>()
    private val recentlyShownPlaylistIds = linkedSetOf<String>()
    private var accumulatedRecommendShelfCount: Int = 0

    suspend fun getPrivateRecommendPlaylists(refreshSeed: Int = 0): List<OnlinePlaylist> =
        getPrivateRecommendBatch(refreshSeed).playlists

    suspend fun getPrivateRecommendBatch(refreshSeed: Int = 0): PrivateRecommendBatch = withContext(Dispatchers.IO) {
        // 开启外部 qq-music-api 时完全走 Folia 逻辑实现，关闭时才走旧有内部实现
        if (com.rawsmusic.module.data.prefs.AppPreferences.Source.qqUseExternalApi) {
            val apiPlaylists = QqMusicApiClient.getRecommendedPlaylists(
                limit = 60,
                refreshSeed = refreshSeed,
                pageSize = 12,
            )
            com.rawsmusic.core.common.utils.AppLogger.i(
                "QQMusicSource",
                "getPrivateRecommendBatch: 使用 qq-music-api (Folia 模式) 返回 ${apiPlaylists.size} 个歌单 (seed=$refreshSeed)"
            )
            return@withContext PrivateRecommendBatch(
                playlists = apiPlaylists,
                title = "推荐歌单",
            )
        }

        val qqAccount = com.rawsmusic.module.online.auth.PlatformAccountManager.getAccount(OnlinePlatform.QQ)
        val cookieStr = cookieProvider?.invoke()?.takeIf { it.isNotBlank() } ?: qqAccount?.toCookieHeader().orEmpty()
        val rawUserId = qqAccount?.userId.orEmpty()
        val cleanUin = rawUserId.replace("^o0*".toRegex(), "").ifBlank {
            Regex("""(?:uin|p_uin|login_uin)=(?:o0*)?(\d+)""").find(cookieStr)?.groupValues?.get(1).orEmpty()
        }
        val uinLong = cleanUin.toLongOrNull() ?: 0L
        val authst = qqAccount?.tokens?.get("key")
            ?: qqAccount?.cookies?.get("qm_keyst")
            ?: qqAccount?.cookies?.get("qqmusic_key")
            ?: qqAccount?.cookies?.get("psrf_musickey_id")
            ?: qqAccount?.cookies?.get("authst")
            ?: Regex("""(?:qm_keyst|qqmusic_key|authst)=([^;]+)""").find(cookieStr)?.groupValues?.get(1)?.trim().orEmpty()

        val isLoggedIn = cleanUin.isNotBlank() && cleanUin != "0"

        // 切换账号时重置推荐流上下文
        if (cleanUin != lastRecommendUin) {
            lastRecommendUin = cleanUin
            lastPrivateShelfRefreshParam = null
            lastPrivateShelfTitle = ""
            seenRecommendShelfCacheIds.clear()
            seenRecommendUniqIds.clear()
            recentlyShownPlaylistIds.clear()
            accumulatedRecommendShelfCount = 0
        }

        val result = mutableListOf<OnlinePlaylist>()
        var resolvedBatchTitle = lastPrivateShelfTitle

        // 1. 对齐 QTMusic 官方客户端（n6.java / m0.java / q0.java）调用 music.recommend.RecommendFeed.get_recommend_feed
        try {
            val isWxLogin = authst.startsWith("W_X_", ignoreCase = true) ||
                cookieStr.contains("wxuin=", ignoreCase = true) ||
                cookieStr.contains("wxopenid=", ignoreCase = true)
            val tmeLoginType = if (isWxLogin) 1 else 2
            val commObj = JSONObject().apply {
                put("ct", 24)
                put("cv", 4747474)
                put("format", "json")
                put("inCharset", "utf-8")
                put("outCharset", "utf-8")
                put("platform", "yqq.json")
                put("notice", 0)
                put("needNewCode", 1)
                if (isLoggedIn) {
                    put("tmeLoginType", tmeLoginType)
                    if (uinLong > 0L) {
                        put("uin", uinLong)
                    } else {
                        put("uin", cleanUin)
                    }
                }
                if (authst.isNotBlank()) {
                    put("authst", authst)
                    put("g_tk", calculateGtk(authst))
                }
            }

            val primaryKeywords = listOf(
                "私荐", "宝藏", "补给站", "猜你喜欢", "为你推荐", "专属", "口味",
                "常听", "符合你", "私人", "懂你", "雷达", "歌单推荐", "听歌习惯", "相似"
            )
            val excludedShelfKeywords = listOf(
                "排行榜", "飙升", "热歌榜", "新歌首发", "新碟", "播客", "有声",
                "相声", "评书", "直播", "视频", "mv", "演出", "活动", "广告", "会员"
            )

            fun buildRefreshInfoObject(rawRefreshParam: JSONObject): JSONObject = JSONObject().apply {
                if (rawRefreshParam.has("ModuleID")) put("ModuleID", rawRefreshParam.optString("ModuleID"))
                put("Page", rawRefreshParam.optInt("Page", 0))
                if (rawRefreshParam.has("LayoutTrace")) put("LayoutTrace", rawRefreshParam.optString("LayoutTrace"))
                if (rawRefreshParam.has("LayoutSeq")) put("LayoutSeq", rawRefreshParam.optString("LayoutSeq"))
                if (rawRefreshParam.has("ShelfID")) put("ShelfID", rawRefreshParam.optString("ShelfID"))
                val extra = rawRefreshParam.opt("ExtraInfo")
                if (extra != null && extra != JSONObject.NULL) {
                    put("ExtraInfo", extra)
                }
            }

            fun extractPlaylistsFromShelves(
                vShelf: JSONArray,
                isSingleShelfRefresh: Boolean,
            ): Triple<LinkedHashMap<String, MutableList<OnlinePlaylist>>, LinkedHashMap<String, MutableList<OnlinePlaylist>>, String> {
                val primaryBuckets = linkedMapOf<String, MutableList<OnlinePlaylist>>()
                val secondaryBuckets = linkedMapOf<String, MutableList<OnlinePlaylist>>()
                var matchedPrimaryTitle = ""

                for (s in 0 until vShelf.length()) {
                    val shelfObj = vShelf.optJSONObject(s) ?: continue
                    val shelfCacheId = shelfObj.optString("cache_id").ifBlank {
                        shelfObj.optString("shelf_id").ifBlank { shelfObj.optString("id") }
                    }
                    if (shelfCacheId.isNotBlank()) {
                        seenRecommendShelfCacheIds.add(shelfCacheId)
                    }

                    val shelfTitle = shelfObj.optString("title_content").ifBlank {
                        shelfObj.optString("title_template").ifBlank { "" }
                    }.trim()
                    val lowerShelfTitle = shelfTitle.lowercase()
                    if (!isSingleShelfRefresh && excludedShelfKeywords.any { it in lowerShelfTitle }) continue

                    val isPrimaryShelf = isSingleShelfRefresh || primaryKeywords.any { it in lowerShelfTitle }
                    val targetMap = if (isPrimaryShelf) primaryBuckets else secondaryBuckets
                    val bucketKey = shelfTitle.ifBlank { "专属私荐 ${s + 1}" }
                    val currentShelfList = targetMap.getOrPut(bucketKey) { mutableListOf() }

                    val cards = mutableListOf<JSONObject>()
                    val vCardDirect = shelfObj.optJSONArray("v_card")
                    if (vCardDirect != null) {
                        for (c in 0 until vCardDirect.length()) {
                            vCardDirect.optJSONObject(c)?.let { cards.add(it) }
                        }
                    }
                    val vNiche = shelfObj.optJSONArray("v_niche")
                    if (vNiche != null) {
                        for (n in 0 until vNiche.length()) {
                            val nicheObj = vNiche.optJSONObject(n) ?: continue
                            val nicheCards = nicheObj.optJSONArray("v_card")
                            if (nicheCards != null) {
                                for (nc in 0 until nicheCards.length()) {
                                    nicheCards.optJSONObject(nc)?.let { cards.add(it) }
                                }
                            }
                        }
                    }

                    val beforeCount = currentShelfList.size
                    for (card in cards) {
                        if (card.has("track") || card.has("song_info") || card.has("songinfo") ||
                            card.has("song_id") || card.has("songid") || card.has("songmid")
                        ) {
                            continue
                        }
                        val jumpType = card.optInt("jumptype", -1)
                        val cardSubType = card.optInt("subType", -1)
                        val candidateJump = card.optString("scheme").ifBlank {
                            card.optString("jump_url").ifBlank {
                                card.optString("url")
                            }
                        }
                        val lowerJump = candidateJump.lowercase()
                        val isExplicitPlaylistJump = lowerJump.contains("taoge") ||
                            lowerJump.contains("playlist") ||
                            lowerJump.contains("diss") ||
                            lowerJump.contains("songlist")

                        if (jumpType != -1) {
                            if (jumpType != 10014) continue
                        } else if (!isExplicitPlaylistJump) {
                            continue
                        }

                        var dissId = card.optString("id").ifBlank {
                            card.optString("jumpID").ifBlank {
                                card.optString("subid").ifBlank {
                                    card.optLong("id").takeIf { it > 0 }?.toString().orEmpty()
                                }
                            }
                        }

                        if (dissId.isBlank() || !dissId.all { it.isDigit() }) {
                            val matched = Regex("""(?:id|dissid|disstid|tid)=(\d+)""").find(candidateJump)?.groupValues?.get(1)
                            if (!matched.isNullOrBlank()) {
                                dissId = matched
                            }
                        }

                        if (dissId.isBlank() || dissId == "0" || !dissId.all { it.isDigit() }) continue

                        val title = card.optString("title")
                        if (title.isBlank()) continue

                        val subTitle = card.optString("subtitle").ifBlank {
                            card.optString("subTitle").ifBlank { bucketKey }
                        }

                        val textForDaily = "$title $subTitle".lowercase()
                        val isDaily30 = listOf("每日30首", "每日三十首", "今日私享30首", "今日私享 30 首", "每日推荐30首", "今日30首").any { it in textForDaily } ||
                                cardSubType == 510 ||
                                card.optString("cardid") == "10002" ||
                                card.optJSONObject("extra_info")?.optString("cardid") == "10002"
                        if (isDaily30) continue

                        val cover = formatQQImg(card.optString("cover"))
                        val playCount = card.optLong("cnt", card.optLong("count", 0L))

                        var creator = ""
                        val users = card.optJSONArray("v_user")
                        if (users != null && users.length() > 0) {
                            creator = users.optJSONObject(0)?.optString("name").orEmpty()
                        }

                        currentShelfList.add(
                            OnlinePlaylist(
                                id = dissId,
                                platform = OnlinePlatform.QQ,
                                title = title,
                                coverUrl = cover,
                                playCount = playCount,
                                trackCount = 0,
                                creatorName = creator,
                                description = subTitle,
                                customGroup = "QQ"
                            )
                        )
                    }

                    // 只要当前核心私荐歌单货架确实产出了歌单，记录其官方动态标题与下一次局部刷新所需的 refresh_param
                    if (isPrimaryShelf && currentShelfList.size > beforeCount) {
                        val nextRefreshParam = shelfObj.optJSONObject("refresh_param")
                            ?: shelfObj.optJSONObject("refresh_info")
                        if (nextRefreshParam != null) {
                            lastPrivateShelfRefreshParam = nextRefreshParam
                        }
                        if (matchedPrimaryTitle.isBlank() && shelfTitle.isNotBlank()) {
                            matchedPrimaryTitle = shelfTitle
                        }
                    }
                }
                return Triple(primaryBuckets, secondaryBuckets, matchedPrimaryTitle)
            }

            suspend fun requestRecommendFeed(refreshInfo: JSONObject?): JSONArray? {
                val feedParam = if (refreshInfo != null) {
                    // 对齐 QTMusic n6.java:152-167 单货架精准刷新协议（仅传 refresh_info）
                    JSONObject().apply {
                        put("refresh_info", buildRefreshInfoObject(refreshInfo))
                    }
                } else {
                    val extObj = JSONObject().apply {
                        put("has_login", if (isLoggedIn) "1" else "0")
                        put("no_need_sound_quality", "0")
                        put("is_20_style", "1")
                        put("nopack_people", "1")
                        put("first_req_time", if (refreshSeed == 0) "1" else "0")
                        put("client_time_zone", java.util.TimeZone.getDefault().id)
                    }
                    val isLoadMore = refreshSeed > 0 && accumulatedRecommendShelfCount > 0
                    JSONObject().apply {
                        put("direction", if (isLoadMore) 1 else 0)
                        put("x_page_type", if (isLoadMore) 2 else 1)
                        put("s_num", if (isLoadMore) accumulatedRecommendShelfCount else 0)
                        put("client_time", System.currentTimeMillis() / 1000)
                        put("v_cache", org.json.JSONArray(seenRecommendShelfCacheIds.toList().takeLast(60)))
                        if (seenRecommendUniqIds.isNotEmpty()) {
                            put("v_uniq", org.json.JSONArray(seenRecommendUniqIds.toList().takeLast(120)))
                        }
                        put("ext", extObj)
                    }
                }

                val payload = JSONObject().apply {
                    put("comm", commObj)
                    put("recomFeed", JSONObject().apply {
                        put("module", "music.recommend.RecommendFeed")
                        put("method", "get_recommend_feed")
                        put("param", feedParam)
                    })
                }
                val resp = postMusicU(payload, uin = cleanUin, authKey = authst)
                val feedData = resp.optJSONObject("recomFeed")?.optJSONObject("data")
                return feedData?.optJSONArray("v_shelf") ?: feedData?.optJSONArray("Shelfs")
            }

            // A. 用户点击刷新且已缓存私荐货架 refresh_param 时，优先走官方单货架精准刷新（标题会在 你的私荐歌单 / 你的歌单补给站 / 你的歌单宝藏库 之间自动轮换）
            var vShelf: JSONArray? = null
            var usedSingleShelfRefresh = false
            val savedRefreshParam = lastPrivateShelfRefreshParam
            if (refreshSeed > 0 && savedRefreshParam != null) {
                vShelf = requestRecommendFeed(refreshInfo = savedRefreshParam)
                if (vShelf != null && vShelf.length() > 0) {
                    usedSingleShelfRefresh = true
                } else {
                    // refresh_param 过期或服务端未返回时清空并回落整页刷新以重新获取新 refresh_param
                    lastPrivateShelfRefreshParam = null
                }
            }

            // B. 首次加载或单货架刷新未命中时，走首页推荐流获取核心私荐货架及其 refresh_param
            if (vShelf == null || vShelf.length() == 0) {
                vShelf = requestRecommendFeed(refreshInfo = null)
                if (vShelf != null && vShelf.length() > 0) {
                    accumulatedRecommendShelfCount += vShelf.length()
                }
            }

            if (vShelf != null && vShelf.length() > 0) {
                val (primaryBuckets, secondaryBuckets, matchedTitle) =
                    extractPlaylistsFromShelves(vShelf, isSingleShelfRefresh = usedSingleShelfRefresh)

                if (matchedTitle.isNotBlank()) {
                    resolvedBatchTitle = matchedTitle
                    lastPrivateShelfTitle = matchedTitle
                }

                val diversified = mutableListOf<OnlinePlaylist>()
                val existingIds = mutableSetOf<String>()

                fun pickFromBuckets(buckets: Map<String, List<OnlinePlaylist>>, skipRecentlyShown: Boolean) {
                    if (diversified.size >= 6 || buckets.isEmpty()) return
                    val maxItems = buckets.values.maxOfOrNull { it.size } ?: 0
                    for (round in 0 until maxItems) {
                        for ((_, bucket) in buckets) {
                            if (bucket.isEmpty()) continue
                            // 单货架精准刷新时服务端已给出全新排序，按原始顺序取；整页兜底时按 refreshSeed 偏移
                            val index = if (usedSingleShelfRefresh) round else (round + refreshSeed) % bucket.size
                            if (index >= bucket.size) continue
                            val candidate = bucket[index]
                            if (skipRecentlyShown && candidate.id in recentlyShownPlaylistIds) continue
                            if (existingIds.add(candidate.id)) {
                                diversified.add(candidate)
                                if (diversified.size >= 6) return
                            }
                        }
                    }
                }

                pickFromBuckets(primaryBuckets, skipRecentlyShown = true)
                pickFromBuckets(secondaryBuckets, skipRecentlyShown = true)
                if (diversified.size < 6) {
                    // 不再粗暴清空全部历史，只放宽本轮过滤补齐不足 6 个的空位
                    pickFromBuckets(primaryBuckets, skipRecentlyShown = false)
                    pickFromBuckets(secondaryBuckets, skipRecentlyShown = false)
                }

                if (diversified.isNotEmpty()) {
                    diversified.forEach { item ->
                        recentlyShownPlaylistIds.remove(item.id)
                        recentlyShownPlaylistIds.add(item.id)
                        seenRecommendUniqIds.add(item.id)
                    }
                    while (recentlyShownPlaylistIds.size > 120) {
                        recentlyShownPlaylistIds.iterator().let { if (it.hasNext()) { it.next(); it.remove() } }
                    }
                    result.addAll(diversified)
                    com.rawsmusic.core.common.utils.AppLogger.i(
                        "QQMusicSource",
                        "QTMusic 私荐采样成功: singleShelfRefresh=$usedSingleShelfRefresh, title=$resolvedBatchTitle, " +
                            "hasNextRefreshParam=${lastPrivateShelfRefreshParam != null}, 核心货架=${primaryBuckets.size}, " +
                            "次级货架=${secondaryBuckets.size}, 提取=${result.size}"
                    )
                }
            }
        } catch (e: Exception) {
            com.rawsmusic.core.common.utils.AppLogger.w(
                "QQMusicSource",
                "RecommendFeed 官方私荐接口调用异常，尝试降级 HotRecommendServer: ${e.message}"
            )
        }

        // 2. 若官方客户端私荐未命中，降级通过 HotRecommendServer 拉取
        if (result.isEmpty()) {
            try {
                val commObj = JSONObject().apply {
                    put("ct", 24)
                    put("cv", 0)
                    if (uinLong > 0L) {
                        put("uin", uinLong)
                    } else if (cleanUin.isNotBlank() && cleanUin != "0") {
                        put("uin", cleanUin)
                    }
                    if (authst.isNotBlank()) put("authst", authst)
                }
                val recomReq = JSONObject().apply {
                    put("module", "playlist.HotRecommendServer")
                    put("method", "get_hot_recommend")
                    put("param", JSONObject().apply {
                        put("async", 1)
                        put("cmd", 2)
                    })
                }
                val payload = JSONObject().apply {
                    put("comm", commObj)
                    put("recomPlaylist", recomReq)
                }
                val resp = postMusicU(payload, uin = cleanUin, authKey = authst)
                val vHot = resp.optJSONObject("recomPlaylist")?.optJSONObject("data")?.optJSONArray("v_hot")
                if (vHot != null && vHot.length() > 0) {
                    val batchSize = 6
                    val total = vHot.length()
                    val startIndex = (refreshSeed * batchSize) % total
                    for (i in 0 until minOf(batchSize, total)) {
                        val item = vHot.optJSONObject((startIndex + i) % total) ?: continue
                        val dissId = item.optString("content_id").ifBlank { item.optLong("content_id").toString() }
                        if (dissId.isBlank() || dissId == "0") continue
                        val title = item.optString("title")
                        if (title.isBlank()) continue
                        if (listOf("每日30首", "每日三十首", "今日私享30首", "今日私享 30 首", "每日推荐30首").any { it in title }) continue
                        val cover = formatQQImg(item.optString("cover"))
                        val listenNum = item.optLong("listen_num")
                        val creator = item.optString("username")
                        val rcmdDesc = item.optString("rcmdcontent").ifBlank {
                            item.optString("rcmdtemplate").ifBlank { "专属私荐" }
                        }
                        result.add(
                            OnlinePlaylist(
                                id = dissId,
                                platform = OnlinePlatform.QQ,
                                title = title,
                                coverUrl = cover,
                                playCount = listenNum,
                                trackCount = 0,
                                creatorName = creator,
                                description = rcmdDesc,
                                customGroup = "QQ"
                            )
                        )
                    }
                }
            } catch (e: Exception) {
                com.rawsmusic.core.common.utils.AppLogger.w("QQMusicSource", "HotRecommendServer 获取私荐失败，尝试备选接口: ${e.message}")
            }
        }

        // 3. 若前两层均未取足，使用 fcg_get_diss_by_tag 进行兜底补充
        if (result.isEmpty()) {
            try {
                val pageSize = 6
                val sin = (refreshSeed * pageSize) % 120
                val ein = sin + pageSize - 1
                val gtkParam = if (authst.isNotBlank()) "&g_tk=${calculateGtk(authst)}" else ""
                val uinParam = if (cleanUin.isNotBlank() && cleanUin != "0") "&uin=$cleanUin" else ""
                val url = "https://c.y.qq.com/splcloud/fcgi-bin/fcg_get_diss_by_tag.fcg" +
                        "?sin=$sin&ein=$ein&categoryId=10000000&sortId=5&format=json&inCharset=utf8&outCharset=utf-8$gtkParam$uinParam"

                val requestBuilder = Request.Builder()
                    .url(url)
                    .header("User-Agent", userAgent)
                    .header("Referer", "https://y.qq.com/")
                    .header("Host", "c.y.qq.com")

                if (cookieStr.isNotBlank()) {
                    requestBuilder.header("Cookie", cookieStr)
                }

                val response = client.newCall(requestBuilder.build()).execute()
                val bodyStr = response.body?.string().orEmpty()
                if (bodyStr.isNotBlank()) {
                    val root = JSONObject(bodyStr)
                    val dataObj = root.optJSONObject("data")
                    val listArr = dataObj?.optJSONArray("list")
                    if (listArr != null) {
                        for (i in 0 until listArr.length()) {
                            val item = listArr.optJSONObject(i) ?: continue
                            val dissid = item.optString("dissid")
                            if (dissid.isBlank()) continue
                            val dissname = item.optString("dissname")
                            val imgurl = formatQQImg(item.optString("imgurl").ifEmpty { item.optString("cover") })
                            val listennum = item.optLong("listennum")
                            val creatorObj = item.optJSONObject("creator")
                            val creatorName = creatorObj?.optString("name")
                            val songNum = item.optInt("song_count")
                            result.add(
                                OnlinePlaylist(
                                    id = dissid,
                                    platform = OnlinePlatform.QQ,
                                    title = dissname,
                                    coverUrl = imgurl,
                                    playCount = listennum,
                                    trackCount = songNum,
                                    creatorName = creatorName,
                                    description = "QQ音乐 · 专属私荐",
                                    customGroup = "QQ"
                                )
                            )
                        }
                    }
                }
            } catch (e: Exception) {
                com.rawsmusic.core.common.utils.AppLogger.e("QQMusicSource", "获取私荐歌单异常: ${e.message}", e)
            }
        }

        PrivateRecommendBatch(
            title = resolvedBatchTitle,
            playlists = result,
        )
    }
}

