package com.rawsmusic.module.data.prefs

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.room.withTransaction
import com.tencent.mmkv.MMKV
import com.rawsmusic.core.common.model.AudioFile
import com.rawsmusic.core.common.model.DISLIKED_PLAYLIST_ID
import com.rawsmusic.core.common.model.FAVORITES_PLAYLIST_ID
import com.rawsmusic.core.common.model.UserPlaylist
import com.rawsmusic.core.common.model.UserPlaylistSong
import com.rawsmusic.core.common.model.isOnlineEntry
import com.rawsmusic.core.common.model.playlistIdentityKey
import com.rawsmusic.core.common.model.queueIdentity
import com.rawsmusic.core.common.model.toAudioFile
import com.rawsmusic.core.common.model.toUserPlaylistSong
import com.rawsmusic.core.common.utils.SongMatcher
import com.rawsmusic.module.data.db.MusicDatabase
import com.rawsmusic.module.data.db.entity.UserPlaylistEntity
import com.rawsmusic.module.data.db.entity.UserPlaylistSongEntity
import java.io.File
import java.net.URLDecoder
import java.nio.charset.Charset
import java.util.Locale
import java.util.UUID
import com.rawsmusic.core.common.source.RawSourceQuality
import com.rawsmusic.module.data.source.playback.MusicSourceDownloadController
import com.rawsmusic.module.data.source.playback.MusicSourceDownloadStatus
import com.rawsmusic.module.data.source.playback.MusicSourceDownloadTask
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

data class PlaylistImportResult(
    val playlist: UserPlaylist?,
    val importedCount: Int,
    val missingCount: Int
)

/**
 * 歌单的合并视图（P2-05b）。
 *
 * 本地曲与在线曲**播放路径不同**，所以刻意不合并成一个列表：本地曲可以直接进播放队列，
 * 在线曲必须先经在线解析层（`OnlinePlaybackLauncher`）找出可播放地址。
 * 混在一起会让调用方以为它们同质，从而把在线曲当成文件路径去用。
 */
data class PlaylistEntries(
    val local: List<AudioFile>,
    val online: List<UserPlaylistSong>,
) {
    val isEmpty: Boolean get() = local.isEmpty() && online.isEmpty()
    val totalCount: Int get() = local.size + online.size
}

/**
 * 歌单实时音源数量统计（基于当前本地曲库、磁盘物理文件与离线下载状态实时解析）。
 */
data class PlaylistSourceCounts(
    val totalCount: Int,
    val localCount: Int,
    val onlineCount: Int,
) {
    val isHybrid: Boolean get() = localCount > 0 && onlineCount > 0
    val isPureOnline: Boolean get() = totalCount > 0 && onlineCount == totalCount
}

/** 导入时没有可用名字的兜底歌单名。与 `importTextPlaylist` 里既有的兜底保持一致。 */
private const val DEFAULT_IMPORT_PLAYLIST_NAME = "Imported playlist"

/**
 * 从在线平台（优先 QQ 音乐）获取的歌曲标签信息，用于本地歌单缺失物理文件时的元数据补齐。
 */
data class ResolvedOnlineTrackMetadata(
    val platformId: String,
    val songId: String,
    val title: String,
    val artist: String,
    val album: String,
    val durationMs: Long,
    val coverUrl: String,
)

/**
 * 批量元数据回填条目。
 */
data class ResolvedMetadataUpdate(
    val queryTitle: String,
    val queryArtist: String,
    val metadata: ResolvedOnlineTrackMetadata,
)

/**
 * 混合歌单中非本地或缺失封面/标签条目的在线寻源与缓存委托。
 */
interface PlaylistArtworkFallbackDelegate {
    /** 仅查询纯内存缓存（供主线程首帧预览使用，绝不触发磁盘 I/O 或 JSON 解析）。 */
    fun peekCachedArtworkUrlInMemory(title: String, artist: String, songKey: String = ""): String? =
        getCachedArtworkUrl(title, artist, songKey)

    fun peekCachedMetadataInMemory(title: String, artist: String, songKey: String = ""): ResolvedOnlineTrackMetadata? =
        getCachedMetadata(title, artist, songKey)

    fun getCachedArtworkUrl(title: String, artist: String, songKey: String = ""): String?
    fun getCachedMetadata(title: String, artist: String, songKey: String = ""): ResolvedOnlineTrackMetadata? = null
    fun requestArtworkResolution(title: String, artist: String, songKey: String = "")
}

class PlaylistStore private constructor(private val context: Context) {

    companion object {
        @Volatile
        private var instance: PlaylistStore? = null

        private val songMutationListeners =
            java.util.concurrent.CopyOnWriteArrayList<(playlistId: String, reason: String) -> Unit>()

        /** 注册歌单歌曲新增/移除变更监听器（仅用户主动增删曲目时触发，云端还原不触发）。 */
        fun addOnPlaylistSongsMutatedListener(listener: (playlistId: String, reason: String) -> Unit) {
            if (!songMutationListeners.contains(listener)) {
                songMutationListeners.add(listener)
            }
        }

        private fun notifyPlaylistSongsMutated(playlistId: String, reason: String) {
            songMutationListeners.forEach { listener ->
                runCatching { listener(playlistId, reason) }
            }
        }

        fun getInstance(context: Context): PlaylistStore =
            instance ?: synchronized(this) {
                instance ?: PlaylistStore(context.applicationContext).also { instance = it }
            }
    }

    @Volatile
    var artworkFallbackDelegate: PlaylistArtworkFallbackDelegate? = null

    private val storeFile = context.filesDir.resolve("rawsmusic_playlists.json")
    private val backupFile = File(storeFile.parentFile, "${storeFile.name}.bak")
    private val legacyPlaylists = loadLegacyPlaylists()
    private val dao = MusicDatabase.getInstance(context).userPlaylistDao()
    private val databaseDispatcher = Executors
        .newSingleThreadExecutor { runnable ->
            Thread(runnable, "RawS-PlaylistsRoom").apply { isDaemon = true }
        }
        .asCoroutineDispatcher()
    private val databaseScope = CoroutineScope(SupervisorJob() + databaseDispatcher)
    private val mutationMutex = Mutex()
    private val ready = CompletableDeferred<Unit>()

    // 内存 LRU 映射缓存：将歌曲 Key（包含在线条目及原本地缺失文件降级后的虚拟在线条目）映射到已解析结果，避免重复遍历曲库与磁盘 I/O
    private val onlineToLocalMatchCache = android.util.LruCache<String, AudioFile>(4000)

    // 整单解析结果快照缓存（按 playlist.id 索引）：相同歌单版本、曲库指纹与下载状态下 O(1) 命中；
    // 后台元数据/封面批量回填时仅原地更新受影响歌单的快照，绝不波及其他歌单引发全量重算风暴。
    private data class CachedPlaylistSnapshot(
        val updatedAt: Long,
        val songCount: Int,
        val songsKeyHash: Long,
        val libraryFingerprint: String,
        val completedDownloads: Int,
        val songs: List<AudioFile>,
    )
    private val resolvedSnapshotByPlaylistId = ConcurrentHashMap<String, CachedPlaylistSnapshot>()

    // 跨冷启动歌单识别结果持久化存储（使用 org.json 手写编解码，100% 免疫 Release R8 混淆与泛型擦除）
    private val persistedMatchKv: MMKV? by lazy {
        runCatching { MMKV.mmkvWithID("playlist_match_snapshot_v2") }.getOrNull()
    }

    // 已确认不存在的本地文件路径负缓存：避免无本地曲库时每次重算对数百首歌反复触发 File.exists() 磁盘 I/O
    private val missingLocalPathCache = ConcurrentHashMap.newKeySet<String>()

    // 本地文件头校验结果缓存：避免每次打开歌单反复打开数百个文件读磁盘前 12 字节
    private val localAudioHeaderValidCache = android.util.LruCache<String, Boolean>(4000)

    @Volatile
    private var lastLibraryFingerprint: String? = null
    @Volatile
    private var cachedFpSourceRef: List<AudioFile>? = null
    @Volatile
    private var cachedFpValue: String = "empty"

    private class LibraryLookupCache(
        val sourceSongs: List<AudioFile>,
        val byIdentity: Map<String, AudioFile>,
        val byPath: Map<String, AudioFile>,
    ) {
        // 全局复用同一份 SongMatcher 索引，避免歌单总览页遍历 N 个歌单时重复构建 N 遍全量曲库索引
        val songIndex by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
            if (sourceSongs.isNotEmpty()) {
                SongMatcher.buildIndex(sourceSongs)
            } else {
                null
            }
        }
    }

    @Volatile
    private var libraryLookupCache: LibraryLookupCache? = null

    private fun updateFnv1a(h0: Long, value: String): Long {
        var h = h0
        for (i in value.indices) {
            h = h xor value[i].code.toLong()
            h *= 1099511628211L
        }
        return h
    }

    /**
     * 跨冷启动稳定的曲库内容指纹（FNV-1a 64-bit）：
     * 基于歌曲数量及每首歌的 path/fileSize/dateModified/title/artist 计算，
     * 避免原 System.identityHashCode 导致每次冷启动重新从 Room 加载后误判曲库变化。
     */
    private fun libraryFingerprint(librarySongs: List<AudioFile>): String {
        if (librarySongs.isEmpty()) return "empty"
        if (cachedFpSourceRef === librarySongs) return cachedFpValue
        var h = -3750763034362895579L
        for (song in librarySongs) {
            h = updateFnv1a(h, song.path)
            h = (h xor song.fileSize) * 1099511628211L
            h = (h xor song.dateModified) * 1099511628211L
            h = updateFnv1a(h, song.title)
            h = updateFnv1a(h, song.artist)
        }
        val fp = "${librarySongs.size}:${java.lang.Long.toUnsignedString(h, 16)}"
        cachedFpSourceRef = librarySongs
        cachedFpValue = fp
        return fp
    }

    /** 计算歌单内歌曲 key 序列的内容哈希，精确感知歌曲添加或移除。 */
    private fun playlistSongsKeyHash(playlist: UserPlaylist): Long {
        var h = -3750763034362895579L
        for (song in playlist.songs) {
            h = updateFnv1a(h, song.key)
            h = (h xor 0x1fL) * 1099511628211L
        }
        return h
    }

    private fun encodeAudioFileJson(song: AudioFile): JSONObject = JSONObject().apply {
        put("id", song.id)
        put("path", song.path)
        put("title", song.title)
        put("artist", song.artist)
        put("album", song.album)
        put("albumId", song.albumId)
        put("duration", song.duration)
        put("sampleRate", song.sampleRate)
        put("bitRate", song.bitRate)
        put("bitsPerSample", song.bitsPerSample)
        put("format", song.format)
        put("fileSize", song.fileSize)
        put("trackNumber", song.trackNumber)
        put("year", song.year)
        put("dateAdded", song.dateAdded)
        put("dateModified", song.dateModified)
        put("albumArtPath", song.albumArtPath)
        put("genre", song.genre)
        put("composer", song.composer)
        put("discNumber", song.discNumber)
        put("channelCount", song.channelCount)
        put("bpm", song.bpm)
        put("albumArtist", song.albumArtist)
        put("encodingFormat", song.encodingFormat)
        put("isFavorite", song.isFavorite)
        put("trackGain", song.trackGain.toDouble())
        put("trackPeak", song.trackPeak.toDouble())
        put("albumGain", song.albumGain.toDouble())
        put("albumPeak", song.albumPeak.toDouble())
        put("cueOffsetMs", song.cueOffsetMs)
        put("cueEndMs", song.cueEndMs)
        put("cueTrackIndex", song.cueTrackIndex)
    }

    private fun decodeAudioFileJson(obj: JSONObject): AudioFile = AudioFile(
        id = obj.optLong("id", 0L),
        path = obj.optString("path", ""),
        title = obj.optString("title", ""),
        artist = obj.optString("artist", ""),
        album = obj.optString("album", ""),
        albumId = obj.optLong("albumId", -1L),
        duration = obj.optLong("duration", 0L),
        sampleRate = obj.optInt("sampleRate", 0),
        bitRate = obj.optInt("bitRate", 0),
        bitsPerSample = obj.optInt("bitsPerSample", 0),
        format = obj.optString("format", ""),
        fileSize = obj.optLong("fileSize", 0L),
        trackNumber = obj.optInt("trackNumber", 0),
        year = obj.optInt("year", 0),
        dateAdded = obj.optLong("dateAdded", 0L),
        dateModified = obj.optLong("dateModified", 0L),
        albumArtPath = obj.optString("albumArtPath", ""),
        genre = obj.optString("genre", ""),
        composer = obj.optString("composer", ""),
        discNumber = obj.optInt("discNumber", 0),
        channelCount = obj.optInt("channelCount", 0),
        bpm = obj.optInt("bpm", 0),
        albumArtist = obj.optString("albumArtist", ""),
        encodingFormat = obj.optString("encodingFormat", ""),
        isFavorite = obj.optBoolean("isFavorite", false),
        trackGain = obj.optDouble("trackGain", 0.0).toFloat(),
        trackPeak = obj.optDouble("trackPeak", 1.0).toFloat(),
        albumGain = obj.optDouble("albumGain", 0.0).toFloat(),
        albumPeak = obj.optDouble("albumPeak", 1.0).toFloat(),
        cueOffsetMs = obj.optLong("cueOffsetMs", 0L),
        cueEndMs = obj.optLong("cueEndMs", 0L),
        cueTrackIndex = obj.optInt("cueTrackIndex", 0),
    )

    private fun loadPersistedSnapshot(playlistId: String): CachedPlaylistSnapshot? {
        val raw = runCatching { persistedMatchKv?.decodeString("pl_$playlistId", null) }.getOrNull()
            ?.takeIf { it.isNotBlank() } ?: return null
        return runCatching {
            val root = JSONObject(raw)
            val arr = root.optJSONArray("songs") ?: return@runCatching null
            val list = ArrayList<AudioFile>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: return@runCatching null
                list.add(decodeAudioFileJson(obj))
            }
            CachedPlaylistSnapshot(
                updatedAt = root.optLong("updatedAt", -1L),
                songCount = root.optInt("songCount", -1),
                songsKeyHash = root.optLong("songsKeyHash", 0L),
                libraryFingerprint = root.optString("libraryFingerprint", ""),
                completedDownloads = root.optInt("completedDownloads", -1),
                songs = list,
            )
        }.getOrNull()
    }

    private fun savePersistedSnapshotAsync(playlistId: String, snapshot: CachedPlaylistSnapshot) {
        val kv = persistedMatchKv ?: return
        databaseScope.launch {
            runCatching {
                val arr = JSONArray()
                for (song in snapshot.songs) {
                    arr.put(encodeAudioFileJson(song))
                }
                val root = JSONObject().apply {
                    put("updatedAt", snapshot.updatedAt)
                    put("songCount", snapshot.songCount)
                    put("songsKeyHash", snapshot.songsKeyHash)
                    put("libraryFingerprint", snapshot.libraryFingerprint)
                    put("completedDownloads", snapshot.completedDownloads)
                    put("songs", arr)
                }
                kv.encode("pl_$playlistId", root.toString())
            }
        }
    }

    /**
     * 当本地曲库从空变为非空或发生增删变化时，自动清理旧的匹配与路径负缓存，确保新扫描曲目能即时切回本地音源；
     * 若本地曲库未变化（例如冷启动重新加载同一批曲目），保持全部缓存热态，实现 0 I/O 秒开。
     */
    private fun ensureLibraryCacheFresh(librarySongs: List<AudioFile>) {
        val currentFp = libraryFingerprint(librarySongs)
        val prevFp = lastLibraryFingerprint
        if (prevFp != null && prevFp != currentFp) {
            onlineToLocalMatchCache.evictAll()
            resolvedSnapshotByPlaylistId.clear()
            missingLocalPathCache.clear()
        }
        if (prevFp != currentFp) {
            lastLibraryFingerprint = currentFp
        }
    }

    private fun getOrBuildLibraryLookup(librarySongs: List<AudioFile>): LibraryLookupCache {
        val cached = libraryLookupCache
        if (cached != null && cached.sourceSongs === librarySongs) return cached
        if (librarySongs.isEmpty()) {
            return LibraryLookupCache(librarySongs, emptyMap(), emptyMap()).also { libraryLookupCache = it }
        }
        val byIdentity = librarySongs.associateBy { it.playlistIdentityKey() }
        val byPath = buildMap<String, AudioFile>(librarySongs.size * 2) {
            librarySongs.forEach { song -> song.path.pathCandidates().forEach { putIfAbsent(it, song) } }
        }
        return LibraryLookupCache(librarySongs, byIdentity, byPath).also { libraryLookupCache = it }
    }

    private fun completedDownloadCount(): Int =
        MusicSourceDownloadController.tasks.value.count {
            it.status == MusicSourceDownloadStatus.Completed
        }

    /**
     * O(1) 查询当前歌单是否已有精确匹配的整单解析快照（零 I/O、零分配）。
     * 供详情页转场首帧与后台刷新判定复用，命中时直接跳过重算。
     */
    fun peekExactSnapshot(
        playlist: UserPlaylist?,
        librarySongs: List<AudioFile>,
    ): List<AudioFile>? {
        playlist ?: return null
        ensureLibraryCacheFresh(librarySongs)
        val currentLibFp = libraryFingerprint(librarySongs)
        val currentDownloads = completedDownloadCount()
        val currentKeyHash = playlistSongsKeyHash(playlist)
        val memSnap = resolvedSnapshotByPlaylistId[playlist.id]
        if (memSnap != null &&
            memSnap.updatedAt == playlist.updatedAt &&
            memSnap.songCount == playlist.songs.size &&
            memSnap.songsKeyHash == currentKeyHash &&
            memSnap.libraryFingerprint == currentLibFp &&
            memSnap.completedDownloads == currentDownloads
        ) {
            return memSnap.songs
        }
        // 内存未命中（例如刚冷启动）时，尝试从持久化快照恢复；
        // 仅在首次安装、系统媒体库有更新或歌单歌曲发生增删时才判定失效并重新识别。
        val diskSnap = loadPersistedSnapshot(playlist.id) ?: return null
        return if (diskSnap.updatedAt == playlist.updatedAt &&
            diskSnap.songCount == playlist.songs.size &&
            diskSnap.songsKeyHash == currentKeyHash &&
            diskSnap.libraryFingerprint == currentLibFp &&
            diskSnap.completedDownloads == currentDownloads
        ) {
            resolvedSnapshotByPlaylistId[playlist.id] = diskSnap
            diskSnap.songs
        } else {
            null
        }
    }

    /**
     * 判断封面路径是否为默认占位图或空图（包含内置默认图及各大平台占位 URL）。
     */
    private fun isDefaultOrPlaceholderArtwork(url: String?): Boolean {
        if (url.isNullOrBlank()) return true
        val u = url.trim().lowercase(Locale.ROOT)
        return u.contains("default_avatar") ||
            u.contains("5639395138885805") ||
            u.contains("6y-uleoritedbvrolvq8a==") ||
            u.contains("109951163250233892") ||
            u.contains("default_album_art") ||
            u.contains("ic_default_album_art") ||
            u.contains("default_album") ||
            u.contains("default_cover") ||
            u.contains("default_pic") ||
            u.contains("no_cover") ||
            u.contains("nopic") ||
            u.contains("m00000000000000") ||
            u.endsWith("m000.jpg") ||
            u.endsWith("m0000.jpg")
    }

    /**
     * 判断封面 URL 是否与当前歌曲的归属平台发生跨平台错位（如 QQ 平台标签歌曲却挂着网易云 `126.net`/`163.com` 封面）。
     */
    private fun isForeignPlatformArtwork(
        songKeyOrPath: String?,
        platformIdHint: String?,
        url: String?,
    ): Boolean {
        if (url.isNullOrBlank()) return false
        val lowerUrl = url.trim().lowercase(Locale.ROOT)
        val keyLower = songKeyOrPath?.trim()?.lowercase(Locale.ROOT).orEmpty()
        val platform = when {
            keyLower.startsWith("online://qq/") -> "qq"
            keyLower.startsWith("online://netease/") -> "netease"
            !platformIdHint.isNullOrBlank() -> platformIdHint.trim().lowercase(Locale.ROOT)
            else -> ""
        }
        return when (platform) {
            "qq", "tx" -> lowerUrl.contains("126.net") || lowerUrl.contains("163.com")
            "netease", "wy" -> lowerUrl.contains("gtimg.cn") || lowerUrl.contains("y.qq.com")
            else -> false
        }
    }

    /**
     * 判断是否为有效且未发生跨平台错位的外部网络封面 URL。
     */
    private fun isValidExternalArtworkUrl(
        url: String?,
        songKeyOrPath: String? = null,
        platformIdHint: String? = null,
    ): Boolean {
        if (url.isNullOrBlank()) return false
        val trimmed = url.trim()
        return (trimmed.startsWith("http://", true) || trimmed.startsWith("https://", true)) &&
            !isDefaultOrPlaceholderArtwork(trimmed) &&
            !isForeignPlatformArtwork(songKeyOrPath, platformIdHint, trimmed)
    }

    /**
     * 异步回填单曲封面至内存歌单与数据库中（混合歌单封面自愈，支持覆盖跨平台错位脏封面）。
     */
    fun updateSongArtworkInMemoryAndDb(title: String, artist: String, artworkUrl: String) {
        if (title.isBlank() || !isValidExternalArtworkUrl(artworkUrl)) return
        val currentPlaylists = _playlists.value
        var anyUpdated = false
        val touchedPlaylistIds = HashSet<String>()
        val newPlaylists = currentPlaylists.map { playlist ->
            var playlistChanged = false
            val newSongs = playlist.songs.map { song ->
                val refKey = song.key.ifBlank { song.path }
                val canAcceptArtwork = !isForeignPlatformArtwork(refKey, null, artworkUrl)
                val needsHeal = isDefaultOrPlaceholderArtwork(song.albumArtPath) ||
                    isForeignPlatformArtwork(refKey, null, song.albumArtPath)
                if (canAcceptArtwork &&
                    song.title.equals(title, ignoreCase = true) &&
                    (artist.isBlank() || song.artist.equals(artist, ignoreCase = true)) &&
                    needsHeal
                ) {
                    playlistChanged = true
                    anyUpdated = true
                    // 原地更新已缓存条目的封面，保留其已识别的网络/本地身份，绝不粗暴驱逐导致重新识别
                    onlineToLocalMatchCache.get(song.key)?.let { cached ->
                        if (isDefaultOrPlaceholderArtwork(cached.albumArtPath) ||
                            isForeignPlatformArtwork(cached.path, null, cached.albumArtPath)
                        ) {
                            onlineToLocalMatchCache.put(song.key, cached.copy(albumArtPath = artworkUrl))
                        }
                    }
                    song.copy(albumArtPath = artworkUrl)
                } else {
                    song
                }
            }
            if (playlistChanged) {
                touchedPlaylistIds.add(playlist.id)
                playlist.copy(songs = newSongs)
            } else {
                playlist
            }
        }
        if (anyUpdated) {
            updateResolvedSnapshotsArtwork(touchedPlaylistIds, title, artist, artworkUrl)
            _playlists.value = newPlaylists
            _matchCacheVersion.value++
            databaseScope.launch {
                dao.updateArtworkPathByTitleAndArtist(title, artist, artworkUrl)
            }
        }
    }

    private fun updateResolvedSnapshotsArtwork(
        playlistIds: Set<String>,
        title: String,
        artist: String,
        artworkUrl: String,
    ) {
        for (pid in playlistIds) {
            val snap = resolvedSnapshotByPlaylistId[pid] ?: continue
            var changed = false
            val updatedSongs = snap.songs.map { audio ->
                if (audio.title.equals(title, ignoreCase = true) &&
                    (artist.isBlank() || audio.artist.equals(artist, ignoreCase = true)) &&
                    isDefaultOrPlaceholderArtwork(audio.albumArtPath)
                ) {
                    changed = true
                    audio.copy(albumArtPath = artworkUrl)
                } else {
                    audio
                }
            }
            if (changed) {
                resolvedSnapshotByPlaylistId[pid] = snap.copy(songs = updatedSongs)
            }
        }
    }

    /**
     * 异步回填在线平台（优先 QQ 音乐）获取的完整歌曲标签与封面至内存歌单与数据库。
     */
    fun updateSongMetadataInMemoryAndDb(
        queryTitle: String,
        queryArtist: String,
        metadata: ResolvedOnlineTrackMetadata,
    ) {
        updateSongsMetadataBatch(listOf(ResolvedMetadataUpdate(queryTitle, queryArtist, metadata)))
    }

    /**
     * 批量合并回填在线平台获取的歌曲标签与封面至内存缓存、歌单状态与 Room 数据库。
     * 相比单首逐条触发：
     * 1. 原地更新 `onlineToLocalMatchCache` 与 `lastResolvedByPlaylistId`，保留已识别的网络属性绝不还原；
     * 2. 合并多次 UI 重组与整单刷新为单次版本号递增，大幅降低 CPU 与主线程开销；
     * 3. 完整持久化封面、专辑、歌手与时长到 Room 数据库。
     */
    fun updateSongsMetadataBatch(updates: List<ResolvedMetadataUpdate>) {
        val validUpdates = updates.filter { it.queryTitle.isNotBlank() }
        if (validUpdates.isEmpty()) return

        // 按归一化 (title, artist) 建立快速查找索引
        val exactIndex = HashMap<String, ResolvedMetadataUpdate>(validUpdates.size * 2)
        val titleOnlyIndex = HashMap<String, ResolvedMetadataUpdate>(validUpdates.size)
        for (u in validUpdates) {
            val tKey = u.queryTitle.trim().lowercase(Locale.ROOT)
            val aKey = u.queryArtist.trim().lowercase(Locale.ROOT)
            exactIndex["$tKey\u0000$aKey"] = u
            if (aKey.isEmpty()) {
                titleOnlyIndex[tKey] = u
            }
        }

        fun findUpdate(title: String, artist: String): ResolvedMetadataUpdate? {
            val tKey = title.trim().lowercase(Locale.ROOT)
            val aKey = artist.trim().lowercase(Locale.ROOT)
            return exactIndex["$tKey\u0000$aKey"] ?: titleOnlyIndex[tKey]
        }

        fun mergeOnlineAudioWithMetadata(
            audio: AudioFile,
            metadata: ResolvedOnlineTrackMetadata,
        ): AudioFile {
            val nextAlbum = audio.album.ifBlank { metadata.album }
            val nextArtist = audio.artist.ifBlank { metadata.artist }
            val nextDuration = if (audio.duration > 0L) audio.duration else metadata.durationMs
            val nextPath = if (audio.path.startsWith("online://") &&
                metadata.platformId.isNotBlank() &&
                metadata.songId.isNotBlank()
            ) {
                "online://${metadata.platformId}/${metadata.songId}"
            } else {
                audio.path
            }
            val nextCover = if (isValidExternalArtworkUrl(audio.albumArtPath, nextPath, metadata.platformId)) {
                audio.albumArtPath
            } else if (isValidExternalArtworkUrl(metadata.coverUrl, nextPath, metadata.platformId)) {
                metadata.coverUrl
            } else if (isDefaultOrPlaceholderArtwork(audio.albumArtPath) ||
                isForeignPlatformArtwork(nextPath, metadata.platformId, audio.albumArtPath)
            ) {
                ""
            } else {
                audio.albumArtPath
            }
            return if (nextPath != audio.path || nextAlbum != audio.album ||
                nextArtist != audio.artist || nextDuration != audio.duration ||
                nextCover != audio.albumArtPath
            ) {
                audio.copy(
                    path = nextPath,
                    artist = nextArtist,
                    album = nextAlbum,
                    duration = nextDuration,
                    albumArtPath = nextCover,
                )
            } else {
                audio
            }
        }

        val currentPlaylists = _playlists.value
        var anyPlaylistUpdated = false
        var anyCacheUpdated = false
        val touchedPlaylistIds = HashSet<String>()

        val newPlaylists = currentPlaylists.map { playlist ->
            var playlistChanged = false
            val newSongs = playlist.songs.map { song ->
                val matched = findUpdate(song.title, song.artist) ?: return@map song
                val metadata = matched.metadata
                val refKey = song.key.ifBlank { song.path }
                // 若原条目显式归属某在线平台（如 `online://qq/...`），拒绝异源平台（如 `netease`）覆盖其封面
                if (refKey.startsWith("online://", ignoreCase = true) &&
                    isForeignPlatformArtwork(refKey, null, metadata.coverUrl)
                ) {
                    return@map song
                }

                // 优先原地更新 onlineToLocalMatchCache 中的已识别结果，绝不 remove 造成属性还原
                onlineToLocalMatchCache.get(song.key)?.let { cached ->
                    val merged = mergeOnlineAudioWithMetadata(cached, metadata)
                    if (merged !== cached) {
                        onlineToLocalMatchCache.put(song.key, merged)
                        anyCacheUpdated = true
                        touchedPlaylistIds.add(playlist.id)
                    }
                }

                val nextAlbum = song.album.ifBlank { metadata.album }
                val nextArtist = song.artist.ifBlank { metadata.artist }
                val nextDuration = if (song.duration > 0L) song.duration else metadata.durationMs
                val nextCover = if (isValidExternalArtworkUrl(song.albumArtPath, refKey, metadata.platformId)) {
                    song.albumArtPath
                } else if (isValidExternalArtworkUrl(metadata.coverUrl, refKey, metadata.platformId)) {
                    metadata.coverUrl
                } else if (isDefaultOrPlaceholderArtwork(song.albumArtPath) ||
                    isForeignPlatformArtwork(refKey, metadata.platformId, song.albumArtPath)
                ) {
                    ""
                } else {
                    song.albumArtPath
                }
                if (nextAlbum != song.album || nextArtist != song.artist ||
                    nextDuration != song.duration || nextCover != song.albumArtPath
                ) {
                    playlistChanged = true
                    anyPlaylistUpdated = true
                    touchedPlaylistIds.add(playlist.id)
                    song.copy(
                        artist = nextArtist,
                        album = nextAlbum,
                        duration = nextDuration,
                        albumArtPath = nextCover,
                    )
                } else {
                    song
                }
            }
            if (playlistChanged) playlist.copy(songs = newSongs) else playlist
        }

        // 原地更新受影响歌单的整单快照，其他未受影响歌单的快照完全保留，彻底消除后台全量重算风暴
        for (pid in touchedPlaylistIds) {
            val snap = resolvedSnapshotByPlaylistId[pid] ?: continue
            var snapChanged = false
            val updatedSongs = snap.songs.map { audio ->
                val matched = findUpdate(audio.title, audio.artist) ?: return@map audio
                val merged = mergeOnlineAudioWithMetadata(audio, matched.metadata)
                if (merged !== audio) snapChanged = true
                merged
            }
            if (snapChanged) {
                resolvedSnapshotByPlaylistId[pid] = snap.copy(songs = updatedSongs)
            }
        }

        if (anyPlaylistUpdated || anyCacheUpdated) {
            if (anyPlaylistUpdated) {
                _playlists.value = newPlaylists
            }
            _matchCacheVersion.value++
        }

        // 批量将补齐的封面与标签持久化到 Room 数据库
        databaseScope.launch {
            for (u in validUpdates) {
                val m = u.metadata
                if (m.coverUrl.isNotBlank() || m.album.isNotBlank() || m.durationMs > 0L || m.artist.isNotBlank()) {
                    runCatching {
                        dao.updateMetadataByTitleAndArtist(
                            queryTitle = u.queryTitle,
                            queryArtist = u.queryArtist,
                            resolvedArtist = m.artist,
                            resolvedAlbum = m.album,
                            resolvedDuration = m.durationMs,
                            resolvedArtwork = m.coverUrl,
                        )
                    }
                }
            }
        }
    }

    private val _matchCacheVersion = MutableStateFlow(0L)
    val matchCacheVersion: StateFlow<Long> = _matchCacheVersion.asStateFlow()

    fun invalidateMatchCache() {
        onlineToLocalMatchCache.evictAll()
        resolvedSnapshotByPlaylistId.clear()
        missingLocalPathCache.clear()
        localAudioHeaderValidCache.evictAll()
        runCatching { persistedMatchKv?.clearAll() }
        _matchCacheVersion.value++
    }

    private val _playlists = MutableStateFlow(
        legacyPlaylists ?: listOf(createFavoritesPlaylist())
    )
    val playlists: StateFlow<List<UserPlaylist>> = _playlists.asStateFlow()

    init {
        databaseScope.launch {
            try {
                val legacy = legacyPlaylists
                when {
                    legacy != null -> {
                        replaceRoom(ensureFavorites(legacy))
                        deleteLegacyFiles()
                    }
                    dao.countPlaylists() == 0 -> replaceRoom(listOf(createFavoritesPlaylist()))
                }
                _playlists.value = loadRoomSnapshot()
                ready.complete(Unit)
            } catch (error: Throwable) {
                ready.completeExceptionally(error)
                throw error
            }
        }
    }

    fun favoriteSongKeys(): Set<String> =
        _playlists.value.firstOrNull { it.isFavorites }?.songs?.mapTo(mutableSetOf()) { it.key }
            ?: emptySet()

    fun isFavorite(song: AudioFile): Boolean {
        val favorite = _playlists.value.firstOrNull { it.isFavorites } ?: return false
        return favoriteKeysMatching(favorite, song).isNotEmpty()
    }

    suspend fun toggleFavorite(song: AudioFile): Boolean = withDatabase {
        mutationMutex.withLock {
            val favorite = _playlists.value.firstOrNull { it.isFavorites } ?: return@withLock false
            // 收藏行可能来自旧曲库路径/旧标签：用户明明在红心歌单里看到它，重新扫描后
            // playlistIdentityKey() 却已经变了。只按当前 key 删除会命中不到任何行，
            // 表现就是「点取消喜欢完全没反应」。这里先按 key/路径找，找不到再按元数据兜底。
            val matchedKeys = favoriteKeysMatching(favorite, song)
            val removing = matchedKeys.isNotEmpty()
            val now = System.currentTimeMillis()
            // 同一首歌可能存在“旧低音质文件”和“新高音质文件”两行：加入新高音质版本时
            // 先清掉同歌名/同歌手的旧版本，避免红心歌单里永远残留一条旧文件。
            val duplicateKeys = if (removing) {
                emptySet()
            } else {
                favorite.songs.filter { sameLooseSongIdentity(it, song) }
                    .mapTo(mutableSetOf()) { it.key }
            }
            val songs = if (removing) favorite.songs.filterNot { it.key in matchedKeys }
                else favorite.songs.filterNot { it.key in duplicateKeys } + song.toUserPlaylistSong()
            MusicDatabase.getInstance(context).withTransaction {
                if (removing) {
                    dao.deleteSongs(favorite.id, matchedKeys.toList())
                } else {
                    if (duplicateKeys.isNotEmpty()) dao.deleteSongs(favorite.id, duplicateKeys.toList())
                    val nextSortOrder = dao.maxSortOrderForPlaylist(favorite.id) + 1
                    dao.insertSongs(listOf(songs.last().toEntity(favorite.id, nextSortOrder)))
                }
                dao.touchPlaylist(favorite.id, now)
            }
            _playlists.value = _playlists.value.map {
                if (it.id == favorite.id) it.copy(songs = songs, updatedAt = now) else it
            }
            notifyPlaylistSongsMutated(favorite.id, if (removing) "remove_favorite" else "add_favorite")
            !removing
        }
    }

    /**
     * 从红心歌单按“当前歌曲”删除，内部用 path/id/标题+歌手+时长兜底。
     * 返回实际删掉的存储 key，供在线 attitude 同步清理。
     */
    suspend fun removeFavoriteSongs(songs: List<AudioFile>): Set<String> = withDatabase {
        mutationMutex.withLock {
            val favorite = _playlists.value.firstOrNull { it.isFavorites } ?: return@withLock emptySet()
            val matchedKeys = songs
                .flatMap { song ->
                    favoriteKeysMatching(favorite, song) + favorite.songs
                        .filter { sameLooseSongIdentity(it, song) }
                        .map { it.key }
                }
                .toSet()
            if (matchedKeys.isEmpty()) return@withLock emptySet()

            val now = System.currentTimeMillis()
            val remaining = favorite.songs.filterNot { it.key in matchedKeys }
            MusicDatabase.getInstance(context).withTransaction {
                dao.deleteSongs(favorite.id, matchedKeys.toList())
                dao.touchPlaylist(favorite.id, now)
            }
            _playlists.value = _playlists.value.map {
                if (it.id == favorite.id) it.copy(songs = remaining, updatedAt = now) else it
            }
            notifyPlaylistSongsMutated(favorite.id, "remove_favorite")
            matchedKeys
        }
    }

    private fun favoriteKeysMatching(favorite: UserPlaylist, song: AudioFile): Set<String> {
        val exact = favorite.songs
            .filter {
                it.key == song.playlistIdentityKey() ||
                    sameFavoritePath(it.path, song.path) ||
                    (it.id != 0L && it.id == song.id)
            }
            .mapTo(mutableSetOf()) { it.key }
        if (exact.isNotEmpty()) return exact

        val meta = favorite.songs
            .filter { stored ->
                if (!stored.title.equals(song.title, ignoreCase = true) ||
                    !stored.artist.equals(song.artist, ignoreCase = true)
                ) {
                    return@filter false
                }
                // 同名同歌手的多个版本靠时长区分；允许 2 秒误差覆盖不同源的取整差异。
                if (stored.duration <= 0L || song.duration <= 0L) return@filter true
                kotlin.math.abs(stored.duration - song.duration) <= 2_000L
            }
            .mapTo(mutableSetOf()) { it.key }
        if (meta.isNotEmpty()) return meta

        // 最后兜底：云端恢复/旧版本写入的孤儿行可能标题带 (Live)、版本后缀或时长完全
        // 不同。删除红心收藏是用户明确动作，这时按“核心歌名 + 歌手包含关系”清理，
        // 否则会出现“其他歌都能删，只有这一首怎么点都没反应”。
        return favorite.songs
            .filter { sameLooseSongIdentity(it, song) }
            .mapTo(mutableSetOf()) { it.key }
    }

    private fun sameLooseSongIdentity(stored: UserPlaylistSong, song: AudioFile): Boolean {
        val storedTitle = SongMatcher.normalizeForCompare(
            SongMatcher.extractCoreTitle(stored.title, stored.artist)
        )
        val songTitle = SongMatcher.normalizeForCompare(
            SongMatcher.extractCoreTitle(song.title, song.artist)
        )
        if (storedTitle.isBlank() || songTitle.isBlank() || storedTitle != songTitle) return false

        val storedArtist = SongMatcher.normalizeForCompare(stored.artist)
        val songArtist = SongMatcher.normalizeForCompare(song.artist)
        return storedArtist.isBlank() || songArtist.isBlank() ||
            storedArtist == songArtist ||
            storedArtist.contains(songArtist) ||
            songArtist.contains(storedArtist)
    }

    private fun sameFavoritePath(storedPath: String, songPath: String): Boolean {
        if (storedPath.isBlank() || songPath.isBlank()) return false
        return storedPath.replace('\\', '/')
            .equals(songPath.replace('\\', '/'), ignoreCase = true)
    }

    /**
     * 判定两条歌单持久化记录在添加进歌单时是否需要拦截：
     * - 同一数据库主键 `key` 必须拦截（避免主键冲突）；
     * - 其余情况仅当作者和歌曲标题完全一致（不做去后缀、去括号、模糊优化匹配）时才进行拦截。
     */
    private fun isIdenticalPlaylistSong(a: UserPlaylistSong, b: UserPlaylistSong): Boolean {
        if (a.key == b.key) return true
        val titleA = a.title.trim()
        val titleB = b.title.trim()
        if (titleA.isBlank() || titleA != titleB) return false
        return a.artist.trim() == b.artist.trim()
    }

    /**
     * 判定两条解析后的 AudioFile 是否在同一个歌单列表中冲突或完全相同：
     * 1. 同一物理路径 / 同一队列标识 / 同一非零 ID（会导致虚拟列表节点复用变为空白占位、多选连带选中）；
     * 2. 或四要素（歌曲名称、演唱者、专辑、时长）完全一致（专辑不一致不视为相同）。
     */
    private fun isIdenticalResolvedAudio(a: AudioFile, b: AudioFile): Boolean {
        if (a.playlistIdentityKey() == b.playlistIdentityKey()) return true
        if (a.queueIdentity() == b.queueIdentity()) return true
        if (a.id != 0L && a.id == b.id) return true
        if (a.path.isNotBlank() && b.path.isNotBlank() && a.path.normalizedPath() == b.path.normalizedPath()) {
            return true
        }
        val titleA = a.title.trim()
        val titleB = b.title.trim()
        if (titleA.isBlank() || !titleA.equals(titleB, ignoreCase = true)) return false
        if (!a.artist.trim().equals(b.artist.trim(), ignoreCase = true)) return false
        if (!a.album.trim().equals(b.album.trim(), ignoreCase = true)) return false
        return a.duration == b.duration ||
            (a.duration > 0L && b.duration > 0L && kotlin.math.abs(a.duration - b.duration) <= 1_000L)
    }

    /**
     * 从待添加候选列表中过滤掉与既有曲目或同批次前面曲目完全相同的歌曲。
     */
    private fun filterUniqueAdditions(
        existing: List<UserPlaylistSong>,
        candidates: Iterable<UserPlaylistSong>,
    ): List<UserPlaylistSong> {
        val accepted = ArrayList<UserPlaylistSong>(existing.size + 16)
        accepted.addAll(existing)
        val additions = ArrayList<UserPlaylistSong>()
        for (candidate in candidates) {
            if (accepted.none { isIdenticalPlaylistSong(it, candidate) }) {
                accepted.add(candidate)
                additions.add(candidate)
            }
        }
        return additions
    }

    /**
     * 对单个列表内部按“完全相同歌曲”标准保序去重。
     */
    private fun deduplicateStoredPlaylistSongs(songs: Iterable<UserPlaylistSong>): List<UserPlaylistSong> =
        filterUniqueAdditions(emptyList(), songs)

    /**
     * 对解析后的 AudioFile 列表保序去重，确保同一歌单中绝不出现重复 identity 或四要素完全相同的条目。
     * 采用 O(N) 哈希索引，避免大歌单（1000+ 首）在主线程首帧渲染时触发 O(N²) 卡顿。
     */
    private fun deduplicateResolvedAudioList(songs: List<AudioFile>): List<AudioFile> {
        if (songs.size <= 1) return songs
        val capacity = (songs.size * 4 / 3) + 16
        val seenIdentityKeys = HashSet<String>(capacity)
        val seenQueueIds = HashSet<String>(capacity)
        val seenIds = HashSet<Long>(capacity)
        val seenNormalizedPaths = HashSet<String>(capacity)
        val seenMetaDurations = HashMap<String, MutableList<Long>>(capacity)
        val seenRawTitleArtists = HashSet<String>(capacity)
        val result = ArrayList<AudioFile>(songs.size)

        for (song in songs) {
            val identityKey = song.playlistIdentityKey()
            if (identityKey in seenIdentityKeys) continue

            val queueId = song.queueIdentity()
            if (queueId in seenQueueIds) continue

            if (song.id != 0L && song.id in seenIds) continue

            val normalizedPath = if (song.path.isNotBlank()) song.path.normalizedPath() else ""
            if (normalizedPath.isNotEmpty() && normalizedPath in seenNormalizedPaths) continue

            val title = song.title.trim()
            val metaKey = if (title.isNotEmpty()) {
                "${title.lowercase(Locale.ROOT)}\u0000${song.artist.trim().lowercase(Locale.ROOT)}\u0000${song.album.trim().lowercase(Locale.ROOT)}"
            } else {
                ""
            }
            if (metaKey.isNotEmpty()) {
                val durations = seenMetaDurations[metaKey]
                if (durations != null && durations.any { prevDuration ->
                        prevDuration == song.duration ||
                            (prevDuration > 0L && song.duration > 0L && kotlin.math.abs(prevDuration - song.duration) <= 1_000L)
                    }
                ) {
                    continue
                }
            }

            seenIdentityKeys.add(identityKey)
            seenQueueIds.add(queueId)
            if (song.id != 0L) seenIds.add(song.id)
            if (normalizedPath.isNotEmpty()) seenNormalizedPaths.add(normalizedPath)
            if (metaKey.isNotEmpty()) {
                seenMetaDurations.getOrPut(metaKey) { ArrayList(2) }.add(song.duration)
            }
            result.add(song)
        }
        return result
    }

    suspend fun createPlaylist(name: String): UserPlaylist? = withDatabase {
        val cleanName = name.trim()
        if (cleanName.isBlank()) return@withDatabase null
        mutationMutex.withLock {
            if (_playlists.value.any { it.name.equals(cleanName, ignoreCase = true) }) {
                return@withLock null
            }
            val now = System.currentTimeMillis()
            val playlist = UserPlaylist("playlist-${UUID.randomUUID()}", cleanName, emptyList(), now, now)
            dao.upsertPlaylist(playlist.toEntity(_playlists.value.size))
            _playlists.value = _playlists.value + playlist
            playlist
        }
    }

    suspend fun deletePlaylist(id: String): Boolean = withDatabase {
        if (id == FAVORITES_PLAYLIST_ID || id == DISLIKED_PLAYLIST_ID) return@withDatabase false
        mutationMutex.withLock {
            if (_playlists.value.none { it.id == id }) return@withLock false
            dao.deletePlaylist(id)
            _playlists.value = _playlists.value.filterNot { it.id == id }
            true
        }
    }

    suspend fun renamePlaylist(id: String, newName: String): Boolean = withDatabase {
        val cleanName = newName.trim()
        if (cleanName.isBlank()) return@withDatabase false
        mutationMutex.withLock {
            if (_playlists.value.any { it.id != id && it.name.equals(cleanName, ignoreCase = true) }) {
                return@withLock false
            }
            val current = _playlists.value.firstOrNull { it.id == id && !it.isSystemPlaylist }
                ?: return@withLock false
            val now = System.currentTimeMillis()
            dao.renamePlaylist(id, cleanName, now)
            _playlists.value = _playlists.value.map { playlist ->
                if (playlist.id == current.id) playlist.copy(name = cleanName, updatedAt = now)
                else playlist
            }
            true
        }
    }

    suspend fun addSongToPlaylist(playlistId: String, song: AudioFile) =
        addSongsToPlaylist(playlistId, listOf(song))

    suspend fun addSongsToPlaylist(playlistId: String, songs: Collection<AudioFile>) {
        addSongsToPlaylistAndReportAddedKeys(playlistId, songs)
    }

    suspend fun addSongsToPlaylistAndReportAddedKeys(playlistId: String, songs: Collection<AudioFile>): Set<String> =
        addOnlineSongsToPlaylistAndReportAddedKeys(playlistId, songs.map { it.toUserPlaylistSong() })

    suspend fun addOnlineSongToPlaylist(playlistId: String, song: UserPlaylistSong): Boolean =
        addOnlineSongsToPlaylistAndReportAddedKeys(playlistId, listOf(song)).isNotEmpty()

    suspend fun addOnlineSongsToPlaylistAndReportAddedKeys(playlistId: String, songs: Collection<UserPlaylistSong>): Set<String> = withDatabase {
        mutationMutex.withLock {
            val playlist = _playlists.value.firstOrNull { it.id == playlistId } ?: return@withLock emptySet<String>()
            val additions = filterUniqueAdditions(playlist.songs, songs)
            if (additions.isEmpty()) return@withLock emptySet<String>()

            val now = System.currentTimeMillis()
            MusicDatabase.getInstance(context).withTransaction {
                val startSortOrder = dao.maxSortOrderForPlaylist(playlistId) + 1
                dao.insertSongs(additions.mapIndexed { index, song ->
                    song.toEntity(playlistId, startSortOrder + index)
                })
                dao.touchPlaylist(playlistId, now)
            }
            _playlists.value = _playlists.value.map { current ->
                if (current.id == playlistId) {
                    current.copy(songs = current.songs + additions, updatedAt = now)
                } else {
                    current
                }
            }
            notifyPlaylistSongsMutated(playlistId, "add_songs")
            additions.mapTo(mutableSetOf()) { it.key }
        }
    }

    suspend fun removeSongFromPlaylist(playlistId: String, songKey: String): Boolean = withDatabase {
        mutationMutex.withLock {
            val playlist = _playlists.value.firstOrNull { it.id == playlistId } ?: return@withLock false
            if (playlist.songs.none { it.key == songKey }) return@withLock false
            val now = System.currentTimeMillis()
            dao.deleteSong(playlistId, songKey)
            dao.touchPlaylist(playlistId, now)
            onlineToLocalMatchCache.remove(songKey)
            _playlists.value = _playlists.value.map { current ->
                if (current.id == playlistId) {
                    current.copy(
                        songs = current.songs.filterNot { it.key == songKey },
                        updatedAt = now
                    )
                } else {
                    current
                }
            }
            notifyPlaylistSongsMutated(playlistId, "remove_song")
            true
        }
    }

    suspend fun removeSongsFromPlaylist(playlistId: String, songKeys: Collection<String>): Int = withDatabase {
        mutationMutex.withLock {
            val playlist = _playlists.value.firstOrNull { it.id == playlistId } ?: return@withLock 0
            val keySet = songKeys.toSet()
            val remaining = playlist.songs.filterNot { it.key in keySet }
            val removedCount = playlist.songs.size - remaining.size
            if (removedCount == 0) return@withLock 0
            val now = System.currentTimeMillis()
            dao.deleteSongs(playlistId, keySet.toList())
            dao.touchPlaylist(playlistId, now)
            keySet.forEach { onlineToLocalMatchCache.remove(it) }
            _playlists.value = _playlists.value.map { current ->
                if (current.id == playlistId) {
                    current.copy(songs = remaining, updatedAt = now)
                } else {
                    current
                }
            }
            notifyPlaylistSongsMutated(playlistId, "remove_songs")
            removedCount
        }
    }

    /**
     * 为歌单移除动作解析出所有应被删除的持久化 `stored.key` 集合。
     *
     * 混合歌单中，在线条目在离线保存后会解析为本地 `AudioFile`（路径变为 `/storage/...`，
     * 歌手分隔符、标题或扫描器读出的标签可能与原在线条目略有差异）。本方法按三层策略解析：
     * 1. 通过 `onlineToLocalMatchCache` 快照精确反查该展示项对应的原始 `stored.key`；
     * 2. 精确匹配 `stored.key` / `stored.path` / `playlistIdentityKey()`；
     * 3. 通过 `SongMatcher` 与宽松身份比对（兼容“歌手 - 歌名”文件名标题与未知歌手标签）兜底。
     */
    fun resolveStoredKeysForRemoval(
        playlist: UserPlaylist?,
        targetSongs: Collection<AudioFile>,
    ): Set<String> {
        if (playlist == null || targetSongs.isEmpty()) return emptySet()
        val storedSongs = playlist.songs
        if (storedSongs.isEmpty()) return emptySet()

        val result = linkedSetOf<String>()
        val targetPaths = targetSongs.mapNotNull { it.path.takeIf(String::isNotBlank)?.normalizedPath() }.toSet()
        val targetIdentityKeys = targetSongs.mapTo(mutableSetOf()) { it.playlistIdentityKey() }
        val targetIds = targetSongs.mapNotNull { it.id.takeIf { id -> id != 0L } }.toSet()

        targetSongs.forEach { song ->
            result.add(song.playlistIdentityKey())
            if (song.path.isNotBlank()) result.add(song.path)
        }

        // 1. 反向查阅在线→本地匹配缓存，100% 精准命中离线保存后被映射为本地文件的在线条目
        val cacheSnapshot = onlineToLocalMatchCache.snapshot()
        for (stored in storedSongs) {
            val cachedAudio = cacheSnapshot[stored.key] ?: continue
            val cachedNormPath = cachedAudio.path.normalizedPath()
            if (cachedAudio.playlistIdentityKey() in targetIdentityKeys ||
                (cachedNormPath.isNotBlank() && cachedNormPath in targetPaths) ||
                (cachedAudio.id != 0L && cachedAudio.id in targetIds)
            ) {
                result.add(stored.key)
                if (stored.path.isNotBlank()) result.add(stored.path)
            }
        }

        // 2. 精确标识 + 智能元数据匹配
        for (song in targetSongs) {
            val songIdKey = song.playlistIdentityKey()
            val songNormPath = song.path.normalizedPath()
            for (stored in storedSongs) {
                if (stored.key in result) continue
                val storedNormPath = stored.path.normalizedPath()
                val keyMatch = stored.key == songIdKey ||
                    stored.key == song.path ||
                    (songNormPath.isNotBlank() && storedNormPath == songNormPath) ||
                    (stored.id != 0L && stored.id == song.id)
                val metaMatch = sameLooseSongIdentity(stored, song) ||
                    SongMatcher.isMatched(
                        targetTitle = stored.title,
                        targetArtist = stored.artist,
                        candidateTitle = song.title,
                        candidateArtist = song.artist,
                        targetDurationMs = stored.duration,
                        candidateDurationMs = song.duration,
                        toleranceMs = 30_000L,
                    )
                // 兜底：若损坏文件被媒体库以“歌手 - 歌名”作为标题扫描，拆出后半段比对
                val fileNameTitleMatch = !keyMatch && !metaMatch && run {
                    val fileStem = song.path.substringAfterLast('/').substringBeforeLast('.')
                    val rawCandidate = song.title.ifBlank { fileStem }
                    val splitTitle = rawCandidate.substringAfter(" - ", "").trim()
                    if (splitTitle.isBlank()) {
                        false
                    } else {
                        val storedNormTitle = SongMatcher.normalizeForCompare(
                            SongMatcher.extractCoreTitle(stored.title, stored.artist)
                        )
                        val candidateNormTitle = SongMatcher.normalizeForCompare(
                            SongMatcher.extractCoreTitle(splitTitle, stored.artist)
                        )
                        storedNormTitle.isNotBlank() && storedNormTitle == candidateNormTitle
                    }
                }
                if (keyMatch || metaMatch || fileNameTitleMatch) {
                    result.add(stored.key)
                    if (stored.path.isNotBlank()) result.add(stored.path)
                }
            }
        }
        return result
    }

    /** Resolves stored identities against the live library so edited tags and artwork stay current. */
    fun resolveSongs(playlist: UserPlaylist?, librarySongs: List<AudioFile>): List<AudioFile> {
        playlist ?: return emptyList()
        val byIdentity = librarySongs.associateBy { it.playlistIdentityKey() }
        val byPath = buildMap<String, AudioFile> {
            librarySongs.forEach { song -> song.path.pathCandidates().forEach { putIfAbsent(it, song) } }
        }
        return deduplicateResolvedAudioList(
            playlist.songs.mapNotNull { stored ->
                byIdentity[stored.key]
                    ?: stored.path.pathCandidates().firstNotNullOfOrNull(byPath::get)
                    ?: stored.toAudioFile().takeIf { File(it.path).exists() }
            }
        )
    }

    /**
     * 一个歌单里的**在线曲目**（P2-05b）。
     */
    fun onlineSongsOf(playlist: UserPlaylist?): List<UserPlaylistSong> =
        playlist?.songs?.filter { it.isOnlineEntry() }.orEmpty()

    /**
     * 主线程零 I/O 极速预览：用于歌单详情页下钻转场首帧立即渲染列表，绝不阻塞动画。
     * 1. 优先 O(1) 命中整单精确快照；
     * 2. 未命中时，仅访问纯内存缓存（绝不在主线程触碰磁盘 MMKV/JSON 解析），统一复用 `onlineToLocalMatchCache`，
     *    彻底杜绝返回再进入时网络歌曲还原为本地属性以及首帧主线程卡顿。
     */
    fun peekCachedPlaylistSongs(
        playlist: UserPlaylist?,
        librarySongs: List<AudioFile>,
    ): List<AudioFile> {
        playlist ?: return emptyList()
        peekExactSnapshot(playlist, librarySongs)?.let { return it }

        val cachedLookup = libraryLookupCache?.takeIf { it.sourceSongs === librarySongs }
        val rawList = playlist.songs.map { stored ->
            val refKey = stored.key.ifBlank { stored.path }
            val cached = onlineToLocalMatchCache.get(stored.key)
            if (cached != null) {
                val fallbackCover = stored.albumArtPath.takeIf { isValidExternalArtworkUrl(it, refKey) }.orEmpty().ifBlank {
                    artworkFallbackDelegate?.peekCachedArtworkUrlInMemory(stored.title, stored.artist, stored.key)
                        ?.takeIf { isValidExternalArtworkUrl(it, refKey) }.orEmpty()
                }
                if (isDefaultOrPlaceholderArtwork(cached.albumArtPath) ||
                    isForeignPlatformArtwork(cached.path, null, cached.albumArtPath)
                ) {
                    cached.copy(albumArtPath = fallbackCover)
                } else {
                    cached
                }
            } else if (stored.isOnlineEntry()) {
                val fallbackCover = stored.albumArtPath.takeIf { isValidExternalArtworkUrl(it, refKey) }.orEmpty().ifBlank {
                    artworkFallbackDelegate?.peekCachedArtworkUrlInMemory(stored.title, stored.artist, stored.key)
                        ?.takeIf { isValidExternalArtworkUrl(it, refKey) }.orEmpty()
                }
                stored.toAudioFile().let { audio ->
                    if (isDefaultOrPlaceholderArtwork(audio.albumArtPath) ||
                        isForeignPlatformArtwork(refKey, null, audio.albumArtPath)
                    ) {
                        audio.copy(albumArtPath = fallbackCover)
                    } else audio
                }
            } else {
                val matchedLocal = cachedLookup?.byIdentity?.get(stored.key)
                if (matchedLocal != null) {
                    if (isDefaultOrPlaceholderArtwork(matchedLocal.albumArtPath)) {
                        val fallbackCover = artworkFallbackDelegate?.peekCachedArtworkUrlInMemory(stored.title, stored.artist, stored.key)
                            ?.takeIf { isValidExternalArtworkUrl(it, refKey) }.orEmpty()
                        if (fallbackCover.isNotBlank() || matchedLocal.albumArtPath.isNotBlank()) {
                            matchedLocal.copy(albumArtPath = fallbackCover)
                        } else matchedLocal
                    } else {
                        matchedLocal
                    }
                } else if (librarySongs.isEmpty() && stored.title.isNotBlank() && !stored.path.startsWith("content://", ignoreCase = true)) {
                    // 无本地音乐库且尚未写入单曲缓存时，仅查纯内存元数据或缺失路径缓存，首帧直接构造网络虚拟歌曲且绝不阻塞主线程
                    val cachedMeta = artworkFallbackDelegate?.peekCachedMetadataInMemory(stored.title, stored.artist, stored.key)
                    val pathKnownMissing = stored.path.isBlank() || stored.path in missingLocalPathCache
                    if (cachedMeta != null || pathKnownMissing) {
                        buildVirtualOnlineAudio(stored, cachedMeta, memoryOnlyCoverLookup = true)
                    } else {
                        stored.toAudioFile().let { audio ->
                            if (isDefaultOrPlaceholderArtwork(audio.albumArtPath)) audio.copy(albumArtPath = "") else audio
                        }
                    }
                } else {
                    stored.toAudioFile().let { audio ->
                        if (isDefaultOrPlaceholderArtwork(audio.albumArtPath)) audio.copy(albumArtPath = "") else audio
                    }
                }
            }
        }
        return deduplicateResolvedAudioList(rawList)
    }

    private fun buildVirtualOnlineAudio(
        stored: UserPlaylistSong,
        cachedMeta: ResolvedOnlineTrackMetadata?,
        memoryOnlyCoverLookup: Boolean = false,
    ): AudioFile {
        val platformId = cachedMeta?.platformId?.takeIf(String::isNotBlank) ?: "qq"
        val refKey = stored.key.ifBlank { stored.path }
        val cachedCover = cachedMeta?.coverUrl?.takeIf { isValidExternalArtworkUrl(it, refKey, platformId) }
            ?: (if (memoryOnlyCoverLookup) {
                artworkFallbackDelegate?.peekCachedArtworkUrlInMemory(stored.title, stored.artist, stored.key)
            } else {
                artworkFallbackDelegate?.getCachedArtworkUrl(stored.title, stored.artist, stored.key)
            })?.takeIf { isValidExternalArtworkUrl(it, refKey, platformId) }.orEmpty()
        val cleanedArtPath = stored.albumArtPath.takeIf { isValidExternalArtworkUrl(it, refKey, platformId) }
            .orEmpty()
            .ifBlank { cachedCover }
        val baseAudio = stored.toAudioFile()
        if (stored.title.isBlank()) {
            return baseAudio.copy(albumArtPath = cleanedArtPath)
        }
        val virtualSongId = cachedMeta?.songId?.takeIf(String::isNotBlank)
            ?: "${stored.title}_${stored.artist}".hashCode().toString()
        val onlinePath = "online://$platformId/$virtualSongId"
        return baseAudio.copy(
            path = onlinePath,
            title = baseAudio.title.ifBlank { cachedMeta?.title.orEmpty() },
            artist = baseAudio.artist.ifBlank { cachedMeta?.artist.orEmpty() },
            album = baseAudio.album.ifBlank { cachedMeta?.album.orEmpty() },
            duration = if (baseAudio.duration > 0L) baseAudio.duration else (cachedMeta?.durationMs ?: 0L),
            albumArtPath = cleanedArtPath,
            encodingFormat = com.rawsmusic.module.data.source.playback.MUSIC_SOURCE_ONLINE_ENCODING_MARKER,
        )
    }

    /**
     * IO 线程轻量探活：检查当前歌单已缓存快照中匹配到的本地物理文件是否被外部或应用内删除。
     * - 若全部本地文件仍存在，直接返回 `null`（零重算、零界面重组）；
     * - 一旦发现任意本地文件已删除，立即使该歌单快照与对应单曲缓存失效并重新解析，立刻自愈切回网络音源。
     */
    fun verifySnapshotLocalFilesAndHeal(
        playlist: UserPlaylist?,
        librarySongs: List<AudioFile>,
    ): List<AudioFile>? {
        playlist ?: return null
        val snap = peekExactSnapshot(playlist, librarySongs) ?: return null
        if (!hasMissingLocalFileInSnapshot(snap)) return null
        invalidateDeletedLocalEntries(playlist, snap)
        val healed = resolveOrderedPlaylistSongs(playlist, librarySongs)
        _matchCacheVersion.value++
        return healed
    }

    private fun hasMissingLocalFileInSnapshot(songs: List<AudioFile>): Boolean {
        for (audio in songs) {
            val p = audio.path
            if (p.isBlank() ||
                p.startsWith("online://", ignoreCase = true) ||
                p.startsWith("content://", ignoreCase = true)
            ) {
                continue
            }
            if (p in missingLocalPathCache || !File(p).isFile) {
                missingLocalPathCache.add(p)
                return true
            }
        }
        return false
    }

    private fun invalidateDeletedLocalEntries(playlist: UserPlaylist, snapshotSongs: List<AudioFile>) {
        resolvedSnapshotByPlaylistId.remove(playlist.id)
        val missingPaths = HashSet<String>()
        for (audio in snapshotSongs) {
            val p = audio.path
            if (p.isNotBlank() &&
                !p.startsWith("online://", ignoreCase = true) &&
                !p.startsWith("content://", ignoreCase = true) &&
                !File(p).isFile
            ) {
                missingLocalPathCache.add(p)
                missingPaths.add(p)
            }
        }
        if (missingPaths.isNotEmpty()) {
            for (stored in playlist.songs) {
                val cached = onlineToLocalMatchCache.get(stored.key)
                if (cached != null && cached.path in missingPaths) {
                    onlineToLocalMatchCache.remove(stored.key)
                }
            }
        }
    }

    /**
     * 混合歌单的曲目智能解析：保留歌单原本的排列顺序。
     *
     * 特征（规则 3）：当在线歌曲在本地曲库中存在同名、同歌手且时长基本一致（误差不超过 5 秒）的本地歌曲时，
     * 优先将其解析为本地音源（同时保留在线网络封面），实现本地音源优先播放。
     */
    fun resolveOrderedPlaylistSongs(
        playlist: UserPlaylist?,
        librarySongs: List<AudioFile>,
        triggerArtworkResolution: Boolean = true,
        sharedDownloadedFiles: Set<String>? = null,
        sharedCompletedTasks: List<MusicSourceDownloadTask>? = null,
        skipSnapshotDiskVerify: Boolean = false,
    ): List<AudioFile> {
        playlist ?: return emptyList()
        peekExactSnapshot(playlist, librarySongs)?.let { cachedSnap ->
            // 命中跨冷启动持久化快照（曲库内容未更新且歌单歌曲未增删）时直接复用，跳过逐首磁盘核验与重新识别
            return cachedSnap
        }

        val hasLocalLibrary = librarySongs.isNotEmpty()
        val lookup = getOrBuildLibraryLookup(librarySongs)
        val byIdentity = lookup.byIdentity
        val byPath = lookup.byPath

        // 复用全库缓存的 SongMatcher 索引（线程安全懒加载，整个曲库生命周期仅构建一次）
        val localSongIndex by lazy(LazyThreadSafetyMode.NONE) {
            if (hasLocalLibrary) lookup.songIndex else null
        }

        // 离线下载目录文件快照（优先复用批量传入的快照，避免多歌单重复扫描磁盘目录）
        val downloadDir = MusicSourceDownloadController.publicDownloadDirectory()
        val downloadedFilesSnapshot: Set<String>? by lazy(LazyThreadSafetyMode.NONE) {
            sharedDownloadedFiles ?: if (downloadDir.exists() && downloadDir.isDirectory) {
                downloadDir.list()?.map { it.lowercase(Locale.ROOT) }?.toSet()
            } else {
                emptySet()
            }
        }

        // 下载任务快照（优先复用批量传入的快照）
        val completedTasksSnapshot by lazy(LazyThreadSafetyMode.NONE) {
            sharedCompletedTasks ?: MusicSourceDownloadController.tasks.value.filter {
                it.status == MusicSourceDownloadStatus.Completed && it.localUri.isNotBlank()
            }
        }

        fun isUsableLocalAudio(audio: AudioFile): Boolean {
            val p = audio.path
            if (p.isBlank() || p.startsWith("online://", ignoreCase = true)) return false
            if (p.startsWith("content://", ignoreCase = true)) return true
            if (p in missingLocalPathCache) return false
            val file = File(p)
            if (!file.isFile) {
                missingLocalPathCache.add(p)
                return false
            }
            // 文件已确认物理存在，且曲库扫描器已解析出有效音频流参数（时长+采样率），跳过重 I/O 的文件头读盘
            if (audio.duration > 0L && audio.sampleRate > 0) return true
            val len = file.length()
            if (len < 12L) return false
            val headerKey = "$p|$len|${file.lastModified()}"
            localAudioHeaderValidCache.get(headerKey)?.let { return it }
            val valid = MusicSourceDownloadController.isValidLocalAudioFile(file)
            localAudioHeaderValidCache.put(headerKey, valid)
            return valid
        }

        // 批量寻源封面计数器：单次解析最多触发前 60 首未有元数据/封面的异步寻源，配合后台批量防抖提交高效补齐
        var artworkResolutionCount = 0

        // 本地音源优先原则：无论歌单是否为混合歌单，在线条目若在本地曲库中有对应音频，
        // 一律优先使用本地音源播放，实现 0 延迟秒开，避免网络寻源开销与超时；
        // 本地条目若因换机或路径微调未命中原路径，自动通过智能匹配器自愈找回或转为在线虚拟歌曲并缓存结果。
        val capacity = (playlist.songs.size * 4 / 3) + 16
        val uniqueResolved = ArrayList<AudioFile>(playlist.songs.size)
        val duplicateStoredKeys = LinkedHashSet<String>()
        val seenIdentityKeys = HashSet<String>(capacity)
        val seenQueueIds = HashSet<String>(capacity)
        val seenIds = HashSet<Long>(capacity)
        val seenNormalizedPaths = HashSet<String>(capacity)
        val seenMetaDurations = HashMap<String, MutableList<Long>>(capacity)
        val seenRawTitleArtists = HashSet<String>(capacity)
        val keyOccurrenceCounts by lazy(LazyThreadSafetyMode.NONE) {
            playlist.songs.groupingBy { it.key }.eachCount()
        }

        for (stored in playlist.songs) {
            val resolvedAudio: AudioFile = if (stored.isOnlineEntry()) {
                val cacheKey = stored.key
                val refKey = stored.key.ifBlank { stored.path }
                val cachedCover = artworkFallbackDelegate?.getCachedArtworkUrl(stored.title, stored.artist, refKey)
                    ?.takeIf { isValidExternalArtworkUrl(it, refKey) }.orEmpty()
                val cleanedArtPath = stored.albumArtPath.takeIf { isValidExternalArtworkUrl(it, refKey) }
                    .orEmpty()
                    .ifBlank { cachedCover }

                // 若当前在线条目无有效同源封面（含默认占位图或跨平台错位脏封面），自动从原声平台（或 QQ 音乐）异步寻源自愈
                if (triggerArtworkResolution && cleanedArtPath.isBlank() && stored.title.isNotBlank() && artworkResolutionCount < 60) {
                    artworkResolutionCount++
                    artworkFallbackDelegate?.requestArtworkResolution(stored.title, stored.artist, refKey)
                }

                fun buildOnlineAudio(): AudioFile {
                    return stored.toAudioFile().let { song ->
                        if (isDefaultOrPlaceholderArtwork(song.albumArtPath) ||
                            isForeignPlatformArtwork(refKey, null, song.albumArtPath)
                        ) {
                            song.copy(albumArtPath = cleanedArtPath)
                        } else {
                            song
                        }
                    }
                }

                fun inheritMetadataAndCoverIfNeeded(audio: AudioFile): AudioFile {
                    // 1. 若匹配到的本地记录尚处于快速扫描的“文件名占位”状态（缺少歌手/专辑标签），
                    //    优先继承原在线条目的真实歌名、歌手与专辑，避免列表直接显示文件名。
                    val fileStem = audio.path.substringAfterLast('/').substringBeforeLast('.')
                    val looksLikeFileNamePlaceholder = audio.artist.isBlank() &&
                        (audio.title.isBlank() || audio.title.equals(fileStem, ignoreCase = true))
                    val enriched = if (looksLikeFileNamePlaceholder) {
                        audio.copy(
                            title = stored.title.ifBlank { audio.title },
                            artist = stored.artist.ifBlank { audio.artist },
                            album = audio.album.ifBlank { stored.album },
                        )
                    } else if (audio.album.isBlank() && stored.album.isNotBlank()) {
                        audio.copy(album = stored.album)
                    } else {
                        audio
                    }
                    // 2. 清洗默认占位图及跨平台错位封面，补充有效同源网络封面作为外置回退。
                    return if (isDefaultOrPlaceholderArtwork(enriched.albumArtPath) ||
                        isForeignPlatformArtwork(refKey, null, enriched.albumArtPath)
                    ) {
                        if (cleanedArtPath.isNotBlank() || enriched.albumArtPath.isNotBlank()) {
                            enriched.copy(albumArtPath = cleanedArtPath)
                        } else {
                            enriched
                        }
                    } else {
                        enriched
                    }
                }

                val cached = onlineToLocalMatchCache.get(cacheKey)
                if (cached != null) {
                    if (cached.path.startsWith("online://")) {
                        // 负缓存命中：此前已确认无本地匹配，直接返回在线音频，0ms 秒开（补齐最新封面）
                        inheritMetadataAndCoverIfNeeded(cached)
                    } else if (isUsableLocalAudio(cached)) {
                        // 正缓存命中：本地匹配文件完整有效，直接返回（补齐缺失标签与外置封面回退）
                        inheritMetadataAndCoverIfNeeded(cached)
                    } else {
                        // 之前匹配的本地物理文件被删除、移动或已损坏，重新走匹配
                        val onlineAudioFile = buildOnlineAudio()
                        var matchedLocal = if (hasLocalLibrary) {
                            SongMatcher.findBestLocalMatch(onlineAudioFile, librarySongs, localSongIndex)
                                ?.takeIf(::isUsableLocalAudio)
                        } else null
                        if (matchedLocal == null) {
                            matchedLocal = findDownloadedTaskMatch(onlineAudioFile, completedTasksSnapshot)
                        }
                        if (matchedLocal == null) {
                            matchedLocal = probeDownloadedFile(onlineAudioFile, downloadedFilesSnapshot)
                        }
                        val result = matchedLocal?.let(::inheritMetadataAndCoverIfNeeded) ?: onlineAudioFile
                        if (hasLocalLibrary || !result.path.startsWith("online://")) {
                            onlineToLocalMatchCache.put(cacheKey, result)
                        }
                        result
                    }
                } else {
                    // 缓存未命中：执行匹配流程，并将结果（无论是本地还是 online 虚拟音频）均写入 LRU 缓存，阻断重复扫描
                    val onlineAudioFile = buildOnlineAudio()
                    var matchedLocal = if (hasLocalLibrary) {
                        SongMatcher.findBestLocalMatch(onlineAudioFile, librarySongs, localSongIndex)
                            ?.takeIf(::isUsableLocalAudio)
                    } else null
                    if (matchedLocal == null) {
                        matchedLocal = findDownloadedTaskMatch(onlineAudioFile, completedTasksSnapshot)
                    }
                    if (matchedLocal == null) {
                        matchedLocal = probeDownloadedFile(onlineAudioFile, downloadedFilesSnapshot)
                    }
                    val result = matchedLocal?.let(::inheritMetadataAndCoverIfNeeded) ?: onlineAudioFile
                    if (hasLocalLibrary || !result.path.startsWith("online://")) {
                        onlineToLocalMatchCache.put(cacheKey, result)
                    }
                    result
                }
            } else {
                val cacheKey = stored.key
                val cached = onlineToLocalMatchCache.get(cacheKey)
                if (cached != null && cached.path.startsWith("online://")) {
                    // 高速缓存命中：此前已确认本地无此物理文件并识别为网络歌曲，直接 O(1) 复用，0 磁盘 I/O
                    val cachedMeta = artworkFallbackDelegate?.getCachedMetadata(stored.title, stored.artist, stored.key)
                    val hintPlatform = cachedMeta?.platformId ?: "qq"
                    val hasValidMetaCover = isValidExternalArtworkUrl(cachedMeta?.coverUrl, cached.path, hintPlatform)
                    val hasValidStoredCover = isValidExternalArtworkUrl(stored.albumArtPath, cached.path, hintPlatform)
                    val hasValidCachedCover = isValidExternalArtworkUrl(cached.albumArtPath, cached.path, hintPlatform)
                    if (triggerArtworkResolution &&
                        (!hasValidMetaCover && !hasValidStoredCover && !hasValidCachedCover) &&
                        stored.title.isNotBlank() && artworkResolutionCount < 60
                    ) {
                        artworkResolutionCount++
                        artworkFallbackDelegate?.requestArtworkResolution(stored.title, stored.artist, cached.path)
                    }
                    if (cachedMeta != null) {
                        val merged = buildVirtualOnlineAudio(stored, cachedMeta)
                        if (merged != cached) {
                            onlineToLocalMatchCache.put(cacheKey, merged)
                        }
                        merged
                    } else {
                        val fallbackCover = stored.albumArtPath.takeIf { isValidExternalArtworkUrl(it, cached.path, hintPlatform) }.orEmpty().ifBlank {
                            artworkFallbackDelegate?.getCachedArtworkUrl(stored.title, stored.artist, cached.path)
                                ?.takeIf { isValidExternalArtworkUrl(it, cached.path, hintPlatform) }.orEmpty()
                        }
                        if (isDefaultOrPlaceholderArtwork(cached.albumArtPath) ||
                            isForeignPlatformArtwork(cached.path, hintPlatform, cached.albumArtPath)
                        ) {
                            cached.copy(albumArtPath = fallbackCover).also {
                                onlineToLocalMatchCache.put(cacheKey, it)
                            }
                        } else {
                            cached
                        }
                    }
                } else if (cached != null && isUsableLocalAudio(cached)) {
                    // 本地正缓存命中：若封面缺失或为默认占位图，清洗并优先从 QQ 音乐补齐真实封面
                    if (isDefaultOrPlaceholderArtwork(cached.albumArtPath) && stored.title.isNotBlank()) {
                        val cachedCover = artworkFallbackDelegate?.getCachedArtworkUrl(stored.title, stored.artist, stored.key)
                            ?.takeIf(::isValidExternalArtworkUrl).orEmpty()
                        if (cachedCover.isNotBlank()) {
                            cached.copy(albumArtPath = cachedCover).also {
                                onlineToLocalMatchCache.put(cacheKey, it)
                            }
                        } else {
                            if (triggerArtworkResolution && artworkResolutionCount < 60) {
                                artworkResolutionCount++
                                artworkFallbackDelegate?.requestArtworkResolution(stored.title, stored.artist, stored.key)
                            }
                            if (cached.albumArtPath.isNotBlank()) {
                                cached.copy(albumArtPath = "").also { onlineToLocalMatchCache.put(cacheKey, it) }
                            } else cached
                        }
                    } else {
                        cached
                    }
                } else {
                    val matched = (if (hasLocalLibrary) {
                        (byIdentity[stored.key]
                            ?: stored.path.pathCandidates().firstNotNullOfOrNull(byPath::get))
                            ?.takeIf(::isUsableLocalAudio)
                    } else {
                        null
                    }) ?: stored.toAudioFile().takeIf(::isUsableLocalAudio) ?: if (hasLocalLibrary) {
                        SongMatcher.findBestLocalMatch(stored.toAudioFile(), librarySongs, localSongIndex)
                            ?.takeIf(::isUsableLocalAudio)
                    } else {
                        null
                    }

                    if (matched != null) {
                        // 若本地物理文件缺少外置封面路径或为默认占位图，清洗并优先从 QQ 音乐获取真实封面作为回退
                        val localResult = if (isDefaultOrPlaceholderArtwork(matched.albumArtPath) && stored.title.isNotBlank()) {
                            val cachedCover = artworkFallbackDelegate?.getCachedArtworkUrl(stored.title, stored.artist, stored.key)
                                ?.takeIf(::isValidExternalArtworkUrl).orEmpty()
                            if (cachedCover.isNotBlank()) {
                                matched.copy(albumArtPath = cachedCover)
                            } else {
                                if (triggerArtworkResolution && artworkResolutionCount < 60) {
                                    artworkResolutionCount++
                                    artworkFallbackDelegate?.requestArtworkResolution(stored.title, stored.artist, stored.key)
                                }
                                if (matched.albumArtPath.isNotBlank()) matched.copy(albumArtPath = "") else matched
                            }
                        } else {
                            matched
                        }
                        onlineToLocalMatchCache.put(cacheKey, localResult)
                        localResult
                    } else {
                        // 本地歌曲在手机中已无物理文件（被删除、换机或云同步且无本地音乐库）：
                        // 1. 优先从 QQ 音乐平台获取并补齐歌曲标签信息（专辑/歌手/时长/封面）；
                        // 2. 运行时转为在线播放身份（online://qq/...），并写入缓存确保返回再进入 0ms 秒开不还原；
                        // 3. 数据库仍保留原 stored.key，后续扫描到本地曲库或离线下载后自动无缝切回本地。
                        val cachedMeta = artworkFallbackDelegate?.getCachedMetadata(stored.title, stored.artist, stored.key)
                        val hintPlatform = cachedMeta?.platformId ?: "qq"
                        val virtualAudio = buildVirtualOnlineAudio(stored, cachedMeta)
                        val hasValidCover = isValidExternalArtworkUrl(cachedMeta?.coverUrl, virtualAudio.path, hintPlatform) ||
                            isValidExternalArtworkUrl(stored.albumArtPath, virtualAudio.path, hintPlatform)
                        if (triggerArtworkResolution && (cachedMeta == null || !hasValidCover) && stored.title.isNotBlank() && artworkResolutionCount < 60) {
                            artworkResolutionCount++
                            val resolveKey = if (virtualAudio.path.startsWith("online://") && cachedMeta?.songId?.isNotBlank() == true) {
                                virtualAudio.path
                            } else {
                                stored.key
                            }
                            artworkFallbackDelegate?.requestArtworkResolution(stored.title, stored.artist, resolveKey)
                        }
                        if (hasLocalLibrary && virtualAudio.path.startsWith("online://")) {
                            onlineToLocalMatchCache.put(cacheKey, virtualAudio)
                        }
                        virtualAudio
                    }
                }
            }

            // O(1) 哈希去重判定，彻底消除大歌单下 O(N²) 线性扫描引发的 CPU 抖动与 GC 卡顿
            val identityKey = resolvedAudio.playlistIdentityKey()
            val queueId = resolvedAudio.queueIdentity()
            val normalizedPath = if (resolvedAudio.path.isNotBlank()) resolvedAudio.path.normalizedPath() else ""
            val titleTrim = resolvedAudio.title.trim()
            val metaKey = if (titleTrim.isNotEmpty()) {
                "${titleTrim.lowercase(Locale.ROOT)}\u0000${resolvedAudio.artist.trim().lowercase(Locale.ROOT)}\u0000${resolvedAudio.album.trim().lowercase(Locale.ROOT)}"
            } else {
                ""
            }
            val isDuplicate = identityKey in seenIdentityKeys ||
                queueId in seenQueueIds ||
                (resolvedAudio.id != 0L && resolvedAudio.id in seenIds) ||
                (normalizedPath.isNotEmpty() && normalizedPath in seenNormalizedPaths) ||
                (metaKey.isNotEmpty() && seenMetaDurations[metaKey]?.any { prevDuration ->
                    prevDuration == resolvedAudio.duration ||
                        (prevDuration > 0L && resolvedAudio.duration > 0L && kotlin.math.abs(prevDuration - resolvedAudio.duration) <= 1_000L)
                } == true)

            val rawTitleArtistKey = "${stored.title.trim()}\u0000${stored.artist.trim()}"
            val hasDistinctRawTitleArtist = stored.title.trim().isNotBlank() && rawTitleArtistKey !in seenRawTitleArtists

            if (!isDuplicate) {
                seenIdentityKeys.add(identityKey)
                seenQueueIds.add(queueId)
                if (resolvedAudio.id != 0L) seenIds.add(resolvedAudio.id)
                if (normalizedPath.isNotEmpty()) seenNormalizedPaths.add(normalizedPath)
                if (metaKey.isNotEmpty()) {
                    seenMetaDurations.getOrPut(metaKey) { ArrayList(2) }.add(resolvedAudio.duration)
                }
                if (stored.title.trim().isNotBlank()) seenRawTitleArtists.add(rawTitleArtistKey)
                uniqueResolved.add(resolvedAudio)
            } else if (stored.isOnlineEntry() && hasDistinctRawTitleArtist) {
                // 用户明确添加了不同标题/版本的在线歌曲（如“最紧要好玩(搞笑版本) - xxx”），
                // 即使 SongMatcher 误将其匹配到歌单中已有的同名本地曲目，也严禁静默删除，
                // 直接保留其独立的在线条目供展示与播放。
                val rawOnline = stored.toAudioFile()
                val rawId = rawOnline.playlistIdentityKey()
                val rawQueueId = rawOnline.queueIdentity()
                seenIdentityKeys.add(rawId)
                seenQueueIds.add(rawQueueId)
                seenRawTitleArtists.add(rawTitleArtistKey)
                uniqueResolved.add(rawOnline)
            } else if (stored.key.isNotBlank() && keyOccurrenceCounts[stored.key] == 1 && !hasDistinctRawTitleArtist) {
                // 仅当两条不同 key 的记录原始标题与作者也完全一致时，才作为冗余 key 后台清理
                duplicateStoredKeys.add(stored.key)
            }
        }

        if (duplicateStoredKeys.isNotEmpty() && !playlist.id.startsWith("attitude:")) {
            val targetPlaylistId = playlist.id
            databaseScope.launch {
                runCatching { removeSongsFromPlaylist(targetPlaylistId, duplicateStoredKeys) }
            }
        }

        val snapshot = CachedPlaylistSnapshot(
            updatedAt = playlist.updatedAt,
            songCount = playlist.songs.size,
            songsKeyHash = playlistSongsKeyHash(playlist),
            libraryFingerprint = libraryFingerprint(librarySongs),
            completedDownloads = completedDownloadCount(),
            songs = uniqueResolved,
        )
        resolvedSnapshotByPlaylistId[playlist.id] = snapshot
        savePersistedSnapshotAsync(playlist.id, snapshot)
        return uniqueResolved
    }

    /**
     * O(1) 纯内存预览所有已命中缓存快照的歌单本地/网络曲数统计（零 I/O、零匹配计算），
     * 供歌单总览页首帧立即呈现，消除二次进入时的空白与闪烁。
     */
    fun peekAllCachedSourceCounts(
        playlists: List<UserPlaylist>,
        librarySongs: List<AudioFile>,
    ): Map<String, PlaylistSourceCounts> {
        if (playlists.isEmpty()) return emptyMap()
        val result = HashMap<String, PlaylistSourceCounts>(playlists.size)
        for (pl in playlists) {
            if (pl.songs.isEmpty()) {
                result[pl.id] = PlaylistSourceCounts(0, 0, 0)
            } else {
                peekExactSnapshot(pl, librarySongs)?.let { snap ->
                    val onlineCount = snap.count { it.path.startsWith("online://") }
                    result[pl.id] = PlaylistSourceCounts(
                        totalCount = snap.size,
                        localCount = (snap.size - onlineCount).coerceAtLeast(0),
                        onlineCount = onlineCount,
                    )
                }
            }
        }
        return result
    }

    /**
     * 歌单总览页高速批量统计所有歌单的本地/网络歌曲数量：
     * 1. 全局仅构建一次本地曲库哈希索引与 SongMatcher 索引、仅扫描一次下载目录；
     * 2. 已命中快照的歌单 O(1) 直接返回，免去数千次无意义的 File.isFile 系统调用；
     * 3. 跳过总览页用不到的逐首网络封面寻源，彻底阻断 matchCacheVersion 连锁重算雪崩；
     * 4. 未命中快照的多个歌单使用多核并行匹配（Dispatchers.Default），大幅提速。
     */
    suspend fun computeAllPlaylistSourceCounts(
        playlists: List<UserPlaylist>,
        librarySongs: List<AudioFile>,
    ): Map<String, PlaylistSourceCounts> = withContext(Dispatchers.Default) {
        if (playlists.isEmpty()) return@withContext emptyMap()
        ensureLibraryCacheFresh(librarySongs)

        val result = ConcurrentHashMap<String, PlaylistSourceCounts>(playlists.size)
        val pending = ArrayList<UserPlaylist>(playlists.size)
        for (pl in playlists) {
            if (pl.songs.isEmpty()) {
                result[pl.id] = PlaylistSourceCounts(0, 0, 0)
                continue
            }
            val cachedSnap = peekExactSnapshot(pl, librarySongs)
            if (cachedSnap != null) {
                val onlineCount = cachedSnap.count { it.path.startsWith("online://") }
                result[pl.id] = PlaylistSourceCounts(
                    totalCount = cachedSnap.size,
                    localCount = (cachedSnap.size - onlineCount).coerceAtLeast(0),
                    onlineCount = onlineCount,
                )
            } else {
                pending.add(pl)
            }
        }
        if (pending.isEmpty()) return@withContext result

        // 统一预热共享索引与磁盘快照（所有待计算歌单只建 1 次索引、只扫 1 次下载目录）
        val lookup = getOrBuildLibraryLookup(librarySongs)
        if (librarySongs.isNotEmpty()) {
            lookup.songIndex
        }
        val sharedCompletedTasks = MusicSourceDownloadController.tasks.value.filter {
            it.status == MusicSourceDownloadStatus.Completed && it.localUri.isNotBlank()
        }
        val sharedDownloadedFiles = withContext(Dispatchers.IO) {
            val downloadDir = MusicSourceDownloadController.publicDownloadDirectory()
            if (downloadDir.exists() && downloadDir.isDirectory) {
                downloadDir.list()?.map { it.lowercase(Locale.ROOT) }?.toSet() ?: emptySet()
            } else {
                emptySet()
            }
        }

        if (pending.size == 1) {
            val pl = pending[0]
            val resolved = resolveOrderedPlaylistSongs(
                playlist = pl,
                librarySongs = librarySongs,
                triggerArtworkResolution = false,
                sharedDownloadedFiles = sharedDownloadedFiles,
                sharedCompletedTasks = sharedCompletedTasks,
                skipSnapshotDiskVerify = true,
            )
            val onlineCount = resolved.count { it.path.startsWith("online://") }
            result[pl.id] = PlaylistSourceCounts(
                totalCount = resolved.size,
                localCount = (resolved.size - onlineCount).coerceAtLeast(0),
                onlineCount = onlineCount,
            )
        } else {
            coroutineScope {
                pending.map { pl ->
                    async(Dispatchers.Default) {
                        val resolved = resolveOrderedPlaylistSongs(
                            playlist = pl,
                            librarySongs = librarySongs,
                            triggerArtworkResolution = false,
                            sharedDownloadedFiles = sharedDownloadedFiles,
                            sharedCompletedTasks = sharedCompletedTasks,
                            skipSnapshotDiskVerify = true,
                        )
                        val onlineCount = resolved.count { it.path.startsWith("online://") }
                        result[pl.id] = PlaylistSourceCounts(
                            totalCount = resolved.size,
                            localCount = (resolved.size - onlineCount).coerceAtLeast(0),
                            onlineCount = onlineCount,
                        )
                    }
                }.awaitAll()
            }
        }
        result
    }

    /**
     * 实时计算单个歌单的本地/网络歌曲数量。
     * 复用 [resolveOrderedPlaylistSongs] 的完整本地曲库对齐与磁盘核验结果，
     * 保证歌单列表页与歌单详情页的统计口径完全一致。
     */
    fun computePlaylistSourceCounts(
        playlist: UserPlaylist?,
        librarySongs: List<AudioFile>,
    ): PlaylistSourceCounts {
        if (playlist == null || playlist.songs.isEmpty()) {
            return PlaylistSourceCounts(totalCount = 0, localCount = 0, onlineCount = 0)
        }
        val resolved = resolveOrderedPlaylistSongs(
            playlist = playlist,
            librarySongs = librarySongs,
            triggerArtworkResolution = false,
            skipSnapshotDiskVerify = true,
        )
        val onlineCount = resolved.count { it.path.startsWith("online://") }
        val localCount = (resolved.size - onlineCount).coerceAtLeast(0)
        return PlaylistSourceCounts(
            totalCount = resolved.size,
            localCount = localCount,
            onlineCount = onlineCount,
        )
    }

    /**
     * 歌单的合并视图：本地曲（包含已匹配到本地的在线音源）与在线曲。
     */
    fun playlistEntries(
        playlist: UserPlaylist?,
        librarySongs: List<AudioFile>,
    ): PlaylistEntries {
        val resolved = resolveOrderedPlaylistSongs(playlist, librarySongs)
        val (local, online) = resolved.partition { !it.path.startsWith("online://") }
        val onlineRows = playlist?.songs?.filter { it.isOnlineEntry() }.orEmpty()
        return PlaylistEntries(
            local = local,
            online = onlineRows,
        )
    }

    fun getPlaylistCoverUrl(playlistId: String): String? =
        AppPreferences.storage.decodeString("playlist_cover_url_$playlistId")

    fun setPlaylistCoverUrl(playlistId: String, coverUrl: String?) {
        if (coverUrl.isNullOrBlank()) {
            AppPreferences.storage.remove("playlist_cover_url_$playlistId")
        } else {
            AppPreferences.storage.encode("playlist_cover_url_$playlistId", coverUrl)
        }
    }

    /**
     * 把一批候选路径匹配到曲库（纯文本 / M3U8 / 链接导入共用）。
     *
     * 三层回退：① path 归一化后精确命中 → ② 曲库路径以候选结尾（吸收 Android 的
     * `primary/` / `storage/emulated/0/` 前缀差异）→ ③ 同文件名且在曲库里唯一。
     *
     * 这是从 [importTextPlaylist] 里**原样提取**出来的，逻辑一字未改，只是让其它导入路径
     * （M3U8 / 链接）也能复用，避免第 N 份抄本各自漂移。
     */
    fun matchLibrarySongs(
        candidates: Collection<String>,
        librarySongs: List<AudioFile>,
    ): List<AudioFile> {
        if (candidates.isEmpty() || librarySongs.isEmpty()) return emptyList()
        val exact = buildMap<String, AudioFile> {
            librarySongs.forEach { song -> song.path.pathCandidates().forEach { putIfAbsent(it, song) } }
        }
        val byFileName = librarySongs.groupBy { it.path.substringAfterLast('/').lowercase() }
        return candidates.mapNotNull { requested ->
            requested.pathCandidates().firstNotNullOfOrNull(exact::get)
                ?: requested.pathCandidates().firstNotNullOfOrNull { candidate ->
                    librarySongs.firstOrNull { song ->
                        song.path.normalizedPath().endsWith("/${candidate.trimStart('/')}")
                    }
                }
                ?: byFileName[requested.substringAfterLast('/').lowercase()]?.singleOrNull()
        }.distinctBy { it.playlistIdentityKey() }
    }

    /**
     * 用**调用方已经解析好**的条目导入/合并一个歌单（M3U8 / JSON / 链接导入走它）。
     *
     * 与 [importTextPlaylist] 的分工：那个只按**路径**匹配本地曲，且 `#` 开头的行被整个跳过
     * （`#EXTINF` 里的歌名/歌手白丢）；这个接收调用方自己匹配好的本地曲与**在线行**，
     * 因此支持元数据匹配与在线曲目。
     *
     * 合并语义与既有导入保持一致：按**同名**歌单合并（忽略收藏歌单），按 `key` 去重 ——
     * 重复导入同一首不会产生重复行。
     *
     * @param onlineSongs 用 `UserPlaylistSong` 形态传入的在线条目（构造见 `P2-05b`：
     *   `key`/`path` = `online://<platformId>/<songId>`、`id` = `generateVirtualSongId(...)`）。
     * @return 最终写入的歌单；若合并后无任何变化则返回既有歌单。
     */
    suspend fun importResolvedPlaylist(
        name: String,
        localSongs: List<AudioFile>,
        onlineSongs: List<UserPlaylistSong> = emptyList(),
        coverUrl: String? = null,
        overwrite: Boolean = false,
    ): UserPlaylist? = withDatabase {
        mutationMutex.withLock {
            val baseName = name.trim().ifBlank { DEFAULT_IMPORT_PLAYLIST_NAME }
            val now = System.currentTimeMillis()
            val existing = _playlists.value.firstOrNull {
                !it.isFavorites && it.name.equals(baseName, ignoreCase = true)
            }
            val baseSongs = if (overwrite) emptyList() else existing.orEmptySongs()
            val incoming = filterUniqueAdditions(
                existing = baseSongs,
                candidates = localSongs.map { it.toUserPlaylistSong() } + onlineSongs,
            )
            if (incoming.isEmpty() && existing != null && !overwrite) return@withLock existing

            val importedSongs = baseSongs + incoming
            val targetCover = coverUrl ?: existing?.coverUrl ?: getPlaylistCoverUrl(existing?.id.orEmpty())
                ?: incoming.firstOrNull { it.albumArtPath.startsWith("http://", true) || it.albumArtPath.startsWith("https://", true) }?.albumArtPath
            val imported = UserPlaylist(
                id = existing?.id ?: "playlist-${UUID.randomUUID()}",
                name = existing?.name ?: baseName,
                songs = importedSongs,
                createdAt = existing?.createdAt ?: now,
                updatedAt = now,
                coverUrl = targetCover,
            )
            targetCover?.let { setPlaylistCoverUrl(imported.id, it) }
            dao.upsertPlaylist(
                imported.toEntity(existing?.let(_playlists.value::indexOf) ?: _playlists.value.size),
            )
            if (existing != null) dao.deleteSongsForPlaylist(existing.id)
            dao.insertSongs(imported.songs.mapIndexed { index, song -> song.toEntity(imported.id, index) })
            _playlists.value = if (existing == null) {
                _playlists.value + imported
            } else {
                _playlists.value.map { if (it.id == existing.id) imported else it }
            }
            imported
        }
    }

    /**
     * 导入/还原系统「我喜欢的音乐」歌单，支持本地曲与在线曲共同落库。
     */
    suspend fun importFavoritesPlaylist(
        localSongs: List<AudioFile>,
        onlineSongs: List<UserPlaylistSong> = emptyList(),
        overwrite: Boolean = false,
    ) = withDatabase {
        mutationMutex.withLock {
            val favorites = _playlists.value.firstOrNull { it.isFavorites } ?: return@withLock
            val baseSongs = if (overwrite) emptyList() else favorites.songs
            val incoming = filterUniqueAdditions(
                existing = baseSongs,
                candidates = localSongs.map { it.toUserPlaylistSong() } + onlineSongs,
            )
            if (incoming.isEmpty() && !overwrite) return@withLock

            val finalSongs = baseSongs + incoming
            val now = System.currentTimeMillis()
            dao.deleteSongsForPlaylist(favorites.id)
            dao.insertSongs(finalSongs.mapIndexed { index, song -> song.toEntity(favorites.id, index) })
            dao.touchPlaylist(favorites.id, now)
            val updated = favorites.copy(songs = finalSongs, updatedAt = now)
            _playlists.value = _playlists.value.map { if (it.id == favorites.id) updated else it }
        }
    }

    /**
     * 导入/还原系统「我不喜欢的音乐」歌单，支持本地曲与在线曲共同落库。
     */
    suspend fun importDislikedPlaylist(
        localSongs: List<AudioFile>,
        onlineSongs: List<UserPlaylistSong> = emptyList(),
        overwrite: Boolean = false,
    ) = withDatabase {
        mutationMutex.withLock {
            val disliked = _playlists.value.firstOrNull { it.id == DISLIKED_PLAYLIST_ID }
                ?: createDislikedPlaylist().also { created ->
                    dao.upsertPlaylist(created.toEntity(_playlists.value.size))
                    _playlists.value = _playlists.value + created
                }
            val baseSongs = if (overwrite) emptyList() else disliked.songs
            val incoming = filterUniqueAdditions(
                existing = baseSongs,
                candidates = localSongs.map { it.toUserPlaylistSong() } + onlineSongs,
            )
            if (incoming.isEmpty() && !overwrite) return@withLock

            val finalSongs = baseSongs + incoming
            val now = System.currentTimeMillis()
            dao.deleteSongsForPlaylist(disliked.id)
            dao.insertSongs(finalSongs.mapIndexed { index, song -> song.toEntity(disliked.id, index) })
            dao.touchPlaylist(disliked.id, now)
            val updated = disliked.copy(songs = finalSongs, updatedAt = now)
            _playlists.value = _playlists.value.map { if (it.id == disliked.id) updated else it }
        }
    }

    /**
     * 严格保序导入/合并普通歌单（云同步还原与混合歌单专用）。
     *
     * 接收调用方已经按原始顺序转换好的 `List<UserPlaylistSong>`，不再拆分本地与在线列表，
     * 彻底解决混合歌单同步后本地全部排前、在线全部排后的顺序混乱缺陷。
     */
    suspend fun importResolvedPlaylistPreservingOrder(
        name: String,
        songs: List<UserPlaylistSong>,
        coverUrl: String? = null,
        overwrite: Boolean = false,
    ): UserPlaylist? = withDatabase {
        mutationMutex.withLock {
            val baseName = name.trim().ifBlank { DEFAULT_IMPORT_PLAYLIST_NAME }
            val now = System.currentTimeMillis()
            val existing = _playlists.value.firstOrNull {
                !it.isFavorites && it.name.equals(baseName, ignoreCase = true)
            }
            val baseSongs = if (overwrite) emptyList() else existing.orEmptySongs()
            val incoming = filterUniqueAdditions(existing = baseSongs, candidates = songs)
            if (incoming.isEmpty() && existing != null && !overwrite) return@withLock existing

            val importedSongs = baseSongs + incoming
            val targetCover = coverUrl ?: existing?.coverUrl ?: getPlaylistCoverUrl(existing?.id.orEmpty())
                ?: incoming.firstOrNull { it.albumArtPath.startsWith("http://", true) || it.albumArtPath.startsWith("https://", true) }?.albumArtPath
            val imported = UserPlaylist(
                id = existing?.id ?: "playlist-${UUID.randomUUID()}",
                name = existing?.name ?: baseName,
                songs = importedSongs,
                createdAt = existing?.createdAt ?: now,
                updatedAt = now,
                coverUrl = targetCover,
            )
            targetCover?.let { setPlaylistCoverUrl(imported.id, it) }
            dao.upsertPlaylist(
                imported.toEntity(existing?.let(_playlists.value::indexOf) ?: _playlists.value.size),
            )
            if (existing != null) dao.deleteSongsForPlaylist(existing.id)
            dao.insertSongs(imported.songs.mapIndexed { index, song -> song.toEntity(imported.id, index) })
            _playlists.value = if (existing == null) {
                _playlists.value + imported
            } else {
                _playlists.value.map { if (it.id == existing.id) imported else it }
            }
            imported
        }
    }

    /**
     * 严格保序导入/还原系统「我喜欢的音乐」歌单（云同步专用）。
     */
    suspend fun importFavoritesPlaylistPreservingOrder(
        songs: List<UserPlaylistSong>,
        overwrite: Boolean = false,
    ) = withDatabase {
        mutationMutex.withLock {
            val favorites = _playlists.value.firstOrNull { it.isFavorites } ?: return@withLock
            val baseSongs = if (overwrite) emptyList() else favorites.songs
            val incoming = filterUniqueAdditions(existing = baseSongs, candidates = songs)
            if (incoming.isEmpty() && !overwrite) return@withLock

            val finalSongs = baseSongs + incoming
            val now = System.currentTimeMillis()
            dao.deleteSongsForPlaylist(favorites.id)
            dao.insertSongs(finalSongs.mapIndexed { index, song -> song.toEntity(favorites.id, index) })
            dao.touchPlaylist(favorites.id, now)
            val updated = favorites.copy(songs = finalSongs, updatedAt = now)
            _playlists.value = _playlists.value.map { if (it.id == favorites.id) updated else it }
        }
    }

    /**
     * 严格保序导入/还原系统「我不喜欢的音乐」歌单（云同步专用）。
     */
    suspend fun importDislikedPlaylistPreservingOrder(
        songs: List<UserPlaylistSong>,
        overwrite: Boolean = false,
    ) = withDatabase {
        mutationMutex.withLock {
            val disliked = _playlists.value.firstOrNull { it.id == DISLIKED_PLAYLIST_ID }
                ?: createDislikedPlaylist().also { created ->
                    dao.upsertPlaylist(created.toEntity(_playlists.value.size))
                    _playlists.value = _playlists.value + created
                }
            val baseSongs = if (overwrite) emptyList() else disliked.songs
            val incoming = filterUniqueAdditions(existing = baseSongs, candidates = songs)
            if (incoming.isEmpty() && !overwrite) return@withLock

            val finalSongs = baseSongs + incoming
            val now = System.currentTimeMillis()
            dao.deleteSongsForPlaylist(disliked.id)
            dao.insertSongs(finalSongs.mapIndexed { index, song -> song.toEntity(disliked.id, index) })
            dao.touchPlaylist(disliked.id, now)
            val updated = disliked.copy(songs = finalSongs, updatedAt = now)
            _playlists.value = _playlists.value.map { if (it.id == disliked.id) updated else it }
        }
    }

    /**
     * 将单曲添加至「我不喜欢的音乐」系统歌单。
     */
    suspend fun addSongToDisliked(song: AudioFile) = withDatabase {
        mutationMutex.withLock {
            val disliked = _playlists.value.firstOrNull { it.id == DISLIKED_PLAYLIST_ID }
                ?: createDislikedPlaylist().also { created ->
                    dao.upsertPlaylist(created.toEntity(_playlists.value.size))
                    _playlists.value = _playlists.value + created
                }
            val songRow = song.toUserPlaylistSong()
            if (disliked.songs.any { isIdenticalPlaylistSong(it, songRow) }) return@withLock
            val finalSongs = disliked.songs + songRow
            val now = System.currentTimeMillis()
            MusicDatabase.getInstance(context).withTransaction {
                val nextSortOrder = dao.maxSortOrderForPlaylist(disliked.id) + 1
                dao.insertSongs(listOf(songRow.toEntity(disliked.id, nextSortOrder)))
                dao.touchPlaylist(disliked.id, now)
            }
            val updated = disliked.copy(songs = finalSongs, updatedAt = now)
            _playlists.value = _playlists.value.map { if (it.id == disliked.id) updated else it }
            notifyPlaylistSongsMutated(disliked.id, "add_disliked")
        }
    }

    /**
     * 将单曲从「我不喜欢的音乐」系统歌单移除。
     */
    suspend fun removeSongFromDisliked(songKey: String) = withDatabase {
        mutationMutex.withLock {
            val disliked = _playlists.value.firstOrNull { it.id == DISLIKED_PLAYLIST_ID } ?: return@withLock
            if (disliked.songs.none { it.key == songKey }) return@withLock
            val finalSongs = disliked.songs.filterNot { it.key == songKey }
            val now = System.currentTimeMillis()
            dao.deleteSongsForPlaylist(disliked.id)
            dao.insertSongs(finalSongs.mapIndexed { index, s -> s.toEntity(disliked.id, index) })
            dao.touchPlaylist(disliked.id, now)
            val updated = disliked.copy(songs = finalSongs, updatedAt = now)
            _playlists.value = _playlists.value.map { if (it.id == disliked.id) updated else it }
            notifyPlaylistSongsMutated(disliked.id, "remove_disliked")
        }
    }

    /**
     * 清空「我不喜欢的音乐」系统歌单。
     */
    suspend fun clearDislikedPlaylist() = withDatabase {
        mutationMutex.withLock {
            val disliked = _playlists.value.firstOrNull { it.id == DISLIKED_PLAYLIST_ID } ?: return@withLock
            dao.deleteSongsForPlaylist(disliked.id)
            val now = System.currentTimeMillis()
            dao.touchPlaylist(disliked.id, now)
            val updated = disliked.copy(songs = emptyList(), updatedAt = now)
            _playlists.value = _playlists.value.map { if (it.id == disliked.id) updated else it }
        }
    }

    suspend fun importTextPlaylist(uri: Uri, librarySongs: List<AudioFile>): PlaylistImportResult =
        withContext(Dispatchers.IO) {
            val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                ?: return@withContext PlaylistImportResult(null, 0, 0)
            val requestedPaths = decodeText(bytes)
                .lineSequence()
                .mapNotNull(::parsePlaylistLine)
                .distinctBy { it.normalizedPath() }
                .toList()

            val matched = matchLibrarySongs(requestedPaths, librarySongs)

            withDatabase {
                mutationMutex.withLock {
                    val baseName = displayName(uri).substringBeforeLast('.').trim()
                        .ifBlank { "Imported playlist" }
                    val now = System.currentTimeMillis()
                    val existing = _playlists.value.firstOrNull {
                        !it.isFavorites && it.name.equals(baseName, ignoreCase = true)
                    }
                    val baseSongs = existing.orEmptySongs()
                    val importedSongs = baseSongs +
                        filterUniqueAdditions(baseSongs, matched.map { it.toUserPlaylistSong() })
                    val imported = UserPlaylist(
                        id = existing?.id ?: "playlist-${UUID.randomUUID()}",
                        name = existing?.name ?: baseName,
                        songs = importedSongs,
                        createdAt = existing?.createdAt ?: now,
                        updatedAt = now
                    )
                    dao.upsertPlaylist(imported.toEntity(existing?.let(_playlists.value::indexOf) ?: _playlists.value.size))
                    if (existing != null) dao.deleteSongsForPlaylist(existing.id)
                    dao.insertSongs(imported.songs.mapIndexed { index, song ->
                        song.toEntity(imported.id, index)
                    })
                    _playlists.value = if (existing == null) {
                        _playlists.value + imported
                    } else {
                        _playlists.value.map { if (it.id == existing.id) imported else it }
                    }
                    PlaylistImportResult(
                        imported,
                        matched.size,
                        (requestedPaths.size - matched.size).coerceAtLeast(0)
                    )
                }
            }
        }

    /**
     * 检查当前在线歌曲是否命中了下载管理器中已完成的物理文件任务。
     */
    private fun findDownloadedTaskMatch(
        onlineAudioFile: AudioFile,
        completedTasks: List<com.rawsmusic.module.data.source.playback.MusicSourceDownloadTask>? = null
    ): AudioFile? {
        val tasks = completedTasks ?: MusicSourceDownloadController.tasks.value.filter {
            it.status == MusicSourceDownloadStatus.Completed && it.localUri.isNotBlank()
        }
        if (tasks.isEmpty()) return null

        val targetTitle = onlineAudioFile.title
        val targetArtist = onlineAudioFile.artist
        val targetRemoteId = onlineAudioFile.path.removePrefix("online://")

        for (task in tasks) {
            val file = runCatching { Uri.parse(task.localUri) }.getOrNull()
                ?.path?.let(::File)
                ?: File(MusicSourceDownloadController.publicDownloadDirectory(), task.fileName)
            if (!MusicSourceDownloadController.isValidLocalAudioFile(file)) continue

            val taskTitle = task.item.title
            val taskArtist = task.item.artists.joinToString(" & ")
            val isIdentityMatch = task.item.remoteId == targetRemoteId || task.item.stableIdentity == targetRemoteId
            val isNameMatch = SongMatcher.isMatched(
                targetTitle = targetTitle,
                targetArtist = targetArtist,
                candidateTitle = taskTitle,
                candidateArtist = taskArtist,
                targetDurationMs = onlineAudioFile.duration,
                candidateDurationMs = 0L,
                toleranceMs = 30000L
            )

            if (isIdentityMatch || isNameMatch) {
                val ext = file.extension.uppercase(Locale.ROOT)
                val formatStr = when (ext) {
                    "FLAC" -> "FLAC"
                    "WAV" -> "WAV"
                    "MP3" -> "MP3"
                    "M4A", "AAC" -> "AAC"
                    else -> ext
                }
                val (bitrate, sampleRate, bits) = when (task.resolvedQuality) {
                    RawSourceQuality.HiRes -> Triple(9216, 192000, 24)
                    RawSourceQuality.Lossless -> Triple(1411, 44100, 16)
                    RawSourceQuality.High -> Triple(320, 44100, 16)
                    else -> Triple(128, 44100, 16)
                }
                return onlineAudioFile.copy(
                    id = file.absolutePath.hashCode().toLong(),
                    path = file.absolutePath,
                    title = if (onlineAudioFile.title.isNotBlank()) onlineAudioFile.title else taskTitle,
                    artist = if (onlineAudioFile.artist.isNotBlank()) onlineAudioFile.artist else taskArtist,
                    album = onlineAudioFile.album.ifBlank { task.item.album },
                    albumArtist = onlineAudioFile.albumArtist.ifBlank { taskArtist },
                    format = formatStr,
                    encodingFormat = formatStr,
                    fileSize = file.length(),
                    dateModified = file.lastModified(),
                    bitRate = bitrate,
                    sampleRate = sampleRate,
                    bitsPerSample = bits,
                )
            }
        }
        return null
    }

    /**
     * 在公共离线保存目录中探活匹配的音频文件（覆盖常见格式与艺名改名容错）。
     * [downloadedFilesSnapshot] 为预索引的文件名集合（全小写），可完全避免几千次高开销的系统磁盘 File.exists() 调用。
     */
    private fun probeDownloadedFile(
        onlineAudioFile: AudioFile,
        downloadedFilesSnapshot: Set<String>? = null
    ): AudioFile? {
        val dir = MusicSourceDownloadController.publicDownloadDirectory()
        val fileSnapshot = downloadedFilesSnapshot ?: run {
            if (dir.exists() && dir.isDirectory) {
                dir.list()?.map { it.lowercase(Locale.ROOT) }?.toSet()
            } else {
                null
            }
        }
        if (fileSnapshot == null || fileSnapshot.isEmpty()) return null

        val cleanT = SongMatcher.cleanText(onlineAudioFile.title)
        if (cleanT.isBlank()) return null
        val cleanA = SongMatcher.cleanText(onlineAudioFile.artist)
        val normA = SongMatcher.normalizeArtistAlias(cleanA)

        val extensions = listOf("flac", "wav", "mp3", "m4a", "aac", "ogg")
        val candidatePrefixes = buildList {
            if (cleanA.isNotBlank()) {
                add("$cleanA - $cleanT")
                if (normA != cleanA) add("$normA - $cleanT")
            }
            add(cleanT)
        }

        for (prefix in candidatePrefixes) {
            val sanitized = MusicSourceDownloadController.sanitizeFileName(prefix)
            for (ext in extensions) {
                val candidateName = "$sanitized.$ext".lowercase(Locale.ROOT)
                // 核心优化：内存 Set 快速比对，命中后再构造 File，避免成千上万次磁盘 I/O 系统调用
                if (candidateName in fileSnapshot) {
                    val candidateFile = File(dir, "$sanitized.$ext")
                    if (MusicSourceDownloadController.isValidLocalAudioFile(candidateFile)) {
                        val formatStr = ext.uppercase(Locale.ROOT)
                        return onlineAudioFile.copy(
                            id = candidateFile.absolutePath.hashCode().toLong(),
                            path = candidateFile.absolutePath,
                            format = formatStr,
                            encodingFormat = formatStr,
                            fileSize = candidateFile.length(),
                            dateModified = candidateFile.lastModified(),
                            bitRate = if (ext == "flac" || ext == "wav") 1411 else 320,
                            sampleRate = 44100,
                            bitsPerSample = if (ext == "flac" || ext == "wav") 16 else 0,
                        )
                    }
                }
            }
        }
        return null
    }

    private fun UserPlaylist?.orEmptySongs(): List<UserPlaylistSong> = this?.songs.orEmpty()

    fun exportJson(): JSONObject = JSONObject().put(
        "playlists",
        JSONArray().also { array -> _playlists.value.forEach { array.put(playlistToJson(it)) } }
    )

    /** Wait for the Room-backed store to finish initial hydration before taking a backup snapshot. */
    suspend fun exportJsonForBackup(): JSONObject = withDatabase {
        JSONObject().put(
            "playlists",
            JSONArray().also { array -> _playlists.value.forEach { array.put(playlistToJson(it)) } },
        )
    }

    suspend fun restoreJson(json: JSONObject) {
        withDatabase { restoreJsonLocked(json, verify = false) }
    }

    /** Restore and read the Room snapshot back before reporting backup-import success. */
    suspend fun restoreJsonAndVerify(json: JSONObject): Boolean = withDatabase {
        restoreJsonLocked(json, verify = true)
    }

    private suspend fun restoreJsonLocked(json: JSONObject, verify: Boolean): Boolean {
        val array = json.optJSONArray("playlists") ?: return false
        val restored = buildList {
            for (index in 0 until array.length()) {
                array.optJSONObject(index)?.let { add(jsonToPlaylist(it)) }
            }
        }.let(::ensureFavorites)
        return mutationMutex.withLock {
            replaceRoom(restored)
            deleteLegacyFiles()
            _playlists.value = restored
            !verify || loadRoomSnapshot() == restored
        }
    }

    private suspend fun <T> withDatabase(block: suspend () -> T): T =
        withContext(databaseDispatcher) {
            ready.await()
            BackupWriteGate.withExclusive { block() }
        }

    suspend fun awaitBackupReady() = ready.await()

    /** Caller holds BackupWriteGate; do not reacquire it when refreshing verified persistent data. */
    suspend fun reloadAfterBackup() = withContext(databaseDispatcher) {
        ready.await()
        mutationMutex.withLock { _playlists.value = loadRoomSnapshot() }
    }

    /** Caller holds BackupWriteGate, allowing a consistent snapshot across both durable stores. */
    suspend fun exportJsonUnderBackupGate(): JSONObject = withContext(databaseDispatcher) {
        ready.await()
        JSONObject().put("playlists", JSONArray().also { array ->
            loadRoomSnapshot().forEach { array.put(playlistToJson(it)) }
        })
    }

    private suspend fun replaceRoom(playlists: List<UserPlaylist>) {
        dao.replaceAll(
            playlists = playlists.mapIndexed { index, playlist -> playlist.toEntity(index) },
            songs = playlists.flatMap { playlist ->
                playlist.songs.mapIndexed { index, song -> song.toEntity(playlist.id, index) }
            }
        )
    }

    /**
     * 扫描并清洗 Room 数据库与内存歌单中存量的跨平台错位封面（例如 QQ 平台标签歌曲却残留网易云 `126.net`/`163.com` 封面），
     * 并自动触发同源平台（如 QQ 音乐按 `songMid` 精确详情）重新拉取正版封面回填落库。
     */
    suspend fun repairCrossPlatformArtworks() = withContext(databaseDispatcher) {
        ready.await()
        val delegate = artworkFallbackDelegate
        val pendingReFetch = LinkedHashMap<String, Triple<String, String, String>>()
        mutationMutex.withLock {
            runCatching { dao.clearCrossPlatformDirtyArtworks() }
            val current = _playlists.value
            var anyChanged = false
            val cleanedPlaylists = current.map { playlist ->
                var playlistChanged = false
                val dirtyKeysInPlaylist = ArrayList<String>()
                val cleanedSongs = playlist.songs.map { song ->
                    val refKey = song.key.ifBlank { song.path }
                    val cachedMeta = if (!song.isOnlineEntry() && song.title.isNotBlank()) {
                        delegate?.getCachedMetadata(song.title, song.artist, song.key)
                    } else null
                    val hasMissingLocalFile = !song.isOnlineEntry() &&
                        song.path.isNotBlank() &&
                        !song.path.startsWith("content://", ignoreCase = true) &&
                        !File(song.path).exists()
                    val platformHint = when {
                        song.isOnlineEntry() -> null
                        cachedMeta?.platformId?.isNotBlank() == true -> cachedMeta.platformId
                        hasMissingLocalFile -> "qq"
                        else -> null
                    }
                    val isDirty = isForeignPlatformArtwork(refKey, platformHint, song.albumArtPath)
                    if (isDirty) {
                        playlistChanged = true
                        anyChanged = true
                        dirtyKeysInPlaylist.add(song.key)
                        onlineToLocalMatchCache.remove(song.key)
                        if (song.title.isNotBlank()) {
                            val targetSongKey = when {
                                refKey.startsWith("online://", ignoreCase = true) -> refKey
                                cachedMeta != null && cachedMeta.platformId.isNotBlank() && cachedMeta.songId.isNotBlank() ->
                                    "online://${cachedMeta.platformId}/${cachedMeta.songId}"
                                else -> song.key
                            }
                            pendingReFetch.putIfAbsent(
                                "${song.title.lowercase(Locale.ROOT)}__${song.artist.lowercase(Locale.ROOT)}__$targetSongKey",
                                Triple(song.title, song.artist, targetSongKey),
                            )
                        }
                        song.copy(albumArtPath = "")
                    } else if (song.isOnlineEntry() &&
                        refKey.startsWith("online://qq/", ignoreCase = true) &&
                        isDefaultOrPlaceholderArtwork(song.albumArtPath) &&
                        song.title.isNotBlank()
                    ) {
                        pendingReFetch.putIfAbsent(
                            "${song.title.lowercase(Locale.ROOT)}__${song.artist.lowercase(Locale.ROOT)}__$refKey",
                            Triple(song.title, song.artist, refKey),
                        )
                        song
                    } else {
                        song
                    }
                }
                if (dirtyKeysInPlaylist.isNotEmpty()) {
                    dirtyKeysInPlaylist.chunked(200).forEach { chunk ->
                        runCatching { dao.clearArtworksForSongs(playlist.id, chunk) }
                    }
                    resolvedSnapshotByPlaylistId.remove(playlist.id)
                }
                if (playlistChanged) playlist.copy(songs = cleanedSongs) else playlist
            }
            if (anyChanged) {
                _playlists.value = cleanedPlaylists
                _matchCacheVersion.value++
            }
        }
        if (delegate != null && pendingReFetch.isNotEmpty()) {
            for ((title, artist, songKey) in pendingReFetch.values) {
                delegate.requestArtworkResolution(title, artist, songKey)
            }
        }
    }

    private suspend fun loadRoomSnapshot(): List<UserPlaylist> {
        runCatching { dao.clearCrossPlatformDirtyArtworks() }
        val songsByPlaylist = dao.getSongs()
            .groupBy(UserPlaylistSongEntity::playlistId)
            .mapValues { (_, songs) -> songs.map(UserPlaylistSongEntity::toModel) }
        return ensureFavorites(
            dao.getPlaylists().map { playlist ->
                val rawSongs = songsByPlaylist[playlist.playlistId].orEmpty()
                val deduped = deduplicateStoredPlaylistSongs(rawSongs)
                if (deduped.size < rawSongs.size) {
                    dao.deleteSongsForPlaylist(playlist.playlistId)
                    dao.insertSongs(deduped.mapIndexed { index, song -> song.toEntity(playlist.playlistId, index) })
                }
                UserPlaylist(
                    id = playlist.playlistId,
                    name = playlist.name,
                    songs = deduped,
                    createdAt = playlist.createdAt,
                    updatedAt = playlist.updatedAt,
                    coverUrl = getPlaylistCoverUrl(playlist.playlistId),
                )
            }
        )
    }

    private fun loadLegacyPlaylists(): List<UserPlaylist>? {
        val source = when {
            storeFile.exists() -> storeFile
            backupFile.exists() -> backupFile
            else -> return null
        }
        return runCatching {
            val array = JSONObject(source.readText(Charsets.UTF_8))
                .optJSONArray("playlists") ?: JSONArray()
            buildList {
                for (index in 0 until array.length()) {
                    array.optJSONObject(index)?.let { add(jsonToPlaylist(it)) }
                }
            }.let(::ensureFavorites)
        }.getOrNull()
    }

    private fun deleteLegacyFiles() {
        storeFile.delete()
        backupFile.delete()
        File(storeFile.parentFile, "${storeFile.name}.tmp").delete()
    }

    private fun displayName(uri: Uri): String = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0).orEmpty() else "" }
    }.getOrNull().orEmpty()

    private fun decodeText(bytes: ByteArray): String = when {
        bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte() ->
            bytes.copyOfRange(2, bytes.size).toString(Charset.forName("UTF-16LE"))
        bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte() ->
            bytes.copyOfRange(2, bytes.size).toString(Charset.forName("UTF-16BE"))
        else -> bytes.toString(Charsets.UTF_8).removePrefix("\uFEFF")
    }

    private fun parsePlaylistLine(raw: String): String? {
        val line = raw.trim().trim('"')
        if (line.isBlank() || line.startsWith('#')) return null
        val candidate = line.substringAfterLast('\t').substringAfterLast('|').trim().trim('"')
        return runCatching {
            if (candidate.startsWith("file://", true)) {
                URLDecoder.decode(Uri.parse(candidate).path.orEmpty(), Charsets.UTF_8.name())
            } else {
                candidate
            }
        }.getOrDefault(candidate).replace('\\', '/')
    }

    private fun String.normalizedPath(): String = trim().replace('\\', '/').trimEnd('/').lowercase()

    private fun String.pathCandidates(): Set<String> {
        val normalized = normalizedPath().removePrefix("file://").trimStart('/')
        if (normalized.isBlank()) return emptySet()
        val result = linkedSetOf(normalized, "/$normalized")
        val relative = when {
            normalized.startsWith("primary/") -> normalized.removePrefix("primary/")
            normalized.startsWith("storage/emulated/0/") -> normalized.removePrefix("storage/emulated/0/")
            normalized.startsWith("sdcard/") -> normalized.removePrefix("sdcard/")
            else -> null
        }
        if (relative != null) {
            result += relative
            result += "primary/$relative"
            result += "/storage/emulated/0/$relative"
            result += "/sdcard/$relative"
        }
        return result
    }

    private fun createFavoritesPlaylist(): UserPlaylist {
        val now = System.currentTimeMillis()
        return UserPlaylist(FAVORITES_PLAYLIST_ID, "我喜欢的音乐", emptyList(), now, now)
    }

    private fun createDislikedPlaylist(): UserPlaylist {
        val now = System.currentTimeMillis()
        return UserPlaylist(DISLIKED_PLAYLIST_ID, "我不喜欢的音乐", emptyList(), now, now)
    }

    private fun ensureFavorites(playlists: List<UserPlaylist>): List<UserPlaylist> {
        val withFav = if (playlists.any { it.isFavorites }) playlists else listOf(createFavoritesPlaylist()) + playlists
        return if (withFav.any { it.isDisliked }) withFav else withFav + createDislikedPlaylist()
    }

    private fun playlistToJson(playlist: UserPlaylist): JSONObject = JSONObject()
        .put("id", playlist.id)
        .put("name", playlist.name)
        .put("createdAt", playlist.createdAt)
        .put("updatedAt", playlist.updatedAt)
        .put("coverUrl", playlist.coverUrl.orEmpty())
        .put("songs", JSONArray().also { songs ->
            playlist.songs.forEach { song ->
                songs.put(JSONObject()
                    .put("key", song.key).put("id", song.id).put("title", song.title)
                    .put("artist", song.artist).put("album", song.album).put("albumId", song.albumId)
                    .put("duration", song.duration).put("path", song.path).put("fileSize", song.fileSize)
                    .put("format", song.format).put("sampleRate", song.sampleRate).put("bitRate", song.bitRate)
                    .put("bitsPerSample", song.bitsPerSample).put("albumArtPath", song.albumArtPath)
                    .put("addedAt", song.addedAt))
            }
        })

    private fun jsonToPlaylist(json: JSONObject): UserPlaylist {
        val array = json.optJSONArray("songs") ?: JSONArray()
        val songs = buildList {
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index) ?: continue
                add(UserPlaylistSong(
                    key = item.optString("key"), id = item.optLong("id"), title = item.optString("title"),
                    artist = item.optString("artist"), album = item.optString("album"),
                    albumId = item.optLong("albumId", -1), duration = item.optLong("duration"),
                    path = item.optString("path"), fileSize = item.optLong("fileSize"),
                    format = item.optString("format"), sampleRate = item.optInt("sampleRate"),
                    bitRate = item.optInt("bitRate"), bitsPerSample = item.optInt("bitsPerSample"),
                    albumArtPath = item.optString("albumArtPath"), addedAt = item.optLong("addedAt")
                ))
            }
        }
        val id = json.optString("id").ifBlank { "playlist-${UUID.randomUUID()}" }
        val coverUrl = json.optString("coverUrl").takeIf { it.isNotBlank() }
        if (!coverUrl.isNullOrBlank()) {
            setPlaylistCoverUrl(id, coverUrl)
        }
        return UserPlaylist(
            id = id,
            name = json.optString("name"),
            songs = songs,
            createdAt = json.optLong("createdAt"),
            updatedAt = json.optLong("updatedAt"),
            coverUrl = coverUrl ?: getPlaylistCoverUrl(id),
        )
    }
}

private fun UserPlaylist.toEntity(sortOrder: Int) = UserPlaylistEntity(
    playlistId = id,
    name = name,
    createdAt = createdAt,
    updatedAt = updatedAt,
    sortOrder = sortOrder
)

private fun UserPlaylistSong.toEntity(playlistId: String, sortOrder: Int) = UserPlaylistSongEntity(
    playlistId = playlistId,
    songKey = key,
    mediaId = id,
    title = title,
    artist = artist,
    album = album,
    albumId = albumId,
    duration = duration,
    path = path,
    fileSize = fileSize,
    format = format,
    sampleRate = sampleRate,
    bitRate = bitRate,
    bitsPerSample = bitsPerSample,
    albumArtPath = albumArtPath,
    addedAt = addedAt,
    sortOrder = sortOrder
)

private fun UserPlaylistSongEntity.toModel() = UserPlaylistSong(
    key = songKey,
    id = mediaId,
    title = title,
    artist = artist,
    album = album,
    albumId = albumId,
    duration = duration,
    path = path,
    fileSize = fileSize,
    format = format,
    sampleRate = sampleRate,
    bitRate = bitRate,
    bitsPerSample = bitsPerSample,
    albumArtPath = albumArtPath,
    addedAt = addedAt
)
