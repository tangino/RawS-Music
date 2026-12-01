package com.rawsmusic.core.ui.scene.pages

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rawsmusic.core.common.ui.AppNoticeBus
import com.rawsmusic.core.common.ui.AppNoticeIcon
import com.rawsmusic.core.ui.widget.RawMiuixOverlayDialog
import com.rawsmusic.module.data.source.SourcePlatformBindingStore
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 音源配置页上的「歌手 / 单曲寻源平台绑定」入口卡片。
 */
@Composable
fun SourcePlatformBindingSummaryCard(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MiuixTheme.colorScheme
    val snapshot by SourcePlatformBindingStore.bindings.collectAsState()
    val artistCount = snapshot.artistBindings.size
    val songCount = snapshot.songBindings.size

    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(scheme.surface)
            .border(0.5.dp, scheme.outline.copy(alpha = 0.2f), RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "歌手 / 单曲寻源平台绑定",
                fontSize = 13.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = scheme.onBackground,
            )
            Spacer(modifier = Modifier.height(3.dp))
            Text(
                text = if (artistCount == 0 && songCount == 0) {
                    "为特定歌手或单曲指定优先寻源平台（单曲优先于歌手），支持云端设置同步"
                } else {
                    "已绑定 $artistCount 位歌手 · $songCount 首单曲（单曲优先于歌手，支持云端设置同步）"
                },
                fontSize = 11.sp,
                color = scheme.onSurfaceVariantSummary,
            )
        }
        Spacer(modifier = Modifier.width(10.dp))
        Text(
            text = "管理 ›",
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            color = scheme.primary,
        )
    }
}

private enum class BindingManagerTab {
    ARTIST,
    SONG,
}

/**
 * 集中管理全部歌手 / 单曲寻源平台绑定的弹窗。
 *
 * 采用「顶部 Tab 固定 + 中间内容自适应滚动 + 底部操作栏固定」结构，
 * 兼容横屏、小屏与软键盘弹起场景，确保所有按钮与规则完整可见。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SourcePlatformBindingManagerDialog(
    show: Boolean,
    onDismiss: () -> Unit,
) {
    if (!show) return
    val scheme = MiuixTheme.colorScheme
    val snapshot by SourcePlatformBindingStore.bindings.collectAsState()
    val screenHeightDp = LocalConfiguration.current.screenHeightDp
    val maxBodyHeight = (screenHeightDp * 0.52f).coerceIn(200f, 440f).dp

    var currentTab by remember { mutableStateOf(BindingManagerTab.ARTIST) }
    var artistInput by remember { mutableStateOf("") }
    var songTitleInput by remember { mutableStateOf("") }
    var songArtistInput by remember { mutableStateOf("") }
    var selectedPlatformId by remember { mutableStateOf("wy") }

    RawMiuixOverlayDialog(
        show = true,
        title = "寻源平台绑定管理",
        summary = "优先从绑定平台解析，未命中自动降级兜底",
        backgroundColor = scheme.surface,
        onDismissRequest = onDismiss,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            // 顶部 Tab 切换固定显示
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                BindingModeTabChip(
                    label = "歌手绑定 (${snapshot.artistBindings.size})",
                    selected = currentTab == BindingManagerTab.ARTIST,
                    onClick = { currentTab = BindingManagerTab.ARTIST },
                    modifier = Modifier.weight(1f),
                )
                BindingModeTabChip(
                    label = "单曲绑定 (${snapshot.songBindings.size})",
                    selected = currentTab == BindingManagerTab.SONG,
                    onClick = { currentTab = BindingManagerTab.SONG },
                    modifier = Modifier.weight(1f),
                )
            }

            Spacer(modifier = Modifier.height(10.dp))

            // 中间表单与列表统一可滚动，避免横屏/内容过多时把底部按钮挤出屏幕
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = maxBodyHeight)
                    .verticalScroll(rememberScrollState()),
            ) {
                if (currentTab == BindingManagerTab.ARTIST) {
                    CompactBindingInput(
                        value = artistInput,
                        onValueChange = { artistInput = it },
                        placeholder = "歌手名称（如：周杰伦）",
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        CompactBindingInput(
                            value = songTitleInput,
                            onValueChange = { songTitleInput = it },
                            placeholder = "歌曲名称（必填）",
                            modifier = Modifier.weight(1f),
                        )
                        CompactBindingInput(
                            value = songArtistInput,
                            onValueChange = { songArtistInput = it },
                            placeholder = "歌手（可选）",
                            modifier = Modifier.weight(1f),
                        )
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))

                PlatformChoiceFlowRow(
                    selectedPlatformId = selectedPlatformId,
                    onSelect = { selectedPlatformId = it },
                    compact = true,
                )

                Spacer(modifier = Modifier.height(8.dp))

                CompactActionPillButton(
                    text = if (currentTab == BindingManagerTab.ARTIST) "保存歌手绑定" else "保存单曲绑定",
                    emphasized = true,
                    onClick = {
                        val platformLabel = SourcePlatformBindingStore.platformDisplayName(selectedPlatformId)
                        if (currentTab == BindingManagerTab.ARTIST) {
                            val artist = artistInput.trim()
                            if (artist.isBlank()) {
                                AppNoticeBus.error("请输入歌手名称")
                            } else if (SourcePlatformBindingStore.bindArtist(artist, selectedPlatformId)) {
                                artistInput = ""
                                AppNoticeBus.post("已将歌手「$artist」绑定至 $platformLabel", AppNoticeIcon.INFO)
                            }
                        } else {
                            val title = songTitleInput.trim()
                            val artist = songArtistInput.trim()
                            if (title.isBlank()) {
                                AppNoticeBus.error("请输入歌曲名称")
                            } else if (SourcePlatformBindingStore.bindSong(title, artist, selectedPlatformId)) {
                                songTitleInput = ""
                                songArtistInput = ""
                                AppNoticeBus.post("已将单曲「$title」绑定至 $platformLabel", AppNoticeIcon.INFO)
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )

                Spacer(modifier = Modifier.height(10.dp))

                val isEmpty = if (currentTab == BindingManagerTab.ARTIST) {
                    snapshot.artistBindings.isEmpty()
                } else {
                    snapshot.songBindings.isEmpty()
                }

                if (isEmpty) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(scheme.surfaceContainer.copy(alpha = 0.55f))
                            .padding(vertical = 14.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = if (currentTab == BindingManagerTab.ARTIST) "暂无歌手绑定规则" else "暂无单曲绑定规则",
                            fontSize = 12.sp,
                            color = scheme.onSurfaceVariantSummary,
                        )
                    }
                } else {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (currentTab == BindingManagerTab.ARTIST) {
                            snapshot.artistBindings.forEach { item ->
                                BindingRuleItemRow(
                                    title = item.artist,
                                    subtitle = "绑定平台：${SourcePlatformBindingStore.platformDisplayName(item.platformId)}",
                                    onEditClick = {
                                        artistInput = item.artist
                                        selectedPlatformId = item.platformId
                                    },
                                    onDeleteClick = {
                                        SourcePlatformBindingStore.removeArtistBinding(item.artist)
                                        AppNoticeBus.post("已取消歌手「${item.artist}」的平台绑定", AppNoticeIcon.INFO)
                                    },
                                )
                            }
                        } else {
                            snapshot.songBindings.forEach { item ->
                                val subtitleText = buildString {
                                    if (item.artist.isNotBlank()) {
                                        append(item.artist)
                                        append(" · ")
                                    }
                                    append("绑定平台：")
                                    append(SourcePlatformBindingStore.platformDisplayName(item.platformId))
                                }
                                BindingRuleItemRow(
                                    title = item.title,
                                    subtitle = subtitleText,
                                    onEditClick = {
                                        songTitleInput = item.title
                                        songArtistInput = item.artist
                                        selectedPlatformId = item.platformId
                                    },
                                    onDeleteClick = {
                                        SourcePlatformBindingStore.removeSongBinding(item.title, item.artist)
                                        AppNoticeBus.post("已取消单曲「${item.title}」的平台绑定", AppNoticeIcon.INFO)
                                    },
                                )
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // 底部操作栏固定可见
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (snapshot.artistBindings.isNotEmpty() || snapshot.songBindings.isNotEmpty()) {
                    CompactActionPillButton(
                        text = "清空全部",
                        emphasized = false,
                        onClick = {
                            SourcePlatformBindingStore.clearAll()
                            AppNoticeBus.post("已清空全部寻源平台绑定规则", AppNoticeIcon.INFO)
                        },
                        modifier = Modifier.weight(1f),
                    )
                }
                CompactActionPillButton(
                    text = "完成",
                    emphasized = false,
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

/**
 * 单曲快捷绑定弹窗（供歌曲长按/更多操作菜单及搜歌列表直接调用）。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun QuickSongPlatformBindingDialog(
    title: String,
    artist: String,
    onDismiss: () -> Unit,
) {
    val scheme = MiuixTheme.colorScheme
    val snapshot by SourcePlatformBindingStore.bindings.collectAsState()
    val artistCandidates = remember(artist) { SourcePlatformBindingStore.splitArtistNames(artist) }
    val screenHeightDp = LocalConfiguration.current.screenHeightDp
    val maxBodyHeight = (screenHeightDp * 0.50f).coerceIn(180f, 380f).dp

    var bindForArtist by remember(title, artist) { mutableStateOf(false) }
    var chosenArtist by remember(artistCandidates) {
        mutableStateOf(artistCandidates.firstOrNull().orEmpty())
    }

    val existingSongBinding = remember(snapshot, title, artist) {
        SourcePlatformBindingStore.findSongBinding(title, artist)
    }
    val existingArtistBinding = remember(snapshot, chosenArtist, artist) {
        if (chosenArtist.isNotBlank()) SourcePlatformBindingStore.findArtistBinding(chosenArtist)
        else SourcePlatformBindingStore.findArtistBinding(artist)
    }
    val activePlatformId = if (bindForArtist) existingArtistBinding?.platformId else existingSongBinding?.platformId

    val statusHint = remember(existingSongBinding, existingArtistBinding) {
        when {
            existingSongBinding != null ->
                "当前单曲已绑定：${SourcePlatformBindingStore.platformDisplayName(existingSongBinding.platformId)}"
            existingArtistBinding != null ->
                "当前继承歌手「${existingArtistBinding.artist}」绑定：${SourcePlatformBindingStore.platformDisplayName(existingArtistBinding.platformId)}"
            else ->
                "当前未绑定寻源平台（跟随默认寻源策略）"
        }
    }

    RawMiuixOverlayDialog(
        show = true,
        title = "绑定寻源平台",
        summary = "$title${if (artist.isNotBlank()) " · $artist" else ""}",
        backgroundColor = scheme.surface,
        onDismissRequest = onDismiss,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = maxBodyHeight)
                    .verticalScroll(rememberScrollState()),
            ) {
                Text(
                    text = statusHint,
                    fontSize = 11.5.sp,
                    color = scheme.primary,
                )
                Spacer(modifier = Modifier.height(10.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    BindingModeTabChip(
                        label = "仅绑定当前单曲",
                        selected = !bindForArtist,
                        onClick = { bindForArtist = false },
                        modifier = Modifier.weight(1f),
                    )
                    if (artistCandidates.isNotEmpty()) {
                        BindingModeTabChip(
                            label = "绑定该歌手全部歌曲",
                            selected = bindForArtist,
                            onClick = { bindForArtist = true },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }

                if (bindForArtist && artistCandidates.size > 1) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "选择要绑定的歌手",
                        fontSize = 11.5.sp,
                        color = scheme.onSurfaceVariantSummary,
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        artistCandidates.forEach { candidate ->
                            val selected = candidate == chosenArtist
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(
                                        if (selected) scheme.primary.copy(alpha = 0.16f)
                                        else scheme.surfaceContainer.copy(alpha = 0.7f),
                                    )
                                    .border(
                                        width = if (selected) 1.dp else 0.5.dp,
                                        color = if (selected) scheme.primary else scheme.outline.copy(alpha = 0.25f),
                                        shape = RoundedCornerShape(999.dp),
                                    )
                                    .clickable { chosenArtist = candidate }
                                    .padding(horizontal = 10.dp, vertical = 5.dp),
                            ) {
                                Text(
                                    text = candidate,
                                    fontSize = 12.sp,
                                    color = if (selected) scheme.primary else scheme.onSurface,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = "点击选择优先寻源平台",
                    fontSize = 11.5.sp,
                    color = scheme.onSurfaceVariantSummary,
                )
                Spacer(modifier = Modifier.height(6.dp))

                PlatformChoiceFlowRow(
                    selectedPlatformId = activePlatformId.orEmpty(),
                    onSelect = { platformId ->
                        val label = SourcePlatformBindingStore.platformDisplayName(platformId)
                        if (bindForArtist) {
                            val targetArtist = chosenArtist.ifBlank { artist.trim() }
                            if (targetArtist.isNotBlank() && SourcePlatformBindingStore.bindArtist(targetArtist, platformId)) {
                                AppNoticeBus.post("已将歌手「$targetArtist」绑定至 $label", AppNoticeIcon.INFO)
                                onDismiss()
                            }
                        } else {
                            if (SourcePlatformBindingStore.bindSong(title, artist, platformId)) {
                                AppNoticeBus.post("已将单曲「$title」绑定至 $label", AppNoticeIcon.INFO)
                                onDismiss()
                            }
                        }
                    },
                    compact = true,
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val canClear = if (bindForArtist) existingArtistBinding != null else existingSongBinding != null
                if (canClear) {
                    CompactActionPillButton(
                        text = if (bindForArtist) "取消歌手绑定" else "取消单曲绑定",
                        emphasized = false,
                        onClick = {
                            if (bindForArtist) {
                                val target = existingArtistBinding?.artist ?: chosenArtist
                                SourcePlatformBindingStore.removeArtistBinding(target)
                                AppNoticeBus.post("已取消歌手「$target」的平台绑定", AppNoticeIcon.INFO)
                            } else {
                                SourcePlatformBindingStore.removeSongBinding(title, artist)
                                AppNoticeBus.post("已取消单曲「$title」的平台绑定", AppNoticeIcon.INFO)
                            }
                            onDismiss()
                        },
                        modifier = Modifier.weight(1f),
                    )
                }
                CompactActionPillButton(
                    text = "关闭",
                    emphasized = false,
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun CompactBindingInput(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
) {
    val scheme = MiuixTheme.colorScheme
    Box(
        modifier = modifier
            .height(40.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(scheme.surfaceContainer.copy(alpha = 0.85f))
            .border(0.5.dp, scheme.outline.copy(alpha = 0.25f), RoundedCornerShape(12.dp))
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        if (value.isEmpty()) {
            Text(
                text = placeholder,
                fontSize = 12.5.sp,
                color = scheme.onSurfaceVariantSummary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = true,
            cursorBrush = SolidColor(scheme.primary),
            textStyle = TextStyle(
                color = scheme.onSurface,
                fontSize = 13.sp,
            ),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun CompactActionPillButton(
    text: String,
    emphasized: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MiuixTheme.colorScheme
    Box(
        modifier = modifier
            .height(38.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(
                if (emphasized) scheme.primary.copy(alpha = 0.18f)
                else scheme.surfaceContainer.copy(alpha = 0.85f),
            )
            .border(
                width = if (emphasized) 1.dp else 0.5.dp,
                color = if (emphasized) scheme.primary else scheme.outline.copy(alpha = 0.22f),
                shape = RoundedCornerShape(12.dp),
            )
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            fontSize = 13.sp,
            fontWeight = if (emphasized) FontWeight.SemiBold else FontWeight.Medium,
            color = if (emphasized) scheme.primary else scheme.onSurface,
            maxLines = 1,
        )
    }
}

@Composable
private fun BindingModeTabChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MiuixTheme.colorScheme
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(
                if (selected) scheme.primary.copy(alpha = 0.16f)
                else scheme.surfaceContainer.copy(alpha = 0.65f),
            )
            .border(
                width = if (selected) 1.2.dp else 0.5.dp,
                color = if (selected) scheme.primary else scheme.outline.copy(alpha = 0.22f),
                shape = RoundedCornerShape(10.dp),
            )
            .clickable(onClick = onClick)
            .padding(vertical = 7.dp, horizontal = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) scheme.primary else scheme.onSurfaceVariantSummary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PlatformChoiceFlowRow(
    selectedPlatformId: String,
    onSelect: (String) -> Unit,
    compact: Boolean = false,
) {
    val scheme = MiuixTheme.colorScheme
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 8.dp),
        verticalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 8.dp),
    ) {
        SourcePlatformBindingStore.supportedPlatforms.forEach { platform ->
            val selected = platform.id == selectedPlatformId
            val displayLabel = if (compact) {
                platform.displayName.removeSuffix("音乐").trim()
            } else {
                platform.displayName
            }
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(
                        if (selected) scheme.primary.copy(alpha = 0.18f)
                        else scheme.surfaceContainer.copy(alpha = 0.72f),
                    )
                    .border(
                        width = if (selected) 1.2.dp else 0.5.dp,
                        color = if (selected) scheme.primary else scheme.outline.copy(alpha = 0.25f),
                        shape = RoundedCornerShape(999.dp),
                    )
                    .clickable { onSelect(platform.id) }
                    .padding(
                        horizontal = if (compact) 10.dp else 12.dp,
                        vertical = if (compact) 5.dp else 7.dp,
                    ),
            ) {
                Text(
                    text = displayLabel,
                    fontSize = 12.sp,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (selected) scheme.primary else scheme.onSurface,
                )
            }
        }
    }
}

@Composable
private fun BindingRuleItemRow(
    title: String,
    subtitle: String,
    onEditClick: () -> Unit,
    onDeleteClick: () -> Unit,
) {
    val scheme = MiuixTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(scheme.surfaceContainer.copy(alpha = 0.65f))
            .clickable(onClick = onEditClick)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                color = scheme.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(modifier = Modifier.height(1.dp))
            Text(
                text = subtitle,
                fontSize = 11.sp,
                color = scheme.onSurfaceVariantSummary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = "删除",
            fontSize = 12.sp,
            color = scheme.primary,
            modifier = Modifier
                .clip(RoundedCornerShape(8.dp))
                .clickable(onClick = onDeleteClick)
                .padding(horizontal = 8.dp, vertical = 4.dp),
        )
    }
}
