package com.rawsmusic.core.ui.widget.player

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.rememberSplineBasedDecay
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.rawsmusic.core.common.model.AudioFile
import com.rawsmusic.core.ui.widget.bitmaps.ArtworkSurface
import com.rawsmusic.core.ui.widget.bitmaps.BitmapImage
import com.rawsmusic.core.ui.widget.bitmaps.BitmapProvider
import com.rawsmusic.core.ui.widget.bitmaps.BitmapRequest
import com.rawsmusic.core.ui.widget.bitmaps.RemoteArtworkDownloader
import com.rawsmusic.core.ui.widget.bitmaps.resolvePlaybackArtworkKey
import com.rawsmusic.module.data.prefs.PlaylistStore
import com.rawsmusic.module.data.repository.MusicRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * 迁移自 Halcyon 的 PosterWallGeometry（6×4 拼贴网格 + 堆叠书册几何算法）。
 * 所有几何坐标均为 dp，确保不同分辨率与密度下视觉比例完全一致。
 */
private data class SpectrumWallRect(val x: Float, val y: Float, val width: Float, val height: Float) {
    val right: Float get() = x + width
    val bottom: Float get() = y + height
    fun intersects(other: SpectrumWallRect): Boolean =
        x < other.right && right > other.x && y < other.bottom && bottom > other.y
}

private data class SpectrumWallSlot(val x: Int, val y: Int, val width: Int, val height: Int)

private data class SpectrumWallPlacement(
    val index: Int,
    val rect: SpectrumWallRect,
    val key: String,
    val rotationDeg: Float,
)

// Halcyon 经典 6×4 马赛克拼贴块：小方格、竖长、横长与大方格精确咬合铺满，无留空缝隙
private val MOSAIC_SLOTS = listOf(
    SpectrumWallSlot(0, 0, 2, 2), SpectrumWallSlot(2, 0, 1, 1), SpectrumWallSlot(3, 0, 1, 2),
    SpectrumWallSlot(4, 0, 2, 1), SpectrumWallSlot(2, 1, 1, 1), SpectrumWallSlot(4, 1, 1, 1),
    SpectrumWallSlot(5, 1, 1, 2), SpectrumWallSlot(0, 2, 1, 2), SpectrumWallSlot(1, 2, 2, 1),
    SpectrumWallSlot(3, 2, 2, 2), SpectrumWallSlot(1, 3, 2, 1), SpectrumWallSlot(5, 3, 1, 1),
)

private class SpectrumWallGeometry(
    val count: Int,
    val cellDp: Float,
    val gapDp: Float = 8f,
    val stacked: Boolean = false,
) {
    private val safeCount = count.coerceAtLeast(1)
    private val groups: List<List<Int>> = if (stacked) (0 until safeCount).toList().chunked(3) else emptyList()
    private val groupOf = IntArray(safeCount)
    private val rotations = FloatArray(safeCount)

    init {
        if (stacked) {
            groups.forEachIndexed { g, indices ->
                indices.forEach { idx -> groupOf[idx] = g }
            }
        }
        for (i in 0 until safeCount) {
            rotations[i] = if (!stacked || groups[groupOf[i]].size <= 1) {
                0f
            } else {
                Random(i * 31 xor 0x4215).nextFloat() * 26f - 13f
            }
        }
    }

    private val blockCount = if (stacked) (groups.size + 3) / 4 else (safeCount + MOSAIC_SLOTS.size - 1) / MOSAIC_SLOTS.size
    private val blockColumns = ceil(sqrt(blockCount.coerceAtLeast(1).toDouble())).toInt().coerceIn(1, 3)
    private val blockRows = (blockCount + blockColumns - 1) / blockColumns
    private val step = cellDp + gapDp
    private val stackPitch = step * 2.70f
    private val blockWidth = if (stacked) stackPitch * 2 else step * 6
    private val blockHeight = if (stacked) stackPitch * 2 else step * 4
    private val overhang = if (stacked) max(0f, step * 2.64f - gapDp - stackPitch) else 0f

    val repeatWidth: Float = (blockColumns * blockWidth).coerceAtLeast(step * 4f)
    val repeatHeight: Float = (blockRows.coerceAtLeast(1) * blockHeight).coerceAtLeast(step * 4f)

    private val rects = Array(safeCount) { idx -> calculateRect(idx) }

    private fun blockIndices(block: Int): List<Int> = if (stacked) {
        (block * 4 until min(block * 4 + 4, groups.size)).flatMap { groups[it] }
    } else {
        (block * MOSAIC_SLOTS.size until min((block + 1) * MOSAIC_SLOTS.size, safeCount)).toList()
    }

    private fun calculateRect(index: Int): SpectrumWallRect {
        val block = if (stacked) groupOf[index] / 4 else index / MOSAIC_SLOTS.size
        val local = if (stacked) {
            val groupSlot = groupOf[index] % 4
            val rng = Random(index * 17 xor 0x1337)
            val dx = if (groups[groupOf[index]].size > 1) rng.nextFloat() * step * 0.28f else 0f
            val dy = if (groups[groupOf[index]].size > 1) rng.nextFloat() * step * 0.28f else 0f
            SpectrumWallRect(
                x = (groupSlot % 2) * stackPitch + step * 0.24f + dx,
                y = (groupSlot / 2) * stackPitch + step * 0.24f + dy,
                width = step * 2.1f - gapDp,
                height = step * 2.1f - gapDp,
            )
        } else {
            val slot = MOSAIC_SLOTS[index % MOSAIC_SLOTS.size]
            SpectrumWallRect(
                x = slot.x * step,
                y = slot.y * step,
                width = slot.width * step - gapDp,
                height = slot.height * step - gapDp,
            )
        }
        return local.copy(
            x = local.x + (block % blockColumns) * blockWidth,
            y = local.y + (block / blockColumns) * blockHeight,
        )
    }

    /** 基于视口边界无限平铺返回当前可见的封面卡片（仅生成屏幕内节点）。 */
    fun visiblePlacements(viewBounds: SpectrumWallRect): List<SpectrumWallPlacement> {
        val overscan = step * 0.8f
        val expanded = SpectrumWallRect(
            x = viewBounds.x - overscan,
            y = viewBounds.y - overscan,
            width = viewBounds.width + overscan * 2f,
            height = viewBounds.height + overscan * 2f,
        )
        val firstTileX = floor((expanded.x - overhang) / repeatWidth).toInt()
        val lastTileX = floor(expanded.right / repeatWidth).toInt()
        val firstTileY = floor((expanded.y - overhang) / repeatHeight).toInt()
        val lastTileY = floor(expanded.bottom / repeatHeight).toInt()

        val result = ArrayList<SpectrumWallPlacement>(48)
        for (ty in firstTileY..lastTileY) {
            val offsetY = ty * repeatHeight
            for (tx in firstTileX..lastTileX) {
                val offsetX = tx * repeatWidth
                val localBounds = SpectrumWallRect(
                    x = expanded.x - offsetX,
                    y = expanded.y - offsetY,
                    width = expanded.width,
                    height = expanded.height,
                )
                val firstCol = max(0, floor((localBounds.x - overhang) / blockWidth).toInt())
                val lastCol = min(blockColumns - 1, floor(localBounds.right / blockWidth).toInt())
                val firstRow = max(0, floor((localBounds.y - overhang) / blockHeight).toInt())
                val lastRow = min(blockRows - 1, floor(localBounds.bottom / blockHeight).toInt())
                for (row in firstRow..lastRow) {
                    for (col in firstCol..lastCol) {
                        val block = row * blockColumns + col
                        if (block >= blockCount) continue
                        for (idx in blockIndices(block)) {
                            val r = rects[idx]
                            if (r.intersects(localBounds)) {
                                val world = SpectrumWallRect(
                                    x = r.x + offsetX,
                                    y = r.y + offsetY,
                                    width = r.width,
                                    height = r.height,
                                )
                                result.add(
                                    SpectrumWallPlacement(
                                        index = idx,
                                        rect = world,
                                        key = "$tx:$ty:$idx",
                                        rotationDeg = rotations[idx],
                                    )
                                )
                            }
                        }
                    }
                }
            }
        }
        return result
    }
}

/**
 * 封面墙点击播放桥接对象：由宿主 Activity（MainActivity）注册实际播放逻辑，
 * 避免在 LyricPage / ComposePlayerContainer 等多层 Composable 间冗余透传回调。
 */
object SpectrumCoverWallPlaybackBridge {
    @Volatile
    var onPlaySong: ((song: AudioFile, queue: List<AudioFile>, index: Int) -> Unit)? = null

    private val _queueFlow = MutableStateFlow<List<AudioFile>>(emptyList())
    val queueFlow: StateFlow<List<AudioFile>> = _queueFlow.asStateFlow()

    fun updateQueue(queue: List<AudioFile>) {
        if (_queueFlow.value !== queue) {
            _queueFlow.value = queue
        }
    }
}

private data class CoverWallEntry(
    val artworkKey: String,
    val song: AudioFile?,
)

private data class CoverWallFlipSpec(
    val isXAxis: Boolean,
    val direction: Float, // +1f 或 -1f
    val startOffset: Float, // 0f..0.45f 错峰起始时间占比
)

/**
 * 全屏频谱页动态封面墙背景（迁移自 Halcyon 海报墙）。
 * - 根据 `sourceMode` 从媒体库 / 本地歌单 / 两者合并去重提取最多 48 张专辑封面；
 * - 播放时随 `driftSpeed` 轻缓对角无限循环漂移，暂停时平滑定格；
 * - 开启 `interactive`（「只显示封面」模式）时支持点击封面直接播放对应歌曲、长按退出。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun SpectrumCoverWall(
    fallbackCoverKey: String,
    isPlaying: Boolean,
    stacked: Boolean,
    sourceMode: Int = 0, // 0=媒体库，1=本地歌单歌曲，2=两者
    opacity: Float,
    driftSpeed: Float,
    cellDp: Float,
    blurDp: Float,
    maskEnabled: Boolean = false,
    maskOpacity: Float = 0.35f,
    maskBrightness: Float = 0f,
    flipEnabled: Boolean = false,
    refreshIntervalSec: Int = 0,
    autoComplementEnabled: Boolean = true,
    interactive: Boolean = false,
    frozen: Boolean = false,
    replaceOnClick: Boolean = false,
    detachedArtworkKey: String = "",
    onSongSelected: ((song: AudioFile, artworkKey: String, sourceRect: Rect) -> Unit)? = null,
    onLongPress: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val density = LocalDensity.current.density
    val playlistStore = remember(context) { PlaylistStore.getInstance(context) }
    val allSongs by MusicRepository.songs.collectAsState()
    val allPlaylists by playlistStore.playlists.collectAsState()
    val currentQueue by SpectrumCoverWallPlaybackBridge.queueFlow.collectAsState()

    // 仅在需要媒体库/歌单/自动补足且媒体库为空时触发加载；纯「当前队列」模式跳过全库扫描
    LaunchedEffect(sourceMode, autoComplementEnabled) {
        if ((sourceMode != 3 || autoComplementEnabled) && MusicRepository.songs.value.isEmpty()) {
            withContext(Dispatchers.IO) {
                runCatching { MusicRepository.refreshAllSuspend() }
            }
        }
    }

    // 仅当所有可能来源均为空时才依赖 fallbackCoverKey，避免每次切歌都重算整个候选池
    val allSourcesEmpty = when (sourceMode) {
        3 -> currentQueue.isEmpty()
        1 -> allPlaylists.isEmpty() && allSongs.isEmpty()
        else -> allSongs.isEmpty() && allPlaylists.isEmpty()
    }
    val effectiveFallbackKey = if (allSourcesEmpty) fallbackCoverKey else ""
    // 收集所选来源下的完整去重候选池（不截断前 48 张，支持后续定时随机换批）
    val candidateEntries = remember(allSongs, allPlaylists, currentQueue, sourceMode, autoComplementEnabled, effectiveFallbackKey) {
        val seen = HashSet<String>(256)
        val pool = ArrayList<CoverWallEntry>(256)

        fun normalizeAlbumDedupeKey(rawAlbum: String?): String? {
            val cleaned = rawAlbum?.trim()?.lowercase().orEmpty()
            if (cleaned.isBlank()) return null
            return when (cleaned) {
                "unknown", "unknown album", "<unknown>", "未知专辑", "未知", "none", "null" -> null
                else -> "album:$cleaned"
            }
        }

        fun tryAdd(song: AudioFile?, albumOrGroup: String?, rawKey: String?) {
            val key = rawKey?.takeIf { it.isNotBlank() } ?: return
            val lower = key.lowercase()
            if (lower == "null" || lower == "none" || RemoteArtworkDownloader.isPlaceholderUrl(key)) return
            val dedupeKey = normalizeAlbumDedupeKey(albumOrGroup) ?: "key:$key"
            if (seen.add(dedupeKey)) {
                pool.add(CoverWallEntry(artworkKey = key, song = song))
            }
        }

        fun resolveSongArtworkKey(song: AudioFile): String? {
            return song.resolvePlaybackArtworkKey(null)
                ?.takeIf { it.isNotBlank() }
                ?: song.albumArtPath.takeIf { it.isNotBlank() }
        }

        fun collectFromLibrary() {
            for (song in allSongs) {
                tryAdd(song, song.album, resolveSongArtworkKey(song))
            }
        }

        fun collectFromPlaylists() {
            for (playlist in allPlaylists) {
                // 使用 peekCachedPlaylistSongs 同时保留本地歌曲和在线歌单歌曲的封面信息
                val resolvedSongs = runCatching {
                    playlistStore.peekCachedPlaylistSongs(playlist, allSongs)
                }.getOrElse {
                    playlistStore.resolveSongs(playlist, allSongs)
                }
                for (song in resolvedSongs) {
                    tryAdd(song, song.album, resolveSongArtworkKey(song))
                }
            }
        }

        fun collectFromQueue() {
            for (song in currentQueue) {
                tryAdd(song, song.album, resolveSongArtworkKey(song))
            }
        }

        when (sourceMode) {
            1 -> collectFromPlaylists()
            2 -> {
                collectFromLibrary()
                collectFromPlaylists()
            }
            3 -> collectFromQueue()
            else -> collectFromLibrary()
        }

        // 当主来源为空，或开启「少图自动补足」且去重封面不足 4 张时，自动从其他可用来源补足
        if (pool.isEmpty() || (autoComplementEnabled && pool.size < 4)) {
            when (sourceMode) {
                0 -> {
                    collectFromPlaylists()
                    if (pool.isEmpty() || (autoComplementEnabled && pool.size < 4)) collectFromQueue()
                }
                1 -> {
                    collectFromLibrary()
                    if (pool.isEmpty() || (autoComplementEnabled && pool.size < 4)) collectFromQueue()
                }
                3 -> {
                    collectFromLibrary()
                    if (pool.isEmpty() || (autoComplementEnabled && pool.size < 4)) collectFromPlaylists()
                }
                else -> collectFromQueue()
            }
        }

        // 兜底：若全部来源暂时为空，回退到当前播放歌曲封面
        if (pool.isEmpty() && effectiveFallbackKey.isNotBlank()) {
            pool.add(CoverWallEntry(artworkKey = effectiveFallbackKey, song = null))
        }
        if (pool.isEmpty()) listOf(CoverWallEntry("", null)) else pool
    }

    // 记录经 BitmapProvider 解码确认无封面/加载失败的 artworkKey，自动从封面墙剔除并由后续有封面的歌曲补位
    val missingArtworkKeys = remember { mutableStateMapOf<String, Boolean>() }
    val validCandidates by remember(candidateEntries) {
        derivedStateOf {
            val filtered = candidateEntries.filter { entry ->
                entry.artworkKey.isNotBlank() && missingArtworkKeys[entry.artworkKey] != true
            }
            if (filtered.isNotEmpty()) {
                filtered
            } else if (effectiveFallbackKey.isNotBlank()) {
                listOf(CoverWallEntry(artworkKey = effectiveFallbackKey, song = null))
            } else {
                listOf(CoverWallEntry("", null))
            }
        }
    }

    // 单槽位局部随机补位映射：点击脱离后仅替换被点击的那一格，其余位置完全保持冻结不动
    val replacementByPlacementKey = remember { mutableStateMapOf<String, CoverWallEntry>() }
    LaunchedEffect(detachedArtworkKey) {
        if (detachedArtworkKey.isBlank()) {
            replacementByPlacementKey.clear()
        }
    }

    // 定时随机换批种子：refreshIntervalSec > 0 时按周期递增，触发后台预热与无感分波次替换
    var refreshSeed by remember(sourceMode, refreshIntervalSec) { mutableIntStateOf(0) }
    LaunchedEffect(refreshIntervalSec, validCandidates.size, frozen) {
        if (frozen || refreshIntervalSec <= 0 || validCandidates.size <= 1) return@LaunchedEffect
        val intervalMs = refreshIntervalSec.toLong() * 1000L
        while (true) {
            delay(intervalMs)
            refreshSeed += 1
        }
    }

    val targetEntries = remember(validCandidates, refreshIntervalSec, refreshSeed) {
        if (validCandidates.size <= 48) {
            if (refreshIntervalSec > 0 && refreshSeed > 0) {
                validCandidates.shuffled(Random(refreshSeed * 7919 xor validCandidates.size))
            } else {
                validCandidates
            }
        } else if (refreshIntervalSec > 0) {
            val rng = Random(refreshSeed * 7919 xor validCandidates.size)
            validCandidates.shuffled(rng).take(48)
        } else {
            validCandidates.take(48)
        }
    }

    // 无感更换封面批次：先预解码新批次到 BitmapProvider 缓存，再分 6 波错峰逐格淡入替换旧封面，杜绝整屏闪烁
    var displayedEntries by remember { mutableStateOf(targetEntries) }
    LaunchedEffect(targetEntries) {
        if (displayedEntries.isEmpty() || displayedEntries.size != targetEntries.size || refreshSeed == 0) {
            displayedEntries = targetEntries
            return@LaunchedEffect
        }
        if (displayedEntries == targetEntries) return@LaunchedEffect

        // 1. 预解码下一批中尚未缓存或不同的封面，失败的自动加入 missingArtworkKeys 排除
        val readyList = withContext(Dispatchers.IO) {
            targetEntries.map { entry ->
                val k = entry.artworkKey
                if (k.isBlank()) {
                    null
                } else {
                    val ok = withTimeoutOrNull(3000L) {
                        suspendCancellableCoroutine<Boolean> { cont ->
                            val req = BitmapProvider.loadHandle(
                                key = k,
                                targetWidth = 224,
                                targetHeight = 224,
                                priority = BitmapRequest.Priority.LOADING_LIST,
                                surface = ArtworkSurface.fromPriority(BitmapRequest.Priority.LOADING_LIST),
                            ) { handle ->
                                val valid = handle != null && !handle.bitmap.isRecycled
                                handle?.release()
                                if (cont.isActive) cont.resume(valid)
                            }
                            cont.invokeOnCancellation {
                                BitmapProvider.cancel(req)
                            }
                        }
                    } ?: false
                    if (ok) entry else {
                        missingArtworkKeys[k] = true
                        null
                    }
                }
            }
        }

        // 2. 分 6 波随机错峰替换槽位，旧封面继续留在屏幕上直至新封面淡入完毕
        val mutable = displayedEntries.toMutableList()
        val changedIndices = targetEntries.indices
            .filter { i ->
                val next = readyList[i]
                next != null && next.artworkKey != mutable[i].artworkKey
            }
            .shuffled(Random(refreshSeed * 3571 + 13))
        if (changedIndices.isEmpty()) return@LaunchedEffect

        val waves = 6
        val waveSize = ((changedIndices.size + waves - 1) / waves).coerceAtLeast(1)
        for (chunk in changedIndices.chunked(waveSize)) {
            for (i in chunk) {
                val next = readyList[i] ?: continue
                if (i in mutable.indices) {
                    mutable[i] = next
                }
            }
            displayedEntries = mutable.toList()
            delay(260L)
        }
    }
    val entries = displayedEntries

    val playableQueue = remember(entries) { entries.mapNotNull { it.song } }

    // 严格凑齐到完整矩形循环块（12 / 24 / 48，对应 1×1 / 2×1 / 2×2 块），
    // 彻底消除马赛克模式下因非 12 倍数或 blockCount=3 导致的空缺格子/空缺块。
    val tileEntries = remember(entries) {
        if (entries.isEmpty()) return@remember emptyList()
        val rawSize = entries.size
        val targetCount = when {
            rawSize <= 12 -> 12
            rawSize <= 24 -> 24
            else -> 48
        }
        if (rawSize == targetCount) {
            entries
        } else if (rawSize > targetCount) {
            entries.take(targetCount)
        } else if (rawSize == 1) {
            List(targetCount) { entries[0] }
        } else {
            // 先保留全部不重复封面，再用错位循环补齐剩余槽位并尽量避免相邻重复
            val filled = ArrayList<CoverWallEntry>(targetCount)
            filled.addAll(entries)
            val shiftStep = if (rawSize >= 4) rawSize / 2 else 1
            var round = 1
            while (filled.size < targetCount) {
                val offset = (round * shiftStep) % rawSize
                for (i in 0 until rawSize) {
                    if (filled.size >= targetCount) break
                    var candidate = entries[(i + offset) % rawSize]
                    if (filled.isNotEmpty() && candidate.artworkKey == filled.last().artworkKey) {
                        candidate = entries[(i + offset + 1) % rawSize]
                    }
                    filled.add(candidate)
                }
                round++
            }
            filled
        }
    }

    val geometry = remember(tileEntries.size, cellDp, stacked) {
        SpectrumWallGeometry(
            count = tileEntries.size,
            cellDp = cellDp.coerceIn(72f, 160f),
            gapDp = 8f,
            stacked = stacked,
        )
    }

    var viewportPx by remember { mutableStateOf(IntSize.Zero) }
    var scrollX by remember { mutableFloatStateOf(0f) }
    var scrollY by remember { mutableFloatStateOf(0f) }
    var isUserDragging by remember { mutableStateOf(false) }
    var isFlinging by remember { mutableStateOf(false) }
    var interactionTick by remember { mutableIntStateOf(0) }
    val flingScope = rememberCoroutineScope()
    val flingDecay = rememberSplineBasedDecay<Offset>()
    var flingJob by remember { mutableStateOf<Job?>(null) }

    fun wrapScroll(value: Float, repeat: Float): Float {
        if (repeat <= 0f) return 0f
        val mod = value % repeat
        return if (mod < 0f) mod + repeat else mod
    }

    // 无限循环自动漂移：用户手动拖动或惯性滑行期间暂时取消；松手静止 2 秒后平滑恢复
    // 当作为频谱背景（!interactive）时自动限流至 ~30 fps，把 GPU 合成预算让给频谱动态
    LaunchedEffect(
        isPlaying,
        driftSpeed,
        isUserDragging,
        isFlinging,
        interactionTick,
        interactive,
        frozen,
        geometry.repeatWidth,
        geometry.repeatHeight,
    ) {
        if (frozen || !isPlaying || driftSpeed <= 0.01f || isUserDragging || isFlinging) return@LaunchedEffect
        if (interactionTick > 0) {
            delay(2000L)
        }
        val minIntervalNs = if (!interactive) 33_000_000L else 0L
        var lastNs = withFrameNanos { it }
        while (true) {
            val nowNs = withFrameNanos { it }
            if (minIntervalNs > 0L && nowNs - lastNs < minIntervalNs) continue
            val dt = ((nowNs - lastNs) / 1_000_000_000f).coerceIn(0.001f, 0.067f)
            lastNs = nowNs
            val speedX = 18f * driftSpeed
            val speedY = 9f * driftSpeed
            scrollX = wrapScroll(scrollX + speedX * dt, geometry.repeatWidth)
            scrollY = wrapScroll(scrollY + speedY * dt, geometry.repeatHeight)
        }
    }

    // 量化桶窗口：仅当 scroll 跨越半个单元格时才重算 visiblePlacements 与 Layout 基准点，
    // 连续滚动偏移改由 GPU graphicsLayer 平移承担，彻底消除每帧 Relayout。
    val bucketStep = remember(geometry) { (geometry.cellDp * 0.5f).coerceAtLeast(36f) }
    val scrollBucketX by remember(bucketStep) { derivedStateOf { floor(scrollX / bucketStep).toInt() } }
    val scrollBucketY by remember(bucketStep) { derivedStateOf { floor(scrollY / bucketStep).toInt() } }
    val originX = remember(scrollBucketX, bucketStep) { scrollBucketX * bucketStep - bucketStep }
    val originY = remember(scrollBucketY, bucketStep) { scrollBucketY * bucketStep - bucketStep }
    val placements by remember(geometry, density, viewportPx, originX, originY, bucketStep) {
        derivedStateOf {
            val viewWdp = if (density > 0f) viewportPx.width / density else 0f
            val viewHdp = if (density > 0f) viewportPx.height / density else 0f
            if (viewWdp > 0f && viewHdp > 0f) {
                geometry.visiblePlacements(
                    SpectrumWallRect(originX, originY, viewWdp + bucketStep * 2f, viewHdp + bucketStep * 2f)
                )
            } else {
                emptyList()
            }
        }
    }

    // 封面 3D 随机翻转：每轮（7.5s）选取视口内随机 1/3 的封面，错峰沿自身 X/Y 轴缓慢翻滚 360°
    val flipTargetsState = remember { mutableStateOf<Map<String, CoverWallFlipSpec>>(emptyMap()) }
    val flipProgressState = remember { mutableFloatStateOf(0f) }
    val latestPlacements by remember { derivedStateOf { placements } }
    LaunchedEffect(flipEnabled, interactive, frozen) {
        if (!flipEnabled || frozen) {
            if (!flipEnabled) {
                flipTargetsState.value = emptyMap()
                flipProgressState.floatValue = 0f
            }
            return@LaunchedEffect
        }
        val rng = Random(System.currentTimeMillis())
        val cycleDurationNs = 7_500_000_000L
        val minFlipIntervalNs = if (!interactive) 33_000_000L else 0L
        while (true) {
            val currentKeys = latestPlacements.map { it.key }
            if (currentKeys.isEmpty()) {
                delay(180L)
                continue
            }
            val pickCount = (currentKeys.size / 3).coerceAtLeast(1)
            val chosen = currentKeys.shuffled(rng).take(pickCount)
            flipTargetsState.value = chosen.associateWith {
                CoverWallFlipSpec(
                    isXAxis = rng.nextBoolean(),
                    direction = if (rng.nextBoolean()) 1f else -1f,
                    startOffset = rng.nextFloat() * 0.36f,
                )
            }
            flipProgressState.floatValue = 0f
            val startNs = withFrameNanos { it }
            var lastUpdateNs = startNs
            while (true) {
                val nowNs = withFrameNanos { it }
                if (minFlipIntervalNs > 0L && nowNs - lastUpdateNs < minFlipIntervalNs && nowNs - startNs < cycleDurationNs) {
                    continue
                }
                lastUpdateNs = nowNs
                val progress = ((nowNs - startNs).toFloat() / cycleDurationNs.toFloat()).coerceIn(0f, 1f)
                flipProgressState.floatValue = progress
                if (progress >= 1f) break
            }
        }
    }

    val blurModifier = if (blurDp > 0.5f) Modifier.blur(blurDp.dp) else Modifier
    val cornerRadius = if (stacked) 14.dp else 10.dp

    // 参考 Halcyon PosterWallCanvas：支持 2D 无限拖动与惯性滑行，轻点/长按不拦截给下方卡片
    val dragModifier = if (interactive && !frozen) {
        Modifier.pointerInput(geometry, density) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                flingJob?.cancel()
                flingJob = null
                isFlinging = false
                val tracker = VelocityTracker().apply {
                    addPosition(down.uptimeMillis, down.position)
                }
                var accumulatedPan = Offset.Zero
                var dragging = false
                do {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val pan = event.calculatePan()
                    accumulatedPan += pan
                    if (!dragging && accumulatedPan.getDistance() > viewConfiguration.touchSlop) {
                        dragging = true
                        isUserDragging = true
                    }
                    if (dragging) {
                        scrollX = wrapScroll(scrollX - pan.x / density, geometry.repeatWidth)
                        scrollY = wrapScroll(scrollY - pan.y / density, geometry.repeatHeight)
                        event.changes.forEach { it.consume() }
                    }
                    event.changes.firstOrNull { it.id == down.id }?.let {
                        tracker.addPosition(it.uptimeMillis, it.position)
                    }
                } while (event.changes.any { it.pressed })

                if (dragging) {
                    isUserDragging = false
                    interactionTick += 1
                    val velocity = tracker.calculateVelocity()
                    val vDp = Offset(-velocity.x / density, -velocity.y / density)
                    if (vDp.getDistance() > 30f) {
                        isFlinging = true
                        val anim = Animatable(Offset(scrollX, scrollY), Offset.VectorConverter)
                        flingJob = flingScope.launch {
                            try {
                                anim.animateDecay(vDp, flingDecay) {
                                    scrollX = wrapScroll(value.x, geometry.repeatWidth)
                                    scrollY = wrapScroll(value.y, geometry.repeatHeight)
                                }
                            } finally {
                                isFlinging = false
                                interactionTick += 1
                            }
                        }
                    }
                }
            }
        }
    } else {
        Modifier
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .clipToBounds()
            .onSizeChanged { viewportPx = it }
            .then(dragModifier),
    ) {
        val wallAlpha = opacity.coerceIn(0.15f, 1.0f)
        val tileDecodeSize = if (blurDp > 0.5f && !interactive) 128 else 224
        Box(
            modifier = Modifier
                .fillMaxSize()
                // 将透明度合并进同一个 graphicsLayer，减少冗余离屏 RenderTarget
                .graphicsLayer { alpha = wallAlpha }
                .then(blurModifier),
        ) {
            val currentPlacements = placements
            if (currentPlacements.isNotEmpty()) {
                Layout(
                    content = {
                        currentPlacements.forEach { placement ->
                            val baseEntry = tileEntries[placement.index % tileEntries.size]
                            val entry = replacementByPlacementKey[placement.key] ?: baseEntry
                            val artKey = entry.artworkKey
                            key(placement.key) {
                            var tileBoundsInRoot by remember(placement.key) { mutableStateOf(Rect.Zero) }
                            val clickModifier = if (interactive && !frozen) {
                                Modifier.combinedClickable(
                                    onClick = {
                                        val song = entry.song ?: return@combinedClickable
                                        val idx = playableQueue.indexOfFirst { it.path == song.path }
                                        if (idx >= 0) {
                                            SpectrumCoverWallPlaybackBridge.onPlaySong?.invoke(song, playableQueue, idx)
                                        } else {
                                            SpectrumCoverWallPlaybackBridge.onPlaySong?.invoke(song, listOf(song), 0)
                                        }
                                        // 仅在「显示悬浮封面」开启时，才在被点击的这个槽位随机找一张其他封面补位
                                        if (replaceOnClick) {
                                            val others = validCandidates.filter { it.artworkKey.isNotBlank() && it.artworkKey != artKey }
                                            if (others.isNotEmpty()) {
                                                replacementByPlacementKey[placement.key] = others[Random.nextInt(others.size)]
                                            }
                                        }
                                        onSongSelected?.invoke(song, artKey, tileBoundsInRoot)
                                    },
                                    onLongClick = onLongPress,
                                )
                            } else {
                                Modifier
                            }
                            val placementKey = placement.key
                            Box(
                                modifier = Modifier
                                    .onGloballyPositioned { coords ->
                                        tileBoundsInRoot = coords.boundsInRoot()
                                    }
                                    .graphicsLayer {
                                        // 在 Layer 阶段读取翻转进度，避免每帧触发子卡片与 BitmapImage 重组
                                        rotationZ = placement.rotationDeg
                                        if (flipEnabled) {
                                            val flipSpec = flipTargetsState.value[placementKey]
                                            if (flipSpec != null) {
                                                val localSpan = 0.62f
                                                val raw = ((flipProgressState.floatValue - flipSpec.startOffset) / localSpan)
                                                    .coerceIn(0f, 1f)
                                                val angle = FastOutSlowInEasing.transform(raw) * 360f * flipSpec.direction
                                                cameraDistance = 12f * density
                                                if (flipSpec.isXAxis) {
                                                    rotationX = angle
                                                } else {
                                                    rotationY = angle
                                                }
                                            }
                                        }
                                    }
                                    .clip(RoundedCornerShape(cornerRadius))
                                    .then(clickModifier)
                                    .background(Color.White.copy(alpha = 0.06f)),
                            ) {
                                if (artKey.isNotBlank()) {
                                    BitmapImage(
                                        key = artKey,
                                        contentDescription = null,
                                        contentScale = ContentScale.Crop,
                                        targetWidth = tileDecodeSize,
                                        targetHeight = tileDecodeSize,
                                        priority = BitmapRequest.Priority.LOADING_LIST,
                                        fadeInMillis = 480,
                                        holdPreviousOnKeyChange = true,
                                        showDefaultArtwork = false,
                                        onFailure = {
                                            if (missingArtworkKeys[artKey] != true) {
                                                missingArtworkKeys[artKey] = true
                                            }
                                        },
                                        modifier = Modifier.fillMaxSize(),
                                    )
                                }
                            }
                            }
                        }
                    },
                    modifier = Modifier
                        .fillMaxSize()
                        // 在 GPU 合成阶段读取连续滚动偏移，避免每帧触发 Layout 重排
                        .graphicsLayer {
                            translationX = -(scrollX - originX) * density
                            translationY = -(scrollY - originY) * density
                        },
                ) { measurables, _ ->
                    val placeables = measurables.mapIndexed { i, measurable ->
                        val p = currentPlacements[i]
                        val w = (p.rect.width * density).roundToInt().coerceAtLeast(1)
                        val h = (p.rect.height * density).roundToInt().coerceAtLeast(1)
                        measurable.measure(Constraints.fixed(w, h))
                    }
                    layout(viewportPx.width, viewportPx.height) {
                        placeables.forEachIndexed { i, placeable ->
                            val p = currentPlacements[i]
                            val x = ((p.rect.x - originX) * density).roundToInt()
                            val y = ((p.rect.y - originY) * density).roundToInt()
                            placeable.place(x, y)
                        }
                    }
                }
            }
        }
        // 封面遮罩层：平滑淡入/淡出过渡（独立于封面模糊与透明度，不拦截下方封面点击）
        val targetMaskAlpha = if (maskEnabled) maskOpacity.coerceIn(0f, 0.9f) else 0f
        val animatedMaskAlpha by androidx.compose.animation.core.animateFloatAsState(
            targetValue = targetMaskAlpha,
            animationSpec = androidx.compose.animation.core.tween(
                durationMillis = 320,
                easing = FastOutSlowInEasing,
            ),
            label = "cover-wall-mask-alpha",
        )
        if (animatedMaskAlpha > 0.001f) {
            val lum = maskBrightness.coerceIn(0f, 1f)
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = animatedMaskAlpha }
                    .background(Color(lum, lum, lum, 1f)),
            )
        }
    }
}
