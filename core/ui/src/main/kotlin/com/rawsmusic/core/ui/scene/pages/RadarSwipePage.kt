package com.rawsmusic.core.ui.scene.pages

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rawsmusic.core.common.prefs.PlayedPlaylistManager
import com.rawsmusic.core.common.ui.AppNoticeBus
import com.rawsmusic.core.common.ui.AppNoticeIcon
import com.rawsmusic.core.ui.systemui.rawStableStatusBarTopPadding
import com.rawsmusic.core.ui.widget.bitmaps.BitmapImage
import com.rawsmusic.module.online.model.OnlineSongItem
import com.rawsmusic.module.online.playback.OnlinePlaybackLauncher
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Text

/**
 * 刷歌模式页面（对应主界面卡片 [com.rawsmusic.core.ui.scene.NavScene.RADAR_SWIPE]）。
 *
 * 复用 [RadarModeController] 的 Folia `/recommend/radar` 分页拉取与无限续播逻辑。
 */
@Composable
internal fun RadarSwipePage(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val colors = themeColors()
    val songs by RadarModeController.songs.collectAsState()
    val currentIndex by RadarModeController.currentIndex.collectAsState()
    val isLoading by RadarModeController.isLoading.collectAsState()

    LaunchedEffect(Unit) {
        RadarModeController.loadIfEmpty()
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

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(colors.background)
            .padding(top = rawStableStatusBarTopPadding()),
    ) {
        // 顶部返回栏
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onBack),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "返回",
                    tint = colors.onSurface,
                    modifier = Modifier.size(22.dp),
                )
            }
            Spacer(Modifier.width(8.dp))
            Text(
                text = "刷歌模式",
                color = colors.onSurface,
                fontSize = 18.sp,
                fontWeight = FontWeight.Medium,
                fontFamily = appFontFamily(),
                modifier = Modifier.weight(1f),
            )
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(CircleShape)
                    .background(colors.surface)
                    .clickable(enabled = !isLoading) {
                        scope.launch {
                            val refreshed = RadarModeController.loadNextBatch(resetIndex = true)
                            if (refreshed.isNotEmpty()) {
                                AppNoticeBus.post("已刷新 ${refreshed.size} 首雷达歌曲", AppNoticeIcon.INFO)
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
                        color = colors.primary,
                        modifier = Modifier.size(18.dp),
                    )
                } else {
                    Icon(
                        imageVector = Icons.Filled.Refresh,
                        contentDescription = "换一批",
                        tint = colors.onSurface,
                        modifier = Modifier.size(19.dp),
                    )
                }
            }
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item(key = "radar_hero_card") {
                RadarSwipeCard()
                Spacer(Modifier.height(6.dp))
            }

            if (songs.isEmpty() && isLoading) {
                item(key = "radar_loading") {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 40.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator(color = colors.primary)
                    }
                }
            } else if (songs.isEmpty()) {
                item(key = "radar_empty") {
                    Text(
                        text = "暂未获取到雷达歌曲，点击右上角刷新重试",
                        color = colors.secondaryText,
                        fontSize = 13.sp,
                        fontFamily = appFontFamily(),
                        modifier = Modifier.padding(vertical = 28.dp),
                    )
                }
            } else {
                itemsIndexed(songs, key = { idx, item -> "${item.id}_$idx" }) { index, song ->
                    val isCurrent = index == currentIndex
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .background(
                                if (isCurrent) colors.primary.copy(alpha = 0.14f) else colors.surface,
                            )
                            .clickable { playAt(songs, index) }
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(48.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(colors.primary.copy(alpha = 0.12f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            val cover = song.coverUrl
                            if (!cover.isNullOrBlank()) {
                                BitmapImage(
                                    key = cover,
                                    contentDescription = song.title,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.matchParentSize(),
                                    targetWidth = 160,
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Filled.PlayArrow,
                                    contentDescription = null,
                                    tint = colors.primary,
                                )
                            }
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = song.title,
                                color = if (isCurrent) colors.primary else colors.onSurface,
                                fontSize = 15.sp,
                                fontWeight = if (isCurrent) FontWeight.Medium else FontWeight.Normal,
                                fontFamily = appFontFamily(),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = listOfNotNull(
                                    song.artist.takeIf { it.isNotBlank() },
                                    song.album.takeIf { it.isNotBlank() },
                                ).joinToString(" · "),
                                color = colors.secondaryText,
                                fontSize = 11.sp,
                                fontFamily = appFontFamily(),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (isCurrent) {
                            Spacer(Modifier.width(8.dp))
                            Box(
                                modifier = Modifier
                                    .size(30.dp)
                                    .clip(CircleShape)
                                    .background(colors.primary)
                                    .clickable {
                                        scope.launch {
                                            val (list, idx) = RadarModeController.advanceNext()
                                            if (list.isNotEmpty()) playAt(list, idx)
                                        }
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                                    contentDescription = "下一首",
                                    tint = Color.White,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                    }
                }
            }

            item(key = "radar_bottom_spacer") {
                Spacer(Modifier.height(160.dp))
            }
        }
    }
}
