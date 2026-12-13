package com.rawsmusic.ui.playlist

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.zIndex
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rawsmusic.MainActivity
import com.rawsmusic.R
import com.rawsmusic.core.common.model.AudioFile
import com.rawsmusic.core.common.model.UserPlaylist
import com.rawsmusic.core.common.source.RawSourceQuality
import com.rawsmusic.core.common.ui.AppNoticeBus
import com.rawsmusic.core.common.ui.AppNoticeIcon
import com.rawsmusic.core.ui.scene.LocalSceneChromeAlpha
import com.rawsmusic.core.ui.scene.NavScene
import com.rawsmusic.core.ui.scene.bottomChromeNestedScroll
import com.rawsmusic.core.ui.scene.pages.LibraryListScaffold
import com.rawsmusic.core.ui.widget.bitmaps.BitmapImage
import com.rawsmusic.core.ui.widget.player.shareSelectedAudio
import com.rawsmusic.core.ui.widget.selection.SongMultiSelectActionBar
import com.rawsmusic.core.ui.widget.selection.rememberSongMultiSelectState
import com.rawsmusic.core.ui.widget.virtuallist.ComposeVirtualListFull
import com.rawsmusic.core.ui.widget.virtuallist.rememberComposeVirtualListState
import com.rawsmusic.module.data.prefs.AppPreferences
import com.rawsmusic.module.data.prefs.PlaylistStore
import com.rawsmusic.module.data.source.playback.MusicSourceDownloadController
import com.rawsmusic.module.data.source.playback.MusicSourceDownloadStatus
import com.rawsmusic.module.data.source.playback.MusicSourceDownloadTask
import com.rawsmusic.module.online.playback.OnlineSourceMediaMapper
import com.rawsmusic.ui.settings.appFontFamily
import com.rawsmusic.ui.settings.themeColors
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Close
import top.yukonga.miuix.kmp.icon.extended.Search
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
fun PlaylistDetailScreen(
    playlistStore: PlaylistStore,
    playlist: UserPlaylist?,
    librarySongs: List<AudioFile>,
    playingSongId: Long,
    onBack: () -> Unit,
    onPlaySong: (List<AudioFile>, Int) -> Unit,
    onRemoveSong: (AudioFile) -> Unit,
    onRemoveSongs: ((List<AudioFile>) -> Unit)? = null,
) {
    val context = LocalContext.current
    val matchVersion by playlistStore.matchCacheVersion.collectAsState()
    val allDownloadTasks by MusicSourceDownloadController.tasks.collectAsState()
    // 首帧使用纯内存零 I/O 快照立即渲染（彻底消除点击本地歌单下钻时的主线程卡顿）：
    // 1. 若已命中精确整单快照（例如列表页已预热或刚返回再进入），直接 0 计算、0 线程切换秒开；
    // 2. 未命中时，若首帧已有预览列表，短暂避让入场转场动画核心帧后再在 IO 线程静默对齐，避免转场期间整页重组掉帧。
    var songs by remember(playlist?.id) {
        mutableStateOf(playlistStore.peekCachedPlaylistSongs(playlist, librarySongs))
    }
    var resumeProbeTick by remember(playlist?.id) { mutableIntStateOf(0) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                resumeProbeTick++
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }
    LaunchedEffect(playlist?.id, playlist?.updatedAt, playlist?.songs?.size, librarySongs, matchVersion, resumeProbeTick) {
        val exact = playlistStore.peekExactSnapshot(playlist, librarySongs)
        if (exact != null) {
            if (exact !== songs) {
                songs = exact
            }
            // 首帧零 I/O 极速展示后，后台静默探活本地文件是否存在；
            // 若用户删除了已匹配的本地歌曲，立即失效旧快照并自愈切回网络音源。
            delay(160L)
            val healed = withContext(Dispatchers.IO) {
                playlistStore.verifySnapshotLocalFilesAndHeal(playlist, librarySongs)
            }
            if (healed != null && healed !== songs && healed != songs) {
                songs = healed
            }
            return@LaunchedEffect
        }
        if (songs.isNotEmpty()) {
            delay(220L)
        }
        val resolved = withContext(Dispatchers.IO) {
            playlistStore.resolveOrderedPlaylistSongs(playlist, librarySongs)
        }
        if (resolved !== songs && resolved != songs) {
            songs = resolved
        }
    }
    val playlistDownloadTasks = remember(playlist, allDownloadTasks) {
        collectPlaylistDownloadTasks(playlist, allDownloadTasks)
    }
    val activeDownloadTasks = remember(playlistDownloadTasks) {
        playlistDownloadTasks.filter { it.isActive }
    }
    val failedDownloadTasks = remember(playlistDownloadTasks) {
        playlistDownloadTasks
            .distinctBy { it.item.stableIdentity }
            .filter { it.status == MusicSourceDownloadStatus.Failed }
    }
    var dismissedFailedSignature by remember(playlist?.id) { mutableStateOf("") }
    val failedSignature = remember(failedDownloadTasks) {
        failedDownloadTasks.joinToString("|") { "${it.id}:${it.updatedAtMs}" }
    }
    val showFailedBanner = activeDownloadTasks.isEmpty() &&
        failedDownloadTasks.isNotEmpty() &&
        failedSignature != dismissedFailedSignature

    val onlineCount = remember(songs) { songs.count { it.path.startsWith("online://") } }
    val localCount = remember(songs, onlineCount) { songs.size - onlineCount }
    val state = rememberComposeVirtualListState("playlist-${playlist?.id.orEmpty()}")
    val multiSelectState = rememberSongMultiSelectState()
    var exportDialog by remember { mutableStateOf(false) }
    var offlineSaveDialog by remember { mutableStateOf(false) }
    var isSearchMode by remember(playlist?.id) { mutableStateOf(false) }
    var searchQuery by remember(playlist?.id) { mutableStateOf("") }
    val keyboard = LocalSoftwareKeyboardController.current
    val searchFocusRequester = remember { FocusRequester() }
    val colors = themeColors()

    // 歌单内实时过滤：同时覆盖本地歌曲与非本地/网络歌曲（按歌名、歌手、专辑匹配）
    val normalizedQuery = remember(searchQuery) { searchQuery.trim().lowercase() }
    val displayedSongs = remember(songs, isSearchMode, normalizedQuery) {
        if (!isSearchMode || normalizedQuery.isEmpty()) {
            songs
        } else {
            songs.filter { song ->
                song.title.contains(normalizedQuery, ignoreCase = true) ||
                    song.artist.contains(normalizedQuery, ignoreCase = true) ||
                    song.album.contains(normalizedQuery, ignoreCase = true) ||
                    song.displayName.contains(normalizedQuery, ignoreCase = true)
            }
        }
    }

    LaunchedEffect(isSearchMode) {
        if (isSearchMode) {
            runCatching { searchFocusRequester.requestFocus() }
        }
    }

    // 处于多选或搜索模式时，按系统返回键优先退出当前模式
    BackHandler(enabled = multiSelectState.isActive || isSearchMode) {
        if (multiSelectState.isActive) {
            multiSelectState.exit()
        } else {
            keyboard?.hide()
            isSearchMode = false
            searchQuery = ""
        }
    }

    var showHeaderCover by remember {
        mutableStateOf(AppPreferences.UI.playlistHeaderCoverVisible)
    }
    val detailHeaderCoverAlpha by animateFloatAsState(
        targetValue = if (showHeaderCover) 1f else 0f,
        animationSpec = tween(220),
        label = "playlistDetailHeaderCoverAlpha",
    )

    // 顶栏右侧：多选模式显示关闭；常规模式提供 Header 封面开关与歌单内搜索入口
    val headerTrailingContent: (@Composable () -> Unit)? = when {
        multiSelectState.isActive -> {
            {
                IconButton(
                    onClick = { multiSelectState.exit() },
                    modifier = Modifier.size(42.dp),
                ) {
                    Icon(
                        imageVector = MiuixIcons.Regular.Close,
                        contentDescription = stringResource(R.string.common_cancel),
                        tint = colors.primary,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
        isSearchMode -> {
            {
                IconButton(
                    onClick = {
                        keyboard?.hide()
                        isSearchMode = false
                        searchQuery = ""
                    },
                    modifier = Modifier.size(42.dp),
                ) {
                    Icon(
                        imageVector = MiuixIcons.Regular.Close,
                        contentDescription = stringResource(R.string.common_cancel),
                        tint = colors.primary,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
        else -> {
            {
                Row(
                    modifier = Modifier.padding(top = 4.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    PlaylistHeaderCoverToggleButton(
                        visible = showHeaderCover,
                        activeTint = colors.primary,
                        inactiveTint = colors.onSurface.copy(alpha = 0.82f),
                        activeBg = colors.onSurface.copy(alpha = 0.12f),
                        onToggle = {
                            val next = !showHeaderCover
                            showHeaderCover = next
                            AppPreferences.UI.playlistHeaderCoverVisible = next
                        },
                    )
                    if (songs.isNotEmpty()) {
                        IconButton(
                            onClick = { isSearchMode = true },
                            modifier = Modifier.size(36.dp),
                        ) {
                            Icon(
                                imageVector = MiuixIcons.Regular.Search,
                                contentDescription = stringResource(com.rawsmusic.core.ui.R.string.playlist_in_search_action),
                                tint = colors.onSurface,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }
            }
        }
    }

    val showActionBar = !multiSelectState.isActive && !isSearchMode && (songs.isNotEmpty() || playlist != null)
    val showSearchBar = !multiSelectState.isActive && isSearchMode
    val showOfflineSaveAction = (onlineCount > 0 || activeDownloadTasks.isNotEmpty()) && playlist != null

    val statsText = when {
        isSearchMode && normalizedQuery.isNotEmpty() ->
            stringResource(com.rawsmusic.core.ui.R.string.playlist_in_search_result_count, displayedSongs.size, songs.size)
        localCount > 0 && onlineCount > 0 ->
            "混合歌单 · 共 ${songs.size} 首 (本地 $localCount · 网络 $onlineCount)"
        onlineCount > 0 ->
            "网络歌单 · 共 ${songs.size} 首"
        else ->
            stringResource(com.rawsmusic.core.ui.R.string.library_statistics_songs, songs.size)
    }

    val selectedPositions = remember(displayedSongs, multiSelectState.isActive, multiSelectState.selectedKeys) {
        multiSelectState.computeListSelectedPositions(displayedSongs)
    }

    LibraryListScaffold(
        title = playlist?.name ?: stringResource(R.string.playlist_fallback_name),
        sceneId = NavScene.PLAYLIST_DETAIL_PAGE.name,
        statisticsText = statsText,
        onBack = {
            when {
                multiSelectState.isActive -> multiSelectState.exit()
                isSearchMode -> {
                    keyboard?.hide()
                    isSearchMode = false
                    searchQuery = ""
                }
                else -> onBack()
            }
        },
        virtualListState = state,
        onSelect = { if (displayedSongs.isNotEmpty()) multiSelectState.enter() },
        onPlay = { if (displayedSongs.isNotEmpty()) onPlaySong(displayedSongs, 0) },
        onShuffle = { if (displayedSongs.isNotEmpty()) onPlaySong(displayedSongs.shuffled(), 0) },
        showHeaderShuffle = false,
        topGlassTailOnlyWhenScrolled = true,
        headerTrailingContent = headerTrailingContent,
        contentOverlap = 0.dp,
        modifier = Modifier.fillMaxSize().bottomChromeNestedScroll()
    ) { topPadding, backdropSource ->
        val actionBarSpace = if (showActionBar || showSearchBar) 54.dp else 8.dp
        val bannerTopOffset = topPadding + actionBarSpace
        val listTopPadding = when {
            activeDownloadTasks.isNotEmpty() -> bannerTopOffset + 78.dp
            showFailedBanner -> bannerTopOffset + 68.dp
            else -> bannerTopOffset
        }
        val detailHeaderCoverKey = remember(playlist?.coverUrl, songs) {
            playlist?.coverUrl?.takeIf { it.isNotBlank() }
                ?: songs.firstOrNull()?.let { first ->
                    first.coverKey.ifBlank { first.albumArtPath }
                }?.takeIf { it.isNotBlank() }
        }
        val detailHeaderBackdropHeight = listTopPadding + 132.dp
        val detailSceneChrome = LocalSceneChromeAlpha.current
        val isExitingDetailScene = detailSceneChrome.topMenuExitSceneId == NavScene.PLAYLIST_DETAIL_PAGE.name
        val useTabletDetailLayout = com.rawsmusic.core.ui.scene.LocalRawWindowLayoutProfile.current.widthClass !=
            com.rawsmusic.core.ui.scene.RawWindowWidthClass.Compact

        Box(
            modifier = Modifier
                .fillMaxSize()
                .then(backdropSource),
        ) {
            if (!detailHeaderCoverKey.isNullOrBlank() && detailHeaderCoverAlpha > 0.001f) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .height(detailHeaderBackdropHeight)
                        .graphicsLayer {
                            compositingStrategy = CompositingStrategy.Offscreen
                            val progress = detailSceneChrome.topMenuExitProgressProvider?.invoke()
                            val sceneAlpha = if (isExitingDetailScene && progress != null) {
                                (1f - progress).coerceIn(0f, 1f)
                            } else {
                                detailSceneChrome.topMenuProvider?.invoke() ?: detailSceneChrome.topMenu
                            }
                            alpha = sceneAlpha * detailHeaderCoverAlpha
                        }
                        .drawWithContent {
                            drawContent()
                            drawRect(
                                brush = Brush.verticalGradient(
                                    0.0f to Color.Black.copy(alpha = 0.96f),
                                    0.42f to Color.Black.copy(alpha = 0.84f),
                                    0.74f to Color.Black.copy(alpha = 0.34f),
                                    1.0f to Color.Transparent,
                                ),
                                blendMode = BlendMode.DstIn,
                            )
                            if (useTabletDetailLayout) {
                                drawRect(
                                    brush = Brush.horizontalGradient(
                                        0.0f to Color.Transparent,
                                        0.06f to Color.Black.copy(alpha = 0.45f),
                                        0.18f to Color.Black,
                                        1.0f to Color.Black,
                                    ),
                                    blendMode = BlendMode.DstIn,
                                )
                            }
                        },
                ) {
                    BitmapImage(
                        key = detailHeaderCoverKey,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        targetWidth = 1080,
                        targetHeight = 640,
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer { alpha = 0.54f },
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(
                                Brush.verticalGradient(
                                    0.0f to Color.Black.copy(alpha = 0.36f),
                                    0.38f to Color.Black.copy(alpha = 0.14f),
                                    1.0f to Color.Transparent,
                                ),
                            ),
                    )
                }
            }

            if (displayedSongs.isEmpty()) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (isSearchMode && normalizedQuery.isNotEmpty()) {
                            stringResource(com.rawsmusic.core.ui.R.string.playlist_in_search_empty)
                        } else {
                            stringResource(R.string.playlist_empty)
                        },
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        fontSize = 15.sp
                    )
                }
            } else {
                ComposeVirtualListFull(
                    songs = displayedSongs,
                    playingSongId = playingSongId,
                    selectedPositions = selectedPositions,
                    state = state,
                    contentTopPadding = listTopPadding,
                    modifier = Modifier.fillMaxSize(),
                onSongClick = { song, index ->
                    if (multiSelectState.isActive) {
                        multiSelectState.toggle(song)
                    } else if (isSearchMode && normalizedQuery.isNotEmpty()) {
                        keyboard?.hide()
                        val realIndex = songs.indexOfFirst { it.path == song.path && it.id == song.id }
                            .takeIf { it >= 0 }
                            ?: songs.indexOf(song)
                        if (realIndex in songs.indices) {
                            onPlaySong(songs, realIndex)
                        } else {
                            onPlaySong(displayedSongs, index)
                        }
                    } else {
                        val direct = songs.getOrNull(index)
                        val resolvedIndex = if (direct != null && direct.path == song.path && direct.id == song.id) {
                            index
                        } else {
                            songs.indexOfFirst { it.path == song.path && it.id == song.id }
                                .takeIf { it >= 0 }
                                ?: songs.indexOfFirst { it.path == song.path && song.path.isNotBlank() }
                                    .takeIf { it >= 0 }
                                ?: index
                        }
                        if (resolvedIndex in songs.indices) {
                            onPlaySong(songs, resolvedIndex)
                        } else {
                            onPlaySong(listOf(song), 0)
                        }
                    }
                },
                onSongLongClick = { song, _ ->
                    if (!multiSelectState.isActive) {
                        multiSelectState.enter(song)
                    } else {
                        multiSelectState.toggle(song)
                    }
                }
            )
            }
        }

        // 歌单内搜索栏（支持搜索当前歌单内的本地与非本地/网络歌曲）
        if (showSearchBar) {
            Row(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .padding(top = topPadding + 6.dp, start = 14.dp, end = 14.dp)
                    .zIndex(20f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                BasicTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    singleLine = true,
                    textStyle = TextStyle(
                        color = colors.onSurface,
                        fontSize = 14.sp,
                        fontFamily = appFontFamily(),
                    ),
                    cursorBrush = SolidColor(colors.primary),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
                    modifier = Modifier
                        .weight(1f)
                        .height(38.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(colors.surface)
                        .padding(horizontal = 12.dp)
                        .focusRequester(searchFocusRequester),
                    decorationBox = { inner ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxSize(),
                        ) {
                            Icon(
                                imageVector = MiuixIcons.Regular.Search,
                                contentDescription = null,
                                tint = colors.secondaryText,
                                modifier = Modifier.size(16.dp),
                            )
                            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                                if (searchQuery.isEmpty()) {
                                    Text(
                                        text = stringResource(com.rawsmusic.core.ui.R.string.playlist_in_search_hint),
                                        color = colors.secondaryText,
                                        fontSize = 13.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        fontFamily = appFontFamily(),
                                    )
                                }
                                inner()
                            }
                            if (searchQuery.isNotEmpty()) {
                                Icon(
                                    imageVector = MiuixIcons.Regular.Close,
                                    contentDescription = stringResource(R.string.common_cancel),
                                    tint = colors.secondaryText,
                                    modifier = Modifier
                                        .size(16.dp)
                                        .clickable { searchQuery = "" },
                                )
                            }
                        }
                    },
                )
            }
        }

        // 歌单快捷操作栏：左主右次（播放全部 + 随机播放 / 离线保存 + 多选 + 导出），与顶栏留足呼吸间距
        if (showActionBar) {
            val sceneChrome = LocalSceneChromeAlpha.current
            val isExitingScene = sceneChrome.topMenuExitSceneId == NavScene.PLAYLIST_DETAIL_PAGE.name
            val exitProgress = sceneChrome.topMenuExitProgressProvider?.invoke() ?: 0f
            if (!isExitingScene || exitProgress < 0.95f) {
                PlaylistDetailActionBar(
                    hasSongs = songs.isNotEmpty(),
                    showOfflineSave = showOfflineSaveAction,
                    showExport = playlist != null,
                    activeDownloadTasks = activeDownloadTasks,
                    onPlayAll = { if (songs.isNotEmpty()) onPlaySong(songs, 0) },
                    onShuffle = { if (songs.isNotEmpty()) onPlaySong(songs.shuffled(), 0) },
                    onOfflineSave = { offlineSaveDialog = true },
                    onMultiSelect = { if (songs.isNotEmpty()) multiSelectState.enter() },
                    onExport = { exportDialog = true },
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .padding(top = topPadding + 6.dp, start = 14.dp, end = 14.dp)
                        .zIndex(20f)
                        .graphicsLayer {
                            val progress = sceneChrome.topMenuExitProgressProvider?.invoke()
                            alpha = if (isExitingScene && progress != null) {
                                (1f - progress).coerceIn(0f, 1f)
                            } else {
                                sceneChrome.topMenuProvider?.invoke() ?: sceneChrome.topMenu
                            }
                        },
                )
            }
        }

        // 歌单实时离线下载进度横幅（活跃下载期间浮于列表顶部）
        AnimatedVisibility(
            visible = activeDownloadTasks.isNotEmpty(),
            enter = fadeIn() + expandVertically(),
            exit = fadeOut() + shrinkVertically(),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = bannerTopOffset + 4.dp, start = 14.dp, end = 14.dp),
        ) {
            PlaylistDownloadProgressBanner(
                activeTasks = activeDownloadTasks,
                onClickDetail = { offlineSaveDialog = true },
                onCancelAll = {
                    activeDownloadTasks.forEach { MusicSourceDownloadController.cancel(it.id) }
                },
            )
        }

        // 歌单离线下载失败提示横幅（支持一键重试）
        AnimatedVisibility(
            visible = showFailedBanner,
            enter = fadeIn() + expandVertically(),
            exit = fadeOut() + shrinkVertically(),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = bannerTopOffset + 4.dp, start = 14.dp, end = 14.dp),
        ) {
            PlaylistDownloadFailedBanner(
                failedTasks = failedDownloadTasks,
                onRetryAll = {
                    failedDownloadTasks.forEach { MusicSourceDownloadController.retry(context, it.id) }
                },
                onDismiss = { dismissedFailedSignature = failedSignature },
            )
        }
    }

    // 多选操作底栏（下一首、加入队列、添加到歌单、从歌单移出、分享等）
    SongMultiSelectActionBar(
        state = multiSelectState,
        songs = songs,
        playlistName = playlist?.name.orEmpty(),
        onPlayNext = { selected ->
            val pc = (context as? MainActivity)?.ensureRuntimeController("playlist_detail_play_next")
            selected.asReversed().forEach { song -> pc?.playNext(song) }
            AppNoticeBus.post(
                message = context.getString(R.string.ui_play_next_added),
                icon = AppNoticeIcon.PLAY_NEXT,
            )
            multiSelectState.exit()
        },
        onAddToQueue = { selected ->
            val pc = (context as? MainActivity)?.ensureRuntimeController("playlist_detail_add_queue")
            selected.forEach { song -> pc?.addToQueue(song) }
            AppNoticeBus.post(
                message = context.getString(R.string.ui_queue_added),
                icon = AppNoticeIcon.QUEUE,
            )
            multiSelectState.exit()
        },
        onAddToPlaylist = { selected ->
            (context as? MainActivity)?.showPlaylistPickerForSongs(selected)
            multiSelectState.exit()
        },
        onRemoveFromPlaylist = if (playlist != null) {
            { selected ->
                if (onRemoveSongs != null) {
                    onRemoveSongs(selected)
                } else {
                    selected.forEach(onRemoveSong)
                }
                multiSelectState.exit()
            }
        } else null,
        onDownloadSongs = if (onlineCount > 0) {
            { selected ->
                val onlineSelected = selected.filter { it.path.startsWith("online://") }
                if (onlineSelected.isNotEmpty()) {
                    val quality = RawSourceQuality.fromKey(AppPreferences.Download.defaultQuality)
                    var queuedCount = 0
                    onlineSelected.forEach { song ->
                        val onlineItem = OnlineSourceMediaMapper.toOnlineSongItem(song) ?: return@forEach
                        val rawItem = OnlineSourceMediaMapper.toRawSourceMediaItem(onlineItem)
                        MusicSourceDownloadController.enqueue(context, rawItem, quality)
                        queuedCount++
                    }
                    if (queuedCount > 0) {
                        AppNoticeBus.post(
                            message = context.getString(R.string.download_queued_notice, queuedCount),
                            icon = AppNoticeIcon.DOWNLOAD,
                        )
                    }
                }
                multiSelectState.exit()
            }
        } else null,
        onShare = { selected ->
            shareSelectedAudio(context, selected)
        },
    )

    if (offlineSaveDialog && playlist != null) {
        OfflineSavePlaylistDialog(
            songs = songs,
            playlist = playlist,
            onDismiss = { offlineSaveDialog = false },
        )
    }

    if (exportDialog && playlist != null) {
        ExportPlaylistDialog(
            playlist = playlist,
            resolvedSongs = songs,
            onDismiss = { exportDialog = false },
        )
    }
}

/**
 * 歌单详情页顶部实时离线保存进度卡片。
 */
@Composable
private fun PlaylistDownloadProgressBanner(
    activeTasks: List<MusicSourceDownloadTask>,
    onClickDetail: () -> Unit,
    onCancelAll: () -> Unit,
) {
    val colors = themeColors()
    val lead = activeTasks.firstOrNull { it.status == MusicSourceDownloadStatus.Downloading }
        ?: activeTasks.firstOrNull()
        ?: return

    val statusText = when (lead.status) {
        MusicSourceDownloadStatus.Resolving -> "正在解析音源..."
        MusicSourceDownloadStatus.Queued -> "排队等待下载..."
        MusicSourceDownloadStatus.Paused -> "下载已暂停"
        MusicSourceDownloadStatus.Downloading -> {
            if (lead.totalBytes > 0L) {
                val percent = (lead.progressFraction * 100f).toInt()
                "正在离线保存 $percent% · ${formatDownloadBytes(lead.bytesDownloaded)} / ${formatDownloadBytes(lead.totalBytes)}"
            } else {
                "正在离线保存..."
            }
        }
        else -> "正在处理..."
    }
    val remainingSuffix = if (activeTasks.size > 1) "（共 ${activeTasks.size} 首进行中）" else ""

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(MiuixTheme.colorScheme.surfaceContainerHigh)
            .clickable(onClick = onClickDetail)
            .padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "${lead.item.title}$remainingSuffix",
                    color = colors.onSurface,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    fontFamily = appFontFamily(),
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = statusText,
                    color = colors.secondaryText,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    fontFamily = appFontFamily(),
                )
            }
            Spacer(Modifier.width(10.dp))
            Text(
                text = "取消",
                color = colors.primary,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                fontFamily = appFontFamily(),
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(onClick = onCancelAll)
                    .padding(horizontal = 8.dp, vertical = 4.dp),
            )
        }
        Spacer(Modifier.height(8.dp))
        if (lead.status == MusicSourceDownloadStatus.Downloading && lead.totalBytes > 0L) {
            LinearProgressIndicator(
                progress = lead.progressFraction,
                color = colors.primary,
                trackColor = colors.onSurfaceVariant.copy(alpha = 0.14f),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .clip(RoundedCornerShape(2.dp)),
            )
        } else {
            LinearProgressIndicator(
                color = colors.primary,
                trackColor = colors.onSurfaceVariant.copy(alpha = 0.14f),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .clip(RoundedCornerShape(2.dp)),
            )
        }
    }
}

/**
 * 歌单详情页顶部离线下载失败提示卡片（支持一键重试或关闭）。
 */
@Composable
private fun PlaylistDownloadFailedBanner(
    failedTasks: List<MusicSourceDownloadTask>,
    onRetryAll: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = themeColors()
    val first = failedTasks.firstOrNull() ?: return
    val titleText = if (failedTasks.size == 1) {
        "「${first.item.title}」离线保存失败"
    } else {
        "${failedTasks.size} 首歌曲离线保存失败"
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(MiuixTheme.colorScheme.surfaceContainerHigh)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = titleText,
                color = colors.onSurface,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                fontFamily = appFontFamily(),
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = first.error.ifBlank { "网络连接中断，请点击重试" },
                color = colors.secondaryText,
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                fontFamily = appFontFamily(),
            )
        }
        Spacer(Modifier.width(8.dp))
        Text(
            text = "重试",
            color = colors.primary,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            fontFamily = appFontFamily(),
            modifier = Modifier
                .clip(RoundedCornerShape(8.dp))
                .clickable(onClick = onRetryAll)
                .padding(horizontal = 8.dp, vertical = 4.dp),
        )
        Text(
            text = "关闭",
            color = colors.secondaryText,
            fontSize = 12.sp,
            fontFamily = appFontFamily(),
            modifier = Modifier
                .clip(RoundedCornerShape(8.dp))
                .clickable(onClick = onDismiss)
                .padding(horizontal = 6.dp, vertical = 4.dp),
        )
    }
}

/**
 * 歌单详情页轻量快捷操作栏：
 * 左侧为主播放动作（播放全部胶囊 + 随机播放轻圆按钮），
 * 右侧为歌单工具组（离线保存 / 多选 / 导出），与顶部标题区和首曲列表之间留足呼吸感。
 */
@Composable
private fun PlaylistDetailActionBar(
    hasSongs: Boolean,
    showOfflineSave: Boolean,
    showExport: Boolean,
    activeDownloadTasks: List<MusicSourceDownloadTask>,
    onPlayAll: () -> Unit,
    onShuffle: () -> Unit,
    onOfflineSave: () -> Unit,
    onMultiSelect: () -> Unit,
    onExport: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = themeColors()
    val subtleChipBg = colors.onSurface.copy(alpha = 0.065f)

    Row(
        modifier = modifier.height(36.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        // 左侧：播放全部 + 随机播放
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (hasSongs) {
                Row(
                    modifier = Modifier
                        .height(36.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(colors.primary.copy(alpha = 0.14f))
                        .clickable(onClick = onPlayAll)
                        .padding(start = 12.dp, end = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_play),
                        contentDescription = stringResource(com.rawsmusic.core.ui.R.string.online_detail_play_all),
                        tint = colors.primary,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = stringResource(com.rawsmusic.core.ui.R.string.online_detail_play_all),
                        color = colors.primary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFamily = appFontFamily(),
                        maxLines = 1,
                    )
                }

                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(subtleChipBg)
                        .clickable(onClick = onShuffle),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        painter = painterResource(com.rawsmusic.core.ui.R.drawable.ic_shuffle_custom),
                        contentDescription = stringResource(com.rawsmusic.core.ui.R.string.songs_shuffle_all),
                        tint = colors.onSurface.copy(alpha = 0.86f),
                        modifier = Modifier.size(17.dp),
                    )
                }
            }
        }

        // 右侧：离线保存 + 多选 + 导出
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (showOfflineSave) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(colors.primary.copy(alpha = 0.12f))
                        .clickable(onClick = onOfflineSave),
                    contentAlignment = Alignment.Center,
                ) {
                    if (activeDownloadTasks.isNotEmpty()) {
                        val lead = activeDownloadTasks.firstOrNull {
                            it.status == MusicSourceDownloadStatus.Downloading && it.totalBytes > 0L
                        }
                        if (lead != null) {
                            CircularProgressIndicator(
                                progress = lead.progressFraction,
                                color = colors.primary,
                                trackColor = colors.primary.copy(alpha = 0.20f),
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(26.dp),
                            )
                        } else {
                            CircularProgressIndicator(
                                color = colors.primary,
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(26.dp),
                            )
                        }
                    }
                    Icon(
                        painter = painterResource(com.rawsmusic.core.ui.R.drawable.ic_source_download),
                        contentDescription = stringResource(R.string.download_action_offline_save),
                        tint = colors.primary,
                        modifier = Modifier.size(if (activeDownloadTasks.isNotEmpty()) 14.dp else 18.dp),
                    )
                }
            }

            if (hasSongs) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(subtleChipBg)
                        .clickable(onClick = onMultiSelect),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_select_all_line),
                        contentDescription = stringResource(com.rawsmusic.core.ui.R.string.library_action_select),
                        tint = colors.onSurface.copy(alpha = 0.86f),
                        modifier = Modifier.size(18.dp),
                    )
                }
            }

            if (showExport) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(subtleChipBg)
                        .clickable(onClick = onExport),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_playlist_export),
                        contentDescription = stringResource(R.string.playlist_export_action),
                        tint = colors.onSurface.copy(alpha = 0.86f),
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
}
