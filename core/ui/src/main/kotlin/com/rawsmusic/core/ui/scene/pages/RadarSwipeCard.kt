package com.rawsmusic.core.ui.scene.pages

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rawsmusic.core.common.ui.AppNoticeBus
import com.rawsmusic.core.common.ui.AppNoticeIcon
import com.rawsmusic.core.ui.widget.bitmaps.BitmapImage
import com.rawsmusic.core.ui.widget.player.rememberCoverAccentColor
import com.rawsmusic.module.online.model.OnlineSongItem
import com.rawsmusic.core.common.prefs.PlayedPlaylistManager
import com.rawsmusic.module.online.playback.OnlinePlaybackLauncher
import com.rawsmusic.module.online.source.qq.QqMusicApiClient
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Text

/**
 * Folia 刷歌模式（`/recommend/radar`）内存状态控制器。
 *
 * 匿名与登录态均可调用，按页递进拉取下一批雷达歌曲；
 * 刷完当前批次自动续拉下一页，支持无限刷歌。
 */
internal object RadarModeController {
    private val _songs = MutableStateFlow<List<OnlineSongItem>>(emptyList())
    val songs: StateFlow<List<OnlineSongItem>> = _songs.asStateFlow()

    private val _currentIndex = MutableStateFlow(0)
    val currentIndex: StateFlow<Int> = _currentIndex.asStateFlow()

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()

    private val seenIds = LinkedHashSet<String>()

    suspend fun loadIfEmpty() {
        if (_songs.value.isNotEmpty() || _isLoading.value) return
        loadNextBatch(resetIndex = true)
    }

    suspend fun loadNextBatch(resetIndex: Boolean = true): List<OnlineSongItem> {
        if (_isLoading.value) return _songs.value
        _isLoading.value = true
        return try {
            val fetched = QqMusicApiClient.getRadarSongs(page = null)
            val fresh = fetched.filter { it.id !in seenIds }.ifEmpty {
                seenIds.clear()
                fetched
            }
            fresh.forEach { seenIds.add(it.id) }
            if (fresh.isNotEmpty()) {
                _songs.value = fresh
                if (resetIndex) _currentIndex.value = 0
            }
            fresh
        } finally {
            _isLoading.value = false
        }
    }

    /** 替换当前展示的刷歌批次（例如自动续刷时保留当前播放歌曲在首位）。 */
    fun replaceSongs(newSongs: List<OnlineSongItem>, index: Int = 0) {
        _songs.value = newSongs
        _currentIndex.value = if (newSongs.isEmpty()) 0 else index.coerceIn(0, newSongs.lastIndex)
    }

    /** 跳到下一首；到达本批末尾时自动拉取下一页雷达歌曲。 */
    suspend fun advanceNext(): Pair<List<OnlineSongItem>, Int> {
        val list = _songs.value
        if (list.isEmpty()) {
            val loaded = loadNextBatch(resetIndex = true)
            return loaded to 0
        }
        val next = _currentIndex.value + 1
        if (next < list.size) {
            _currentIndex.value = next
            return list to next
        }
        val refreshed = loadNextBatch(resetIndex = true)
        return refreshed to 0
    }
}

/**
 * 主界面「刷歌」卡片入口（对齐 Folia 探索页 `RADAR` 刷歌模式）。
 *
 * 遵循 RawS Miuix 视觉与 `themeColors()` 规范：
 * - 点击卡片或播放按钮：立即播放当前雷达歌曲并装入队列；
 * - 点击下一首：顺滑切换下一首（本批刷完自动无感续拉下一页）；
 * - 点击刷新：立即拉取下一页全新雷达歌曲。
 */
@Composable
internal fun RadarSwipeCard(
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val colors = themeColors()
    val isDark = colors.background.luminance() < 0.5f

    val songs by RadarModeController.songs.collectAsState()
    val currentIndex by RadarModeController.currentIndex.collectAsState()
    val isLoading by RadarModeController.isLoading.collectAsState()

    LaunchedEffect(Unit) {
        RadarModeController.loadIfEmpty()
    }

    val currentSong = songs.getOrNull(currentIndex)
    val coverUrl = currentSong?.coverUrl
    val extractedAccent = rememberCoverAccentColor(coverUrl)
    val accent = if (extractedAccent == Color(0xFF6B5A70)) {
        if (isDark) Color(0xFF5FA8D3) else Color(0xFF2B7BB9)
    } else {
        extractedAccent
    }

    val shape = RoundedCornerShape(24.dp)
    val bgBrush = Brush.horizontalGradient(
        colors = if (isDark) {
            listOf(
                colors.surface.copy(alpha = 0.90f),
                accent.copy(alpha = 0.20f),
                colors.surface.copy(alpha = 0.92f),
            )
        } else {
            listOf(
                Color.White.copy(alpha = 0.94f),
                accent.copy(alpha = 0.14f),
                Color.White.copy(alpha = 0.96f),
            )
        }
    )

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

    Box(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(bgBrush)
            .border(1.dp, accent.copy(alpha = if (isDark) 0.30f else 0.20f), shape)
            .clickable(enabled = !isLoading) {
                if (songs.isNotEmpty()) {
                    playAt(songs, currentIndex)
                } else {
                    scope.launch {
                        val loaded = RadarModeController.loadNextBatch(resetIndex = true)
                        if (loaded.isNotEmpty()) {
                            playAt(loaded, 0)
                        } else {
                            AppNoticeBus.error("暂未获取到刷歌推荐，请检查网络或 API 地址")
                        }
                    }
                }
            }
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // 左侧封面
            Box(
                modifier = Modifier
                    .size(56.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(accent.copy(alpha = 0.18f)),
                contentAlignment = Alignment.Center,
            ) {
                if (!coverUrl.isNullOrBlank()) {
                    BitmapImage(
                        key = coverUrl,
                        contentDescription = currentSong.title,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.matchParentSize(),
                        targetWidth = 200,
                    )
                } else {
                    Text(
                        text = "刷",
                        color = accent,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFamily = appFontFamily(),
                    )
                }
            }

            Spacer(Modifier.width(12.dp))

            // 中间标题与当前歌曲摘要
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = "刷歌模式",
                        color = colors.onSurface,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Medium,
                        fontFamily = appFontFamily(),
                        maxLines = 1,
                    )
                    Text(
                        text = if (songs.isNotEmpty()) "${currentIndex + 1}/${songs.size}" else "Radar",
                        color = accent,
                        fontSize = 10.sp,
                        fontFamily = appFontFamily(),
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(accent.copy(alpha = 0.15f))
                            .padding(horizontal = 6.dp, vertical = 1.dp),
                    )
                }
                Spacer(Modifier.height(3.dp))
                Text(
                    text = when {
                        isLoading && currentSong == null -> "正在发现好歌…"
                        currentSong != null -> "${currentSong.title} · ${currentSong.artist}"
                        else -> "点击立即开启雷达刷歌"
                    },
                    color = colors.secondaryText,
                    fontSize = 11.sp,
                    fontFamily = appFontFamily(),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Spacer(Modifier.width(8.dp))

            // 右侧操作：换一批 / 下一首 / 播放
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(colors.onSurface.copy(alpha = 0.08f))
                        .clickable(enabled = !isLoading) {
                            scope.launch {
                                val loaded = RadarModeController.loadNextBatch(resetIndex = true)
                                if (loaded.isNotEmpty()) {
                                    AppNoticeBus.post(
                                        message = "已刷新 ${loaded.size} 首雷达歌曲",
                                        icon = AppNoticeIcon.INFO,
                                    )
                                } else {
                                    AppNoticeBus.error("刷新失败，请稍后重试")
                                }
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    if (isLoading) {
                        CircularProgressIndicator(
                            strokeWidth = 2.dp,
                            color = accent,
                            modifier = Modifier.size(16.dp),
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Filled.Refresh,
                            contentDescription = "换一批",
                            tint = colors.onSurface,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }

                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(colors.onSurface.copy(alpha = 0.08f))
                        .clickable(enabled = !isLoading) {
                            scope.launch {
                                val (list, idx) = RadarModeController.advanceNext()
                                if (list.isNotEmpty()) {
                                    playAt(list, idx)
                                }
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                        contentDescription = "下一首",
                        tint = colors.onSurface,
                        modifier = Modifier.size(18.dp),
                    )
                }

                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(CircleShape)
                        .background(accent)
                        .clickable(enabled = !isLoading) {
                            if (songs.isNotEmpty()) {
                                playAt(songs, currentIndex)
                            } else {
                                scope.launch {
                                    val loaded = RadarModeController.loadNextBatch(resetIndex = true)
                                    if (loaded.isNotEmpty()) playAt(loaded, 0)
                                }
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Filled.PlayArrow,
                        contentDescription = "播放",
                        tint = Color.White,
                        modifier = Modifier.size(21.dp),
                    )
                }
            }
        }
    }
}
