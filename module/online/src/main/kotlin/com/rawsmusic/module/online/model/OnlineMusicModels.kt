package com.rawsmusic.module.online.model

/**
 * 在线音源平台。
 *
 * 注意：[id] 会被写进数据库与云同步 JSON（形如 `online://<id>/<songId>`），
 * **不要随意改动已有取值**，否则会与既有数据、以及 OrBitPlayer 侧写入的备份失配。
 */
enum class OnlinePlatform(val id: String, val displayName: String) {
    NETEASE("netease", "网易云音乐"),
    QQ("qq", "QQ 音乐"),
    KUGOU("kugou", "酷狗音乐"),
    KUWO("kuwo", "酷我音乐"),
    MIGU("migu", "咪咕音乐");

    companion object {
        /** 宽松查找：兼容大小写、洛雪短码（wy/tx/kg/kw/mg）与常见平台别名。 */
        fun fromId(id: String?): OnlinePlatform? {
            val normalized = id?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
            return when (normalized) {
                "netease", "wy", "163", "cloudmusic" -> NETEASE
                "qq", "tx", "qqmusic", "tencent" -> QQ
                "kugou", "kg" -> KUGOU
                "kuwo", "kw" -> KUWO
                "migu", "mg" -> MIGU
                else -> entries.firstOrNull { it.id.equals(normalized, ignoreCase = true) }
            }
        }
    }
}

/** 歌单分类排序选项（例如 QQ 音乐的 推荐=5 / 最新=2）。 */
data class OnlinePlaylistSort(
    val id: String,
    val name: String,
)

/** 歌单分类标签。 */
data class OnlinePlaylistTag(
    val id: String,
    val name: String,
    val category: String = "默认",
    val sorts: List<OnlinePlaylistSort> = emptyList(),
)

/** 在线歌单概览信息。 */
data class OnlinePlaylist(
    val id: String,
    val platform: OnlinePlatform,
    val title: String,
    val coverUrl: String,
    val playCount: Long = 0,
    val trackCount: Int = 0,
    val creatorName: String? = null,
    val creatorAvatarUrl: String? = null,
    val description: String? = null,
    val customGroup: String = "默认",
)

/** 在线歌单内的歌曲项。 */
data class OnlineSongItem(
    val id: String,
    val platform: OnlinePlatform,
    val title: String,
    val artist: String,
    val album: String,
    val albumId: String? = null,
    val durationMs: Long = 0,
    val coverUrl: String? = null,
    val isVip: Boolean = false,
)

/** 官方排行榜信息。 */
data class OnlineLeaderboard(
    val id: String,
    val platform: OnlinePlatform,
    val title: String,
    val coverUrl: String,
    val updateFrequency: String? = null,
    val topSongsPreview: List<String> = emptyList(),
)

/** 在线歌手分类标签。 */
data class OnlineArtistCategory(
    val id: String,
    val name: String,
    val area: String? = null,
    val type: String? = null,
)

/** 在线歌手概览信息。 */
data class OnlineArtist(
    val id: String,
    val platform: OnlinePlatform,
    val name: String,
    val avatarUrl: String,
    val songCount: Int = 0,
    val albumCount: Int = 0,
    val mvCount: Int = 0,
    val fansCount: Long = 0L,
    val description: String? = null,
    val alias: List<String> = emptyList(),
)

/** 在线专辑概览信息。 */
data class OnlineAlbum(
    val id: String,
    val platform: OnlinePlatform,
    val title: String,
    val coverUrl: String,
    val artist: String,
    val artistId: String? = null,
    val songCount: Int = 0,
    val publishTime: String? = null,
    val company: String? = null,
    val description: String? = null,
)

/** 在线歌手完整详情（包含热门歌曲与专辑列表）。 */
data class OnlineArtistDetail(
    val artist: OnlineArtist,
    val hotSongs: List<OnlineSongItem> = emptyList(),
    val albums: List<OnlineAlbum> = emptyList(),
)

/** 每日30首（今日私享）聚合数据模型 */
data class DailyRecommendData(
    val dateDay: String,
    val dateMonth: String,
    val title: String = "每日30首",
    val subTitle: String = "根据近期喜好每日更新 · 30首",
    val diversityScore: Int = 0,
    val tags: List<String> = emptyList(),
    val songs: List<OnlineSongItem> = emptyList(),
    val isFromLogin: Boolean = false,
)

