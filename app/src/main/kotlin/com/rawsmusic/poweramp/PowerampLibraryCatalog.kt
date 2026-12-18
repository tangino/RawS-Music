package com.rawsmusic.poweramp

import android.content.Context
import android.os.SystemClock
import com.rawsmusic.core.common.model.DISLIKED_PLAYLIST_ID
import com.rawsmusic.core.common.model.FAVORITES_PLAYLIST_ID
import com.rawsmusic.core.common.model.isOnlineSongKey
import com.rawsmusic.core.common.source.RawResolvedAudioSource
import com.rawsmusic.core.common.source.RawSourceMediaItem
import com.rawsmusic.core.common.source.RawSourceMediaType
import com.rawsmusic.core.common.source.RawSourceQuality
import com.rawsmusic.core.common.utils.AppLogger
import com.rawsmusic.module.data.db.MusicDatabase
import com.rawsmusic.module.data.db.entity.OnlinePlaylistFavoriteEntity
import com.rawsmusic.module.data.db.entity.UserPlaylistEntity
import com.rawsmusic.module.data.db.entity.UserPlaylistSongEntity
import com.rawsmusic.module.data.prefs.AppPreferences
import com.rawsmusic.module.data.source.playback.MusicSourceAudioResolver
import com.rawsmusic.module.online.model.OnlinePlatform
import com.rawsmusic.module.online.model.OnlineSongItem
import com.rawsmusic.module.online.playback.OnlineSourceMediaMapper
import com.rawsmusic.module.online.repository.OnlineMusicRepository
import com.rawsmusic.module.scanner.webdav.WebDavPlaybackCredentialResolver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Poweramp Track Provider 虚拟目录与曲目数据桥接层。
 *
 * 目录拓扑：
 * - `root`
 *   - `dir:playlists`（存放所有歌单对应的 `.m3u8` 虚拟文件，进 Poweramp 原生「播放列表」）
 *   - `dir:user_playlists`（用户歌单目录，含我喜欢的音乐、自建歌单、导入/云同步歌单）
 *     - `uplaylist:<playlistId>`
 *       - `utrack:<playlistId>:<index>`
 *   - `dir:online_favorites`（收藏的网络歌单目录）
 *     - `oplaylist:<platform>:<remoteId>`
 *       - `otrack:<platform>:<remoteId>:<index>`
 */
internal object PowerampLibraryCatalog {

    private const val TAG = "PowerampProvider"
    private const val CACHE_TTL_MS = 2_000L
    private const val ONLINE_DETAIL_TIMEOUT_MS = 12_000L
    private const val RESOLVE_URL_TIMEOUT_MS = 15_000L

    const val ROOT_ID = "rawsmusic_root"
    const val DOC_ROOT = "root"
    const val DOC_DIR_PLAYLISTS = "dir:playlists"
    const val DOC_DIR_USER_PLAYLISTS = "dir:user_playlists"
    const val DOC_DIR_ONLINE_FAVORITES = "dir:online_favorites"
    const val DOC_DIR_GUESS_LIKE = "dir:guess_like"

    const val PREFIX_USER_PLAYLIST = "uplaylist:"
    const val PREFIX_ONLINE_PLAYLIST = "oplaylist:"
    const val PREFIX_USER_TRACK = "utrack:"
    const val PREFIX_ONLINE_TRACK = "otrack:"
    const val PREFIX_GUESS_LIKE_TRACK = "gltrack:"
    const val PREFIX_USER_M3U = "m3u:user:"
    const val PREFIX_ONLINE_M3U = "m3u:online:"
    const val DOC_M3U_GUESS_LIKE = "m3u:guess_like.m3u8"
    const val SUFFIX_M3U8 = ".m3u8"

    const val DISPLAY_DIR_PLAYLISTS = "Playlists"
    const val DISPLAY_DIR_USER_PLAYLISTS = "歌单"
    const val DISPLAY_DIR_ONLINE_FAVORITES = "网络歌单"
    const val DISPLAY_DIR_GUESS_LIKE = "猜你喜欢"

    enum class TrackSourceKind {
        LOCAL_FILE,
        ONLINE_DYNAMIC,
        WEBDAV_DYNAMIC,
    }

    data class CatalogPlaylist(
        val documentId: String,
        val m3uDocumentId: String,
        val folderDisplayName: String,
        val m3uDisplayName: String,
        val title: String,
        val coverUrlOrPath: String,
        val lastModifiedMs: Long,
        val isOnlineFavorite: Boolean,
        val isGuessLike: Boolean = false,
        val trackCount: Int = 0,
        val userPlaylistId: String? = null,
        val onlinePlatform: OnlinePlatform? = null,
        val onlineRemoteId: String? = null,
    ) {
        /** 估算 `.m3u8` 字节大小（非零且随曲目数变化），辅助 Poweramp 增量扫描识别歌单变更。 */
        val estimatedM3uSizeBytes: Long
            get() = (trackCount.coerceAtLeast(1) * 64L)
    }

    data class CatalogTrack(
        val documentId: String,
        val parentDocumentId: String,
        val parentDisplayName: String,
        val displayName: String,
        val mimeType: String,
        val title: String,
        val artist: String,
        val album: String,
        val durationMs: Long,
        val sizeBytes: Long,
        val sampleRate: Int,
        val bitRate: Int,
        val bitsPerSample: Int,
        val trackOrder: Int,
        val lastModifiedMs: Long,
        val coverUrlOrPath: String,
        val sourceKind: TrackSourceKind,
        val rawPath: String,
        val onlinePlatformId: String = "",
        val onlineSongId: String = "",
    )

    data class ResolvedPlayableUrl(
        val url: String,
        val headers: Map<String, String> = emptyMap(),
        val userAgent: String? = null,
    )

    @Volatile
    private var snapshotCachedAtMs: Long = 0L

    @Volatile
    private var cachedUserPlaylists: List<UserPlaylistEntity> = emptyList()

    @Volatile
    private var cachedUserSongsByPlaylist: Map<String, List<UserPlaylistSongEntity>> = emptyMap()

    @Volatile
    private var cachedOnlineFavorites: List<OnlinePlaylistFavoriteEntity> = emptyList()

    private val scannedPlaylistDocIds: MutableSet<String> by lazy {
        ConcurrentHashMap.newKeySet<String>().apply {
            AppPreferences.Source.powerampScannedPlaylistDocIds
                .lineSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .forEach { add(it) }
        }
    }

    @Volatile
    private var rescanRoundActive: Boolean = false

    /**
     * Poweramp 开始新一轮扫描（收到 CALL_RESCAN）时调用：
     * 标记进入新扫描轮次，等本轮首个具体歌单被扫描时再清空上一轮记录，
     * 避免已取消勾选的旧歌单永久残留在已勾选集合中。
     */
    fun onPowerampRescanStarted() {
        rescanRoundActive = true
    }

    /** 记录 Poweramp 已实际勾选并扫描过的具体歌单目录（局部重扫不再清空历史集合，避免误忘其他已勾选歌单）。 */
    fun markPlaylistScannedByPoweramp(documentId: String) {
        if (documentId != DOC_DIR_GUESS_LIKE &&
            !documentId.startsWith(PREFIX_USER_PLAYLIST) &&
            !documentId.startsWith(PREFIX_ONLINE_PLAYLIST)
        ) {
            return
        }
        rescanRoundActive = false
        if (scannedPlaylistDocIds.add(documentId)) {
            AppPreferences.Source.powerampScannedPlaylistDocIds = scannedPlaylistDocIds.joinToString("\n")
        }
    }

    /** 判断某个具体歌单目录是否曾在 Poweramp 中被勾选扫描过。 */
    fun isPlaylistScannedByPoweramp(documentId: String): Boolean {
        return documentId in scannedPlaylistDocIds
    }

    /** 判断 Poweramp 是否曾经扫描过本应用任意歌单目录。 */
    fun hasAnyScannedPlaylist(): Boolean = scannedPlaylistDocIds.isNotEmpty()

    private val onlinePlaylistTracksCache = ConcurrentHashMap<String, Pair<Long, List<OnlineSongItem>>>()
    private val snapshotLock = Any()

    /** 清空内存缓存（收到 Poweramp CALL_RESCAN 或歌单变更时触发）。 */
    fun invalidateCache() {
        synchronized(snapshotLock) {
            snapshotCachedAtMs = 0L
        }
        onlinePlaylistTracksCache.clear()
    }

    private fun ensureSnapshotLoaded(context: Context, force: Boolean = false) {
        val now = SystemClock.elapsedRealtime()
        if (!force && snapshotCachedAtMs > 0L && now - snapshotCachedAtMs < CACHE_TTL_MS) {
            return
        }
        synchronized(snapshotLock) {
            val checkNow = SystemClock.elapsedRealtime()
            if (!force && snapshotCachedAtMs > 0L && checkNow - snapshotCachedAtMs < CACHE_TTL_MS) {
                return
            }
            val db = MusicDatabase.getInstance(context.applicationContext)
            runBlocking(Dispatchers.IO) {
                val playlists = db.userPlaylistDao()
                    .getPlaylists()
                    .filterNot { it.playlistId == DISLIKED_PLAYLIST_ID }
                val songs = db.userPlaylistDao().getSongs()
                val grouped = songs.groupBy { it.playlistId }
                val favorites = db.onlinePlaylistFavoriteDao().getAll()
                cachedUserPlaylists = playlists
                cachedUserSongsByPlaylist = grouped
                cachedOnlineFavorites = favorites
                snapshotCachedAtMs = SystemClock.elapsedRealtime()
            }
        }
    }

    fun getUserPlaylists(context: Context): List<CatalogPlaylist> {
        ensureSnapshotLoaded(context)
        val songsById = cachedUserSongsByPlaylist
        return cachedUserPlaylists.mapNotNull { entity ->
            val playlistSongs = songsById[entity.playlistId].orEmpty()
            if (entity.playlistId == FAVORITES_PLAYLIST_ID && playlistSongs.isEmpty()) {
                return@mapNotNull null
            }
            val firstCover = playlistSongs
                .firstOrNull { it.albumArtPath.isNotBlank() }
                ?.albumArtPath
                .orEmpty()
            val latestSongAddedAt = playlistSongs.maxOfOrNull { it.addedAt } ?: 0L
            val effectiveLastModified = maxOf(
                entity.updatedAt,
                entity.createdAt,
                latestSongAddedAt,
                1L,
            )
            val safeFolder = sanitizeDisplaySegment(entity.name, fallback = "歌单_${entity.playlistId.take(6)}")
            CatalogPlaylist(
                documentId = "$PREFIX_USER_PLAYLIST${entity.playlistId}",
                m3uDocumentId = "$PREFIX_USER_M3U${entity.playlistId}$SUFFIX_M3U8",
                folderDisplayName = safeFolder,
                m3uDisplayName = "$safeFolder$SUFFIX_M3U8",
                title = entity.name,
                coverUrlOrPath = firstCover,
                lastModifiedMs = effectiveLastModified,
                isOnlineFavorite = false,
                trackCount = playlistSongs.size,
                userPlaylistId = entity.playlistId,
            )
        }
    }

    fun getOnlineFavoritePlaylists(context: Context): List<CatalogPlaylist> {
        ensureSnapshotLoaded(context)
        return cachedOnlineFavorites.mapNotNull { entity ->
            val platform = OnlinePlatform.fromId(entity.platform) ?: return@mapNotNull null
            val safeBase = sanitizeDisplaySegment(entity.title, fallback = "网络歌单_${entity.remoteId.take(6)}")
            val folderName = "$safeBase (${platform.displayName})"
            CatalogPlaylist(
                documentId = "$PREFIX_ONLINE_PLAYLIST${platform.id}:${entity.remoteId}",
                m3uDocumentId = "$PREFIX_ONLINE_M3U${platform.id}:${entity.remoteId}$SUFFIX_M3U8",
                folderDisplayName = folderName,
                m3uDisplayName = "$folderName$SUFFIX_M3U8",
                title = entity.title,
                coverUrlOrPath = entity.coverUrl,
                lastModifiedMs = entity.addedAt.takeIf { it > 0L } ?: 1L,
                isOnlineFavorite = true,
                onlinePlatform = platform,
                onlineRemoteId = entity.remoteId,
            )
        }
    }

    fun getGuessLikePlaylist(): CatalogPlaylist {
        val batch = PowerampGuessLikeSyncManager.loadCachedBatch()
        val firstCover = batch.songs.firstOrNull { !it.coverUrl.isNullOrBlank() }?.coverUrl.orEmpty()
        return CatalogPlaylist(
            documentId = DOC_DIR_GUESS_LIKE,
            m3uDocumentId = DOC_M3U_GUESS_LIKE,
            folderDisplayName = DISPLAY_DIR_GUESS_LIKE,
            m3uDisplayName = "$DISPLAY_DIR_GUESS_LIKE$SUFFIX_M3U8",
            title = DISPLAY_DIR_GUESS_LIKE,
            coverUrlOrPath = firstCover,
            lastModifiedMs = batch.updatedAtMs.coerceAtLeast(1L),
            isOnlineFavorite = false,
            isGuessLike = true,
            trackCount = batch.songs.size,
        )
    }

    fun getAllPlaylists(context: Context): List<CatalogPlaylist> {
        return listOf(getGuessLikePlaylist()) + getUserPlaylists(context) + getOnlineFavoritePlaylists(context)
    }

    fun findPlaylistByDocumentId(context: Context, documentId: String): CatalogPlaylist? {
        return when {
            documentId == DOC_DIR_GUESS_LIKE || documentId == DOC_M3U_GUESS_LIKE -> {
                getGuessLikePlaylist()
            }
            documentId.startsWith(PREFIX_USER_PLAYLIST) -> {
                getUserPlaylists(context).firstOrNull { it.documentId == documentId }
            }
            documentId.startsWith(PREFIX_ONLINE_PLAYLIST) -> {
                getOnlineFavoritePlaylists(context).firstOrNull { it.documentId == documentId }
            }
            documentId.startsWith(PREFIX_USER_M3U) -> {
                getUserPlaylists(context).firstOrNull { it.m3uDocumentId == documentId }
            }
            documentId.startsWith(PREFIX_ONLINE_M3U) -> {
                getOnlineFavoritePlaylists(context).firstOrNull { it.m3uDocumentId == documentId }
            }
            else -> null
        }
    }

    fun getTracksForPlaylist(context: Context, playlist: CatalogPlaylist): List<CatalogTrack> {
        return when {
            playlist.isGuessLike -> {
                val batch = PowerampGuessLikeSyncManager.getOrLoadBatch(context, allowNetworkIfEmpty = true)
                val updatedPlaylist = playlist.copy(lastModifiedMs = batch.updatedAtMs.coerceAtLeast(1L))
                batch.songs.mapIndexed { index, item ->
                    buildGuessLikeTrack(
                        playlist = updatedPlaylist,
                        item = item,
                        index = index,
                    )
                }
            }
            !playlist.isOnlineFavorite -> {
                val playlistId = playlist.userPlaylistId ?: return emptyList()
                ensureSnapshotLoaded(context)
                val entries = cachedUserSongsByPlaylist[playlistId].orEmpty()
                entries.mapIndexed { index, entity ->
                    buildUserTrack(
                        playlist = playlist,
                        entity = entity,
                        index = index,
                    )
                }
            }
            else -> {
                val platform = playlist.onlinePlatform ?: return emptyList()
                val remoteId = playlist.onlineRemoteId ?: return emptyList()
                val songs = loadOnlineFavoriteSongs(platform, remoteId)
                songs.mapIndexed { index, item ->
                    buildOnlineTrack(
                        playlist = playlist,
                        item = item,
                        index = index,
                    )
                }
            }
        }
    }

    fun findTrackByDocumentId(context: Context, documentId: String): CatalogTrack? {
        return when {
            documentId.startsWith(PREFIX_GUESS_LIKE_TRACK) -> {
                val playlist = getGuessLikePlaylist()
                val tracks = getTracksForPlaylist(context, playlist)
                val token = documentId.substringAfterLast(':', "")
                tracks.firstOrNull { it.documentId == documentId }
                    ?: tracks.firstOrNull { it.documentId.endsWith(":$token") }
                    ?: token.toIntOrNull()?.let { tracks.getOrNull(it) }
            }
            documentId.startsWith(PREFIX_USER_TRACK) -> {
                val rest = documentId.removePrefix(PREFIX_USER_TRACK)
                val lastColon = rest.lastIndexOf(':')
                if (lastColon <= 0) return null
                val playlistId = rest.substring(0, lastColon)
                val trackToken = rest.substring(lastColon + 1)
                val playlist = findPlaylistByDocumentId(context, "$PREFIX_USER_PLAYLIST$playlistId") ?: return null
                val tracks = getTracksForPlaylist(context, playlist)
                tracks.firstOrNull { it.documentId == documentId }
                    ?: trackToken.toIntOrNull()?.let { tracks.getOrNull(it) }
            }
            documentId.startsWith(PREFIX_ONLINE_TRACK) -> {
                val rest = documentId.removePrefix(PREFIX_ONLINE_TRACK)
                val firstColon = rest.indexOf(':')
                val lastColon = rest.lastIndexOf(':')
                if (firstColon <= 0 || lastColon <= firstColon) return null
                val platformId = rest.substring(0, firstColon)
                val remoteId = rest.substring(firstColon + 1, lastColon)
                val trackToken = rest.substring(lastColon + 1)
                val playlist = findPlaylistByDocumentId(context, "$PREFIX_ONLINE_PLAYLIST$platformId:$remoteId")
                    ?: return null
                val tracks = getTracksForPlaylist(context, playlist)
                tracks.firstOrNull { it.documentId == documentId }
                    ?: trackToken.toIntOrNull()?.let { tracks.getOrNull(it) }
            }
            else -> null
        }
    }

    /**
     * 为指定歌单生成 Poweramp 兼容的 `.m3u8` 内容。
     *
     * 按 Poweramp 官方规范，条目路径采用 `<父目录显示名>/<曲目显示名>`，
     * Poweramp 会据此精确关联到本 Provider 暴露出的对应曲目节点。
     */
    fun buildPlaylistM3u8Content(tracks: List<CatalogTrack>): String {
        val sb = StringBuilder()
        sb.append("#EXTM3U\n")
        for (track in tracks) {
            val seconds = (track.durationMs / 1000L).coerceAtLeast(-1L)
            val label = if (track.artist.isNotBlank()) {
                "${track.artist} - ${track.title}"
            } else {
                track.title
            }
            sb.append("#EXTINF:").append(seconds).append(',').append(label.replace('\n', ' ')).append('\n')
            sb.append(track.parentDisplayName).append('/').append(track.displayName).append('\n')
        }
        return sb.toString()
    }

    /**
     * 播放时实时解析在线/WebDAV 曲目的真实直链与 HTTP 请求头。
     */
    fun resolveDynamicUrl(context: Context, track: CatalogTrack): ResolvedPlayableUrl? {
        return when (track.sourceKind) {
            TrackSourceKind.LOCAL_FILE -> null
            TrackSourceKind.WEBDAV_DYNAMIC -> {
                val resolved = WebDavPlaybackCredentialResolver.resolve(track.rawPath)
                if (resolved != null) {
                    ResolvedPlayableUrl(
                        url = resolved.url,
                        headers = resolved.headers,
                        userAgent = resolved.userAgent,
                    )
                } else {
                    val safeUrl = WebDavPlaybackCredentialResolver.toSafeUrl(track.rawPath) ?: track.rawPath
                    ResolvedPlayableUrl(url = safeUrl)
                }
            }
            TrackSourceKind.ONLINE_DYNAMIC -> {
                val platformId = track.onlinePlatformId.ifBlank { "netease" }
                val songId = track.onlineSongId.ifBlank { track.rawPath }
                val mediaItem = RawSourceMediaItem(
                    sourceId = platformId,
                    remoteId = songId,
                    mediaType = RawSourceMediaType.Music,
                    title = track.title,
                    artists = track.artist.split(',', '、', '/').map { it.trim() }.filter { it.isNotEmpty() },
                    album = track.album,
                    durationMs = track.durationMs.coerceAtLeast(0L),
                    artworkUrl = track.coverUrlOrPath.takeIf {
                        it.startsWith("http://", true) || it.startsWith("https://", true)
                    }.orEmpty(),
                    availableQualities = setOf(
                        RawSourceQuality.HiRes,
                        RawSourceQuality.Lossless,
                        RawSourceQuality.Super,
                        RawSourceQuality.High,
                        RawSourceQuality.Standard,
                    ),
                )
                val preferredQuality = preferredSourceQuality()
                val resolved: RawResolvedAudioSource? = runBlocking(Dispatchers.IO) {
                    withTimeoutOrNull(RESOLVE_URL_TIMEOUT_MS) {
                        runCatching {
                            MusicSourceAudioResolver.resolve(
                                context = context.applicationContext,
                                item = mediaItem,
                                requestedQuality = preferredQuality,
                            )
                        }.onFailure { error ->
                            AppLogger.w(TAG, "动态解析在线直链失败 title=${track.title}: ${error.message}")
                        }.getOrNull()
                    }
                }
                resolved?.takeIf { it.url.isNotBlank() }?.let { src ->
                    ResolvedPlayableUrl(
                        url = src.url,
                        headers = src.headers,
                        userAgent = src.userAgent,
                    )
                }
            }
        }
    }

    /**
     * 按 Poweramp 协议格式化 HTTP Headers（`\r\n` 分隔）。
     */
    fun formatPowerampHeaders(headers: Map<String, String>, userAgent: String?): String? {
        val merged = LinkedHashMap<String, String>(headers)
        if (!userAgent.isNullOrBlank() && merged.keys.none { it.equals("User-Agent", ignoreCase = true) }) {
            merged["User-Agent"] = userAgent
        }
        if (merged.isEmpty()) return null
        return buildString {
            merged.forEach { (k, v) ->
                val cleanKey = k.trim()
                val cleanVal = v.replace("\r", "").replace("\n", "").trim()
                if (cleanKey.isNotEmpty() && cleanVal.isNotEmpty()) {
                    append(cleanKey).append(": ").append(cleanVal).append("\r\n")
                }
            }
        }.takeIf { it.isNotBlank() }
    }

    fun resolveAncestors(documentId: String): Array<String>? {
        return when {
            documentId.startsWith(PREFIX_USER_PLAYLIST) -> arrayOf(DOC_ROOT, DOC_DIR_USER_PLAYLISTS)
            documentId.startsWith(PREFIX_ONLINE_PLAYLIST) -> arrayOf(DOC_ROOT, DOC_DIR_ONLINE_FAVORITES)
            documentId == DOC_DIR_PLAYLISTS ||
                documentId == DOC_DIR_USER_PLAYLISTS ||
                documentId == DOC_DIR_ONLINE_FAVORITES ||
                documentId == DOC_DIR_GUESS_LIKE -> arrayOf(DOC_ROOT)
            else -> null
        }
    }

    fun getLastModifiedForDirectory(context: Context, documentId: String): Long {
        return when (documentId) {
            DOC_DIR_PLAYLISTS -> {
                getAllPlaylists(context).maxOfOrNull { it.lastModifiedMs } ?: 1L
            }
            DOC_ROOT -> {
                getAllPlaylists(context).maxOfOrNull { it.lastModifiedMs } ?: 1L
            }
            DOC_DIR_GUESS_LIKE -> {
                getGuessLikePlaylist().lastModifiedMs
            }
            DOC_DIR_USER_PLAYLISTS -> {
                getUserPlaylists(context).maxOfOrNull { it.lastModifiedMs } ?: 1L
            }
            DOC_DIR_ONLINE_FAVORITES -> {
                getOnlineFavoritePlaylists(context).maxOfOrNull { it.lastModifiedMs } ?: 1L
            }
            else -> findPlaylistByDocumentId(context, documentId)?.lastModifiedMs ?: 1L
        }
    }

    private fun loadOnlineFavoriteSongs(
        platform: OnlinePlatform,
        remoteId: String,
    ): List<OnlineSongItem> {
        val cacheKey = "${platform.id}:$remoteId"
        val now = SystemClock.elapsedRealtime()
        onlinePlaylistTracksCache[cacheKey]?.let { (cachedAt, list) ->
            if (now - cachedAt < 10 * 60 * 1000L && list.isNotEmpty()) {
                return list
            }
        }
        val fetched = runBlocking(Dispatchers.IO) {
            withTimeoutOrNull(ONLINE_DETAIL_TIMEOUT_MS) {
                OnlineMusicRepository.getInstance()
                    .getPlaylistDetail(playlistId = remoteId, platform = platform)
                    .getOrNull()
                    ?.second
            }
        }.orEmpty()
        if (fetched.isNotEmpty()) {
            onlinePlaylistTracksCache[cacheKey] = now to fetched
        }
        return fetched
    }

    private fun buildUserTrack(
        playlist: CatalogPlaylist,
        entity: UserPlaylistSongEntity,
        index: Int,
    ): CatalogTrack {
        val path = entity.path.ifBlank { entity.songKey }
        val isOnline = isOnlineSongKey(path) || isOnlineSongKey(entity.songKey)
        val isHttp = path.startsWith("http://", ignoreCase = true) || path.startsWith("https://", ignoreCase = true)
        val localFile = if (!isOnline && !isHttp && path.isNotBlank()) File(path) else null
        val hasLocalFile = localFile != null && localFile.isFile

        val sourceKind = when {
            hasLocalFile -> TrackSourceKind.LOCAL_FILE
            isHttp -> TrackSourceKind.WEBDAV_DYNAMIC
            else -> TrackSourceKind.ONLINE_DYNAMIC
        }

        val parsedOnline = if (sourceKind == TrackSourceKind.ONLINE_DYNAMIC) {
            val keyToParse = if (isOnlineSongKey(path)) path else entity.songKey
            OnlineSourceMediaMapper.parseOnlineSongKey(keyToParse)
        } else {
            null
        }

        val ext = resolveExtension(
            rawPath = path,
            format = entity.format,
            sourceKind = sourceKind,
        )
        val mime = mimeTypeForExtension(ext)
        val title = entity.title.ifBlank { File(path).nameWithoutExtension.ifBlank { "Track ${index + 1}" } }
        val displayName = buildTrackDisplayName(index = index, title = title, artist = entity.artist, ext = ext)
        val sizeBytes = when {
            hasLocalFile -> localFile!!.length().coerceAtLeast(0L)
            entity.fileSize > 0L -> entity.fileSize
            else -> 0L
        }
        val lastModified = when {
            hasLocalFile -> localFile!!.lastModified().takeIf { it > 0L } ?: entity.addedAt.coerceAtLeast(1L)
            else -> entity.addedAt.takeIf { it > 0L } ?: playlist.lastModifiedMs
        }

        val stableTrackToken = stableTrackHash(entity.songKey.ifBlank { path })
        return CatalogTrack(
            documentId = "$PREFIX_USER_TRACK${playlist.userPlaylistId}:$stableTrackToken",
            parentDocumentId = playlist.documentId,
            parentDisplayName = playlist.folderDisplayName,
            displayName = displayName,
            mimeType = mime,
            title = title,
            artist = entity.artist,
            album = resolveNonCollidingAlbum(entity.album, title),
            durationMs = entity.duration.coerceAtLeast(0L),
            sizeBytes = sizeBytes,
            sampleRate = entity.sampleRate,
            bitRate = entity.bitRate,
            bitsPerSample = entity.bitsPerSample,
            trackOrder = index + 1,
            lastModifiedMs = lastModified,
            coverUrlOrPath = entity.albumArtPath,
            sourceKind = sourceKind,
            rawPath = path,
            onlinePlatformId = parsedOnline?.first?.id.orEmpty(),
            onlineSongId = parsedOnline?.second.orEmpty(),
        )
    }

    private fun buildGuessLikeTrack(
        playlist: CatalogPlaylist,
        item: OnlineSongItem,
        index: Int,
    ): CatalogTrack {
        val ext = resolveExtension(rawPath = "", format = "", sourceKind = TrackSourceKind.ONLINE_DYNAMIC)
        val mime = mimeTypeForExtension(ext)
        val title = item.title.ifBlank { "Track ${index + 1}" }
        val displayName = buildTrackDisplayName(index = index, title = title, artist = item.artist, ext = ext)
        val stableTrackToken = stableTrackHash("${item.platform.id}:${item.id}")
        return CatalogTrack(
            // 使用与批次号无关的稳定 documentId：续批保留当前播放曲目时，Poweramp 重扫不会认为该文件被删除而中断播放
            documentId = "$PREFIX_GUESS_LIKE_TRACK${item.platform.id}:$stableTrackToken",
            parentDocumentId = playlist.documentId,
            parentDisplayName = playlist.folderDisplayName,
            displayName = displayName,
            mimeType = mime,
            title = title,
            artist = item.artist,
            album = resolveNonCollidingAlbum(item.album, title),
            durationMs = item.durationMs.coerceAtLeast(1L),
            sizeBytes = 0L,
            sampleRate = 44_100,
            bitRate = 320_000,
            bitsPerSample = 16,
            trackOrder = index + 1,
            lastModifiedMs = playlist.lastModifiedMs,
            coverUrlOrPath = item.coverUrl.orEmpty(),
            sourceKind = TrackSourceKind.ONLINE_DYNAMIC,
            rawPath = OnlineSourceMediaMapper.onlineSongKey(item),
            onlinePlatformId = item.platform.id,
            onlineSongId = item.id,
        )
    }

    private fun buildOnlineTrack(
        playlist: CatalogPlaylist,
        item: OnlineSongItem,
        index: Int,
    ): CatalogTrack {
        val ext = resolveExtension(rawPath = "", format = "", sourceKind = TrackSourceKind.ONLINE_DYNAMIC)
        val mime = mimeTypeForExtension(ext)
        val title = item.title.ifBlank { "Track ${index + 1}" }
        val displayName = buildTrackDisplayName(index = index, title = title, artist = item.artist, ext = ext)
        val stableTrackToken = stableTrackHash("${item.platform.id}:${item.id}")
        return CatalogTrack(
            documentId = "$PREFIX_ONLINE_TRACK${item.platform.id}:${playlist.onlineRemoteId}:$stableTrackToken",
            parentDocumentId = playlist.documentId,
            parentDisplayName = playlist.folderDisplayName,
            displayName = displayName,
            mimeType = mime,
            title = title,
            artist = item.artist,
            album = resolveNonCollidingAlbum(item.album, title),
            durationMs = item.durationMs.coerceAtLeast(1L),
            sizeBytes = 0L,
            sampleRate = 44_100,
            bitRate = 320_000,
            bitsPerSample = 16,
            trackOrder = index + 1,
            lastModifiedMs = playlist.lastModifiedMs,
            coverUrlOrPath = item.coverUrl.orEmpty(),
            sourceKind = TrackSourceKind.ONLINE_DYNAMIC,
            rawPath = OnlineSourceMediaMapper.onlineSongKey(item),
            onlinePlatformId = item.platform.id,
            onlineSongId = item.id,
        )
    }

    /**
     * Poweramp 按 `(ALBUM, ALBUM_ARTIST)` 聚合缓存封面；当歌单里多首歌的专辑为空或为“未知专辑”时，
     * Poweramp 会把它们归入同一匿名专辑并复用第一首歌的封面，导致封面与歌曲大面积错位。
     * 此处对空/未知专辑回退为曲目标题，确保每首无专辑曲目拥有独立封面缓存槽。
     */
    internal fun resolveNonCollidingAlbum(rawAlbum: String, fallbackTitle: String): String {
        val trimmed = rawAlbum.trim()
        if (trimmed.isBlank()) return fallbackTitle
        val lower = trimmed.lowercase(Locale.ROOT)
        if (lower == "unknown" || lower == "<unknown>" || lower == "未知专辑" || lower == "未知" || lower == "null") {
            return fallbackTitle
        }
        return trimmed
    }

    internal fun stableTrackHash(seed: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(seed.toByteArray(Charsets.UTF_8))
        return digest.take(8).joinToString("") { "%02x".format(it) }
    }

    private fun preferredSourceQuality(): RawSourceQuality {
        val raw = runCatching { AppPreferences.Source.preferredQuality }.getOrNull().orEmpty().lowercase(Locale.ROOT)
        return when {
            raw.contains("hires") || raw.contains("24bit") -> RawSourceQuality.HiRes
            raw.contains("lossless") || raw.contains("flac") -> RawSourceQuality.Lossless
            raw.contains("super") || raw.contains("320") -> RawSourceQuality.Super
            raw.contains("high") -> RawSourceQuality.High
            else -> RawSourceQuality.Lossless
        }
    }

    internal fun buildTrackDisplayName(
        index: Int,
        title: String,
        artist: String,
        ext: String,
    ): String {
        val fallback = "Track ${index + 1}"
        return sanitizeDisplaySegment(title, fallback = fallback).take(96)
    }

    internal fun sanitizeDisplaySegment(raw: String, fallback: String): String {
        val cleaned = raw
            .replace(Regex("[\\\\/:*?\"<>|\\r\\n\\t]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
            .trim('.')
        return cleaned.ifBlank { fallback }
    }

    internal fun resolveExtension(
        rawPath: String,
        format: String,
        sourceKind: TrackSourceKind,
    ): String {
        val pathExt = rawPath.substringBefore('?').substringAfterLast('.', "")
            .lowercase(Locale.ROOT)
            .takeIf { it.length in 2..5 && it.all { ch -> ch.isLetterOrDigit() } }
        if (!pathExt.isNullOrBlank() && pathExt in KNOWN_AUDIO_EXTENSIONS) {
            return pathExt
        }
        val fmt = format.lowercase(Locale.ROOT)
        return when {
            fmt.contains("flac") -> "flac"
            fmt.contains("wav") -> "wav"
            fmt.contains("alac") || fmt.contains("m4a") || fmt.contains("aac") -> "m4a"
            fmt.contains("ogg") || fmt.contains("vorbis") -> "ogg"
            fmt.contains("opus") -> "opus"
            fmt.contains("ape") -> "ape"
            fmt.contains("dsf") -> "dsf"
            fmt.contains("dff") -> "dff"
            sourceKind == TrackSourceKind.ONLINE_DYNAMIC -> "flac"
            else -> "mp3"
        }
    }

    internal fun mimeTypeForExtension(ext: String): String {
        return when (ext.lowercase(Locale.ROOT)) {
            "flac" -> "audio/flac"
            "wav" -> "audio/wav"
            "m4a", "mp4", "aac" -> "audio/mp4"
            "ogg" -> "audio/ogg"
            "opus" -> "audio/opus"
            "ape" -> "audio/x-ape"
            "wma" -> "audio/x-ms-wma"
            "aiff", "aif" -> "audio/aiff"
            else -> "audio/mpeg"
        }
    }

    private val KNOWN_AUDIO_EXTENSIONS = setOf(
        "mp3", "flac", "wav", "m4a", "aac", "ogg", "opus", "ape", "wma", "aiff", "aif", "dsf", "dff", "wv", "mpc"
    )
}
