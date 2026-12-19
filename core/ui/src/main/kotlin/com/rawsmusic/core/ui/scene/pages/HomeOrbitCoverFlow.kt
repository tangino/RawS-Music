package com.rawsmusic.core.ui.scene.pages

import android.content.res.Configuration
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PageSize
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.PagerSnapDistance
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.ui.res.painterResource
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.delay
import com.rawsmusic.core.common.model.AudioFile
import com.rawsmusic.core.ui.R
import com.rawsmusic.core.ui.scene.HomeFullCoverSourceAnchor
import com.rawsmusic.core.ui.widget.bitmaps.BitmapImage
import com.rawsmusic.core.ui.widget.bitmaps.resolvePlaybackArtworkKey
import com.rawsmusic.core.ui.widget.player.LyricDirectRenderClock
import io.github.proify.lyricon.lyric.model.Song
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlin.math.absoluteValue

/**
 * 经典 Mac OS X (iTunes / Finder) 风格的原生 3D Cover Flow 视图。
 *
 * 移植自 OrBitPlayer 的 CoverFlowLayout 核心：
 * 1. 顶部 3D 封面流：具备 Y 轴立体旋转倾斜（0°~48°）、左右密集交叠梯级景深、真实拟物镜面倒影
 * 2. 动量物理滑行引擎：基于高动量超低摩擦衰减曲线（exponentialDecay 0.32f）与顺滑微弹簧（spring 320f），提供如机械飞轮般的行云流水质感
 * 3. 2800dp 超宽视口扩容（Viewport Expansion）：保证两侧各 8~10 张封面 100% 处于测量与 GPU 渲染活跃范围内，绝无边缘裁断与远端抖动
 * 4. 纯 Compose graphicsLayer 渲染，不改动布局树坐标，状态读取直通 GPU 图层矩阵，消除 Canvas 离屏数学舍入误差与黑边撕裂
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun HomeOrbitCoverFlow(
    songs: List<AudioFile>,
    currentSong: AudioFile?,
    reportedCenterIndex: Int = -1,
    isPlaying: Boolean,
    reflectionAlpha: Float = 0.85f,
    cornerRadiusDp: Float = 10f,
    onSelectSong: (AudioFile, Int) -> Unit,
    onPlayPause: () -> Unit = {},
    onArtworkDoubleTap: () -> Unit = {},
    onArtworkLongPress: (HomeFullCoverSourceAnchor) -> Unit = {},
    onCurrentArtworkBoundsChanged: (AudioFile, Rect) -> Unit = { _, _ -> },
    hideCenterForFullscreenTransition: Boolean = false,
    showLyrics: Boolean = false,
    lyricRenderClock: LyricDirectRenderClock? = null,
    lyricSong: Song? = null,
    lyricPositionMs: Long = 0L,
    currentLyric: String = "",
    currentLyricTranslation: String = "",
    lyricAlbumAccent: Color = Color.Transparent,
    modifier: Modifier = Modifier
) {
    val displaySongs = remember(songs, currentSong) {
        if (songs.isNotEmpty()) {
            songs
        } else if (currentSong != null) {
            listOf(currentSong)
        } else {
            // 曲库与队列均为空时的优雅拟物占位封面（7张对称层叠）
            generatePlaceholderSongs()
        }
    }

    val coroutineScope = rememberCoroutineScope()
    val configuration = LocalConfiguration.current
    val density = LocalDensity.current
    val isLandscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE ||
        configuration.screenWidthDp > configuration.screenHeightDp

    // 按严格优先级计算当前正在播放歌曲在封面列表中的精确位置：
    // 1. 优先校验播放器上报的权威队列下标（彻底避免队列存在同名/重复曲目时命中错误下标）；
    // 2. 精确路径 + CUE 分轨匹配；
    // 3. 非零 ID 精确匹配；
    // 4. 在线语义 Key 匹配；
    // 5. 歌名 + 歌手元数据匹配兜底。
    val currentPlayingSongIndex = remember(currentSong, displaySongs, reportedCenterIndex) {
        if (currentSong == null || displaySongs.isEmpty()) {
            -1
        } else {
            val fromReported = reportedCenterIndex.takeIf { idx ->
                idx in displaySongs.indices && isSameAudioSong(displaySongs[idx], currentSong)
            }
            fromReported
                ?: displaySongs.indexOfFirst {
                    it.path.isNotBlank() && it.path == currentSong.path &&
                        it.cueOffsetMs == currentSong.cueOffsetMs &&
                        it.cueTrackIndex == currentSong.cueTrackIndex
                }.takeIf { it >= 0 }
                ?: displaySongs.indexOfFirst {
                    it.id != 0L && it.id == currentSong.id
                }.takeIf { it >= 0 }
                ?: displaySongs.indexOfFirst {
                    com.rawsmusic.core.common.model.isOnlineSongKey(it.path) &&
                        it.path.equals(currentSong.path, ignoreCase = true)
                }.takeIf { it >= 0 }
                ?: displaySongs.indexOfFirst {
                    it.title.isNotBlank() &&
                        it.title.equals(currentSong.title, ignoreCase = true) &&
                        it.artist.trim().equals(currentSong.artist.trim(), ignoreCase = true)
                }
        }
    }

    val initialIndex = remember(displaySongs) {
        if (currentPlayingSongIndex >= 0) currentPlayingSongIndex else 0
    }

    val pagerState = rememberPagerState(
        initialPage = initialIndex.coerceIn(0, (displaySongs.size - 1).coerceAtLeast(0)),
        pageCount = { displaySongs.size }
    )

    // 针对 Cover Flow 专门调优的高动量超低摩擦衰减曲线与顺滑微弹簧吸附（行云流水般的机械飞轮质感）
    val smoothDecay = remember {
        exponentialDecay<Float>(
            frictionMultiplier = 0.32f,
            absVelocityThreshold = 0.08f
        )
    }
    val smoothSnap = remember {
        spring<Float>(
            dampingRatio = 0.88f,
            stiffness = 320f
        )
    }
    val flingBehavior = PagerDefaults.flingBehavior(
        state = pagerState,
        pagerSnapDistance = PagerSnapDistance.atMost(40),
        decayAnimationSpec = smoothDecay,
        snapAnimationSpec = smoothSnap
    )

    val latestCurrentPlayingIndex by rememberUpdatedState(currentPlayingSongIndex)
    val latestDisplayCount by rememberUpdatedState(displaySongs.size)
    var autoReturnJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    var isProgrammaticScroll by remember { mutableStateOf(false) }

    suspend fun scrollCoverFlowToTarget(targetIndex: Int) {
        val count = latestDisplayCount
        if (targetIndex !in 0 until count) return
        isProgrammaticScroll = true
        try {
            val distance = (targetIndex - pagerState.currentPage).absoluteValue
            // 跨度过大（> 12 页）时先无感瞬移至目标附近 6 页再平滑滑入，避免长距离 350ms 动画掉帧或落点偏差
            if (distance > 12) {
                val preJump = if (targetIndex > pagerState.currentPage) {
                    (targetIndex - 6).coerceAtLeast(0)
                } else {
                    (targetIndex + 6).coerceAtMost(count - 1)
                }
                pagerState.scrollToPage(preJump)
            }
            pagerState.animateScrollToPage(
                page = targetIndex,
                animationSpec = tween(durationMillis = 350, easing = FastOutSlowInEasing)
            )
            if (pagerState.currentPage != targetIndex) {
                pagerState.scrollToPage(targetIndex)
            }
        } finally {
            isProgrammaticScroll = false
        }
    }

    // 监听用户手动拖拽：一旦用户重新触摸拖动，立刻取消正在进行的 5 秒倒计时或自动回弹动画
    LaunchedEffect(pagerState) {
        pagerState.interactionSource.interactions.collect { interaction ->
            if (interaction is DragInteraction.Start) {
                autoReturnJob?.cancel()
                autoReturnJob = null
            }
        }
    }

    // 1. 响应外部切歌时自动驱动 Cover Flow 精准居中
    LaunchedEffect(currentPlayingSongIndex) {
        autoReturnJob?.cancel()
        autoReturnJob = null
        if (currentPlayingSongIndex in displaySongs.indices && pagerState.currentPage != currentPlayingSongIndex) {
            scrollCoverFlowToTarget(currentPlayingSongIndex)
        }
    }

    // 2. 居中的封面不是当前播放歌曲时，静止 5 秒无操作后自动平滑滚回当前播放歌曲
    // 注意：绝不能把 `pagerState.isScrollInProgress` / `pagerState.currentPage` 作为 LaunchedEffect 的 key 来直接执行
    // `animateScrollToPage`，否则动画首帧将 `isScrollInProgress` 置为 true 时会立即取消自身协程，导致 CoverFlow 半路停在错误歌曲！
    LaunchedEffect(pagerState) {
        snapshotFlow {
            Triple(pagerState.currentPage, pagerState.isScrollInProgress, latestCurrentPlayingIndex)
        }
            .distinctUntilChanged()
            .collect { (settledPage, scrolling, playingIndex) ->
                if (isProgrammaticScroll) return@collect
                autoReturnJob?.cancel()
                autoReturnJob = null
                if (scrolling) return@collect
                if (playingIndex !in 0 until latestDisplayCount) return@collect
                if (settledPage == playingIndex) return@collect

                autoReturnJob = coroutineScope.launch {
                    delay(5000L)
                    val target = latestCurrentPlayingIndex
                    if (target in 0 until latestDisplayCount &&
                        !pagerState.isScrollInProgress &&
                        pagerState.currentPage != target
                    ) {
                        scrollCoverFlowToTarget(target)
                    }
                }
            }
    }

    val cardSize: Dp = if (isLandscape) 210.dp else 220.dp
    // 倒影透明度为 0 时移除倒影占位高度，避免封面下方留下空白
    val showReflection = reflectionAlpha > 0.01f
    val reflectionHeight: Dp = if (showReflection) cardSize * 0.40f else 0.dp
    val cameraDistancePx = 20f * density.density
    val cardWidthPx = with(density) { cardSize.roundToPx().toFloat() }
    val safeCornerRadiusDp = cornerRadiusDp.coerceIn(0f, 30f)
    val sharedCardShape = remember(safeCornerRadiusDp) { RoundedCornerShape(safeCornerRadiusDp.dp) }
    val reflectionMaskBrush = remember(reflectionAlpha) {
        Brush.verticalGradient(
            colors = listOf(
                Color.White.copy(alpha = reflectionAlpha),
                Color.White.copy(alpha = reflectionAlpha * 0.40f),
                Color.Transparent
            )
        )
    }
    val latestCurrentSong by rememberUpdatedState(currentSong)
    val latestOnSelectSong by rememberUpdatedState(onSelectSong)
    val latestOnPlayPause by rememberUpdatedState(onPlayPause)
    val latestOnArtworkLongPress by rememberUpdatedState(onArtworkLongPress)
    val latestOnCurrentArtworkBoundsChanged by rememberUpdatedState(onCurrentArtworkBoundsChanged)

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .clipToBounds(),
        contentAlignment = Alignment.TopCenter
    ) {
        val containerWidth = maxWidth
        val containerWidthPx = with(density) { containerWidth.roundToPx().toFloat() }

        // 按屏幕方向合理扩容视口（横屏 1600dp / 竖屏 1100dp），覆盖全部可视翼展同时大幅减少离屏测量与 GPU 合成负载
        val extraViewportWidth = if (isLandscape) 1600.dp else 1100.dp
        val extraViewportWidthPx = with(density) { extraViewportWidth.roundToPx().toFloat() }
        val expandedWidthPx = containerWidthPx + extraViewportWidthPx
        val horizontalContentPadding = with(density) {
            (((expandedWidthPx - cardWidthPx) / 2f).toInt()).toDp().coerceAtLeast(0.dp)
        }

        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.fillMaxWidth()
        ) {
            // 当开启歌词时在封面舞台上方居中展示歌词，并保留上下呼吸感
            if (showLyrics && lyricRenderClock != null) {
                Spacer(modifier = Modifier.height(4.dp))
                HomeHorizontalCarouselLyric(
                    renderClock = lyricRenderClock,
                    song = lyricSong,
                    positionMs = lyricPositionMs,
                    fallbackPrimary = currentLyric,
                    fallbackTranslation = currentLyricTranslation,
                    albumAccent = lyricAlbumAccent,
                    contentAlignment = Alignment.Center,
                    laneHeightDp = 72f,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp)
                )
                Spacer(modifier = Modifier.height(8.dp))
            }

            // 3D 封面水平轮播舞台（透明无背景，透出全局壁纸）
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(cardSize + reflectionHeight + 6.dp)
                    .clipToBounds(),
                contentAlignment = Alignment.TopCenter
            ) {
                HorizontalPager(
                    state = pagerState,
                    pageSize = PageSize.Fixed(cardSize),
                    contentPadding = PaddingValues(horizontal = horizontalContentPadding),
                    pageSpacing = 0.dp,
                    beyondViewportPageCount = 6,
                    flingBehavior = flingBehavior,
                    modifier = Modifier
                        .fillMaxHeight()
                        .layout { measurable, constraints ->
                            val looseConstraints = constraints.copy(
                                minWidth = expandedWidthPx.toInt(),
                                maxWidth = expandedWidthPx.toInt()
                            )
                            val placeable = measurable.measure(looseConstraints)
                            layout(constraints.maxWidth, placeable.height) {
                                val offsetX = -((expandedWidthPx - constraints.maxWidth) / 2f).toInt()
                                placeable.place(offsetX, 0)
                            }
                        }
                ) { page ->
                    val song = displaySongs.getOrNull(page) ?: return@HorizontalPager
                    val isCurrentPage = pagerState.currentPage == page
                    val isPlayingThis = isPlaying && currentSong != null && isSameAudioSong(currentSong, song)

                    // 基于相对当前页偏移的绝对正数层叠景深：越靠近中心越高，左右对称递减
                    val baseZIndex = when {
                        page < pagerState.currentPage -> 500f + (page - pagerState.currentPage)
                        page > pagerState.currentPage -> 500f - (page - pagerState.currentPage)
                        else -> 1000f
                    }

                    var centerBoundsInRoot by remember(page) { mutableStateOf<Rect?>(null) }

                    Box(
                        modifier = Modifier
                            .size(width = cardSize, height = cardSize + reflectionHeight)
                            .zIndex(baseZIndex)
                            .coverFlowPageTransform(
                                page = page,
                                pagerState = pagerState,
                                cardWidthPx = cardWidthPx,
                                isLandscape = isLandscape,
                                cameraDistancePx = cameraDistancePx
                            )
                            .onGloballyPositioned { coordinates ->
                                // 仅在非滑动静止态的中心页上报全屏锚点，避免拖动期间每帧触发外部状态写入
                                if (pagerState.currentPage == page && !pagerState.isScrollInProgress) {
                                    val bounds = coordinates.boundsInRoot()
                                    if (centerBoundsInRoot != bounds) {
                                        centerBoundsInRoot = bounds
                                        latestOnCurrentArtworkBoundsChanged(song, bounds)
                                    }
                                }
                            }
                            // 仅以 page 为 key，翻页不销毁重建手势协程，显著降低拖动卡顿
                            .pointerInput(page) {
                                detectTapGestures(
                                    onTap = {
                                        if (pagerState.currentPage != page) {
                                            coroutineScope.launch {
                                                pagerState.animateScrollToPage(
                                                    page = page,
                                                    animationSpec = tween(durationMillis = 350, easing = FastOutSlowInEasing)
                                                )
                                            }
                                        }
                                    },
                                    onDoubleTap = {
                                        val activeSong = latestCurrentSong
                                        if (pagerState.currentPage == page) {
                                            if (!song.isPlaceholderCover()) {
                                                val isThisSongCurrent = activeSong != null && isSameAudioSong(activeSong, song)
                                                if (isThisSongCurrent) {
                                                    latestOnPlayPause()
                                                } else {
                                                    latestOnSelectSong(song, page)
                                                }
                                            }
                                        } else {
                                            coroutineScope.launch {
                                                pagerState.animateScrollToPage(
                                                    page = page,
                                                    animationSpec = tween(durationMillis = 350, easing = FastOutSlowInEasing)
                                                )
                                                if (!song.isPlaceholderCover()) {
                                                    latestOnSelectSong(song, page)
                                                }
                                            }
                                        }
                                    },
                                    onLongPress = {
                                        if (pagerState.currentPage == page) {
                                            centerBoundsInRoot?.let { bounds ->
                                                latestOnArtworkLongPress(
                                                    HomeFullCoverSourceAnchor(
                                                        boundsInRoot = bounds,
                                                        cornerRadiusDp = safeCornerRadiusDp
                                                    )
                                                )
                                            }
                                        }
                                    }
                                )
                            }
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier.fillMaxSize()
                        ) {
                            // 1. 封面主体卡片
                            Box(
                                modifier = Modifier
                                    .size(cardSize)
                                    .graphicsLayer {
                                        alpha = if (isCurrentPage && hideCenterForFullscreenTransition) {
                                            0f
                                        } else {
                                            1f
                                        }
                                    }
                            ) {
                                CoverArtworkCard(
                                    song = song,
                                    shape = sharedCardShape,
                                    decodePx = 360,
                                    isPlayingThis = isPlayingThis,
                                    isPlaying = isPlaying,
                                    isCurrentCenter = isCurrentPage,
                                    showSongInfo = false,
                                    modifier = Modifier.fillMaxSize()
                                )
                            }

                            // 2. 真实拟物镜面倒影 (Reflection) - 复用缓存渐变与轻量 240px 解码，大幅减轻 GPU 离屏合成负担
                            if (reflectionAlpha > 0.01f) {
                                Box(
                                    modifier = Modifier
                                        .size(width = cardSize, height = reflectionHeight)
                                        .clipToBounds()
                                        .graphicsLayer {
                                            compositingStrategy = CompositingStrategy.Offscreen
                                            alpha = if (isCurrentPage && hideCenterForFullscreenTransition) {
                                                0f
                                            } else {
                                                reflectionAlpha
                                            }
                                        }
                                        .drawWithContent {
                                            drawContent()
                                            drawRect(
                                                brush = reflectionMaskBrush,
                                                blendMode = BlendMode.DstIn
                                            )
                                        },
                                    contentAlignment = Alignment.TopCenter
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .layout { measurable, constraints ->
                                                val sizePx = cardSize.roundToPx()
                                                val placeable = measurable.measure(
                                                    Constraints.fixed(sizePx, sizePx)
                                                )
                                                layout(constraints.maxWidth, constraints.maxHeight) {
                                                    placeable.place(0, 0)
                                                }
                                            }
                                            .graphicsLayer {
                                                transformOrigin = TransformOrigin(0.5f, 0f)
                                                scaleY = -1f
                                                translationY = size.height
                                            }
                                    ) {
                                        CoverArtworkCard(
                                            song = song,
                                            shape = sharedCardShape,
                                            decodePx = 240,
                                            isPlayingThis = false,
                                            isPlaying = false,
                                            isCurrentCenter = false,
                                            showSongInfo = false,
                                            modifier = Modifier.fillMaxSize()
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // 独立子组件读取 pagerState.currentPage，隔离重组范围避免带动整个 HorizontalPager 重组
            if (!showLyrics || lyricRenderClock == null) {
                Spacer(modifier = Modifier.height(4.dp))
                CoverFlowSelectedSongCaption(
                    displaySongs = displaySongs,
                    pagerState = pagerState,
                )
                Spacer(modifier = Modifier.height(10.dp))
            } else {
                Spacer(modifier = Modifier.height(8.dp))
            }
        }
    }
}

/**
 * 经典 Cover Flow 3D 景深与立体倾斜几何变换矩阵。
 */
@OptIn(ExperimentalFoundationApi::class)
private fun Modifier.coverFlowPageTransform(
    page: Int,
    pagerState: PagerState,
    cardWidthPx: Float,
    isLandscape: Boolean,
    cameraDistancePx: Float
): Modifier = this.graphicsLayer {
    val offset = -(pagerState.currentPage - page + pagerState.currentPageOffsetFraction)
    val absOffset = offset.absoluteValue
    val sign = if (offset >= 0f) 1f else -1f

    // 与 Pager 槽位严格一致的固定像素宽度，杜绝浮点误差累加
    val centerSpread = cardWidthPx * (if (isLandscape) 0.60f else 0.56f)
    val wingOverlapStep = cardWidthPx * (if (isLandscape) 0.24f else 0.20f)

    val targetX = if (absOffset <= 1f) {
        offset * centerSpread
    } else {
        sign * (centerSpread + (absOffset - 1f) * wingOverlapStep)
    }
    val rawX = offset * cardWidthPx
    val translationPx = targetX - rawX

    val maxRotationAngle = 48f
    val rotation = if (absOffset <= 1f) {
        -offset * maxRotationAngle
    } else {
        -sign * maxRotationAngle
    }
    val scale = when {
        absOffset <= 1f -> 1f - absOffset * 0.10f
        else -> (0.90f - (absOffset - 1f) * 0.015f).coerceAtLeast(0.76f)
    }

    // 核心可视区（当前及两侧前 6 张封面）保持 100% 全清通透；
    // 远端边缘（第 6.2 张到第 8.2 张）自然平滑渐隐融入深黑舞台背景；超过 8.2 张隐形
    val edgeAlpha = when {
        absOffset <= 6.2f -> 1f
        absOffset >= 8.2f -> 0f
        else -> (1f - (absOffset - 6.2f) / 2.0f).coerceIn(0f, 1f)
    }

    translationX = translationPx
    rotationY = rotation
    scaleX = scale
    scaleY = scale
    cameraDistance = cameraDistancePx
    alpha = edgeAlpha
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun CoverFlowSelectedSongCaption(
    displaySongs: List<AudioFile>,
    pagerState: PagerState,
) {
    val currentSelectedSong = displaySongs.getOrNull(pagerState.currentPage) ?: return
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp)
    ) {
        Text(
            text = currentSelectedSong.displayName,
            fontSize = 15.sp,
            fontWeight = FontWeight.Bold,
            color = Color.White,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center
        )
        if (currentSelectedSong.artist.isNotBlank()) {
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = currentSelectedSong.artist,
                fontSize = 12.sp,
                color = Color.White.copy(alpha = 0.75f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center
            )
        }
    }
}

@Composable
private fun CoverArtworkCard(
    song: AudioFile,
    shape: RoundedCornerShape,
    decodePx: Int = 360,
    isPlayingThis: Boolean,
    isPlaying: Boolean,
    isCurrentCenter: Boolean,
    showSongInfo: Boolean = false,
    modifier: Modifier = Modifier
) {
    val artworkKey = remember(song) {
        song.resolvePlaybackArtworkKey(null)?.takeIf { it.isNotBlank() } ?: song.coverKey
    }

    Box(
        modifier = modifier
            .clip(shape)
            .background(MiuixTheme.colorScheme.surface)
            .border(
                width = 0.5.dp,
                color = Color.White.copy(alpha = 0.15f),
                shape = shape
            ),
        contentAlignment = Alignment.Center
    ) {
        if (!song.isPlaceholderCover() && artworkKey.isNotBlank()) {
            BitmapImage(
                key = artworkKey,
                contentDescription = song.displayName,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
                targetWidth = decodePx,
                targetHeight = decodePx
            )
        } else {
            // 极简拟物黑胶唱片质感占位图
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.radialGradient(
                            listOf(
                                Color(0xFF333333),
                                Color(0xFF1A1A1A),
                                Color(0xFF0F0F0F)
                            )
                        )
                    ),
                contentAlignment = Alignment.Center
            ) {
                // 黑胶内圈纹理
                Box(
                    modifier = Modifier
                        .size(80.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.5f))
                        .border(1.dp, Color.White.copy(alpha = 0.15f), CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_music_note),
                        contentDescription = null,
                        tint = Color.White.copy(alpha = 0.45f),
                        modifier = Modifier.size(34.dp)
                    )
                }
            }
        }

        // 封面内部下方展示歌曲名称和歌手（优雅的半透明渐变层）
        if (showSongInfo && !song.isPlaceholderCover()) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                Color.Transparent,
                                Color.Black.copy(alpha = 0.52f),
                                Color.Black.copy(alpha = 0.88f)
                            )
                        )
                    )
                    .padding(start = 10.dp, end = 10.dp, top = 16.dp, bottom = 8.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = song.displayName,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = song.artist.ifBlank { stringResource(R.string.common_unknown_artist) },
                        fontSize = 10.5.sp,
                        color = Color.White.copy(alpha = 0.78f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center
                    )
                }
            }
        }

        if (isPlayingThis) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(8.dp)
                    .size(26.dp)
                    .clip(CircleShape)
                    .background(MiuixTheme.colorScheme.primary.copy(alpha = 0.92f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    painter = painterResource(if (isPlaying) R.drawable.ic_pause else R.drawable.ic_play),
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(15.dp)
                )
            }
        }
    }
}

private const val PLACEHOLDER_COVER_PREFIX = "raws_placeholder_cover_"

private fun AudioFile.isPlaceholderCover(): Boolean = path.startsWith(PLACEHOLDER_COVER_PREFIX)

private fun generatePlaceholderSongs(): List<AudioFile> = (0 until 7).map { index ->
    AudioFile(
        id = -100L - index,
        path = "$PLACEHOLDER_COVER_PREFIX$index",
        title = "RawS Music",
        artist = "OrBit Cover Flow",
        album = "Classic",
        duration = 0L,
        albumArtPath = ""
    )
}

/**
 * 严格且兼容地比对两首曲目是否属于同一播放实体：
 * 1. 考虑 CUE/分轨偏移量与分轨序号；
 * 2. 考虑全部非零 ID（含负数虚拟 ID，如在线歌曲、推荐流等）；
 * 3. 考虑在线曲目 semantic key（online://platform/id）；
 * 4. 考虑歌名 + 艺术家的元数据深度匹配保底。
 */
internal fun isSameAudioSong(a: AudioFile?, b: AudioFile?): Boolean {
    if (a == null || b == null) return false
    if (a === b) return true

    // 1. 精确路径与分轨匹配
    if (a.path.isNotBlank() && a.path == b.path) {
        if (a.cueOffsetMs == b.cueOffsetMs && a.cueTrackIndex == b.cueTrackIndex) {
            return true
        }
    }

    // 2. 数据库或虚拟 ID 匹配（注意允许负数虚拟 ID，如在线歌曲与占位符，仅排除 0L）
    if (a.id != 0L && a.id == b.id) {
        return true
    }

    // 3. 在线曲目语义 Key 比对（兼容 online:// 格式）
    val aOnline = com.rawsmusic.core.common.model.isOnlineSongKey(a.path)
    val bOnline = com.rawsmusic.core.common.model.isOnlineSongKey(b.path)
    if (aOnline && bOnline && a.path.equals(b.path, ignoreCase = true)) {
        return true
    }

    // 4. 元数据名称与艺术家深度比对（解决网络歌曲与缓存歌曲路径不同问题）
    if (a.title.isNotBlank() && a.title.equals(b.title, ignoreCase = true)) {
        val aArtist = a.artist.trim()
        val bArtist = b.artist.trim()
        if (aArtist.isBlank() || bArtist.isBlank() ||
            aArtist.equals(bArtist, ignoreCase = true) ||
            aArtist.contains(bArtist, ignoreCase = true) ||
            bArtist.contains(aArtist, ignoreCase = true)
        ) {
            return true
        }
    }

    return false
}
