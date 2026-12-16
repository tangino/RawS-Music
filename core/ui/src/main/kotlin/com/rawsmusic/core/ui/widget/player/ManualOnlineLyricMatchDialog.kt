package com.rawsmusic.core.ui.widget.player

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.rawsmusic.core.common.model.AudioFile
import com.rawsmusic.core.ui.R
import com.rawsmusic.core.ui.scene.pages.appFontFamily
import com.rawsmusic.core.ui.scene.pages.themeColors
import com.rawsmusic.module.online.lyric.OnlineLyricFetcher
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton

/**
 * 全局手动匹配网络歌词入口桥接（由 MainActivity 顶层注入），
 * 供全屏歌词页、频谱页、三栏播放页「更多」菜单及无歌词空态页统一唤起。
 */
data class ManualLyricMatchActions(
    val onOpen: (AudioFile) -> Unit,
    val getCurrentSong: () -> AudioFile? = { null },
)

val LocalManualLyricMatchActions = staticCompositionLocalOf<ManualLyricMatchActions?> { null }

private data class LyricPlatformOption(
    val key: String?,
    val labelRes: Int,
)

private val MANUAL_LYRIC_PLATFORMS = listOf(
    LyricPlatformOption(null, R.string.manual_lyric_platform_all),
    LyricPlatformOption("qq", R.string.manual_lyric_platform_qq),
    LyricPlatformOption("netease", R.string.manual_lyric_platform_netease),
    LyricPlatformOption("kuwo", R.string.manual_lyric_platform_kuwo),
    LyricPlatformOption("kugou", R.string.manual_lyric_platform_kugou),
)

private val LRC_TAG_STRIP_REGEX = Regex("\\[[^\\]]*]")

/**
 * 手动匹配网络歌词弹窗（Miuix 风格）：
 * - 支持独立编辑歌名与歌手（歌手可留空只按歌名搜）
 * - 支持全部平台并发检索或单平台筛选（QQ / 网易云 / 酷我 / 酷狗）
 * - 点击候选即时拉取并预览歌词正文，确认后一键应用并持久化覆盖
 * - 支持一键恢复自动匹配
 */
@Composable
fun ManualOnlineLyricMatchDialog(
    song: AudioFile,
    hasManualOverride: Boolean,
    onApplyLyric: (AudioFile, String) -> Unit,
    onResetOverride: (AudioFile) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = themeColors()
    val fontFamily = appFontFamily()
    val scope = rememberCoroutineScope()
    val dialogShape = RoundedCornerShape(22.dp)

    var titleQuery by remember(song.path) { mutableStateOf(song.displayName.trim()) }
    var artistQuery by remember(song.path) {
        mutableStateOf(
            song.artist.trim().takeUnless {
                it.equals("未知歌手", ignoreCase = true) ||
                    it.equals("unknown", ignoreCase = true) ||
                    it.equals("<unknown>", ignoreCase = true)
            }.orEmpty()
        )
    }
    var selectedPlatform by remember(song.path) { mutableStateOf<String?>(null) }
    var searchTrigger by remember(song.path) { mutableIntStateOf(1) }
    var searching by remember { mutableStateOf(false) }
    var candidates by remember(song.path) {
        mutableStateOf<List<OnlineLyricFetcher.ManualLyricCandidate>>(emptyList())
    }
    var expandedKey by remember(song.path) { mutableStateOf<String?>(null) }
    val previewCache = remember(song.path) { mutableStateMapOf<String, String>() }
    val previewLoading = remember(song.path) { mutableStateMapOf<String, Boolean>() }
    val previewEmpty = remember(song.path) { mutableStateMapOf<String, Boolean>() }

    LaunchedEffect(song.path, selectedPlatform, searchTrigger) {
        val qTitle = titleQuery.trim()
        val qArtist = artistQuery.trim()
        if (qTitle.isEmpty() && qArtist.isEmpty()) {
            candidates = emptyList()
            searching = false
            return@LaunchedEffect
        }
        searching = true
        expandedKey = null
        val result = OnlineLyricFetcher.searchManualCandidates(
            title = qTitle,
            artist = qArtist,
            platformFilter = selectedPlatform,
        )
        candidates = result
        searching = false
    }

    fun requestPreview(candidate: OnlineLyricFetcher.ManualLyricCandidate) {
        val key = "${candidate.platform}:${candidate.songId}:${candidate.accessKey}"
        if (expandedKey == key) {
            expandedKey = null
            return
        }
        expandedKey = key
        if (previewCache.containsKey(key) || previewLoading[key] == true) return
        previewLoading[key] = true
        previewEmpty[key] = false
        scope.launch {
            val lrc = OnlineLyricFetcher.fetchCandidateLyric(candidate)
            previewLoading[key] = false
            if (lrc.isNullOrBlank()) {
                previewEmpty[key] = true
            } else {
                previewCache[key] = lrc
            }
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth(0.92f)
                .widthIn(min = 320.dp, max = 520.dp)
                .clip(dialogShape)
                .background(colors.surface)
                .border(0.6.dp, colors.outline.copy(alpha = 0.22f), dialogShape)
                .padding(horizontal = 18.dp, vertical = 16.dp),
        ) {
            // 标题与当前曲目
            Text(
                text = stringResource(R.string.manual_lyric_dialog_title),
                color = colors.onSurface,
                fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold,
                fontFamily = fontFamily,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = listOfNotNull(
                    song.displayName.takeIf { it.isNotBlank() },
                    song.artist.takeIf { it.isNotBlank() },
                ).joinToString(" · "),
                color = colors.secondaryText,
                fontSize = 12.sp,
                fontFamily = fontFamily,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )

            Spacer(Modifier.height(12.dp))

            // 双输入框：歌名 + 歌手（歌手可留空只按歌名搜）
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ManualLyricInputBox(
                    value = titleQuery,
                    onValueChange = { titleQuery = it },
                    placeholder = stringResource(R.string.manual_lyric_title_hint),
                    onSearch = { searchTrigger++ },
                    modifier = Modifier.weight(1.25f),
                )
                ManualLyricInputBox(
                    value = artistQuery,
                    onValueChange = { artistQuery = it },
                    placeholder = stringResource(R.string.manual_lyric_artist_hint),
                    onSearch = { searchTrigger++ },
                    modifier = Modifier.weight(1f),
                )
                Box(
                    modifier = Modifier
                        .height(38.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(colors.primary)
                        .clickable { searchTrigger++ }
                        .padding(horizontal = 14.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = stringResource(R.string.manual_lyric_search_action),
                        color = colors.onPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        fontFamily = fontFamily,
                    )
                }
            }

            Spacer(Modifier.height(10.dp))

            // 平台筛选胶囊
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                MANUAL_LYRIC_PLATFORMS.forEach { option ->
                    val selected = selectedPlatform == option.key
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(
                                if (selected) colors.primary.copy(alpha = 0.18f)
                                else colors.onSurface.copy(alpha = 0.06f)
                            )
                            .border(
                                width = 0.6.dp,
                                color = if (selected) colors.primary.copy(alpha = 0.55f)
                                else colors.outline.copy(alpha = 0.16f),
                                shape = RoundedCornerShape(999.dp),
                            )
                            .clickable { selectedPlatform = option.key }
                            .padding(horizontal = 12.dp, vertical = 5.dp),
                    ) {
                        Text(
                            text = stringResource(option.labelRes),
                            color = if (selected) colors.primary else colors.onSurface.copy(alpha = 0.78f),
                            fontSize = 12.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            fontFamily = fontFamily,
                            maxLines = 1,
                        )
                    }
                }
            }

            Spacer(Modifier.height(10.dp))

            // 候选结果区域
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 180.dp, max = 340.dp),
                contentAlignment = Alignment.Center,
            ) {
                when {
                    searching -> {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(24.dp),
                                strokeWidth = 2.4.dp,
                                color = colors.primary,
                            )
                            Spacer(Modifier.height(8.dp))
                            Text(
                                text = stringResource(R.string.manual_lyric_searching),
                                color = colors.secondaryText,
                                fontSize = 12.sp,
                                fontFamily = fontFamily,
                            )
                        }
                    }
                    candidates.isEmpty() -> {
                        Text(
                            text = stringResource(R.string.manual_lyric_empty_result),
                            color = colors.secondaryText,
                            fontSize = 13.sp,
                            fontFamily = fontFamily,
                        )
                    }
                    else -> {
                        LazyColumn(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            items(
                                items = candidates,
                                key = { "${it.platform}:${it.songId}:${it.accessKey}" },
                            ) { cand ->
                                val key = "${cand.platform}:${cand.songId}:${cand.accessKey}"
                                val isExpanded = expandedKey == key
                                val previewLrc = previewCache[key]
                                val isLoadingPreview = previewLoading[key] == true
                                val isPreviewEmpty = previewEmpty[key] == true
                                val itemShape = RoundedCornerShape(14.dp)

                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(itemShape)
                                        .background(
                                            if (isExpanded) colors.primary.copy(alpha = 0.08f)
                                            else colors.onSurface.copy(alpha = 0.045f)
                                        )
                                        .border(
                                            width = 0.6.dp,
                                            color = if (isExpanded) colors.primary.copy(alpha = 0.35f)
                                            else colors.outline.copy(alpha = 0.12f),
                                            shape = itemShape,
                                        )
                                        .clickable { requestPreview(cand) }
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = cand.title,
                                                color = colors.onSurface,
                                                fontSize = 14.sp,
                                                fontWeight = FontWeight.Medium,
                                                fontFamily = fontFamily,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            Spacer(Modifier.height(2.dp))
                                            val subtitle = buildString {
                                                append(cand.artist.ifBlank { stringResource(R.string.player_unknown_artist) })
                                                if (cand.album.isNotBlank()) {
                                                    append(" · ")
                                                    append(cand.album)
                                                }
                                            }
                                            Text(
                                                text = subtitle,
                                                color = colors.secondaryText,
                                                fontSize = 11.5.sp,
                                                fontFamily = fontFamily,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                        Spacer(Modifier.width(8.dp))
                                        PlatformBadge(
                                            platform = cand.platform,
                                            label = cand.platformLabel,
                                        )
                                    }

                                    if (isExpanded) {
                                        Spacer(Modifier.height(8.dp))
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clip(RoundedCornerShape(10.dp))
                                                .background(colors.onSurface.copy(alpha = 0.04f))
                                                .padding(horizontal = 10.dp, vertical = 8.dp),
                                        ) {
                                            when {
                                                isLoadingPreview -> {
                                                    Row(
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                                    ) {
                                                        CircularProgressIndicator(
                                                            modifier = Modifier.size(14.dp),
                                                            strokeWidth = 1.8.dp,
                                                            color = colors.primary,
                                                        )
                                                        Text(
                                                            text = stringResource(R.string.manual_lyric_loading_preview),
                                                            color = colors.secondaryText,
                                                            fontSize = 11.5.sp,
                                                            fontFamily = fontFamily,
                                                        )
                                                    }
                                                }
                                                isPreviewEmpty || previewLrc.isNullOrBlank() -> {
                                                    Text(
                                                        text = stringResource(R.string.manual_lyric_preview_unavailable),
                                                        color = colors.secondaryText,
                                                        fontSize = 11.5.sp,
                                                        fontFamily = fontFamily,
                                                    )
                                                }
                                                else -> {
                                                    val previewText = remember(previewLrc) {
                                                        formatLyricPreviewLines(previewLrc, maxLines = 6)
                                                    }
                                                    Column(modifier = Modifier.fillMaxWidth()) {
                                                        Text(
                                                            text = previewText.ifBlank {
                                                                stringResource(R.string.manual_lyric_preview_unavailable)
                                                            },
                                                            color = colors.onSurface.copy(alpha = 0.85f),
                                                            fontSize = 11.5.sp,
                                                            lineHeight = 16.sp,
                                                            fontFamily = fontFamily,
                                                        )
                                                        Spacer(Modifier.height(8.dp))
                                                        Row(
                                                            modifier = Modifier.fillMaxWidth(),
                                                            horizontalArrangement = Arrangement.End,
                                                        ) {
                                                            Box(
                                                                modifier = Modifier
                                                                    .clip(RoundedCornerShape(999.dp))
                                                                    .background(colors.primary)
                                                                    .clickable {
                                                                        onApplyLyric(song, previewLrc)
                                                                        onDismiss()
                                                                    }
                                                                    .padding(horizontal = 14.dp, vertical = 6.dp),
                                                            ) {
                                                                Text(
                                                                    text = stringResource(R.string.manual_lyric_apply_action),
                                                                    color = colors.onPrimary,
                                                                    fontSize = 12.sp,
                                                                    fontWeight = FontWeight.Medium,
                                                                    fontFamily = fontFamily,
                                                                )
                                                            }
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(12.dp))

            // 底部按钮行
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (hasManualOverride) {
                    TextButton(
                        text = stringResource(R.string.manual_lyric_reset_auto),
                        onClick = {
                            onResetOverride(song)
                            onDismiss()
                        },
                        modifier = Modifier.weight(1f),
                    )
                }
                TextButton(
                    text = stringResource(R.string.manual_lyric_close),
                    onClick = onDismiss,
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun ManualLyricInputBox(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    onSearch: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = themeColors()
    val fontFamily = appFontFamily()
    val shape = RoundedCornerShape(12.dp)
    Row(
        modifier = modifier
            .height(38.dp)
            .clip(shape)
            .background(colors.onSurface.copy(alpha = 0.06f))
            .border(0.6.dp, colors.outline.copy(alpha = 0.16f), shape)
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (value.isEmpty()) {
                Text(
                    text = placeholder,
                    color = colors.secondaryText.copy(alpha = 0.7f),
                    fontSize = 13.sp,
                    fontFamily = fontFamily,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                textStyle = TextStyle(
                    color = colors.onSurface,
                    fontSize = 13.sp,
                    fontFamily = fontFamily,
                ),
                cursorBrush = SolidColor(colors.primary),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { onSearch() }),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (value.isNotEmpty()) {
            Spacer(Modifier.width(4.dp))
            Box(
                modifier = Modifier
                    .size(20.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .clickable { onValueChange("") },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_close),
                    contentDescription = null,
                    tint = colors.secondaryText,
                    modifier = Modifier.size(13.dp),
                )
            }
        }
    }
}

@Composable
private fun PlatformBadge(
    platform: String,
    label: String,
) {
    val fontFamily = appFontFamily()
    val badgeColor = when (platform) {
        "qq" -> Color(0xFF31C27C)
        "netease" -> Color(0xFFE64A4A)
        "kuwo" -> Color(0xFFFF9800)
        "kugou" -> Color(0xFF2196F3)
        else -> Color(0xFF8E8E93)
    }
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(badgeColor.copy(alpha = 0.16f))
            .padding(horizontal = 7.dp, vertical = 3.dp),
    ) {
        Text(
            text = label,
            color = badgeColor,
            fontSize = 10.5.sp,
            fontWeight = FontWeight.Medium,
            fontFamily = fontFamily,
            maxLines = 1,
        )
    }
}

private fun formatLyricPreviewLines(rawLrc: String, maxLines: Int = 6): String {
    val result = mutableListOf<String>()
    for (line in rawLrc.lineSequence()) {
        val cleaned = LRC_TAG_STRIP_REGEX.replace(line, "").trim()
        if (cleaned.isEmpty()) continue
        result += cleaned
        if (result.size >= maxLines) break
    }
    return result.joinToString("\n")
}
