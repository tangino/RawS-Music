package com.rawsmusic.ui.playlist

import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.widthIn

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.zIndex
import com.rawsmusic.core.ui.scene.LocalSceneChromeAlpha
import com.rawsmusic.core.ui.widget.ActivityOverlayBackOwner
import com.rawsmusic.core.ui.widget.RawMiuixOverlayDialog
import top.yukonga.miuix.kmp.window.WindowDialog
import top.yukonga.miuix.kmp.basic.Button as MiuixButton
import top.yukonga.miuix.kmp.basic.ButtonDefaults as MiuixButtonDefaults
import top.yukonga.miuix.kmp.basic.TextButton as MiuixTextButton
import top.yukonga.miuix.kmp.basic.TextField as MiuixTextField
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rawsmusic.R
import com.rawsmusic.core.common.model.AudioFile
import com.rawsmusic.core.common.model.DISLIKED_PLAYLIST_ID
import com.rawsmusic.core.common.model.UserPlaylist
import com.rawsmusic.core.common.model.isOnlineSongKey
import com.rawsmusic.core.common.model.playlistIdentityKey
import com.rawsmusic.core.common.prefs.PlayedPlaylistEntry
import com.rawsmusic.core.common.prefs.PlayedPlaylistManager
import com.rawsmusic.core.common.ui.AppNoticeBus
import com.rawsmusic.core.common.ui.AppNoticeIcon
import com.rawsmusic.core.ui.scene.LocalRawWindowLayoutProfile
import com.rawsmusic.core.ui.scene.NavScene
import com.rawsmusic.core.ui.scene.bottomChromeNestedScroll
import com.rawsmusic.core.ui.scene.pages.LibraryListScaffold
import com.rawsmusic.core.ui.widget.bitmaps.BitmapImage
import com.rawsmusic.core.ui.widget.virtuallist.ComposeVirtualList
import com.rawsmusic.core.ui.widget.virtuallist.ComposeVirtualListState
import com.rawsmusic.core.ui.widget.virtuallist.LocalReferenceLibraryProviderPublicationOnly
import com.rawsmusic.core.ui.widget.virtuallist.LocalVirtualListCustomProvider
import com.rawsmusic.core.ui.widget.virtuallist.VirtualListCustomProvider
import com.rawsmusic.core.ui.widget.virtuallist.rememberComposeVirtualListState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import com.rawsmusic.module.data.db.entity.OnlinePlaylistFavoriteEntity
import com.rawsmusic.module.data.prefs.AppPreferences
import com.rawsmusic.module.data.prefs.PlaylistGroupStore
import com.rawsmusic.module.data.prefs.PlaylistSourceCounts
import com.rawsmusic.module.data.prefs.PlaylistStore
import com.rawsmusic.module.data.repository.MusicRepository
import com.rawsmusic.module.data.repository.SongAttitudeRepository
import com.rawsmusic.module.data.source.playback.MusicSourceDownloadController
import com.rawsmusic.module.data.source.playback.MusicSourceDownloadStatus
import com.rawsmusic.module.online.model.OnlinePlatform
import com.rawsmusic.module.online.model.OnlinePlaylist
import com.rawsmusic.module.online.playback.OnlinePlaybackLauncher
import com.rawsmusic.module.online.playback.OnlineSourceMediaMapper
import com.rawsmusic.module.online.repository.OnlineMusicRepository
import com.rawsmusic.module.online.repository.QQPrivateRecommendRepository
import com.rawsmusic.module.online.store.OnlinePlaylistFavoriteStore
import com.rawsmusic.ui.settings.appFontFamily
import com.rawsmusic.ui.settings.themeColors
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.icon.extended.CloudFill

/**
 * 歌单列表主界面，采用 OrBitPlayer 的高质感歌单布局风格：
 * 1. 顶部二级分类 Chip 导航轨道（全部、自定义分组、本地、网易云、QQ音乐、酷狗、酷我、咪咕，带平台彩色圆点、数量 Badge，右侧新建分组与管理微按钮）；
 * 2. 当前播放歌单专属置顶卡片（CurrentPlayedPlaylistCard）与上次播放置顶卡片（PreviousPlayedPlaylistCard）；
 * 3. 本地歌单与各平台收藏歌单分组折叠卡片列表（对应主题色 4dp 竖条、数量 Badge、右侧“导入歌单/新建歌单/去广场”快捷操作、平滑旋转折叠箭头）；
 * 4. 精致横向条形卡片（左侧封面 54~60dp，中间标题与 [本地]/[网络]/[混合]/[网易云音乐] 标签徽标、首数统计，右侧快捷播放圆形按钮与独立 ⋮ 更多菜单）。
 */
@Composable
fun PlaylistScreen(
    playlistStore: PlaylistStore,
    librarySongs: List<AudioFile> = emptyList(),
    isPlaying: Boolean = false,
    onTogglePlayEngine: () -> Unit = {},
    onBack: () -> Unit,
    virtualListState: ComposeVirtualListState? = null,
    onPlaylistClick: (String, String) -> Unit,
    onOnlinePlaylistClick: (OnlinePlatform, String) -> Unit = { _, _ -> },
    onNavigateToOnlineSquare: (OnlinePlatform) -> Unit = {},
    onPlayLocalPlaylist: (UserPlaylist) -> Unit = {},
    onPlayOnlinePlaylist: (OnlinePlaylistFavoriteEntity) -> Unit = {},
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val colors = themeColors()

    val playlists by playlistStore.playlists.collectAsState()
    val matchCacheVersion by playlistStore.matchCacheVersion.collectAsState()
    val downloadTasks by MusicSourceDownloadController.tasks.collectAsState()
    val completedDownloadCount = remember(downloadTasks) {
        downloadTasks.count { it.status == MusicSourceDownloadStatus.Completed }
    }
    val onlineFavorites by OnlinePlaylistFavoriteStore.favorites.collectAsState()
    val allLibrarySongs = if (librarySongs.isNotEmpty()) librarySongs else MusicRepository.songs.collectAsState().value

    // 首帧 O(1) 纯内存预览已命中快照的统计，随后后台一次性共享全库索引多核并行补齐未命中歌单
    val initialSourceCounts = remember(playlists, allLibrarySongs) {
        playlistStore.peekAllCachedSourceCounts(playlists, allLibrarySongs)
    }
    val playlistSourceCountsMap by produceState<Map<String, PlaylistSourceCounts>>(
        initialValue = initialSourceCounts,
        playlists,
        allLibrarySongs,
        matchCacheVersion,
        completedDownloadCount,
    ) {
        val instant = playlistStore.peekAllCachedSourceCounts(playlists, allLibrarySongs)
        if (instant.size == playlists.size && instant.isNotEmpty()) {
            value = instant
            return@produceState
        }
        if (instant.isNotEmpty() && value.isEmpty()) {
            value = instant
        }
        value = playlistStore.computeAllPlaylistSourceCounts(playlists, allLibrarySongs)
    }
    val dislikedKeys by SongAttitudeRepository.dislikedKeys.collectAsState()
    val onlineFavoriteKeys by SongAttitudeRepository.onlineFavoriteKeys.collectAsState()
    val playlistGroups by PlaylistGroupStore.groups.collectAsState()
    val playlistGroupMap by PlaylistGroupStore.playlistGroups.collectAsState()

    // 当前播放歌单 & 上次播放歌单
    val currentPlayedPlaylist by PlayedPlaylistManager.currentPlaylist.collectAsState()
    val previousPlayedPlaylist by PlayedPlaylistManager.previousPlaylist.collectAsState()

    // QQ 音乐私荐歌单
    val qqPrivateRepo = remember { QQPrivateRecommendRepository.getInstance() }
    val privatePlaylists by qqPrivateRepo.playlists.collectAsState()
    val privateSectionTitle by qqPrivateRepo.sectionTitle.collectAsState()
    val isPrivateRefreshing by qqPrivateRepo.isRefreshing.collectAsState()

    LaunchedEffect(Unit) {
        qqPrivateRepo.loadIfNeeded()
    }

    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            SongAttitudeRepository.refresh(context)
            PlaylistGroupStore.refresh(context)
            OnlinePlaylistFavoriteStore.refresh(context)

            // 自愈检查：清理 song_attitude 表中已经不存在于 FAVORITES 歌单的孤儿在线喜欢记录
            val favPlaylist = playlistStore.playlists.value.firstOrNull { it.isFavorites }
            val validFavoriteKeys = favPlaylist?.songs?.map { it.key }?.toSet().orEmpty()
            val orphanOnlineKeys = SongAttitudeRepository.onlineFavoriteKeys.value.filterNot { it in validFavoriteKeys }
            if (orphanOnlineKeys.isNotEmpty()) {
                SongAttitudeRepository.setOnlineFavorites(context, orphanOnlineKeys, false)
            }
        }
    }

    // 按需提取当前各歌单首曲所关心的 songId，避免在全量曲库（如数千首）上做无意义的 O(N) 遍历
    val neededCoverSongIds = remember(playlists) {
        val set = HashSet<Long>()
        for (pl in playlists) {
            pl.songs.firstOrNull()?.let { set.add(it.id) }
        }
        set
    }
    val songCoverMap = remember(allLibrarySongs, neededCoverSongIds) {
        if (neededCoverSongIds.isEmpty()) {
            emptyMap()
        } else {
            val map = HashMap<Long, String>(neededCoverSongIds.size)
            for (song in allLibrarySongs) {
                if (song.id in neededCoverSongIds) {
                    val cover = song.coverKey.ifBlank { song.albumArtPath }
                    if (cover.isNotBlank()) {
                        map[song.id] = cover
                    }
                    if (map.size == neededCoverSongIds.size) break
                }
            }
            map
        }
    }

    // 弹窗状态
    var createDialog by remember { mutableStateOf(false) }
    var creatingPlaylist by remember { mutableStateOf(false) }
    var importDialog by remember { mutableStateOf(false) }
    var exportTargetPlaylist by remember { mutableStateOf<UserPlaylist?>(null) }
    var renameTarget by remember { mutableStateOf<UserPlaylist?>(null) }
    var deleteTarget by remember { mutableStateOf<UserPlaylist?>(null) }
    var clearDislikesConfirm by remember { mutableStateOf(false) }
    var showCloudPlaylistSyncDialog by remember { mutableStateOf(false) }
    val groupChrome = rememberPlaylistGroupChromeState()

    // 布局模式：仅在非 Compact 紧凑宽度（屏幕宽度 >= 600dp 的大屏/平板/展开态）才采用双列布局，手机单列
    val windowLayoutProfile = LocalRawWindowLayoutProfile.current
    val useTabletLayout = windowLayoutProfile.widthClass != com.rawsmusic.core.ui.scene.RawWindowWidthClass.Compact

    // 喜欢与踩伪歌单（列表展示仅按需提取轻量信息，不遍历全库歌曲生成完整内存实体）
    val favoriteKeyCount = remember(playlists) {
        playlists.firstOrNull { it.isFavorites }?.songs?.size ?: 0
    }
    val favPlaylistEntity = remember(playlists) { playlists.firstOrNull { it.isFavorites } }
    val disPlaylistEntity = remember(playlists) { playlists.firstOrNull { it.id == DISLIKED_PLAYLIST_ID } }
    val favFirstCover = remember(favPlaylistEntity, songCoverMap) {
        favPlaylistEntity?.songs?.firstOrNull()?.let { s ->
            s.albumArtPath.ifBlank { songCoverMap[s.id] }
        }
    }
    val disFirstCover = remember(disPlaylistEntity, dislikedKeys, allLibrarySongs, songCoverMap) {
        disPlaylistEntity?.songs?.firstOrNull()?.let { s ->
            s.albumArtPath.ifBlank { songCoverMap[s.id] }
        } ?: allLibrarySongs.firstOrNull { it.playlistIdentityKey() in dislikedKeys }?.let { it.coverKey.ifBlank { it.albumArtPath } }
    }
    val favTitle = stringResource(R.string.playlist_attitude_favorites_title)
    val disTitle = stringResource(R.string.playlist_attitude_disliked_title)

    val filteredLocalPlaylists = remember(playlists) { playlists.filterNot { it.isFavorites || it.isDisliked } }
    val allGroupNames = remember(playlistGroups) {
        playlistGroups.map { it.name }.ifEmpty { listOf(DEFAULT_PLAYLIST_GROUP) }
    }

    // 各平台在线歌单拆分
    val neteaseFavorites = remember(onlineFavorites) { onlineFavorites.filter { it.platform.equals("NETEASE", ignoreCase = true) } }
    val qqFavorites = remember(onlineFavorites) { onlineFavorites.filter { it.platform.equals("QQ", ignoreCase = true) } }
    val kugouFavorites = remember(onlineFavorites) { onlineFavorites.filter { it.platform.equals("KUGOU", ignoreCase = true) } }
    val kuwoFavorites = remember(onlineFavorites) { onlineFavorites.filter { it.platform.equals("KUWO", ignoreCase = true) } }
    val miguFavorites = remember(onlineFavorites) { onlineFavorites.filter { it.platform.equals("MIGU", ignoreCase = true) } }

    // 二级分类导航 Chips 构造
    var selectedPlaylistGroup by remember { mutableStateOf("ALL") }
    val localTotalCount = filteredLocalPlaylists.size
    val totalPlaylistsCount = localTotalCount + onlineFavorites.size
    val totalSongsCount = playlists.sumOf { it.songs.size } + onlineFavorites.sumOf { it.trackCount }

    val allGroupSongCounts = remember(filteredLocalPlaylists, onlineFavorites, playlistGroupMap, playlistGroups) {
        val localGroupCounts = filteredLocalPlaylists.groupingBy { playlistGroupMap[it.id] ?: DEFAULT_PLAYLIST_GROUP }.eachCount()
        val onlineGroupCounts = onlineFavorites.groupingBy { it.groupName }.eachCount()
        playlistGroups.associate { grp ->
            grp.name to ((localGroupCounts[grp.name] ?: 0) + (onlineGroupCounts[grp.name] ?: 0))
        }
    }

    val filterCategories = remember(playlistGroups, allGroupSongCounts, localTotalCount, totalPlaylistsCount, neteaseFavorites.size, qqFavorites.size, kugouFavorites.size, kuwoFavorites.size, miguFavorites.size) {
        buildList {
            add(Triple("ALL", "全部", totalPlaylistsCount))
            // 用户自定义分组：所有自建分组全部展示（绝对排除系统默认占位分组，即使歌单数为0也展示，新建立即可见）
            playlistGroups.forEach { grp ->
                if (grp.name != DEFAULT_PLAYLIST_GROUP) {
                    val count = allGroupSongCounts[grp.name] ?: 0
                    add(Triple("GRP:${grp.name}", grp.name, count))
                }
            }
            if (localTotalCount > 0) {
                add(Triple("LOCAL", "本地", localTotalCount))
            }
            if (neteaseFavorites.isNotEmpty()) {
                add(Triple("NETEASE", "网易云", neteaseFavorites.size))
            }
            if (qqFavorites.isNotEmpty()) {
                add(Triple("QQ", "QQ音乐", qqFavorites.size))
            }
            if (kugouFavorites.isNotEmpty()) {
                add(Triple("KUGOU", "酷狗", kugouFavorites.size))
            }
            if (kuwoFavorites.isNotEmpty()) {
                add(Triple("KUWO", "酷我", kuwoFavorites.size))
            }
            if (miguFavorites.isNotEmpty()) {
                add(Triple("MIGU", "咪咕", miguFavorites.size))
            }
        }
    }

    // 分组折叠状态：存储已折叠的 groupKey，如 "LOCAL", "NETEASE", "QQ" 等
    var collapsedGroups by remember { mutableStateOf(setOf<String>()) }

    // 计算当前筛选下的本地与在线歌单集合（提到外层 remember 提升性能）
    val targetCustomGroupName = if (selectedPlaylistGroup.startsWith("GRP:")) selectedPlaylistGroup.removePrefix("GRP:") else null
    val currentLocalList = remember(filteredLocalPlaylists, selectedPlaylistGroup, targetCustomGroupName, playlistGroupMap) {
        when {
            targetCustomGroupName != null -> filteredLocalPlaylists.filter { (playlistGroupMap[it.id] ?: DEFAULT_PLAYLIST_GROUP) == targetCustomGroupName }
            selectedPlaylistGroup in listOf("ALL", "LOCAL") -> filteredLocalPlaylists
            else -> emptyList()
        }
    }
    val showFavInCurrent = (selectedPlaylistGroup in listOf("ALL", "LOCAL")) && favoriteKeyCount > 0
    val showDislikedInCurrent = (selectedPlaylistGroup in listOf("ALL", "LOCAL")) && dislikedKeys.isNotEmpty()
    val activeLocalCount = currentLocalList.size + (if (showFavInCurrent) 1 else 0) + (if (showDislikedInCurrent) 1 else 0)

    val currentNeteaseList = remember(neteaseFavorites, selectedPlaylistGroup, targetCustomGroupName) {
        when {
            targetCustomGroupName != null -> neteaseFavorites.filter { it.groupName == targetCustomGroupName }
            selectedPlaylistGroup in listOf("ALL", "NETEASE") -> neteaseFavorites
            else -> emptyList()
        }
    }
    val currentQqList = remember(qqFavorites, selectedPlaylistGroup, targetCustomGroupName) {
        when {
            targetCustomGroupName != null -> qqFavorites.filter { it.groupName == targetCustomGroupName }
            selectedPlaylistGroup in listOf("ALL", "QQ") -> qqFavorites
            else -> emptyList()
        }
    }
    val currentKugouList = remember(kugouFavorites, selectedPlaylistGroup, targetCustomGroupName) {
        when {
            targetCustomGroupName != null -> kugouFavorites.filter { it.groupName == targetCustomGroupName }
            selectedPlaylistGroup in listOf("ALL", "KUGOU") -> kugouFavorites
            else -> emptyList()
        }
    }
    val currentKuwoList = remember(kuwoFavorites, selectedPlaylistGroup, targetCustomGroupName) {
        when {
            targetCustomGroupName != null -> kuwoFavorites.filter { it.groupName == targetCustomGroupName }
            selectedPlaylistGroup in listOf("ALL", "KUWO") -> kuwoFavorites
            else -> emptyList()
        }
    }
    val currentMiguList = remember(miguFavorites, selectedPlaylistGroup, targetCustomGroupName) {
        when {
            targetCustomGroupName != null -> miguFavorites.filter { it.groupName == targetCustomGroupName }
            selectedPlaylistGroup in listOf("ALL", "MIGU") -> miguFavorites
            else -> emptyList()
        }
    }

    val currentTotalVisible = activeLocalCount + currentNeteaseList.size + currentQqList.size + currentKugouList.size + currentKuwoList.size + currentMiguList.size

    // 顶栏下方「歌单管理工具条」显隐状态（持久化至 MMKV）
    var showHeaderToolbar by remember {
        mutableStateOf(AppPreferences.UI.playlistHeaderToolbarVisible)
    }
    var showHeaderCover by remember {
        mutableStateOf(AppPreferences.UI.playlistHeaderCoverVisible)
    }
    // 歌单布局模式：false=现有横条列表，true=播放页同款大封面网格（大小屏均有效）
    var useGridCardLayout by remember {
        mutableStateOf(AppPreferences.UI.playlistGridCardLayout)
    }
    val screenWidthDp = LocalConfiguration.current.screenWidthDp
    val gridColumnCount = remember(screenWidthDp, useTabletLayout) {
        when {
            !useTabletLayout || screenWidthDp < 600 -> 2
            screenWidthDp < 900 -> 4
            else -> 5
        }
    }
    // 估算单张 1:1 封面网格卡片高度 + 外层上下间距，纳入系统字体缩放与中文行高余量，确保小屏下底部歌曲数量绝不被裁切
    val fontScale = androidx.compose.ui.platform.LocalDensity.current.fontScale.coerceAtLeast(1f)
    val gridRowHeightDp = remember(screenWidthDp, useTabletLayout, gridColumnCount, fontScale) {
        val sideRailWidth = if (useTabletLayout) 184f else 0f
        val horizontalPadding = if (useTabletLayout) 32f else 24f
        val contentWidth = (screenWidthDp - sideRailWidth - horizontalPadding).coerceAtLeast(240f)
        val totalGap = 10f * (gridColumnCount - 1)
        val cardWidth = (contentWidth - totalGap) / gridColumnCount.toFloat()
        // 封面 (cardWidth - 16dp) + 卡片上下内边距 16dp + 间距 9dp + 标题/数量双行 (40dp * fontScale) + 行间距与安全余量 22dp
        (cardWidth + 31f + 40f * fontScale).dp
    }
    val headerCoverVisibilityAlpha by animateFloatAsState(
        targetValue = if (showHeaderCover) 1f else 0f,
        animationSpec = tween(220),
        label = "playlistHeaderCoverAlpha",
    )
    val toolbarToggleRotation by animateFloatAsState(
        targetValue = if (showHeaderToolbar) 180f else 0f,
        animationSpec = tween(200),
        label = "playlistToolbarToggleRotation",
    )

    // 从所有有封面的本地/网络歌单中随机抽取一张作为 Header 背景封面（进入页面后保持稳定，不随重组闪烁）
    val headerCoverCandidates = remember(playlists, onlineFavorites, songCoverMap) {
        buildList {
            for (pl in playlists) {
                if (pl.isDisliked) continue
                val cover = pl.coverUrl?.takeIf { it.isNotBlank() }
                    ?: pl.songs.firstOrNull()?.let { first ->
                        first.albumArtPath.ifBlank { songCoverMap[first.id].orEmpty() }
                    }?.takeIf { it.isNotBlank() }
                if (!cover.isNullOrBlank()) add(cover)
            }
            for (fav in onlineFavorites) {
                if (fav.coverUrl.isNotBlank()) add(fav.coverUrl)
            }
        }.distinct()
    }
    var randomHeaderCoverKey by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(headerCoverCandidates) {
        if (headerCoverCandidates.isEmpty()) {
            randomHeaderCoverKey = null
        } else if (randomHeaderCoverKey == null || randomHeaderCoverKey !in headerCoverCandidates) {
            randomHeaderCoverKey = headerCoverCandidates.random()
        }
    }

    // 顶栏右侧快捷操作（统一液态玻璃胶囊单行排布，视觉紧凑对齐）
    val headerTrailingAction: @Composable () -> Unit = {
        Row(
            modifier = Modifier
                .padding(top = 4.dp, end = 4.dp)
                .height(34.dp)
                .clip(RoundedCornerShape(999.dp))
                .background(colors.onSurface.copy(alpha = 0.06f))
                .border(0.6.dp, colors.onSurface.copy(alpha = 0.10f), RoundedCornerShape(999.dp))
                .padding(horizontal = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            // 歌单管理工具条显示/隐藏按钮
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(CircleShape)
                    .background(
                        if (showHeaderToolbar) colors.onSurface.copy(alpha = 0.12f)
                        else Color.Transparent,
                    )
                    .clickable {
                        val next = !showHeaderToolbar
                        showHeaderToolbar = next
                        AppPreferences.UI.playlistHeaderToolbarVisible = next
                    },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Default.KeyboardArrowDown,
                    contentDescription = stringResource(
                        if (showHeaderToolbar) R.string.playlist_toolbar_hide else R.string.playlist_toolbar_show,
                    ),
                    tint = if (showHeaderToolbar) colors.primary else colors.onSurface.copy(alpha = 0.82f),
                    modifier = Modifier
                        .size(18.dp)
                        .rotate(toolbarToggleRotation),
                )
            }
            // Header 封面背景显示/隐藏按钮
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
            // 歌单布局切换按钮（现有横条布局 ↔ 播放页同款大封面网格布局）
            PlaylistLayoutToggleButton(
                isGridLayout = useGridCardLayout,
                activeTint = colors.primary,
                inactiveTint = colors.onSurface.copy(alpha = 0.82f),
                activeBg = colors.onSurface.copy(alpha = 0.12f),
                onToggle = {
                    val next = !useGridCardLayout
                    useGridCardLayout = next
                    AppPreferences.UI.playlistGridCardLayout = next
                },
            )
            // 歌单多端云同步
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(CircleShape)
                    .clickable { showCloudPlaylistSyncDialog = true },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = top.yukonga.miuix.kmp.icon.MiuixIcons.Regular.CloudFill,
                    contentDescription = "歌单多端云同步",
                    tint = colors.primary,
                    modifier = Modifier.size(18.dp),
                )
            }
            if (dislikedKeys.isNotEmpty()) {
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(CircleShape)
                        .clickable { clearDislikesConfirm = true },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_delete_bin_6_fill),
                        contentDescription = stringResource(R.string.playlist_attitude_clear_dislikes),
                        tint = colors.onSurface.copy(alpha = 0.85f),
                        modifier = Modifier.size(17.dp),
                    )
                }
            }
        }
    }

    // 处理收藏的在线歌单导出为本地歌单
    val handleImportOnlineToLocal: (OnlinePlaylistFavoriteEntity) -> Unit = { op ->
        scope.launch {
            AppNoticeBus.post("正在导出为本地歌单...", AppNoticeIcon.PLAYLIST)
            val platform = OnlinePlatform.fromId(op.platform)
            if (platform != null) {
                val repo = OnlineMusicRepository.getInstance()
                repo.getPlaylistDetail(op.remoteId, platform).onSuccess { (detail, songs) ->
                    val baseTitle = detail.title.ifBlank { op.title }.ifBlank { "在线歌单" }
                    var pl = playlistStore.createPlaylist(baseTitle)
                    if (pl == null) {
                        for (suffix in 2..20) {
                            pl = playlistStore.createPlaylist("$baseTitle ($suffix)")
                            if (pl != null) break
                        }
                    }
                    if (pl != null) {
                        val playlistSongs = songs.map { OnlineSourceMediaMapper.toUserPlaylistSong(it) }
                        playlistStore.addOnlineSongsToPlaylistAndReportAddedKeys(pl.id, playlistSongs)
                        AppNoticeBus.post("已成功导出为本地歌单「${pl.name}」", AppNoticeIcon.PLAYLIST)
                    } else {
                        AppNoticeBus.error("创建本地歌单失败")
                    }
                }.onFailure {
                    AppNoticeBus.error("导出歌单失败: ${it.localizedMessage}")
                }
            }
        }
    }

    val listState = virtualListState ?: rememberComposeVirtualListState("playlists")

    // 构建虚拟条目模型
    val virtualRows = remember(
        activeLocalCount,
        collapsedGroups,
        useTabletLayout,
        useGridCardLayout,
        gridColumnCount,
        showFavInCurrent,
        showDislikedInCurrent,
        currentLocalList,
        selectedPlaylistGroup,
        currentNeteaseList,
        currentQqList,
        currentKugouList,
        currentKuwoList,
        currentMiguList,
        privatePlaylists,
        isPrivateRefreshing,
    ) {
        buildList<PlaylistVirtualItem> {
            // 1. 本地歌单
            if (activeLocalCount > 0) {
                val isLocalCollapsed = collapsedGroups.contains("LOCAL")
                add(PlaylistVirtualItem.LocalSectionHeader(activeLocalCount, isLocalCollapsed))

                if (!isLocalCollapsed) {
                    if (useGridCardLayout) {
                        val gridEntries = buildList<LocalGridCardEntry> {
                            if (showFavInCurrent) add(LocalGridCardEntry.Favorites)
                            if (showDislikedInCurrent) add(LocalGridCardEntry.Disliked)
                            currentLocalList.forEach { pl ->
                                add(LocalGridCardEntry.User(pl))
                            }
                        }
                        gridEntries.chunked(gridColumnCount).forEach { chunk ->
                            add(PlaylistVirtualItem.LocalGridRow(chunk))
                        }
                    } else if (useTabletLayout) {
                        if (showFavInCurrent && showDislikedInCurrent) {
                            add(PlaylistVirtualItem.AttitudeRow(showFav = true, showDisliked = true, isDualTablet = true))
                        } else {
                            if (showFavInCurrent) add(PlaylistVirtualItem.AttitudeRow(showFav = true, showDisliked = false, isDualTablet = false))
                            if (showDislikedInCurrent) add(PlaylistVirtualItem.AttitudeRow(showFav = false, showDisliked = true, isDualTablet = false))
                        }
                        currentLocalList.chunked(2).forEach { chunk ->
                            add(PlaylistVirtualItem.LocalPlaylistRow(chunk))
                        }
                    } else {
                        if (showFavInCurrent) add(PlaylistVirtualItem.AttitudeRow(showFav = true, showDisliked = false, isDualTablet = false))
                        if (showDislikedInCurrent) add(PlaylistVirtualItem.AttitudeRow(showFav = false, showDisliked = true, isDualTablet = false))
                        currentLocalList.forEach { pl ->
                            add(PlaylistVirtualItem.LocalPlaylistRow(listOf(pl)))
                        }
                    }
                }
            }

            // 2. 各平台在线收藏歌单
            val platformsWithFavorites = listOf(
                Triple(OnlinePlatform.NETEASE, currentNeteaseList, Color(0xFFE60026)),
                Triple(OnlinePlatform.QQ, currentQqList, Color(0xFF1ECF96)),
                Triple(OnlinePlatform.KUGOU, currentKugouList, Color(0xFF0088FF)),
                Triple(OnlinePlatform.KUWO, currentKuwoList, Color(0xFFFF9500)),
                Triple(OnlinePlatform.MIGU, currentMiguList, Color(0xFFE91E63))
            )

            platformsWithFavorites.forEach { (platform, favList, brandColor) ->
                val groupKey = platform.name.uppercase()
                val shouldRenderPlatform = (selectedPlaylistGroup == "ALL" && favList.isNotEmpty()) ||
                        (selectedPlaylistGroup == groupKey) ||
                        (selectedPlaylistGroup.startsWith("GRP:") && favList.isNotEmpty())

                if (shouldRenderPlatform && favList.isNotEmpty()) {
                    val isPlatformCollapsed = collapsedGroups.contains(groupKey)
                    val platformDisplayName = when (platform) {
                        OnlinePlatform.NETEASE -> "网易云音乐"
                        OnlinePlatform.QQ -> "QQ 音乐"
                        OnlinePlatform.KUGOU -> "酷狗音乐"
                        OnlinePlatform.KUWO -> "酷我音乐"
                        OnlinePlatform.MIGU -> "咪咕音乐"
                    }
                    add(
                        PlaylistVirtualItem.OnlineSectionHeader(
                            platform = platform,
                            displayName = platformDisplayName,
                            count = favList.size,
                            brandColor = brandColor,
                            isCollapsed = isPlatformCollapsed,
                        )
                    )

                    if (!isPlatformCollapsed) {
                        if (useGridCardLayout) {
                            favList.chunked(gridColumnCount).forEach { chunk ->
                                add(PlaylistVirtualItem.OnlinePlaylistRow(platform, brandColor, chunk))
                            }
                        } else if (useTabletLayout) {
                            favList.chunked(2).forEach { chunk ->
                                add(PlaylistVirtualItem.OnlinePlaylistRow(platform, brandColor, chunk))
                            }
                        } else {
                            favList.forEach { entity ->
                                add(PlaylistVirtualItem.OnlinePlaylistRow(platform, brandColor, listOf(entity)))
                            }
                        }
                    }
                }

                // 3. QQ 音乐私荐歌单（紧随 QQ 音乐收藏歌单之后排布）
                if (platform == OnlinePlatform.QQ) {
                    val shouldShowPrivate = (selectedPlaylistGroup in listOf("ALL", "QQ") || selectedPlaylistGroup.startsWith("GRP:")) && privatePlaylists.isNotEmpty()
                    if (shouldShowPrivate) {
                        val isPrivateCollapsed = collapsedGroups.contains("QQ_PRIVATE_RECOMMEND")
                        add(PlaylistVirtualItem.PrivateRecommendHeader(isRefreshing = isPrivateRefreshing, isCollapsed = isPrivateCollapsed))
                        if (!isPrivateCollapsed) {
                            if (useGridCardLayout) {
                                privatePlaylists.chunked(gridColumnCount).forEach { chunk ->
                                    add(PlaylistVirtualItem.PrivateRecommendRow(chunk))
                                }
                            } else if (useTabletLayout) {
                                privatePlaylists.chunked(2).forEach { chunk ->
                                    add(PlaylistVirtualItem.PrivateRecommendRow(chunk))
                                }
                            } else {
                                privatePlaylists.forEach { pl ->
                                    add(PlaylistVirtualItem.PrivateRecommendRow(listOf(pl)))
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    val playlistVirtualSongs = remember(virtualRows, useGridCardLayout) {
        val layoutOffset = if (useGridCardLayout) 90000000L else 0L
        virtualRows.mapIndexed { index, item ->
            val identity = layoutOffset + when (item) {
                is PlaylistVirtualItem.LocalSectionHeader -> 1000000L + item.count * 31L + if (item.isCollapsed) 1L else 0L
                is PlaylistVirtualItem.AttitudeRow -> 2000000L + if (item.showFav) 10L else 0L + if (item.showDisliked) 1L else 0L
                is PlaylistVirtualItem.LocalGridRow -> 2500000L + item.entries.fold(17L) { acc, entry ->
                    acc * 31L + when (entry) {
                        LocalGridCardEntry.Favorites -> 101
                        LocalGridCardEntry.Disliked -> 202
                        is LocalGridCardEntry.User -> entry.playlist.id.hashCode()
                    }
                }
                is PlaylistVirtualItem.LocalPlaylistRow -> 3000000L + item.playlists.fold(17L) { acc, pl -> acc * 31L + pl.id.hashCode() }
                is PlaylistVirtualItem.OnlineSectionHeader -> 4000000L + item.platform.name.hashCode() * 31L + if (item.isCollapsed) 1L else 0L
                is PlaylistVirtualItem.OnlinePlaylistRow -> 5000000L + item.entities.fold(17L) { acc, e -> acc * 31L + e.remoteId.hashCode() }
                is PlaylistVirtualItem.PrivateRecommendHeader -> 6000000L + (if (item.isRefreshing) 10L else 0L) + (if (item.isCollapsed) 1L else 0L)
                is PlaylistVirtualItem.PrivateRecommendRow -> 7000000L + item.playlists.fold(17L) { acc, pl -> acc * 31L + pl.id.hashCode() }
            }
            AudioFile(
                id = Long.MIN_VALUE / 4L + identity,
                title = "Playlist virtual row $index",
                encodingFormat = "$PLAYLIST_VIRTUAL_ITEM_PREFIX$index",
            )
        }
    }

    val playlistCustomProvider = remember(
        virtualRows,
        useTabletLayout,
        collapsedGroups,
        colors,
        songCoverMap,
        playlistGroupMap,
        favTitle,
        favoriteKeyCount,
        favFirstCover,
        disTitle,
        dislikedKeys,
        disFirstCover,
        isPrivateRefreshing,
        useTabletLayout,
        useGridCardLayout,
        gridColumnCount,
        gridRowHeightDp,
    ) {
        VirtualListCustomProvider(
            itemHeight = { song, index ->
                val rowIndex = song.encodingFormat.removePrefix(PLAYLIST_VIRTUAL_ITEM_PREFIX).toIntOrNull() ?: index
                when (virtualRows.getOrNull(rowIndex)) {
                    is PlaylistVirtualItem.LocalSectionHeader,
                    is PlaylistVirtualItem.OnlineSectionHeader,
                    is PlaylistVirtualItem.PrivateRecommendHeader -> 50.dp
                    is PlaylistVirtualItem.LocalGridRow -> gridRowHeightDp
                    is PlaylistVirtualItem.AttitudeRow,
                    is PlaylistVirtualItem.LocalPlaylistRow,
                    is PlaylistVirtualItem.OnlinePlaylistRow,
                    is PlaylistVirtualItem.PrivateRecommendRow -> if (useGridCardLayout) {
                        gridRowHeightDp
                    } else if (useTabletLayout) {
                        112.dp
                    } else {
                        88.dp
                    }
                    null -> null
                }
            },
            handles = { song, _ -> song.encodingFormat.startsWith(PLAYLIST_VIRTUAL_ITEM_PREFIX) },
            content = { song, index, modifier ->
                val rowIndex = song.encodingFormat.removePrefix(PLAYLIST_VIRTUAL_ITEM_PREFIX).toIntOrNull() ?: index
                val item = virtualRows.getOrNull(rowIndex) ?: return@VirtualListCustomProvider
                Box(
                    modifier = modifier
                        .fillMaxWidth()
                        .padding(
                            horizontal = 16.dp,
                            vertical = if (useTabletLayout) 6.dp else 5.dp,
                        )
                ) {
                    when (item) {
                        is PlaylistVirtualItem.LocalSectionHeader -> {
                            PlaylistSectionHeader(
                                title = "本地歌单",
                                count = item.count,
                                accentColor = colors.primary,
                                isCollapsed = item.isCollapsed,
                                onToggleCollapse = {
                                    collapsedGroups = if (item.isCollapsed) collapsedGroups - "LOCAL" else collapsedGroups + "LOCAL"
                                },
                            )
                        }
                        is PlaylistVirtualItem.AttitudeRow -> {
                            if (item.isDualTablet) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    FavoritePlaylistItemCard(
                                        title = favTitle,
                                        songCount = favoriteKeyCount,
                                        coverKey = favFirstCover,
                                        onClick = { onPlaylistClick(ATTITUDE_FAVORITES_PLAYLIST_ID, favTitle) },
                                        onPlayAll = {
                                            val pl = attitudePlaylistView(context, playlistStore, allLibrarySongs, ATTITUDE_FAVORITES_PLAYLIST_ID, dislikedKeys)
                                            if (pl != null) onPlayLocalPlaylist(pl)
                                        },
                                        isLargeScreen = true,
                                        modifier = Modifier.weight(1f)
                                    )
                                    DislikedPlaylistItemCard(
                                        title = disTitle,
                                        songCount = dislikedKeys.size,
                                        coverKey = disFirstCover,
                                        onClick = { onPlaylistClick(ATTITUDE_DISLIKED_PLAYLIST_ID, disTitle) },
                                        onPlayAll = {
                                            val pl = attitudePlaylistView(context, playlistStore, allLibrarySongs, ATTITUDE_DISLIKED_PLAYLIST_ID, dislikedKeys)
                                            if (pl != null) onPlayLocalPlaylist(pl)
                                        },
                                        isLargeScreen = true,
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            } else if (item.showFav) {
                                FavoritePlaylistItemCard(
                                    title = favTitle,
                                    songCount = favoriteKeyCount,
                                    coverKey = favFirstCover,
                                    onClick = { onPlaylistClick(ATTITUDE_FAVORITES_PLAYLIST_ID, favTitle) },
                                    onPlayAll = {
                                        val pl = attitudePlaylistView(context, playlistStore, allLibrarySongs, ATTITUDE_FAVORITES_PLAYLIST_ID, dislikedKeys)
                                        if (pl != null) onPlayLocalPlaylist(pl)
                                    },
                                    isLargeScreen = useTabletLayout,
                                    modifier = Modifier.fillMaxWidth()
                                )
                            } else if (item.showDisliked) {
                                DislikedPlaylistItemCard(
                                    title = disTitle,
                                    songCount = dislikedKeys.size,
                                    coverKey = disFirstCover,
                                    onClick = { onPlaylistClick(ATTITUDE_DISLIKED_PLAYLIST_ID, disTitle) },
                                    onPlayAll = {
                                        val pl = attitudePlaylistView(context, playlistStore, allLibrarySongs, ATTITUDE_DISLIKED_PLAYLIST_ID, dislikedKeys)
                                        if (pl != null) onPlayLocalPlaylist(pl)
                                    },
                                    isLargeScreen = useTabletLayout,
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }
                        is PlaylistVirtualItem.LocalGridRow -> {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                item.entries.forEach { entry ->
                                    when (entry) {
                                        LocalGridCardEntry.Favorites -> {
                                            PlaylistPlayerStyleGridCard(
                                                title = favTitle,
                                                subtitle = stringResource(R.string.playlist_song_count, favoriteKeyCount),
                                                coverKey = favFirstCover,
                                                topTagText = null,
                                                accentColor = Color(0xFFFF3366),
                                                onClick = { onPlaylistClick(ATTITUDE_FAVORITES_PLAYLIST_ID, favTitle) },
                                                onAddToQueue = if (favoriteKeyCount > 0) {
                                                    {
                                                        val pl = attitudePlaylistView(context, playlistStore, allLibrarySongs, ATTITUDE_FAVORITES_PLAYLIST_ID, dislikedKeys)
                                                        if (pl != null) onPlayLocalPlaylist(pl)
                                                    }
                                                } else null,
                                                onPlayAll = if (favoriteKeyCount > 0) {
                                                    {
                                                        val pl = attitudePlaylistView(context, playlistStore, allLibrarySongs, ATTITUDE_FAVORITES_PLAYLIST_ID, dislikedKeys)
                                                        if (pl != null) onPlayLocalPlaylist(pl)
                                                    }
                                                } else null,
                                                modifier = Modifier.weight(1f),
                                            )
                                        }
                                        LocalGridCardEntry.Disliked -> {
                                            PlaylistPlayerStyleGridCard(
                                                title = disTitle,
                                                subtitle = stringResource(R.string.playlist_song_count, dislikedKeys.size),
                                                coverKey = disFirstCover,
                                                topTagText = null,
                                                accentColor = Color(0xFFE57373),
                                                onClick = { onPlaylistClick(ATTITUDE_DISLIKED_PLAYLIST_ID, disTitle) },
                                                onAddToQueue = if (dislikedKeys.isNotEmpty()) {
                                                    {
                                                        val pl = attitudePlaylistView(context, playlistStore, allLibrarySongs, ATTITUDE_DISLIKED_PLAYLIST_ID, dislikedKeys)
                                                        if (pl != null) onPlayLocalPlaylist(pl)
                                                    }
                                                } else null,
                                                onPlayAll = if (dislikedKeys.isNotEmpty()) {
                                                    {
                                                        val pl = attitudePlaylistView(context, playlistStore, allLibrarySongs, ATTITUDE_DISLIKED_PLAYLIST_ID, dislikedKeys)
                                                        if (pl != null) onPlayLocalPlaylist(pl)
                                                    }
                                                } else null,
                                                modifier = Modifier.weight(1f),
                                            )
                                        }
                                        is LocalGridCardEntry.User -> {
                                            val pl = entry.playlist
                                            val firstCover = remember(pl.coverUrl, pl.songs.firstOrNull(), songCoverMap) {
                                                pl.coverUrl?.takeIf { it.isNotBlank() }
                                                    ?: pl.songs.firstOrNull()?.let { first ->
                                                        songCoverMap[first.id]?.takeIf { it.isNotBlank() }
                                                            ?: first.albumArtPath.takeIf { it.isNotBlank() }
                                                    }
                                            }
                                            val sourceCounts = playlistSourceCountsMap[pl.id]
                                            val totalCount = sourceCounts?.totalCount ?: pl.songs.size
                                            val onlineCount = sourceCounts?.onlineCount ?: pl.songs.count { isOnlineSongKey(it.path) }
                                            val localCount = sourceCounts?.localCount ?: (totalCount - onlineCount).coerceAtLeast(0)
                                            val isHybrid = sourceCounts?.isHybrid ?: (onlineCount > 0 && localCount > 0)
                                            val isPureOnline = sourceCounts?.isPureOnline ?: (onlineCount > 0 && onlineCount == totalCount)
                                            val topTag = when {
                                                isHybrid -> "混合"
                                                isPureOnline -> "网络"
                                                else -> null
                                            }
                                            PlaylistPlayerStyleGridCard(
                                                title = pl.name,
                                                subtitle = stringResource(R.string.playlist_song_count, totalCount),
                                                coverKey = firstCover,
                                                topTagText = topTag,
                                                accentColor = colors.primary,
                                                onClick = { onPlaylistClick(pl.id, pl.name) },
                                                onLongClick = { groupChrome.playlistActionsTarget = pl },
                                                onAddToQueue = if (totalCount > 0) { { onPlayLocalPlaylist(pl) } } else null,
                                                onPlayAll = if (totalCount > 0) { { onPlayLocalPlaylist(pl) } } else null,
                                                modifier = Modifier.weight(1f),
                                            )
                                        }
                                    }
                                }
                                repeat((gridColumnCount - item.entries.size).coerceAtLeast(0)) {
                                    Spacer(Modifier.weight(1f))
                                }
                            }
                        }
                        is PlaylistVirtualItem.LocalPlaylistRow -> {
                            if (useTabletLayout) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    val p1 = item.playlists[0]
                                    val g1 = playlistGroupMap[p1.id] ?: DEFAULT_PLAYLIST_GROUP
                                    LocalPlaylistItemCard(
                                        playlist = p1,
                                        groupName = g1,
                                        songCoverMap = songCoverMap,
                                        sourceCounts = playlistSourceCountsMap[p1.id],
                                        onClick = { onPlaylistClick(p1.id, p1.name) },
                                        onPlay = { onPlayLocalPlaylist(p1) },
                                        onShowActions = { groupChrome.playlistActionsTarget = p1 },
                                        isLargeScreen = true,
                                        modifier = Modifier.weight(1f)
                                    )
                                    if (item.playlists.size > 1) {
                                        val p2 = item.playlists[1]
                                        val g2 = playlistGroupMap[p2.id] ?: DEFAULT_PLAYLIST_GROUP
                                        LocalPlaylistItemCard(
                                            playlist = p2,
                                            groupName = g2,
                                            songCoverMap = songCoverMap,
                                            sourceCounts = playlistSourceCountsMap[p2.id],
                                            onClick = { onPlaylistClick(p2.id, p2.name) },
                                            onPlay = { onPlayLocalPlaylist(p2) },
                                            onShowActions = { groupChrome.playlistActionsTarget = p2 },
                                            isLargeScreen = true,
                                            modifier = Modifier.weight(1f)
                                        )
                                    } else {
                                        Spacer(Modifier.weight(1f))
                                    }
                                }
                            } else {
                                val pl = item.playlists[0]
                                val g = playlistGroupMap[pl.id] ?: DEFAULT_PLAYLIST_GROUP
                                LocalPlaylistItemCard(
                                    playlist = pl,
                                    groupName = g,
                                    songCoverMap = songCoverMap,
                                    sourceCounts = playlistSourceCountsMap[pl.id],
                                    onClick = { onPlaylistClick(pl.id, pl.name) },
                                    onPlay = { onPlayLocalPlaylist(pl) },
                                    onShowActions = { groupChrome.playlistActionsTarget = pl },
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }
                        is PlaylistVirtualItem.OnlineSectionHeader -> {
                            PlaylistSectionHeader(
                                title = "${item.displayName} 收藏歌单",
                                count = item.count,
                                accentColor = item.brandColor,
                                isCollapsed = item.isCollapsed,
                                onToggleCollapse = {
                                    val key = item.platform.name.uppercase()
                                    collapsedGroups = if (item.isCollapsed) collapsedGroups - key else collapsedGroups + key
                                },
                                actionContent = {
                                    TextButton(
                                        onClick = { onNavigateToOnlineSquare(item.platform) },
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                        modifier = Modifier.height(28.dp)
                                    ) {
                                        Text("去广场", fontSize = 11.5.sp, color = item.brandColor, fontWeight = FontWeight.Medium, fontFamily = appFontFamily())
                                    }
                                }
                            )
                        }
                        is PlaylistVirtualItem.OnlinePlaylistRow -> {
                            val addOnlineToQueue: (OnlinePlaylistFavoriteEntity) -> Unit = { fav ->
                                scope.launch {
                                    AppNoticeBus.post("正在获取在线歌单...", AppNoticeIcon.PLAYLIST)
                                    val repo = OnlineMusicRepository.getInstance()
                                    val platform = OnlinePlatform.fromId(fav.platform) ?: item.platform
                                    repo.getPlaylistDetail(fav.remoteId, platform).onSuccess { (_, songs) ->
                                        if (songs.isNotEmpty()) {
                                            val appendResult = OnlinePlaybackLauncher.appendToQueue(context, songs)
                                            when {
                                                appendResult.startedPlayback -> {
                                                    val first = songs.first()
                                                    PlayedPlaylistManager.recordPlayedPlaylist(
                                                        id = fav.remoteId,
                                                        name = fav.title,
                                                        isOnline = true,
                                                        platformId = platform.id,
                                                        coverUrl = fav.coverUrl.orEmpty(),
                                                        trackCount = songs.size,
                                                        lastPlayedSongTitle = first.title,
                                                        lastPlayedSongArtist = first.artist,
                                                    )
                                                    AppNoticeBus.post("已添加 ${appendResult.addedCount} 首并开始播放", AppNoticeIcon.PLAYLIST)
                                                }
                                                appendResult.addedCount > 0 ->
                                                    AppNoticeBus.post("已添加 ${appendResult.addedCount} 首到播放队列", AppNoticeIcon.PLAYLIST)
                                                else ->
                                                    AppNoticeBus.post("歌单歌曲均已在播放队列中", AppNoticeIcon.PLAYLIST)
                                            }
                                        } else {
                                            AppNoticeBus.error("在线歌单曲目为空")
                                        }
                                    }.onFailure {
                                        AppNoticeBus.error("获取歌单失败: ${it.localizedMessage}")
                                    }
                                }
                            }
                            if (useGridCardLayout) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    item.entities.forEach { op ->
                                        val platformName = when (op.platform.uppercase()) {
                                            "NETEASE" -> "网易云"
                                            "QQ" -> "QQ音乐"
                                            "KUGOU" -> "酷狗"
                                            "KUWO" -> "酷我"
                                            "MIGU" -> "咪咕"
                                            else -> op.platform
                                        }
                                        val subtitle = buildString {
                                            append(platformName)
                                            if (op.trackCount > 0) {
                                                append(" · ")
                                                append(stringResource(R.string.playlist_song_count, op.trackCount))
                                            }
                                        }
                                        PlaylistPlayerStyleGridCard(
                                            title = op.title,
                                            subtitle = subtitle,
                                            coverKey = op.coverUrl,
                                            topTagText = null,
                                            accentColor = item.brandColor,
                                            onClick = { onOnlinePlaylistClick(item.platform, op.remoteId) },
                                            onLongClick = { groupChrome.onlinePlaylistActionsTarget = op },
                                            onAddToQueue = { addOnlineToQueue(op) },
                                            onPlayAll = { onPlayOnlinePlaylist(op) },
                                            modifier = Modifier.weight(1f),
                                        )
                                    }
                                    repeat((gridColumnCount - item.entities.size).coerceAtLeast(0)) {
                                        Spacer(Modifier.weight(1f))
                                    }
                                }
                            } else if (useTabletLayout) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    val op1 = item.entities[0]
                                    OnlinePlaylistItemCard(
                                        entity = op1,
                                        brandColor = item.brandColor,
                                        onClick = { onOnlinePlaylistClick(item.platform, op1.remoteId) },
                                        onAddToQueue = { addOnlineToQueue(op1) },
                                        onPlay = { onPlayOnlinePlaylist(op1) },
                                        onShowActions = { groupChrome.onlinePlaylistActionsTarget = op1 },
                                        isLargeScreen = true,
                                        modifier = Modifier.weight(1f)
                                    )
                                    if (item.entities.size > 1) {
                                        val op2 = item.entities[1]
                                        OnlinePlaylistItemCard(
                                            entity = op2,
                                            brandColor = item.brandColor,
                                            onClick = { onOnlinePlaylistClick(item.platform, op2.remoteId) },
                                            onAddToQueue = { addOnlineToQueue(op2) },
                                            onPlay = { onPlayOnlinePlaylist(op2) },
                                            onShowActions = { groupChrome.onlinePlaylistActionsTarget = op2 },
                                            isLargeScreen = true,
                                            modifier = Modifier.weight(1f)
                                        )
                                    } else {
                                        Spacer(Modifier.weight(1f))
                                    }
                                }
                            } else {
                                val op = item.entities[0]
                                OnlinePlaylistItemCard(
                                    entity = op,
                                    brandColor = item.brandColor,
                                    onClick = { onOnlinePlaylistClick(item.platform, op.remoteId) },
                                    onAddToQueue = { addOnlineToQueue(op) },
                                    onPlay = { onPlayOnlinePlaylist(op) },
                                    onShowActions = { groupChrome.onlinePlaylistActionsTarget = op },
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }
                        is PlaylistVirtualItem.PrivateRecommendHeader -> {
                            PrivateRecommendSectionHeader(
                                title = privateSectionTitle.ifBlank { stringResource(R.string.playlist_private_recommend_title) },
                                isRefreshing = item.isRefreshing,
                                isCollapsed = item.isCollapsed,
                                onToggleCollapse = {
                                    collapsedGroups = if (item.isCollapsed) collapsedGroups - "QQ_PRIVATE_RECOMMEND" else collapsedGroups + "QQ_PRIVATE_RECOMMEND"
                                },
                                onRefresh = {
                                    if (!item.isRefreshing) {
                                        scope.launch {
                                            qqPrivateRepo.refresh()
                                            AppNoticeBus.post(context.getString(R.string.playlist_private_recommend_refreshed), AppNoticeIcon.PLAYLIST)
                                        }
                                    }
                                }
                            )
                        }
                        is PlaylistVirtualItem.PrivateRecommendRow -> {
                            val playPrivate: (OnlinePlaylist) -> Unit = { pl ->
                                scope.launch {
                                    AppNoticeBus.post("正在获取在线歌单...", AppNoticeIcon.PLAYLIST)
                                    val repo = OnlineMusicRepository.getInstance()
                                    repo.getPlaylistDetail(pl.id, OnlinePlatform.QQ).onSuccess { (_, songs) ->
                                        if (songs.isNotEmpty()) {
                                            val first = songs.first()
                                            OnlinePlaybackLauncher.play(context, first, queue = songs, index = 0)
                                            PlayedPlaylistManager.recordPlayedPlaylist(
                                                id = pl.id,
                                                name = pl.title,
                                                isOnline = true,
                                                platformId = "qq",
                                                coverUrl = pl.coverUrl,
                                                trackCount = songs.size,
                                                lastPlayedSongTitle = first.title,
                                                lastPlayedSongArtist = first.artist,
                                            )
                                        } else {
                                            AppNoticeBus.error("在线歌单曲目为空")
                                        }
                                    }.onFailure {
                                        AppNoticeBus.error("获取歌单失败: ${it.localizedMessage}")
                                    }
                                }
                            }
                            val addPrivateToQueue: (OnlinePlaylist) -> Unit = { pl ->
                                scope.launch {
                                    AppNoticeBus.post("正在获取在线歌单...", AppNoticeIcon.PLAYLIST)
                                    val repo = OnlineMusicRepository.getInstance()
                                    repo.getPlaylistDetail(pl.id, OnlinePlatform.QQ).onSuccess { (_, songs) ->
                                        if (songs.isNotEmpty()) {
                                            val appendResult = OnlinePlaybackLauncher.appendToQueue(context, songs)
                                            when {
                                                appendResult.startedPlayback -> {
                                                    val first = songs.first()
                                                    PlayedPlaylistManager.recordPlayedPlaylist(
                                                        id = pl.id,
                                                        name = pl.title,
                                                        isOnline = true,
                                                        platformId = "qq",
                                                        coverUrl = pl.coverUrl,
                                                        trackCount = songs.size,
                                                        lastPlayedSongTitle = first.title,
                                                        lastPlayedSongArtist = first.artist,
                                                    )
                                                    AppNoticeBus.post("已添加 ${appendResult.addedCount} 首并开始播放", AppNoticeIcon.PLAYLIST)
                                                }
                                                appendResult.addedCount > 0 ->
                                                    AppNoticeBus.post("已添加 ${appendResult.addedCount} 首到播放队列", AppNoticeIcon.PLAYLIST)
                                                else ->
                                                    AppNoticeBus.post("歌单歌曲均已在播放队列中", AppNoticeIcon.PLAYLIST)
                                            }
                                        } else {
                                            AppNoticeBus.error("在线歌单曲目为空")
                                        }
                                    }.onFailure {
                                        AppNoticeBus.error("获取歌单失败: ${it.localizedMessage}")
                                    }
                                }
                            }
                            if (useGridCardLayout) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    item.playlists.forEach { pl ->
                                        val subtitle = if (pl.trackCount > 0) {
                                            stringResource(R.string.playlist_song_count, pl.trackCount)
                                        } else {
                                            stringResource(R.string.playlist_private_recommend_badge)
                                        }
                                        PlaylistPlayerStyleGridCard(
                                            title = pl.title,
                                            subtitle = subtitle,
                                            coverKey = pl.coverUrl,
                                            topTagText = stringResource(R.string.playlist_private_recommend_badge),
                                            accentColor = Color(0xFF1ECF96),
                                            onClick = { onOnlinePlaylistClick(OnlinePlatform.QQ, pl.id) },
                                            onAddToQueue = { addPrivateToQueue(pl) },
                                            onPlayAll = { playPrivate(pl) },
                                            modifier = Modifier.weight(1f),
                                        )
                                    }
                                    repeat((gridColumnCount - item.playlists.size).coerceAtLeast(0)) {
                                        Spacer(Modifier.weight(1f))
                                    }
                                }
                            } else if (useTabletLayout) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    val pl1 = item.playlists[0]
                                    PrivateRecommendPlaylistItemCard(
                                        playlist = pl1,
                                        onClick = { onOnlinePlaylistClick(OnlinePlatform.QQ, pl1.id) },
                                        onAddToQueue = { addPrivateToQueue(pl1) },
                                        onPlay = { playPrivate(pl1) },
                                        isLargeScreen = true,
                                        modifier = Modifier.weight(1f)
                                    )
                                    if (item.playlists.size > 1) {
                                        val pl2 = item.playlists[1]
                                        PrivateRecommendPlaylistItemCard(
                                            playlist = pl2,
                                            onClick = { onOnlinePlaylistClick(OnlinePlatform.QQ, pl2.id) },
                                            onAddToQueue = { addPrivateToQueue(pl2) },
                                            onPlay = { playPrivate(pl2) },
                                            isLargeScreen = true,
                                            modifier = Modifier.weight(1f)
                                        )
                                    } else {
                                        Spacer(Modifier.weight(1f))
                                    }
                                }
                            } else {
                                val pl = item.playlists[0]
                                PrivateRecommendPlaylistItemCard(
                                    playlist = pl,
                                    onClick = { onOnlinePlaylistClick(OnlinePlatform.QQ, pl.id) },
                                    onAddToQueue = { addPrivateToQueue(pl) },
                                    onPlay = { playPrivate(pl) },
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }
                    }
                }
            }
        )
    }

    LibraryListScaffold(
        title = stringResource(com.rawsmusic.core.ui.R.string.library_title_playlists),
        sceneId = NavScene.PLAYLISTS.name,
        statisticsText = stringResource(com.rawsmusic.core.ui.R.string.library_statistics_playlists, totalPlaylistsCount, totalSongsCount),
        onBack = onBack,
        onCreatePlaylist = { createDialog = true },
        onImportPlaylist = { importDialog = true },
        showHeaderShuffle = false,
        topGlassTailOnlyWhenScrolled = true,
        headerTrailingContent = headerTrailingAction,
        virtualListState = listState,
        contentOverlap = 0.dp,
        modifier = Modifier.bottomChromeNestedScroll()
    ) { topPadding, backdropSource ->
        val chipsBarHeight = 44.dp
        val extraToolbarPadding by animateDpAsState(
            targetValue = if (showHeaderToolbar) chipsBarHeight + 12.dp else 4.dp,
            animationSpec = tween(200),
            label = "playlistToolbarTopPadding",
        )
        val headerCoverBackdropHeight = topPadding + extraToolbarPadding + 148.dp
        val sceneChrome = LocalSceneChromeAlpha.current
        val isExitingScene = sceneChrome.topMenuExitSceneId == NavScene.PLAYLISTS.name

        // 0 + 1. Header 随机歌单封面背景（清晰无模糊 + 下移舒展构图 + 底部长距离平滑羽化 + 同步页面转场淡出）+ 虚拟列表主体
        Box(
            modifier = Modifier
                .fillMaxSize()
                .then(backdropSource),
        ) {
            val coverKey = randomHeaderCoverKey
            if (!coverKey.isNullOrBlank() && headerCoverVisibilityAlpha > 0.001f) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .height(headerCoverBackdropHeight)
                        .graphicsLayer {
                            compositingStrategy = CompositingStrategy.Offscreen
                            val progress = sceneChrome.topMenuExitProgressProvider?.invoke()
                            val sceneAlpha = if (isExitingScene && progress != null) {
                                (1f - progress).coerceIn(0f, 1f)
                            } else {
                                sceneChrome.topMenuProvider?.invoke() ?: sceneChrome.topMenu
                            }
                            alpha = sceneAlpha * headerCoverVisibilityAlpha
                        }
                        .drawWithContent {
                            drawContent()
                            // 长距离多段平滑 Alpha 羽化，使随机封面无缝融入页面沉浸背景
                            drawRect(
                                brush = Brush.verticalGradient(
                                    0.0f to Color.Black.copy(alpha = 0.96f),
                                    0.42f to Color.Black.copy(alpha = 0.84f),
                                    0.74f to Color.Black.copy(alpha = 0.34f),
                                    1.0f to Color.Transparent,
                                ),
                                blendMode = BlendMode.DstIn,
                            )
                            // 平板宽屏下左侧紧邻侧边栏，叠加水平左边缘平滑羽化，消除中间垂直硬切线
                            if (useTabletLayout) {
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
                        key = coverKey,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        targetWidth = 1080,
                        targetHeight = 640,
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer { alpha = 0.56f },
                    )
                    // 顶部轻暗角保护，确保白色标题与顶栏按钮在明亮封面上依然清晰易读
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

            CompositionLocalProvider(LocalVirtualListCustomProvider provides playlistCustomProvider) {
                ComposeVirtualList(
                    songs = playlistVirtualSongs,
                    state = listState,
                    pinchEnabled = false,
                    contentTopPadding = topPadding + extraToolbarPadding,
                    contentBottomPadding = 150.dp,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }

        // 预加载发布阶段直接返回，避免执行后续非列表普通 UI 树的渲染
        if (LocalReferenceLibraryProviderPublicationOnly.current) return@LibraryListScaffold

        // 2. 空状态展示
        if (currentTotalVisible == 0) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(top = topPadding + extraToolbarPadding)
            ) {
                PlaylistEmptyView(
                    selectedGroup = selectedPlaylistGroup,
                    customGroupName = targetCustomGroupName,
                    onCreatePlaylist = { createDialog = true },
                    onImportPlaylist = { importDialog = true },
                    onNavigateToSquare = { onNavigateToOnlineSquare(OnlinePlatform.NETEASE) },
                    modifier = Modifier.fillMaxSize()
                )
            }
        }

        // 3. 二级分类过滤与歌单管理工具条 (Chip 轨道)：吸顶定位在顶栏正下方，支持一键隐藏/展开
        Box(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .padding(top = topPadding)
                .padding(bottom = 6.dp)
                .zIndex(20f)
                .graphicsLayer {
                    val progress = sceneChrome.topMenuExitProgressProvider?.invoke()
                    val sceneAlpha = if (isExitingScene && progress != null) {
                        (1f - progress).coerceIn(0f, 1f)
                    } else {
                        sceneChrome.topMenuProvider?.invoke() ?: sceneChrome.topMenu
                    }
                    alpha = sceneAlpha
                    clip = false
                }
        ) {
            val exitProgress = sceneChrome.topMenuExitProgressProvider?.invoke() ?: 0f
            AnimatedVisibility(
                visible = showHeaderToolbar && (!isExitingScene || exitProgress < 0.95f),
                enter = fadeIn(tween(180)) + expandVertically(tween(200)),
                exit = fadeOut(tween(140)) + shrinkVertically(tween(180)),
            ) {
                PlaylistCategoryChipsBar(
                    categories = filterCategories,
                    selectedCategory = selectedPlaylistGroup,
                    onSelectCategory = { selectedPlaylistGroup = it },
                    onGroupLongClick = { grpName -> groupChrome.groupMenuTarget = grpName },
                    onCreateGroup = { groupChrome.createGroupDialog = true },
                    onCreatePlaylist = { createDialog = true },
                    onManageGroups = { groupChrome.manageGroupsDialog = true },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 2.dp)
                )
            }
        }
    }

    // 分组管理与操作弹窗 Host
    PlaylistGroupDialogHost(
        state = groupChrome,
        groupNames = allGroupNames,
        playlistGroupMap = playlistGroupMap,
        groupSongCounts = allGroupSongCounts,
        onGroupCreated = { newName -> selectedPlaylistGroup = "GRP:$newName" },
        onRenamePlaylist = { renameTarget = it },
        onDeletePlaylist = { deleteTarget = it },
        onExportOnlineToLocal = handleImportOnlineToLocal,
    )

    // 新建歌单弹窗
    PlaylistNameDialog(
        show = createDialog,
        title = stringResource(R.string.playlist_create),
        initialName = "",
        submitting = creatingPlaylist,
        onDismiss = { createDialog = false },
        onConfirm = { name ->
            scope.launch {
                creatingPlaylist = true
                val result = runCatching { playlistStore.createPlaylist(name) }
                creatingPlaylist = false
                when {
                    result.isSuccess -> {
                        createDialog = false
                        AppNoticeBus.post(
                            message = "已创建歌单「$name」",
                            icon = AppNoticeIcon.PLAYLIST,
                        )
                    }
                    else -> {
                        val msg = result.exceptionOrNull()?.message.orEmpty()
                        AppNoticeBus.error("创建歌单失败: $msg")
                    }
                }
            }
        }
    )

    // 重命名歌单弹窗
    renameTarget?.let { target ->
        PlaylistNameDialog(
            show = true,
            title = stringResource(R.string.playlist_rename),
            initialName = target.name,
            submitting = false,
            onDismiss = { renameTarget = null },
            onConfirm = { newName ->
                scope.launch {
                    val success = playlistStore.renamePlaylist(target.id, newName)
                    renameTarget = null
                    if (success) {
                        AppNoticeBus.post(
                            message = "已重命名歌单为「$newName」",
                            icon = AppNoticeIcon.PLAYLIST,
                        )
                    } else {
                        AppNoticeBus.error("重命名歌单失败（名称已存在或无效）")
                    }
                }
            }
        )
    }

    // 删除歌单确认弹窗
    deleteTarget?.let { target ->
        PlaylistConfirmDialog(
            show = true,
            title = stringResource(R.string.playlist_delete_title),
            message = stringResource(R.string.playlist_delete_message, target.name),
            onDismiss = { deleteTarget = null },
            onConfirm = {
                scope.launch {
                    playlistStore.deletePlaylist(target.id)
                    deleteTarget = null
                    AppNoticeBus.post(
                        message = "已删除歌单",
                        icon = AppNoticeIcon.PLAYLIST,
                    )
                }
            }
        )
    }

    // 清空不喜欢确认弹窗
    PlaylistConfirmDialog(
        show = clearDislikesConfirm,
        title = stringResource(R.string.playlist_attitude_clear_dislikes),
        message = stringResource(R.string.playlist_attitude_clear_dislikes_summary),
        onDismiss = { clearDislikesConfirm = false },
        onConfirm = {
            scope.launch {
                SongAttitudeRepository.clearAllDislikes(context)
                clearDislikesConfirm = false
                AppNoticeBus.post(
                    message = context.getString(R.string.playlist_attitude_cleared),
                    icon = AppNoticeIcon.PLAYLIST,
                )
            }
        }
    )

    // 导出歌单弹窗
    exportTargetPlaylist?.let { target ->
        ExportPlaylistDialog(
            playlist = target,
            onDismiss = { exportTargetPlaylist = null }
        )
    }

    // 导入歌单弹窗
    if (importDialog) {
        ImportPlaylistDialog(
            librarySongs = allLibrarySongs,
            onDismiss = { importDialog = false },
            onImportSuccess = { pl ->
                importDialog = false
                AppNoticeBus.post("已成功导入歌单「${pl.name}」", AppNoticeIcon.PLAYLIST)
            }
        )
    }

    // 多端歌单云同步弹窗
    if (showCloudPlaylistSyncDialog) {
        CloudPlaylistSyncDialog(
            onDismiss = { showCloudPlaylistSyncDialog = false }
        )
    }
}

/**
 * 优雅二级分类过滤导航条 (Chip 轨道)
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PlaylistCategoryChipsBar(
    categories: List<Triple<String, String, Int>>,
    selectedCategory: String,
    onSelectCategory: (String) -> Unit,
    onGroupLongClick: (String) -> Unit,
    onCreateGroup: () -> Unit,
    onCreatePlaylist: () -> Unit,
    onManageGroups: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = themeColors()

    Row(
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
            categories.forEach { (groupId, groupName, count) ->
                val isSelected = selectedCategory == groupId
                val isCustomGroup = groupId.startsWith("GRP:")

                val badgeColor = when (groupId) {
                    "QQ" -> Color(0xFF1ECF96)
                    "NETEASE" -> Color(0xFFE60026)
                    "KUGOU" -> Color(0xFF0088FF)
                    "KUWO" -> Color(0xFFFF9500)
                    "MIGU" -> Color(0xFFE91E63)
                    "LOCAL" -> colors.primary
                    else -> null
                }

                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = if (isSelected) colors.primary.copy(alpha = 0.16f) else Color.Transparent,
                    border = if (isSelected) BorderStroke(0.8.dp, colors.primary.copy(alpha = 0.35f)) else null,
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .combinedClickable(
                            onClick = { onSelectCategory(groupId) },
                            onLongClick = {
                                if (isCustomGroup) {
                                    onGroupLongClick(groupName)
                                }
                            }
                        )
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        if (isCustomGroup) {
                            Icon(
                                painter = painterResource(R.drawable.ic_folder_2_fill),
                                contentDescription = null,
                                tint = if (isSelected) colors.primary else colors.onSurface.copy(alpha = 0.55f),
                                modifier = Modifier.size(12.dp)
                            )
                        } else if (badgeColor != null) {
                            Box(
                                modifier = Modifier
                                    .size(6.dp)
                                    .background(badgeColor, CircleShape)
                            )
                        }
                        Text(
                            text = groupName,
                            fontSize = 12.sp,
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (isSelected) colors.primary else colors.onSurface.copy(alpha = 0.72f),
                            fontFamily = appFontFamily()
                        )
                        if (count > 0) {
                            Box(
                                modifier = Modifier
                                    .background(
                                        if (isSelected) colors.primary.copy(alpha = 0.25f) else colors.onSurface.copy(alpha = 0.08f),
                                        RoundedCornerShape(999.dp)
                                    )
                                    .padding(horizontal = 5.dp, vertical = 1.dp)
                            ) {
                                Text(
                                    text = "$count",
                                    fontSize = 9.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (isSelected) colors.primary else colors.onSurface.copy(alpha = 0.85f),
                                    fontFamily = appFontFamily()
                                )
                            }
                        }
                    }
                }
            }

            // 垂直细分割线
            Box(
                modifier = Modifier
                    .height(16.dp)
                    .width(1.dp)
                    .background(colors.outline.copy(alpha = 0.20f))
            )

            // 新建分组微按钮
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = colors.primary.copy(alpha = 0.12f),
                border = BorderStroke(0.5.dp, colors.primary.copy(alpha = 0.25f)),
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .clickable { onCreateGroup() }
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Add,
                        contentDescription = null,
                        tint = colors.primary,
                        modifier = Modifier.size(13.dp)
                    )
                    Text(
                        text = stringResource(R.string.playlist_group_action_create),
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Medium,
                        color = colors.primary,
                        fontFamily = appFontFamily()
                    )
                }
            }

            // 新建歌单微按钮（移动至“新建分组”右边）
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = colors.primary.copy(alpha = 0.12f),
                border = BorderStroke(0.5.dp, colors.primary.copy(alpha = 0.25f)),
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .clickable { onCreatePlaylist() }
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Add,
                        contentDescription = null,
                        tint = colors.primary,
                        modifier = Modifier.size(13.dp)
                    )
                    Text(
                        text = stringResource(R.string.playlist_create),
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Medium,
                        color = colors.primary,
                        fontFamily = appFontFamily()
                    )
                }
            }

            // 分组管理微按钮
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = colors.onSurface.copy(alpha = 0.06f),
                border = BorderStroke(0.6.dp, colors.onSurface.copy(alpha = 0.12f)),
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .clickable { onManageGroups() }
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_settings),
                        contentDescription = null,
                        tint = colors.onSurface.copy(alpha = 0.75f),
                        modifier = Modifier.size(13.dp)
                    )
                    Text(
                        text = stringResource(R.string.playlist_group_action_manage),
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Medium,
                        color = colors.onSurface.copy(alpha = 0.75f),
                        fontFamily = appFontFamily()
                    )
                }
            }
        }
    }

/**
 * 分组 Header 条（带平台品牌色竖条、标题、数量 Badge、操作按钮与折叠动画箭头）
 */
@Composable
private fun PlaylistSectionHeader(
    title: String,
    count: Int,
    accentColor: Color,
    isCollapsed: Boolean,
    onToggleCollapse: () -> Unit,
    actionContent: (@Composable () -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val colors = themeColors()
    val rotationAngle by animateFloatAsState(
        targetValue = if (isCollapsed) -90f else 0f,
        label = "collapse_anim"
    )

    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(8.dp))
                .clickable { onToggleCollapse() }
                .padding(horizontal = 4.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(
                modifier = Modifier
                    .width(4.dp)
                    .height(16.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(accentColor)
            )
            Text(
                text = title,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                color = colors.onSurface,
                fontFamily = appFontFamily()
            )
            Surface(
                shape = CircleShape,
                color = accentColor.copy(alpha = 0.15f)
            ) {
                Text(
                    text = "$count",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    color = accentColor,
                    fontFamily = appFontFamily(),
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            actionContent?.invoke()
            IconButton(
                onClick = onToggleCollapse,
                modifier = Modifier.size(32.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.KeyboardArrowDown,
                    contentDescription = if (isCollapsed) "展开" else "折叠",
                    tint = colors.onSurface.copy(alpha = 0.6f),
                    modifier = Modifier
                        .size(20.dp)
                        .rotate(rotationAngle)
                )
            }
        }
    }
}

/**
 * 当前播放歌单专属置顶卡片
 */
@Composable
private fun CurrentPlayedPlaylistCard(
    curPlay: PlayedPlaylistEntry,
    isPlaying: Boolean,
    onClick: () -> Unit,
    onTogglePlay: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = themeColors()
    val accent = colors.primary

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = colors.surface.copy(alpha = 0.85f),
        border = BorderStroke(1.5.dp, accent.copy(alpha = 0.6f)),
        modifier = modifier.clickable { onClick() }
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    Brush.horizontalGradient(
                        listOf(
                            accent.copy(alpha = 0.14f),
                            Color.Transparent
                        )
                    )
                )
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // 左侧封面
            Box(
                modifier = Modifier
                    .size(56.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(colors.surface),
                contentAlignment = Alignment.Center
            ) {
                val cover = curPlay.coverUrl
                if (!cover.isNullOrBlank()) {
                    BitmapImage(
                        key = cover,
                        contentDescription = curPlay.name,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop,
                        targetWidth = 160,
                        targetHeight = 160,
                    )
                } else {
                    Icon(
                        painter = painterResource(R.drawable.ic_play_list_fill),
                        contentDescription = null,
                        tint = accent,
                        modifier = Modifier.size(28.dp)
                    )
                }

                // 类别徽章
                val badgeText = if (curPlay.isOnline) {
                    when (curPlay.platformId?.uppercase()) {
                        "NETEASE" -> "网易"
                        "QQ" -> "QQ"
                        "KUGOU" -> "酷狗"
                        "KUWO" -> "酷我"
                        "MIGU" -> "咪咕"
                        else -> "在线"
                    }
                } else {
                    "本地"
                }
                Box(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(3.dp)
                        .background(accent, RoundedCornerShape(3.dp))
                        .padding(horizontal = 3.dp, vertical = 1.dp)
                ) {
                    Text(
                        text = badgeText,
                        color = Color.Black,
                        fontSize = 7.5.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = appFontFamily()
                    )
                }
            }

            Spacer(Modifier.width(12.dp))

            // 中间文字
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Surface(
                        shape = RoundedCornerShape(4.dp),
                        color = accent.copy(alpha = 0.2f)
                    ) {
                        Text(
                            text = "当前播放歌单",
                            fontSize = 9.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = accent,
                            fontFamily = appFontFamily(),
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
                        )
                    }
                    if (isPlaying) {
                        Spacer(Modifier.width(6.dp))
                        Icon(
                            painter = painterResource(R.drawable.ic_equalizer_bars),
                            contentDescription = null,
                            tint = accent,
                            modifier = Modifier.size(13.dp)
                        )
                    }
                }
                Spacer(Modifier.height(3.dp))
                Text(
                    text = curPlay.name,
                    fontWeight = FontWeight.Bold,
                    color = colors.onSurface,
                    fontSize = 15.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    fontFamily = appFontFamily()
                )
                Spacer(Modifier.height(2.dp))
                val trackText = curPlay.lastPlayedSongTitle?.let {
                    "$it${if (!curPlay.lastPlayedSongArtist.isNullOrBlank()) " - ${curPlay.lastPlayedSongArtist}" else ""}"
                } ?: "${curPlay.trackCount} 首歌曲"
                Text(
                    text = trackText,
                    color = colors.onSurface.copy(alpha = 0.65f),
                    fontSize = 11.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    fontFamily = appFontFamily()
                )
            }

            // 播放/暂停控制按钮
            IconButton(
                onClick = onTogglePlay,
                modifier = Modifier.size(38.dp)
            ) {
                Icon(
                    painter = painterResource(if (isPlaying) R.drawable.ic_pause else R.drawable.ic_play),
                    contentDescription = "播放/暂停",
                    tint = accent,
                    modifier = Modifier.size(28.dp)
                )
            }
        }
    }
}

/**
 * 上次播放歌单专属置顶卡片
 */
@Composable
private fun PreviousPlayedPlaylistCard(
    prevPlay: PlayedPlaylistEntry,
    onClick: () -> Unit,
    onPlay: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = themeColors()

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = colors.surface.copy(alpha = 0.85f),
        border = BorderStroke(1.dp, colors.primary.copy(alpha = 0.25f)),
        modifier = modifier.clickable { onClick() }
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // 封面
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(colors.surface),
                contentAlignment = Alignment.Center
            ) {
                val cover = prevPlay.coverUrl
                if (!cover.isNullOrBlank()) {
                    BitmapImage(
                        key = cover,
                        contentDescription = prevPlay.name,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop,
                        targetWidth = 160,
                        targetHeight = 160,
                    )
                } else {
                    Icon(
                        painter = painterResource(R.drawable.ic_speed_fill),
                        contentDescription = null,
                        tint = colors.onSurface.copy(alpha = 0.6f),
                        modifier = Modifier.size(24.dp)
                    )
                }
            }

            Spacer(Modifier.width(12.dp))

            Column(modifier = Modifier.weight(1f)) {
                Surface(
                    shape = RoundedCornerShape(4.dp),
                    color = colors.onSurface.copy(alpha = 0.12f)
                ) {
                    Text(
                        text = "上次播放",
                        fontSize = 9.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.onSurface.copy(alpha = 0.7f),
                        fontFamily = appFontFamily(),
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
                    )
                }
                Spacer(Modifier.height(2.dp))
                Text(
                    text = prevPlay.name,
                    fontWeight = FontWeight.Bold,
                    color = colors.onSurface,
                    fontSize = 14.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    fontFamily = appFontFamily()
                )
                Spacer(Modifier.height(2.dp))
                val prevDesc = prevPlay.lastPlayedSongTitle?.let {
                    "上次播放: $it${if (!prevPlay.lastPlayedSongArtist.isNullOrBlank()) " - ${prevPlay.lastPlayedSongArtist}" else ""}"
                } ?: "${prevPlay.trackCount} 首歌曲"
                Text(
                    text = prevDesc,
                    color = colors.onSurface.copy(alpha = 0.6f),
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    fontFamily = appFontFamily()
                )
            }

            IconButton(
                onClick = onPlay,
                modifier = Modifier.size(34.dp)
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_play),
                    contentDescription = "继续播放",
                    tint = colors.primary,
                    modifier = Modifier.size(24.dp)
                )
            }
        }
    }
}

/**
 * 我喜欢的音乐条形卡片
 */
@Composable
private fun FavoritePlaylistItemCard(
    title: String,
    songCount: Int,
    coverKey: String? = null,
    onClick: () -> Unit,
    onPlayAll: () -> Unit,
    isLargeScreen: Boolean = false,
    modifier: Modifier = Modifier
) {
    val colors = themeColors()
    val cardCorner = if (isLargeScreen) 18.dp else 16.dp
    val coverSize = if (isLargeScreen) 76.dp else 54.dp
    val coverCorner = if (isLargeScreen) 12.dp else 10.dp
    val coverDecodePx = if (isLargeScreen) 240 else 160

    Row(
        modifier = modifier
            .clip(RoundedCornerShape(cardCorner))
            .background(colors.onSurface.copy(alpha = 0.055f))
            .border(0.6.dp, colors.onSurface.copy(alpha = 0.08f), RoundedCornerShape(cardCorner))
            .clickable(onClick = onClick)
            .padding(
                horizontal = if (isLargeScreen) 14.dp else 12.dp,
                vertical = 12.dp,
            ),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(coverSize)
                .clip(RoundedCornerShape(coverCorner))
                .background(Color(0xFFFF3366).copy(alpha = 0.15f)),
            contentAlignment = Alignment.Center
        ) {
            if (!coverKey.isNullOrBlank()) {
                BitmapImage(
                    key = coverKey,
                    contentDescription = title,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop,
                    targetWidth = coverDecodePx,
                    targetHeight = coverDecodePx,
                )
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(3.dp),
                    contentAlignment = Alignment.BottomEnd
                ) {
                    Surface(
                        shape = CircleShape,
                        color = colors.surface.copy(alpha = 0.9f),
                        modifier = Modifier.size(18.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Default.Favorite,
                                contentDescription = null,
                                tint = Color(0xFFFF3366),
                                modifier = Modifier.size(11.dp)
                            )
                        }
                    }
                }
            } else {
                Icon(
                    imageVector = Icons.Default.Favorite,
                    contentDescription = null,
                    tint = Color(0xFFFF3366),
                    modifier = Modifier.size(28.dp)
                )
            }
        }

        Spacer(Modifier.width(if (isLargeScreen) 16.dp else 14.dp))

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                fontWeight = FontWeight.Bold,
                color = colors.onSurface,
                fontSize = if (isLargeScreen) 16.sp else 15.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                fontFamily = appFontFamily()
            )
            Spacer(Modifier.height(if (isLargeScreen) 6.dp else 3.dp))
            Text(
                text = stringResource(R.string.playlist_song_count, songCount),
                color = colors.onSurface.copy(alpha = 0.6f),
                fontSize = if (isLargeScreen) 12.5.sp else 12.sp,
                fontFamily = appFontFamily()
            )
        }

        if (songCount > 0) {
            IconButton(
                onClick = onPlayAll,
                modifier = Modifier.size(36.dp)
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_play_list_add_fill),
                    contentDescription = stringResource(R.string.playlist_action_add_to_queue),
                    tint = Color(0xFFFF3366),
                    modifier = Modifier.size(22.dp)
                )
            }
        }
    }
}

/**
 * 不喜欢的音乐条形卡片
 */
@Composable
private fun DislikedPlaylistItemCard(
    title: String,
    songCount: Int,
    coverKey: String? = null,
    onClick: () -> Unit,
    onPlayAll: () -> Unit,
    isLargeScreen: Boolean = false,
    modifier: Modifier = Modifier
) {
    val colors = themeColors()
    val cardCorner = if (isLargeScreen) 18.dp else 16.dp
    val coverSize = if (isLargeScreen) 76.dp else 54.dp
    val coverCorner = if (isLargeScreen) 12.dp else 10.dp
    val coverDecodePx = if (isLargeScreen) 240 else 160

    Row(
        modifier = modifier
            .clip(RoundedCornerShape(cardCorner))
            .background(colors.onSurface.copy(alpha = 0.055f))
            .border(0.6.dp, colors.onSurface.copy(alpha = 0.08f), RoundedCornerShape(cardCorner))
            .clickable(onClick = onClick)
            .padding(
                horizontal = if (isLargeScreen) 14.dp else 12.dp,
                vertical = 12.dp,
            ),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(coverSize)
                .clip(RoundedCornerShape(coverCorner))
                .background(Color(0xFFE57373).copy(alpha = 0.15f)),
            contentAlignment = Alignment.Center
        ) {
            if (!coverKey.isNullOrBlank()) {
                BitmapImage(
                    key = coverKey,
                    contentDescription = title,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop,
                    targetWidth = coverDecodePx,
                    targetHeight = coverDecodePx,
                )
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(3.dp),
                    contentAlignment = Alignment.BottomEnd
                ) {
                    Surface(
                        shape = CircleShape,
                        color = colors.surface.copy(alpha = 0.9f),
                        modifier = Modifier.size(18.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                painter = painterResource(R.drawable.ic_thumb_down_fill),
                                contentDescription = null,
                                tint = Color(0xFFE57373),
                                modifier = Modifier.size(11.dp)
                            )
                        }
                    }
                }
            } else {
                Icon(
                    painter = painterResource(R.drawable.ic_thumb_down_fill),
                    contentDescription = null,
                    tint = Color(0xFFE57373),
                    modifier = Modifier.size(28.dp)
                )
            }
        }

        Spacer(Modifier.width(if (isLargeScreen) 16.dp else 14.dp))

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                fontWeight = FontWeight.Bold,
                color = colors.onSurface,
                fontSize = if (isLargeScreen) 16.sp else 15.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                fontFamily = appFontFamily()
            )
            Spacer(Modifier.height(if (isLargeScreen) 6.dp else 3.dp))
            Text(
                text = stringResource(R.string.playlist_song_count, songCount),
                color = colors.onSurface.copy(alpha = 0.6f),
                fontSize = if (isLargeScreen) 12.5.sp else 12.sp,
                fontFamily = appFontFamily()
            )
        }

        if (songCount > 0) {
            IconButton(
                onClick = onPlayAll,
                modifier = Modifier.size(36.dp)
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_play_list_add_fill),
                    contentDescription = stringResource(R.string.playlist_action_add_to_queue),
                    tint = Color(0xFFE57373),
                    modifier = Modifier.size(22.dp)
                )
            }
        }
    }
}

/**
 * 自建本地歌单精致横条卡片
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun LocalPlaylistItemCard(
    playlist: UserPlaylist,
    groupName: String,
    songCoverMap: Map<Long, String>,
    sourceCounts: PlaylistSourceCounts? = null,
    onClick: () -> Unit,
    onPlay: () -> Unit,
    onShowActions: () -> Unit,
    isLargeScreen: Boolean = false,
    modifier: Modifier = Modifier
) {
    val colors = themeColors()
    val cardCorner = if (isLargeScreen) 18.dp else 16.dp
    val coverSize = if (isLargeScreen) 76.dp else 54.dp
    val coverCorner = if (isLargeScreen) 12.dp else 10.dp
    val coverDecodePx = if (isLargeScreen) 240 else 160

    val firstCover = remember(playlist.coverUrl, playlist.songs.firstOrNull(), songCoverMap) {
        val customCover = playlist.coverUrl?.takeIf { it.isNotBlank() }
        if (customCover != null) return@remember customCover
        val firstSong = playlist.songs.firstOrNull() ?: return@remember null
        // 优先使用本地歌曲库扫描/匹配到的封面（如果有）
        val localCover = songCoverMap[firstSong.id]?.takeIf { it.isNotBlank() }
        if (localCover != null) {
            localCover
        } else {
            firstSong.albumArtPath.takeIf { it.isNotBlank() }
        }
    }

    val totalCount = sourceCounts?.totalCount ?: playlist.songs.size
    val onlineCount = sourceCounts?.onlineCount ?: playlist.songs.count { isOnlineSongKey(it.path) }
    val localCount = sourceCounts?.localCount ?: (totalCount - onlineCount).coerceAtLeast(0)
    val isHybrid = sourceCounts?.isHybrid ?: (onlineCount > 0 && localCount > 0)
    val isPureOnline = sourceCounts?.isPureOnline ?: (onlineCount > 0 && onlineCount == totalCount)

    Row(
        modifier = modifier
            .clip(RoundedCornerShape(cardCorner))
            .background(colors.onSurface.copy(alpha = 0.055f))
            .border(0.6.dp, colors.onSurface.copy(alpha = 0.08f), RoundedCornerShape(cardCorner))
            .combinedClickable(
                onClick = onClick,
                onLongClick = onShowActions
            )
            .padding(
                horizontal = if (isLargeScreen) 14.dp else 12.dp,
                vertical = 12.dp,
            ),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // 封面
        Box(
            modifier = Modifier
                .size(coverSize)
                .clip(RoundedCornerShape(coverCorner))
                .background(colors.surface.copy(alpha = 0.5f)),
            contentAlignment = Alignment.Center
        ) {
            if (!firstCover.isNullOrBlank()) {
                BitmapImage(
                    key = firstCover,
                    contentDescription = playlist.name,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop,
                    targetWidth = coverDecodePx,
                    targetHeight = coverDecodePx,
                )
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(colors.primary.copy(alpha = 0.12f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_play_list_fill),
                        contentDescription = null,
                        tint = colors.primary,
                        modifier = Modifier.size(if (isLargeScreen) 34.dp else 28.dp)
                    )
                }
            }
        }

        Spacer(Modifier.width(if (isLargeScreen) 16.dp else 14.dp))

        // 文字
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = playlist.name,
                fontWeight = FontWeight.Bold,
                color = colors.onSurface,
                fontSize = if (isLargeScreen) 16.sp else 15.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                fontFamily = appFontFamily()
            )
            Spacer(Modifier.height(if (isLargeScreen) 6.dp else 3.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                // 智能类型 Badge (本地 / 网络 / 混合)
                val (typeColor, typeText) = when {
                    isHybrid -> Color(0xFFFF9100) to "混合"
                    isPureOnline -> Color(0xFF00E5FF) to "网络"
                    else -> Color(0xFF3B82F6) to "本地"
                }

                Surface(
                    shape = RoundedCornerShape(4.dp),
                    color = typeColor.copy(alpha = 0.16f),
                ) {
                    Text(
                        text = typeText,
                        color = typeColor,
                        fontSize = 9.5.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = appFontFamily(),
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
                    )
                }

                if (groupName.isNotBlank() && groupName != DEFAULT_PLAYLIST_GROUP) {
                    Surface(
                        shape = RoundedCornerShape(4.dp),
                        color = colors.primary.copy(alpha = 0.16f),
                    ) {
                        Text(
                            text = groupName,
                            color = colors.primary,
                            fontSize = 9.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            fontFamily = appFontFamily(),
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
                        )
                    }
                }

                val countText = if (isHybrid) {
                    "${totalCount} 首 (网 $onlineCount · 本 $localCount)"
                } else {
                    stringResource(R.string.playlist_song_count, totalCount)
                }
                Text(
                    text = countText,
                    color = colors.onSurface.copy(alpha = 0.6f),
                    fontSize = 11.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    fontFamily = appFontFamily()
                )
            }
        }

        // 添加到播放队列按钮（仅本地歌单）
        IconButton(
            onClick = onPlay,
            modifier = Modifier.size(36.dp)
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_play_list_add_fill),
                contentDescription = stringResource(R.string.playlist_action_add_to_queue),
                tint = colors.primary,
                modifier = Modifier.size(22.dp)
            )
        }

        // 更多操作按钮
        IconButton(
            onClick = onShowActions,
            modifier = Modifier.size(32.dp)
        ) {
            Icon(
                imageVector = Icons.Default.MoreVert,
                contentDescription = "更多",
                tint = colors.onSurface.copy(alpha = 0.6f),
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

/**
 * 在线收藏歌单精致横条卡片
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun OnlinePlaylistItemCard(
    entity: OnlinePlaylistFavoriteEntity,
    brandColor: Color,
    onClick: () -> Unit,
    onAddToQueue: () -> Unit,
    onPlay: () -> Unit,
    onShowActions: () -> Unit,
    isLargeScreen: Boolean = false,
    modifier: Modifier = Modifier
) {
    val colors = themeColors()
    val cardCorner = if (isLargeScreen) 18.dp else 16.dp
    val coverSize = if (isLargeScreen) 76.dp else 60.dp
    val coverCorner = if (isLargeScreen) 12.dp else 10.dp
    val coverDecodePx = if (isLargeScreen) 240 else 180

    Row(
        modifier = modifier
            .clip(RoundedCornerShape(cardCorner))
            .background(colors.onSurface.copy(alpha = 0.055f))
            .border(0.6.dp, colors.onSurface.copy(alpha = 0.08f), RoundedCornerShape(cardCorner))
            .combinedClickable(
                onClick = onClick,
                onLongClick = onShowActions
            )
            .padding(
                horizontal = if (isLargeScreen) 14.dp else 12.dp,
                vertical = 12.dp,
            ),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // 封面
        Box(
            modifier = Modifier
                .size(coverSize)
                .clip(RoundedCornerShape(coverCorner))
                .background(colors.surface.copy(alpha = 0.5f)),
            contentAlignment = Alignment.Center
        ) {
            val cover = entity.coverUrl
            if (!cover.isNullOrBlank()) {
                BitmapImage(
                    key = cover,
                    contentDescription = entity.title,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop,
                    targetWidth = coverDecodePx,
                    targetHeight = coverDecodePx,
                )
            } else {
                Icon(
                    painter = painterResource(R.drawable.ic_music_2_fill),
                    contentDescription = null,
                    tint = brandColor.copy(alpha = 0.6f),
                    modifier = Modifier.size(if (isLargeScreen) 34.dp else 28.dp)
                )
            }
        }

        Spacer(Modifier.width(if (isLargeScreen) 16.dp else 14.dp))

        // 文字
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = entity.title,
                fontWeight = FontWeight.Bold,
                color = colors.onSurface,
                fontSize = if (isLargeScreen) 16.sp else 14.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                fontFamily = appFontFamily()
            )
            Spacer(Modifier.height(if (isLargeScreen) 6.dp else 4.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                val platformName = when (entity.platform.uppercase()) {
                    "NETEASE" -> "网易云音乐"
                    "QQ" -> "QQ音乐"
                    "KUGOU" -> "酷狗音乐"
                    "KUWO" -> "酷我音乐"
                    "MIGU" -> "咪咕音乐"
                    else -> entity.platform
                }

                Surface(
                    shape = RoundedCornerShape(4.dp),
                    color = brandColor.copy(alpha = 0.16f),
                ) {
                    Text(
                        text = platformName,
                        color = brandColor,
                        fontSize = 9.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFamily = appFontFamily(),
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
                    )
                }

                if (entity.groupName.isNotBlank() && entity.groupName != DEFAULT_PLAYLIST_GROUP) {
                    Surface(
                        shape = RoundedCornerShape(4.dp),
                        color = colors.primary.copy(alpha = 0.16f),
                    ) {
                        Text(
                            text = entity.groupName,
                            color = colors.primary,
                            fontSize = 9.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            fontFamily = appFontFamily(),
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
                        )
                    }
                }

                val subtitle = buildString {
                    if (!entity.creatorName.isNullOrBlank()) {
                        append(entity.creatorName)
                        append(" · ")
                    }
                    if (entity.trackCount > 0) {
                        append("${entity.trackCount} 首")
                    } else {
                        append("在线歌单")
                    }
                }
                Text(
                    text = subtitle,
                    color = colors.onSurface.copy(alpha = 0.6f),
                    fontSize = 11.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    fontFamily = appFontFamily()
                )
            }
        }

        // 添加到播放队列按钮
        IconButton(
            onClick = onAddToQueue,
            modifier = Modifier.size(36.dp)
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_play_list_add_fill),
                contentDescription = stringResource(R.string.playlist_action_add_to_queue),
                tint = colors.primary,
                modifier = Modifier.size(21.dp)
            )
        }

        // 快捷播放按钮
        IconButton(
            onClick = onPlay,
            modifier = Modifier.size(36.dp)
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_play),
                contentDescription = "播放全部",
                tint = colors.primary,
                modifier = Modifier.size(26.dp)
            )
        }

        // 更多操作按钮
        IconButton(
            onClick = onShowActions,
            modifier = Modifier.size(32.dp)
        ) {
            Icon(
                imageVector = Icons.Default.MoreVert,
                contentDescription = "更多",
                tint = colors.onSurface.copy(alpha = 0.6f),
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

@Composable
private fun PrivateRecommendSectionHeader(
    title: String,
    isRefreshing: Boolean,
    isCollapsed: Boolean,
    onToggleCollapse: () -> Unit,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = themeColors()
    val brandColor = Color(0xFF1ECF96) // QQ绿

    val infiniteTransition = rememberInfiniteTransition(label = "refresh_rotation")
    val rotation by if (isRefreshing) {
        infiniteTransition.animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(
                animation = tween(800, easing = LinearEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "spin"
        )
    } else {
        remember { mutableFloatStateOf(0f) }
    }

    val arrowRotation by animateFloatAsState(
        targetValue = if (isCollapsed) -90f else 0f,
        label = "arrow_rotation"
    )

    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(50.dp)
            .padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(8.dp))
                .clickable(onClick = onToggleCollapse)
                .padding(vertical = 4.dp, horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = title,
                fontWeight = FontWeight.Bold,
                fontSize = 16.sp,
                color = colors.onSurface,
                fontFamily = appFontFamily()
            )

            Surface(
                shape = RoundedCornerShape(4.dp),
                color = brandColor.copy(alpha = 0.16f),
            ) {
                Text(
                    text = stringResource(R.string.playlist_private_recommend_badge),
                    color = brandColor,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    fontFamily = appFontFamily(),
                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.5.dp)
                )
            }

            Icon(
                imageVector = Icons.Default.KeyboardArrowDown,
                contentDescription = null,
                tint = colors.onSurface.copy(alpha = 0.6f),
                modifier = Modifier
                    .size(20.dp)
                    .rotate(arrowRotation)
            )
        }

        Spacer(Modifier.weight(1f))

        // “换一批” 刷新按钮
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(12.dp))
                .background(colors.surface.copy(alpha = 0.35f))
                .clickable(enabled = !isRefreshing, onClick = onRefresh)
                .padding(horizontal = 9.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Icon(
                imageVector = Icons.Default.Refresh,
                contentDescription = stringResource(R.string.playlist_private_recommend_refresh),
                tint = brandColor,
                modifier = Modifier
                    .size(14.dp)
                    .rotate(rotation)
            )
            Text(
                text = stringResource(R.string.playlist_private_recommend_refresh),
                fontSize = 11.5.sp,
                color = brandColor,
                fontWeight = FontWeight.Medium,
                fontFamily = appFontFamily()
            )
        }
    }
}

@Composable
private fun PrivateRecommendPlaylistItemCard(
    playlist: OnlinePlaylist,
    onClick: () -> Unit,
    onAddToQueue: () -> Unit,
    onPlay: () -> Unit,
    isLargeScreen: Boolean = false,
    modifier: Modifier = Modifier
) {
    val colors = themeColors()
    val brandColor = Color(0xFF1ECF96) // QQ绿
    val cardCorner = if (isLargeScreen) 18.dp else 16.dp
    val coverSize = if (isLargeScreen) 76.dp else 60.dp
    val coverCorner = if (isLargeScreen) 12.dp else 10.dp
    val coverDecodePx = if (isLargeScreen) 240 else 180

    Row(
        modifier = modifier
            .clip(RoundedCornerShape(cardCorner))
            .background(colors.onSurface.copy(alpha = 0.055f))
            .border(0.6.dp, colors.onSurface.copy(alpha = 0.08f), RoundedCornerShape(cardCorner))
            .clickable(onClick = onClick)
            .padding(
                horizontal = if (isLargeScreen) 14.dp else 12.dp,
                vertical = 12.dp,
            ),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // 封面
        Box(
            modifier = Modifier
                .size(coverSize)
                .clip(RoundedCornerShape(coverCorner))
                .background(colors.surface.copy(alpha = 0.5f)),
            contentAlignment = Alignment.Center
        ) {
            if (playlist.coverUrl.isNotBlank()) {
                BitmapImage(
                    key = playlist.coverUrl,
                    contentDescription = playlist.title,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop,
                    targetWidth = coverDecodePx,
                    targetHeight = coverDecodePx,
                )
            } else {
                Icon(
                    painter = painterResource(R.drawable.ic_music_2_fill),
                    contentDescription = null,
                    tint = brandColor.copy(alpha = 0.6f),
                    modifier = Modifier.size(if (isLargeScreen) 34.dp else 28.dp)
                )
            }
        }

        Spacer(Modifier.width(if (isLargeScreen) 16.dp else 14.dp))

        // 标题与副标题
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = playlist.title,
                fontWeight = FontWeight.Bold,
                color = colors.onSurface,
                fontSize = if (isLargeScreen) 16.sp else 14.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                fontFamily = appFontFamily()
            )
            Spacer(Modifier.height(if (isLargeScreen) 6.dp else 4.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(4.dp),
                    color = brandColor.copy(alpha = 0.16f),
                ) {
                    Text(
                        text = stringResource(R.string.playlist_private_recommend_badge),
                        color = brandColor,
                        fontSize = 9.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFamily = appFontFamily(),
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
                    )
                }

                val subtitle = buildString {
                    if (!playlist.description.isNullOrBlank()) {
                        append(playlist.description)
                    } else if (playlist.playCount > 0) {
                        append(formatPlayCount(playlist.playCount))
                        append("次播放")
                    } else if (playlist.trackCount > 0) {
                        append("${playlist.trackCount} 首")
                    } else {
                        append("专属推荐")
                    }
                }
                Text(
                    text = subtitle,
                    color = colors.onSurface.copy(alpha = 0.6f),
                    fontSize = 11.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    fontFamily = appFontFamily()
                )
            }
        }

        // 添加到播放队列按钮
        IconButton(
            onClick = onAddToQueue,
            modifier = Modifier.size(36.dp)
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_play_list_add_fill),
                contentDescription = stringResource(R.string.playlist_action_add_to_queue),
                tint = colors.primary,
                modifier = Modifier.size(21.dp)
            )
        }

        // 快捷播放按钮
        IconButton(
            onClick = onPlay,
            modifier = Modifier.size(36.dp)
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_play),
                contentDescription = "播放全部",
                tint = colors.primary,
                modifier = Modifier.size(26.dp)
            )
        }
    }
}

private fun formatPlayCount(count: Long): String {
    return when {
        count >= 100_000_000 -> String.format(java.util.Locale.CHINA, "%.1f亿", count / 100_000_000.0)
        count >= 10_000 -> String.format(java.util.Locale.CHINA, "%.1f万", count / 10_000.0)
        else -> count.toString()
    }
}

/**
 * 筛选为空状态展示
 */
@Composable
private fun PlaylistEmptyView(
    selectedGroup: String,
    customGroupName: String?,
    onCreatePlaylist: () -> Unit,
    onImportPlaylist: () -> Unit,
    onNavigateToSquare: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = themeColors()

    val (title, desc) = when {
        customGroupName != null -> "分组「$customGroupName」暂无歌单" to "可点击歌单右侧「⋮」菜单选择「设置分组」将其归入此分组"
        selectedGroup == "LOCAL" -> "暂无本地自建歌单" to "点击下方按钮即可创建或导入专属本地歌单"
        selectedGroup == "NETEASE" -> "暂无收藏的网易云音乐歌单" to "前往在线音乐广场点击收藏即可在此汇聚"
        selectedGroup == "QQ" -> "暂无收藏的QQ音乐歌单" to "前往在线音乐广场点击收藏即可在此汇聚"
        selectedGroup == "KUGOU" -> "暂无收藏的酷狗音乐歌单" to "前往在线音乐广场点击收藏即可在此汇聚"
        selectedGroup == "KUWO" -> "暂无收藏的酷我音乐歌单" to "前往在线音乐广场点击收藏即可在此汇聚"
        selectedGroup == "MIGU" -> "暂无收藏的咪咕音乐歌单" to "前往在线音乐广场点击收藏即可在此汇聚"
        else -> "暂无任何歌单" to "您可以创建本地歌单或在在线广场收藏歌单"
    }

    Box(
        modifier = modifier,
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
            modifier = Modifier.padding(24.dp)
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_play_list_fill),
                contentDescription = null,
                tint = colors.primary.copy(alpha = 0.4f),
                modifier = Modifier.size(56.dp)
            )
            Spacer(Modifier.height(12.dp))
            Text(
                text = title,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
                color = colors.onSurface,
                textAlign = TextAlign.Center,
                fontFamily = appFontFamily()
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = desc,
                fontSize = 12.sp,
                color = colors.onSurface.copy(alpha = 0.6f),
                textAlign = TextAlign.Center,
                fontFamily = appFontFamily()
            )
            Spacer(Modifier.height(16.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (selectedGroup in listOf("LOCAL", "ALL") || customGroupName != null) {
                    TextButton(
                        onClick = onCreatePlaylist,
                        colors = ButtonDefaults.textButtonColors(containerColor = colors.primary.copy(alpha = 0.15f)),
                        shape = RoundedCornerShape(18.dp)
                    ) {
                        Icon(Icons.Default.Add, contentDescription = null, tint = colors.primary, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("新建歌单", color = colors.primary, fontSize = 12.sp, fontWeight = FontWeight.Bold, fontFamily = appFontFamily())
                    }
                    TextButton(
                        onClick = onImportPlaylist,
                        colors = ButtonDefaults.textButtonColors(containerColor = colors.primary.copy(alpha = 0.15f)),
                        shape = RoundedCornerShape(18.dp)
                    ) {
                        Icon(painter = painterResource(R.drawable.ic_play_list_add_fill), contentDescription = null, tint = colors.primary, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("导入歌单", color = colors.primary, fontSize = 12.sp, fontWeight = FontWeight.Bold, fontFamily = appFontFamily())
                    }
                } else {
                    TextButton(
                        onClick = onNavigateToSquare,
                        colors = ButtonDefaults.textButtonColors(containerColor = colors.primary.copy(alpha = 0.15f)),
                        shape = RoundedCornerShape(18.dp)
                    ) {
                        Text("前往在线广场", color = colors.primary, fontSize = 12.sp, fontWeight = FontWeight.Bold, fontFamily = appFontFamily())
                    }
                }
            }
        }
    }
}

/**
 * 歌单名称输入弹窗 (新建 / 重命名)，统一走 Miuix 原生 WindowDialog，具备独立顶层视窗，保证 100% 绝对稳定弹出与返回手势兼容
 */
@Composable
private fun PlaylistNameDialog(
    show: Boolean,
    title: String,
    initialName: String = "",
    submitting: Boolean = false,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var name by remember(initialName, show) { mutableStateOf(initialName) }
    ActivityOverlayBackOwner(active = show)

    WindowDialog(
        show = show,
        title = title,
        modifier = Modifier.widthIn(max = LocalRawWindowLayoutProfile.current.dialogMaxWidth),
        onDismissRequest = { if (!submitting) onDismiss() },
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            MiuixTextField(
                value = name,
                onValueChange = { name = it },
                label = stringResource(R.string.playlist_name_hint),
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(16.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                MiuixTextButton(
                    text = stringResource(R.string.playlist_cancel_action),
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f),
                )
                MiuixButton(
                    onClick = { onConfirm(name.trim()) },
                    enabled = name.isNotBlank() && !submitting,
                    colors = MiuixButtonDefaults.buttonColorsPrimary(),
                    modifier = Modifier.weight(1f),
                ) {
                    Text(
                        text = stringResource(R.string.playlist_confirm_action),
                        fontFamily = appFontFamily(),
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        }
    }
}

/**
 * 通用确认弹窗 (删除 / 清空踩)，统一走 Miuix 原生 WindowDialog 确保绝对稳定弹出
 */
@Composable
private fun PlaylistConfirmDialog(
    show: Boolean,
    title: String,
    message: String,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    ActivityOverlayBackOwner(active = show)

    WindowDialog(
        show = show,
        title = title,
        summary = message,
        modifier = Modifier.widthIn(max = LocalRawWindowLayoutProfile.current.dialogMaxWidth),
        onDismissRequest = onDismiss,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            MiuixTextButton(
                text = stringResource(R.string.playlist_cancel_action),
                onClick = onDismiss,
                modifier = Modifier.weight(1f),
            )
            MiuixButton(
                onClick = onConfirm,
                colors = MiuixButtonDefaults.buttonColors(
                    color = Color(0xFFEF4444)
                ),
                modifier = Modifier.weight(1f),
            ) {
                Text(
                    text = stringResource(R.string.playlist_delete_action),
                    fontFamily = appFontFamily(),
                    color = Color.White
                )
            }
        }
    }
}

private const val PLAYLIST_VIRTUAL_ITEM_PREFIX = "raws_playlist_virtual:"

private sealed interface LocalGridCardEntry {
    data object Favorites : LocalGridCardEntry
    data object Disliked : LocalGridCardEntry
    data class User(val playlist: UserPlaylist) : LocalGridCardEntry
}

private sealed interface PlaylistVirtualItem {
    data class LocalSectionHeader(
        val count: Int,
        val isCollapsed: Boolean,
    ) : PlaylistVirtualItem

    data class AttitudeRow(
        val showFav: Boolean,
        val showDisliked: Boolean,
        val isDualTablet: Boolean,
    ) : PlaylistVirtualItem

    data class LocalGridRow(
        val entries: List<LocalGridCardEntry>,
    ) : PlaylistVirtualItem

    data class LocalPlaylistRow(
        val playlists: List<UserPlaylist>,
    ) : PlaylistVirtualItem

    data class OnlineSectionHeader(
        val platform: OnlinePlatform,
        val displayName: String,
        val count: Int,
        val brandColor: Color,
        val isCollapsed: Boolean,
    ) : PlaylistVirtualItem

    data class OnlinePlaylistRow(
        val platform: OnlinePlatform,
        val brandColor: Color,
        val entities: List<OnlinePlaylistFavoriteEntity>,
    ) : PlaylistVirtualItem

    data class PrivateRecommendHeader(
        val isRefreshing: Boolean,
        val isCollapsed: Boolean,
    ) : PlaylistVirtualItem

    data class PrivateRecommendRow(
        val playlists: List<OnlinePlaylist>,
    ) : PlaylistVirtualItem
}

/**
 * 歌单页与歌单详情页共用的 Header 封面显隐开关按钮（与横屏播放页封面开关图标视觉保持一致）。
 */
@Composable
internal fun PlaylistHeaderCoverToggleButton(
    visible: Boolean,
    activeTint: Color,
    inactiveTint: Color,
    activeBg: Color,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tint = if (visible) activeTint else inactiveTint
    val cd = stringResource(if (visible) R.string.playlist_header_cover_hide else R.string.playlist_header_cover_show)
    Box(
        modifier = modifier
            .size(28.dp)
            .clip(CircleShape)
            .background(if (visible) activeBg else Color.Transparent)
            .clickable(onClickLabel = cd, onClick = onToggle),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.size(14.dp)) {
            val stroke = 1.4.dp.toPx()
            drawRoundRect(
                color = tint,
                style = androidx.compose.ui.graphics.drawscope.Stroke(width = stroke),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(3.dp.toPx(), 3.dp.toPx()),
            )
            if (visible) {
                drawCircle(
                    color = tint,
                    radius = size.minDimension * 0.16f,
                    center = androidx.compose.ui.geometry.Offset(size.width * 0.36f, size.height * 0.36f),
                )
                drawLine(
                    color = tint,
                    start = androidx.compose.ui.geometry.Offset(size.width * 0.20f, size.height * 0.78f),
                    end = androidx.compose.ui.geometry.Offset(size.width * 0.52f, size.height * 0.50f),
                    strokeWidth = stroke,
                )
                drawLine(
                    color = tint,
                    start = androidx.compose.ui.geometry.Offset(size.width * 0.52f, size.height * 0.50f),
                    end = androidx.compose.ui.geometry.Offset(size.width * 0.82f, size.height * 0.78f),
                    strokeWidth = stroke,
                )
            } else {
                drawLine(
                    color = tint,
                    start = androidx.compose.ui.geometry.Offset(size.width * 0.18f, size.height * 0.18f),
                    end = androidx.compose.ui.geometry.Offset(size.width * 0.82f, size.height * 0.82f),
                    strokeWidth = stroke,
                )
            }
        }
    }
}

/**
 * 播放页同款大封面液态玻璃网格歌单卡片（大小屏通用，支持点击进入、长按更多与右下角悬浮播放/入队按钮）。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PlaylistPlayerStyleGridCard(
    title: String,
    subtitle: String,
    coverKey: String?,
    topTagText: String?,
    accentColor: Color,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
    onAddToQueue: (() -> Unit)? = null,
    onPlayAll: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val colors = themeColors()
    val fontFamily = appFontFamily()
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(colors.onSurface.copy(alpha = 0.055f))
            .border(0.6.dp, colors.onSurface.copy(alpha = 0.08f), RoundedCornerShape(16.dp))
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick,
            )
            .padding(8.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .clip(RoundedCornerShape(12.dp))
                .background(colors.onSurface.copy(alpha = 0.07f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_play_list_fill),
                contentDescription = null,
                tint = accentColor.copy(alpha = 0.55f),
                modifier = Modifier.size(32.dp),
            )
            if (!coverKey.isNullOrBlank()) {
                BitmapImage(
                    key = coverKey,
                    contentDescription = title,
                    contentScale = ContentScale.Crop,
                    targetWidth = 320,
                    targetHeight = 320,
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
            if (onPlayAll != null || onAddToQueue != null) {
                Row(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(6.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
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
                                painter = painterResource(R.drawable.ic_play_list_add_fill),
                                contentDescription = stringResource(R.string.playlist_action_add_to_queue),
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
                                contentDescription = title,
                                tint = Color.White,
                                modifier = Modifier.size(14.dp),
                            )
                        }
                    }
                }
            }
        }
        Spacer(modifier = Modifier.height(7.dp))
        Text(
            text = title,
            color = colors.onSurface,
            fontSize = 13.5.sp,
            fontWeight = FontWeight.Medium,
            fontFamily = fontFamily,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (subtitle.isNotBlank()) {
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = subtitle,
                color = colors.onSurface.copy(alpha = 0.62f),
                fontSize = 11.sp,
                fontFamily = fontFamily,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * 歌单页顶栏布局切换按钮：网格模式高亮显示 2×2 方格图标，列表模式显示横条图标。
 */
@Composable
private fun PlaylistLayoutToggleButton(
    isGridLayout: Boolean,
    activeTint: Color,
    inactiveTint: Color,
    activeBg: Color,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tint = if (isGridLayout) activeTint else inactiveTint
    val cd = stringResource(
        if (isGridLayout) R.string.playlist_layout_switch_list else R.string.playlist_layout_switch_grid,
    )
    Box(
        modifier = modifier
            .size(28.dp)
            .clip(CircleShape)
            .background(if (isGridLayout) activeBg else Color.Transparent)
            .clickable(onClickLabel = cd, onClick = onToggle),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.size(14.dp)) {
            val stroke = 1.4.dp.toPx()
            val gap = 2.dp.toPx()
            if (isGridLayout) {
                val cell = (size.minDimension - gap) / 2f
                val corner = androidx.compose.ui.geometry.CornerRadius(2.dp.toPx(), 2.dp.toPx())
                for (row in 0..1) {
                    for (col in 0..1) {
                        drawRoundRect(
                            color = tint,
                            topLeft = androidx.compose.ui.geometry.Offset(
                                x = col * (cell + gap),
                                y = row * (cell + gap),
                            ),
                            size = androidx.compose.ui.geometry.Size(cell, cell),
                            cornerRadius = corner,
                            style = androidx.compose.ui.graphics.drawscope.Stroke(width = stroke),
                        )
                    }
                }
            } else {
                val rowHeight = 2.4.dp.toPx()
                val step = (size.height - rowHeight * 3f) / 2f
                val corner = androidx.compose.ui.geometry.CornerRadius(1.2.dp.toPx(), 1.2.dp.toPx())
                for (row in 0..2) {
                    drawRoundRect(
                        color = tint,
                        topLeft = androidx.compose.ui.geometry.Offset(0f, row * (rowHeight + step)),
                        size = androidx.compose.ui.geometry.Size(size.width, rowHeight),
                        cornerRadius = corner,
                    )
                }
            }
        }
    }
}


