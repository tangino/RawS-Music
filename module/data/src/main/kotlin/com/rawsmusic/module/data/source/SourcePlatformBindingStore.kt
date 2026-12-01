package com.rawsmusic.module.data.source

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.rawsmusic.module.data.prefs.AppPreferences
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 寻源绑定可选平台定义（平台 ID 与 `OnlinePlatform.id` 逐字对齐）。
 */
data class BindableSourcePlatform(
    val id: String,
    val displayName: String,
)

/** 歌手级寻源平台绑定规则。 */
data class ArtistPlatformBinding(
    val artist: String,
    val platformId: String,
    val updatedAtMs: Long = System.currentTimeMillis(),
)

/** 单曲级寻源平台绑定规则（优先级高于歌手绑定）。 */
data class SongPlatformBinding(
    val title: String,
    val artist: String,
    val platformId: String,
    val updatedAtMs: Long = System.currentTimeMillis(),
)

/** 绑定规则快照。 */
data class SourcePlatformBindingsSnapshot(
    val artistBindings: List<ArtistPlatformBinding> = emptyList(),
    val songBindings: List<SongPlatformBinding> = emptyList(),
)

/**
 * 歌手 / 单曲寻源平台绑定持久化存储。
 *
 * 匹配优先级：**单曲绑定 > 歌手绑定 > 默认寻源策略**。
 * 规则以显式 JSON 格式落盘至 MMKV，并供云端设置同步直接序列化复用。
 */
object SourcePlatformBindingStore {

    val supportedPlatforms: List<BindableSourcePlatform> = listOf(
        BindableSourcePlatform(id = "wy", displayName = "网易云音乐"),
        BindableSourcePlatform(id = "tx", displayName = "QQ 音乐"),
        BindableSourcePlatform(id = "kg", displayName = "酷狗音乐"),
        BindableSourcePlatform(id = "kw", displayName = "酷我音乐"),
        BindableSourcePlatform(id = "mg", displayName = "咪咕音乐"),
    )

    private val artistSplitRegex = Regex("\\s*[/、,&×;；]+\\s*")
    private val multiSpaceRegex = Regex("\\s+")

    private val changeListeners = CopyOnWriteArrayList<() -> Unit>()

    private val mutableBindings = MutableStateFlow(loadFromPreferences())
    val bindings: StateFlow<SourcePlatformBindingsSnapshot> = mutableBindings.asStateFlow()

    fun addOnChangedListener(listener: () -> Unit) {
        if (!changeListeners.contains(listener)) {
            changeListeners.add(listener)
        }
    }

    fun platformDisplayName(platformId: String?): String {
        val normalized = normalizePlatformId(platformId) ?: return ""
        return supportedPlatforms.firstOrNull { it.id == normalized }?.displayName ?: normalized
    }

    /** 将平台码或别名规范化为标准 ID（wy / tx / kg / kw / mg），非法值返回 null。 */
    fun normalizePlatformId(raw: String?): String? {
        val value = raw?.trim()?.lowercase(Locale.ROOT).orEmpty()
        return when (value) {
            "wy", "netease", "cloudmusic", "163" -> "wy"
            "tx", "qq", "qqmusic" -> "tx"
            "kg", "kugou" -> "kg"
            "kw", "kuwo" -> "kw"
            "mg", "migu" -> "mg"
            else -> null
        }
    }

    /** 将联合歌手字符串拆分为去重后的单歌手展示名列表，用于 UI 快捷选择与规则匹配。 */
    fun splitArtistNames(artist: String): List<String> {
        val trimmed = artist.trim()
        if (trimmed.isEmpty()) return emptyList()
        val parts = artistSplitRegex.split(trimmed)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinctBy { normalizeKey(it) }
        return if (parts.isEmpty()) listOf(trimmed) else parts
    }

    /** 绑定歌手到指定寻源平台（同歌手重复绑定自动覆盖更新）。 */
    @Synchronized
    fun bindArtist(artist: String, platformId: String): Boolean {
        val cleanArtist = artist.trim()
        val normalizedPlatform = normalizePlatformId(platformId) ?: return false
        if (cleanArtist.isEmpty()) return false
        val targetKey = normalizeKey(cleanArtist)
        val now = System.currentTimeMillis()
        val current = mutableBindings.value
        val updated = (current.artistBindings.filterNot { normalizeKey(it.artist) == targetKey } +
            ArtistPlatformBinding(cleanArtist, normalizedPlatform, now))
            .sortedByDescending { it.updatedAtMs }
        commit(current.copy(artistBindings = updated))
        return true
    }

    /** 取消指定歌手的寻源平台绑定。 */
    @Synchronized
    fun removeArtistBinding(artist: String): Boolean {
        val targetKey = normalizeKey(artist)
        if (targetKey.isEmpty()) return false
        val current = mutableBindings.value
        val filtered = current.artistBindings.filterNot { normalizeKey(it.artist) == targetKey }
        if (filtered.size == current.artistBindings.size) return false
        commit(current.copy(artistBindings = filtered))
        return true
    }

    /** 绑定单曲到指定寻源平台（按标准化歌名+歌手去重覆盖）。 */
    @Synchronized
    fun bindSong(title: String, artist: String, platformId: String): Boolean {
        val cleanTitle = title.trim()
        val cleanArtist = artist.trim()
        val normalizedPlatform = normalizePlatformId(platformId) ?: return false
        if (cleanTitle.isEmpty()) return false
        val targetKey = songMatchKey(cleanTitle, cleanArtist)
        val now = System.currentTimeMillis()
        val current = mutableBindings.value
        val updated = (current.songBindings.filterNot { songMatchKey(it.title, it.artist) == targetKey } +
            SongPlatformBinding(cleanTitle, cleanArtist, normalizedPlatform, now))
            .sortedByDescending { it.updatedAtMs }
        commit(current.copy(songBindings = updated))
        return true
    }

    /** 取消指定单曲的寻源平台绑定。 */
    @Synchronized
    fun removeSongBinding(title: String, artist: String): Boolean {
        val targetKey = songMatchKey(title, artist)
        if (targetKey.isEmpty()) return false
        val current = mutableBindings.value
        val filtered = current.songBindings.filterNot { songMatchKey(it.title, it.artist) == targetKey }
        if (filtered.size == current.songBindings.size) return false
        commit(current.copy(songBindings = filtered))
        return true
    }

    /** 清空全部歌手与单曲绑定规则。 */
    @Synchronized
    fun clearAll() {
        val current = mutableBindings.value
        if (current.artistBindings.isEmpty() && current.songBindings.isEmpty()) return
        commit(SourcePlatformBindingsSnapshot())
    }

    /** 查询指定单曲是否直接绑定了寻源平台（不含歌手继承）。 */
    fun findSongBinding(title: String, artist: String): SongPlatformBinding? {
        val cleanTitle = title.trim()
        if (cleanTitle.isEmpty()) return null
        val snapshot = mutableBindings.value
        val exactKey = songMatchKey(cleanTitle, artist)
        snapshot.songBindings.firstOrNull { songMatchKey(it.title, it.artist) == exactKey }?.let { return it }
        // 若单曲绑定时未填歌手，则允许仅按歌名命中
        val titleOnlyKey = songMatchKey(cleanTitle, "")
        return snapshot.songBindings.firstOrNull { songMatchKey(it.title, it.artist) == titleOnlyKey }
    }

    /** 查询指定歌手串命中的歌手绑定规则（支持联合歌手拆分匹配）。 */
    fun findArtistBinding(artist: String): ArtistPlatformBinding? {
        val cleanArtist = artist.trim()
        if (cleanArtist.isEmpty()) return null
        val snapshot = mutableBindings.value
        if (snapshot.artistBindings.isEmpty()) return null
        val fullKey = normalizeKey(cleanArtist)
        snapshot.artistBindings.firstOrNull { normalizeKey(it.artist) == fullKey }?.let { return it }
        val individualKeys = splitArtistNames(cleanArtist).map { normalizeKey(it) }.toSet()
        if (individualKeys.isEmpty()) return null
        return snapshot.artistBindings.firstOrNull { normalizeKey(it.artist) in individualKeys }
    }

    /**
     * 解析一首歌最终生效的绑定寻源平台 ID（wy/tx/kg/kw/mg）。
     * 优先级：单曲绑定 > 歌手绑定 > null（使用默认寻源策略）。
     */
    fun resolveBoundPlatformId(title: String, artist: String): String? {
        findSongBinding(title, artist)?.let { return it.platformId }
        findArtistBinding(artist)?.let { return it.platformId }
        return null
    }

    /** 用云端同步下来的快照替换或合并本地绑定规则。 */
    @Synchronized
    fun applySnapshot(
        incoming: SourcePlatformBindingsSnapshot,
        merge: Boolean = false,
    ): SourcePlatformBindingsSnapshot {
        val sanitizedArtists = sanitizeArtists(incoming.artistBindings)
        val sanitizedSongs = sanitizeSongs(incoming.songBindings)
        val next = if (!merge) {
            SourcePlatformBindingsSnapshot(
                artistBindings = sanitizedArtists,
                songBindings = sanitizedSongs,
            )
        } else {
            val current = mutableBindings.value
            val artistMap = linkedMapOf<String, ArtistPlatformBinding>()
            current.artistBindings.forEach { artistMap[normalizeKey(it.artist)] = it }
            sanitizedArtists.forEach { artistMap[normalizeKey(it.artist)] = it }

            val songMap = linkedMapOf<String, SongPlatformBinding>()
            current.songBindings.forEach { songMap[songMatchKey(it.title, it.artist)] = it }
            sanitizedSongs.forEach { songMap[songMatchKey(it.title, it.artist)] = it }

            SourcePlatformBindingsSnapshot(
                artistBindings = artistMap.values.sortedByDescending { it.updatedAtMs },
                songBindings = songMap.values.sortedByDescending { it.updatedAtMs },
            )
        }
        commit(next)
        return next
    }

    fun encodeSnapshotToJsonObject(snapshot: SourcePlatformBindingsSnapshot): JsonObject =
        JsonObject().apply {
            addProperty("version", 1)
            add("artists", JsonArray().apply {
                snapshot.artistBindings.forEach { item ->
                    add(JsonObject().apply {
                        addProperty("artist", item.artist)
                        addProperty("platformId", item.platformId)
                        addProperty("updatedAtMs", item.updatedAtMs)
                    })
                }
            })
            add("songs", JsonArray().apply {
                snapshot.songBindings.forEach { item ->
                    add(JsonObject().apply {
                        addProperty("title", item.title)
                        addProperty("artist", item.artist)
                        addProperty("platformId", item.platformId)
                        addProperty("updatedAtMs", item.updatedAtMs)
                    })
                }
            })
        }

    fun decodeSnapshotFromJsonObject(root: JsonObject?): SourcePlatformBindingsSnapshot {
        if (root == null) return SourcePlatformBindingsSnapshot()
        val artists = root.get("artists")
            ?.takeIf { it.isJsonArray }
            ?.asJsonArray
            ?.mapNotNull { it.asObjectOrNull()?.toArtistBinding() }
            .orEmpty()
        val songs = root.get("songs")
            ?.takeIf { it.isJsonArray }
            ?.asJsonArray
            ?.mapNotNull { it.asObjectOrNull()?.toSongBinding() }
            .orEmpty()
        return SourcePlatformBindingsSnapshot(
            artistBindings = sanitizeArtists(artists),
            songBindings = sanitizeSongs(songs),
        )
    }

    fun encodeSnapshot(snapshot: SourcePlatformBindingsSnapshot): String =
        encodeSnapshotToJsonObject(snapshot).toString()

    fun decodeSnapshot(json: String): SourcePlatformBindingsSnapshot {
        if (json.isBlank()) return SourcePlatformBindingsSnapshot()
        return runCatching {
            val parsed = JsonParser.parseString(json)
            if (parsed.isJsonObject) decodeSnapshotFromJsonObject(parsed.asJsonObject)
            else SourcePlatformBindingsSnapshot()
        }.getOrDefault(SourcePlatformBindingsSnapshot())
    }

    private fun commit(next: SourcePlatformBindingsSnapshot) {
        mutableBindings.value = next
        runCatching {
            AppPreferences.Source.platformBindingsJson = encodeSnapshot(next)
        }
        changeListeners.forEach { listener ->
            runCatching { listener() }
        }
    }

    private fun loadFromPreferences(): SourcePlatformBindingsSnapshot = runCatching {
        decodeSnapshot(AppPreferences.Source.platformBindingsJson)
    }.getOrDefault(SourcePlatformBindingsSnapshot())

    private fun sanitizeArtists(list: List<ArtistPlatformBinding>): List<ArtistPlatformBinding> {
        val map = linkedMapOf<String, ArtistPlatformBinding>()
        list.forEach { item ->
            val artist = item.artist.trim()
            val platform = normalizePlatformId(item.platformId) ?: return@forEach
            if (artist.isEmpty()) return@forEach
            val key = normalizeKey(artist)
            val prev = map[key]
            if (prev == null || item.updatedAtMs >= prev.updatedAtMs) {
                map[key] = item.copy(artist = artist, platformId = platform)
            }
        }
        return map.values.sortedByDescending { it.updatedAtMs }
    }

    private fun sanitizeSongs(list: List<SongPlatformBinding>): List<SongPlatformBinding> {
        val map = linkedMapOf<String, SongPlatformBinding>()
        list.forEach { item ->
            val title = item.title.trim()
            val artist = item.artist.trim()
            val platform = normalizePlatformId(item.platformId) ?: return@forEach
            if (title.isEmpty()) return@forEach
            val key = songMatchKey(title, artist)
            val prev = map[key]
            if (prev == null || item.updatedAtMs >= prev.updatedAtMs) {
                map[key] = item.copy(title = title, artist = artist, platformId = platform)
            }
        }
        return map.values.sortedByDescending { it.updatedAtMs }
    }

    private fun normalizeKey(raw: String): String =
        raw.trim().lowercase(Locale.ROOT).replace(multiSpaceRegex, " ")

    private fun songMatchKey(title: String, artist: String): String {
        val normTitle = normalizeKey(title)
        if (normTitle.isEmpty()) return ""
        val normArtist = normalizeKey(artist)
        return "$normTitle||$normArtist"
    }

    private fun JsonElement.asObjectOrNull(): JsonObject? =
        if (isJsonObject) asJsonObject else null

    private fun JsonObject.string(name: String): String =
        get(name)?.takeUnless(JsonElement::isJsonNull)?.let {
            runCatching { it.asString }.getOrNull()
        }?.trim().orEmpty()

    private fun JsonObject.long(name: String, fallback: Long): Long =
        get(name)?.takeUnless(JsonElement::isJsonNull)?.let {
            runCatching { it.asLong }.getOrNull()
        } ?: fallback

    private fun JsonObject.toArtistBinding(): ArtistPlatformBinding? {
        val artist = string("artist")
        val platform = normalizePlatformId(string("platformId")) ?: return null
        if (artist.isEmpty()) return null
        return ArtistPlatformBinding(
            artist = artist,
            platformId = platform,
            updatedAtMs = long("updatedAtMs", 0L),
        )
    }

    private fun JsonObject.toSongBinding(): SongPlatformBinding? {
        val title = string("title")
        val artist = string("artist")
        val platform = normalizePlatformId(string("platformId")) ?: return null
        if (title.isEmpty()) return null
        return SongPlatformBinding(
            title = title,
            artist = artist,
            platformId = platform,
            updatedAtMs = long("updatedAtMs", 0L),
        )
    }
}
