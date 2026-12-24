package com.rawsmusic.core.ui.scene.pages

import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rawsmusic.core.common.source.RawSourceQuality
import com.rawsmusic.core.common.ui.AppNoticeBus
import com.rawsmusic.core.ui.R
import com.rawsmusic.core.ui.widget.RawMiuixOverlayDialog
import com.rawsmusic.module.data.prefs.AppPreferences
import com.rawsmusic.module.data.source.InstalledLxSource
import com.rawsmusic.module.data.source.InstalledMusicSource
import com.rawsmusic.module.data.source.MusicSourceOrigin
import com.rawsmusic.module.data.source.ResolveStrategy
import com.rawsmusic.module.data.source.playback.MusicSourcePlaybackController
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun SourceConfigurationPage(
    installedMusicFreeSources: List<InstalledMusicSource>,
    installedLxSources: List<InstalledLxSource>,
    importBusy: Boolean,
    statusMessage: String,
    onBack: () -> Unit,
    onImportMusicFreeFile: () -> Unit,
    onImportMusicFreeUrl: () -> Unit,
    onImportLxFile: () -> Unit,
    onImportLxUrl: () -> Unit,
    onToggleMusicFree: (String, Boolean) -> Unit,
    onToggleLx: (String, Boolean) -> Unit,
    onDeleteMusicFree: (InstalledMusicSource) -> Unit,
    onDeleteLx: (InstalledLxSource) -> Unit,
    onOpenCloudSync: () -> Unit = {},
    onSetPrimaryLx: (String) -> Unit = {},
    onEnableAllLx: () -> Unit = {},
    onDisableAllLx: () -> Unit = {},
) {
    val scheme = MiuixTheme.colorScheme
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var showExportDialog by remember { mutableStateOf(false) }
    var pendingExportSources by remember { mutableStateOf<List<InstalledLxSource>>(emptyList()) }

    val exportSingleLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/javascript"),
    ) { uri ->
        val source = pendingExportSources.singleOrNull()
        pendingExportSources = emptyList()
        if (uri == null || source == null) return@rememberLauncherForActivityResult
        scope.launch {
            val result = withContext(Dispatchers.IO) { exportSingleLxSource(context, source, uri) }
            result.onSuccess {
                AppNoticeBus.post("已导出音源：${source.name}")
            }.onFailure { err ->
                AppNoticeBus.error("导出失败：${err.message ?: "未知错误"}")
            }
        }
    }

    val exportZipLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/zip"),
    ) { uri ->
        val targets = pendingExportSources
        pendingExportSources = emptyList()
        if (uri == null || targets.isEmpty()) return@rememberLauncherForActivityResult
        scope.launch {
            val result = withContext(Dispatchers.IO) { exportMultipleLxSourcesAsZip(context, targets, uri) }
            result.onSuccess { count ->
                AppNoticeBus.post("已导出 $count 个 LX 音源")
            }.onFailure { err ->
                AppNoticeBus.error("导出失败：${err.message ?: "未知错误"}")
            }
        }
    }

    if (showExportDialog) {
        LxSourceExportDialog(
            sources = installedLxSources,
            onDismiss = { showExportDialog = false },
            onConfirmExport = { selected ->
                showExportDialog = false
                if (selected.isEmpty()) return@LxSourceExportDialog
                pendingExportSources = selected
                if (selected.size == 1) {
                    val fileName = "${sanitizeLxFileName(selected.first().name)}.js"
                    exportSingleLauncher.launch(fileName)
                } else {
                    exportZipLauncher.launch("lx-sources-${System.currentTimeMillis()}.zip")
                }
            },
        )
    }

    Column(modifier = Modifier.fillMaxSize()) {
        SourceSectionTopBar(stringResource(R.string.source_config_title), onBack)
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 174.dp),
        ) {
            var currentQuality by remember { mutableStateOf(AppPreferences.Source.preferredQuality) }
            QualityPreferenceCard(
                currentQuality = currentQuality,
                onSelectQuality = { newQuality ->
                    currentQuality = newQuality
                    AppPreferences.Source.preferredQuality = newQuality
                    val rawQuality = when (newQuality) {
                        "flac24bit" -> RawSourceQuality.HiRes
                        "flac" -> RawSourceQuality.Lossless
                        "320k" -> RawSourceQuality.Super
                        else -> RawSourceQuality.Standard
                    }
                    MusicSourcePlaybackController.setPreferredQuality(rawQuality)
                    val label = when (newQuality) {
                        "flac24bit" -> "母带 (Hi-Res)"
                        "flac" -> "无损 (FLAC)"
                        "320k" -> "高品 (320K)"
                        else -> "标准 (128K)"
                    }
                    AppNoticeBus.post("已设置网络默认偏好音质为【$label】")
                },
            )
            Spacer(Modifier.height(14.dp))

            var currentStrategy by remember { mutableStateOf(AppPreferences.Source.resolveStrategy) }
            var preloadEnabled by remember { mutableStateOf(AppPreferences.Source.preloadNextSongEnabled) }
            ResolveStrategyCard(
                currentStrategy = currentStrategy,
                preloadEnabled = preloadEnabled,
                onSelectStrategy = { newStrategy ->
                    currentStrategy = newStrategy
                    AppPreferences.Source.resolveStrategy = newStrategy
                },
            )
            Spacer(Modifier.height(14.dp))

            SongPreloadCard(
                enabled = preloadEnabled,
                onToggle = { checked ->
                    preloadEnabled = checked
                    MusicSourcePlaybackController.setPreloadEnabled(checked)
                    AppNoticeBus.post(if (checked) "已开启歌曲预加载" else "已关闭歌曲预加载")
                },
            )
            Spacer(Modifier.height(14.dp))

            var showPlatformBindingManager by remember { mutableStateOf(false) }
            SourcePlatformBindingSummaryCard(
                onClick = { showPlatformBindingManager = true },
            )
            SourcePlatformBindingManagerDialog(
                show = showPlatformBindingManager,
                onDismiss = { showPlatformBindingManager = false },
            )
            Spacer(Modifier.height(20.dp))

            SourceProtocolHeader(
                title = stringResource(R.string.source_musicfree_title),
                summary = stringResource(R.string.source_musicfree_summary),
                count = installedMusicFreeSources.size,
            )
            Spacer(Modifier.height(10.dp))
            Row(modifier = Modifier.fillMaxWidth()) {
                SourceImportMethodCard(
                    iconRes = R.drawable.ic_playlist_import,
                    title = stringResource(R.string.source_local_js),
                    summary = stringResource(R.string.source_musicfree_plugin),
                    actionLabel = if (importBusy) stringResource(R.string.source_processing) else stringResource(R.string.source_select),
                    enabled = !importBusy,
                    onClick = onImportMusicFreeFile,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(10.dp))
                SourceImportMethodCard(
                    iconRes = R.drawable.ic_cloud,
                    title = stringResource(R.string.source_url_import),
                    summary = stringResource(R.string.source_remote_musicfree_plugin),
                    actionLabel = if (importBusy) stringResource(R.string.source_processing) else stringResource(R.string.source_enter),
                    enabled = !importBusy,
                    onClick = onImportMusicFreeUrl,
                    modifier = Modifier.weight(1f),
                )
            }
            Spacer(Modifier.height(12.dp))
            if (installedMusicFreeSources.isEmpty()) {
                SourceEmptyPanel(stringResource(R.string.source_empty_musicfree), stringResource(R.string.source_empty_musicfree_summary))
            } else {
                installedMusicFreeSources.forEach { source ->
                    InstalledMusicFreeSourceCard(
                        source = source,
                        onToggle = { onToggleMusicFree(source.id, it) },
                        onDelete = { onDeleteMusicFree(source) },
                    )
                    Spacer(Modifier.height(10.dp))
                }
            }

            Spacer(Modifier.height(24.dp))
            SourceProtocolHeader(
                title = stringResource(R.string.source_lx_title),
                summary = stringResource(R.string.source_lx_summary),
                count = installedLxSources.size,
            )
            Spacer(Modifier.height(10.dp))
            Row(modifier = Modifier.fillMaxWidth()) {
                SourceImportMethodCard(
                    iconRes = R.drawable.ic_playlist_import,
                    title = stringResource(R.string.source_local_js),
                    summary = stringResource(R.string.source_lx_api),
                    actionLabel = if (importBusy) stringResource(R.string.source_processing) else stringResource(R.string.source_select),
                    enabled = !importBusy,
                    onClick = onImportLxFile,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(10.dp))
                SourceImportMethodCard(
                    iconRes = R.drawable.ic_cloud,
                    title = stringResource(R.string.source_url_import),
                    summary = stringResource(R.string.source_remote_lx_api),
                    actionLabel = if (importBusy) stringResource(R.string.source_processing) else stringResource(R.string.source_enter),
                    enabled = !importBusy,
                    onClick = onImportLxUrl,
                    modifier = Modifier.weight(1f),
                )
            }
            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(scheme.primary.copy(alpha = 0.08f))
                    .clickable(onClick = onOpenCloudSync)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Image(
                    painter = painterResource(R.drawable.ic_cloud),
                    contentDescription = null,
                    colorFilter = ColorFilter.tint(scheme.primary),
                    modifier = Modifier.size(22.dp),
                )
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text("洛雪音源云同步", color = scheme.onBackground, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    Text("在云端（Cloudflare）安全备份或一键恢复全部音源脚本", color = scheme.onSurfaceVariantSummary, fontSize = 11.sp)
                }
                Text("前往同步 ›", color = scheme.primary, fontSize = 12.sp, fontWeight = FontWeight.Medium)
            }
            Spacer(Modifier.height(12.dp))
            if (installedLxSources.isEmpty()) {
                SourceEmptyPanel(stringResource(R.string.source_empty_lx), stringResource(R.string.source_empty_lx_summary))
            } else {
                val enabledCount = installedLxSources.count { it.enabled }
                val primarySource = installedLxSources.firstOrNull { it.isPrimary && it.enabled }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(scheme.surfaceContainer.copy(alpha = 0.6f))
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (enabledCount > 1) {
                                "🚀 主音源【${primarySource?.name ?: "首选音源"}】失效时，其余 ${enabledCount - 1} 个备用源自动并发搜救"
                            } else if (enabledCount == 1) {
                                "支持同时开启多个，主源失效自动切备用源"
                            } else {
                                "所有音源已停用，在线播放将无法寻源"
                            },
                            color = if (enabledCount > 0) scheme.primary else Color(0xFFE15B64),
                            fontSize = 11.sp,
                            lineHeight = 15.sp,
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "全启用",
                        color = scheme.primary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier
                            .clickable(onClick = onEnableAllLx)
                            .padding(4.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = "全停用",
                        color = scheme.onSurfaceVariantSummary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier
                            .clickable(onClick = onDisableAllLx)
                            .padding(4.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = "导出",
                        color = scheme.primary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .clickable { showExportDialog = true }
                            .padding(4.dp),
                    )
                }
                Spacer(Modifier.height(10.dp))

                installedLxSources.forEach { source ->
                    InstalledLxSourceCard(
                        source = source,
                        onToggle = { onToggleLx(source.id, it) },
                        onDelete = { onDeleteLx(source) },
                        onSetPrimary = { onSetPrimaryLx(source.id) },
                    )
                    Spacer(Modifier.height(10.dp))
                }
            }

            if (statusMessage.isNotBlank()) {
                Spacer(Modifier.height(14.dp))
                Text(
                    statusMessage,
                    color = scheme.onBackground,
                    fontSize = 13.sp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(scheme.primary.copy(alpha = 0.10f))
                        .padding(horizontal = 14.dp, vertical = 11.dp),
                )
            }
        }
    }
}

@Composable
private fun SourceProtocolHeader(title: String, summary: String, count: Int) {
    val scheme = MiuixTheme.colorScheme
    Row(verticalAlignment = Alignment.Top) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, color = scheme.onBackground, fontSize = 19.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(3.dp))
            Text(summary, color = scheme.onSurfaceVariantSummary, fontSize = 12.sp, lineHeight = 17.sp)
        }
        Text(count.toString(), color = scheme.primary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun SourceImportMethodCard(
    iconRes: Int,
    title: String,
    summary: String,
    actionLabel: String,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MiuixTheme.colorScheme
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(20.dp))
            .background(scheme.surfaceContainer.copy(alpha = 0.78f))
            .clickable(enabled = enabled, onClick = onClick)
            .alpha(if (enabled) 1f else 0.60f)
            .padding(horizontal = 14.dp, vertical = 14.dp),
    ) {
        Box(
            modifier = Modifier
                .size(42.dp)
                .clip(RoundedCornerShape(13.dp))
                .background(scheme.primary.copy(alpha = 0.12f)),
            contentAlignment = Alignment.Center,
        ) {
            Image(
                painter = painterResource(iconRes),
                contentDescription = null,
                colorFilter = ColorFilter.tint(scheme.primary),
                modifier = Modifier.size(22.dp),
            )
        }
        Spacer(Modifier.height(10.dp))
        Text(title, color = scheme.onBackground, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(2.dp))
        Text(
            summary,
            color = scheme.onSurfaceVariantSummary,
            fontSize = 11.sp,
            lineHeight = 15.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(8.dp))
        if (enabled) Text(actionLabel, color = scheme.primary, fontSize = 11.sp)
        else CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
    }
}

@Composable
private fun InstalledMusicFreeSourceCard(
    source: InstalledMusicSource,
    onToggle: (Boolean) -> Unit,
    onDelete: () -> Unit,
) {
    InstalledSourceCardShell(
        name = source.name,
        versionAuthor = buildString {
            append(source.version.ifBlank { stringResource(R.string.source_undeclared_version) })
            if (source.author.isNotBlank()) append(" · ${source.author}")
        },
        capabilities = source.methods.sorted().joinToString(" · ").ifBlank { stringResource(R.string.source_unrecognized_capabilities) },
        origin = source.origin,
        sha256 = source.scriptSha256,
        enabled = source.enabled,
        lastError = source.lastError,
        onToggle = onToggle,
        onDelete = onDelete,
    )
}

@Composable
private fun InstalledLxSourceCard(
    source: InstalledLxSource,
    onToggle: (Boolean) -> Unit,
    onDelete: () -> Unit,
    onSetPrimary: () -> Unit,
) {
    val platformText = source.platforms.entries
        .sortedBy { it.key }
        .joinToString(" · ") { (platform, qualities) ->
            if (qualities.isEmpty()) platform else "$platform ${qualities.sorted().joinToString("/")}"
        }
        .ifBlank { stringResource(R.string.source_runtime_capabilities) }
    InstalledSourceCardShell(
        name = source.name,
        versionAuthor = buildString {
            append(source.version.ifBlank { stringResource(R.string.source_undeclared_version) })
            if (source.author.isNotBlank()) append(" · ${source.author}")
        },
        capabilities = "${if (source.format == "renderApi") "Render API" else stringResource(R.string.source_lx_api)} · $platformText\n${source.actions.sorted().joinToString(" · ").ifBlank { stringResource(R.string.source_music_url) }}",
        origin = source.origin,
        sha256 = source.scriptSha256,
        enabled = source.enabled,
        isPrimary = source.isPrimary,
        lastError = source.lastError,
        onToggle = onToggle,
        onDelete = onDelete,
        onSetPrimary = if (source.enabled && !source.isPrimary) onSetPrimary else null,
    )
}

@Composable
private fun InstalledSourceCardShell(
    name: String,
    versionAuthor: String,
    capabilities: String,
    origin: MusicSourceOrigin,
    sha256: String,
    enabled: Boolean,
    isPrimary: Boolean = false,
    lastError: String,
    onToggle: (Boolean) -> Unit,
    onDelete: () -> Unit,
    onSetPrimary: (() -> Unit)? = null,
) {
    val scheme = MiuixTheme.colorScheme
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(22.dp))
            .background(scheme.surfaceContainer.copy(alpha = 0.74f))
            .padding(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(46.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(if (isPrimary) scheme.primary.copy(alpha = 0.22f) else scheme.primary.copy(alpha = 0.12f)),
                contentAlignment = Alignment.Center,
            ) {
                Image(
                    painter = painterResource(R.drawable.ic_music_2_fill),
                    contentDescription = null,
                    colorFilter = ColorFilter.tint(scheme.primary),
                    modifier = Modifier.size(24.dp),
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        name,
                        color = scheme.onBackground,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Spacer(Modifier.width(6.dp))
                    if (isPrimary && enabled) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(scheme.primary.copy(alpha = 0.20f))
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                        ) {
                            Text("★ 主选音源", color = scheme.primary, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                        }
                    } else if (enabled) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(scheme.onSurfaceVariantSummary.copy(alpha = 0.12f))
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                        ) {
                            Text("备用协同", color = scheme.onSurfaceVariantSummary, fontSize = 10.sp, fontWeight = FontWeight.Medium)
                        }
                    }
                }
                Spacer(Modifier.height(2.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        versionAuthor,
                        color = scheme.onSurfaceVariantSummary,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (onSetPrimary != null) {
                        Spacer(Modifier.width(8.dp))
                        Text(
                            "设为主源",
                            color = scheme.primary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier
                                .clickable(onClick = onSetPrimary)
                                .padding(vertical = 2.dp),
                        )
                    }
                }
            }
            Switch(checked = enabled, onCheckedChange = onToggle)
            IconButton(onClick = onDelete) {
                Icon(
                    painter = painterResource(R.drawable.ic_delete),
                    contentDescription = stringResource(R.string.source_delete),
                    tint = scheme.onSurfaceVariantSummary,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        Text(capabilities, color = scheme.primary, fontSize = 11.sp, lineHeight = 16.sp)
        Spacer(Modifier.height(5.dp))
        Text(
            "${if (origin == MusicSourceOrigin.LocalFile) stringResource(R.string.source_local_file) else stringResource(R.string.source_remote_url)} · SHA-256 ${sha256.take(12)}…",
            color = scheme.onSurfaceVariantSummary,
            fontSize = 10.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (lastError.isNotBlank()) {
            Spacer(Modifier.height(7.dp))
            Text(lastError, color = Color(0xFFE15B64), fontSize = 11.sp, lineHeight = 15.sp)
        }
    }
}

@Composable
internal fun SourceUrlImportDialog(
    title: String,
    summary: String,
    busy: Boolean,
    onDismiss: () -> Unit,
    onImport: (String) -> Unit,
) {
    var url by rememberSaveable(title) { mutableStateOf("") }
    val scheme = MiuixTheme.colorScheme
    RawMiuixOverlayDialog(
        show = true,
        title = title,
        summary = summary,
        backgroundColor = scheme.surface,
        onDismissRequest = if (busy) null else onDismiss,
        renderInRootScaffold = true,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            TextField(
                value = url,
                onValueChange = { url = it },
                label = "https://example.com/source.js",
                enabled = !busy,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(14.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(10.dp),
            ) {
                TextButton(
                    text = stringResource(R.string.common_cancel),
                    enabled = !busy,
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    text = if (busy) stringResource(R.string.source_importing_action)
                    else stringResource(R.string.source_import_action),
                    enabled = !busy && url.isNotBlank(),
                    onClick = { onImport(url) },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

/**
 * 寻源解析调度策略配置卡片 (1:1 还原 OrbitPlayer)
 */
@Composable
private fun ResolveStrategyCard(
    currentStrategy: ResolveStrategy,
    preloadEnabled: Boolean,
    onSelectStrategy: (ResolveStrategy) -> Unit,
) {
    val scheme = MiuixTheme.colorScheme
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(scheme.surfaceContainer.copy(alpha = 0.74f))
            .padding(16.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "寻源解析调度策略",
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                color = scheme.onBackground,
            )
            Text(
                text = if (preloadEnabled) "支持双向预加载" else "已关闭预加载",
                fontSize = 11.sp,
                color = if (preloadEnabled) scheme.primary else scheme.onSurfaceVariantSummary,
            )
        }
        Spacer(modifier = Modifier.height(10.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            ResolveStrategy.entries.forEach { strategy ->
                val isSelected = currentStrategy == strategy
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(12.dp))
                        .background(
                            if (isSelected) scheme.primary.copy(alpha = 0.15f)
                            else scheme.surfaceContainer.copy(alpha = 0.6f)
                        )
                        .border(
                            width = if (isSelected) 1.5.dp else 0.5.dp,
                            color = if (isSelected) scheme.primary else scheme.outline.copy(alpha = 0.2f),
                            shape = RoundedCornerShape(12.dp),
                        )
                        .clickable { onSelectStrategy(strategy) }
                        .padding(vertical = 12.dp, horizontal = 10.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = strategy.title,
                            fontSize = 12.sp,
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                            color = if (isSelected) scheme.primary else scheme.onBackground,
                        )
                        Spacer(modifier = Modifier.height(3.dp))
                        Text(
                            text = if (strategy == ResolveStrategy.CLASSIC_POLLING) "多源轮询 / 流长严检" else "多源并发 / 极速秒开",
                            fontSize = 10.sp,
                            color = if (isSelected) scheme.primary.copy(alpha = 0.85f) else scheme.onSurfaceVariantSummary,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

/**
 * 歌曲预加载开关卡片
 */
@Composable
private fun SongPreloadCard(
    enabled: Boolean,
    onToggle: (Boolean) -> Unit,
) {
    val scheme = MiuixTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(scheme.surfaceContainer.copy(alpha = 0.74f))
            .clickable { onToggle(!enabled) }
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "歌曲预加载",
                fontSize = 13.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = scheme.onBackground,
            )
            Spacer(modifier = Modifier.height(3.dp))
            Text(
                text = "播放时提前解析并缓存下一首音源以实现切歌秒开，关闭可减少后台流量与性能消耗",
                fontSize = 11.sp,
                color = scheme.onSurfaceVariantSummary,
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Switch(
            checked = enabled,
            onCheckedChange = onToggle,
        )
    }
}

/**
 * 首选音质偏好配置卡片（完整移植自 OrBitPlayer AudioSourceManagementScreen）
 */
@Composable
private fun QualityPreferenceCard(
    currentQuality: String,
    onSelectQuality: (String) -> Unit,
) {
    val scheme = MiuixTheme.colorScheme
    val qualities = listOf(
        "128k" to "标准 (128K)",
        "320k" to "高品 (320K)",
        "flac" to "无损 (FLAC)",
        "flac24bit" to "母带 (Hi-Res)",
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(scheme.surface)
            .border(0.5.dp, scheme.outline.copy(alpha = 0.2f), RoundedCornerShape(16.dp))
            .padding(14.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "首选解析音质",
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                color = scheme.onBackground,
            )
            Text(
                text = "优先请求，失败自动降级",
                fontSize = 11.sp,
                color = scheme.primary,
            )
        }
        Spacer(modifier = Modifier.height(10.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            qualities.forEach { (key, label) ->
                val isSelected = currentQuality == key
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(10.dp))
                        .background(
                            if (isSelected) scheme.primary.copy(alpha = 0.15f)
                            else scheme.surfaceContainer.copy(alpha = 0.6f)
                        )
                        .border(
                            width = if (isSelected) 1.5.dp else 0.5.dp,
                            color = if (isSelected) scheme.primary else scheme.outline.copy(alpha = 0.2f),
                            shape = RoundedCornerShape(10.dp),
                        )
                        .clickable { onSelectQuality(key) }
                        .padding(vertical = 10.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = label,
                        fontSize = 11.sp,
                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                        color = if (isSelected) scheme.primary else scheme.onSurfaceVariantSummary,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}


@Composable
private fun LxSourceExportDialog(
    sources: List<InstalledLxSource>,
    onDismiss: () -> Unit,
    onConfirmExport: (List<InstalledLxSource>) -> Unit,
) {
    val scheme = MiuixTheme.colorScheme
    val selectedIds = remember(sources) {
        mutableStateListOf<String>().apply { addAll(sources.map { it.id }) }
    }
    val allSelected = sources.isNotEmpty() && selectedIds.size == sources.size

    RawMiuixOverlayDialog(
        show = true,
        title = "导出 LX 音源",
        summary = "选 1 个直接导出为 .js 文件，多选将打包导出为 .zip 压缩包",
        onDismissRequest = onDismiss,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "已选 ${selectedIds.size} / ${sources.size}",
                    color = scheme.onSurfaceVariantSummary,
                    fontSize = 12.sp,
                )
                Text(
                    text = if (allSelected) "取消全选" else "全选",
                    color = scheme.primary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .clickable {
                            selectedIds.clear()
                            if (!allSelected) selectedIds.addAll(sources.map { it.id })
                        }
                        .padding(horizontal = 6.dp, vertical = 4.dp),
                )
            }
            Spacer(Modifier.height(8.dp))
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(260.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                sources.forEach { source ->
                    val checked = source.id in selectedIds
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(
                                if (checked) scheme.primary.copy(alpha = 0.12f)
                                else scheme.surfaceContainer.copy(alpha = 0.65f),
                            )
                            .border(
                                width = 1.dp,
                                color = if (checked) scheme.primary.copy(alpha = 0.5f) else scheme.outline.copy(alpha = 0.18f),
                                shape = RoundedCornerShape(12.dp),
                            )
                            .clickable {
                                if (checked) selectedIds.remove(source.id) else selectedIds.add(source.id)
                            }
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(18.dp)
                                .clip(RoundedCornerShape(5.dp))
                                .background(if (checked) scheme.primary else Color.Transparent)
                                .border(
                                    width = 1.5.dp,
                                    color = if (checked) scheme.primary else scheme.onSurfaceVariantSummary.copy(alpha = 0.6f),
                                    shape = RoundedCornerShape(5.dp),
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (checked) {
                                Text(
                                    text = "✓",
                                    color = Color.White,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                )
                            }
                        }
                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = source.name,
                                color = scheme.onBackground,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val meta = buildString {
                                if (source.version.isNotBlank()) append("v${source.version}")
                                if (!source.enabled) {
                                    if (isNotEmpty()) append(" · ")
                                    append("已停用")
                                }
                            }
                            if (meta.isNotBlank()) {
                                Text(
                                    text = meta,
                                    color = scheme.onSurfaceVariantSummary,
                                    fontSize = 11.sp,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                TextButton(
                    text = "取消",
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    text = "导出 (${selectedIds.size})",
                    onClick = {
                        val chosen = sources.filter { it.id in selectedIds }
                        if (chosen.isNotEmpty()) onConfirmExport(chosen)
                    },
                    enabled = selectedIds.isNotEmpty(),
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

private fun sanitizeLxFileName(raw: String): String {
    val cleaned = raw.trim()
        .replace(Regex("""[\\/:*?"<>|\r\n]+"""), "_")
        .trim('_', ' ', '.')
    return cleaned.ifBlank { "lx-source" }
}

private fun exportSingleLxSource(
    context: Context,
    source: InstalledLxSource,
    uri: android.net.Uri,
): Result<Unit> = runCatching {
    val file = File(source.scriptPath)
    require(file.exists() && file.isFile) { "源文件不存在：${source.name}" }
    val bytes = file.readBytes()
    val stream = context.contentResolver.openOutputStream(uri)
        ?: error("无法写入目标文件")
    stream.use { it.write(bytes) }
}

private fun exportMultipleLxSourcesAsZip(
    context: Context,
    sources: List<InstalledLxSource>,
    uri: android.net.Uri,
): Result<Int> = runCatching {
    val stream = context.contentResolver.openOutputStream(uri)
        ?: error("无法创建压缩包文件")
    val usedNames = HashSet<String>()
    var exportedCount = 0
    ZipOutputStream(stream).use { zos ->
        sources.forEach { source ->
            val file = File(source.scriptPath)
            if (!file.exists() || !file.isFile) return@forEach
            val base = sanitizeLxFileName(source.name)
            var entryName = "$base.js"
            var suffix = 2
            while (!usedNames.add(entryName.lowercase())) {
                entryName = "${base}_${suffix}.js"
                suffix += 1
            }
            zos.putNextEntry(ZipEntry(entryName))
            file.inputStream().use { input -> input.copyTo(zos) }
            zos.closeEntry()
            exportedCount += 1
        }
    }
    if (exportedCount == 0) error("未找到可导出的脚本文件")
    exportedCount
}
