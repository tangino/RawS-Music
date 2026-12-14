package com.rawsmusic.core.ui.widget.player

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed as gridItemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rawsmusic.core.common.model.Album
import com.rawsmusic.core.common.model.Artist
import com.rawsmusic.core.common.model.AudioFile
import com.rawsmusic.core.common.model.DISLIKED_PLAYLIST_ID
import com.rawsmusic.core.common.model.FAVORITES_PLAYLIST_ID
import com.rawsmusic.core.common.model.Folder
import com.rawsmusic.core.common.model.queueIdentity
import com.rawsmusic.core.common.model.toAudioFile
import com.rawsmusic.core.common.ui.AppNoticeBus
import com.rawsmusic.core.common.utils.AudioUtils
import com.rawsmusic.core.common.utils.SongMatcher
import com.rawsmusic.core.ui.R
import com.rawsmusic.core.ui.scene.pages.appFontFamily
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.ListView
import top.yukonga.miuix.kmp.icon.extended.Playlist
import com.rawsmusic.core.ui.widget.bitmaps.ArtworkSurface
import com.rawsmusic.core.ui.widget.bitmaps.BitmapImage
import com.rawsmusic.core.ui.widget.bitmaps.resolvePlaybackArtworkKey
import com.rawsmusic.module.data.db.entity.OnlinePlaylistFavoriteEntity
import com.rawsmusic.module.data.prefs.AppPreferences
import com.rawsmusic.module.data.prefs.PlaylistStore
import com.rawsmusic.module.data.repository.MusicRepository
import com.rawsmusic.module.online.model.OnlinePlatform
import com.rawsmusic.module.online.model.OnlineSongItem
import com.rawsmusic.module.online.playback.OnlinePlayResult
import com.rawsmusic.module.online.playback.OnlinePlaybackLauncher
import com.rawsmusic.module.online.playback.OnlineSourceMediaMapper
import com.rawsmusic.module.online.repository.OnlineMusicRepository
import com.rawsmusic.module.online.store.OnlinePlaylistFavoriteStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 大屏横屏双栏宽屏模式下，左侧播放栏内容显示模式。
 */
enum class PlayerWideLeftDisplayMode(val value: Int) {
    /** 同时显示封面与歌词 */
    BOTH(0),
    /** 只显示封面 */
    COVER_ONLY(1),
    /** 只显示歌词 */
    LYRICS_ONLY(2);

    fun next(): PlayerWideLeftDisplayMode = when (this) {
        COVER_ONLY -> LYRICS_ONLY
        LYRICS_ONLY -> BOTH
        BOTH -> COVER_ONLY
    }

    companion object {
        fun from(value: Int): PlayerWideLeftDisplayMode =
            entries.firstOrNull { it.value == value } ?: BOTH
    }
}

/**
 * 同步当前是否正在中间栏渲染实时频谱，供播放器容器按需激活底层 FFT 频谱采集管线。
 */
object PlayerMiddleColumnSpectrumState {
    var active by mutableStateOf(false)
        internal set
}

/**
 * 大屏横屏播放页中间栏状态控制器（持久化展开/折叠状态、列表封面显隐开关、当前歌曲频谱开关、双栏宽屏扩展状态及左侧封面/歌词三态显示模式）。
 */
@Stable
class PlayerMiddleColumnState internal constructor(
    initialExpanded: Boolean,
    initialShowCovers: Boolean,
    initialWideMode: Boolean,
    initialWideLeftDisplayMode: PlayerWideLeftDisplayMode = PlayerWideLeftDisplayMode.BOTH,
    initialShowSpectrum: Boolean = false,
) {
    var expanded by mutableStateOf(initialExpanded)
        private set

    var showCovers by mutableStateOf(initialShowCovers)
        private set

    var showSpectrum by mutableStateOf(initialShowSpectrum)
        private set

    var wideMode by mutableStateOf(initialWideMode)
        private set

    var wideLeftDisplayMode by mutableStateOf(initialWideLeftDisplayMode)
        private set

    fun updateExpanded(value: Boolean) {
        expanded = value
        AppPreferences.UI.landscapePlayerMiddleColumnExpanded = value
        if (!value && wideMode) {
            updateWideMode(false)
        }
    }

    fun toggleExpanded() {
        updateExpanded(!expanded)
    }

    fun toggleShowCovers() {
        val next = !showCovers
        showCovers = next
        AppPreferences.UI.landscapePlayerMiddleColumnShowCovers = next
    }

    fun toggleShowSpectrum() {
        val next = !showSpectrum
        showSpectrum = next
        AppPreferences.UI.landscapePlayerMiddleColumnShowSpectrum = next
    }

    fun updateWideMode(value: Boolean) {
        wideMode = value
        AppPreferences.UI.landscapePlayerMiddleColumnWideMode = value
    }

    fun toggleWideMode() {
        updateWideMode(!wideMode)
    }

    fun cycleWideLeftDisplayMode(): PlayerWideLeftDisplayMode {
        val next = wideLeftDisplayMode.next()
        wideLeftDisplayMode = next
        AppPreferences.UI.landscapePlayerMiddleWideDisplayMode = next.value
        return next
    }
}

@Composable
fun rememberPlayerMiddleColumnState(): PlayerMiddleColumnState {
    return remember {
        PlayerMiddleColumnState(
            initialExpanded = AppPreferences.UI.landscapePlayerMiddleColumnExpanded,
            initialShowCovers = AppPreferences.UI.landscapePlayerMiddleColumnShowCovers,
            initialWideMode = AppPreferences.UI.landscapePlayerMiddleColumnWideMode,
            initialWideLeftDisplayMode = PlayerWideLeftDisplayMode.from(
                AppPreferences.UI.landscapePlayerMiddleWideDisplayMode,
            ),
            initialShowSpectrum = AppPreferences.UI.landscapePlayerMiddleColumnShowSpectrum,
        )
    }
}

private enum class MiddleLibraryTab {
    QUEUE,
    SONGS,
    PLAYLISTS,
    FOLDERS,
    ARTISTS,
    ALBUMS,
}

private sealed interface MiddleDrillDownTarget {
    val title: String
    data class LocalPlaylist(val playlistId: String, override val title: String) : MiddleDrillDownTarget
    data class OnlinePlaylist(val entity: OnlinePlaylistFavoriteEntity, override val title: String) : MiddleDrillDownTarget
    data class FolderTarget(val folderPath: String, override val title: String) : MiddleDrillDownTarget
    data class ArtistTarget(val artistName: String, override val title: String) : MiddleDrillDownTarget
    data class AlbumTarget(val albumName: String, override val title: String) : MiddleDrillDownTarget
}

/**
 * 大屏幕横屏播放页中间栏：支持切换「当前队列 / 歌曲 / 歌单 / 文件夹 / 歌手 / 专辑」、
 * 二级详情钻取、列表内搜索过滤、以及切换歌曲列表是否显示封面。
 * 采用与 InlinePlayerQueue 一致的无边框通透视觉风格，自然融入播放页流光背景。
 */
@Composable
fun PlayerLibraryMiddleColumn(
    currentSong: AudioFile?,
    queueSongs: List<AudioFile>,
    queueCurrentIndex: Int,
    showCovers: Boolean,
    onToggleShowCovers: () -> Unit,
    showSpectrum: Boolean = false,
    onToggleShowSpectrum: () -> Unit = {},
    isPlaying: Boolean = false,
    audioSpectrum: FloatArray = FloatArray(0),
    audioSpectrumState: State<FloatArray>? = null,
    wideMode: Boolean = false,
    onToggleWideMode: () -> Unit = {},
    onCollapse: () -> Unit,
    onQueueSongClick: (AudioFile, Int) -> Unit,
    onPlayLibraryQueue: (List<AudioFile>, Int) -> Unit,
    onAppendLibraryQueue: ((List<AudioFile>) -> Unit)? = null,
    primaryTextColor: Color,
    secondaryTextColor: Color,
    accentColor: Color,
    chipBackgroundColor: Color,
    currentSongHighlightColor: Color? = null,
    currentSongSpectrumColor: Color? = null,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    DisposableEffect(showSpectrum) {
        PlayerMiddleColumnSpectrumState.active = showSpectrum
        onDispose {
            PlayerMiddleColumnSpectrumState.active = false
        }
    }
    val resolvedCurrentCoverKey = remember(currentSong) {
        currentSong?.resolvePlaybackArtworkKey(null)
    }
    val resolvedCurrentHighlightColor = currentSongHighlightColor
        ?: rememberSoftCoverSurfaceColor(resolvedCurrentCoverKey)
    val resolvedCurrentSpectrumColor = currentSongSpectrumColor
        ?: rememberBrightestCoverColor(resolvedCurrentCoverKey)
    val fontFamily = appFontFamily()
    val coroutineScope = rememberCoroutineScope()

    val playlistStore = remember(context) { PlaylistStore.getInstance(context) }
    val allLibrarySongs by MusicRepository.songs.collectAsState()
    val repoFolders by MusicRepository.folders.collectAsState()
    val repoArtists by MusicRepository.artists.collectAsState()
    val repoAlbums by MusicRepository.albums.collectAsState()
    val userPlaylists by playlistStore.playlists.collectAsState()
    val onlineFavorites by OnlinePlaylistFavoriteStore.favorites.collectAsState()
    val currentPlayedPlaylist by com.rawsmusic.core.common.prefs.PlayedPlaylistManager.currentPlaylist.collectAsState()

    LaunchedEffect(context) {
        withContext(Dispatchers.IO) {
            runCatching { OnlinePlaylistFavoriteStore.refresh(context) }
            if (MusicRepository.songs.value.isEmpty()) {
                runCatching { MusicRepository.refreshAllSuspend() }
            } else if (
                MusicRepository.folders.value.isEmpty() &&
                MusicRepository.artists.value.isEmpty() &&
                MusicRepository.albums.value.isEmpty()
            ) {
                runCatching { MusicRepository.refreshLibraryIndexes(MusicRepository.songs.value) }
            }
        }
    }

    var selectedTab by rememberSaveable { mutableStateOf(MiddleLibraryTab.QUEUE) }
    var drillDownTarget by remember { mutableStateOf<MiddleDrillDownTarget?>(null) }
    var searchVisible by rememberSaveable { mutableStateOf(false) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var categorizePlaylists by remember {
        mutableStateOf(AppPreferences.UI.landscapePlayerMiddlePlaylistsCategorized)
    }

    // 当播放器队列仅有 1 首歌曲且当前来源为在线歌单时，异步拉取所属在线歌单完整队列
    var currentPlayedOnlineSongs by remember { mutableStateOf<List<AudioFile>>(emptyList()) }
    LaunchedEffect(
        currentPlayedPlaylist?.id,
        currentPlayedPlaylist?.isOnline,
        currentPlayedPlaylist?.platformId,
        queueSongs.size,
        allLibrarySongs,
    ) {
        val entry = currentPlayedPlaylist
        if (queueSongs.size <= 1 && entry != null && entry.isOnline && entry.id.isNotBlank() &&
            entry.id != "daily_recommend" && entry.id != "guess_you_like"
        ) {
            val loaded = withContext(Dispatchers.IO) {
                val platform = OnlinePlatform.entries.firstOrNull {
                    it.id.equals(entry.platformId, ignoreCase = true)
                } ?: OnlinePlatform.NETEASE
                val detailResult = runCatching {
                    OnlineMusicRepository.getInstance().getPlaylistDetail(entry.id, platform)
                }.getOrNull()
                val items = detailResult?.getOrNull()?.second.orEmpty()
                val localIndex = if (allLibrarySongs.isNotEmpty()) {
                    SongMatcher.buildIndex(allLibrarySongs)
                } else {
                    null
                }
                items.map { item ->
                    val onlineAudio = OnlineSourceMediaMapper.toUserPlaylistSong(item).toAudioFile()
                    SongMatcher.findBestLocalMatch(onlineAudio, allLibrarySongs, localIndex) ?: onlineAudio
                }
            }
            currentPlayedOnlineSongs = loaded
        } else if (entry == null || !entry.isOnline) {
            currentPlayedOnlineSongs = emptyList()
        }
    }

    // 同队列补全：若从歌单进来则显示歌单队列，若从曲库进来则显示曲库队列
    val effectiveQueueSongs = remember(
        queueSongs,
        currentSong,
        currentPlayedPlaylist,
        userPlaylists,
        allLibrarySongs,
        currentPlayedOnlineSongs,
    ) {
        if (queueSongs.size > 1) {
            queueSongs
        } else {
            val entry = currentPlayedPlaylist
            val fallback = when {
                entry != null && !entry.isOnline -> {
                    val pl = userPlaylists.firstOrNull { it.id == entry.id }
                    // 主线程零 I/O 预览，避免队列页重组时触发磁盘 File.isFile 阻塞
                    playlistStore.peekCachedPlaylistSongs(pl, allLibrarySongs)
                }
                entry != null && entry.isOnline -> {
                    currentPlayedOnlineSongs
                }
                else -> {
                    if (
                        currentSong != null &&
                        allLibrarySongs.any {
                            it.id == currentSong.id ||
                                (currentSong.path.isNotBlank() && it.path == currentSong.path)
                        }
                    ) {
                        allLibrarySongs
                    } else {
                        emptyList()
                    }
                }
            }
            if (fallback.size > queueSongs.size) fallback else queueSongs
        }
    }

    // 本地/混合歌单二级详情：点击瞬间用零 I/O 内存快照秒开，随后在后台并行补齐精确本地匹配
    var resolvedLocalPlaylistId by remember { mutableStateOf<String?>(null) }
    var resolvedLocalPlaylistSongs by remember { mutableStateOf<List<AudioFile>?>(null) }

    // 在线歌单二级详情异步加载状态 + 轻量内存缓存（二次点击同一在线歌单 0ms 秒开）
    var onlinePlaylistLoading by remember { mutableStateOf(false) }
    var onlinePlaylistSongs by remember { mutableStateOf<List<AudioFile>>(emptyList()) }
    var onlinePlaylistRawItems by remember { mutableStateOf<List<OnlineSongItem>>(emptyList()) }
    val onlinePlaylistDetailCache = remember {
        android.util.LruCache<String, Pair<List<OnlineSongItem>, List<AudioFile>>>(20)
    }

    LaunchedEffect(drillDownTarget, userPlaylists, allLibrarySongs) {
        val target = drillDownTarget
        if (target is MiddleDrillDownTarget.LocalPlaylist) {
            val pl = userPlaylists.firstOrNull { it.id == target.playlistId }
            if (pl == null) {
                resolvedLocalPlaylistId = target.playlistId
                resolvedLocalPlaylistSongs = emptyList()
                return@LaunchedEffect
            }
            // 若已有精确快照，直接 0ms 复用，避免重复后台解析
            val exact = playlistStore.peekExactSnapshot(pl, allLibrarySongs)
            if (exact != null) {
                resolvedLocalPlaylistId = target.playlistId
                resolvedLocalPlaylistSongs = exact
                return@LaunchedEffect
            }
            val resolved = withContext(Dispatchers.Default) {
                playlistStore.resolveOrderedPlaylistSongs(
                    playlist = pl,
                    librarySongs = allLibrarySongs,
                    skipSnapshotDiskVerify = true,
                )
            }
            resolvedLocalPlaylistId = target.playlistId
            resolvedLocalPlaylistSongs = resolved
        } else {
            resolvedLocalPlaylistId = null
            resolvedLocalPlaylistSongs = null
        }
    }

    LaunchedEffect(drillDownTarget, allLibrarySongs) {
        val target = drillDownTarget
        if (target is MiddleDrillDownTarget.OnlinePlaylist) {
            val cacheKey = "${target.entity.platform}:${target.entity.remoteId}:${allLibrarySongs.size}"
            val cached = onlinePlaylistDetailCache.get(cacheKey)
            if (cached != null) {
                onlinePlaylistRawItems = cached.first
                onlinePlaylistSongs = cached.second
                onlinePlaylistLoading = false
                return@LaunchedEffect
            }
            onlinePlaylistLoading = true
            val (rawItems, loaded) = withContext(Dispatchers.IO) {
                val platform = OnlinePlatform.entries.firstOrNull {
                    it.id.equals(target.entity.platform, ignoreCase = true)
                } ?: OnlinePlatform.NETEASE
                val detailResult = OnlineMusicRepository.getInstance()
                    .getPlaylistDetail(target.entity.remoteId, platform)
                val items = detailResult.getOrNull()?.second.orEmpty()
                val localIndex = if (allLibrarySongs.isNotEmpty()) {
                    SongMatcher.buildIndex(allLibrarySongs)
                } else {
                    null
                }
                val mapped = items.map { item ->
                    val onlineAudio = OnlineSourceMediaMapper.toUserPlaylistSong(item).toAudioFile()
                    SongMatcher.findBestLocalMatch(onlineAudio, allLibrarySongs, localIndex) ?: onlineAudio
                }
                items to mapped
            }
            if (loaded.isNotEmpty()) {
                onlinePlaylistDetailCache.put(cacheKey, rawItems to loaded)
            }
            onlinePlaylistRawItems = rawItems
            onlinePlaylistSongs = loaded
            onlinePlaylistLoading = false
        } else {
            onlinePlaylistRawItems = emptyList()
            onlinePlaylistSongs = emptyList()
            onlinePlaylistLoading = false
        }
    }

    BackHandler(enabled = drillDownTarget != null || searchVisible) {
        when {
            searchVisible && searchQuery.isNotEmpty() -> searchQuery = ""
            searchVisible -> searchVisible = false
            drillDownTarget != null -> drillDownTarget = null
        }
    }

    // 聚合兜底：若仓库索引尚未构建完，基于 allLibrarySongs 即时计算
    val folders = remember(repoFolders, allLibrarySongs) {
        repoFolders.ifEmpty {
            allLibrarySongs
                .filter { it.path.isNotBlank() && !it.path.startsWith("online://") }
                .groupBy { it.path.substringBeforeLast("/") }
                .map { (path, list) ->
                    Folder(
                        path = path,
                        name = path.substringAfterLast("/").ifBlank { path },
                        songCount = list.size,
                    )
                }
        }
    }

    val artists = remember(repoArtists, allLibrarySongs) {
        repoArtists.ifEmpty {
            allLibrarySongs
                .filter { it.artist.isNotBlank() }
                .groupBy { it.artist }
                .map { (name, list) ->
                    Artist(
                        name = name,
                        songCount = list.size,
                        albumCount = list.map { it.album }.distinct().size,
                        coverPath = list.firstOrNull { it.albumArtPath.isNotBlank() }?.coverKey.orEmpty(),
                    )
                }
        }
    }

    val albums = remember(repoAlbums, allLibrarySongs) {
        repoAlbums.ifEmpty {
            allLibrarySongs
                .filter { it.album.isNotBlank() }
                .groupBy { it.album }
                .map { (name, list) ->
                    Album(
                        name = name,
                        artist = list.first().artist,
                        songCount = list.size,
                        year = list.first().year,
                        coverPath = list.firstOrNull { it.albumArtPath.isNotBlank() }?.coverKey ?: list.first().coverKey,
                        hasHiRes = list.any { it.isHiRes },
                    )
                }
        }
    }

    // 解析当前展示的歌曲列表（当处于队列、全部歌曲、或点进某个分类详情时）
    val activeSongList: List<AudioFile>? = remember(
        selectedTab,
        drillDownTarget,
        effectiveQueueSongs,
        allLibrarySongs,
        userPlaylists,
        resolvedLocalPlaylistId,
        resolvedLocalPlaylistSongs,
        onlinePlaylistSongs,
    ) {
        val target = drillDownTarget
        if (target != null) {
            when (target) {
                is MiddleDrillDownTarget.LocalPlaylist -> {
                    if (resolvedLocalPlaylistId == target.playlistId && resolvedLocalPlaylistSongs != null) {
                        resolvedLocalPlaylistSongs
                    } else {
                        val pl = userPlaylists.firstOrNull { it.id == target.playlistId }
                        // 首帧零 I/O 瞬时预览，绝不阻塞主线程导致点击歌单延迟
                        playlistStore.peekCachedPlaylistSongs(pl, allLibrarySongs)
                    }
                }
                is MiddleDrillDownTarget.OnlinePlaylist -> onlinePlaylistSongs
                is MiddleDrillDownTarget.FolderTarget -> {
                    allLibrarySongs.filter { it.path.substringBeforeLast("/") == target.folderPath }
                        .ifEmpty { MusicRepository.getSongsByFolder(target.folderPath) }
                }
                is MiddleDrillDownTarget.ArtistTarget -> {
                    MusicRepository.getSongsByArtist(target.artistName)
                        .ifEmpty { allLibrarySongs.filter { it.artist.contains(target.artistName, ignoreCase = true) } }
                }
                is MiddleDrillDownTarget.AlbumTarget -> {
                    allLibrarySongs.filter { it.album == target.albumName }
                        .ifEmpty { MusicRepository.getSongsByAlbum(target.albumName) }
                }
            }
        } else {
            when (selectedTab) {
                MiddleLibraryTab.QUEUE -> effectiveQueueSongs
                MiddleLibraryTab.SONGS -> allLibrarySongs
                else -> null
            }
        }
    }

    val trimmedQuery = searchQuery.trim()
    val filteredSongList: List<Pair<Int, AudioFile>>? = remember(activeSongList, trimmedQuery) {
        activeSongList?.let { list ->
            if (trimmedQuery.isBlank()) {
                list.mapIndexed { index, song -> index to song }
            } else {
                list.mapIndexedNotNull { index, song ->
                    val matched = song.title.contains(trimmedQuery, ignoreCase = true) ||
                        song.displayName.contains(trimmedQuery, ignoreCase = true) ||
                        song.artist.contains(trimmedQuery, ignoreCase = true) ||
                        song.album.contains(trimmedQuery, ignoreCase = true)
                    if (matched) index to song else null
                }
            }
        }
    }

    val songListState = rememberLazyListState()
    val categoryListState = rememberLazyListState()
    val songGridState = rememberLazyGridState()
    val categoryGridState = rememberLazyGridState()

    val currentQueueIdentity = remember(currentSong) { currentSong?.queueIdentity() }
    val effectiveQueueCurrentIndex = remember(
        effectiveQueueSongs,
        queueSongs,
        queueCurrentIndex,
        currentQueueIdentity,
        currentSong,
    ) {
        if (effectiveQueueSongs.size == queueSongs.size && queueCurrentIndex in effectiveQueueSongs.indices) {
            queueCurrentIndex
        } else if (currentQueueIdentity != null) {
            effectiveQueueSongs.indexOfFirst { song ->
                song.queueIdentity() == currentQueueIdentity ||
                    (currentSong != null && currentSong.path.isNotBlank() && song.path == currentSong.path)
            }
        } else {
            -1
        }
    }

    val currentSongIndexInFiltered = remember(
        filteredSongList,
        currentQueueIdentity,
        currentSong,
        selectedTab,
        drillDownTarget,
        effectiveQueueCurrentIndex,
    ) {
        val list = filteredSongList ?: return@remember -1
        if (drillDownTarget == null && selectedTab == MiddleLibraryTab.QUEUE && effectiveQueueCurrentIndex >= 0) {
            list.indexOfFirst { it.first == effectiveQueueCurrentIndex }
        } else if (currentQueueIdentity != null) {
            list.indexOfFirst { (_, song) ->
                song.queueIdentity() == currentQueueIdentity ||
                    (currentSong != null && currentSong.path.isNotBlank() && song.path == currentSong.path)
            }
        } else {
            -1
        }
    }

    fun locateCurrentSong() {
        if (currentSongIndexInFiltered < 0) return
        coroutineScope.launch {
            val targetIdx = (currentSongIndexInFiltered - 2).coerceAtLeast(0)
            runCatching {
                if (wideMode) {
                    songGridState.animateScrollToItem(targetIdx)
                } else {
                    songListState.animateScrollToItem(targetIdx)
                }
            }
        }
    }

    // 切歌、切换页签或进入二级详情加载出列表后，自动平滑定位到当前播放歌曲（不打断用户的搜索或自由浏览）
    var lastAutoLocateKey by remember { mutableStateOf<String?>(null) }
    val autoLocateScopeKey = remember(
        selectedTab,
        drillDownTarget,
        wideMode,
        currentQueueIdentity,
        effectiveQueueCurrentIndex,
    ) {
        "$selectedTab|${drillDownTarget?.title.orEmpty()}|$wideMode|$currentQueueIdentity|$effectiveQueueCurrentIndex"
    }
    LaunchedEffect(autoLocateScopeKey, currentSongIndexInFiltered, searchQuery) {
        if (searchQuery.isNotBlank()) return@LaunchedEffect
        if (currentSongIndexInFiltered < 0) return@LaunchedEffect
        if (lastAutoLocateKey == autoLocateScopeKey) return@LaunchedEffect
        lastAutoLocateKey = autoLocateScopeKey
        val alreadyVisible = if (wideMode) {
            songGridState.layoutInfo.visibleItemsInfo.any { it.index == currentSongIndexInFiltered }
        } else {
            songListState.layoutInfo.visibleItemsInfo.any { it.index == currentSongIndexInFiltered }
        }
        if (!alreadyVisible) {
            val targetIdx = (currentSongIndexInFiltered - 2).coerceAtLeast(0)
            runCatching {
                if (wideMode) {
                    songGridState.animateScrollToItem(targetIdx)
                } else {
                    songListState.animateScrollToItem(targetIdx)
                }
            }
        }
    }

    var busyCardKey by remember { mutableStateOf<String?>(null) }

    fun playOnlineFavoritePlaylist(entity: OnlinePlaylistFavoriteEntity) {
        val actionKey = "play_${entity.playlistKey}"
        if (busyCardKey != null) return
        busyCardKey = actionKey
        coroutineScope.launch {
            try {
                val mapped = withContext(Dispatchers.IO) {
                    val platform = OnlinePlatform.entries.firstOrNull {
                        it.id.equals(entity.platform, ignoreCase = true)
                    } ?: OnlinePlatform.NETEASE
                    val items = OnlineMusicRepository.getInstance()
                        .getPlaylistDetail(entity.remoteId, platform)
                        .getOrNull()?.second.orEmpty()
                    val localIndex = if (allLibrarySongs.isNotEmpty()) SongMatcher.buildIndex(allLibrarySongs) else null
                    items.map { item ->
                        val onlineAudio = OnlineSourceMediaMapper.toUserPlaylistSong(item).toAudioFile()
                        SongMatcher.findBestLocalMatch(onlineAudio, allLibrarySongs, localIndex) ?: onlineAudio
                    }
                }
                if (mapped.isNotEmpty()) {
                    onPlayLibraryQueue(mapped, 0)
                } else {
                    AppNoticeBus.error(context.getString(R.string.online_detail_empty))
                }
            } catch (_: Throwable) {
                AppNoticeBus.error(context.getString(R.string.online_detail_load_failed))
            } finally {
                if (busyCardKey == actionKey) busyCardKey = null
            }
        }
    }

    fun appendOnlineFavoritePlaylistToQueue(entity: OnlinePlaylistFavoriteEntity) {
        val actionKey = "queue_${entity.playlistKey}"
        if (busyCardKey != null) return
        busyCardKey = actionKey
        coroutineScope.launch {
            try {
                val rawItems = withContext(Dispatchers.IO) {
                    val platform = OnlinePlatform.entries.firstOrNull {
                        it.id.equals(entity.platform, ignoreCase = true)
                    } ?: OnlinePlatform.NETEASE
                    OnlineMusicRepository.getInstance()
                        .getPlaylistDetail(entity.remoteId, platform)
                        .getOrNull()?.second.orEmpty()
                }
                if (rawItems.isEmpty()) {
                    AppNoticeBus.error(context.getString(R.string.online_detail_empty))
                    return@launch
                }
                val result = OnlinePlaybackLauncher.appendToQueue(context, rawItems)
                when {
                    result.startedPlayback -> AppNoticeBus.post(
                        context.getString(R.string.online_detail_added_to_queue_and_playing, result.addedCount)
                    )
                    result.addedCount > 0 -> AppNoticeBus.post(
                        context.getString(R.string.online_detail_added_to_queue, result.addedCount)
                    )
                    result.playResult is OnlinePlayResult.NoSourceInstalled -> AppNoticeBus.error(
                        context.getString(R.string.online_detail_no_source)
                    )
                    result.playResult is OnlinePlayResult.NoMatchFound -> AppNoticeBus.error(
                        context.getString(R.string.online_detail_no_match, rawItems.first().title)
                    )
                    result.playResult is OnlinePlayResult.Failed -> AppNoticeBus.error(
                        context.getString(R.string.online_detail_play_failed, rawItems.first().title)
                    )
                    else -> AppNoticeBus.post(
                        context.getString(R.string.online_detail_already_in_queue)
                    )
                }
            } catch (_: Throwable) {
                AppNoticeBus.error(context.getString(R.string.online_detail_load_failed))
            } finally {
                if (busyCardKey == actionKey) busyCardKey = null
            }
        }
    }

    fun appendOnlinePlaylistToQueue() {
        if (onlinePlaylistRawItems.isEmpty()) return
        coroutineScope.launch {
            val result = OnlinePlaybackLauncher.appendToQueue(context, onlinePlaylistRawItems)
            when {
                result.startedPlayback -> AppNoticeBus.post(
                    context.getString(R.string.online_detail_added_to_queue_and_playing, result.addedCount)
                )
                result.addedCount > 0 -> AppNoticeBus.post(
                    context.getString(R.string.online_detail_added_to_queue, result.addedCount)
                )
                result.playResult is OnlinePlayResult.NoSourceInstalled -> AppNoticeBus.error(
                    context.getString(R.string.online_detail_no_source)
                )
                result.playResult is OnlinePlayResult.NoMatchFound -> AppNoticeBus.error(
                    context.getString(R.string.online_detail_no_match, onlinePlaylistRawItems.first().title)
                )
                result.playResult is OnlinePlayResult.Failed -> AppNoticeBus.error(
                    context.getString(R.string.online_detail_play_failed, onlinePlaylistRawItems.first().title)
                )
                else -> AppNoticeBus.post(
                    context.getString(R.string.online_detail_already_in_queue)
                )
            }
        }
    }

    // 首次切换到队列或切换宽屏模式时自动滚动到正在播放的歌曲附近
    LaunchedEffect(selectedTab, drillDownTarget, effectiveQueueSongs.size, wideMode) {
        if (currentSongIndexInFiltered >= 0) {
            val targetIdx = (currentSongIndexInFiltered - 2).coerceAtLeast(0)
            runCatching {
                if (wideMode) {
                    songGridState.scrollToItem(targetIdx)
                } else {
                    songListState.scrollToItem(targetIdx)
                }
            }
        } else {
            runCatching {
                if (wideMode) songGridState.scrollToItem(0) else songListState.scrollToItem(0)
            }
        }
    }

    Column(
        modifier = modifier
            .fillMaxHeight()
            .padding(vertical = 6.dp),
    ) {
        // 顶部栏：一级分类 Tab 或 二级返回标题栏 + 功能按钮（搜索、定位、封面开关、宽屏扩展按钮）
        val target = drillDownTarget
        if (target == null) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 6.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(if (wideMode) 6.dp else 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    MiddleLibraryTab.entries.forEach { tab ->
                        val selected = tab == selectedTab
                        val label = when (tab) {
                            MiddleLibraryTab.QUEUE -> stringResource(R.string.player_middle_tab_queue)
                            MiddleLibraryTab.SONGS -> stringResource(R.string.player_middle_tab_songs)
                            MiddleLibraryTab.PLAYLISTS -> stringResource(R.string.player_middle_tab_playlists)
                            MiddleLibraryTab.FOLDERS -> stringResource(R.string.player_middle_tab_folders)
                            MiddleLibraryTab.ARTISTS -> stringResource(R.string.player_middle_tab_artists)
                            MiddleLibraryTab.ALBUMS -> stringResource(R.string.player_middle_tab_albums)
                        }
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(
                                    if (selected) primaryTextColor.copy(alpha = 0.12f)
                                    else Color.Transparent
                                )
                                .clickable {
                                    selectedTab = tab
                                    drillDownTarget = null
                                }
                                .padding(horizontal = if (wideMode) 13.dp else 11.dp, vertical = 5.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = label,
                                color = if (selected) primaryTextColor else secondaryTextColor.copy(alpha = 0.78f),
                                fontSize = if (wideMode) 13.5.sp else 13.sp,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                fontFamily = fontFamily,
                                maxLines = 1,
                            )
                        }
                    }
                }

                if (selectedTab == MiddleLibraryTab.PLAYLISTS) {
                    Spacer(modifier = Modifier.width(6.dp))
                    MiddlePlaylistCategorizeChip(
                        active = categorizePlaylists,
                        primaryTextColor = primaryTextColor,
                        secondaryTextColor = secondaryTextColor,
                        onClick = {
                            val next = !categorizePlaylists
                            categorizePlaylists = next
                            AppPreferences.UI.landscapePlayerMiddlePlaylistsCategorized = next
                        },
                    )
                }

                if (wideMode) {
                    Spacer(modifier = Modifier.width(8.dp))
                    MiddleInlineCompactSearch(
                        query = searchQuery,
                        onQueryChange = { searchQuery = it },
                        primaryTextColor = primaryTextColor,
                        secondaryTextColor = secondaryTextColor,
                        modifier = Modifier.width(172.dp),
                    )
                }

                Spacer(modifier = Modifier.width(4.dp))

                MiddleHeaderActions(
                    searchVisible = searchVisible,
                    showSearchToggle = !wideMode,
                    onToggleSearch = {
                        searchVisible = !searchVisible
                        if (!searchVisible) searchQuery = ""
                    },
                    canLocateCurrent = currentSongIndexInFiltered >= 0,
                    onLocateCurrent = ::locateCurrentSong,
                    showCovers = showCovers,
                    onToggleShowCovers = onToggleShowCovers,
                    showSpectrum = showSpectrum,
                    onToggleShowSpectrum = onToggleShowSpectrum,
                    wideMode = wideMode,
                    onToggleWideMode = onToggleWideMode,
                    primaryTextColor = primaryTextColor,
                    secondaryTextColor = secondaryTextColor,
                )
            }
        } else if (wideMode) {
            // 宽屏二级详情横幅：玻璃信息卡 + 播放全部 + 在线歌单加入队列 + 内联搜索 + 收起扩展
            val bannerCoverKey = remember(target, userPlaylists, allLibrarySongs, artists, albums, activeSongList) {
                when (target) {
                    is MiddleDrillDownTarget.OnlinePlaylist -> target.entity.coverUrl
                    is MiddleDrillDownTarget.LocalPlaylist -> {
                        val pl = userPlaylists.firstOrNull { it.id == target.playlistId }
                        pl?.coverUrl?.takeIf { it.isNotBlank() }
                            ?: activeSongList?.firstOrNull()?.let { it.resolvePlaybackArtworkKey(it.albumArtPath).orEmpty() }.orEmpty()
                    }
                    is MiddleDrillDownTarget.ArtistTarget ->
                        artists.firstOrNull { it.name == target.artistName }?.coverPath.orEmpty()
                    is MiddleDrillDownTarget.AlbumTarget ->
                        albums.firstOrNull { it.name == target.albumName }?.coverPath.orEmpty()
                    is MiddleDrillDownTarget.FolderTarget ->
                        activeSongList?.firstOrNull()?.let { it.resolvePlaybackArtworkKey(it.albumArtPath).orEmpty() }.orEmpty()
                }
            }
            val songCount = activeSongList?.size ?: 0
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 6.dp, vertical = 4.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .background(primaryTextColor.copy(alpha = 0.06f))
                    .border(0.6.dp, primaryTextColor.copy(alpha = 0.09f), RoundedCornerShape(18.dp))
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(30.dp)
                        .clip(CircleShape)
                        .background(primaryTextColor.copy(alpha = 0.08f))
                        .clickable { drillDownTarget = null },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = stringResource(R.string.library_action_back),
                        tint = primaryTextColor,
                        modifier = Modifier.size(17.dp),
                    )
                }

                Spacer(modifier = Modifier.width(10.dp))

                Box(
                    modifier = Modifier
                        .size(50.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(primaryTextColor.copy(alpha = 0.08f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = if (target is MiddleDrillDownTarget.ArtistTarget) Icons.Rounded.Person else MiuixIcons.Regular.ListView,
                        contentDescription = null,
                        tint = secondaryTextColor.copy(alpha = 0.7f),
                        modifier = Modifier.size(22.dp),
                    )
                    if (bannerCoverKey.isNotBlank()) {
                        BitmapImage(
                            key = bannerCoverKey,
                            contentDescription = target.title,
                            contentScale = ContentScale.Crop,
                            targetWidth = 160,
                            targetHeight = 160,
                            surface = ArtworkSurface.List,
                            fadeInMillis = 0,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }

                Spacer(modifier = Modifier.width(12.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = target.title,
                        color = primaryTextColor,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFamily = fontFamily,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = stringResource(R.string.player_middle_song_count, songCount),
                        color = secondaryTextColor,
                        fontSize = 11.5.sp,
                        fontFamily = fontFamily,
                        maxLines = 1,
                    )
                }

                if (songCount > 0) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(primaryTextColor.copy(alpha = 0.14f))
                            .clickable {
                                val list = activeSongList ?: return@clickable
                                if (list.isNotEmpty()) onPlayLibraryQueue(list, 0)
                            }
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = stringResource(R.string.player_middle_play_all),
                            color = primaryTextColor,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            fontFamily = fontFamily,
                            maxLines = 1,
                        )
                    }
                    val canAppendOnline = target is MiddleDrillDownTarget.OnlinePlaylist && onlinePlaylistRawItems.isNotEmpty()
                    val canAppendLocal = target !is MiddleDrillDownTarget.OnlinePlaylist && onAppendLibraryQueue != null
                    if (canAppendOnline || canAppendLocal) {
                        Spacer(modifier = Modifier.width(6.dp))
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(primaryTextColor.copy(alpha = 0.08f))
                                .border(0.6.dp, primaryTextColor.copy(alpha = 0.14f), RoundedCornerShape(999.dp))
                                .clickable {
                                    if (canAppendOnline) {
                                        appendOnlinePlaylistToQueue()
                                    } else {
                                        val list = activeSongList ?: return@clickable
                                        if (list.isNotEmpty()) onAppendLibraryQueue?.invoke(list)
                                    }
                                }
                                .padding(horizontal = 11.dp, vertical = 6.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = stringResource(R.string.player_middle_add_to_queue),
                                color = primaryTextColor,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                fontFamily = fontFamily,
                                maxLines = 1,
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.width(8.dp))

                MiddleInlineCompactSearch(
                    query = searchQuery,
                    onQueryChange = { searchQuery = it },
                    primaryTextColor = primaryTextColor,
                    secondaryTextColor = secondaryTextColor,
                    modifier = Modifier.width(140.dp),
                )

                Spacer(modifier = Modifier.width(4.dp))

                MiddleHeaderActions(
                    searchVisible = searchVisible,
                    showSearchToggle = false,
                    onToggleSearch = {},
                    canLocateCurrent = currentSongIndexInFiltered >= 0,
                    onLocateCurrent = ::locateCurrentSong,
                    showCovers = showCovers,
                    onToggleShowCovers = onToggleShowCovers,
                    showSpectrum = showSpectrum,
                    onToggleShowSpectrum = onToggleShowSpectrum,
                    wideMode = wideMode,
                    onToggleWideMode = onToggleWideMode,
                    primaryTextColor = primaryTextColor,
                    secondaryTextColor = secondaryTextColor,
                )
            }
        } else {
            // 窄屏二级详情顶栏
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 6.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(CircleShape)
                        .clickable { drillDownTarget = null },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = stringResource(R.string.library_action_back),
                        tint = primaryTextColor,
                        modifier = Modifier.size(17.dp),
                    )
                }

                Spacer(modifier = Modifier.width(6.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = target.title,
                        color = primaryTextColor,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFamily = fontFamily,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val count = activeSongList?.size ?: 0
                    Text(
                        text = stringResource(R.string.player_middle_song_count, count),
                        color = secondaryTextColor,
                        fontSize = 10.sp,
                        fontFamily = fontFamily,
                        maxLines = 1,
                    )
                }

                if (target is MiddleDrillDownTarget.OnlinePlaylist && onlinePlaylistRawItems.isNotEmpty()) {
                    MiddleActionIconButton(
                        icon = MiuixIcons.Regular.Playlist,
                        contentDescription = stringResource(R.string.player_middle_add_to_queue),
                        active = false,
                        primaryTextColor = primaryTextColor,
                        secondaryTextColor = secondaryTextColor,
                        onClick = ::appendOnlinePlaylistToQueue,
                    )
                }

                MiddleHeaderActions(
                    searchVisible = searchVisible,
                    showSearchToggle = true,
                    onToggleSearch = {
                        searchVisible = !searchVisible
                        if (!searchVisible) searchQuery = ""
                    },
                    canLocateCurrent = currentSongIndexInFiltered >= 0,
                    onLocateCurrent = ::locateCurrentSong,
                    showCovers = showCovers,
                    onToggleShowCovers = onToggleShowCovers,
                    showSpectrum = showSpectrum,
                    onToggleShowSpectrum = onToggleShowSpectrum,
                    wideMode = wideMode,
                    onToggleWideMode = onToggleWideMode,
                    primaryTextColor = primaryTextColor,
                    secondaryTextColor = secondaryTextColor,
                )
            }
        }

        // 内联过滤搜索栏（窄屏按需展开；宽屏已常驻在顶栏右侧）
        AnimatedVisibility(
            visible = !wideMode && searchVisible,
            enter = fadeIn() + expandVertically(),
            exit = fadeOut() + shrinkVertically(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 4.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(primaryTextColor.copy(alpha = 0.07f))
                    .padding(horizontal = 10.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Search,
                    contentDescription = null,
                    tint = secondaryTextColor,
                    modifier = Modifier.size(15.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Box(modifier = Modifier.weight(1f)) {
                    if (searchQuery.isEmpty()) {
                        Text(
                            text = stringResource(R.string.player_middle_search_hint),
                            color = secondaryTextColor.copy(alpha = 0.65f),
                            fontSize = 12.sp,
                            fontFamily = fontFamily,
                            maxLines = 1,
                        )
                    }
                    BasicTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        singleLine = true,
                        textStyle = TextStyle(
                            color = primaryTextColor,
                            fontSize = 12.sp,
                            fontFamily = fontFamily,
                        ),
                        cursorBrush = SolidColor(primaryTextColor),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (searchQuery.isNotEmpty()) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = null,
                        tint = secondaryTextColor,
                        modifier = Modifier
                            .size(15.dp)
                            .clip(CircleShape)
                            .clickable { searchQuery = "" },
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(4.dp))

        // 主体内容区
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
        ) {
            when {
                onlinePlaylistLoading -> {
                    Column(
                        modifier = Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(24.dp),
                            strokeWidth = 2.dp,
                            color = primaryTextColor,
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = stringResource(R.string.player_middle_loading_online),
                            color = secondaryTextColor,
                            fontSize = 12.sp,
                            fontFamily = fontFamily,
                        )
                    }
                }

                filteredSongList != null -> {
                    val songsToRender = filteredSongList
                    if (songsToRender.isEmpty()) {
                        MiddleEmptyPlaceholder(
                            primaryTextColor = primaryTextColor,
                            secondaryTextColor = secondaryTextColor,
                        )
                    } else if (wideMode) {
                        Column(modifier = Modifier.fillMaxSize()) {
                            if (drillDownTarget == null) {
                                val summaryText = if (selectedTab == MiddleLibraryTab.QUEUE) {
                                    stringResource(R.string.player_middle_queue_summary, songsToRender.size)
                                } else {
                                    stringResource(R.string.player_middle_songs_summary, songsToRender.size)
                                }
                                Text(
                                    text = summaryText,
                                    color = secondaryTextColor.copy(alpha = 0.82f),
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.Medium,
                                    fontFamily = fontFamily,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 2.dp),
                                )
                            }
                            LazyVerticalGrid(
                                columns = GridCells.Fixed(2),
                                state = songGridState,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .weight(1f),
                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                gridItemsIndexed(
                                    items = songsToRender,
                                    key = { _, (originalIndex, song) ->
                                        "wide_${song.queueIdentity()}_$originalIndex"
                                    },
                                ) { _, (originalIndex, song) ->
                                    val isPlayingSong = if (drillDownTarget == null && selectedTab == MiddleLibraryTab.QUEUE && effectiveQueueCurrentIndex >= 0) {
                                        originalIndex == effectiveQueueCurrentIndex
                                    } else {
                                        currentQueueIdentity != null && (
                                            song.queueIdentity() == currentQueueIdentity ||
                                                (currentSong != null && currentSong.path.isNotBlank() && song.path == currentSong.path)
                                            )
                                    }
                                    MiddleSongRow(
                                        index = originalIndex + 1,
                                        song = song,
                                        isCurrent = isPlayingSong,
                                        showCover = showCovers,
                                        wideCardStyle = true,
                                        primaryTextColor = primaryTextColor,
                                        secondaryTextColor = secondaryTextColor,
                                        currentHighlightColor = resolvedCurrentHighlightColor,
                                        spectrumColor = resolvedCurrentSpectrumColor,
                                        showSpectrum = showSpectrum,
                                        isPlaying = isPlaying,
                                        audioSpectrum = audioSpectrum,
                                        audioSpectrumState = audioSpectrumState,
                                        onClick = {
                                            if (drillDownTarget == null && selectedTab == MiddleLibraryTab.QUEUE) {
                                                if (effectiveQueueSongs.size > queueSongs.size) {
                                                    onPlayLibraryQueue(effectiveQueueSongs, originalIndex)
                                                } else {
                                                    onQueueSongClick(song, originalIndex)
                                                }
                                            } else {
                                                val sourceList = activeSongList ?: return@MiddleSongRow
                                                onPlayLibraryQueue(sourceList, originalIndex)
                                            }
                                        },
                                    )
                                }
                            }
                        }
                    } else {
                        LazyColumn(
                            state = songListState,
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            itemsIndexed(
                                items = songsToRender,
                                key = { _, (originalIndex, song) ->
                                    "${song.queueIdentity()}_$originalIndex"
                                },
                            ) { _, (originalIndex, song) ->
                                val isPlayingSong = if (drillDownTarget == null && selectedTab == MiddleLibraryTab.QUEUE && effectiveQueueCurrentIndex >= 0) {
                                    originalIndex == effectiveQueueCurrentIndex
                                } else {
                                    currentQueueIdentity != null && (
                                        song.queueIdentity() == currentQueueIdentity ||
                                            (currentSong != null && currentSong.path.isNotBlank() && song.path == currentSong.path)
                                        )
                                }
                                MiddleSongRow(
                                    index = originalIndex + 1,
                                    song = song,
                                    isCurrent = isPlayingSong,
                                    showCover = showCovers,
                                    wideCardStyle = false,
                                    primaryTextColor = primaryTextColor,
                                    secondaryTextColor = secondaryTextColor,
                                    currentHighlightColor = resolvedCurrentHighlightColor,
                                    spectrumColor = resolvedCurrentSpectrumColor,
                                    showSpectrum = showSpectrum,
                                    isPlaying = isPlaying,
                                    audioSpectrum = audioSpectrum,
                                    audioSpectrumState = audioSpectrumState,
                                    onClick = {
                                        if (drillDownTarget == null && selectedTab == MiddleLibraryTab.QUEUE) {
                                            if (effectiveQueueSongs.size > queueSongs.size) {
                                                onPlayLibraryQueue(effectiveQueueSongs, originalIndex)
                                            } else {
                                                onQueueSongClick(song, originalIndex)
                                            }
                                        } else {
                                            val sourceList = activeSongList ?: return@MiddleSongRow
                                            onPlayLibraryQueue(sourceList, originalIndex)
                                        }
                                    },
                                )
                            }
                        }
                    }
                }

                selectedTab == MiddleLibraryTab.PLAYLISTS -> {
                    val favTitle = stringResource(R.string.player_middle_favorites)
                    val disTitle = stringResource(R.string.player_middle_disliked)
                    val visibleLocalPlaylists = remember(userPlaylists, trimmedQuery, favTitle, disTitle) {
                        userPlaylists.filter { pl ->
                            if ((pl.id == FAVORITES_PLAYLIST_ID || pl.id == DISLIKED_PLAYLIST_ID) && pl.songs.isEmpty()) {
                                return@filter false
                            }
                            if (trimmedQuery.isBlank()) return@filter true
                            val displayName = when (pl.id) {
                                FAVORITES_PLAYLIST_ID -> favTitle
                                DISLIKED_PLAYLIST_ID -> disTitle
                                else -> pl.name
                            }
                            displayName.contains(trimmedQuery, ignoreCase = true)
                        }
                    }
                    val visibleOnlinePlaylists = remember(onlineFavorites, trimmedQuery) {
                        if (trimmedQuery.isBlank()) {
                            onlineFavorites
                        } else {
                            onlineFavorites.filter {
                                val platformName = OnlinePlatform.fromId(it.platform)?.displayName.orEmpty()
                                it.title.contains(trimmedQuery, ignoreCase = true) ||
                                    it.platform.contains(trimmedQuery, ignoreCase = true) ||
                                    platformName.contains(trimmedQuery, ignoreCase = true)
                            }
                        }
                    }
                    val groupedOnlinePlaylists = remember(visibleOnlinePlaylists) {
                        val buckets = linkedMapOf<String, Pair<String, MutableList<OnlinePlaylistFavoriteEntity>>>()
                        OnlinePlatform.entries.forEach { platform ->
                            buckets[platform.id] = platform.displayName to mutableListOf()
                        }
                        visibleOnlinePlaylists.forEach { entity ->
                            val matched = OnlinePlatform.fromId(entity.platform)
                            val key = matched?.id ?: entity.platform.trim().lowercase().ifEmpty { "other" }
                            val label = matched?.displayName ?: entity.platform.ifBlank { "Online" }
                            val bucket = buckets.getOrPut(key) { label to mutableListOf() }
                            bucket.second.add(entity)
                        }
                        buckets.entries
                            .filter { it.value.second.isNotEmpty() }
                            .map { (platformKey, pair) -> Triple(platformKey, pair.first, pair.second.toList()) }
                    }

                    if (visibleLocalPlaylists.isEmpty() && visibleOnlinePlaylists.isEmpty()) {
                        MiddleEmptyPlaceholder(
                            primaryTextColor = primaryTextColor,
                            secondaryTextColor = secondaryTextColor,
                        )
                    } else if (wideMode) {
                        LazyVerticalGrid(
                            columns = GridCells.Adaptive(minSize = 148.dp),
                            state = categoryGridState,
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            if (categorizePlaylists && visibleLocalPlaylists.isNotEmpty()) {
                                item(
                                    key = "wide_header_local_pl",
                                    span = { GridItemSpan(maxLineSpan) },
                                ) {
                                    MiddlePlaylistSectionHeader(
                                        title = stringResource(R.string.player_middle_section_local_playlists),
                                        count = visibleLocalPlaylists.size,
                                        primaryTextColor = primaryTextColor,
                                        secondaryTextColor = secondaryTextColor,
                                    )
                                }
                            }

                            gridItemsIndexed(
                                items = visibleLocalPlaylists,
                                key = { _, pl -> "wide_local_pl_${pl.id}" },
                            ) { _, pl ->
                                val title = when (pl.id) {
                                    FAVORITES_PLAYLIST_ID -> favTitle
                                    DISLIKED_PLAYLIST_ID -> disTitle
                                    else -> pl.name
                                }
                                val coverKey = remember(pl, allLibrarySongs) {
                                    pl.coverUrl?.takeIf { it.isNotBlank() }
                                        ?: pl.songs.firstOrNull()?.let { first ->
                                            first.albumArtPath.ifBlank {
                                                allLibrarySongs.firstOrNull { it.id == first.id || it.path == first.path }?.coverKey.orEmpty()
                                            }
                                        }.orEmpty()
                                }
                                MiddleWideMediaGridCard(
                                    title = title,
                                    subtitle = stringResource(R.string.player_middle_song_count, pl.songs.size),
                                    badgeText = null,
                                    topTagText = null,
                                    coverKey = coverKey,
                                    showCover = showCovers,
                                    fallbackIcon = MiuixIcons.Regular.ListView,
                                    primaryTextColor = primaryTextColor,
                                    secondaryTextColor = secondaryTextColor,
                                    onPlayAll = if (pl.songs.isNotEmpty()) {
                                        {
                                            val resolved = playlistStore.resolveOrderedPlaylistSongs(pl, allLibrarySongs)
                                            if (resolved.isNotEmpty()) onPlayLibraryQueue(resolved, 0)
                                        }
                                    } else {
                                        null
                                    },
                                    onAddToQueue = if (pl.songs.isNotEmpty() && onAppendLibraryQueue != null) {
                                        {
                                            val resolved = playlistStore.resolveOrderedPlaylistSongs(pl, allLibrarySongs)
                                            if (resolved.isNotEmpty()) onAppendLibraryQueue.invoke(resolved)
                                        }
                                    } else {
                                        null
                                    },
                                    onClick = {
                                        drillDownTarget = MiddleDrillDownTarget.LocalPlaylist(
                                            playlistId = pl.id,
                                            title = title,
                                        )
                                    },
                                )
                            }

                            if (categorizePlaylists) {
                                groupedOnlinePlaylists.forEachIndexed { groupIndex, (platformKey, platformTitle, groupItems) ->
                                    item(
                                        key = "wide_header_online_pl_$platformKey",
                                        span = { GridItemSpan(maxLineSpan) },
                                    ) {
                                        MiddlePlaylistSectionHeader(
                                            title = platformTitle,
                                            count = groupItems.size,
                                            primaryTextColor = primaryTextColor,
                                            secondaryTextColor = secondaryTextColor,
                                            topPadding = if (visibleLocalPlaylists.isNotEmpty() || groupIndex > 0) 6.dp else 0.dp,
                                        )
                                    }

                                    gridItemsIndexed(
                                        items = groupItems,
                                        key = { _, item -> "wide_online_pl_${item.playlistKey}" },
                                    ) { _, item ->
                                        val isCardBusy = busyCardKey == "play_${item.playlistKey}" ||
                                            busyCardKey == "queue_${item.playlistKey}"
                                        val onlineSubtitle = buildString {
                                            append(stringResource(R.string.player_middle_online_tag, platformTitle))
                                            if (item.trackCount > 0) {
                                                append(" · ")
                                                append(stringResource(R.string.player_middle_song_count, item.trackCount))
                                            }
                                        }
                                        MiddleWideMediaGridCard(
                                            title = item.title,
                                            subtitle = onlineSubtitle,
                                            badgeText = null,
                                            topTagText = null,
                                            coverKey = item.coverUrl,
                                            showCover = showCovers,
                                            fallbackIcon = MiuixIcons.Regular.ListView,
                                            primaryTextColor = primaryTextColor,
                                            secondaryTextColor = secondaryTextColor,
                                            isActionBusy = isCardBusy,
                                            onPlayAll = { playOnlineFavoritePlaylist(item) },
                                            onAddToQueue = { appendOnlineFavoritePlaylistToQueue(item) },
                                            onClick = {
                                                drillDownTarget = MiddleDrillDownTarget.OnlinePlaylist(
                                                    entity = item,
                                                    title = item.title,
                                                )
                                            },
                                        )
                                    }
                                }
                            } else {
                                gridItemsIndexed(
                                    items = visibleOnlinePlaylists,
                                    key = { _, item -> "wide_online_pl_${item.playlistKey}" },
                                ) { _, item ->
                                    val platformLabel = OnlinePlatform.fromId(item.platform)?.displayName ?: item.platform
                                    val isCardBusy = busyCardKey == "play_${item.playlistKey}" ||
                                        busyCardKey == "queue_${item.playlistKey}"
                                    val onlineSubtitle = buildString {
                                        append(stringResource(R.string.player_middle_online_tag, platformLabel))
                                        if (item.trackCount > 0) {
                                            append(" · ")
                                            append(stringResource(R.string.player_middle_song_count, item.trackCount))
                                        }
                                    }
                                    MiddleWideMediaGridCard(
                                        title = item.title,
                                        subtitle = onlineSubtitle,
                                        badgeText = null,
                                        topTagText = null,
                                        coverKey = item.coverUrl,
                                        showCover = showCovers,
                                        fallbackIcon = MiuixIcons.Regular.ListView,
                                        primaryTextColor = primaryTextColor,
                                        secondaryTextColor = secondaryTextColor,
                                        isActionBusy = isCardBusy,
                                        onPlayAll = { playOnlineFavoritePlaylist(item) },
                                        onAddToQueue = { appendOnlineFavoritePlaylistToQueue(item) },
                                        onClick = {
                                            drillDownTarget = MiddleDrillDownTarget.OnlinePlaylist(
                                                entity = item,
                                                title = item.title,
                                            )
                                        },
                                    )
                                }
                            }
                        }
                    } else {
                        LazyColumn(
                            state = categoryListState,
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            if (categorizePlaylists && visibleLocalPlaylists.isNotEmpty()) {
                                item(key = "header_local_pl") {
                                    MiddlePlaylistSectionHeader(
                                        title = stringResource(R.string.player_middle_section_local_playlists),
                                        count = visibleLocalPlaylists.size,
                                        primaryTextColor = primaryTextColor,
                                        secondaryTextColor = secondaryTextColor,
                                    )
                                }
                            }

                            itemsIndexed(
                                items = visibleLocalPlaylists,
                                key = { _, pl -> "local_pl_${pl.id}" },
                            ) { _, pl ->
                                val title = when (pl.id) {
                                    FAVORITES_PLAYLIST_ID -> favTitle
                                    DISLIKED_PLAYLIST_ID -> disTitle
                                    else -> pl.name
                                }
                                val coverKey = remember(pl, allLibrarySongs) {
                                    pl.coverUrl?.takeIf { it.isNotBlank() }
                                        ?: pl.songs.firstOrNull()?.let { first ->
                                            first.albumArtPath.ifBlank {
                                                allLibrarySongs.firstOrNull { it.id == first.id || it.path == first.path }?.coverKey.orEmpty()
                                            }
                                        }.orEmpty()
                                }
                                MiddleCategoryRow(
                                    title = title,
                                    subtitle = stringResource(R.string.player_middle_song_count, pl.songs.size),
                                    coverKey = coverKey,
                                    showCover = showCovers,
                                    fallbackIcon = MiuixIcons.Regular.ListView,
                                    primaryTextColor = primaryTextColor,
                                    secondaryTextColor = secondaryTextColor,
                                    onClick = {
                                        drillDownTarget = MiddleDrillDownTarget.LocalPlaylist(
                                            playlistId = pl.id,
                                            title = title,
                                        )
                                    },
                                )
                            }

                            if (categorizePlaylists) {
                                groupedOnlinePlaylists.forEachIndexed { groupIndex, (platformKey, platformTitle, groupItems) ->
                                    item(key = "header_online_pl_$platformKey") {
                                        MiddlePlaylistSectionHeader(
                                            title = platformTitle,
                                            count = groupItems.size,
                                            primaryTextColor = primaryTextColor,
                                            secondaryTextColor = secondaryTextColor,
                                            topPadding = if (visibleLocalPlaylists.isNotEmpty() || groupIndex > 0) 8.dp else 0.dp,
                                        )
                                    }

                                    itemsIndexed(
                                        items = groupItems,
                                        key = { _, item -> "online_pl_${item.playlistKey}" },
                                    ) { _, item ->
                                        val sub = buildString {
                                            append(stringResource(R.string.player_middle_online_tag, platformTitle))
                                            if (item.trackCount > 0) {
                                                append(" · ")
                                                append(stringResource(R.string.player_middle_song_count, item.trackCount))
                                            }
                                        }
                                        MiddleCategoryRow(
                                            title = item.title,
                                            subtitle = sub,
                                            coverKey = item.coverUrl,
                                            showCover = showCovers,
                                            fallbackIcon = MiuixIcons.Regular.ListView,
                                            primaryTextColor = primaryTextColor,
                                            secondaryTextColor = secondaryTextColor,
                                            onClick = {
                                                drillDownTarget = MiddleDrillDownTarget.OnlinePlaylist(
                                                    entity = item,
                                                    title = item.title,
                                                )
                                            },
                                        )
                                    }
                                }
                            } else {
                                itemsIndexed(
                                    items = visibleOnlinePlaylists,
                                    key = { _, item -> "online_pl_${item.playlistKey}" },
                                ) { _, item ->
                                    val platformLabel = OnlinePlatform.fromId(item.platform)?.displayName ?: item.platform
                                    val sub = buildString {
                                        append(stringResource(R.string.player_middle_online_tag, platformLabel))
                                        if (item.trackCount > 0) {
                                            append(" · ")
                                            append(stringResource(R.string.player_middle_song_count, item.trackCount))
                                        }
                                    }
                                    MiddleCategoryRow(
                                        title = item.title,
                                        subtitle = sub,
                                        coverKey = item.coverUrl,
                                        showCover = showCovers,
                                        fallbackIcon = MiuixIcons.Regular.ListView,
                                        primaryTextColor = primaryTextColor,
                                        secondaryTextColor = secondaryTextColor,
                                        onClick = {
                                            drillDownTarget = MiddleDrillDownTarget.OnlinePlaylist(
                                                entity = item,
                                                title = item.title,
                                            )
                                        },
                                    )
                                }
                            }
                        }
                    }
                }

                selectedTab == MiddleLibraryTab.FOLDERS -> {
                    val visibleFolders = remember(folders, trimmedQuery) {
                        if (trimmedQuery.isBlank()) {
                            folders
                        } else {
                            folders.filter {
                                it.name.contains(trimmedQuery, ignoreCase = true) ||
                                    it.path.contains(trimmedQuery, ignoreCase = true)
                            }
                        }
                    }
                    if (visibleFolders.isEmpty()) {
                        MiddleEmptyPlaceholder(
                            primaryTextColor = primaryTextColor,
                            secondaryTextColor = secondaryTextColor,
                        )
                    } else if (wideMode) {
                        LazyVerticalGrid(
                            columns = GridCells.Fixed(2),
                            state = categoryGridState,
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            gridItemsIndexed(
                                items = visibleFolders,
                                key = { _, folder -> "wide_folder_${folder.path}" },
                            ) { _, folder ->
                                MiddleWideFolderGridCard(
                                    title = folder.name.ifBlank { folder.path },
                                    countText = stringResource(R.string.player_middle_song_count, folder.songCount),
                                    pathText = folder.path,
                                    primaryTextColor = primaryTextColor,
                                    secondaryTextColor = secondaryTextColor,
                                    onClick = {
                                        drillDownTarget = MiddleDrillDownTarget.FolderTarget(
                                            folderPath = folder.path,
                                            title = folder.name.ifBlank { folder.path },
                                        )
                                    },
                                )
                            }
                        }
                    } else {
                        LazyColumn(
                            state = categoryListState,
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            itemsIndexed(
                                items = visibleFolders,
                                key = { _, folder -> "folder_${folder.path}" },
                            ) { _, folder ->
                                MiddleCategoryRow(
                                    title = folder.name.ifBlank { folder.path },
                                    subtitle = "${stringResource(R.string.player_middle_song_count, folder.songCount)} · ${folder.path}",
                                    coverKey = "",
                                    showCover = false,
                                    fallbackIcon = MiuixIcons.Regular.ListView,
                                    primaryTextColor = primaryTextColor,
                                    secondaryTextColor = secondaryTextColor,
                                    onClick = {
                                        drillDownTarget = MiddleDrillDownTarget.FolderTarget(
                                            folderPath = folder.path,
                                            title = folder.name.ifBlank { folder.path },
                                        )
                                    },
                                )
                            }
                        }
                    }
                }

                selectedTab == MiddleLibraryTab.ARTISTS -> {
                    val visibleArtists = remember(artists, trimmedQuery) {
                        if (trimmedQuery.isBlank()) {
                            artists
                        } else {
                            artists.filter { it.name.contains(trimmedQuery, ignoreCase = true) }
                        }
                    }
                    if (visibleArtists.isEmpty()) {
                        MiddleEmptyPlaceholder(
                            primaryTextColor = primaryTextColor,
                            secondaryTextColor = secondaryTextColor,
                        )
                    } else if (wideMode) {
                        LazyVerticalGrid(
                            columns = GridCells.Adaptive(minSize = 122.dp),
                            state = categoryGridState,
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            gridItemsIndexed(
                                items = visibleArtists,
                                key = { _, artist -> "wide_artist_${artist.name}" },
                            ) { _, artist ->
                                MiddleWideArtistGridCard(
                                    name = artist.name,
                                    subtitle = stringResource(R.string.player_middle_song_count, artist.songCount),
                                    coverKey = artist.coverPath,
                                    showCover = showCovers,
                                    primaryTextColor = primaryTextColor,
                                    secondaryTextColor = secondaryTextColor,
                                    onClick = {
                                        drillDownTarget = MiddleDrillDownTarget.ArtistTarget(
                                            artistName = artist.name,
                                            title = artist.name,
                                        )
                                    },
                                )
                            }
                        }
                    } else {
                        LazyColumn(
                            state = categoryListState,
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            itemsIndexed(
                                items = visibleArtists,
                                key = { _, artist -> "artist_${artist.name}" },
                            ) { _, artist ->
                                MiddleCategoryRow(
                                    title = artist.name,
                                    subtitle = stringResource(R.string.player_middle_song_count, artist.songCount),
                                    coverKey = artist.coverPath,
                                    showCover = showCovers,
                                    fallbackIcon = Icons.Rounded.Person,
                                    primaryTextColor = primaryTextColor,
                                    secondaryTextColor = secondaryTextColor,
                                    onClick = {
                                        drillDownTarget = MiddleDrillDownTarget.ArtistTarget(
                                            artistName = artist.name,
                                            title = artist.name,
                                        )
                                    },
                                )
                            }
                        }
                    }
                }

                selectedTab == MiddleLibraryTab.ALBUMS -> {
                    val visibleAlbums = remember(albums, trimmedQuery) {
                        if (trimmedQuery.isBlank()) {
                            albums
                        } else {
                            albums.filter {
                                it.name.contains(trimmedQuery, ignoreCase = true) ||
                                    it.artist.contains(trimmedQuery, ignoreCase = true)
                            }
                        }
                    }
                    if (visibleAlbums.isEmpty()) {
                        MiddleEmptyPlaceholder(
                            primaryTextColor = primaryTextColor,
                            secondaryTextColor = secondaryTextColor,
                        )
                    } else if (wideMode) {
                        LazyVerticalGrid(
                            columns = GridCells.Adaptive(minSize = 148.dp),
                            state = categoryGridState,
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            gridItemsIndexed(
                                items = visibleAlbums,
                                key = { _, album -> "wide_album_${album.name}_${album.artist}" },
                            ) { _, album ->
                                MiddleWideMediaGridCard(
                                    title = album.name,
                                    subtitle = album.artist.ifBlank { stringResource(R.string.common_unknown_artist) },
                                    badgeText = stringResource(R.string.player_middle_song_count, album.songCount),
                                    topTagText = null,
                                    coverKey = album.coverPath,
                                    showCover = showCovers,
                                    fallbackIcon = MiuixIcons.Regular.ListView,
                                    primaryTextColor = primaryTextColor,
                                    secondaryTextColor = secondaryTextColor,
                                    onPlayAll = {
                                        val albumSongs = allLibrarySongs.filter { it.album == album.name }
                                            .ifEmpty { MusicRepository.getSongsByAlbum(album.name) }
                                        if (albumSongs.isNotEmpty()) onPlayLibraryQueue(albumSongs, 0)
                                    },
                                    onAddToQueue = if (onAppendLibraryQueue != null) {
                                        {
                                            val albumSongs = allLibrarySongs.filter { it.album == album.name }
                                                .ifEmpty { MusicRepository.getSongsByAlbum(album.name) }
                                            if (albumSongs.isNotEmpty()) onAppendLibraryQueue.invoke(albumSongs)
                                        }
                                    } else {
                                        null
                                    },
                                    onClick = {
                                        drillDownTarget = MiddleDrillDownTarget.AlbumTarget(
                                            albumName = album.name,
                                            title = album.name,
                                        )
                                    },
                                )
                            }
                        }
                    } else {
                        LazyColumn(
                            state = categoryListState,
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            itemsIndexed(
                                items = visibleAlbums,
                                key = { _, album -> "album_${album.name}_${album.artist}" },
                            ) { _, album ->
                                val sub = buildString {
                                    if (album.artist.isNotBlank()) {
                                        append(album.artist)
                                        append(" · ")
                                    }
                                    append(stringResource(R.string.player_middle_song_count, album.songCount))
                                }
                                MiddleCategoryRow(
                                    title = album.name,
                                    subtitle = sub,
                                    coverKey = album.coverPath,
                                    showCover = showCovers,
                                    fallbackIcon = MiuixIcons.Regular.ListView,
                                    primaryTextColor = primaryTextColor,
                                    secondaryTextColor = secondaryTextColor,
                                    onClick = {
                                        drillDownTarget = MiddleDrillDownTarget.AlbumTarget(
                                            albumName = album.name,
                                            title = album.name,
                                        )
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MiddleHeaderActions(
    searchVisible: Boolean,
    showSearchToggle: Boolean,
    onToggleSearch: () -> Unit,
    canLocateCurrent: Boolean,
    onLocateCurrent: () -> Unit,
    showCovers: Boolean,
    onToggleShowCovers: () -> Unit,
    showSpectrum: Boolean = false,
    onToggleShowSpectrum: () -> Unit = {},
    wideMode: Boolean,
    onToggleWideMode: () -> Unit,
    primaryTextColor: Color,
    secondaryTextColor: Color,
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (canLocateCurrent) {
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onLocateCurrent),
                contentAlignment = Alignment.Center,
            ) {
                Image(
                    painter = painterResource(R.drawable.ic_now_playing_locator),
                    contentDescription = stringResource(R.string.player_middle_locate_current),
                    colorFilter = ColorFilter.tint(secondaryTextColor.copy(alpha = 0.85f)),
                    modifier = Modifier.size(16.dp),
                )
            }
        }
        if (showSearchToggle) {
            MiddleActionIconButton(
                icon = Icons.Rounded.Search,
                contentDescription = stringResource(R.string.library_action_search),
                active = searchVisible,
                primaryTextColor = primaryTextColor,
                secondaryTextColor = secondaryTextColor,
                onClick = onToggleSearch,
            )
        }
        Box(
            modifier = Modifier
                .size(28.dp)
                .clip(CircleShape)
                .background(
                    if (showSpectrum) primaryTextColor.copy(alpha = 0.14f)
                    else Color.Transparent
                )
                .clickable(onClick = onToggleShowSpectrum),
            contentAlignment = Alignment.Center,
        ) {
            Image(
                painter = painterResource(R.drawable.ic_equalizer_bars),
                contentDescription = stringResource(R.string.player_middle_toggle_spectrum),
                colorFilter = ColorFilter.tint(
                    if (showSpectrum) primaryTextColor else secondaryTextColor.copy(alpha = 0.78f)
                ),
                modifier = Modifier.size(15.dp),
            )
        }
        Box(
            modifier = Modifier
                .size(28.dp)
                .clip(CircleShape)
                .background(
                    if (showCovers) primaryTextColor.copy(alpha = 0.10f)
                    else Color.Transparent
                )
                .clickable(onClick = onToggleShowCovers),
            contentAlignment = Alignment.Center,
        ) {
            val iconTint = if (showCovers) primaryTextColor else secondaryTextColor.copy(alpha = 0.78f)
            Canvas(modifier = Modifier.size(14.dp)) {
                val stroke = 1.4.dp.toPx()
                drawRoundRect(
                    color = iconTint,
                    style = Stroke(width = stroke),
                    cornerRadius = CornerRadius(3.dp.toPx(), 3.dp.toPx()),
                )
                if (showCovers) {
                    drawCircle(
                        color = iconTint,
                        radius = size.minDimension * 0.16f,
                        center = Offset(size.width * 0.36f, size.height * 0.36f),
                    )
                    drawLine(
                        color = iconTint,
                        start = Offset(size.width * 0.20f, size.height * 0.78f),
                        end = Offset(size.width * 0.52f, size.height * 0.50f),
                        strokeWidth = stroke,
                    )
                    drawLine(
                        color = iconTint,
                        start = Offset(size.width * 0.52f, size.height * 0.50f),
                        end = Offset(size.width * 0.82f, size.height * 0.78f),
                        strokeWidth = stroke,
                    )
                } else {
                    drawLine(
                        color = iconTint,
                        start = Offset(size.width * 0.18f, size.height * 0.18f),
                        end = Offset(size.width * 0.82f, size.height * 0.82f),
                        strokeWidth = stroke,
                    )
                }
            }
        }
        // 中栏扩展/恢复按钮：点击后隐藏右侧歌词栏，中栏占据两栏宽屏空间
        Box(
            modifier = Modifier
                .size(28.dp)
                .clip(CircleShape)
                .background(
                    if (wideMode) primaryTextColor.copy(alpha = 0.14f)
                    else Color.Transparent
                )
                .clickable(onClick = onToggleWideMode),
            contentAlignment = Alignment.Center,
        ) {
            val tint = if (wideMode) primaryTextColor else secondaryTextColor.copy(alpha = 0.85f)
            Canvas(modifier = Modifier.size(14.dp)) {
                val stroke = 1.5.dp.toPx()
                val w = size.width
                val h = size.height
                if (!wideMode) {
                    // 向外双箭头（扩展占据两栏）
                    drawLine(tint, Offset(w * 0.58f, h * 0.12f), Offset(w * 0.88f, h * 0.12f), stroke)
                    drawLine(tint, Offset(w * 0.88f, h * 0.12f), Offset(w * 0.88f, h * 0.42f), stroke)
                    drawLine(tint, Offset(w * 0.88f, h * 0.12f), Offset(w * 0.56f, h * 0.44f), stroke)

                    drawLine(tint, Offset(w * 0.42f, h * 0.88f), Offset(w * 0.12f, h * 0.88f), stroke)
                    drawLine(tint, Offset(w * 0.12f, h * 0.88f), Offset(w * 0.12f, h * 0.58f), stroke)
                    drawLine(tint, Offset(w * 0.12f, h * 0.88f), Offset(w * 0.44f, h * 0.56f), stroke)
                } else {
                    // 向内双箭头（恢复三栏并显示歌词）
                    drawLine(tint, Offset(w * 0.56f, h * 0.18f), Offset(w * 0.56f, h * 0.44f), stroke)
                    drawLine(tint, Offset(w * 0.56f, h * 0.44f), Offset(w * 0.82f, h * 0.44f), stroke)
                    drawLine(tint, Offset(w * 0.88f, h * 0.12f), Offset(w * 0.56f, h * 0.44f), stroke)

                    drawLine(tint, Offset(w * 0.44f, h * 0.82f), Offset(w * 0.44f, h * 0.56f), stroke)
                    drawLine(tint, Offset(w * 0.44f, h * 0.56f), Offset(w * 0.18f, h * 0.56f), stroke)
                    drawLine(tint, Offset(w * 0.12f, h * 0.88f), Offset(w * 0.44f, h * 0.56f), stroke)
                }
            }
        }
    }
}

@Composable
private fun MiddlePlaylistCategorizeChip(
    active: Boolean,
    primaryTextColor: Color,
    secondaryTextColor: Color,
    onClick: () -> Unit,
) {
    val fontFamily = appFontFamily()
    Row(
        modifier = Modifier
            .height(28.dp)
            .clip(RoundedCornerShape(999.dp))
            .background(
                if (active) primaryTextColor.copy(alpha = 0.14f)
                else primaryTextColor.copy(alpha = 0.06f),
            )
            .border(
                width = 0.5.dp,
                color = if (active) primaryTextColor.copy(alpha = 0.24f) else primaryTextColor.copy(alpha = 0.10f),
                shape = RoundedCornerShape(999.dp),
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Box(
            modifier = Modifier
                .size(6.dp)
                .clip(CircleShape)
                .background(
                    if (active) primaryTextColor else secondaryTextColor.copy(alpha = 0.45f),
                ),
        )
        Text(
            text = stringResource(R.string.player_middle_playlists_categorize),
            color = if (active) primaryTextColor else secondaryTextColor.copy(alpha = 0.85f),
            fontSize = 11.5.sp,
            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
            fontFamily = fontFamily,
            maxLines = 1,
        )
    }
}

@Composable
private fun MiddlePlaylistSectionHeader(
    title: String,
    count: Int,
    primaryTextColor: Color,
    secondaryTextColor: Color,
    topPadding: androidx.compose.ui.unit.Dp = 0.dp,
) {
    val fontFamily = appFontFamily()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 4.dp, end = 4.dp, top = topPadding, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(
            modifier = Modifier
                .width(3.dp)
                .height(12.dp)
                .clip(RoundedCornerShape(999.dp))
                .background(primaryTextColor.copy(alpha = 0.72f)),
        )
        Text(
            text = title,
            color = primaryTextColor.copy(alpha = 0.92f),
            fontSize = 12.5.sp,
            fontWeight = FontWeight.SemiBold,
            fontFamily = fontFamily,
            maxLines = 1,
        )
        Text(
            text = "$count",
            color = secondaryTextColor.copy(alpha = 0.8f),
            fontSize = 11.sp,
            fontFamily = fontFamily,
            maxLines = 1,
            modifier = Modifier
                .clip(RoundedCornerShape(999.dp))
                .background(primaryTextColor.copy(alpha = 0.08f))
                .padding(horizontal = 6.dp, vertical = 1.dp),
        )
    }
}

@Composable
private fun MiddleInlineCompactSearch(
    query: String,
    onQueryChange: (String) -> Unit,
    primaryTextColor: Color,
    secondaryTextColor: Color,
    modifier: Modifier = Modifier,
) {
    val fontFamily = appFontFamily()
    Row(
        modifier = modifier
            .height(30.dp)
            .clip(RoundedCornerShape(999.dp))
            .background(primaryTextColor.copy(alpha = 0.07f))
            .border(0.5.dp, primaryTextColor.copy(alpha = 0.10f), RoundedCornerShape(999.dp))
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Rounded.Search,
            contentDescription = null,
            tint = secondaryTextColor.copy(alpha = 0.78f),
            modifier = Modifier.size(14.dp),
        )
        Spacer(modifier = Modifier.width(5.dp))
        Box(modifier = Modifier.weight(1f)) {
            if (query.isEmpty()) {
                Text(
                    text = stringResource(R.string.player_middle_search_hint),
                    color = secondaryTextColor.copy(alpha = 0.6f),
                    fontSize = 11.5.sp,
                    fontFamily = fontFamily,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            BasicTextField(
                value = query,
                onValueChange = onQueryChange,
                singleLine = true,
                textStyle = TextStyle(
                    color = primaryTextColor,
                    fontSize = 11.5.sp,
                    fontFamily = fontFamily,
                ),
                cursorBrush = SolidColor(primaryTextColor),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (query.isNotEmpty()) {
            Icon(
                imageVector = Icons.Rounded.Close,
                contentDescription = null,
                tint = secondaryTextColor,
                modifier = Modifier
                    .size(14.dp)
                    .clip(CircleShape)
                    .clickable { onQueryChange("") },
            )
        }
    }
}

@Composable
private fun MiddleWideMediaGridCard(
    title: String,
    subtitle: String,
    badgeText: String?,
    topTagText: String?,
    coverKey: String,
    showCover: Boolean,
    fallbackIcon: androidx.compose.ui.graphics.vector.ImageVector,
    primaryTextColor: Color,
    secondaryTextColor: Color,
    isActionBusy: Boolean = false,
    onPlayAll: (() -> Unit)? = null,
    onAddToQueue: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    val fontFamily = appFontFamily()
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(primaryTextColor.copy(alpha = 0.055f))
            .border(0.6.dp, primaryTextColor.copy(alpha = 0.08f), RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
            .padding(8.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .clip(RoundedCornerShape(12.dp))
                .background(primaryTextColor.copy(alpha = 0.07f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = fallbackIcon,
                contentDescription = null,
                tint = secondaryTextColor.copy(alpha = 0.55f),
                modifier = Modifier.size(30.dp),
            )
            if (showCover && coverKey.isNotBlank()) {
                BitmapImage(
                    key = coverKey,
                    contentDescription = title,
                    contentScale = ContentScale.Crop,
                    targetWidth = 256,
                    targetHeight = 256,
                    surface = ArtworkSurface.List,
                    fadeInMillis = 0,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            if (!topTagText.isNullOrBlank()) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(6.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(Color.Black.copy(alpha = 0.52f))
                        .padding(horizontal = 7.dp, vertical = 2.dp),
                ) {
                    Text(
                        text = topTagText,
                        color = Color.White,
                        fontSize = 9.5.sp,
                        fontWeight = FontWeight.Medium,
                        fontFamily = fontFamily,
                        maxLines = 1,
                    )
                }
            }
            if (!badgeText.isNullOrBlank()) {
                Box(
                    modifier = Modifier
                        .align(if (onPlayAll != null || onAddToQueue != null) Alignment.TopEnd else Alignment.BottomEnd)
                        .padding(6.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(Color.Black.copy(alpha = 0.52f))
                        .padding(horizontal = 7.dp, vertical = 2.dp),
                ) {
                    Text(
                        text = badgeText,
                        color = Color.White,
                        fontSize = 9.5.sp,
                        fontWeight = FontWeight.Medium,
                        fontFamily = fontFamily,
                        maxLines = 1,
                    )
                }
            }
            if (onPlayAll != null || onAddToQueue != null) {
                Row(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(6.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (isActionBusy) {
                        Box(
                            modifier = Modifier
                                .size(30.dp)
                                .clip(CircleShape)
                                .background(Color.Black.copy(alpha = 0.58f))
                                .border(0.6.dp, Color.White.copy(alpha = 0.24f), CircleShape),
                            contentAlignment = Alignment.Center,
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(14.dp),
                                strokeWidth = 1.8.dp,
                                color = Color.White,
                            )
                        }
                    } else {
                        if (onAddToQueue != null) {
                            Box(
                                modifier = Modifier
                                    .size(30.dp)
                                    .clip(CircleShape)
                                    .background(Color.Black.copy(alpha = 0.56f))
                                    .border(0.6.dp, Color.White.copy(alpha = 0.24f), CircleShape)
                                    .clickable(onClick = onAddToQueue),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = MiuixIcons.Regular.Playlist,
                                    contentDescription = stringResource(R.string.player_middle_add_to_queue),
                                    tint = Color.White,
                                    modifier = Modifier.size(15.dp),
                                )
                            }
                        }
                        if (onPlayAll != null) {
                            Box(
                                modifier = Modifier
                                    .size(30.dp)
                                    .clip(CircleShape)
                                    .background(Color.Black.copy(alpha = 0.62f))
                                    .border(0.7.dp, Color.White.copy(alpha = 0.28f), CircleShape)
                                    .clickable(onClick = onPlayAll),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_play),
                                    contentDescription = stringResource(R.string.player_middle_play_all),
                                    tint = Color.White,
                                    modifier = Modifier.size(14.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
        Spacer(modifier = Modifier.height(7.dp))
        Text(
            text = title,
            color = primaryTextColor,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            fontFamily = fontFamily,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (subtitle.isNotBlank()) {
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = subtitle,
                color = secondaryTextColor.copy(alpha = 0.85f),
                fontSize = 10.5.sp,
                fontFamily = fontFamily,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun MiddleWideArtistGridCard(
    name: String,
    subtitle: String,
    coverKey: String,
    showCover: Boolean,
    primaryTextColor: Color,
    secondaryTextColor: Color,
    onClick: () -> Unit,
) {
    val fontFamily = appFontFamily()
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(primaryTextColor.copy(alpha = 0.055f))
            .border(0.6.dp, primaryTextColor.copy(alpha = 0.08f), RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .size(68.dp)
                .clip(CircleShape)
                .background(primaryTextColor.copy(alpha = 0.08f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.Person,
                contentDescription = null,
                tint = secondaryTextColor.copy(alpha = 0.65f),
                modifier = Modifier.size(28.dp),
            )
            if (showCover && coverKey.isNotBlank()) {
                BitmapImage(
                    key = coverKey,
                    contentDescription = name,
                    contentScale = ContentScale.Crop,
                    targetWidth = 192,
                    targetHeight = 192,
                    surface = ArtworkSurface.List,
                    fadeInMillis = 0,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = name,
            color = primaryTextColor,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            fontFamily = fontFamily,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = subtitle,
            color = secondaryTextColor.copy(alpha = 0.82f),
            fontSize = 10.5.sp,
            fontFamily = fontFamily,
            maxLines = 1,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun MiddleWideFolderGridCard(
    title: String,
    countText: String,
    pathText: String,
    primaryTextColor: Color,
    secondaryTextColor: Color,
    onClick: () -> Unit,
) {
    val fontFamily = appFontFamily()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(primaryTextColor.copy(alpha = 0.055f))
            .border(0.6.dp, primaryTextColor.copy(alpha = 0.08f), RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(primaryTextColor.copy(alpha = 0.08f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = MiuixIcons.Regular.ListView,
                contentDescription = null,
                tint = primaryTextColor.copy(alpha = 0.8f),
                modifier = Modifier.size(18.dp),
            )
        }
        Spacer(modifier = Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = title,
                    color = primaryTextColor,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.Medium,
                    fontFamily = fontFamily,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = countText,
                    color = secondaryTextColor.copy(alpha = 0.85f),
                    fontSize = 10.5.sp,
                    fontFamily = fontFamily,
                    maxLines = 1,
                )
            }
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = pathText,
                color = secondaryTextColor.copy(alpha = 0.72f),
                fontSize = 10.5.sp,
                fontFamily = fontFamily,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun MiddleActionIconButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    contentDescription: String,
    active: Boolean,
    primaryTextColor: Color,
    secondaryTextColor: Color,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(28.dp)
            .clip(CircleShape)
            .background(
                if (active) primaryTextColor.copy(alpha = 0.10f)
                else Color.Transparent
            )
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = if (active) primaryTextColor else secondaryTextColor.copy(alpha = 0.85f),
            modifier = Modifier.size(16.dp),
        )
    }
}

@Composable
private fun MiddleSongRow(
    index: Int,
    song: AudioFile,
    isCurrent: Boolean,
    showCover: Boolean,
    wideCardStyle: Boolean = false,
    primaryTextColor: Color,
    secondaryTextColor: Color,
    currentHighlightColor: Color? = null,
    spectrumColor: Color? = null,
    showSpectrum: Boolean = false,
    isPlaying: Boolean = false,
    audioSpectrum: FloatArray = FloatArray(0),
    audioSpectrumState: State<FloatArray>? = null,
    onClick: () -> Unit,
) {
    val fontFamily = appFontFamily()
    val unknownArtist = stringResource(R.string.common_unknown_artist)
    val rowBackground = when {
        isCurrent -> currentHighlightColor ?: primaryTextColor.copy(alpha = if (wideCardStyle) 0.13f else 0.09f)
        wideCardStyle -> primaryTextColor.copy(alpha = 0.045f)
        else -> Color.Transparent
    }
    val rowModifier = Modifier
        .fillMaxWidth()
        .clip(RoundedCornerShape(14.dp))
        .background(rowBackground)
        .let { base ->
            when {
                isCurrent -> {
                    val borderColor = currentHighlightColor?.toBrightCoverBorderColor()
                        ?: primaryTextColor.copy(alpha = 0.22f)
                    base.border(
                        width = 0.85.dp,
                        color = borderColor,
                        shape = RoundedCornerShape(14.dp),
                    )
                }
                wideCardStyle -> {
                    base.border(
                        width = 0.6.dp,
                        color = primaryTextColor.copy(alpha = 0.07f),
                        shape = RoundedCornerShape(14.dp),
                    )
                }
                else -> base
            }
        }
        .clickable(onClick = onClick)
        .padding(horizontal = 10.dp, vertical = if (showCover) 7.dp else 9.dp)
    Row(
        modifier = rowModifier,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // 序号或正在播放指示图标
        Box(
            modifier = Modifier.width(24.dp),
            contentAlignment = Alignment.Center,
        ) {
            if (isCurrent) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(currentHighlightColor?.copy(alpha = 1f) ?: primaryTextColor),
                )
            } else {
                Text(
                    text = index.toString(),
                    color = secondaryTextColor.copy(alpha = 0.68f),
                    fontSize = 11.sp,
                    fontFamily = fontFamily,
                    maxLines = 1,
                )
            }
        }

        Spacer(modifier = Modifier.width(4.dp))

        if (showCover) {
            val coverKey = remember(song.path, song.fileSize, song.dateModified, song.albumArtPath) {
                song.resolvePlaybackArtworkKey(song.albumArtPath).orEmpty()
            }
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(primaryTextColor.copy(alpha = 0.06f)),
                contentAlignment = Alignment.Center,
            ) {
                if (coverKey.isNotBlank()) {
                    BitmapImage(
                        key = coverKey,
                        contentDescription = song.displayName,
                        contentScale = ContentScale.Crop,
                        targetWidth = 128,
                        targetHeight = 128,
                        surface = ArtworkSurface.List,
                        fadeInMillis = 0,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
            Spacer(modifier = Modifier.width(10.dp))
        }

        if (isCurrent && showSpectrum) {
            MiddleRowSpectrumBars(
                audioSpectrum = audioSpectrum,
                audioSpectrumState = audioSpectrumState,
                isPlaying = isPlaying,
                accentColor = spectrumColor ?: currentHighlightColor?.copy(alpha = 1f) ?: primaryTextColor,
                modifier = Modifier
                    .weight(1f)
                    .height(if (showCover) 36.dp else 30.dp)
                    .padding(end = 6.dp),
            )
        } else {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = song.displayName,
                    color = primaryTextColor,
                    fontSize = 13.5.sp,
                    fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                    fontFamily = fontFamily,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val subtitle = buildString {
                    append(song.artist.ifBlank { unknownArtist })
                    if (song.album.isNotBlank()) {
                        append(" · ")
                        append(song.album)
                    }
                }
                Text(
                    text = subtitle,
                    color = if (isCurrent) primaryTextColor.copy(alpha = 0.76f) else secondaryTextColor,
                    fontSize = 11.sp,
                    fontFamily = fontFamily,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        if (song.duration > 0L) {
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = AudioUtils.formatDuration(song.duration),
                color = secondaryTextColor.copy(alpha = 0.72f),
                fontSize = 11.sp,
                fontFamily = fontFamily,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun MiddleCategoryRow(
    title: String,
    subtitle: String,
    coverKey: String,
    showCover: Boolean,
    fallbackIcon: androidx.compose.ui.graphics.vector.ImageVector,
    primaryTextColor: Color,
    secondaryTextColor: Color,
    onClick: () -> Unit,
) {
    val fontFamily = appFontFamily()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(primaryTextColor.copy(alpha = 0.06f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = fallbackIcon,
                contentDescription = null,
                tint = secondaryTextColor.copy(alpha = 0.7f),
                modifier = Modifier.size(18.dp),
            )
            if (showCover && coverKey.isNotBlank()) {
                BitmapImage(
                    key = coverKey,
                    contentDescription = title,
                    contentScale = ContentScale.Crop,
                    targetWidth = 128,
                    targetHeight = 128,
                    surface = ArtworkSurface.List,
                    fadeInMillis = 0,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }

        Spacer(modifier = Modifier.width(10.dp))

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                color = primaryTextColor,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.Medium,
                fontFamily = fontFamily,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitle.isNotBlank()) {
                Text(
                    text = subtitle,
                    color = secondaryTextColor,
                    fontSize = 11.sp,
                    fontFamily = fontFamily,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun MiddleEmptyPlaceholder(
    primaryTextColor: Color,
    secondaryTextColor: Color,
) {
    val fontFamily = appFontFamily()
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(
                imageVector = MiuixIcons.Regular.ListView,
                contentDescription = null,
                tint = primaryTextColor.copy(alpha = 0.24f),
                modifier = Modifier.size(32.dp),
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = stringResource(R.string.player_middle_empty),
                color = secondaryTextColor,
                fontSize = 12.sp,
                fontFamily = fontFamily,
            )
        }
    }
}

private class MiddleRowSpectrumDrawCache(capacity: Int = 160) {
    val barPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        style = android.graphics.Paint.Style.FILL
    }
    val solidBarPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        style = android.graphics.Paint.Style.FILL
    }
    val peakPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        style = android.graphics.Paint.Style.FILL
    }
    val solidPeakPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        style = android.graphics.Paint.Style.FILL
    }
    val unlitLedPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        style = android.graphics.Paint.Style.FILL
        color = 0x1A9098A4
    }
    val strokePaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        style = android.graphics.Paint.Style.STROKE
        strokeCap = android.graphics.Paint.Cap.ROUND
        strokeJoin = android.graphics.Paint.Join.ROUND
    }
    val areaPath = android.graphics.Path()
    val strokePath = android.graphics.Path()
    val pointX = FloatArray(capacity)
    val pointY = FloatArray(capacity)

    var resolvedArgbs: IntArray = intArrayOf(0xFFFFFFFF.toInt())
        private set
    var resolvedLevels: FloatArray = floatArrayOf(1.0f)
        private set

    private var cachedWidth = Float.NaN
    private var cachedTop = Float.NaN
    private var cachedBottom = Float.NaN
    private var cachedGradient: AudioMotionGradient? = null
    private var cachedMode: AudioMotionDrawMode? = null
    private var cachedAccentArgb = 0

    fun resolveDiscreteArgb(colorMode: AudioMotionBarColorMode, value: Float, barIndex: Int): Int {
        val argbs = resolvedArgbs
        if (argbs.isEmpty()) return 0xFFFFFFFF.toInt()
        return when (colorMode) {
            AudioMotionBarColorMode.Index -> argbs[barIndex % argbs.size]
            AudioMotionBarColorMode.Level -> {
                val levels = resolvedLevels
                var selected = 0
                for (idx in levels.lastIndex downTo 0) {
                    if (value <= levels[idx]) {
                        selected = idx
                        break
                    }
                }
                argbs[selected.coerceIn(0, argbs.lastIndex)]
            }
            AudioMotionBarColorMode.Gradient -> argbs[0]
        }
    }

    fun ensureShaders(
        width: Float,
        topY: Float,
        bottomY: Float,
        density: Float,
        mode: AudioMotionDrawMode,
        gradient: AudioMotionGradient,
        accentColor: Color,
    ) {
        val accentArgb = accentColor.toArgb()
        if (
            cachedWidth == width &&
            cachedTop == topY &&
            cachedBottom == bottomY &&
            cachedGradient == gradient &&
            cachedMode == mode &&
            cachedAccentArgb == accentArgb &&
            barPaint.shader != null
        ) {
            return
        }
        cachedWidth = width
        cachedTop = topY
        cachedBottom = bottomY
        cachedGradient = gradient
        cachedMode = mode
        cachedAccentArgb = accentArgb

        val baseColors: List<Color>
        val stops: FloatArray?
        if (gradient == AudioMotionGradient.FollowCover) {
            val topColor = androidx.compose.ui.graphics.lerp(accentColor.copy(alpha = 1f), Color.White, 0.34f)
            val midColor = accentColor.copy(alpha = 0.96f)
            val bottomColor = accentColor.copy(alpha = 0.76f)
            baseColors = listOf(topColor, midColor, bottomColor)
            stops = floatArrayOf(0f, 0.45f, 1f)
        } else {
            baseColors = gradient.colors
            stops = gradient.stops?.toFloatArray()
        }

        val mainArgbs = IntArray(baseColors.size) { i -> baseColors[i].toArgb() }
        resolvedArgbs = mainArgbs
        resolvedLevels = gradient.levelThresholds?.toFloatArray() ?: FloatArray(baseColors.size) { i ->
            if (baseColors.size <= 1) 1.0f else 1.0f - (i.toFloat() / baseColors.size.toFloat())
        }

        val isHorizontal = gradient.isHorizontal
        val areaFillArgbs = IntArray(baseColors.size) { i ->
            baseColors[i].copy(alpha = baseColors[i].alpha * 0.35f).toArgb()
        }
        val mainShader = if (isHorizontal) {
            android.graphics.LinearGradient(0f, 0f, width, 0f, mainArgbs, stops, android.graphics.Shader.TileMode.CLAMP)
        } else {
            android.graphics.LinearGradient(0f, topY, 0f, bottomY, mainArgbs, stops, android.graphics.Shader.TileMode.CLAMP)
        }
        val areaShader = if (isHorizontal) {
            android.graphics.LinearGradient(0f, 0f, width, 0f, areaFillArgbs, stops, android.graphics.Shader.TileMode.CLAMP)
        } else {
            android.graphics.LinearGradient(0f, topY, 0f, bottomY, areaFillArgbs, stops, android.graphics.Shader.TileMode.CLAMP)
        }
        barPaint.shader = if (mode == AudioMotionDrawMode.Graph) areaShader else mainShader
        strokePaint.shader = mainShader
        strokePaint.strokeWidth = (1.35f * density).coerceIn(1.2f, 3.0f)
        if (gradient == AudioMotionGradient.FollowCover) {
            peakPaint.shader = null
            peakPaint.color = androidx.compose.ui.graphics.lerp(accentColor.copy(alpha = 1f), Color.White, 0.52f).toArgb()
        } else {
            peakPaint.shader = mainShader
        }
    }
}

/**
 * 当前播放歌曲列表行内的真实实时频谱（与全屏 audioMotion 共用同一套 W3C 单边 dBFS FFT 算法与全套外观样式）：
 * - 实时同步全屏频谱的显示样式（Bars / FFT / Graph）、17 套官方 Gradients + 跟随封面、Bar Color Mode、
 *   LED 分段 / 圆顶、左/右镜像、灵敏度、频率范围与标尺、电平标尺及重力峰值小点；
 * - 针对三栏小高度保留自适应峰值天花板 + 双曲软限幅 + 顶部安全留白，确保高潮段绝不冲顶。
 */
@Composable
private fun MiddleRowSpectrumBars(
    audioSpectrum: FloatArray,
    audioSpectrumState: State<FloatArray>?,
    isPlaying: Boolean,
    accentColor: Color,
    modifier: Modifier = Modifier,
) {
    val maxCapacity = 160
    val smoothedLevels = remember { FloatArray(maxCapacity) }
    val peakLevels = remember { FloatArray(maxCapacity) }
    val peakHoldRemaining = remember { FloatArray(maxCapacity) }
    val peakFallElapsed = remember { FloatArray(maxCapacity) }
    val rawTargets = remember { FloatArray(maxCapacity) }
    val autoCeilingHolder = remember { floatArrayOf(0.62f) }
    val drawCache = remember { MiddleRowSpectrumDrawCache(maxCapacity) }
    val frameTickState = remember { androidx.compose.runtime.mutableLongStateOf(0L) }
    val lastFrameNsHolder = remember { longArrayOf(0L) }
    LyricMotionFrameRateHint(enabled = isPlaying)

    androidx.compose.runtime.DisposableEffect(Unit) {
        com.rawsmusic.core.common.spectrum.AudioMotionRawFftBridge.acquire()
        onDispose {
            com.rawsmusic.core.common.spectrum.AudioMotionRawFftBridge.release()
        }
    }

    LaunchedEffect(isPlaying) {
        lastFrameNsHolder[0] = 0L
        while (true) {
            androidx.compose.runtime.withFrameNanos { now ->
                frameTickState.longValue = now
            }
            if (!isPlaying && smoothedLevels.none { it > 0.005f } && peakLevels.none { it > 0.005f }) {
                break
            }
        }
    }

    Canvas(modifier = modifier) {
        val tick = frameTickState.longValue
        val prevNs = lastFrameNsHolder[0]
        val dt = if (prevNs == 0L || tick <= prevNs) {
            1f / 60f
        } else {
            ((tick - prevNs) / 1_000_000_000f).coerceIn(1f / 240f, 1f / 20f)
        }
        lastFrameNsHolder[0] = tick

        val totalW = size.width
        val totalH = size.height
        if (totalW <= 1f || totalH <= 1f) return@Canvas

        // 与全屏频谱实时同步全部样式设置（MMKV 内存直读，热路径零分配）
        val drawMode = AudioMotionDrawMode.from(com.rawsmusic.module.data.prefs.AppPreferences.UI.AudioMotion.mode)
        val colorMode = AudioMotionBarColorMode.from(com.rawsmusic.module.data.prefs.AppPreferences.UI.AudioMotion.barColorMode)
        val sensitivity = AudioMotionSensitivity.from(com.rawsmusic.module.data.prefs.AppPreferences.UI.AudioMotion.sensitivity)
        val gradient = AudioMotionGradient.fromId(com.rawsmusic.module.data.prefs.AppPreferences.UI.AudioMotion.gradient)
        val isLed = com.rawsmusic.module.data.prefs.AppPreferences.UI.AudioMotion.ledBars
        val isRound = com.rawsmusic.module.data.prefs.AppPreferences.UI.AudioMotion.roundBars
        val mirrorMode = com.rawsmusic.module.data.prefs.AppPreferences.UI.AudioMotion.mirrorMode.coerceIn(-1, 1)
        val minFreqHz = com.rawsmusic.module.data.prefs.AppPreferences.UI.AudioMotion.minFreq
        val maxFreqHz = com.rawsmusic.module.data.prefs.AppPreferences.UI.AudioMotion.maxFreq
        val freqScale = AudioMotionFrequencyScale.from(com.rawsmusic.module.data.prefs.AppPreferences.UI.AudioMotion.frequencyScale)
        val linearAmplitude = com.rawsmusic.module.data.prefs.AppPreferences.UI.AudioMotion.linearAmplitude
        val showPeaks = com.rawsmusic.module.data.prefs.AppPreferences.UI.lyricSpectrumShowPeakCaps

        val spectrum = audioSpectrumState?.value ?: audioSpectrum
        val rawFft = com.rawsmusic.core.common.spectrum.AudioMotionRawFftBridge.latestSnapshot
        val hasRawFft = rawFft != null && rawFft.binCount > 2 && rawFft.sampleRate >= 8000 && rawFft.fftSize >= 512

        val verticalInset = (3.5f * density).coerceAtMost(totalH * 0.18f)
        val baselineY = totalH - verticalInset
        val availableHeight = (totalH - verticalInset * 2f).coerceAtLeast(4f * density)
        val maxBarHeight = availableHeight * 0.86f
        val minBarHeight = (1.6f * density).coerceAtMost(availableHeight * 0.16f)

        val totalDisplayCount = when (drawMode) {
            AudioMotionDrawMode.Fft -> (totalW / (1.8f * density)).toInt().coerceIn(36, maxCapacity)
            AudioMotionDrawMode.Graph -> (totalW / (2.8f * density)).toInt().coerceIn(32, 120)
            AudioMotionDrawMode.Bars -> {
                val barStepPx = 5.5f * density
                ((totalW + 2.5f * density) / barStepPx).toInt().coerceIn(10, 64)
            }
        }
        val sourceCount = if (mirrorMode != 0) kotlin.math.max(6, totalDisplayCount / 2) else totalDisplayCount
        val renderCount = if (mirrorMode != 0) sourceCount * 2 else sourceCount

        drawCache.ensureShaders(
            width = totalW,
            topY = baselineY - maxBarHeight,
            bottomY = baselineY,
            density = density,
            mode = drawMode,
            gradient = gradient,
            accentColor = accentColor,
        )

        val pauseDecay = Math.pow(0.62, (dt * 60f).toDouble()).toFloat()
        val fallbackRelease = Math.pow(0.66, (dt * 60f).toDouble()).toFloat()

        // 1. 优先复用 audioMotion 最新真实 dBFS FFT，严格同步频率范围/标尺/灵敏度/电平标尺
        val safeMinFreq = minFreqHz.coerceIn(16, 20000).toDouble()
        val safeMaxFreq = maxFreqHz.coerceIn(safeMinFreq.toInt() + 100, 22000).toDouble()
        val scaleMin = freqScale.forward(safeMinFreq)
        val scaleSpan = (freqScale.forward(safeMaxFreq) - scaleMin).coerceAtLeast(1e-6)
        val (minDb, maxDb, boost) = when (sensitivity) {
            AudioMotionSensitivity.Low -> Triple(-70.0, -20.0, 1.0)
            AudioMotionSensitivity.Medium -> Triple(-85.0, -25.0, 1.6)
            AudioMotionSensitivity.High -> Triple(-100.0, -30.0, 2.4)
        }
        val minLin = Math.pow(10.0, minDb / 20.0)
        val maxLin = Math.pow(10.0, maxDb / 20.0)
        val linSpan = (maxLin - minLin).coerceAtLeast(1e-9)
        val invBoost = 1.0 / boost

        val n = spectrum.size
        var framePeak = 0f
        if (isPlaying && hasRawFft) {
            val bins = rawFft.quantizedDb
            val binCount = kotlin.math.min(rawFft.binCount, bins.size)
            val binHz = rawFft.sampleRate.toDouble() / rawFft.fftSize.toDouble()

            fun dbAt(idx: Int): Double = -128.0 + (bins[idx].toInt() and 0xFF) * 0.5
            fun interpDb(pos: Double): Double {
                val i0 = kotlin.math.floor(pos).toInt().coerceIn(1, binCount - 1)
                val i1 = kotlin.math.min(i0 + 1, binCount - 1)
                val frac = pos - i0
                val d0 = dbAt(i0)
                return d0 + (dbAt(i1) - d0) * frac
            }

            for (i in 0 until sourceCount) {
                val f0 = freqScale.inverse(scaleMin + (i.toDouble() / sourceCount.toDouble()) * scaleSpan)
                val f1 = freqScale.inverse(scaleMin + ((i + 1).toDouble() / sourceCount.toDouble()) * scaleSpan)
                val exactLo = (f0 / binHz).coerceIn(1.0, (binCount - 1).toDouble())
                val exactHi = (f1 / binHz).coerceIn(exactLo, (binCount - 1).toDouble())
                val iLo = kotlin.math.floor(exactLo).toInt().coerceIn(1, binCount - 1)
                val iHi = kotlin.math.floor(exactHi).toInt().coerceIn(iLo, binCount - 1)
                val bandDb = if (iHi <= iLo) {
                    interpDb((exactLo + exactHi) * 0.5)
                } else {
                    var maxBinDb = kotlin.math.max(interpDb(exactLo), interpDb(exactHi))
                    for (b in (iLo + 1)..iHi) {
                        val d = dbAt(b)
                        if (d > maxBinDb) maxBinDb = d
                    }
                    maxBinDb
                }
                val norm = if (!bandDb.isFinite() || bandDb <= -127.5) {
                    0f
                } else if (!linearAmplitude) {
                    ((bandDb - minDb) / (maxDb - minDb)).toFloat().coerceIn(0f, 1f)
                } else {
                    val curLin = Math.pow(10.0, bandDb / 20.0).coerceIn(minLin, maxLin)
                    val ratio = ((curLin - minLin) / linSpan).coerceIn(0.0, 1.0)
                    Math.pow(ratio, invBoost).toFloat().coerceIn(0f, 1f)
                }
                rawTargets[i] = norm
                if (norm > framePeak) framePeak = norm
            }
        } else if (isPlaying && n > 0) {
            for (i in 0 until sourceCount) {
                val u0 = (i.toFloat() * n / sourceCount).coerceIn(0f, (n - 1).toFloat())
                val u1 = (((i + 1).toFloat() * n / sourceCount)).coerceIn(u0, (n - 1).toFloat())
                val i0 = kotlin.math.floor(u0).toInt().coerceIn(0, n - 1)
                val i1 = kotlin.math.min(i0 + 1, n - 1)
                val v0 = spectrum[i0].coerceIn(0f, 1f) +
                    (spectrum[i1].coerceIn(0f, 1f) - spectrum[i0].coerceIn(0f, 1f)) * (u0 - i0)
                val j0 = kotlin.math.floor(u1).toInt().coerceIn(0, n - 1)
                val j1 = kotlin.math.min(j0 + 1, n - 1)
                val v1 = spectrum[j0].coerceIn(0f, 1f) +
                    (spectrum[j1].coerceIn(0f, 1f) - spectrum[j0].coerceIn(0f, 1f)) * (u1 - j0)
                var peak = kotlin.math.max(v0, v1)
                var sumSq = v0 * v0 + v1 * v1
                var count = 2
                for (k in (i0 + 1)..j0) {
                    val v = spectrum[k].coerceIn(0f, 1f)
                    if (v > peak) peak = v
                    sumSq += v * v
                    count++
                }
                val rms = kotlin.math.sqrt(sumSq / count)
                val combined = (peak * 0.68f + rms * 0.32f).coerceIn(0f, 1f)
                rawTargets[i] = combined
                if (combined > framePeak) framePeak = combined
            }
        } else {
            for (i in 0 until sourceCount) rawTargets[i] = 0f
        }

        // 2. 自适应高度包络（快攻压顶、慢放保动态，下限 0.58 防止安静段底噪抬升，高潮段永不冲顶）
        val ceilingAttack = (1.0 - Math.pow(0.38, (dt * 60f).toDouble())).toFloat()
        val ceilingRelease = (1.0 - Math.pow(0.988, (dt * 60f).toDouble())).toFloat()
        val targetCeiling = kotlin.math.max(framePeak * 1.18f, 0.58f)
        val prevCeiling = autoCeilingHolder[0]
        val nextCeiling = prevCeiling + (targetCeiling - prevCeiling) *
            if (targetCeiling > prevCeiling) ceilingAttack else ceilingRelease
        autoCeilingHolder[0] = nextCeiling.coerceIn(0.58f, 1.50f)
        val invCeiling = 1f / autoCeilingHolder[0]

        val gravityAccel = 3.8f
        val peakHoldSeconds = 0.25f

        for (i in 0 until sourceCount) {
            val target = if (isPlaying && (hasRawFft || n > 0)) {
                val scaled = (rawTargets[i] * invCeiling).coerceIn(0f, 1.25f)
                (scaled / (1f + 0.28f * scaled)).coerceIn(0f, 1f)
            } else {
                0f
            }
            val prev = smoothedLevels[i]
            val next = when {
                !isPlaying -> prev * pauseDecay
                hasRawFft -> target
                target >= prev -> target
                else -> prev * fallbackRelease + target * (1f - fallbackRelease)
            }
            val cleaned = if (next < 0.004f && target <= 0.004f) 0f else next.coerceIn(0f, 1f)
            smoothedLevels[i] = cleaned

            if (cleaned >= peakLevels[i]) {
                peakLevels[i] = cleaned
                peakHoldRemaining[i] = peakHoldSeconds
                peakFallElapsed[i] = 0f
            } else if (peakLevels[i] > 0f) {
                if (peakHoldRemaining[i] > 0f) {
                    peakHoldRemaining[i] -= dt
                } else {
                    peakFallElapsed[i] += dt
                    val nextPeak = peakLevels[i] - gravityAccel * peakFallElapsed[i] * dt
                    peakLevels[i] = kotlin.math.max(nextPeak, cleaned)
                    if (peakLevels[i] < 0.004f) {
                        peakLevels[i] = 0f
                        peakFallElapsed[i] = 0f
                    }
                }
            }
        }

        fun mappedIndex(displayIdx: Int): Int {
            if (mirrorMode == 0) return displayIdx.coerceIn(0, sourceCount - 1)
            val half = renderCount / 2
            val fromCenter = if (displayIdx < half) half - 1 - displayIdx else displayIdx - half
            return if (mirrorMode < 0) {
                fromCenter.coerceIn(0, sourceCount - 1)
            } else {
                (sourceCount - 1 - fromCenter).coerceIn(0, sourceCount - 1)
            }
        }

        val nativeCanvas = drawContext.canvas.nativeCanvas
        val useGradient = colorMode == AudioMotionBarColorMode.Gradient
        val barPaint = if (useGradient) drawCache.barPaint else drawCache.solidBarPaint
        val peakPaint = if (useGradient) drawCache.peakPaint else drawCache.solidPeakPaint

        when (drawMode) {
            AudioMotionDrawMode.Fft -> {
                val lineW = (0.55f * density).coerceIn(1.0f, 1.8f)
                val halfLineW = lineW * 0.5f
                val peakH = (1.0f * density).coerceIn(1.2f, 2.0f)
                val stepX = if (renderCount > 1) totalW / (renderCount - 1) else totalW
                for (i in 0 until renderCount) {
                    val srcIdx = mappedIndex(i)
                    val value = smoothedLevels[srcIdx]
                    val peak = peakLevels[srcIdx]
                    val x = i * stepX
                    if (!useGradient) {
                        val argb = drawCache.resolveDiscreteArgb(colorMode, value, srcIdx)
                        barPaint.color = argb
                        peakPaint.color = if (colorMode == AudioMotionBarColorMode.Level) {
                            drawCache.resolveDiscreteArgb(colorMode, peak, srcIdx)
                        } else argb
                    }
                    val barH = value * maxBarHeight
                    if (barH >= 0.8f) {
                        nativeCanvas.drawRect(x - halfLineW, baselineY - barH, x + halfLineW, baselineY, barPaint)
                    }
                    if (showPeaks && peak > 0.02f) {
                        val pTop = (baselineY - peak * maxBarHeight - peakH).coerceAtLeast(verticalInset * 0.5f)
                        nativeCanvas.drawRect(x - halfLineW, pTop, x + halfLineW, pTop + peakH, peakPaint)
                    }
                }
            }
            AudioMotionDrawMode.Graph -> {
                val count = renderCount.coerceIn(2, drawCache.pointX.size)
                val stepX = totalW / (count - 1)
                val px = drawCache.pointX
                val py = drawCache.pointY
                for (i in 0 until count) {
                    val srcIdx = mappedIndex(i)
                    px[i] = i * stepX
                    py[i] = baselineY - smoothedLevels[srcIdx] * maxBarHeight
                }
                val areaPath = drawCache.areaPath
                val strokePath = drawCache.strokePath
                areaPath.reset()
                strokePath.reset()
                strokePath.moveTo(px[0], py[0])
                areaPath.moveTo(0f, baselineY)
                areaPath.lineTo(px[0], py[0])
                for (i in 1 until count) {
                    strokePath.lineTo(px[i], py[i])
                    areaPath.lineTo(px[i], py[i])
                }
                areaPath.lineTo(totalW, baselineY)
                areaPath.close()
                nativeCanvas.drawPath(areaPath, drawCache.barPaint)
                nativeCanvas.drawPath(strokePath, drawCache.strokePaint)

                if (showPeaks) {
                    val dotHalf = (0.9f * density).coerceIn(1.0f, 1.8f)
                    for (i in 0 until count) {
                        val srcIdx = mappedIndex(i)
                        val peak = peakLevels[srcIdx]
                        if (peak > 0.025f) {
                            val pyPeak = (baselineY - peak * maxBarHeight).coerceAtLeast(verticalInset * 0.5f + dotHalf)
                            nativeCanvas.drawRect(
                                px[i] - dotHalf,
                                pyPeak - dotHalf,
                                px[i] + dotHalf,
                                pyPeak + dotHalf,
                                drawCache.peakPaint,
                            )
                        }
                    }
                }
            }
            AudioMotionDrawMode.Bars -> {
                val gapPx = 2.0f * density
                val barW = ((totalW - (renderCount - 1) * gapPx) / renderCount).coerceAtLeast(1.8f)
                val stepPx = barW + gapPx
                val usedW = renderCount * barW + (renderCount - 1) * gapPx
                val startX = ((totalW - usedW) * 0.5f).coerceAtLeast(0f)

                if (isLed) {
                    val ledGapV = (1.5f * density).coerceAtLeast(1.2f)
                    val targetLedH = (2.6f * density).coerceAtLeast(2.0f)
                    val ledCount = (maxBarHeight / (targetLedH + ledGapV)).toInt().coerceIn(5, 16)
                    val stepV = maxBarHeight / ledCount
                    val ledH = (stepV - ledGapV).coerceAtLeast(1.2f)
                    val ledRadius = (0.8f * density).coerceAtMost(ledH * 0.4f)

                    for (i in 0 until renderCount) {
                        val srcIdx = mappedIndex(i)
                        val value = smoothedLevels[srcIdx]
                        val peak = peakLevels[srcIdx]
                        val left = startX + i * stepPx
                        val right = left + barW
                        if (!useGradient) {
                            val argb = drawCache.resolveDiscreteArgb(colorMode, value, srcIdx)
                            barPaint.color = argb
                            peakPaint.color = if (colorMode == AudioMotionBarColorMode.Level) {
                                drawCache.resolveDiscreteArgb(colorMode, peak, srcIdx)
                            } else argb
                        }
                        val litCount = (value * ledCount).toInt().coerceIn(0, ledCount)
                        for (seg in litCount until ledCount) {
                            val b = baselineY - seg * stepV
                            nativeCanvas.drawRoundRect(left, b - ledH, right, b, ledRadius, ledRadius, drawCache.unlitLedPaint)
                        }
                        for (seg in 0 until litCount) {
                            val b = baselineY - seg * stepV
                            nativeCanvas.drawRoundRect(left, b - ledH, right, b, ledRadius, ledRadius, barPaint)
                        }
                        if (showPeaks && peak > 0.03f) {
                            val peakSeg = (peak * ledCount).toInt().coerceIn(0, ledCount - 1)
                            if (peakSeg >= litCount) {
                                val b = baselineY - peakSeg * stepV
                                nativeCanvas.drawRoundRect(left, b - ledH, right, b, ledRadius, ledRadius, peakPaint)
                            }
                        }
                    }
                } else {
                    val cornerPx = if (isRound) barW * 0.5f else 0f
                    val capH = (1.5f * density).coerceIn(1.4f, 2.4f)
                    val capGap = 1.2f * density
                    for (i in 0 until renderCount) {
                        val srcIdx = mappedIndex(i)
                        val value = smoothedLevels[srcIdx]
                        val peak = peakLevels[srcIdx]
                        val x = startX + i * stepPx
                        val barH = (minBarHeight + (maxBarHeight - minBarHeight) * value).coerceAtMost(maxBarHeight)
                        val top = baselineY - barH
                        if (!useGradient) {
                            val argb = drawCache.resolveDiscreteArgb(colorMode, value, srcIdx)
                            barPaint.color = argb
                            peakPaint.color = if (colorMode == AudioMotionBarColorMode.Level) {
                                drawCache.resolveDiscreteArgb(colorMode, peak, srcIdx)
                            } else argb
                        }
                        if (cornerPx > 0.5f) {
                            nativeCanvas.drawRoundRect(x, top, x + barW, baselineY, cornerPx, cornerPx, barPaint)
                        } else {
                            nativeCanvas.drawRect(x, top, x + barW, baselineY, barPaint)
                        }
                        if (showPeaks && peak > 0.03f) {
                            val peakH = (minBarHeight + (maxBarHeight - minBarHeight) * peak).coerceAtLeast(barH)
                            val pTop = (baselineY - peakH - capH - capGap).coerceAtLeast(verticalInset * 0.5f)
                            nativeCanvas.drawRect(x, pTop, x + barW, pTop + capH, peakPaint)
                        }
                    }
                }
            }
        }
    }
}