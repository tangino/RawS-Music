package com.rawsmusic.core.ui.scene.pages

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rawsmusic.core.common.model.AudioFile
import com.rawsmusic.core.common.prefs.PlayedPlaylistManager
import com.rawsmusic.core.common.ui.AppNoticeBus
import com.rawsmusic.core.common.ui.AppNoticeIcon
import com.rawsmusic.core.ui.scene.bottomChromeNestedScroll
import com.rawsmusic.core.ui.systemui.rawStableStatusBarsPadding
import com.rawsmusic.core.ui.widget.bitmaps.BitmapImage
import com.rawsmusic.core.ui.widget.bitmaps.resolvePlaybackArtworkKey
import com.rawsmusic.core.ui.widget.flow.referenceStaticForeground
import com.rawsmusic.module.data.source.playback.MusicSourcePlaybackController
import com.rawsmusic.module.data.source.playback.MusicSourcePlaybackStatus
import com.rawsmusic.module.online.auth.PlatformAccountManager
import com.rawsmusic.module.online.model.OnlinePlatform
import com.rawsmusic.module.online.model.OnlineSongItem
import com.rawsmusic.module.online.playback.OnlinePlaybackLauncher
import com.rawsmusic.module.online.playback.OnlineSourceMediaMapper
import com.rawsmusic.module.online.source.qq.QqMusicApiClient
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Back
import top.yukonga.miuix.kmp.icon.extended.Music
import top.yukonga.miuix.kmp.theme.MiuixTheme

private val radarRefillMutex = Mutex()

/**
 * 刷歌模式页面（UI 与刷新时机完全对齐 [GuessYouLikePage]）。
 *
 * - 大屏（>= 600dp）：双栏响应式布局（左侧封面、信息、主次按钮；右侧歌曲列表）；
 * - 手机竖屏：沉浸式大图封面跟随滚动 + `BlendMode.DstIn` 底部渐隐 + 顶部悬浮返回栏；
 * - 刷新时机对齐猜你喜欢：当播放到列表尾部（倒数第 2 首或末尾）时，自动拉取下一批雷达歌曲，
 *   保留当前正在播放的歌曲在首位，并将队列与 UI 同步替换为新批次。
 */
@Composable
internal fun RadarSwipePage(
    onBack: () -> Unit,
    currentSong: AudioFile? = null,
    currentCoverPath: String? = null,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val scheme = MiuixTheme.colorScheme
    val colors = themeColors()

    val songs by RadarModeController.songs.collectAsState()
    val isLoading by RadarModeController.isLoading.collectAsState()
    val isLoggedIn = remember { QqMusicApiClient.hasUsableSession() }
    val accounts by PlatformAccountManager.accounts.collectAsState()
    val qqAccount = accounts[OnlinePlatform.QQ]

    val listState = rememberLazyListState()
    val playbackSnapshot by MusicSourcePlaybackController.snapshot.collectAsState()
    var lastRefilledTrackKey by remember { mutableStateOf("") }
    var isStarting by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        RadarModeController.loadIfEmpty()
    }

    /** 拉取下一批雷达歌曲；若当前正在播放本列表中的歌曲，则保留该曲并替换其余歌曲（对齐猜你喜欢）。 */
    fun refreshBatch(retainCurrent: Boolean, showNotice: Boolean = true) {
        scope.launch {
            if (!radarRefillMutex.tryLock()) return@launch
            try {
                val currentMediaItem = MusicSourcePlaybackController.snapshot.value.currentItem
                val newSongs = RadarModeController.loadNextBatch(resetIndex = false)
                if (newSongs.isNotEmpty()) {
                    if (retainCurrent && currentMediaItem != null) {
                        val playingSong = songs.firstOrNull {
                            it.id == currentMediaItem.remoteId ||
                                (!currentMediaItem.title.isBlank() && it.title.equals(currentMediaItem.title, ignoreCase = true))
                        } ?: OnlineSongItem(
                            id = currentMediaItem.remoteId,
                            platform = OnlinePlatform.QQ,
                            title = currentMediaItem.title,
                            artist = currentMediaItem.artists.joinToString(" / "),
                            album = currentMediaItem.album,
                            durationMs = currentMediaItem.durationMs,
                            coverUrl = currentMediaItem.artworkUrl,
                        )
                        val replaced = listOf(playingSong) + newSongs.filterNot { it.id == playingSong.id }
                        val rawItems = newSongs.map { OnlineSourceMediaMapper.toRawSourceMediaItem(it) }
                        MusicSourcePlaybackController.replaceQueueRetainingCurrent(rawItems)
                        RadarModeController.replaceSongs(replaced)
                    } else {
                        RadarModeController.replaceSongs(newSongs)
                    }
                    listState.animateScrollToItem(0)
                    if (showNotice) {
                        AppNoticeBus.post("已刷新 ${newSongs.size} 首雷达歌曲", AppNoticeIcon.PLAYLIST)
                    }
                } else if (showNotice) {
                    AppNoticeBus.error("暂未获取到新的雷达歌曲")
                }
            } finally {
                radarRefillMutex.unlock()
            }
        }
    }

    fun playAt(list: List<OnlineSongItem>, index: Int) {
        val song = list.getOrNull(index) ?: return
        PlayedPlaylistManager.recordNonPlaylistPlayed()
        scope.launch {
            OnlinePlaybackLauncher.play(
                context = context,
                item = song,
                queue = list,
                index = index,
            )
        }
    }

    // 核心：对齐猜你喜欢 Header 封面判定规则
    val snapshotItem = playbackSnapshot.currentItem
    val playingRemoteId = snapshotItem?.remoteId?.takeIf { it.isNotBlank() }
    val playingTitle = snapshotItem?.title?.takeIf { it.isNotBlank() }
        ?: currentSong?.title?.takeIf { it.isNotBlank() }
    val playingArtist = snapshotItem?.artists?.firstOrNull()?.takeIf { it.isNotBlank() }
        ?: currentSong?.artist?.takeIf { it.isNotBlank() }

    val matchedPlayingIndex = remember(songs, playingRemoteId, playingTitle, playingArtist) {
        if (playingRemoteId.isNullOrBlank() && playingTitle.isNullOrBlank()) {
            -1
        } else {
            songs.indexOfFirst { song ->
                (playingRemoteId != null && (song.id == playingRemoteId || song.id.equals(playingRemoteId, ignoreCase = true))) ||
                    (playingTitle != null && song.title.equals(playingTitle, ignoreCase = true) &&
                        (playingArtist.isNullOrBlank() || song.artist.isBlank() || song.artist.equals(playingArtist, ignoreCase = true)))
            }
        }
    }
    val matchedPlayingSong = songs.getOrNull(matchedPlayingIndex)

    // 播放到列表尾部（倒数第 2 首或末尾）时自动续刷下一批并保留当前播放曲目（对齐猜你喜欢）
    LaunchedEffect(matchedPlayingIndex, songs.size, playbackSnapshot.status) {
        if (songs.size < 2 || matchedPlayingIndex < 0) return@LaunchedEffect
        val isActivePlayback = playbackSnapshot.status == MusicSourcePlaybackStatus.Playing ||
            playbackSnapshot.status == MusicSourcePlaybackStatus.Preparing ||
            playbackSnapshot.status == MusicSourcePlaybackStatus.Resolving
        if (!isActivePlayback) return@LaunchedEffect
        val nearTail = matchedPlayingIndex >= songs.lastIndex - 1
        val trackKey = "${matchedPlayingSong?.id.orEmpty()}_${songs.size}_${songs.firstOrNull()?.id.orEmpty()}"
        if (nearTail && trackKey != lastRefilledTrackKey) {
            lastRefilledTrackKey = trackKey
            refreshBatch(retainCurrent = true, showNotice = false)
        }
    }

    val currentArtwork = remember(matchedPlayingSong, currentCoverPath, currentSong, snapshotItem, songs) {
        if (matchedPlayingSong != null) {
            matchedPlayingSong.coverUrl?.takeIf { it.isNotBlank() }
                ?: currentCoverPath?.takeIf { it.isNotBlank() }
                ?: currentSong.resolvePlaybackArtworkKey(null)?.takeIf { it.isNotBlank() }
                ?: snapshotItem?.artworkUrl?.takeIf { it.isNotBlank() }
        } else {
            songs.firstOrNull()?.coverUrl?.takeIf { it.isNotBlank() }
        }
    }
    val hasArtwork = currentArtwork != null
    val configuration = LocalConfiguration.current
    val isWideScreen = configuration.screenWidthDp >= 600
    val isScrolledPastHero by remember {
        derivedStateOf { listState.firstVisibleItemIndex > 0 }
    }

    val modeLabel = if (isLoggedIn) "个性化雷达刷歌" else "公共雷达刷歌"
    val modeSubtitle = if (isLoggedIn) {
        val nick = qqAccount?.nickname?.ifBlank { qqAccount.userId }.orEmpty()
        if (nick.isNotBlank()) "已连接 API 会话 · 播至尾部自动续刷" else "基于 QQ 听歌画像 · 播至尾部自动续刷"
    } else {
        "未登录 API 会话，当前为公共雷达 · 播至尾部自动续刷"
    }

    fun startRadar() {
        if (isStarting) return
        if (songs.isNotEmpty()) {
            playAt(songs, 0)
            return
        }
        isStarting = true
        scope.launch {
            AppNoticeBus.post("正在开启刷歌模式…", AppNoticeIcon.PLAYLIST)
            val loaded = RadarModeController.loadNextBatch(resetIndex = true)
            if (loaded.isNotEmpty()) {
                RadarModeController.replaceSongs(loaded)
                playAt(loaded, 0)
            } else {
                AppNoticeBus.error("暂未获取到雷达歌曲")
            }
            isStarting = false
        }
    }

    if (isWideScreen) {
        // ========== 大屏设备双栏响应式布局（对齐 GuessYouLikePage） ==========
        Row(
            modifier = modifier
                .fillMaxSize()
                .rawStableStatusBarsPadding(),
        ) {
            Column(
                modifier = Modifier
                    .width(320.dp)
                    .fillMaxHeight()
                    .padding(start = 16.dp, top = 8.dp, end = 12.dp, bottom = 16.dp),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = MiuixIcons.Regular.Back,
                            contentDescription = null,
                            tint = colors.onSurface,
                        )
                    }
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = "刷歌模式",
                        fontSize = 18.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.onSurface,
                    )
                }

                Spacer(Modifier.height(12.dp))

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(260.dp)
                        .clip(RoundedCornerShape(18.dp))
                        .background(scheme.surfaceContainer),
                    contentAlignment = Alignment.Center,
                ) {
                    if (currentArtwork != null) {
                        BitmapImage(
                            key = currentArtwork,
                            contentDescription = null,
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Crop,
                            targetWidth = 600,
                            targetHeight = 600,
                            showDefaultArtwork = false,
                        )
                    } else {
                        Icon(
                            imageVector = MiuixIcons.Regular.Music,
                            contentDescription = null,
                            tint = scheme.primary,
                            modifier = Modifier.size(48.dp),
                        )
                    }
                }

                Spacer(Modifier.height(14.dp))

                Text(
                    text = modeLabel,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = modeSubtitle,
                    fontSize = 11.sp,
                    color = colors.secondaryText,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )

                Spacer(Modifier.height(16.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Button(
                        onClick = { startRadar() },
                        enabled = !isStarting,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 40.dp),
                        insideMargin = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                        colors = ButtonDefaults.buttonColorsPrimary(),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (isStarting) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    color = scheme.onPrimary,
                                    strokeWidth = 2.dp,
                                )
                            } else {
                                Image(
                                    imageVector = Icons.Default.PlayArrow,
                                    contentDescription = null,
                                    colorFilter = ColorFilter.tint(scheme.onPrimary),
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = "开始刷歌",
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = scheme.onPrimary,
                                )
                            }
                        }
                    }

                    Button(
                        onClick = { if (!isLoading) refreshBatch(retainCurrent = matchedPlayingIndex >= 0) },
                        enabled = !isLoading,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 40.dp),
                        insideMargin = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                        colors = ButtonDefaults.buttonColors(),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Image(
                                imageVector = Icons.Default.Refresh,
                                contentDescription = null,
                                colorFilter = ColorFilter.tint(colors.onSurface),
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = "换一批",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium,
                                color = colors.onSurface,
                            )
                        }
                    }
                }
            }

            LazyColumn(
                state = listState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .bottomChromeNestedScroll(),
                contentPadding = PaddingValues(top = 12.dp, bottom = 180.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (songs.isEmpty() && isLoading) {
                    item(key = "radar_wide_loading") {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 80.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            CircularProgressIndicator(color = scheme.primary)
                        }
                    }
                } else {
                    itemsIndexed(songs, key = { idx, item -> "${item.id}_$idx" }) { index, song ->
                        RadarSongRow(
                            song = song,
                            index = index,
                            isPlayingThis = playbackSnapshot.status == MusicSourcePlaybackStatus.Playing &&
                                (snapshotItem?.remoteId == song.id || snapshotItem?.title == song.title),
                            isResolvingThis = (playbackSnapshot.status == MusicSourcePlaybackStatus.Resolving ||
                                playbackSnapshot.status == MusicSourcePlaybackStatus.Preparing) &&
                                (snapshotItem?.remoteId == song.id || snapshotItem?.title == song.title),
                            onClick = { playAt(songs, index) },
                        )
                    }
                }
            }
        }
    } else {
        // ========== 手机竖屏沉浸式单栏布局（对齐 GuessYouLikePage） ==========
        Box(modifier = modifier.fillMaxSize()) {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    .bottomChromeNestedScroll(),
                contentPadding = PaddingValues(bottom = 180.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                item(key = "radar_header_hero") {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .then(
                                if (hasArtwork) Modifier.height(360.dp) else Modifier.wrapContentHeight(),
                            ),
                    ) {
                        if (currentArtwork != null) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
                                    .drawWithContent {
                                        drawContent()
                                        drawRect(
                                            brush = Brush.verticalGradient(
                                                0.0f to Color.Black,
                                                0.40f to Color.Black,
                                                1.0f to Color.Transparent,
                                            ),
                                            blendMode = BlendMode.DstIn,
                                        )
                                    },
                            ) {
                                BitmapImage(
                                    key = currentArtwork,
                                    contentDescription = null,
                                    modifier = Modifier.fillMaxSize(),
                                    contentScale = ContentScale.Crop,
                                    targetWidth = 1080,
                                    targetHeight = 1080,
                                    showDefaultArtwork = false,
                                )
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .background(
                                            Brush.verticalGradient(
                                                0.0f to Color.Black.copy(alpha = 0.35f),
                                                0.40f to Color.Black.copy(alpha = 0.12f),
                                                0.80f to Color.Transparent,
                                            ),
                                        ),
                                )
                            }
                        }

                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .then(
                                    if (hasArtwork) Modifier.align(Alignment.BottomCenter)
                                    else Modifier.rawStableStatusBarsPadding(),
                                )
                                .padding(horizontal = 16.dp, vertical = 8.dp),
                        ) {
                            if (!hasArtwork) {
                                Spacer(Modifier.height(56.dp))
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(38.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(
                                            if (hasArtwork) Color.Black.copy(alpha = 0.35f)
                                            else scheme.primary.copy(alpha = 0.15f),
                                        ),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        imageVector = MiuixIcons.Regular.Music,
                                        contentDescription = null,
                                        tint = if (hasArtwork) Color.White else scheme.primary,
                                        modifier = Modifier.size(20.dp),
                                    )
                                }
                                Spacer(Modifier.width(10.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = modeLabel,
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = if (hasArtwork) Color.White else referenceStaticForeground(scheme.onBackground),
                                        style = if (hasArtwork) {
                                            TextStyle(shadow = Shadow(Color.Black.copy(alpha = 0.55f), Offset(0f, 1f), 4f))
                                        } else TextStyle.Default,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Spacer(Modifier.height(2.dp))
                                    Text(
                                        text = modeSubtitle,
                                        fontSize = 11.sp,
                                        color = if (hasArtwork) Color.White.copy(alpha = 0.85f) else colors.secondaryText,
                                        style = if (hasArtwork) {
                                            TextStyle(shadow = Shadow(Color.Black.copy(alpha = 0.45f), Offset(0f, 1f), 3f))
                                        } else TextStyle.Default,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }

                            Spacer(Modifier.height(14.dp))

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Button(
                                    onClick = { startRadar() },
                                    enabled = !isStarting,
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 40.dp),
                                    insideMargin = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                    colors = ButtonDefaults.buttonColorsPrimary(),
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        if (isStarting) {
                                            CircularProgressIndicator(
                                                modifier = Modifier.size(16.dp),
                                                color = scheme.onPrimary,
                                                strokeWidth = 2.dp,
                                            )
                                        } else {
                                            Image(
                                                imageVector = Icons.Default.PlayArrow,
                                                contentDescription = null,
                                                colorFilter = ColorFilter.tint(scheme.onPrimary),
                                                modifier = Modifier.size(16.dp),
                                            )
                                            Spacer(Modifier.width(6.dp))
                                            Text(
                                                text = "开始刷歌",
                                                fontSize = 13.sp,
                                                fontWeight = FontWeight.Medium,
                                                color = scheme.onPrimary,
                                            )
                                        }
                                    }
                                }

                                Button(
                                    onClick = { if (!isLoading) refreshBatch(retainCurrent = matchedPlayingIndex >= 0) },
                                    enabled = !isLoading,
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 40.dp),
                                    insideMargin = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                    colors = ButtonDefaults.buttonColors(),
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Image(
                                            imageVector = Icons.Default.Refresh,
                                            contentDescription = null,
                                            colorFilter = ColorFilter.tint(colors.onSurface),
                                            modifier = Modifier.size(16.dp),
                                        )
                                        Spacer(Modifier.width(6.dp))
                                        Text(
                                            text = "换一批",
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = colors.onSurface,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                if (songs.isEmpty() && isLoading) {
                    item(key = "radar_loading") {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 48.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            CircularProgressIndicator(color = scheme.primary)
                        }
                    }
                } else if (songs.isEmpty()) {
                    item(key = "radar_empty") {
                        Text(
                            text = "暂未获取到雷达歌曲，点击「换一批」重试",
                            color = colors.secondaryText,
                            fontSize = 13.sp,
                            modifier = Modifier.padding(horizontal = 24.dp, vertical = 32.dp),
                        )
                    }
                } else {
                    itemsIndexed(songs, key = { idx, item -> "${item.id}_$idx" }) { index, song ->
                        RadarSongRow(
                            song = song,
                            index = index,
                            isPlayingThis = playbackSnapshot.status == MusicSourcePlaybackStatus.Playing &&
                                (snapshotItem?.remoteId == song.id || snapshotItem?.title == song.title),
                            isResolvingThis = (playbackSnapshot.status == MusicSourcePlaybackStatus.Resolving ||
                                playbackSnapshot.status == MusicSourcePlaybackStatus.Preparing) &&
                                (snapshotItem?.remoteId == song.id || snapshotItem?.title == song.title),
                            onClick = { playAt(songs, index) },
                        )
                    }
                }
            }

            // 顶部悬浮返回栏（对齐 GuessYouLikePage）
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .rawStableStatusBarsPadding()
                    .padding(horizontal = 8.dp, vertical = 6.dp)
                    .height(48.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(
                    onClick = onBack,
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(
                            if (hasArtwork && !isScrolledPastHero) Color.Black.copy(alpha = 0.28f)
                            else Color.Transparent,
                        ),
                ) {
                    Icon(
                        imageVector = MiuixIcons.Regular.Back,
                        contentDescription = null,
                        tint = if (hasArtwork && !isScrolledPastHero) Color.White else colors.onSurface,
                    )
                }
                Spacer(Modifier.width(6.dp))
                Text(
                    text = "刷歌模式",
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (hasArtwork && !isScrolledPastHero) Color.White else colors.onSurface,
                    style = if (hasArtwork && !isScrolledPastHero) {
                        TextStyle(shadow = Shadow(Color.Black.copy(alpha = 0.45f), Offset(0f, 1f), 4f))
                    } else TextStyle.Default,
                )
            }
        }
    }
}

@Composable
private fun RadarSongRow(
    song: OnlineSongItem,
    index: Int,
    isPlayingThis: Boolean,
    isResolvingThis: Boolean,
    onClick: () -> Unit,
) {
    val scheme = MiuixTheme.colorScheme
    val colors = themeColors()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(44.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(scheme.surfaceContainer),
            contentAlignment = Alignment.Center,
        ) {
            val cover = song.coverUrl
            if (!cover.isNullOrBlank()) {
                BitmapImage(
                    key = cover,
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                    targetWidth = 120,
                    targetHeight = 120,
                    showDefaultArtwork = false,
                )
            } else {
                Text(
                    text = "${index + 1}",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    color = colors.secondaryText,
                )
            }
        }

        Spacer(Modifier.width(12.dp))

        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = song.title,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Normal,
                    color = if (isPlayingThis || isResolvingThis) scheme.primary else colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (song.isVip) {
                    Spacer(Modifier.width(6.dp))
                    Box(
                        modifier = Modifier
                            .border(0.5.dp, scheme.primary, RoundedCornerShape(3.dp))
                            .padding(horizontal = 3.dp, vertical = 0.5.dp),
                    ) {
                        Text(
                            text = "VIP",
                            fontSize = 9.sp,
                            fontWeight = FontWeight.Bold,
                            color = scheme.primary,
                        )
                    }
                }
            }

            Spacer(Modifier.height(3.dp))

            Text(
                text = "${song.artist} · ${song.album.ifBlank { "单曲" }}",
                fontSize = 11.sp,
                color = colors.secondaryText,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        if (isResolvingThis) {
            Spacer(Modifier.width(8.dp))
            CircularProgressIndicator(
                modifier = Modifier.size(16.dp),
                strokeWidth = 2.dp,
                color = scheme.primary,
            )
        }
    }
}
