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

    private val artistSplitRegex = Regex("\\s*(?:[/\\\\、,，&×;；|+]+|\\b(?:feat\\.?|ft\\.?)(?=\\s|$))\\s*", RegexOption.IGNORE_CASE)
    private val bracketContentRegex = Regex("[（(]([^()（）]+)[）)]")
    private val audioExtSuffixRegex = Regex("\\.(?:mp3|flac|wav|m4a|aac|ogg|opus|ape|wma|dsf|dff)$", RegexOption.IGNORE_CASE)
    private val titleDashSplitRegex = Regex("\\s*[-—–－]+\\s*")
    private val multiSpaceRegex = Regex("\\s+")

    /** 常用华语歌手/曲目繁简高频字兜底表（覆盖 JVM 单测与低版本 Android 无 ICU Transliterator 场景）。 */
    private val traditionalToSimplifiedFallback: Map<Char, Char> = mapOf(
        '詠' to '咏', '陳' to '陈', '倫' to '伦', '張' to '张', '學' to '学',
        '鄧' to '邓', '國' to '国', '榮' to '荣', '憶' to '忆', '蓮' to '莲',
        '劉' to '刘', '華' to '华', '孫' to '孙', '楊' to '杨', '謝' to '谢',
        '鋒' to '锋', '譚' to '谭', '麟' to '麟', '葉' to '叶', '蒨' to '倩',
        '蘇' to '苏', '綠' to '绿', '傑' to '杰', '盧' to '卢', '廣' to '广',
        '許' to '许', '謙' to '谦', '榮' to '荣', '趙' to '赵', '傳' to '传',
        '齊' to '齐', '鄭' to '郑', '秀' to '秀', '黃' to '黄', '貫' to '贯',
        '駒' to '驹', '萬' to '万', '麗' to '丽', '愛' to '爱', '夢' to '梦',
        '風' to '风', '雲' to '云', '雨' to '雨', '淚' to '泪', '歡' to '欢',
        '樂' to '乐', '聲' to '声', '聽' to '听', '說' to '说', '話' to '话',
        '時' to '时', '間' to '间', '過' to '过', '這' to '这', '個' to '个',
        '來' to '来', '還' to '还', '點' to '点', '開' to '开', '關' to '关',
        '門' to '门', '問' to '问', '題' to '题', '無' to '无', '與' to '与',
        '為' to '为', '對' to '对', '錯' to '错', '誰' to '谁', '讓' to '让',
        '給' to '给', '邊' to '边', '遠' to '远', '離' to '离', '別' to '别',
        '戀' to '恋', '傷' to '伤', '痛' to '痛', '飛' to '飞', '鳥' to '鸟',
        '魚' to '鱼', '龍' to '龙', '馬' to '马', '車' to '车', '東' to '东',
        '書' to '书', '畫' to '画', '詩' to '诗', '詞' to '词', '歌' to '歌',
        '曲' to '曲', '舊' to '旧', '新' to '新', '鮮' to '鲜', '紅' to '红',
        '藍' to '蓝', '黑' to '黑', '白' to '白', '夜' to '夜', '星' to '星',
        '陽' to '阳', '陰' to '阴', '晴' to '晴', '霧' to '雾', '電' to '电',
        '影' to '影', '劇' to '剧', '戲' to '戏', '場' to '场', '燈' to '灯',
        '火' to '火', '煙' to '烟', '酒' to '酒', '歲' to '岁', '年' to '年',
        '雙' to '双', '單' to '单', '獨' to '独', '孤' to '孤', '寂' to '寂',
        '寞' to '寞', '溫' to '温', '柔' to '柔', '輕' to '轻', '重' to '重',
        '長' to '长', '短' to '短', '頭' to '头', '髮' to '发', '臉' to '脸',
        '眼' to '眼', '睛' to '睛', '心' to '心', '靈' to '灵', '魂' to '魂',
        '體' to '体', '氣' to '气', '機' to '机', '會' to '会', '見' to '见',
        '親' to '亲', '覺' to '觉', '記' to '记', '忘' to '忘', '懷' to '怀',
        '念' to '念', '願' to '愿', '望' to '望', '實' to '实', '現' to '现',
        '發' to '发', '覺' to '觉', '變' to '变', '轉' to '转', '動' to '动',
        '靜' to '静', '響' to '响', '終' to '终', '結' to '结', '續' to '续',
        '線' to '线', '網' to '网', '絡' to '络', '銀' to '银', '鐵' to '铁',
        '鐘' to '钟', '鋼' to '钢', '琴' to '琴', '節' to '节', '奏' to '奏',
    )

    private val icuTraditionalToSimplified: Any? by lazy {
        if (android.os.Build.VERSION.SDK_INT >= 29) {
            runCatching {
                val clazz = Class.forName("android.icu.text.Transliterator")
                val getInstance = clazz.getMethod("getInstance", String::class.java)
                getInstance.invoke(null, "Traditional-Simplified")
            }.getOrNull()
        } else {
            null
        }
    }

    private val icuTransliterateMethod by lazy {
        icuTraditionalToSimplified?.let { instance ->
            runCatching {
                instance.javaClass.getMethod("transliterate", String::class.java)
            }.getOrNull()
        }
    }

    private val changeListeners = CopyOnWriteArrayList<() -> Unit>()

    @Volatile
    private var loadedFromPrefs = false

    private val mutableBindings = MutableStateFlow(loadFromPreferences())
    val bindings: StateFlow<SourcePlatformBindingsSnapshot>
        get() {
            ensureLoadedFromPreferences()
            return mutableBindings.asStateFlow()
        }

    /** 防止进程极早期（MMKV 初始化前）首次访问读到空快照后不再补载。 */
    private fun ensureLoadedFromPreferences() {
        if (loadedFromPrefs) return
        synchronized(this) {
            if (loadedFromPrefs) return
            val loaded = loadFromPreferences()
            if (loadedFromPrefs && (loaded.artistBindings.isNotEmpty() || loaded.songBindings.isNotEmpty())) {
                mutableBindings.value = loaded
            }
        }
    }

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
        ensureLoadedFromPreferences()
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
        ensureLoadedFromPreferences()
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
        ensureLoadedFromPreferences()
        val cleanTitle = title.trim()
        if (cleanTitle.isEmpty()) return null
        val snapshot = mutableBindings.value
        if (snapshot.songBindings.isEmpty()) return null
        val exactKey = songMatchKey(cleanTitle, artist)
        snapshot.songBindings.firstOrNull { songMatchKey(it.title, it.artist) == exactKey }?.let { return it }
        // 兼容歌名带括号/扩展名/“歌名 - 歌手”或“歌手 - 歌名”格式，以及歌手带括号别名/联合歌手/繁简体差异的场景
        val targetTitleKeys = extractTitleCandidateKeys(cleanTitle, artist)
        val targetArtistKeys = extractArtistCandidateKeys(artist)
            .ifEmpty { extractEmbeddedArtistKeysFromTitle(cleanTitle) }
        if (targetTitleKeys.isNotEmpty() && targetArtistKeys.isNotEmpty()) {
            snapshot.songBindings.firstOrNull { binding ->
                binding.artist.isNotBlank() &&
                    extractTitleCandidateKeys(binding.title, binding.artist).any { it in targetTitleKeys } &&
                    extractArtistCandidateKeys(binding.artist).any { it in targetArtistKeys }
            }?.let { return it }
        }
        // 若单曲绑定时未填歌手，则允许仅按歌名命中
        val titleOnlyKey = songMatchKey(cleanTitle, "")
        snapshot.songBindings.firstOrNull { songMatchKey(it.title, it.artist) == titleOnlyKey }?.let { return it }
        return snapshot.songBindings.firstOrNull { binding ->
            binding.artist.isBlank() && extractTitleCandidateKeys(binding.title, "").any { it in targetTitleKeys }
        }
    }

    /** 查询指定歌手串命中的歌手绑定规则（支持联合歌手拆分、括号别名剥离与繁简归一化匹配）。 */
    fun findArtistBinding(artist: String): ArtistPlatformBinding? {
        ensureLoadedFromPreferences()
        val cleanArtist = artist.trim()
        if (cleanArtist.isEmpty()) return null
        val snapshot = mutableBindings.value
        if (snapshot.artistBindings.isEmpty()) return null
        val fullKey = normalizeKey(cleanArtist)
        snapshot.artistBindings.firstOrNull { normalizeKey(it.artist) == fullKey }?.let { return it }
        val candidateKeys = extractArtistCandidateKeys(cleanArtist)
        if (candidateKeys.isEmpty()) return null
        return snapshot.artistBindings.firstOrNull { binding ->
            extractArtistCandidateKeys(binding.artist).any { it in candidateKeys }
        }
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
        val raw = AppPreferences.Source.platformBindingsJson
        loadedFromPrefs = true
        decodeSnapshot(raw)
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

    private fun normalizeKey(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        val simplified = toSimplifiedChinese(trimmed)
        return simplified.lowercase(Locale.ROOT).replace(multiSpaceRegex, " ")
    }

    /**
     * 提取歌名的候选匹配键集合：
     * 除原名与去括号主名外，自动剥离音频文件后缀（如 `.flac`）以及常见 `歌名 - 歌手` / `歌手 - 歌名` 拼接段，
     * 解决歌单导入曲目（如 `活得好 - 郭富城`）与标准单曲绑定（`活得好` + `郭富城`）无法互认的问题。
     */
    private fun extractTitleCandidateKeys(title: String, artist: String): Set<String> {
        val strippedExt = audioExtSuffixRegex.replace(title.trim(), "").trim()
        if (strippedExt.isEmpty()) return emptySet()
        val keys = LinkedHashSet<String>()
        keys.addAll(extractCandidateKeys(strippedExt))

        val artistKeys = extractArtistCandidateKeys(artist)
        val dashParts = titleDashSplitRegex.split(strippedExt).map { it.trim() }.filter { it.isNotEmpty() }
        if (dashParts.size >= 2) {
            val first = dashParts.first()
            val last = dashParts.last()
            val restWithoutLast = dashParts.dropLast(1).joinToString(" - ")
            val restWithoutFirst = dashParts.drop(1).joinToString(" - ")
            if (artistKeys.isEmpty() || extractArtistCandidateKeys(last).any { it in artistKeys }) {
                keys.addAll(extractCandidateKeys(restWithoutLast))
            }
            if (artistKeys.isEmpty() || extractArtistCandidateKeys(first).any { it in artistKeys }) {
                keys.addAll(extractCandidateKeys(restWithoutFirst))
            }
        }
        return keys
    }

    /** 当外部传入的 artist 为空时，从 `歌名 - 歌手` / `歌手 - 歌名` 形式中提取潜在歌手候选键。 */
    private fun extractEmbeddedArtistKeysFromTitle(title: String): Set<String> {
        val strippedExt = audioExtSuffixRegex.replace(title.trim(), "").trim()
        val dashParts = titleDashSplitRegex.split(strippedExt).map { it.trim() }.filter { it.isNotEmpty() }
        if (dashParts.size < 2) return emptySet()
        val keys = LinkedHashSet<String>()
        keys.addAll(extractArtistCandidateKeys(dashParts.first()))
        keys.addAll(extractArtistCandidateKeys(dashParts.last()))
        return keys
    }

    /** 提取文本的规范化匹配键集合（含原文本、去括号主名与括号内别名）。 */
    private fun extractCandidateKeys(raw: String): Set<String> {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return emptySet()
        val keys = LinkedHashSet<String>()
        normalizeKey(trimmed).takeIf { it.isNotEmpty() }?.let { keys.add(it) }
        val withoutBracket = bracketContentRegex.replace(trimmed, " ").trim()
        normalizeKey(withoutBracket).takeIf { it.isNotEmpty() }?.let { keys.add(it) }
        bracketContentRegex.findAll(trimmed).forEach { match ->
            val inner = match.groupValues.getOrNull(1).orEmpty().trim()
            normalizeKey(inner).takeIf { it.isNotEmpty() }?.let { keys.add(it) }
        }
        return keys
    }

    /** 提取联合歌手串的全部候选键（先拆分多歌手，再为每个歌手提取原名/去括号主名/括号别名）。 */
    private fun extractArtistCandidateKeys(artist: String): Set<String> {
        val trimmed = artist.trim()
        if (trimmed.isEmpty()) return emptySet()
        val keys = LinkedHashSet<String>()
        keys.addAll(extractCandidateKeys(trimmed))
        splitArtistNames(trimmed).forEach { part ->
            keys.addAll(extractCandidateKeys(part))
        }
        return keys
    }

    private fun toSimplifiedChinese(text: String): String {
        val icuInstance = icuTraditionalToSimplified
        val method = icuTransliterateMethod
        if (icuInstance != null && method != null) {
            val converted = runCatching { method.invoke(icuInstance, text) as? String }.getOrNull()
            if (!converted.isNullOrEmpty()) return converted
        }
        var changed = false
        val sb = StringBuilder(text.length)
        for (ch in text) {
            val mapped = traditionalToSimplifiedFallback[ch]
            if (mapped != null) {
                sb.append(mapped)
                changed = true
            } else {
                sb.append(ch)
            }
        }
        return if (changed) sb.toString() else text
    }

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
