package com.rawsmusic.core.ui.widget.player

import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.geometry.Offset
import com.rawsmusic.core.ui.widget.bitmaps.resolvePlaybackArtworkKey
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import com.rawsmusic.core.ui.systemui.rawStableStatusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rawsmusic.core.common.model.AudioFile
import com.rawsmusic.core.common.model.LyricTimingEditorTarget
import com.rawsmusic.core.ui.R
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberCombinedBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.rawsmusic.core.ui.scene.LocalAppBackdrop
import com.rawsmusic.core.ui.widget.PlayerLyricsArtworkAnchor
import com.rawsmusic.core.ui.widget.PlayerLyricsArtworkSource
import com.rawsmusic.core.ui.widget.PlayerLyricsArtworkVisibility
import com.rawsmusic.core.ui.widget.PlayerLyricsRect
import com.rawsmusic.core.ui.widget.PlayerLyricsScrollDirection
import com.rawsmusic.core.ui.widget.PlayerLyricsTransitionCoordinator
import com.rawsmusic.core.ui.widget.bitmaps.BitmapProvider
import com.rawsmusic.core.ui.widget.bitmaps.CrossfadeAlbumArt
import com.rawsmusic.core.ui.widget.bitmaps.PlaybackArtworkTransitionState
import com.rawsmusic.core.ui.widget.text.LongTextMotionState
import com.rawsmusic.core.ui.widget.text.SharedMarqueeText
import com.rawsmusic.module.data.prefs.AppPreferences
import com.rawsmusic.module.data.prefs.LyricLayoutPreferences
import com.rawsmusic.module.data.prefs.LyricTopLayoutStyle
import com.rawsmusic.core.ui.theme.ThemeManager
import com.rawsmusic.core.ui.widget.flow.usesReferenceStaticForeground
import io.github.proify.lyricon.lyric.model.Song
import top.yukonga.miuix.kmp.basic.DropdownEntry
import top.yukonga.miuix.kmp.basic.DropdownItem
import top.yukonga.miuix.kmp.basic.Slider
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.TextButton
import com.rawsmusic.core.ui.widget.RawWindowDropdownPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme
import com.rawsmusic.core.ui.widget.RawMiuixOverlayDialog
import com.rawsmusic.core.ui.widget.export.LyricShareDialog
import com.rawsmusic.core.ui.widget.export.LyricShareMode
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs

/**
 * 同步全屏歌词页是否正处于柱状频谱可视化模式，供播放器容器按需激活底层 FFT 频谱采集管线。
 */
object LyricPageSpectrumState {
    var active by mutableStateOf(false)
        internal set
}

@Composable
fun LyricPage(
    currentSong: AudioFile? = null,
    coverPath: String? = null,
    song: Song? = null,
    positionMs: Long = 0L,
    isPlaying: Boolean = false,
    displayTranslation: Boolean = false,
    displayRoma: Boolean = false,
    @DrawableRes moreIconRes: Int = R.drawable.ic_more_vert,
    onSeek: (Long) -> Unit = {},
    onPlayPause: () -> Unit = {},
    onTranslationToggle: () -> Unit = {},
    onRomaToggle: () -> Unit = {},
    onSearchLyrico: () -> Unit = {},
    onOpenInLyrico: () -> Unit = {},
    onAiTimingPreview: () -> Unit = {},
    onOpenExternalTimingEditor: (LyricTimingEditorTarget) -> Unit = {},
    onModifyAlbumArt: () -> Unit = {},
    onBack: () -> Unit = {},
    interactiveHorizontalSwipe: Boolean = false,
    parentOwnsHorizontalSwipe: Boolean = false,
    onModalVisibleChange: (Boolean) -> Unit = {},
    onModalDismissActionChange: ((() -> Unit)?) -> Unit = {},
    onCoverSwipeDownStart: () -> Unit = {},
    onCoverSwipeDownProgress: (Float) -> Unit = {},
    onCoverSwipeDownEnd: (Boolean, Float) -> Unit = { _, _ -> },
    showHeaderCover: Boolean = true,
    onHeaderCoverVisibilityChange: (Boolean) -> Unit = {},
    onArtworkAnchorChanged: (PlayerLyricsArtworkAnchor?) -> Unit = {},
    artworkTransitionState: PlaybackArtworkTransitionState? = null,
    audioVisualizerEnabled: Boolean? = null,
    onAudioVisualizerEnabledChange: ((Boolean) -> Unit)? = null,
    audioSpectrum: FloatArray = FloatArray(0),
    audioSpectrumState: androidx.compose.runtime.State<FloatArray>? = null,
    renderBackdrop: Boolean = true,
    contentAlpha: Float = 1f,
    // PLAYER and PLAYER<->LYRIC transition frames keep this page composed for geometry/state
    // continuity, but only the stable LYRIC scene may own taps, scroll, zoom, or lyric seeks.
    interactionEnabled: Boolean = true,
    modifier: Modifier = Modifier
) {
    val dark = ThemeManager.isDarkMode(LocalContext.current)
    val staticForeground = usesReferenceStaticForeground()
    val headerTextColor = if (staticForeground || dark) Color.White else Color(0xFF1B1B20)
    val accent = rememberCoverAccentColor(coverPath)
    val resolvedLyricColor = rememberResolvedLyricColor(
        surface = LyricColorSurface.LYRIC_PAGE,
        fallbackPrimary = headerTextColor,
        albumAccent = accent,
    )
    val lyricTextColor = resolvedLyricColor.primary
    var showLyricMore by remember { mutableStateOf(false) }
    var showBarSpectrum by remember { mutableStateOf(false) }
    var showSpectrumSettings by remember { mutableStateOf(false) }
    var spectrumStyle by remember { mutableStateOf(AppPreferences.UI.lyricSpectrumStyle) }
    var spectrumWaveColorMode by remember { mutableStateOf(AppPreferences.UI.lyricSpectrumWaveColorMode) }
    var spectrumBarWidthDp by remember { mutableStateOf(AppPreferences.UI.lyricSpectrumBarWidthDp) }
    var spectrumShowPeakCaps by remember { mutableStateOf(AppPreferences.UI.lyricSpectrumShowPeakCaps) }
    var spectrumShowReflection by remember { mutableStateOf(AppPreferences.UI.lyricSpectrumShowReflection) }
    var audioMotionMode by remember { mutableStateOf(AudioMotionDrawMode.from(AppPreferences.UI.AudioMotion.mode)) }
    var audioMotionBarColorMode by remember { mutableStateOf(AudioMotionBarColorMode.from(AppPreferences.UI.AudioMotion.barColorMode)) }
    var audioMotionSensitivity by remember { mutableStateOf(AudioMotionSensitivity.from(AppPreferences.UI.AudioMotion.sensitivity)) }
    var audioMotionGradient by remember { mutableStateOf(AudioMotionGradient.fromId(AppPreferences.UI.AudioMotion.gradient)) }
    var audioMotionLedBars by remember { mutableStateOf(AppPreferences.UI.AudioMotion.ledBars) }
    var audioMotionRoundBars by remember { mutableStateOf(AppPreferences.UI.AudioMotion.roundBars) }
    var audioMotionMirrorMode by remember { mutableStateOf(AppPreferences.UI.AudioMotion.mirrorMode) }
    var audioMotionSmoothing by remember { mutableStateOf(AppPreferences.UI.AudioMotion.smoothing.coerceIn(0.0f, 0.95f)) }
    var audioMotionSyncOffsetMs by remember { mutableStateOf(AppPreferences.UI.AudioMotion.syncOffsetMs.coerceIn(0, 800)) }
    var audioMotionMinFreq by remember { mutableStateOf(AppPreferences.UI.AudioMotion.minFreq) }
    var audioMotionMaxFreq by remember { mutableStateOf(AppPreferences.UI.AudioMotion.maxFreq) }
    var audioMotionFrequencyScale by remember { mutableStateOf(AudioMotionFrequencyScale.from(AppPreferences.UI.AudioMotion.frequencyScale)) }
    var audioMotionLinearAmplitude by remember { mutableStateOf(AppPreferences.UI.AudioMotion.linearAmplitude) }
    var audioMotionFftSize by remember { mutableStateOf(AppPreferences.UI.AudioMotion.fftSize) }
    var audioMotionShowScaleX by remember { mutableStateOf(AppPreferences.UI.AudioMotion.showScaleX) }
    var audioMotionShowScaleY by remember { mutableStateOf(AppPreferences.UI.AudioMotion.showScaleY) }
    var audioMotionSolidBgEnabled by remember { mutableStateOf(AppPreferences.UI.AudioMotion.solidBgEnabled) }
    var audioMotionSolidBgColorArgb by remember { mutableStateOf(AppPreferences.UI.AudioMotion.solidBgColorArgb) }
    var spectrumTargetFps by remember { mutableStateOf(AppPreferences.UI.AudioMotion.targetFps) }
    var vinylCoverAlpha by remember { mutableStateOf(AppPreferences.UI.lyricVinylCoverAlpha) }
    var vinylCoverScale by remember { mutableStateOf(AppPreferences.UI.lyricVinylCoverScale) }
    var spectrumShowLyrics by remember { mutableStateOf(AppPreferences.UI.lyricSpectrumShowLyrics) }
    var spectrumCleanScreen by remember { mutableStateOf(false) }
    var cleanHideSongInfo by remember { mutableStateOf(AppPreferences.UI.AudioMotion.cleanHideSongInfo) }
    var cleanHideLyrics by remember { mutableStateOf(AppPreferences.UI.AudioMotion.cleanHideLyrics) }
    var cleanHideControls by remember { mutableStateOf(AppPreferences.UI.AudioMotion.cleanHideControls) }
    LaunchedEffect(showBarSpectrum) {
        if (!showBarSpectrum && spectrumCleanScreen) {
            spectrumCleanScreen = false
        }
    }
    var vinylMode by remember { mutableStateOf(false) }
    var containerSizePx by remember { mutableStateOf(androidx.compose.ui.unit.IntSize.Zero) }
    var containerRootOrigin by remember { mutableStateOf(Offset.Zero) }
    val vinylProgress by androidx.compose.animation.core.animateFloatAsState(
        targetValue = if (vinylMode) 1f else 0f,
        animationSpec = androidx.compose.animation.core.tween(
            durationMillis = 560,
            easing = androidx.compose.animation.core.CubicBezierEasing(0.22f, 1f, 0.36f, 1f),
        ),
        label = "lyric-vinyl-transition",
    )
    var lyricShareMode by remember { mutableStateOf<LyricShareMode?>(null) }
    var lyricMoreAnchorBounds by remember { mutableStateOf<Rect?>(null) }
    var lyricMoreOverlayMounted by remember { mutableStateOf(false) }
    var lyricFontSizeSp by remember { mutableStateOf(AppPreferences.UI.lyricFontSizeSp) }
    val lyricBottomPaddingDp by LyricLayoutPreferences.bottomPaddingDp.collectAsState()
    val lyricTopLayoutStyle by LyricLayoutPreferences.topLayoutStyle.collectAsState()
    var lyricBlurEnabled by remember { mutableStateOf(AppPreferences.UI.lyricBlurEnabled) }
    var relativeLineProgressEnabled by remember {
        mutableStateOf(AppPreferences.UI.lyricRelativeLineProgressEnabled)
    }
    var lyricHighlightAllEnabled by remember {
        mutableStateOf(AppPreferences.UI.lyricHighlightAllEnabled)
    }
    val karaokeGlowEnabled = AppPreferences.UI.lyricKaraokeGlowEnabled
    val karaokeLiftEnabled = AppPreferences.UI.lyricKaraokeLiftEnabled
    var lyricTextPosition by remember {
        mutableStateOf(LyricTextPosition.from(AppPreferences.UI.lyricTextPosition))
    }
    val inlineSettingsRevision = InlinePlayerLyricSettings.revision
    LaunchedEffect(inlineSettingsRevision) {
        // This scene may remain mounted while the tablet's inline menu changes shared options.
        lyricBlurEnabled = AppPreferences.UI.lyricBlurEnabled
        relativeLineProgressEnabled = AppPreferences.UI.lyricRelativeLineProgressEnabled
        lyricHighlightAllEnabled = AppPreferences.UI.lyricHighlightAllEnabled
        lyricTextPosition = LyricTextPosition.from(AppPreferences.UI.lyricTextPosition)
    }
    val actionScope = rememberCoroutineScope()
    var headerHeightPx by remember { mutableStateOf(1f) }
    var fixedTopRegionHeightPx by remember(lyricTopLayoutStyle) { mutableStateOf(0f) }
    var fixedHeaderCoverRect by remember { mutableStateOf<PlayerLyricsRect?>(null) }
    var scrollingHeaderCoverRect by remember { mutableStateOf<PlayerLyricsRect?>(null) }
    var scrollingHeaderViewport by remember {
        mutableStateOf(
            LyricScrollingHeaderViewportState(
                visibility = PlayerLyricsArtworkVisibility.Missing,
                visibleFraction = 0f,
                normalizedViewportPosition = null,
                offscreenDistancePx = 0f,
                scrollDirection = PlayerLyricsScrollDirection.Still,
                isScrollInProgress = false,
                isAtTop = false
            )
        )
    }
    val latestArtworkAnchorChanged by rememberUpdatedState(onArtworkAnchorChanged)

    val artworkSnapshotGeneration = remember { AtomicLong(0L) }

    fun buildCurrentArtworkAnchor(
        nowMs: Long,
        snapshotGeneration: Long
    ): PlayerLyricsArtworkAnchor {
        return when (lyricTopLayoutStyle) {
            LyricTopLayoutStyle.Current -> {
                val rect = fixedHeaderCoverRect
                val visible = rect?.isUsable == true
                PlayerLyricsArtworkAnchor(
                    source = PlayerLyricsArtworkSource.LyricFixed,
                    artworkKey = coverPath,
                    rect = if (visible) rect else null,
                    visibility = if (visible) {
                        PlayerLyricsArtworkVisibility.Visible
                    } else {
                        PlayerLyricsArtworkVisibility.Missing
                    },
                    visibleFraction = if (visible) 1f else 0f,
                    offscreenDistancePx = 0f,
                    scrollDirection = PlayerLyricsScrollDirection.Still,
                    isScrollInProgress = false,
                    stable = visible,
                    cornerRadiusDp = LYRIC_HEADER_ARTWORK_CORNER_RADIUS_DP,
                    updatedAtUptimeMs = nowMs,
                    normalizedViewportPosition = if (visible) 0f else null,
                    snapshotGeneration = snapshotGeneration
                )
            }
            LyricTopLayoutStyle.TitleOnly -> PlayerLyricsArtworkAnchor(
                source = PlayerLyricsArtworkSource.LyricTitleOnly,
                artworkKey = coverPath,
                rect = null,
                visibility = PlayerLyricsArtworkVisibility.Missing,
                visibleFraction = 0f,
                offscreenDistancePx = 0f,
                scrollDirection = PlayerLyricsScrollDirection.Still,
                isScrollInProgress = false,
                stable = false,
                cornerRadiusDp = LYRIC_HEADER_ARTWORK_CORNER_RADIUS_DP,
                updatedAtUptimeMs = nowMs,
                normalizedViewportPosition = null,
                snapshotGeneration = snapshotGeneration
            )
            LyricTopLayoutStyle.ScrollWithLyrics -> {
                val normalizedPosition = scrollingHeaderViewport.normalizedViewportPosition
                val insideSharedArtworkCandidateWindow = normalizedPosition != null &&
                    normalizedPosition >
                    -PlayerLyricsTransitionCoordinator.SHARED_ARTWORK_POSITION_LIMIT &&
                    normalizedPosition <
                    PlayerLyricsTransitionCoordinator.SHARED_ARTWORK_POSITION_LIMIT
                val realVisibleCandidate =
                    scrollingHeaderViewport.visibility == PlayerLyricsArtworkVisibility.Visible &&
                        !scrollingHeaderViewport.isScrollInProgress &&
                        scrollingHeaderCoverRect?.isUsable == true &&
                        insideSharedArtworkCandidateWindow
                PlayerLyricsArtworkAnchor(
                    source = PlayerLyricsArtworkSource.LyricScrolling,
                    artworkKey = coverPath,
                    rect = if (realVisibleCandidate) scrollingHeaderCoverRect else null,
                    visibility = scrollingHeaderViewport.visibility,
                    visibleFraction = scrollingHeaderViewport.visibleFraction,
                    offscreenDistancePx = scrollingHeaderViewport.offscreenDistancePx,
                    scrollDirection = scrollingHeaderViewport.scrollDirection,
                    isScrollInProgress = scrollingHeaderViewport.isScrollInProgress,
                    stable = realVisibleCandidate,
                    cornerRadiusDp = LYRIC_HEADER_ARTWORK_CORNER_RADIUS_DP,
                    updatedAtUptimeMs = nowMs,
                    normalizedViewportPosition = normalizedPosition,
                    snapshotGeneration = snapshotGeneration
                )
            }
        }
    }

    val currentArtworkAnchor = buildCurrentArtworkAnchor(
        nowMs = android.os.SystemClock.uptimeMillis(),
        snapshotGeneration = artworkSnapshotGeneration.get()
    )
    val latestCurrentArtworkAnchor by rememberUpdatedState(currentArtworkAnchor)
    val publishArtworkSnapshot = {
        latestArtworkAnchorChanged(
            latestCurrentArtworkAnchor.copy(
                updatedAtUptimeMs = android.os.SystemClock.uptimeMillis(),
                snapshotGeneration = artworkSnapshotGeneration.incrementAndGet()
            )
        )
    }
    val latestPublishArtworkSnapshot by rememberUpdatedState(publishArtworkSnapshot)

    // Publish every committed composition, and publish once more synchronously before a lyric
    // gesture starts. The coordinator therefore consumes the current list/layout state instead of
    // a time-based cached visible candidate.
    SideEffect { latestPublishArtworkSnapshot() }
    DisposableEffect(Unit) {
        onDispose { latestArtworkAnchorChanged(null) }
    }

    val densityValue = LocalDensity.current.density
    val latestSwipeDownStart by rememberUpdatedState(onCoverSwipeDownStart)
    val latestSwipeDownProgress by rememberUpdatedState(onCoverSwipeDownProgress)
    val latestSwipeDownEnd by rememberUpdatedState(onCoverSwipeDownEnd)
    val headerSwipeModifier = Modifier
        .onSizeChanged { headerHeightPx = it.height.toFloat().coerceAtLeast(1f) }
        .then(if (interactionEnabled && !parentOwnsHorizontalSwipe) Modifier.pointerInput(Unit) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Main)
                val pointerId = down.id
                val start = down.position
                val velocityTracker = VelocityTracker().apply {
                    addPosition(down.uptimeMillis, down.position)
                }
                var accepted = false
                var rejected = false
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Main)
                    val change = event.changes.firstOrNull { it.id == pointerId }
                        ?: event.changes.firstOrNull()
                        ?: break
                    velocityTracker.addPosition(change.uptimeMillis, change.position)
                    val dx = change.position.x - start.x
                    val dy = change.position.y - start.y
                    if (!accepted && !rejected &&
                        (abs(dx) > viewConfiguration.touchSlop || abs(dy) > viewConfiguration.touchSlop)
                    ) {
                        if (dy > 0f && abs(dy) > abs(dx) * 1.20f) {
                            accepted = true
                            latestPublishArtworkSnapshot()
                            latestSwipeDownStart()
                        } else {
                            rejected = true
                        }
                    }
                    if (accepted) {
                        val targetDistance = maxOf(headerHeightPx * 2.8f, 320.dp.toPx())
                        latestSwipeDownProgress((dy / targetDistance).coerceIn(0f, 1f))
                        change.consume()
                    }
                    if (!change.pressed) {
                        if (accepted) {
                            val targetDistance = maxOf(headerHeightPx * 2.8f, 320.dp.toPx())
                            val progress = (dy / targetDistance).coerceIn(0f, 1f)
                            val velocityY = velocityTracker.calculateVelocity().y
                            val commit = PlayerLyricsTransitionCoordinator.shouldCommit(
                                progress = progress,
                                velocityPxPerSecond = velocityY,
                                density = densityValue,
                                expectedVelocitySign = 1
                            )
                            val settleVelocity =
                                PlayerLyricsTransitionCoordinator.settleRatioVelocity(
                                    progress = progress,
                                    commit = commit,
                                    velocityPxPerSecond = velocityY,
                                    travelDistancePx = targetDistance,
                                    expectedVelocitySign = 1
                                )
                            latestSwipeDownEnd(commit, settleVelocity)
                        }
                        break
                    }
                }
            }
        } else Modifier)

    fun closeLyricMore() {
        showLyricMore = false
        onModalDismissActionChange(null)
        onModalVisibleChange(false)
    }

    fun openLyricMore() {
        showLyricMore = true
        onModalDismissActionChange(::closeLyricMore)
        onModalVisibleChange(true)
    }

    DisposableEffect(Unit) {
        onDispose {
            onModalDismissActionChange(null)
            onModalVisibleChange(false)
        }
    }
    DisposableEffect(showBarSpectrum, interactionEnabled) {
        LyricPageSpectrumState.active = showBarSpectrum && interactionEnabled
        onDispose {
            LyricPageSpectrumState.active = false
        }
    }

    val lyricContentBackdrop = rememberLayerBackdrop()
    val inheritedBackdrop = LocalAppBackdrop.current
    val popupBackdrop = if (inheritedBackdrop != null) {
        rememberCombinedBackdrop(inheritedBackdrop, lyricContentBackdrop)
    } else {
        lyricContentBackdrop
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            // Stable LYRIC owns the whole scene, including empty areas. When this page is merely
            // retained behind PLAYER (or participating in the parent-owned scene transition), do
            // not expose a full-screen hidden pointer target.
            .then(if (interactionEnabled) Modifier.pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    var pointerPressed = true
                    while (pointerPressed) {
                        val event = awaitPointerEvent(PointerEventPass.Final)
                        pointerPressed = event.changes.any { it.pressed }
                    }
                }
            } else Modifier)
    ) {
        if (renderBackdrop) {
            StandardPlayerBackdrop(
                coverPath = coverPath,
                accent = accent,
                artworkTransitionState = artworkTransitionState,
            )
        }

        val spectrumSolidBgAlpha by androidx.compose.animation.core.animateFloatAsState(
            targetValue = if (showBarSpectrum && audioMotionSolidBgEnabled) 1f else 0f,
            animationSpec = androidx.compose.animation.core.tween(220),
            label = "lyric-spectrum-solid-bg",
        )
        if (spectrumSolidBgAlpha > 0.001f) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = spectrumSolidBgAlpha * contentAlpha.coerceIn(0f, 1f) }
                    .background(Color((audioMotionSolidBgColorArgb or 0xFF000000L).toInt()))
            )
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .rawStableStatusBarsPadding()
                .onGloballyPositioned { coords ->
                    containerSizePx = coords.size
                    val rootBounds = coords.boundsInRoot()
                    containerRootOrigin = Offset(rootBounds.left, rootBounds.top)
                }
                .graphicsLayer { alpha = contentAlpha.coerceIn(0f, 1f) }
                .layerBackdrop(lyricContentBackdrop)
        ) {
            val fixedTopPadding = when (lyricTopLayoutStyle) {
                LyricTopLayoutStyle.Current -> 96.dp
                LyricTopLayoutStyle.TitleOnly -> 64.dp
                LyricTopLayoutStyle.ScrollWithLyrics -> 8.dp
            }
            // The fixed header and lyric viewport share this parent, so the measured header height
            // is already in the lyric viewport's local pixel coordinates. Fall back to the layout
            // padding only during the first unmeasured frame.
            val fixedTopMaskStartPx = fixedTopRegionHeightPx
                .takeIf { it > 1f }
                ?: (fixedTopPadding.value * densityValue)
            val scrollingHeaderContent: (@Composable () -> Unit)? =
                if (lyricTopLayoutStyle == LyricTopLayoutStyle.ScrollWithLyrics) {
                    {
                        LyricHeader(
                            currentSong = currentSong,
                            coverPath = coverPath,
                            primaryColor = headerTextColor,
                            secondaryColor = headerTextColor.copy(
                                alpha = if (staticForeground || dark) 0.86f else 0.70f,
                            ),
                            moreIconRes = moreIconRes,
                            onMore = { if (interactionEnabled) openLyricMore() },
                            onMoreBoundsChanged = { lyricMoreAnchorBounds = it },
                            showBarSpectrum = showBarSpectrum,
                            onToggleBarSpectrum = {
                                if (interactionEnabled) {
                                    showBarSpectrum = !showBarSpectrum
                                }
                            },
                            onOpenSpectrumSettings = {
                                if (interactionEnabled) {
                                    showSpectrumSettings = true
                                }
                            },
                            vinylProgress = vinylProgress,
                            showCover = showHeaderCover && !lyricMoreOverlayMounted && vinylProgress <= 0.02f,
                            onCoverClick = {
                                if (interactionEnabled) {
                                    vinylMode = !vinylMode
                                }
                            },
                            coverGestureModifier = headerSwipeModifier,
                            onCoverBoundsChanged = { scrollingHeaderCoverRect = it },
                            modifier = Modifier.padding(horizontal = 18.dp, vertical = 4.dp)
                        )
                    }
                } else {
                    null
                }

            val isWideVinylHost = containerSizePx.width > containerSizePx.height
            // 仅在歌词模式下给右侧黑胶转盘让位；频谱全屏界面调出封面时不缩小频谱区域
            val contentVinylEndPadding = if (isWideVinylHost && containerSizePx.width > 0) {
                with(LocalDensity.current) {
                    (containerSizePx.width * 0.44f * vinylProgress).toDp()
                }
            } else {
                0.dp
            }
            androidx.compose.animation.AnimatedContent(
                targetState = showBarSpectrum,
                transitionSpec = {
                    androidx.compose.animation.fadeIn(
                        androidx.compose.animation.core.tween(220)
                    ) togetherWith androidx.compose.animation.fadeOut(
                        androidx.compose.animation.core.tween(180)
                    )
                },
                label = "lyric-page-spectrum-toggle",
                modifier = Modifier.fillMaxSize(),
            ) { spectrumMode ->
                if (spectrumMode) {
                    val spectrumCoverKey = remember(currentSong, coverPath) {
                        currentSong?.resolvePlaybackArtworkKey(coverPath) ?: coverPath
                    }
                    val brightestColor = rememberBrightestCoverColor(spectrumCoverKey)
                    val spectrumTopPadding = if (lyricTopLayoutStyle == LyricTopLayoutStyle.TitleOnly) 66.dp else 90.dp
                    if (spectrumStyle == 1) {
                        FullScreenAuroraWaveSpectrumView(
                            audioSpectrum = audioSpectrum,
                            audioSpectrumState = audioSpectrumState,
                            isPlaying = isPlaying,
                            brightColor = brightestColor,
                            accentColor = accent,
                            followCoverColor = spectrumWaveColorMode == 1,
                            topPadding = spectrumTopPadding,
                            targetFps = spectrumTargetFps,
                            vinylProgress = 0f,
                            resetTrigger = currentSong?.path,
                            onDoubleTap = { if (interactionEnabled) onPlayPause() },
                            onLongPress = { if (interactionEnabled) spectrumCleanScreen = !spectrumCleanScreen },
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else {
                        FullScreenAudioMotionSpectrumView(
                            audioSpectrum = audioSpectrum,
                            audioSpectrumState = audioSpectrumState,
                            isPlaying = isPlaying,
                            brightColor = brightestColor,
                            accentColor = accent,
                            topPadding = spectrumTopPadding,
                            drawMode = audioMotionMode,
                            barColorMode = audioMotionBarColorMode,
                            sensitivity = audioMotionSensitivity,
                            gradient = audioMotionGradient,
                            minFreqHz = audioMotionMinFreq,
                            maxFreqHz = audioMotionMaxFreq,
                            frequencyScale = audioMotionFrequencyScale,
                            linearAmplitude = audioMotionLinearAmplitude,
                            fftSize = audioMotionFftSize,
                            ledBars = audioMotionLedBars,
                            roundBars = audioMotionRoundBars,
                            barWidthDp = spectrumBarWidthDp,
                            showPeakCaps = spectrumShowPeakCaps,
                            showReflection = spectrumShowReflection,
                            showScaleX = audioMotionShowScaleX,
                            showScaleY = audioMotionShowScaleY,
                            mirrorMode = audioMotionMirrorMode,
                            smoothing = audioMotionSmoothing,
                            targetFps = spectrumTargetFps,
                            vinylProgress = 0f,
                            resetTrigger = currentSong?.path,
                            onDoubleTap = { if (interactionEnabled) onPlayPause() },
                            onLongPress = { if (interactionEnabled) spectrumCleanScreen = !spectrumCleanScreen },
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                } else {
                    ComposeLyricView(
                        song = song,
                        positionMs = positionMs,
                        isPlaying = isPlaying,
                        displayTranslation = displayTranslation,
                        displayRoma = displayRoma,
                        textColor = lyricTextColor,
                        dimColor = resolvedLyricColor.dim,
                        secondaryColor = resolvedLyricColor.secondary,
                        rainbowText = resolvedLyricColor.rainbow,
                        fontSizeSp = lyricFontSizeSp,
                        lineHorizontalPadding = 18.dp,
                        textPosition = if (vinylMode) LyricTextPosition.Center else lyricTextPosition,
                        blurEnabled = lyricBlurEnabled,
                        relativeLineProgressEnabled = relativeLineProgressEnabled,
                        highlightAll = lyricHighlightAllEnabled,
                        karaokeGlowEnabled = karaokeGlowEnabled,
                        karaokeLiftEnabled = karaokeLiftEnabled,
                        topPadding = fixedTopPadding,
                        bottomPadding = lyricBottomPaddingDp.dp,
                        scrollingHeader = scrollingHeaderContent,
                        scrollingHeaderSpacing = 18.dp,
                        onScrollingHeaderVisibilityChanged = { visible ->
                            if (lyricTopLayoutStyle == LyricTopLayoutStyle.ScrollWithLyrics) {
                                onHeaderCoverVisibilityChange(visible)
                            }
                        },
                        onScrollingHeaderViewportChanged = { state ->
                            if (lyricTopLayoutStyle == LyricTopLayoutStyle.ScrollWithLyrics) {
                                scrollingHeaderViewport = state
                            }
                        },
                        onLineClick = onSeek,
                        onDoubleTap = onPlayPause,
                        interactionEnabled = interactionEnabled,
                        onSwipeRight = onBack,
                        swipeRightGestureEnabled = interactionEnabled && !parentOwnsHorizontalSwipe,
                        onSwipeRightStart = if (interactiveHorizontalSwipe && !parentOwnsHorizontalSwipe) {
                            {
                                latestPublishArtworkSnapshot()
                                latestSwipeDownStart()
                            }
                        } else null,
                        onSwipeRightProgress = if (interactiveHorizontalSwipe && !parentOwnsHorizontalSwipe) {
                            { ratio -> latestSwipeDownProgress(ratio) }
                        } else null,
                        onSwipeRightEnd = if (interactiveHorizontalSwipe && !parentOwnsHorizontalSwipe) {
                            { commit, velocity -> latestSwipeDownEnd(commit, velocity) }
                        } else null,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(end = contentVinylEndPadding)
                            .lyricAmViewportEdgeMask(
                                // Fade the whole lyrics viewport from its physical top edge. RawS Music
                                // additionally supports fixed headers; keep those pixels fully punched out
                                // before starting the same 7%-of-viewport top feather.
                                headerBottomPx = if (
                                    lyricTopLayoutStyle == LyricTopLayoutStyle.ScrollWithLyrics
                                ) 0f else fixedTopMaskStartPx,
                                holdBelowHeader = if (
                                    lyricTopLayoutStyle == LyricTopLayoutStyle.ScrollWithLyrics
                                ) 0.dp else 8.dp,
                            )
                    )
                }
            }

            val activeSpectrumLyric = remember(song, positionMs, displayTranslation, showBarSpectrum, spectrumShowLyrics) {
                if (!showBarSpectrum || !spectrumShowLyrics) {
                    null
                } else {
                    resolveActiveSpectrumLyric(
                        song = song,
                        positionMs = positionMs,
                        displayTranslation = displayTranslation,
                    )
                }
            }
            val cleanActive = showBarSpectrum && spectrumCleanScreen
            val hideSongInfo = cleanActive && cleanHideSongInfo
            val hideLyrics = cleanActive && cleanHideLyrics
            val hideControls = cleanActive && cleanHideControls
            val showHeaderInlineLyric = showBarSpectrum && spectrumShowLyrics && !hideLyrics && containerSizePx.width >= with(LocalDensity.current) { 520.dp.toPx() }
            val showPortraitSubHeaderLyric = showBarSpectrum && spectrumShowLyrics && !hideLyrics && containerSizePx.width > 0 && !showHeaderInlineLyric

            when (lyricTopLayoutStyle) {
                LyricTopLayoutStyle.Current -> {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .onSizeChanged { fixedTopRegionHeightPx = it.height.toFloat() }
                    ) {
                        LyricHeader(
                            currentSong = currentSong,
                            coverPath = coverPath,
                            primaryColor = headerTextColor,
                            secondaryColor = headerTextColor.copy(
                                alpha = if (staticForeground || dark) 0.86f else 0.70f,
                            ),
                            moreIconRes = moreIconRes,
                            onMore = { if (interactionEnabled) openLyricMore() },
                            onMoreBoundsChanged = { lyricMoreAnchorBounds = it },
                            showBarSpectrum = showBarSpectrum,
                            onToggleBarSpectrum = {
                                if (interactionEnabled) {
                                    showBarSpectrum = !showBarSpectrum
                                }
                            },
                            onOpenSpectrumSettings = {
                                if (interactionEnabled) {
                                    showSpectrumSettings = true
                                }
                            },
                            headerInlineLyric = if (showHeaderInlineLyric) activeSpectrumLyric else null,
                            showHeaderInlineLyricSlot = showHeaderInlineLyric,
                            hideSongInfo = hideSongInfo,
                            hideControls = hideControls,
                            vinylProgress = vinylProgress,
                            showCover = showHeaderCover && !lyricMoreOverlayMounted && vinylProgress <= 0.02f && !hideSongInfo,
                            onCoverClick = {
                                if (interactionEnabled && !hideSongInfo) {
                                    vinylMode = !vinylMode
                                }
                            },
                            coverGestureModifier = headerSwipeModifier,
                            onCoverBoundsChanged = { fixedHeaderCoverRect = it },
                            modifier = Modifier.padding(start = 18.dp, top = 8.dp, end = 18.dp)
                        )
                    }
                }
                LyricTopLayoutStyle.TitleOnly -> {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .onSizeChanged { fixedTopRegionHeightPx = it.height.toFloat() }
                    ) {
                        LyricTitleOnlyHeader(
                            currentSong = currentSong,
                            primaryColor = headerTextColor,
                            secondaryColor = headerTextColor.copy(
                                alpha = if (staticForeground || dark) 0.86f else 0.70f,
                            ),
                            moreIconRes = moreIconRes,
                            onMore = { if (interactionEnabled) openLyricMore() },
                            onMoreBoundsChanged = { lyricMoreAnchorBounds = it },
                            showBarSpectrum = showBarSpectrum,
                            onToggleBarSpectrum = {
                                if (interactionEnabled) showBarSpectrum = !showBarSpectrum
                            },
                            onOpenSpectrumSettings = {
                                if (interactionEnabled) showSpectrumSettings = true
                            },
                            headerInlineLyric = if (showHeaderInlineLyric) activeSpectrumLyric else null,
                            showHeaderInlineLyricSlot = showHeaderInlineLyric,
                            hideSongInfo = hideSongInfo,
                            hideControls = hideControls,
                            modifier = headerSwipeModifier
                                .padding(start = 18.dp, top = 4.dp, end = 18.dp)
                        )
                    }
                }
                LyricTopLayoutStyle.ScrollWithLyrics -> {
                    if (showBarSpectrum) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .onSizeChanged { fixedTopRegionHeightPx = it.height.toFloat() }
                        ) {
                            LyricHeader(
                                currentSong = currentSong,
                                coverPath = coverPath,
                                primaryColor = headerTextColor,
                                secondaryColor = headerTextColor.copy(
                                    alpha = if (staticForeground || dark) 0.86f else 0.70f,
                                ),
                                moreIconRes = moreIconRes,
                                onMore = { if (interactionEnabled) openLyricMore() },
                                onMoreBoundsChanged = { lyricMoreAnchorBounds = it },
                                showBarSpectrum = showBarSpectrum,
                                onToggleBarSpectrum = {
                                    if (interactionEnabled) {
                                        showBarSpectrum = !showBarSpectrum
                                    }
                                },
                                onOpenSpectrumSettings = {
                                    if (interactionEnabled) {
                                        showSpectrumSettings = true
                                    }
                                },
                                headerInlineLyric = if (showHeaderInlineLyric) activeSpectrumLyric else null,
                                showHeaderInlineLyricSlot = showHeaderInlineLyric,
                                hideSongInfo = hideSongInfo,
                                hideControls = hideControls,
                                vinylProgress = vinylProgress,
                                showCover = showHeaderCover && !lyricMoreOverlayMounted && vinylProgress <= 0.02f && !hideSongInfo,
                                onCoverClick = {
                                    if (interactionEnabled && !hideSongInfo) {
                                        vinylMode = !vinylMode
                                    }
                                },
                                coverGestureModifier = headerSwipeModifier,
                                onCoverBoundsChanged = { fixedHeaderCoverRect = it },
                                modifier = Modifier.padding(start = 18.dp, top = 8.dp, end = 18.dp)
                            )
                        }
                    }
                }
            }

            // 竖屏窄屏频谱模式下，顶栏放不下中间横向歌词时自动在顶栏下方展示横向切换歌词条
            if (showPortraitSubHeaderLyric && activeSpectrumLyric != null) {
                SpectrumHeaderHorizontalLyricBar(
                    lyric = activeSpectrumLyric,
                    primaryColor = headerTextColor,
                    secondaryColor = headerTextColor.copy(
                        alpha = if (staticForeground || dark) 0.82f else 0.68f,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(
                            start = 24.dp,
                            end = 24.dp,
                            top = if (lyricTopLayoutStyle == LyricTopLayoutStyle.TitleOnly) 68.dp else 92.dp,
                        ),
                )
            }

            // 黑胶旋转浮层：封面从左上角丝滑飞移至右侧红圈位置并从方形变为正圆，伴随 heijiao.png 同步旋转
            if (vinylProgress > 0.001f && containerSizePx.width > 0 && containerSizePx.height > 0) {
                val measuredSourceRect = when (lyricTopLayoutStyle) {
                    LyricTopLayoutStyle.ScrollWithLyrics -> scrollingHeaderCoverRect ?: fixedHeaderCoverRect
                    else -> fixedHeaderCoverRect
                }
                val totalDurationMs = (currentSong?.duration?.takeIf { it > 0L }
                    ?: song?.duration?.takeIf { it > 0L }
                    ?: 210_000L)
                LyricVinylDiscOverlay(
                    coverPath = coverPath,
                    title = currentSong?.displayName.orEmpty(),
                    positionMs = positionMs,
                    totalDurationMs = totalDurationMs,
                    isPlaying = isPlaying,
                    vinylProgress = vinylProgress,
                    spectrumMode = showBarSpectrum,
                    coverAlpha = if (showBarSpectrum) vinylCoverAlpha else 1f,
                    coverScale = vinylCoverScale,
                    containerSizePx = containerSizePx,
                    containerRootOrigin = containerRootOrigin,
                    sourceCoverRectInRoot = measuredSourceRect,
                    onToggleVinyl = {
                        if (interactionEnabled) vinylMode = false
                    },
                )
            }
        }

        CompositionLocalProvider(LocalAppBackdrop provides popupBackdrop) {
        LyricMoreOverlayDialog(
            show = showLyricMore,
            anchorBounds = lyricMoreAnchorBounds,
            onDismissRequest = ::closeLyricMore,
            onReopenRequest = ::openLyricMore,
            currentSong = currentSong,
            coverPath = coverPath,
            displayTranslation = displayTranslation,
            displayRoma = displayRoma,
            blurEnabled = lyricBlurEnabled,
            relativeLineProgressEnabled = relativeLineProgressEnabled,
            highlightAllEnabled = lyricHighlightAllEnabled,
            fontSizeSp = lyricFontSizeSp,
            textPosition = lyricTextPosition,
            artworkTransitionState = artworkTransitionState,
            audioVisualizerEnabled = audioVisualizerEnabled,
            onAudioVisualizerEnabledChange = onAudioVisualizerEnabledChange,
            sourceArtworkBounds = (fixedHeaderCoverRect ?: scrollingHeaderCoverRect)
                ?.takeIf { it.isUsable }
                ?.toComposeRect(),
            onMountedChange = { lyricMoreOverlayMounted = it },
            onTranslationToggle = onTranslationToggle,
            onRomaToggle = onRomaToggle,
            onBlurEnabledChange = { enabled ->
                lyricBlurEnabled = enabled
                AppPreferences.UI.lyricBlurEnabled = enabled
                InlinePlayerLyricSettings.changed()
            },
            onRelativeLineProgressEnabledChange = { enabled ->
                relativeLineProgressEnabled = enabled
                AppPreferences.UI.lyricRelativeLineProgressEnabled = enabled
                InlinePlayerLyricSettings.changed()
            },
            onHighlightAllEnabledChange = { enabled ->
                lyricHighlightAllEnabled = enabled
                AppPreferences.UI.lyricHighlightAllEnabled = enabled
                InlinePlayerLyricSettings.changed()
            },
            onFontSizeChange = { size ->
                lyricFontSizeSp = size
                AppPreferences.UI.lyricFontSizeSp = size
            },
            onTextPositionChange = { position ->
                lyricTextPosition = position
                AppPreferences.UI.lyricTextPosition = position.value
                InlinePlayerLyricSettings.changed()
            },
            onModifyAlbumArt = {
                closeLyricMore()
                onModifyAlbumArt()
            },
            onSearchLyrico = {
                closeLyricMore()
                actionScope.launch {
                    delay(160L)
                    onSearchLyrico()
                }
            },
            onOpenInLyrico = {
                closeLyricMore()
                actionScope.launch {
                    delay(160L)
                    onOpenInLyrico()
                }
            },
            onAiTimingPreview = {
                closeLyricMore()
                actionScope.launch {
                    delay(160L)
                    onAiTimingPreview()
                }
            },
            onOpenExternalTimingEditor = { target ->
                closeLyricMore()
                actionScope.launch {
                    delay(160L)
                    onOpenExternalTimingEditor(target)
                }
            },
            onLyricVideo = {
                closeLyricMore()
                actionScope.launch {
                    delay(160L)
                    lyricShareMode = LyricShareMode.VIDEO
                }
            },
            onLyricPoster = {
                closeLyricMore()
                actionScope.launch {
                    delay(160L)
                    lyricShareMode = LyricShareMode.POSTER
                }
            },
        )
        }

        LyricShareDialog(
            mode = lyricShareMode,
            currentSong = currentSong,
            lyricSong = song,
            coverKey = coverPath,
            displayTranslation = displayTranslation,
            displayRoma = displayRoma,
            onDismiss = { lyricShareMode = null },
        )

        LyricSpectrumSettingsDialog(
            show = showSpectrumSettings,
            spectrumStyle = spectrumStyle,
            waveColorMode = spectrumWaveColorMode,
            audioMotionMode = audioMotionMode,
            audioMotionBarColorMode = audioMotionBarColorMode,
            audioMotionSensitivity = audioMotionSensitivity,
            audioMotionGradient = audioMotionGradient,
            audioMotionLedBars = audioMotionLedBars,
            audioMotionRoundBars = audioMotionRoundBars,
            audioMotionMirrorMode = audioMotionMirrorMode,
            audioMotionSmoothing = audioMotionSmoothing,
            audioMotionSyncOffsetMs = audioMotionSyncOffsetMs,
            audioMotionMinFreq = audioMotionMinFreq,
            audioMotionMaxFreq = audioMotionMaxFreq,
            audioMotionFrequencyScale = audioMotionFrequencyScale,
            audioMotionLinearAmplitude = audioMotionLinearAmplitude,
            audioMotionFftSize = audioMotionFftSize,
            audioMotionShowScaleX = audioMotionShowScaleX,
            audioMotionShowScaleY = audioMotionShowScaleY,
            audioMotionSolidBgEnabled = audioMotionSolidBgEnabled,
            audioMotionSolidBgColorArgb = audioMotionSolidBgColorArgb,
            targetFps = spectrumTargetFps,
            barWidthDp = spectrumBarWidthDp,
            showPeakCaps = spectrumShowPeakCaps,
            showReflection = spectrumShowReflection,
            vinylCoverAlpha = vinylCoverAlpha,
            vinylCoverScale = vinylCoverScale,
            showLyrics = spectrumShowLyrics,
            cleanHideSongInfo = cleanHideSongInfo,
            cleanHideLyrics = cleanHideLyrics,
            cleanHideControls = cleanHideControls,
            onSpectrumStyleChange = { style ->
                val clamped = style.coerceIn(0, 1)
                spectrumStyle = clamped
                AppPreferences.UI.lyricSpectrumStyle = clamped
            },
            onWaveColorModeChange = { mode ->
                val clamped = mode.coerceIn(0, 1)
                spectrumWaveColorMode = clamped
                AppPreferences.UI.lyricSpectrumWaveColorMode = clamped
            },
            onAudioMotionModeChange = { mode ->
                audioMotionMode = mode
                AppPreferences.UI.AudioMotion.mode = mode.value
            },
            onAudioMotionBarColorModeChange = { colorMode ->
                audioMotionBarColorMode = colorMode
                AppPreferences.UI.AudioMotion.barColorMode = colorMode.value
            },
            onAudioMotionSensitivityChange = { sens ->
                audioMotionSensitivity = sens
                AppPreferences.UI.AudioMotion.sensitivity = sens.value
            },
            onAudioMotionGradientChange = { gradient ->
                audioMotionGradient = gradient
                AppPreferences.UI.AudioMotion.gradient = gradient.id
            },
            onAudioMotionLedBarsChange = { enabled ->
                audioMotionLedBars = enabled
                AppPreferences.UI.AudioMotion.ledBars = enabled
                if (enabled && audioMotionRoundBars) {
                    audioMotionRoundBars = false
                    AppPreferences.UI.AudioMotion.roundBars = false
                }
            },
            onAudioMotionRoundBarsChange = { enabled ->
                audioMotionRoundBars = enabled
                AppPreferences.UI.AudioMotion.roundBars = enabled
                if (enabled && audioMotionLedBars) {
                    audioMotionLedBars = false
                    AppPreferences.UI.AudioMotion.ledBars = false
                }
            },
            onAudioMotionMirrorModeChange = { mode ->
                val clamped = mode.coerceIn(-1, 1)
                audioMotionMirrorMode = clamped
                AppPreferences.UI.AudioMotion.mirrorMode = clamped
            },
            onAudioMotionSmoothingChange = { value ->
                val clamped = value.coerceIn(0.0f, 0.95f)
                audioMotionSmoothing = clamped
                AppPreferences.UI.AudioMotion.smoothing = clamped
            },
            onAudioMotionSyncOffsetMsChange = { value ->
                val clamped = value.coerceIn(0, 800)
                audioMotionSyncOffsetMs = clamped
                AppPreferences.UI.AudioMotion.syncOffsetMs = clamped
            },
            onAudioMotionMinFreqChange = { minFreq ->
                audioMotionMinFreq = minFreq
                AppPreferences.UI.AudioMotion.minFreq = minFreq
                if (audioMotionMaxFreq <= minFreq) {
                    val nextMax = AUDIOMOTION_MAX_FREQ_OPTIONS.firstOrNull { it > minFreq } ?: 22000
                    audioMotionMaxFreq = nextMax
                    AppPreferences.UI.AudioMotion.maxFreq = nextMax
                }
            },
            onAudioMotionMaxFreqChange = { maxFreq ->
                val validMax = if (maxFreq <= audioMotionMinFreq) {
                    AUDIOMOTION_MAX_FREQ_OPTIONS.firstOrNull { it > audioMotionMinFreq } ?: 22000
                } else {
                    maxFreq
                }
                audioMotionMaxFreq = validMax
                AppPreferences.UI.AudioMotion.maxFreq = validMax
            },
            onAudioMotionFrequencyScaleChange = { scale ->
                audioMotionFrequencyScale = scale
                AppPreferences.UI.AudioMotion.frequencyScale = scale.value
            },
            onAudioMotionLinearAmplitudeChange = { linear ->
                audioMotionLinearAmplitude = linear
                AppPreferences.UI.AudioMotion.linearAmplitude = linear
            },
            onAudioMotionFftSizeChange = { size ->
                audioMotionFftSize = size
                AppPreferences.UI.AudioMotion.fftSize = size
            },
            onAudioMotionShowScaleXChange = { enabled ->
                audioMotionShowScaleX = enabled
                AppPreferences.UI.AudioMotion.showScaleX = enabled
            },
            onAudioMotionShowScaleYChange = { enabled ->
                audioMotionShowScaleY = enabled
                AppPreferences.UI.AudioMotion.showScaleY = enabled
            },
            onAudioMotionSolidBgEnabledChange = { enabled ->
                audioMotionSolidBgEnabled = enabled
                AppPreferences.UI.AudioMotion.solidBgEnabled = enabled
            },
            onAudioMotionSolidBgColorChange = { argb ->
                val opaque = argb or 0xFF000000L
                audioMotionSolidBgColorArgb = opaque
                AppPreferences.UI.AudioMotion.solidBgColorArgb = opaque
            },
            onBarWidthChange = { newWidth ->
                val clamped = newWidth.coerceIn(3f, 16f)
                spectrumBarWidthDp = clamped
                AppPreferences.UI.lyricSpectrumBarWidthDp = clamped
            },
            onShowPeakCapsChange = { enabled ->
                spectrumShowPeakCaps = enabled
                AppPreferences.UI.lyricSpectrumShowPeakCaps = enabled
                AppPreferences.UI.AudioMotion.showPeaks = enabled
            },
            onShowReflectionChange = { enabled ->
                spectrumShowReflection = enabled
                AppPreferences.UI.lyricSpectrumShowReflection = enabled
                AppPreferences.UI.AudioMotion.reflexEnabled = enabled
            },
            onVinylCoverAlphaChange = { alpha ->
                val clamped = alpha.coerceIn(0.15f, 1.0f)
                vinylCoverAlpha = clamped
                AppPreferences.UI.lyricVinylCoverAlpha = clamped
            },
            onVinylCoverScaleChange = { scale ->
                val clamped = scale.coerceIn(0.73f, 1.0f)
                vinylCoverScale = clamped
                AppPreferences.UI.lyricVinylCoverScale = clamped
            },
            onShowLyricsChange = { enabled ->
                spectrumShowLyrics = enabled
                AppPreferences.UI.lyricSpectrumShowLyrics = enabled
            },
            onTargetFpsChange = { fps ->
                val sanitized = if (fps in setOf(0, 30, 60, 120)) fps else 0
                spectrumTargetFps = sanitized
                AppPreferences.UI.AudioMotion.targetFps = sanitized
            },
            onCleanHideSongInfoChange = { enabled ->
                cleanHideSongInfo = enabled
                AppPreferences.UI.AudioMotion.cleanHideSongInfo = enabled
            },
            onCleanHideLyricsChange = { enabled ->
                cleanHideLyrics = enabled
                AppPreferences.UI.AudioMotion.cleanHideLyrics = enabled
            },
            onCleanHideControlsChange = { enabled ->
                cleanHideControls = enabled
                AppPreferences.UI.AudioMotion.cleanHideControls = enabled
            },
            onResetDefaults = {
                spectrumStyle = 0
                spectrumWaveColorMode = 0
                audioMotionMode = AudioMotionDrawMode.Bars
                audioMotionBarColorMode = AudioMotionBarColorMode.Gradient
                audioMotionSensitivity = AudioMotionSensitivity.Medium
                audioMotionGradient = AudioMotionGradient.Prism
                audioMotionLedBars = false
                audioMotionRoundBars = false
                audioMotionMirrorMode = 0
                audioMotionSmoothing = 0.70f
                audioMotionSyncOffsetMs = 300
                audioMotionMinFreq = 20
                audioMotionMaxFreq = 20000
                audioMotionFrequencyScale = AudioMotionFrequencyScale.Log
                audioMotionLinearAmplitude = true
                audioMotionFftSize = 4096
                audioMotionShowScaleX = true
                audioMotionShowScaleY = true
                audioMotionSolidBgEnabled = false
                audioMotionSolidBgColorArgb = 0xFF000000L
                spectrumTargetFps = 0
                spectrumBarWidthDp = 7.5f
                spectrumShowPeakCaps = true
                spectrumShowReflection = true
                vinylCoverAlpha = 1.0f
                vinylCoverScale = 0.73f
                spectrumShowLyrics = true
                cleanHideSongInfo = true
                cleanHideLyrics = true
                cleanHideControls = true
                AppPreferences.UI.lyricSpectrumStyle = 0
                AppPreferences.UI.lyricSpectrumWaveColorMode = 0
                AppPreferences.UI.AudioMotion.mode = AudioMotionDrawMode.Bars.value
                AppPreferences.UI.AudioMotion.barColorMode = AudioMotionBarColorMode.Gradient.value
                AppPreferences.UI.AudioMotion.sensitivity = AudioMotionSensitivity.Medium.value
                AppPreferences.UI.AudioMotion.gradient = AudioMotionGradient.Prism.id
                AppPreferences.UI.AudioMotion.ledBars = false
                AppPreferences.UI.AudioMotion.roundBars = false
                AppPreferences.UI.AudioMotion.mirrorMode = 0
                AppPreferences.UI.AudioMotion.smoothing = 0.70f
                AppPreferences.UI.AudioMotion.syncOffsetMs = 300
                AppPreferences.UI.AudioMotion.minFreq = 20
                AppPreferences.UI.AudioMotion.maxFreq = 20000
                AppPreferences.UI.AudioMotion.frequencyScale = AudioMotionFrequencyScale.Log.value
                AppPreferences.UI.AudioMotion.linearAmplitude = true
                AppPreferences.UI.AudioMotion.fftSize = 4096
                AppPreferences.UI.AudioMotion.showScaleX = true
                AppPreferences.UI.AudioMotion.showScaleY = true
                AppPreferences.UI.AudioMotion.solidBgEnabled = false
                AppPreferences.UI.AudioMotion.solidBgColorArgb = 0xFF000000L
                AppPreferences.UI.AudioMotion.targetFps = 0
                AppPreferences.UI.AudioMotion.showPeaks = true
                AppPreferences.UI.AudioMotion.reflexEnabled = true
                AppPreferences.UI.lyricSpectrumBarWidthDp = 7.5f
                AppPreferences.UI.lyricSpectrumShowPeakCaps = true
                AppPreferences.UI.lyricSpectrumShowReflection = true
                AppPreferences.UI.lyricVinylCoverAlpha = 1.0f
                AppPreferences.UI.lyricVinylCoverScale = 0.73f
                AppPreferences.UI.lyricSpectrumShowLyrics = true
                AppPreferences.UI.AudioMotion.cleanHideSongInfo = true
                AppPreferences.UI.AudioMotion.cleanHideLyrics = true
                AppPreferences.UI.AudioMotion.cleanHideControls = true
            },
            onDismiss = { showSpectrumSettings = false },
        )
    }
}

@Composable
fun LyricMoreOverlayDialog(
    show: Boolean,
    anchorBounds: Rect?,
    onDismissRequest: () -> Unit,
    onReopenRequest: () -> Unit,
    currentSong: AudioFile?,
    coverPath: String?,
    displayTranslation: Boolean,
    displayRoma: Boolean,
    blurEnabled: Boolean,
    relativeLineProgressEnabled: Boolean = false,
    highlightAllEnabled: Boolean,
    fontSizeSp: Int,
    textPosition: LyricTextPosition,
    onTranslationToggle: () -> Unit,
    onRomaToggle: () -> Unit,
    onBlurEnabledChange: (Boolean) -> Unit,
    onRelativeLineProgressEnabledChange: (Boolean) -> Unit = {},
    onHighlightAllEnabledChange: (Boolean) -> Unit,
    onFontSizeChange: (Int) -> Unit,
    onTextPositionChange: (LyricTextPosition) -> Unit,
    artworkTransitionState: PlaybackArtworkTransitionState? = null,
    sourceArtworkBounds: Rect? = null,
    onMountedChange: (Boolean) -> Unit = {},
    progressStyleValue: Int? = null,
    onProgressStyleValueChange: ((Int) -> Unit)? = null,
    landscapeLockEnabled: Boolean? = null,
    onLandscapeLockEnabledChange: ((Boolean) -> Unit)? = null,
    onModifyAlbumArt: (() -> Unit)? = null,
    onSearchLyrico: (() -> Unit)? = null,
    onOpenInLyrico: (() -> Unit)? = null,
    onAiTimingPreview: (() -> Unit)? = null,
    onOpenExternalTimingEditor: ((LyricTimingEditorTarget) -> Unit)? = null,
    audioVisualizerEnabled: Boolean? = null,
    onAudioVisualizerEnabledChange: ((Boolean) -> Unit)? = null,
    onLyricVideo: (() -> Unit)? = null,
    onLyricPoster: (() -> Unit)? = null,
) {
    PlayerAnchoredGlassPopup(
        show = show,
        anchorBounds = anchorBounds,
        sourceArtworkBounds = sourceArtworkBounds,
        artwork = artworkTransitionState?.foregroundArtworkBitmap(),
        onDismiss = onDismissRequest,
        onReopen = onReopenRequest,
        fallbackTint = rememberCoverAccentColor(coverPath),
        onMountedChange = onMountedChange,
        sourceArtworkRadiusDp = 12f,
        targetArtworkRadiusDp = 12f,
        preferredHeight = LocalWindowInfo.current.containerDpSize.height * 0.69f,
        targetBottomFraction = 0.83f,
    ) { artworkAlpha, onArtworkBoundsChanged ->
        LyricMoreSheetContent(
            artwork = LyricMoreArtworkState(
                currentSong = currentSong,
                coverPath = coverPath,
                artworkTransitionState = artworkTransitionState,
                artworkAlpha = artworkAlpha,
                onArtworkBoundsChanged = onArtworkBoundsChanged,
            ),
            display = LyricMoreDisplayConfig(
                displayTranslation = displayTranslation,
                displayRoma = displayRoma,
                blurEnabled = blurEnabled,
                relativeLineProgressEnabled = relativeLineProgressEnabled,
                highlightAllEnabled = highlightAllEnabled,
                fontSizeSp = fontSizeSp,
                textPosition = textPosition,
                onTranslationToggle = onTranslationToggle,
                onRomaToggle = onRomaToggle,
                onBlurEnabledChange = onBlurEnabledChange,
                onRelativeLineProgressEnabledChange = onRelativeLineProgressEnabledChange,
                onHighlightAllEnabledChange = onHighlightAllEnabledChange,
                onFontSizeChange = onFontSizeChange,
                onTextPositionChange = onTextPositionChange,
                progressStyleValue = progressStyleValue,
                onProgressStyleValueChange = onProgressStyleValueChange,
                landscapeLockEnabled = landscapeLockEnabled,
                onLandscapeLockEnabledChange = onLandscapeLockEnabledChange,
                twoColumnAcrylicLayout = true,
            ),
            tools = LyricMoreToolsConfig(
                onModifyAlbumArt = onModifyAlbumArt,
                onSearchLyrico = onSearchLyrico,
                onOpenInLyrico = onOpenInLyrico,
                onAiTimingPreview = onAiTimingPreview,
                onOpenExternalTimingEditor = onOpenExternalTimingEditor,
                audioVisualizerEnabled = audioVisualizerEnabled,
                onAudioVisualizerEnabledChange = onAudioVisualizerEnabledChange,
                onLyricVideo = onLyricVideo,
                onLyricPoster = onLyricPoster,
            ),
            onDismissRequest = onDismissRequest,
        )
    }
}

@Composable
fun LyricMoreSheetContent(
    artwork: LyricMoreArtworkState,
    display: LyricMoreDisplayConfig,
    tools: LyricMoreToolsConfig,
    onDismissRequest: () -> Unit = {},
) {
    val currentSong = artwork.currentSong
    val onAddSongToPlaylist = artwork.onAddSongToPlaylist
    val coverPath = artwork.coverPath
    val artworkTransitionState = artwork.artworkTransitionState
    val artworkAlpha = artwork.artworkAlpha
    val onArtworkBoundsChanged = artwork.onArtworkBoundsChanged

    val displayTranslation = display.displayTranslation
    val displayRoma = display.displayRoma
    val blurEnabled = display.blurEnabled
    val relativeLineProgressEnabled = display.relativeLineProgressEnabled
    val highlightAllEnabled = display.highlightAllEnabled
    val fontSizeSp = display.fontSizeSp
    val textPosition = display.textPosition
    val progressStyleValue = display.progressStyleValue
    val landscapeLockEnabled = display.landscapeLockEnabled
    val twoColumnAcrylicLayout = display.twoColumnAcrylicLayout
    val embedded = display.embedded
    val fontSizeTitle = display.fontSizeTitle
    val onTranslationToggle = display.onTranslationToggle
    val onRomaToggle = display.onRomaToggle
    val onBlurEnabledChange = display.onBlurEnabledChange
    val onRelativeLineProgressEnabledChange = display.onRelativeLineProgressEnabledChange
    val onHighlightAllEnabledChange = display.onHighlightAllEnabledChange
    val onFontSizeChange = display.onFontSizeChange
    val onTextPositionChange = display.onTextPositionChange
    val onProgressStyleValueChange = display.onProgressStyleValueChange
    val onLandscapeLockEnabledChange = display.onLandscapeLockEnabledChange

    val onModifyAlbumArt = tools.onModifyAlbumArt
    val onSearchLyrico = tools.onSearchLyrico
    val onOpenInLyrico = tools.onOpenInLyrico
    val onAiTimingPreview = tools.onAiTimingPreview
    val onOpenExternalTimingEditor = tools.onOpenExternalTimingEditor
    val audioVisualizerEnabled = tools.audioVisualizerEnabled
    val onAudioVisualizerEnabledChange = tools.onAudioVisualizerEnabledChange
    val audioVisualizerStyleOverride = tools.audioVisualizerStyleOverride
    val onAudioVisualizerStyleChangeOverride = tools.onAudioVisualizerStyleChangeOverride
    val onLyricVideo = tools.onLyricVideo
    val onLyricPoster = tools.onLyricPoster
    val scheme = MiuixTheme.colorScheme
    val isDark = scheme.background.luminance() < 0.5f
    val sheetColor = if (isDark) scheme.background else scheme.surface
    val cardColor = if (isDark) {
        scheme.surfaceContainerHigh.copy(alpha = 0.76f)
    } else {
        Color.White.copy(alpha = 0.92f)
    }
    val fontSizeOptions = if (display.embedded) {
        listOf(8, 12, 16, 24, 28, 32, 36, 40)
    } else {
        listOf(24, 28, 32, 36, 40)
    }
    val fontEntry = DropdownEntry(
        items = fontSizeOptions.map { size ->
            DropdownItem(
                text = when (size) {
                    8 -> stringResource(R.string.lyric_font_size_micro)
                    12 -> stringResource(R.string.lyric_font_size_tiny)
                    16 -> stringResource(R.string.lyric_font_size_compact)
                    24 -> stringResource(R.string.lyric_font_size_small)
                    28 -> stringResource(R.string.lyric_font_size_standard)
                    32 -> stringResource(R.string.lyric_font_size_large)
                    36 -> stringResource(R.string.lyric_font_size_extra_large)
                    else -> stringResource(R.string.lyric_font_size_huge)
                },
                summary = "${size} sp",
                selected = size == fontSizeSp,
                onClick = { onFontSizeChange(size) }
            )
        }
    )
    val positionEntry = DropdownEntry(
        items = LyricTextPosition.entries.map { position ->
            DropdownItem(
                text = when (position) {
                    LyricTextPosition.Left -> stringResource(R.string.lyric_position_left)
                    LyricTextPosition.Center -> stringResource(R.string.lyric_position_center)
                    LyricTextPosition.Right -> stringResource(R.string.lyric_position_right)
                },
                selected = position == textPosition,
                onClick = { onTextPositionChange(position) }
            )
        }
    )
    val enabledEffects = buildList {
        if (displayTranslation) add(stringResource(R.string.lyric_more_effect_translation))
        if (displayRoma) add(stringResource(R.string.lyric_more_effect_romanization))
        if (highlightAllEnabled) add(stringResource(R.string.lyric_more_effect_highlight))
        if (blurEnabled) add(stringResource(R.string.lyric_more_effect_blur))
        if (relativeLineProgressEnabled) add(stringResource(R.string.lyric_more_relative_line_progress))
    }
    val effectsEntry = DropdownEntry(
        items = listOf(
            DropdownItem(
                text = stringResource(R.string.lyric_more_effect_translation),
                summary = stringResource(
                    if (displayTranslation) R.string.lyric_more_translation_on
                    else R.string.lyric_more_translation_off
                ),
                selected = displayTranslation,
                onClick = onTranslationToggle
            ),
            DropdownItem(
                text = stringResource(R.string.lyric_more_effect_romanization),
                summary = stringResource(
                    if (displayRoma) R.string.lyric_more_romanization_on
                    else R.string.lyric_more_romanization_off
                ),
                selected = displayRoma,
                onClick = onRomaToggle
            ),
            DropdownItem(
                text = stringResource(R.string.lyric_more_effect_highlight),
                summary = stringResource(
                    if (highlightAllEnabled) R.string.lyric_more_highlight_all_on
                    else R.string.lyric_more_highlight_all_off
                ),
                selected = highlightAllEnabled,
                onClick = { onHighlightAllEnabledChange(!highlightAllEnabled) }
            ),
            DropdownItem(
                text = stringResource(R.string.lyric_more_effect_blur),
                summary = stringResource(
                    if (blurEnabled) R.string.lyric_more_blur_on
                    else R.string.lyric_more_blur_off
                ),
                selected = blurEnabled,
                onClick = { onBlurEnabledChange(!blurEnabled) }
            ),
            DropdownItem(
                text = stringResource(R.string.lyric_more_relative_line_progress),
                summary = stringResource(R.string.lyric_more_relative_line_progress_summary),
                selected = relativeLineProgressEnabled,
                onClick = { onRelativeLineProgressEnabledChange(!relativeLineProgressEnabled) }
            )
        )
    )
    val visualizerStyle = audioVisualizerStyleOverride ?: LocalAudioVisualizerStyle.current
    val visualizerStyleChange =
        onAudioVisualizerStyleChangeOverride ?: LocalAudioVisualizerStyleChange.current
    val visualizerOffLabel = stringResource(R.string.player_more_visualizer_off)
    val visualizerEnabledChange = onAudioVisualizerEnabledChange
    val visualizerEntry = if (audioVisualizerEnabled != null && visualizerEnabledChange != null) {
        DropdownEntry(
            items = buildList {
                add(
                    DropdownItem(
                        text = visualizerOffLabel,
                        selected = !audioVisualizerEnabled,
                        onClick = { visualizerEnabledChange(false) },
                    )
                )
                AudioVisualizerStyle.entries.forEach { entryStyle ->
                    add(
                        DropdownItem(
                            text = stringResource(entryStyle.titleRes),
                            selected = audioVisualizerEnabled && visualizerStyle == entryStyle,
                            onClick = {
                                visualizerStyleChange(entryStyle)
                                if (!audioVisualizerEnabled) visualizerEnabledChange(true)
                            },
                        )
                    )
                }
            }
        )
    } else {
        null
    }
    val visualizerSummary = when {
        audioVisualizerEnabled != true -> visualizerOffLabel
        else -> stringResource(visualizerStyle.titleRes)
    }
    val externalTimingEntry = DropdownEntry(
        items = listOf(
            DropdownItem(
                text = stringResource(R.string.lyric_more_timing_lunabeat),
                summary = stringResource(R.string.lyric_more_timing_lunabeat_summary),
                onClick = {
                    onOpenExternalTimingEditor?.invoke(LyricTimingEditorTarget.LUNABEAT)
                }
            ),
            DropdownItem(
                text = stringResource(R.string.lyric_more_timing_halcyon),
                summary = stringResource(R.string.lyric_more_timing_halcyon_summary),
                onClick = {
                    onOpenExternalTimingEditor?.invoke(LyricTimingEditorTarget.HALCYON)
                }
            )
        )
    )

    val manualLyricActions = LocalManualLyricMatchActions.current

    if (twoColumnAcrylicLayout) {
        val acrylicShape = RoundedCornerShape(6.dp)
        val acrylicColor = if (isDark) {
            Color.White.copy(alpha = 0.10f)
        } else {
            Color.White.copy(alpha = 0.46f)
        }
        val classicLabel = stringResource(R.string.immersive_progress_style_classic)
        val waveformLabel = stringResource(R.string.immersive_progress_style_waveform)
        val secondsLabel = stringResource(R.string.immersive_progress_style_seconds)
        val musicSpineLabel = stringResource(R.string.immersive_progress_style_music_spine)
        val progressStyleChange = onProgressStyleValueChange
        val progressEntry = if (progressStyleValue != null && progressStyleChange != null) {
            DropdownEntry(
                items = listOf(
                    0 to classicLabel,
                    1 to waveformLabel,
                    2 to secondsLabel,
                    3 to musicSpineLabel,
                ).map { (value, label) ->
                    DropdownItem(
                        text = label,
                        selected = progressStyleValue == value,
                        onClick = { progressStyleChange(value) },
                    )
                },
            )
        } else {
            null
        }

        Column(
            modifier = Modifier
                .then(if (embedded) Modifier.fillMaxWidth() else Modifier.fillMaxSize())
                .padding(vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (!embedded) Row(verticalAlignment = Alignment.CenterVertically) {
                PlayerMoreArtworkThumbnail(
                    size = 68.dp,
                    cornerRadiusDp = 12f,
                    artwork = artworkTransitionState?.foregroundArtworkBitmap(),
                    coverPath = coverPath,
                    artworkAlpha = artworkAlpha,
                    onArtworkBoundsChanged = onArtworkBoundsChanged,
                )
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    SharedMarqueeText(
                        text = currentSong?.displayName ?: stringResource(R.string.player_no_song),
                        explicitBadge = com.rawsmusic.core.common.model.LocalLyricExplicit.isExplicit(currentSong),
                        color = scheme.onSurface,
                        fontSizeSp = 19f,
                        fontWeight = FontWeight.SemiBold,
                        edgeFeather = 8.dp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(26.dp),
                    )
                    SharedMarqueeText(
                        text = currentSong?.artist?.takeIf { it.isNotBlank() }
                            ?: stringResource(R.string.player_unknown_artist),
                        color = scheme.onSurfaceVariantSummary,
                        fontSizeSp = 14f,
                        edgeFeather = 6.dp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(22.dp),
                    )
                }
                PlayerMoreFavoriteButton(currentSong, onAddSongToPlaylist)
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .then(if (embedded) Modifier else Modifier.weight(1f).popupFrostedScroll(rememberScrollState())),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if ((landscapeLockEnabled != null && onLandscapeLockEnabledChange != null) ||
                    (progressEntry != null && progressStyleValue != null)
                ) Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(56.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    manualLyricActions?.let { actions ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(20.dp))
                        .background(cardColor)
                        .clickable(enabled = currentSong != null) {
                            val target = currentSong ?: return@clickable
                            onDismissRequest()
                            actions.onOpen(target)
                        }
                        .padding(horizontal = 18.dp, vertical = 16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Image(
                        painter = painterResource(R.drawable.ic_search),
                        contentDescription = null,
                        colorFilter = ColorFilter.tint(scheme.primary),
                        modifier = Modifier.size(24.dp)
                    )
                    Spacer(Modifier.width(14.dp))
                    Column {
                        Text(
                            text = stringResource(R.string.manual_lyric_menu_title),
                            color = scheme.onSurface,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            text = stringResource(R.string.manual_lyric_menu_summary),
                            color = scheme.onSurfaceVariantSummary,
                            fontSize = 13.sp
                        )
                    }
                }
            }

            val landscapeLockChange = onLandscapeLockEnabledChange
                    if (landscapeLockEnabled != null && landscapeLockChange != null) {
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .clip(acrylicShape)
                                .background(acrylicColor)
                                .padding(horizontal = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(R.string.player_landscape_lock_title),
                                    color = scheme.onSurface,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                )
                            }
                            Spacer(Modifier.width(8.dp))
                            Switch(
                                checked = landscapeLockEnabled,
                                onCheckedChange = landscapeLockChange,
                            )
                        }
                    } else {
                        Spacer(Modifier.weight(1f))
                    }

                    if (progressEntry != null && progressStyleValue != null) {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .clip(acrylicShape)
                                .background(acrylicColor),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            RawWindowDropdownPreference(
                                entry = progressEntry,
                                title = stringResource(R.string.landscape_progress_style),
                                summary = null,
                                showValue = true,
                                insideMargin = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                                maxHeight = 320.dp,
                                collapseOnSelection = true,
                            )
                        }
                    } else {
                        Spacer(Modifier.weight(1f))
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(56.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .clip(acrylicShape)
                            .background(acrylicColor),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        RawWindowDropdownPreference(
                            entry = effectsEntry,
                            title = stringResource(R.string.lyric_more_effects_title),
                            summary = null,
                            showValue = false,
                            insideMargin = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                            maxHeight = 420.dp,
                            collapseOnSelection = false,
                        )
                    }

                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .clip(acrylicShape)
                            .background(acrylicColor),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        RawWindowDropdownPreference(
                            entry = fontEntry,
                            title = fontSizeTitle ?: stringResource(R.string.lyric_font_size_title),
                            summary = null,
                            showValue = false,
                            insideMargin = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                            maxHeight = 360.dp,
                            collapseOnSelection = true,
                        )
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(56.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .clip(acrylicShape)
                            .background(acrylicColor),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        RawWindowDropdownPreference(
                            entry = positionEntry,
                            title = stringResource(R.string.lyric_position_title),
                            summary = null,
                            showValue = false,
                            insideMargin = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                            maxHeight = 300.dp,
                            collapseOnSelection = true,
                        )
                    }
                    if (visualizerEntry != null) {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .clip(acrylicShape)
                                .background(acrylicColor),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            RawWindowDropdownPreference(
                                entry = visualizerEntry,
                                title = stringResource(R.string.player_more_visualizer),
                                summary = null,
                                showValue = false,
                                insideMargin = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                                maxHeight = 420.dp,
                                collapseOnSelection = true,
                            )
                        }
                    } else {
                        Spacer(Modifier.weight(1f))
                    }
                }

                manualLyricActions?.let { actions ->
                    LyricMoreCompactAction(
                        iconRes = R.drawable.ic_search,
                        title = stringResource(R.string.manual_lyric_menu_title),
                        summary = stringResource(R.string.manual_lyric_menu_summary),
                        color = acrylicColor,
                        enabled = currentSong != null,
                        onClick = {
                            val target = currentSong ?: return@LyricMoreCompactAction
                            onDismissRequest()
                            actions.onOpen(target)
                        },
                    )
                }
                onModifyAlbumArt?.let { action ->
                    LyricMoreCompactAction(
                        iconRes = R.drawable.ic_edit,
                        title = stringResource(R.string.player_modify_artwork),
                        summary = stringResource(R.string.player_modify_artwork_summary),
                        color = acrylicColor,
                        onClick = action,
                    )
                }
                onOpenInLyrico?.let { action ->
                    LyricMoreCompactAction(
                        iconRes = R.drawable.ic_edit,
                        title = stringResource(R.string.lyric_more_lyrico_title),
                        summary = stringResource(R.string.lyric_more_lyrico_summary),
                        color = acrylicColor,
                        enabled = currentSong != null,
                        onClick = action,
                    )
                }
                onAiTimingPreview?.let { action ->
                    LyricMoreCompactAction(
                        iconRes = R.drawable.ic_equalizer_line,
                        title = stringResource(R.string.lyric_more_ai_timing_title),
                        summary = stringResource(R.string.lyric_more_ai_timing_summary),
                        color = acrylicColor,
                        enabled = currentSong != null,
                        onClick = action,
                    )
                }
                onLyricVideo?.let { action ->
                    LyricMoreCompactAction(
                        iconRes = R.drawable.ic_lyric_video,
                        title = stringResource(R.string.lyric_share_video_title),
                        summary = stringResource(R.string.lyric_share_video_summary),
                        color = acrylicColor,
                        enabled = currentSong != null,
                        onClick = action,
                    )
                }
                onLyricPoster?.let { action ->
                    LyricMoreCompactAction(
                        iconRes = R.drawable.ic_share,
                        title = stringResource(R.string.lyric_share_poster_title),
                        summary = stringResource(R.string.lyric_share_poster_summary),
                        color = acrylicColor,
                        enabled = currentSong != null,
                        onClick = action,
                    )
                }
                if (onOpenExternalTimingEditor != null) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(acrylicShape)
                            .background(acrylicColor),
                    ) {
                        RawWindowDropdownPreference(
                            entry = externalTimingEntry,
                            title = stringResource(R.string.lyric_more_timing_editor_title),
                            summary = stringResource(R.string.lyric_more_timing_editor_summary),
                            showValue = false,
                            insideMargin = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                            maxHeight = 300.dp,
                            collapseOnSelection = true,
                        )
                    }
                }
            }
        }
        return
    }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 560.dp)
                .padding(vertical = 4.dp),
            verticalArrangement = Arrangement.Top
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                PlayerMoreArtworkThumbnail(
                    size = 68.dp,
                    cornerRadiusDp = 12f,
                    artwork = artworkTransitionState?.foregroundArtworkBitmap(),
                    coverPath = coverPath,
                    artworkAlpha = artworkAlpha,
                    onArtworkBoundsChanged = onArtworkBoundsChanged,
                )
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    SharedMarqueeText(
                        text = currentSong?.displayName ?: stringResource(R.string.player_no_song),
                        explicitBadge = com.rawsmusic.core.common.model.LocalLyricExplicit.isExplicit(currentSong),
                        color = scheme.onSurface,
                        fontSizeSp = 19f,
                        fontWeight = FontWeight.SemiBold,
                        visible = false,
                        modifier = Modifier.fillMaxWidth().height(26.dp),
                    )
                    Text(
                        text = currentSong?.artist?.takeIf { it.isNotBlank() }
                            ?: stringResource(R.string.player_unknown_artist),
                        color = scheme.onSurfaceVariantSummary,
                        fontSize = 14.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                PlayerMoreFavoriteButton(currentSong, onAddSongToPlaylist)
            }

            Spacer(Modifier.height(14.dp))
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .popupFrostedScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
            manualLyricActions?.let { actions ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(20.dp))
                        .background(cardColor)
                        .clickable(enabled = currentSong != null) {
                            val target = currentSong ?: return@clickable
                            onDismissRequest()
                            actions.onOpen(target)
                        }
                        .padding(horizontal = 18.dp, vertical = 16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Image(
                        painter = painterResource(R.drawable.ic_search),
                        contentDescription = null,
                        colorFilter = ColorFilter.tint(scheme.primary),
                        modifier = Modifier.size(24.dp)
                    )
                    Spacer(Modifier.width(14.dp))
                    Column {
                        Text(
                            text = stringResource(R.string.manual_lyric_menu_title),
                            color = scheme.onSurface,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            text = stringResource(R.string.manual_lyric_menu_summary),
                            color = scheme.onSurfaceVariantSummary,
                            fontSize = 13.sp
                        )
                    }
                }
            }

            val landscapeLockChange = onLandscapeLockEnabledChange
            if (landscapeLockEnabled != null && landscapeLockChange != null) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(20.dp))
                        .background(cardColor)
                        .padding(horizontal = 18.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.player_landscape_lock_title),
                            color = scheme.onSurface,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            text = stringResource(R.string.player_landscape_lock_summary),
                            color = scheme.onSurfaceVariantSummary,
                            fontSize = 13.sp
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Switch(
                        checked = landscapeLockEnabled,
                        onCheckedChange = landscapeLockChange
                    )
                }
            }

            val progressStyleChange = onProgressStyleValueChange
            if (progressStyleValue != null && progressStyleChange != null) {
                val classicLabel = stringResource(R.string.immersive_progress_style_classic)
                val waveformLabel = stringResource(R.string.immersive_progress_style_waveform)
                val secondsLabel = stringResource(R.string.immersive_progress_style_seconds)
                val progressEntry = DropdownEntry(
                    items = listOf(
                        0 to classicLabel,
                        1 to waveformLabel,
                        2 to secondsLabel
                    ).map { (value, label) ->
                        DropdownItem(
                            text = label,
                            selected = progressStyleValue == value,
                            onClick = { progressStyleChange(value) }
                        )
                    }
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(20.dp))
                        .background(cardColor)
                ) {
                    RawWindowDropdownPreference(
                        entry = progressEntry,
                        title = stringResource(R.string.landscape_progress_style),
                        summary = when (progressStyleValue) {
                            1 -> waveformLabel
                            2 -> secondsLabel
                            else -> classicLabel
                        },
                        showValue = true,
                        maxHeight = 320.dp,
                        collapseOnSelection = true
                    )
                }
            }

            if (visualizerEntry != null) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(20.dp))
                        .background(cardColor)
                ) {
                    RawWindowDropdownPreference(
                        entry = visualizerEntry,
                        title = stringResource(R.string.player_more_visualizer),
                        summary = visualizerSummary,
                        showValue = true,
                        maxHeight = 420.dp,
                        collapseOnSelection = true,
                    )
                }
            }

            onModifyAlbumArt?.let { action ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(20.dp))
                        .background(cardColor)
                        .clickable(onClick = action)
                        .padding(horizontal = 18.dp, vertical = 16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Image(
                        painter = painterResource(R.drawable.ic_edit),
                        contentDescription = null,
                        colorFilter = ColorFilter.tint(scheme.primary),
                        modifier = Modifier.size(24.dp)
                    )
                    Spacer(Modifier.width(14.dp))
                    Column {
                        Text(stringResource(R.string.player_modify_artwork), color = scheme.onSurface, fontSize = 16.sp, fontWeight = FontWeight.Medium)
                        Text(stringResource(R.string.player_modify_artwork_summary), color = scheme.onSurfaceVariantSummary, fontSize = 13.sp)
                    }
                }
            }

            onOpenInLyrico?.let { action ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(20.dp))
                        .background(cardColor)
                        .clickable(enabled = currentSong != null, onClick = action)
                        .padding(horizontal = 18.dp, vertical = 16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Image(
                        painter = painterResource(R.drawable.ic_edit),
                        contentDescription = null,
                        colorFilter = ColorFilter.tint(scheme.primary),
                        modifier = Modifier.size(24.dp)
                    )
                    Spacer(Modifier.width(14.dp))
                    Column {
                        Text(
                            text = stringResource(R.string.lyric_more_lyrico_title),
                            color = scheme.onSurface,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            text = stringResource(R.string.lyric_more_lyrico_summary),
                            color = scheme.onSurfaceVariantSummary,
                            fontSize = 13.sp
                        )
                    }
                }
            }

            onAiTimingPreview?.let { action ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(20.dp))
                        .background(cardColor)
                        .clickable(enabled = currentSong != null, onClick = action)
                        .padding(horizontal = 18.dp, vertical = 16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Image(
                        painter = painterResource(R.drawable.ic_equalizer_line),
                        contentDescription = null,
                        colorFilter = ColorFilter.tint(scheme.primary),
                        modifier = Modifier.size(24.dp)
                    )
                    Spacer(Modifier.width(14.dp))
                    Column {
                        Text(
                            text = stringResource(R.string.lyric_more_ai_timing_title),
                            color = scheme.onSurface,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            text = stringResource(R.string.lyric_more_ai_timing_summary),
                            color = scheme.onSurfaceVariantSummary,
                            fontSize = 13.sp
                        )
                    }
                }
            }

            onOpenExternalTimingEditor?.let {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(20.dp))
                        .background(cardColor)
                ) {
                    RawWindowDropdownPreference(
                        entry = externalTimingEntry,
                        title = stringResource(R.string.lyric_more_timing_editor_title),
                        summary = stringResource(R.string.lyric_more_timing_editor_summary),
                        showValue = false,
                        maxHeight = 300.dp,
                        collapseOnSelection = true
                    )
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(20.dp))
                    .background(cardColor)
            ) {
                RawWindowDropdownPreference(
                    entry = effectsEntry,
                    title = stringResource(R.string.lyric_more_effects_title),
                    summary = if (enabledEffects.isEmpty()) {
                        stringResource(R.string.lyric_more_effects_summary_none)
                    } else {
                        enabledEffects.joinToString(separator = "、")
                    },
                    showValue = true,
                    maxHeight = 420.dp,
                    collapseOnSelection = false
                )
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(20.dp))
                    .background(cardColor)
            ) {
                RawWindowDropdownPreference(
                    entry = fontEntry,
                    title = stringResource(R.string.lyric_font_size_title),
                    summary = "${fontSizeSp} sp",
                    showValue = true,
                    maxHeight = 360.dp,
                    collapseOnSelection = true
                )
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(20.dp))
                    .background(cardColor)
            ) {
                RawWindowDropdownPreference(
                    entry = positionEntry,
                    title = stringResource(R.string.lyric_position_title),
                    summary = when (textPosition) {
                        LyricTextPosition.Left -> stringResource(R.string.lyric_position_left)
                        LyricTextPosition.Center -> stringResource(R.string.lyric_position_center)
                        LyricTextPosition.Right -> stringResource(R.string.lyric_position_right)
                    },
                    showValue = true,
                    maxHeight = 300.dp,
                    collapseOnSelection = true
                )
            }
            }
        }
}

@Composable
private fun LyricMoreCompactAction(
    @DrawableRes iconRes: Int,
    title: String,
    summary: String,
    color: Color,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val scheme = MiuixTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(54.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(color)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Image(
            painter = painterResource(iconRes),
            contentDescription = null,
            colorFilter = ColorFilter.tint(scheme.primary),
            modifier = Modifier.size(20.dp),
        )
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = scheme.onSurface, fontSize = 14.sp, fontWeight = FontWeight.Medium,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(summary, color = scheme.onSurfaceVariantSummary, fontSize = 11.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun LyricHeader(
    currentSong: AudioFile?,
    coverPath: String?,
    primaryColor: Color,
    secondaryColor: Color,
    @DrawableRes moreIconRes: Int,
    onMore: () -> Unit,
    onMoreBoundsChanged: (Rect) -> Unit,
    showBarSpectrum: Boolean = false,
    onToggleBarSpectrum: () -> Unit = {},
    onOpenSpectrumSettings: () -> Unit = {},
    headerInlineLyric: SpectrumHeaderLyricLine? = null,
    showHeaderInlineLyricSlot: Boolean = false,
    hideSongInfo: Boolean = false,
    hideControls: Boolean = false,
    vinylProgress: Float = 0f,
    showCover: Boolean,
    onCoverClick: () -> Unit = {},
    coverGestureModifier: Modifier = Modifier,
    onCoverBoundsChanged: (PlayerLyricsRect?) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val animateLongText = showHeaderInlineLyricSlot || (LongTextMotionState.enabled && LongTextMotionState.enabledEverywhere)
    val latestOnCoverBoundsChanged by rememberUpdatedState(onCoverBoundsChanged)
    val coverGap = if (showHeaderInlineLyricSlot) 14.dp else 18.dp
    val coverShiftPx = with(LocalDensity.current) { (73.dp + coverGap).toPx() }
    val songInfoAlpha by androidx.compose.animation.core.animateFloatAsState(
        targetValue = if (hideSongInfo) 0f else 1f,
        animationSpec = androidx.compose.animation.core.tween(220),
        label = "lyric-header-song-info-alpha",
    )
    val controlsAlpha by androidx.compose.animation.core.animateFloatAsState(
        targetValue = if (hideControls) 0f else 1f,
        animationSpec = androidx.compose.animation.core.tween(220),
        label = "lyric-header-controls-alpha",
    )
    DisposableEffect(Unit) {
        onDispose { latestOnCoverBoundsChanged(null) }
    }
    if (showHeaderInlineLyricSlot) {
        androidx.compose.foundation.layout.BoxWithConstraints(
            modifier = modifier.fillMaxWidth(),
        ) {
            // 左右对称预留宽度，确保中间歌词始终绝对水平居中于屏幕正中央
            val sideReserve = if (maxWidth >= 720.dp) 232.dp else 198.dp
            val songInfoMaxWidth = (sideReserve - 73.dp - coverGap - 8.dp).coerceIn(104.dp, 144.dp)

            Row(
                modifier = Modifier.align(Alignment.CenterStart),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CoverThumb(
                    coverPath = coverPath,
                    title = currentSong?.displayName.orEmpty(),
                    modifier = coverGestureModifier
                        .size(73.dp)
                        .clickable(
                            enabled = !hideSongInfo,
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = onCoverClick,
                        )
                        .onGloballyPositioned { coordinates ->
                            val bounds = coordinates.boundsInRoot()
                            latestOnCoverBoundsChanged(
                                PlayerLyricsRect(
                                    left = bounds.left,
                                    top = bounds.top,
                                    right = bounds.right,
                                    bottom = bounds.bottom
                                )
                            )
                        }
                        .graphicsLayer { alpha = if (showCover) songInfoAlpha else 0f }
                )
                Spacer(Modifier.width(coverGap))
                Column(
                    modifier = Modifier
                        .widthIn(max = songInfoMaxWidth)
                        .graphicsLayer {
                            // 黑胶展开封面飞走后，标题与歌手平滑左移补齐左边缘，消除左上角空洞
                            translationX = -coverShiftPx * vinylProgress.coerceIn(0f, 1f)
                            alpha = songInfoAlpha
                        }
                ) {
                    SharedMarqueeText(
                        text = currentSong?.displayName ?: stringResource(R.string.player_no_song),
                        explicitBadge = com.rawsmusic.core.common.model.LocalLyricExplicit.isExplicit(currentSong),
                        color = primaryColor,
                        fontSizeSp = 23f,
                        fontWeight = FontWeight.Bold,
                        edgeFeather = 0.dp,
                        forceMarquee = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(32.dp),
                        visible = animateLongText
                    )
                    SharedMarqueeText(
                        text = artistLine(currentSong),
                        color = secondaryColor,
                        fontSizeSp = 15f,
                        fontWeight = FontWeight.SemiBold,
                        edgeFeather = 0.dp,
                        forceMarquee = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(23.dp),
                        visible = animateLongText
                    )
                    OnlinePlaybackBusyBadge(
                        song = currentSong,
                        color = secondaryColor,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .fillMaxWidth()
                    .padding(horizontal = sideReserve),
                contentAlignment = Alignment.Center,
            ) {
                if (headerInlineLyric != null) {
                    SpectrumHeaderHorizontalLyricBar(
                        lyric = headerInlineLyric,
                        primaryColor = primaryColor,
                        secondaryColor = secondaryColor,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .graphicsLayer { alpha = controlsAlpha },
            ) {
                AnimatedVisibility(
                    visible = showBarSpectrum,
                    enter = fadeIn(androidx.compose.animation.core.tween(180)),
                    exit = fadeOut(androidx.compose.animation.core.tween(140)),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        LyricSpectrumSettingsButton(
                            primaryColor = primaryColor,
                            onClick = { if (!hideControls) onOpenSpectrumSettings() },
                        )
                        Spacer(Modifier.width(8.dp))
                    }
                }
                LyricSpectrumToggleChip(
                    showBarSpectrum = showBarSpectrum,
                    primaryColor = primaryColor,
                    secondaryColor = secondaryColor,
                    onClick = { if (!hideControls) onToggleBarSpectrum() },
                )
                Spacer(Modifier.width(4.dp))
                Box(
                    modifier = Modifier
                        .size(58.dp)
                        .onGloballyPositioned { coordinates ->
                            onMoreBoundsChanged(coordinates.boundsInRoot())
                        }
                        .clickable(enabled = !hideControls, onClick = onMore),
                    contentAlignment = Alignment.Center
                ) {
                    Image(
                        painter = painterResource(moreIconRes),
                        contentDescription = null,
                        colorFilter = ColorFilter.tint(secondaryColor),
                        modifier = Modifier.size(28.dp)
                    )
                }
            }
        }
        return
    }
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        CoverThumb(
            coverPath = coverPath,
            title = currentSong?.displayName.orEmpty(),
            modifier = coverGestureModifier
                .size(73.dp)
                .clickable(
                    enabled = !hideSongInfo,
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onCoverClick,
                )
                .onGloballyPositioned { coordinates ->
                    val bounds = coordinates.boundsInRoot()
                    latestOnCoverBoundsChanged(
                        PlayerLyricsRect(
                            left = bounds.left,
                            top = bounds.top,
                            right = bounds.right,
                            bottom = bounds.bottom
                        )
                    )
                }
                .graphicsLayer { alpha = if (showCover) songInfoAlpha else 0f }
        )
        Spacer(Modifier.width(18.dp))
        Column(
            modifier = Modifier
                .then(
                    if (showHeaderInlineLyricSlot) {
                        Modifier.widthIn(min = 120.dp, max = 230.dp)
                    } else {
                        Modifier.weight(1f)
                    }
                )
                .graphicsLayer {
                    // 黑胶展开封面飞走后，标题与歌手平滑左移补齐左边缘，消除左上角空洞
                    translationX = -coverShiftPx * vinylProgress.coerceIn(0f, 1f)
                    alpha = songInfoAlpha
                }
        ) {
            SharedMarqueeText(
                text = currentSong?.displayName ?: stringResource(R.string.player_no_song),
                explicitBadge = com.rawsmusic.core.common.model.LocalLyricExplicit.isExplicit(currentSong),
                color = primaryColor,
                fontSizeSp = 25f,
                fontWeight = FontWeight.Bold,
                edgeFeather = 0.dp,
                forceMarquee = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(34.dp),
                visible = true
            )
            SharedMarqueeText(
                text = artistLine(currentSong),
                color = secondaryColor,
                fontSizeSp = 17f,
                fontWeight = FontWeight.SemiBold,
                edgeFeather = 0.dp,
                forceMarquee = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(25.dp),
                visible = true
            )
            // 歌词页没有时间轴，在线曲的「正在寻源/缓冲」放在标题下方，
            // 让用户在音频就绪前知道这是准备中而不是卡住。
            OnlinePlaybackBusyBadge(
                song = currentSong,
                color = secondaryColor,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (showHeaderInlineLyricSlot) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 16.dp),
                contentAlignment = Alignment.Center,
            ) {
                if (headerInlineLyric != null) {
                    SpectrumHeaderHorizontalLyricBar(
                        lyric = headerInlineLyric,
                        primaryColor = primaryColor,
                        secondaryColor = secondaryColor,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
        Spacer(Modifier.width(12.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.graphicsLayer { alpha = controlsAlpha },
        ) {
            AnimatedVisibility(
                visible = showBarSpectrum,
                enter = fadeIn(androidx.compose.animation.core.tween(180)),
                exit = fadeOut(androidx.compose.animation.core.tween(140)),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    LyricSpectrumSettingsButton(
                        primaryColor = primaryColor,
                        onClick = { if (!hideControls) onOpenSpectrumSettings() },
                    )
                    Spacer(Modifier.width(8.dp))
                }
            }
            LyricSpectrumToggleChip(
                showBarSpectrum = showBarSpectrum,
                primaryColor = primaryColor,
                secondaryColor = secondaryColor,
                onClick = { if (!hideControls) onToggleBarSpectrum() },
            )
            Spacer(Modifier.width(4.dp))
            Box(
                modifier = Modifier
                    .size(58.dp)
                    .onGloballyPositioned { coordinates ->
                        onMoreBoundsChanged(coordinates.boundsInRoot())
                    }
                    .clickable(enabled = !hideControls, onClick = onMore),
                contentAlignment = Alignment.Center
            ) {
                Image(
                    painter = painterResource(moreIconRes),
                    contentDescription = null,
                    colorFilter = ColorFilter.tint(secondaryColor),
                    modifier = Modifier.size(28.dp)
                )
            }
        }
    }
}

@Composable
private fun LyricTitleOnlyHeader(
    currentSong: AudioFile?,
    primaryColor: Color,
    secondaryColor: Color,
    @DrawableRes moreIconRes: Int,
    onMore: () -> Unit,
    onMoreBoundsChanged: (Rect) -> Unit,
    showBarSpectrum: Boolean = false,
    onToggleBarSpectrum: () -> Unit = {},
    onOpenSpectrumSettings: () -> Unit = {},
    headerInlineLyric: SpectrumHeaderLyricLine? = null,
    showHeaderInlineLyricSlot: Boolean = false,
    hideSongInfo: Boolean = false,
    hideControls: Boolean = false,
    modifier: Modifier = Modifier
) {
    val animateLongText = showHeaderInlineLyricSlot || (LongTextMotionState.enabled && LongTextMotionState.enabledEverywhere)
    val songInfoAlpha by androidx.compose.animation.core.animateFloatAsState(
        targetValue = if (hideSongInfo) 0f else 1f,
        animationSpec = androidx.compose.animation.core.tween(220),
        label = "lyric-title-only-song-info-alpha",
    )
    val controlsAlpha by androidx.compose.animation.core.animateFloatAsState(
        targetValue = if (hideControls) 0f else 1f,
        animationSpec = androidx.compose.animation.core.tween(220),
        label = "lyric-title-only-controls-alpha",
    )
    if (showHeaderInlineLyricSlot) {
        androidx.compose.foundation.layout.BoxWithConstraints(
            modifier = modifier
                .fillMaxWidth()
                .height(60.dp),
        ) {
            val sideReserve = if (maxWidth >= 680.dp) 196.dp else 172.dp
            val songInfoMaxWidth = (sideReserve - 16.dp).coerceIn(110.dp, 156.dp)

            Column(
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .widthIn(max = songInfoMaxWidth)
                    .graphicsLayer { alpha = songInfoAlpha }
            ) {
                SharedMarqueeText(
                    text = currentSong?.displayName ?: stringResource(R.string.player_no_song),
                    explicitBadge = com.rawsmusic.core.common.model.LocalLyricExplicit.isExplicit(currentSong),
                    color = primaryColor,
                    fontSizeSp = 20f,
                    fontWeight = FontWeight.Bold,
                    edgeFeather = 0.dp,
                    forceMarquee = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(28.dp),
                    visible = animateLongText
                )
                SharedMarqueeText(
                    text = artistLine(currentSong),
                    color = secondaryColor,
                    fontSizeSp = 14f,
                    fontWeight = FontWeight.SemiBold,
                    edgeFeather = 0.dp,
                    forceMarquee = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(22.dp),
                    visible = animateLongText
                )
            }

            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .fillMaxWidth()
                    .padding(horizontal = sideReserve),
                contentAlignment = Alignment.Center,
            ) {
                if (headerInlineLyric != null) {
                    SpectrumHeaderHorizontalLyricBar(
                        lyric = headerInlineLyric,
                        primaryColor = primaryColor,
                        secondaryColor = secondaryColor,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .graphicsLayer { alpha = controlsAlpha },
            ) {
                OnlinePlaybackBusyBadge(
                    song = currentSong,
                    color = secondaryColor,
                    fontSizeSp = 10f,
                    spinnerSize = 10.dp,
                    modifier = Modifier.padding(end = 6.dp),
                )
                AnimatedVisibility(
                    visible = showBarSpectrum,
                    enter = fadeIn(androidx.compose.animation.core.tween(180)),
                    exit = fadeOut(androidx.compose.animation.core.tween(140)),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        LyricSpectrumSettingsButton(
                            primaryColor = primaryColor,
                            onClick = { if (!hideControls) onOpenSpectrumSettings() },
                        )
                        Spacer(Modifier.width(8.dp))
                    }
                }
                LyricSpectrumToggleChip(
                    showBarSpectrum = showBarSpectrum,
                    primaryColor = primaryColor,
                    secondaryColor = secondaryColor,
                    onClick = { if (!hideControls) onToggleBarSpectrum() },
                )
                Spacer(Modifier.width(4.dp))
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .onGloballyPositioned { coordinates ->
                            onMoreBoundsChanged(coordinates.boundsInRoot())
                        }
                        .clickable(enabled = !hideControls, onClick = onMore),
                    contentAlignment = Alignment.Center
                ) {
                    Image(
                        painter = painterResource(moreIconRes),
                        contentDescription = null,
                        colorFilter = ColorFilter.tint(secondaryColor),
                        modifier = Modifier.size(25.dp)
                    )
                }
            }
        }
        return
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(60.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(
            modifier = (if (showHeaderInlineLyricSlot) {
                Modifier.widthIn(min = 120.dp, max = 230.dp)
            } else {
                Modifier.weight(1f)
            }).graphicsLayer { alpha = songInfoAlpha }
        ) {
            SharedMarqueeText(
                text = currentSong?.displayName ?: stringResource(R.string.player_no_song),
                explicitBadge = com.rawsmusic.core.common.model.LocalLyricExplicit.isExplicit(currentSong),
                color = primaryColor,
                fontSizeSp = 21f,
                fontWeight = FontWeight.Bold,
                edgeFeather = 0.dp,
                forceMarquee = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(29.dp),
                visible = true
            )
            SharedMarqueeText(
                text = artistLine(currentSong),
                color = secondaryColor,
                fontSizeSp = 15f,
                fontWeight = FontWeight.SemiBold,
                edgeFeather = 0.dp,
                forceMarquee = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(23.dp),
                visible = true
            )
        }
        if (showHeaderInlineLyricSlot) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 16.dp),
                contentAlignment = Alignment.Center,
            ) {
                if (headerInlineLyric != null) {
                    SpectrumHeaderHorizontalLyricBar(
                        lyric = headerInlineLyric,
                        primaryColor = primaryColor,
                        secondaryColor = secondaryColor,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
        OnlinePlaybackBusyBadge(
            song = currentSong,
            color = secondaryColor,
            fontSizeSp = 10f,
            spinnerSize = 10.dp,
            modifier = Modifier.padding(end = 8.dp),
        )
        Spacer(Modifier.width(12.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.graphicsLayer { alpha = controlsAlpha },
        ) {
            AnimatedVisibility(
                visible = showBarSpectrum,
                enter = fadeIn(androidx.compose.animation.core.tween(180)),
                exit = fadeOut(androidx.compose.animation.core.tween(140)),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    LyricSpectrumSettingsButton(
                        primaryColor = primaryColor,
                        onClick = { if (!hideControls) onOpenSpectrumSettings() },
                    )
                    Spacer(Modifier.width(8.dp))
                }
            }
            LyricSpectrumToggleChip(
                showBarSpectrum = showBarSpectrum,
                primaryColor = primaryColor,
                secondaryColor = secondaryColor,
                onClick = { if (!hideControls) onToggleBarSpectrum() },
            )
            Spacer(Modifier.width(4.dp))
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .onGloballyPositioned { coordinates ->
                        onMoreBoundsChanged(coordinates.boundsInRoot())
                    }
                    .clickable(enabled = !hideControls, onClick = onMore),
                contentAlignment = Alignment.Center
            ) {
                Image(
                    painter = painterResource(moreIconRes),
                    contentDescription = null,
                    colorFilter = ColorFilter.tint(secondaryColor),
                    modifier = Modifier.size(25.dp)
                )
            }
        }
    }
}

private fun Modifier.lyricAmViewportEdgeMask(
    headerBottomPx: Float,
    holdBelowHeader: Dp = 0.dp,
): Modifier = graphicsLayer {
    // AlphaGradientFrameLayout renders its children to a layer and applies edge masks with
    // PorterDuff.Mode.DST_IN. Offscreen + BlendMode.DstIn is the Compose equivalent.
    compositingStrategy = CompositingStrategy.Offscreen
}.drawWithCache {
    val heightPx = size.height.coerceAtLeast(1f)

    // PlayerLyricsViewFragment uses 7% of the lyric viewport for the top alpha feather.
    val hiddenEndPx = (headerBottomPx + holdBelowHeader.toPx())
        .coerceIn(0f, heightPx)
    val topOpaquePx = (hiddenEndPx + heightPx * 0.07f)
        .coerceIn(hiddenEndPx, heightPx)
    val hiddenStop = hiddenEndPx / heightPx
    val topOpaqueStop = topOpaquePx / heightPx
    val topMask = Brush.verticalGradient(
        colorStops = arrayOf(
            0f to Color.Transparent,
            hiddenStop to Color.Transparent,
            topOpaqueStop to Color.Black,
            1f to Color.Black,
        ),
        startY = 0f,
        endY = heightPx,
    )

    // Bottom fade size is the distance from the controls' top to the viewport bottom
    // + 27.75% of the viewport height.  RawSMusic's dedicated LYRIC scene has no controls
    // overlaying this viewport; its bottomPadding is only LazyColumn trailing space.  Treat the
    // controls top as the physical viewport bottom instead of turning bottomPadding into a fully
    // transparent block. This yields stable no-overlay stops:
    //   72.25% = full alpha, 96.25% = 5% alpha, 100% = transparent.
    val bottomFadeStartStop = 1f - 0.2775f
    val bottomFivePercentStop = 1f - (0.2775f - 0.24f)
    val bottomMask = Brush.verticalGradient(
        colorStops = arrayOf(
            0f to Color.Black,
            bottomFadeStartStop to Color.Black,
            bottomFivePercentStop to Color.Black.copy(alpha = 0.05f),
            1f to Color.Transparent,
        ),
        startY = 0f,
        endY = heightPx,
    )

    onDrawWithContent {
        drawContent()
        drawRect(brush = topMask, blendMode = BlendMode.DstIn)
        drawRect(brush = bottomMask, blendMode = BlendMode.DstIn)
    }
}

@Composable
private fun CoverThumb(
    coverPath: String?,
    title: String,
    modifier: Modifier = Modifier,
    radius: Int = 12
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(radius.dp))
            .background(Color.White.copy(alpha = 0.10f)),
        contentAlignment = Alignment.Center
    ) {
        if (!coverPath.isNullOrBlank()) {
            CrossfadeAlbumArt(
                key = coverPath,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
                lowResSize = 192,
                hiResSize = 512,
                fadeMillis = 120,
                holdPreviousOnKeyChange = true,
                priority = com.rawsmusic.core.ui.widget.bitmaps.BitmapRequest.Priority.LOADING_WIDGET
            )
        } else {
            Text("*", color = Color.White.copy(alpha = 0.5f), fontSize = 22.sp)
        }
    }
}

private fun artistLine(song: AudioFile?): String {
    val artist = song?.artist?.takeIf { it.isNotBlank() } ?: return ""
    val album = song.album.takeIf { it.isNotBlank() }
    return listOfNotNull(artist, album).joinToString(" - ")
}

private fun PlayerLyricsRect.toComposeRect(): Rect =
    Rect(left = left, top = top, right = right, bottom = bottom)

private val Rect.isUsableForLyricMore: Boolean
    get() = left.isFinite() && top.isFinite() && right.isFinite() && bottom.isFinite() &&
        width > 1f && height > 1f

@Composable
private fun LyricSpectrumToggleChip(
    showBarSpectrum: Boolean,
    primaryColor: Color,
    secondaryColor: Color,
    onClick: () -> Unit,
) {
    val labelRes = if (showBarSpectrum) {
        R.string.lyric_mode_switch_to_lyrics
    } else {
        R.string.lyric_mode_switch_to_spectrum
    }
    val iconRes = if (showBarSpectrum) {
        R.drawable.ic_side_rail_lyrics
    } else {
        R.drawable.ic_equalizer_bars
    }
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(primaryColor.copy(alpha = if (showBarSpectrum) 0.20f else 0.12f))
            .border(
                width = 0.75.dp,
                color = primaryColor.copy(alpha = if (showBarSpectrum) 0.36f else 0.20f),
                shape = RoundedCornerShape(999.dp),
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Image(
            painter = painterResource(iconRes),
            contentDescription = stringResource(labelRes),
            colorFilter = ColorFilter.tint(if (showBarSpectrum) primaryColor else secondaryColor),
            modifier = Modifier.size(16.dp),
        )
        Text(
            text = stringResource(labelRes),
            color = if (showBarSpectrum) primaryColor else secondaryColor,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
        )
    }
}

@Composable
private fun LyricSpectrumSettingsButton(
    primaryColor: Color,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(34.dp)
            .clip(CircleShape)
            .background(primaryColor.copy(alpha = 0.16f))
            .border(
                width = 0.75.dp,
                color = primaryColor.copy(alpha = 0.30f),
                shape = CircleShape,
            )
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Image(
            painter = painterResource(R.drawable.ic_settings),
            contentDescription = stringResource(R.string.lyric_spectrum_settings),
            colorFilter = ColorFilter.tint(primaryColor),
            modifier = Modifier.size(17.dp),
        )
    }
}

@Composable
private fun SpectrumOptionSegmentRow(
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
) {
    val scheme = MiuixTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(scheme.surfaceContainerHigh.copy(alpha = 0.65f))
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        options.forEachIndexed { index, label ->
            val selected = index == selectedIndex
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(11.dp))
                    .background(
                        if (selected) scheme.primary.copy(alpha = 0.18f) else Color.Transparent
                    )
                    .then(
                        if (selected) {
                            Modifier.border(
                                width = 0.75.dp,
                                color = scheme.primary.copy(alpha = 0.45f),
                                shape = RoundedCornerShape(11.dp),
                            )
                        } else {
                            Modifier
                        }
                    )
                    .clickable { onSelect(index) }
                    .padding(vertical = 8.dp, horizontal = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = label,
                    color = if (selected) scheme.primary else scheme.onSurfaceVariantSummary,
                    fontSize = 13.sp,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun SpectrumOptionGrid(
    options: List<String>,
    selectedIndex: Int,
    columns: Int = 3,
    onSelect: (Int) -> Unit,
) {
    val scheme = MiuixTheme.colorScheme
    val rows = remember(options, columns) {
        options.withIndex().chunked(columns.coerceAtLeast(1))
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(scheme.surfaceContainerHigh.copy(alpha = 0.65f))
            .padding(3.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        rows.forEach { rowItems ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                rowItems.forEach { (index, label) ->
                    val selected = index == selectedIndex
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(11.dp))
                            .background(
                                if (selected) scheme.primary.copy(alpha = 0.18f) else Color.Transparent
                            )
                            .then(
                                if (selected) {
                                    Modifier.border(
                                        width = 0.75.dp,
                                        color = scheme.primary.copy(alpha = 0.45f),
                                        shape = RoundedCornerShape(11.dp),
                                    )
                                } else {
                                    Modifier
                                }
                            )
                            .clickable { onSelect(index) }
                            .padding(vertical = 8.dp, horizontal = 6.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = label,
                            color = if (selected) scheme.primary else scheme.onSurfaceVariantSummary,
                            fontSize = 12.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                val emptySlots = columns - rowItems.size
                repeat(emptySlots) {
                    Spacer(modifier = Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun LyricSpectrumSettingsDialog(
    show: Boolean,
    spectrumStyle: Int,
    waveColorMode: Int,
    audioMotionMode: AudioMotionDrawMode,
    audioMotionBarColorMode: AudioMotionBarColorMode,
    audioMotionSensitivity: AudioMotionSensitivity,
    audioMotionGradient: AudioMotionGradient,
    audioMotionLedBars: Boolean,
    audioMotionRoundBars: Boolean,
    audioMotionMirrorMode: Int,
    audioMotionSmoothing: Float,
    audioMotionSyncOffsetMs: Int,
    audioMotionMinFreq: Int,
    audioMotionMaxFreq: Int,
    audioMotionFrequencyScale: AudioMotionFrequencyScale,
    audioMotionLinearAmplitude: Boolean,
    audioMotionFftSize: Int,
    audioMotionShowScaleX: Boolean,
    audioMotionShowScaleY: Boolean,
    audioMotionSolidBgEnabled: Boolean,
    audioMotionSolidBgColorArgb: Long,
    targetFps: Int,
    barWidthDp: Float,
    showPeakCaps: Boolean,
    showReflection: Boolean,
    vinylCoverAlpha: Float,
    vinylCoverScale: Float,
    showLyrics: Boolean,
    cleanHideSongInfo: Boolean,
    cleanHideLyrics: Boolean,
    cleanHideControls: Boolean,
    onSpectrumStyleChange: (Int) -> Unit,
    onWaveColorModeChange: (Int) -> Unit,
    onAudioMotionModeChange: (AudioMotionDrawMode) -> Unit,
    onAudioMotionBarColorModeChange: (AudioMotionBarColorMode) -> Unit,
    onAudioMotionSensitivityChange: (AudioMotionSensitivity) -> Unit,
    onAudioMotionGradientChange: (AudioMotionGradient) -> Unit,
    onAudioMotionLedBarsChange: (Boolean) -> Unit,
    onAudioMotionRoundBarsChange: (Boolean) -> Unit,
    onAudioMotionMirrorModeChange: (Int) -> Unit,
    onAudioMotionSmoothingChange: (Float) -> Unit,
    onAudioMotionSyncOffsetMsChange: (Int) -> Unit,
    onAudioMotionMinFreqChange: (Int) -> Unit,
    onAudioMotionMaxFreqChange: (Int) -> Unit,
    onAudioMotionFrequencyScaleChange: (AudioMotionFrequencyScale) -> Unit,
    onAudioMotionLinearAmplitudeChange: (Boolean) -> Unit,
    onAudioMotionFftSizeChange: (Int) -> Unit,
    onAudioMotionShowScaleXChange: (Boolean) -> Unit,
    onAudioMotionShowScaleYChange: (Boolean) -> Unit,
    onAudioMotionSolidBgEnabledChange: (Boolean) -> Unit,
    onAudioMotionSolidBgColorChange: (Long) -> Unit,
    onBarWidthChange: (Float) -> Unit,
    onShowPeakCapsChange: (Boolean) -> Unit,
    onShowReflectionChange: (Boolean) -> Unit,
    onVinylCoverAlphaChange: (Float) -> Unit,
    onVinylCoverScaleChange: (Float) -> Unit,
    onShowLyricsChange: (Boolean) -> Unit,
    onTargetFpsChange: (Int) -> Unit,
    onCleanHideSongInfoChange: (Boolean) -> Unit,
    onCleanHideLyricsChange: (Boolean) -> Unit,
    onCleanHideControlsChange: (Boolean) -> Unit,
    onResetDefaults: () -> Unit,
    onDismiss: () -> Unit,
) {
    if (!show) return
    val scheme = MiuixTheme.colorScheme
    var selectedTab by remember { mutableStateOf(0) }
    RawMiuixOverlayDialog(
        show = true,
        title = stringResource(R.string.lyric_spectrum_settings),
        summary = stringResource(R.string.lyric_spectrum_settings_summary),
        onDismissRequest = onDismiss,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            // 顶部 Tab：频谱参数 / 清屏选项
            SpectrumOptionSegmentRow(
                options = listOf(
                    stringResource(R.string.lyric_spectrum_tab_params),
                    stringResource(R.string.lyric_spectrum_tab_clean_screen),
                ),
                selectedIndex = selectedTab,
                onSelect = { selectedTab = it },
            )
            Spacer(Modifier.height(12.dp))
            // 配置项区域支持垂直滚动，防止横屏等矮视口下挤压底部操作按钮
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
            if (selectedTab == 1) {
                Text(
                    text = stringResource(R.string.lyric_spectrum_clean_hint),
                    color = scheme.onSurfaceVariantSummary,
                    fontSize = 12.sp,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                        Text(
                            text = stringResource(R.string.lyric_spectrum_clean_hide_song_info),
                            color = scheme.onSurface,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Normal,
                        )
                        Text(
                            text = stringResource(R.string.lyric_spectrum_clean_hide_song_info_summary),
                            color = scheme.onSurfaceVariantSummary,
                            fontSize = 11.sp,
                        )
                    }
                    Switch(
                        checked = cleanHideSongInfo,
                        onCheckedChange = onCleanHideSongInfoChange,
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                        Text(
                            text = stringResource(R.string.lyric_spectrum_clean_hide_lyrics),
                            color = scheme.onSurface,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Normal,
                        )
                        Text(
                            text = stringResource(R.string.lyric_spectrum_clean_hide_lyrics_summary),
                            color = scheme.onSurfaceVariantSummary,
                            fontSize = 11.sp,
                        )
                    }
                    Switch(
                        checked = cleanHideLyrics,
                        onCheckedChange = onCleanHideLyricsChange,
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                        Text(
                            text = stringResource(R.string.lyric_spectrum_clean_hide_controls),
                            color = scheme.onSurface,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Normal,
                        )
                        Text(
                            text = stringResource(R.string.lyric_spectrum_clean_hide_controls_summary),
                            color = scheme.onSurfaceVariantSummary,
                            fontSize = 11.sp,
                        )
                    }
                    Switch(
                        checked = cleanHideControls,
                        onCheckedChange = onCleanHideControlsChange,
                    )
                }
            } else {
                // 0. 频谱样式切换：audioMotion / 极光波浪
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = stringResource(R.string.lyric_spectrum_style),
                    color = scheme.onSurface,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Normal,
                )
                SpectrumOptionSegmentRow(
                    options = listOf(
                        stringResource(R.string.player_more_visualizer_audiomotion),
                        stringResource(R.string.lyric_spectrum_style_aurora),
                    ),
                    selectedIndex = spectrumStyle.coerceIn(0, 1),
                    onSelect = onSpectrumStyleChange,
                )
            }

            if (spectrumStyle == 1) {
                // 极光波浪模式：配色方案切换（霓虹多色 / 跟随封面）
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = stringResource(R.string.lyric_spectrum_wave_color_mode),
                        color = scheme.onSurface,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Normal,
                    )
                    SpectrumOptionSegmentRow(
                        options = listOf(
                            stringResource(R.string.lyric_spectrum_wave_color_neon),
                            stringResource(R.string.lyric_spectrum_wave_color_cover),
                        ),
                        selectedIndex = waveColorMode.coerceIn(0, 1),
                        onSelect = onWaveColorModeChange,
                    )
                }
            } else {
                // 1. 显示样式：Bars / FFT / Graph
                val drawModes = AudioMotionDrawMode.entries
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = stringResource(R.string.audiomotion_draw_mode_title),
                        color = scheme.onSurface,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Normal,
                    )
                    SpectrumOptionSegmentRow(
                        options = drawModes.map { stringResource(it.titleRes) },
                        selectedIndex = drawModes.indexOf(audioMotionMode).coerceAtLeast(0),
                        onSelect = { idx ->
                            drawModes.getOrNull(idx)?.let(onAudioMotionModeChange)
                        },
                    )
                }

                // 2. Bar Color Mode：Gradient / Index / Level（Bars 与 FFT 模式支持）
                if (audioMotionMode != AudioMotionDrawMode.Graph) {
                    val colorModes = AudioMotionBarColorMode.entries
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = stringResource(R.string.audiomotion_bar_color_mode_title),
                            color = scheme.onSurface,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Normal,
                        )
                        SpectrumOptionSegmentRow(
                            options = colorModes.map { stringResource(it.titleRes) },
                            selectedIndex = colorModes.indexOf(audioMotionBarColorMode).coerceAtLeast(0),
                            onSelect = { idx ->
                                colorModes.getOrNull(idx)?.let(onAudioMotionBarColorModeChange)
                            },
                        )
                    }
                }

                // 3. 灵敏度：Low / Medium（默认）/ High
                val sensitivities = AudioMotionSensitivity.entries
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = stringResource(R.string.audiomotion_sensitivity_title),
                        color = scheme.onSurface,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Normal,
                    )
                    SpectrumOptionSegmentRow(
                        options = sensitivities.map { stringResource(it.titleRes) },
                        selectedIndex = sensitivities.indexOf(audioMotionSensitivity).coerceAtLeast(0),
                        onSelect = { idx ->
                            sensitivities.getOrNull(idx)?.let(onAudioMotionSensitivityChange)
                        },
                    )
                }

                // 4. Gradients 配色：17 套官方色板 + 跟随封面
                val gradients = AudioMotionGradient.entries
                val followCoverLabel = stringResource(R.string.audiomotion_gradient_follow_cover)
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = stringResource(R.string.audiomotion_gradient_title),
                        color = scheme.onSurface,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Normal,
                    )
                    SpectrumOptionGrid(
                        options = gradients.map { grad ->
                            if (grad == AudioMotionGradient.FollowCover) followCoverLabel else grad.displayName
                        },
                        selectedIndex = gradients.indexOf(audioMotionGradient).coerceAtLeast(0),
                        columns = 3,
                        onSelect = { idx ->
                            gradients.getOrNull(idx)?.let(onAudioMotionGradientChange)
                        },
                    )
                }

                // 5. Bars 专属控制：柱宽、LED 灯柱、圆顶柱状
                if (audioMotionMode == AudioMotionDrawMode.Bars) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = stringResource(R.string.lyric_spectrum_bar_width),
                                color = scheme.onSurface,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Normal,
                            )
                            Text(
                                text = String.format(java.util.Locale.US, "%.1f dp", barWidthDp),
                                color = scheme.primary,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                        Slider(
                            value = barWidthDp.coerceIn(3f, 16f),
                            onValueChange = { raw ->
                                val snapped = (kotlin.math.round(raw * 2f) / 2f).coerceIn(3f, 16f)
                                onBarWidthChange(snapped)
                            },
                            valueRange = 3f..16f,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onAudioMotionLedBarsChange(!audioMotionLedBars) }
                            .padding(vertical = 2.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = stringResource(R.string.audiomotion_led_bars_title),
                            color = scheme.onSurface,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Normal,
                            modifier = Modifier.weight(1f).padding(end = 12.dp),
                        )
                        Switch(
                            checked = audioMotionLedBars,
                            onCheckedChange = onAudioMotionLedBarsChange,
                        )
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onAudioMotionRoundBarsChange(!audioMotionRoundBars) }
                            .padding(vertical = 2.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = stringResource(R.string.audiomotion_round_bars_title),
                            color = scheme.onSurface,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Normal,
                            modifier = Modifier.weight(1f).padding(end = 12.dp),
                        )
                        Switch(
                            checked = audioMotionRoundBars,
                            onCheckedChange = onAudioMotionRoundBarsChange,
                        )
                    }
                }

                // 6. Frequency Range（最低/最高频率范围）
                var expandedFreqPicker by remember { mutableStateOf(0) } // 0=收起，1=选最低，2=选最高
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = stringResource(R.string.audiomotion_freq_range_title),
                        color = scheme.onSurface,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Normal,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(12.dp))
                                .background(
                                    if (expandedFreqPicker == 1) scheme.primary.copy(alpha = 0.16f)
                                    else scheme.surfaceContainerHigh.copy(alpha = 0.65f)
                                )
                                .clickable { expandedFreqPicker = if (expandedFreqPicker == 1) 0 else 1 }
                                .padding(vertical = 9.dp, horizontal = 10.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = "${stringResource(R.string.audiomotion_freq_range_min)}: ${formatAudioMotionFreqLabel(audioMotionMinFreq)}",
                                color = if (expandedFreqPicker == 1) scheme.primary else scheme.onSurface,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Text(
                            text = "to",
                            color = scheme.onSurfaceVariantSummary,
                            fontSize = 13.sp,
                        )
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(12.dp))
                                .background(
                                    if (expandedFreqPicker == 2) scheme.primary.copy(alpha = 0.16f)
                                    else scheme.surfaceContainerHigh.copy(alpha = 0.65f)
                                )
                                .clickable { expandedFreqPicker = if (expandedFreqPicker == 2) 0 else 2 }
                                .padding(vertical = 9.dp, horizontal = 10.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = "${stringResource(R.string.audiomotion_freq_range_max)}: ${formatAudioMotionFreqLabel(audioMotionMaxFreq)}",
                                color = if (expandedFreqPicker == 2) scheme.primary else scheme.onSurface,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    if (expandedFreqPicker == 1) {
                        SpectrumOptionGrid(
                            options = AUDIOMOTION_MIN_FREQ_OPTIONS.map(::formatAudioMotionFreqLabel),
                            selectedIndex = AUDIOMOTION_MIN_FREQ_OPTIONS.indexOf(audioMotionMinFreq).coerceAtLeast(0),
                            columns = 4,
                            onSelect = { idx ->
                                AUDIOMOTION_MIN_FREQ_OPTIONS.getOrNull(idx)?.let(onAudioMotionMinFreqChange)
                                expandedFreqPicker = 0
                            },
                        )
                    } else if (expandedFreqPicker == 2) {
                        val validMaxOptions = AUDIOMOTION_MAX_FREQ_OPTIONS.filter { it > audioMotionMinFreq }
                        SpectrumOptionGrid(
                            options = validMaxOptions.map(::formatAudioMotionFreqLabel),
                            selectedIndex = validMaxOptions.indexOf(audioMotionMaxFreq).coerceAtLeast(0),
                            columns = 4,
                            onSelect = { idx ->
                                validMaxOptions.getOrNull(idx)?.let(onAudioMotionMaxFreqChange)
                                expandedFreqPicker = 0
                            },
                        )
                    }
                }

                // 7. Frequency Scale：Bark / Linear / Log / Mel
                val freqScales = AudioMotionFrequencyScale.entries
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = stringResource(R.string.audiomotion_freq_scale_title),
                        color = scheme.onSurface,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Normal,
                    )
                    SpectrumOptionSegmentRow(
                        options = freqScales.map { it.displayName },
                        selectedIndex = freqScales.indexOf(audioMotionFrequencyScale).coerceAtLeast(0),
                        onSelect = { idx ->
                            freqScales.getOrNull(idx)?.let(onAudioMotionFrequencyScaleChange)
                        },
                    )
                }

                // 8. Level Scale：Decibels / Linear
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = stringResource(R.string.audiomotion_level_scale_title),
                        color = scheme.onSurface,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Normal,
                    )
                    SpectrumOptionSegmentRow(
                        options = listOf(
                            stringResource(R.string.audiomotion_level_scale_decibels),
                            stringResource(R.string.audiomotion_level_scale_linear),
                        ),
                        selectedIndex = if (audioMotionLinearAmplitude) 1 else 0,
                        onSelect = { idx -> onAudioMotionLinearAmplitudeChange(idx == 1) },
                    )
                }

                // 9. FFT Size：1k / 2k / 4k / 8k / 16k / 32k
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = stringResource(R.string.audiomotion_fft_size_title),
                        color = scheme.onSurface,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Normal,
                    )
                    SpectrumOptionSegmentRow(
                        options = AUDIOMOTION_FFT_SIZE_OPTIONS.map { it.second },
                        selectedIndex = AUDIOMOTION_FFT_SIZE_OPTIONS.indexOfFirst { it.first == audioMotionFftSize }
                            .let { if (it >= 0) it else 2 },
                        onSelect = { idx ->
                            AUDIOMOTION_FFT_SIZE_OPTIONS.getOrNull(idx)?.first?.let(onAudioMotionFftSizeChange)
                        },
                    )
                }

                // 10. FFT Smoothing 滑块（0.00 ~ 0.95，默认 0.70）
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = stringResource(R.string.audiomotion_smoothing_title),
                            color = scheme.onSurface,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Normal,
                        )
                        Text(
                            text = String.format(java.util.Locale.US, "%.2f", audioMotionSmoothing),
                            color = scheme.primary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    Slider(
                        value = audioMotionSmoothing.coerceIn(0.0f, 0.95f),
                        onValueChange = { raw ->
                            val snapped = (kotlin.math.round(raw * 20f) / 20f).coerceIn(0.0f, 0.95f)
                            onAudioMotionSmoothingChange(snapped)
                        },
                        valueRange = 0.0f..0.95f,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                // 6b. 节奏同步校准（0..500 ms，默认 140 ms，对齐 AudioTrack / 蓝牙耳机发声延迟）
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                            Text(
                                text = stringResource(R.string.audiomotion_sync_offset_title),
                                color = scheme.onSurface,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Normal,
                            )
                            Text(
                                text = stringResource(R.string.audiomotion_sync_offset_summary),
                                color = scheme.onSurfaceVariantSummary,
                                fontSize = 12.sp,
                            )
                        }
                        Text(
                            text = "${audioMotionSyncOffsetMs} ms",
                            color = scheme.primary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    Slider(
                        value = audioMotionSyncOffsetMs.toFloat().coerceIn(0f, 800f),
                        onValueChange = { raw ->
                            val snapped = ((kotlin.math.round(raw / 5f) * 5f).toInt()).coerceIn(0, 800)
                            onAudioMotionSyncOffsetMsChange(snapped)
                        },
                        valueRange = 0f..800f,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                // 7. 频谱镜像选择：关闭 / 左镜像（低频居中） / 右镜像（高频居中）
                val mirrorValues = listOf(0, -1, 1)
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = stringResource(R.string.audiomotion_mirror_title),
                            color = scheme.onSurface,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Normal,
                        )
                        Text(
                            text = stringResource(R.string.audiomotion_mirror_summary),
                            color = scheme.onSurfaceVariantSummary,
                            fontSize = 12.sp,
                        )
                    }
                    SpectrumOptionSegmentRow(
                        options = listOf(
                            stringResource(R.string.audiomotion_mirror_off),
                            stringResource(R.string.audiomotion_mirror_left),
                            stringResource(R.string.audiomotion_mirror_right),
                        ),
                        selectedIndex = mirrorValues.indexOf(audioMotionMirrorMode.coerceIn(-1, 1)).coerceAtLeast(0),
                        onSelect = { idx ->
                            mirrorValues.getOrNull(idx)?.let(onAudioMotionMirrorModeChange)
                        },
                    )
                }

                // 8. 显示顶端跳跃小块（重力峰值）开关
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onShowPeakCapsChange(!showPeakCaps) }
                        .padding(vertical = 2.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                        Text(
                            text = stringResource(R.string.lyric_spectrum_show_peak_caps),
                            color = scheme.onSurface,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Normal,
                        )
                        Text(
                            text = stringResource(R.string.lyric_spectrum_show_peak_caps_summary),
                            color = scheme.onSurfaceVariantSummary,
                            fontSize = 12.sp,
                        )
                    }
                    Switch(
                        checked = showPeakCaps,
                        onCheckedChange = onShowPeakCapsChange,
                    )
                }

                // 9. 显示底部镜像倒影开关
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onShowReflectionChange(!showReflection) }
                        .padding(vertical = 2.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.lyric_spectrum_show_reflection),
                        color = scheme.onSurface,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Normal,
                        modifier = Modifier.weight(1f).padding(end = 12.dp),
                    )
                    Switch(
                        checked = showReflection,
                        onCheckedChange = onShowReflectionChange,
                    )
                }

                // 10. 显示横坐标频率数字开关（关闭时频谱贴底）
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onAudioMotionShowScaleXChange(!audioMotionShowScaleX) }
                        .padding(vertical = 2.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                        Text(
                            text = stringResource(R.string.audiomotion_show_scale_x_title),
                            color = scheme.onSurface,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Normal,
                        )
                        Text(
                            text = stringResource(R.string.audiomotion_show_scale_x_summary),
                            color = scheme.onSurfaceVariantSummary,
                            fontSize = 12.sp,
                        )
                    }
                    Switch(
                        checked = audioMotionShowScaleX,
                        onCheckedChange = onAudioMotionShowScaleXChange,
                    )
                }

                // 11. 显示纵坐标点线参考线开关
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onAudioMotionShowScaleYChange(!audioMotionShowScaleY) }
                        .padding(vertical = 2.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                        Text(
                            text = stringResource(R.string.audiomotion_show_scale_y_title),
                            color = scheme.onSurface,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Normal,
                        )
                        Text(
                            text = stringResource(R.string.audiomotion_show_scale_y_summary),
                            color = scheme.onSurfaceVariantSummary,
                            fontSize = 12.sp,
                        )
                    }
                    Switch(
                        checked = audioMotionShowScaleY,
                        onCheckedChange = onAudioMotionShowScaleYChange,
                    )
                }
            }

            // 通用：全屏频谱独立纯色背景开关与颜色选择器
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onAudioMotionSolidBgEnabledChange(!audioMotionSolidBgEnabled) }
                    .padding(vertical = 2.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                    Text(
                        text = stringResource(R.string.audiomotion_solid_bg_title),
                        color = scheme.onSurface,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Normal,
                    )
                    Text(
                        text = stringResource(R.string.audiomotion_solid_bg_summary),
                        color = scheme.onSurfaceVariantSummary,
                        fontSize = 12.sp,
                    )
                }
                Switch(
                    checked = audioMotionSolidBgEnabled,
                    onCheckedChange = onAudioMotionSolidBgEnabledChange,
                )
            }

            if (audioMotionSolidBgEnabled) {
                val solidPresets = remember {
                    listOf(
                        0xFF000000L, // 纯黑
                        0xFF0E1116L, // 炭黑
                        0xFF091426L, // 深海蓝
                        0xFF140B24L, // 暗夜紫
                        0xFF071A14L, // 深墨绿
                        0xFF1D0A10L, // 暗酒红
                        0xFF1E2228L, // 石墨灰
                        0xFFFFFFFFL, // 纯白
                    )
                }
                val curColorInt = (audioMotionSolidBgColorArgb or 0xFF000000L).toInt()
                val curR = (curColorInt ushr 16) and 0xFF
                val curG = (curColorInt ushr 8) and 0xFF
                val curB = curColorInt and 0xFF
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(scheme.surfaceContainerHigh.copy(alpha = 0.55f))
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = stringResource(R.string.audiomotion_solid_bg_color_title),
                            color = scheme.onSurface,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                        )
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(18.dp)
                                    .clip(CircleShape)
                                    .background(Color(curColorInt))
                                    .border(1.dp, scheme.outline.copy(alpha = 0.6f), CircleShape),
                            )
                            Text(
                                text = String.format(java.util.Locale.US, "#%02X%02X%02X", curR, curG, curB),
                                color = scheme.primary,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        solidPresets.forEach { presetArgb ->
                            val selected = (presetArgb or 0xFF000000L) == (audioMotionSolidBgColorArgb or 0xFF000000L)
                            Box(
                                modifier = Modifier
                                    .size(28.dp)
                                    .clip(CircleShape)
                                    .background(Color(presetArgb.toInt()))
                                    .border(
                                        width = if (selected) 2.2.dp else 1.dp,
                                        color = if (selected) scheme.primary else scheme.outline.copy(alpha = 0.45f),
                                        shape = CircleShape,
                                    )
                                    .clickable { onAudioMotionSolidBgColorChange(presetArgb) },
                            )
                        }
                    }
                    // RGB 精细调色滑块
                    listOf(
                        Triple("R", curR) { v: Int ->
                            (0xFFL shl 24) or (v.toLong() shl 16) or (curG.toLong() shl 8) or curB.toLong()
                        },
                        Triple("G", curG) { v: Int ->
                            (0xFFL shl 24) or (curR.toLong() shl 16) or (v.toLong() shl 8) or curB.toLong()
                        },
                        Triple("B", curB) { v: Int ->
                            (0xFFL shl 24) or (curR.toLong() shl 16) or (curG.toLong() shl 8) or v.toLong()
                        },
                    ).forEach { (label, channelVal, buildArgb) ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = label,
                                color = scheme.onSurfaceVariantSummary,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.width(14.dp),
                            )
                            Slider(
                                value = channelVal.toFloat(),
                                onValueChange = { raw ->
                                    onAudioMotionSolidBgColorChange(buildArgb(raw.toInt().coerceIn(0, 255)))
                                },
                                valueRange = 0f..255f,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = channelVal.toString(),
                                color = scheme.onSurfaceVariantSummary,
                                fontSize = 11.sp,
                                modifier = Modifier.width(26.dp),
                            )
                        }
                    }
                }
            }

            // 通用：转盘封面透明度滑块（实时预览生效）
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.lyric_spectrum_vinyl_alpha),
                        color = scheme.onSurface,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Normal,
                    )
                    Text(
                        text = "${kotlin.math.round(vinylCoverAlpha.coerceIn(0.15f, 1f) * 100f).toInt()}%",
                        color = scheme.primary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                Slider(
                    value = vinylCoverAlpha.coerceIn(0.15f, 1.0f),
                    onValueChange = { raw ->
                        val snapped = (kotlin.math.round(raw * 20f) / 20f).coerceIn(0.15f, 1.0f)
                        onVinylCoverAlphaChange(snapped)
                    },
                    valueRange = 0.15f..1.0f,
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            // 通用：黑胶转盘封面大小（底座不变，最小为默认 73%，最大 100% 覆盖底座）
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.lyric_spectrum_vinyl_size),
                        color = scheme.onSurface,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Normal,
                    )
                    Text(
                        text = "${kotlin.math.round(vinylCoverScale.coerceIn(0.73f, 1f) * 100f).toInt()}%",
                        color = scheme.primary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                Slider(
                    value = vinylCoverScale.coerceIn(0.73f, 1.0f),
                    onValueChange = { raw ->
                        val snapped = (kotlin.math.round(raw * 100f) / 100f).coerceIn(0.73f, 1.0f)
                        onVinylCoverScaleChange(snapped)
                    },
                    valueRange = 0.73f..1.0f,
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            // 通用：频谱页顶部横向歌词显示开关
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onShowLyricsChange(!showLyrics) }
                    .padding(vertical = 2.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                    Text(
                        text = stringResource(R.string.lyric_spectrum_show_lyrics),
                        color = scheme.onSurface,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Normal,
                    )
                    Text(
                        text = stringResource(R.string.lyric_spectrum_show_lyrics_summary),
                        color = scheme.onSurfaceVariantSummary,
                        fontSize = 12.sp,
                    )
                }
                Switch(
                    checked = showLyrics,
                    onCheckedChange = onShowLyricsChange,
                )
            }

            // 通用：绘制帧率选择（自动 / 30 / 60 / 120 fps）
            val fpsOptions = listOf(0, 30, 60, 120)
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = stringResource(R.string.lyric_spectrum_target_fps),
                    color = scheme.onSurface,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Normal,
                )
                SpectrumOptionSegmentRow(
                    options = listOf(
                        stringResource(R.string.lyric_spectrum_target_fps_auto),
                        "30",
                        "60",
                        "120",
                    ),
                    selectedIndex = fpsOptions.indexOf(targetFps).coerceAtLeast(0),
                    onSelect = { idx -> onTargetFpsChange(fpsOptions.getOrElse(idx) { 0 }) },
                )
            }
            }
            }

            Spacer(Modifier.height(14.dp))

            // 底部按钮行固定在滚动区域外，保证完整自然高度且主次分明
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                TextButton(
                    text = stringResource(R.string.lyric_spectrum_reset_defaults),
                    onClick = onResetDefaults,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    text = stringResource(R.string.lyric_spectrum_done),
                    onClick = onDismiss,
                    colors = top.yukonga.miuix.kmp.basic.ButtonDefaults.textButtonColorsPrimary(),
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

private data class SpectrumHeaderLyricLine(
    val key: String,
    val text: String,
    val nextText: String? = null,
    val nextFadeProgress: Float = 0f,
    val translation: String? = null,
)

private fun resolveActiveSpectrumLyric(
    song: Song?,
    positionMs: Long,
    displayTranslation: Boolean,
): SpectrumHeaderLyricLine? {
    val lines = song?.lyrics.orEmpty()
    if (lines.isEmpty()) return null
    var activeIndex = -1
    var firstValidIndex = -1
    for (i in lines.indices) {
        val line = lines[i]
        val content = line.text.orEmpty().trim()
        if (content.isEmpty()) continue
        if (firstValidIndex < 0) firstValidIndex = i
        if (line.begin <= positionMs) {
            activeIndex = i
        } else {
            break
        }
    }
    val chosenIndex = if (activeIndex >= 0) activeIndex else firstValidIndex
    if (chosenIndex < 0) return null
    val chosen = lines[chosenIndex]
    val text = chosen.text.orEmpty().trim()
    if (text.isEmpty()) return null

    // 查找紧随其后的下一条非空歌词，用于双行展示与渐显预告
    var nextLine: io.github.proify.lyricon.lyric.model.interfaces.IRichLyricLine? = null
    for (j in (chosenIndex + 1) until lines.size) {
        val cand = lines[j]
        if (cand.text.orEmpty().trim().isNotEmpty()) {
            nextLine = cand
            break
        }
    }
    val nextText = nextLine?.text?.trim()?.takeIf { it.isNotEmpty() }
    val nextFadeProgress = if (nextLine != null && activeIndex >= 0) {
        val span = (nextLine.begin - chosen.begin).coerceAtLeast(800L)
        ((positionMs - chosen.begin).toFloat() / span.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }

    val translation = if (displayTranslation) {
        chosen.translation?.trim()?.takeIf { it.isNotEmpty() }
    } else {
        null
    }
    return SpectrumHeaderLyricLine(
        key = "${chosenIndex}_${chosen.begin}_${text}",
        text = text,
        nextText = nextText,
        nextFadeProgress = nextFadeProgress,
        translation = translation,
    )
}

/**
 * 频谱全屏页顶部居中双行横向切换歌词条：
 * 1. 第一行高亮展示当前歌词，换句时从右向左横向滑入/滑出；
 * 2. 第二行展示下一句歌词（无下一句时回落显示翻译），换句后延迟渐显并随临近接唱逐渐增亮。
 */
@Composable
private fun SpectrumHeaderHorizontalLyricBar(
    lyric: SpectrumHeaderLyricLine,
    primaryColor: Color,
    secondaryColor: Color,
    modifier: Modifier = Modifier,
) {
    val easing = remember { androidx.compose.animation.core.CubicBezierEasing(0.22f, 1f, 0.36f, 1f) }
    val latestNextFadeProgress by rememberUpdatedState(lyric.nextFadeProgress)

    androidx.compose.animation.AnimatedContent(
        targetState = lyric,
        contentKey = { it.key },
        transitionSpec = {
            (slideInHorizontally(
                animationSpec = androidx.compose.animation.core.tween(320, easing = easing),
                initialOffsetX = { fullWidth -> (fullWidth * 0.24f).toInt().coerceAtLeast(24) },
            ) + fadeIn(
                animationSpec = androidx.compose.animation.core.tween(280, easing = easing),
            )) togetherWith (slideOutHorizontally(
                animationSpec = androidx.compose.animation.core.tween(220, easing = easing),
                targetOffsetX = { fullWidth -> -(fullWidth * 0.24f).toInt().coerceAtLeast(24) },
            ) + fadeOut(
                animationSpec = androidx.compose.animation.core.tween(180),
            ))
        },
        label = "spectrum-header-horizontal-lyric",
        modifier = modifier.clip(RoundedCornerShape(12.dp)),
    ) { current ->
        val secondLineText = current.nextText ?: current.translation
        val nextLineReveal = remember(current.key) { androidx.compose.animation.core.Animatable(0f) }
        LaunchedEffect(current.key) {
            nextLineReveal.snapTo(0f)
            delay(140L)
            nextLineReveal.animateTo(
                targetValue = 1f,
                animationSpec = androidx.compose.animation.core.tween(
                    durationMillis = 520,
                    easing = easing,
                ),
            )
        }
        // 后一句歌词的渐显透明度：先从 0 柔和浮现至 0.44，再随播放临近下一句逐步渐亮至 0.78
        val progressiveBoost = if (current.nextText != null) {
            0.44f + 0.34f * latestNextFadeProgress
        } else {
            0.78f
        }
        val secondLineAlpha = (nextLineReveal.value * progressiveBoost).coerceIn(0f, 0.85f)

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 2.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Text(
                text = current.text,
                color = primaryColor.copy(alpha = 0.96f),
                fontSize = 19.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
            if (!secondLineText.isNullOrBlank()) {
                Spacer(Modifier.height(3.dp))
                Text(
                    text = secondLineText,
                    color = secondaryColor.copy(alpha = secondLineAlpha),
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

private data class AuroraBandSpec(
    val startNorm: Float,
    val endNorm: Float,
    val centerPos: Float,
    val spread: Float,
    val direction: Float,
    val freqCycles: Float,
    val phaseSpeed: Float,
    val amplitudeWeight: Float,
    val primaryColor: Color,
    val secondaryColor: Color,
)

private fun buildAuroraPalette(
    followCoverColor: Boolean,
    brightColor: Color,
    accentColor: Color,
): List<Pair<Color, Color>> {
    if (!followCoverColor) {
        // 默认经典霓虹多色：炽红暖橙（低频）、电光蓝（低中频）、极光青（人声核心）、品红紫（中高频）、暖金珊瑚（高频）
        return listOf(
            Color(0xFFFF2E54) to Color(0xFFFF8A2B),
            Color(0xFF1D6BFF) to Color(0xFF38BDF8),
            Color(0xFF00F5D4) to Color(0xFF4CC9F0),
            Color(0xFFFF3CAC) to Color(0xFFA855F7),
            Color(0xFFFFD166) to Color(0xFFFF5E62),
        )
    }
    // 跟随封面模式：以封面主色/亮色为基点在 HSV 空间微幅色相偏移，区分不同频段同时统一氛围
    val baseArgb = android.graphics.Color.argb(
        255,
        (accentColor.red * 255f).toInt().coerceIn(0, 255),
        (accentColor.green * 255f).toInt().coerceIn(0, 255),
        (accentColor.blue * 255f).toInt().coerceIn(0, 255),
    )
    val hsv = FloatArray(3)
    android.graphics.Color.colorToHSV(baseArgb, hsv)
    val baseHue = hsv[0]
    val baseSat = hsv[1].coerceIn(0.42f, 0.92f)
    val baseVal = hsv[2].coerceIn(0.76f, 1.0f)
    fun shifted(hueOffset: Float, satMul: Float = 1f, valBoost: Float = 0f): Color {
        val h = ((baseHue + hueOffset) % 360f + 360f) % 360f
        val s = (baseSat * satMul).coerceIn(0.28f, 0.96f)
        val v = (baseVal + valBoost).coerceIn(0.72f, 1.0f)
        return Color(android.graphics.Color.HSVToColor(floatArrayOf(h, s, v)))
    }
    return listOf(
        shifted(-36f, 1.08f, 0.04f) to shifted(-16f, 0.95f, 0.12f),
        shifted(-14f, 1.02f, 0.02f) to shifted(8f, 0.90f, 0.10f),
        brightColor.copy(alpha = 1f) to shifted(0f, 0.72f, 0.16f),
        shifted(24f, 1.05f, 0.04f) to shifted(44f, 0.92f, 0.12f),
        shifted(52f, 0.96f, 0.08f) to shifted(28f, 0.80f, 0.15f),
    )
}

/**
 * 全屏歌词页内的「多频段丝绸极光波浪」实时频谱：
 * 1. 静音/暂停态：中央呈现一条两端渐隐的极细流光水平线；
 * 2. 播放态：将实时 FFT 划分为 5 个独立频段（底鼓/低中频/人声核心/中高频/高频），
 *    采用三栏小频谱同款高灵敏度动态底噪扣除 + 瞬态增强算法驱动，
 *    不同颜色对应不同频段的上下双向起伏；
 * 3. 每条频段由「半透明渐变薄纱填充 + 内层谐波丝线 + 外缘高光轮廓」组成，
 *    通过 BlendMode.Screen 叠加在交汇中心泛出通透白光核，左右边缘通过窗函数自然收尖归零。
 */
private class AuroraWaveDrawCache(
    private val bandCount: Int,
) {
    private var cachedWidth = Float.NaN
    private var cachedPalette: List<Pair<Color, Color>>? = null
    private var cachedDensity = Float.NaN

    var baseLineBrush: Brush? = null
        private set
    val fillBrushes = arrayOfNulls<Brush>(bandCount)
    val innerSilkBrushes1 = arrayOfNulls<Brush>(bandCount)
    val innerSilkBrushes2 = arrayOfNulls<Brush>(bandCount)
    val strokeBrushes = arrayOfNulls<Brush>(bandCount)
    var strokeMain: androidx.compose.ui.graphics.drawscope.Stroke? = null
        private set
    var strokeSilk: androidx.compose.ui.graphics.drawscope.Stroke? = null
        private set

    fun ensure(
        width: Float,
        density: Float,
        palette: List<Pair<Color, Color>>,
        bandSpecs: List<AuroraBandSpec>,
    ) {
        if (cachedWidth != width || cachedPalette !== palette) {
            cachedWidth = width
            cachedPalette = palette
            baseLineBrush = Brush.horizontalGradient(
                colorStops = arrayOf(
                    0.00f to Color.Transparent,
                    0.16f to palette[1].first.copy(alpha = 0.72f),
                    0.50f to Color.White,
                    0.84f to palette[4].first.copy(alpha = 0.72f),
                    1.00f to Color.Transparent,
                ),
                startX = 0f,
                endX = width,
            )
            for (b in 0 until bandCount) {
                val spec = bandSpecs[b]
                fillBrushes[b] = Brush.horizontalGradient(
                    colorStops = arrayOf(
                        0.00f to Color.Transparent,
                        0.15f to spec.primaryColor.copy(alpha = 0.72f),
                        0.50f to spec.secondaryColor,
                        0.85f to spec.primaryColor.copy(alpha = 0.72f),
                        1.00f to Color.Transparent,
                    ),
                    startX = 0f,
                    endX = width,
                )
                innerSilkBrushes1[b] = Brush.horizontalGradient(
                    colors = listOf(
                        Color.Transparent,
                        spec.secondaryColor.copy(alpha = 0.44f),
                        Color.White.copy(alpha = 0.36f),
                        spec.primaryColor.copy(alpha = 0.44f),
                        Color.Transparent,
                    ),
                    startX = 0f,
                    endX = width,
                )
                innerSilkBrushes2[b] = Brush.horizontalGradient(
                    colors = listOf(
                        Color.Transparent,
                        spec.primaryColor.copy(alpha = 0.32f),
                        spec.secondaryColor.copy(alpha = 0.38f),
                        Color.Transparent,
                    ),
                    startX = 0f,
                    endX = width,
                )
                strokeBrushes[b] = Brush.horizontalGradient(
                    colorStops = arrayOf(
                        0.00f to Color.Transparent,
                        0.14f to spec.primaryColor.copy(alpha = 0.82f),
                        0.50f to androidx.compose.ui.graphics.lerp(spec.secondaryColor, Color.White, 0.38f).copy(alpha = 0.94f),
                        0.86f to spec.primaryColor.copy(alpha = 0.82f),
                        1.00f to Color.Transparent,
                    ),
                    startX = 0f,
                    endX = width,
                )
            }
        }
        if (cachedDensity != density || strokeMain == null || strokeSilk == null) {
            cachedDensity = density
            strokeMain = androidx.compose.ui.graphics.drawscope.Stroke(width = 1.8f * density)
            strokeSilk = androidx.compose.ui.graphics.drawscope.Stroke(width = 0.95f * density)
        }
    }
}

private class FullScreenBarDrawCache(maxBars: Int) {
    val barPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    val peakPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    val reflectionPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    val barMatrix = android.graphics.Matrix()
    val barHeights = FloatArray(maxBars)
    val vocalGains = FloatArray(maxBars)
    val vocalTransientWeights = FloatArray(maxBars)

    private var cachedVocalCount = -1
    private var cachedTopArgb = 0
    private var cachedBottomMidArgb = 0
    private var cachedBottomArgb = 0
    private var cachedPeakArgb = 0
    private var barUnitShader: android.graphics.LinearGradient? = null

    private var cachedReflStartY = Float.NaN
    private var cachedReflEndY = Float.NaN
    private var cachedReflColorArgb = 0

    fun ensureVocalWeights(activeCount: Int) {
        if (cachedVocalCount == activeCount) return
        cachedVocalCount = activeCount
        for (i in 0 until activeCount) {
            val normPos = if (activeCount > 1) i.toFloat() / (activeCount - 1).toFloat() else 0.5f
            val vocalDistance = (normPos - 0.42f) / 0.26f
            val vocalBell = kotlin.math.exp((-vocalDistance * vocalDistance).toDouble()).toFloat()
            vocalGains[i] = 0.88f + 0.68f * vocalBell
            vocalTransientWeights[i] = 1.15f + 1.15f * vocalBell
        }
    }

    fun ensureBarShader(topColor: Color, bottomColor: Color, peakColor: Color): android.graphics.LinearGradient {
        val topArgb = topColor.toArgb()
        val bottomMidArgb = bottomColor.copy(alpha = 0.95f).toArgb()
        val bottomArgb = bottomColor.toArgb()
        val peakArgb = peakColor.toArgb()
        var shader = barUnitShader
        if (
            shader == null ||
            cachedTopArgb != topArgb ||
            cachedBottomMidArgb != bottomMidArgb ||
            cachedBottomArgb != bottomArgb
        ) {
            shader = android.graphics.LinearGradient(
                0f,
                0f,
                0f,
                1f,
                intArrayOf(topArgb, bottomMidArgb, bottomArgb),
                null,
                android.graphics.Shader.TileMode.CLAMP,
            )
            barUnitShader = shader
            barPaint.shader = shader
            cachedTopArgb = topArgb
            cachedBottomMidArgb = bottomMidArgb
            cachedBottomArgb = bottomArgb
        }
        if (cachedPeakArgb != peakArgb) {
            peakPaint.color = peakArgb
            cachedPeakArgb = peakArgb
        }
        return shader
    }

    fun ensureReflectionShader(startY: Float, endY: Float, bottomColor: Color) {
        val reflArgb = bottomColor.copy(alpha = 0.28f).toArgb()
        if (
            cachedReflStartY == startY &&
            cachedReflEndY == endY &&
            cachedReflColorArgb == reflArgb &&
            reflectionPaint.shader != null
        ) {
            return
        }
        cachedReflStartY = startY
        cachedReflEndY = endY
        cachedReflColorArgb = reflArgb
        reflectionPaint.shader = android.graphics.LinearGradient(
            0f,
            startY,
            0f,
            endY.coerceAtLeast(startY + 1f),
            reflArgb,
            android.graphics.Color.TRANSPARENT,
            android.graphics.Shader.TileMode.CLAMP,
        )
    }
}

private fun frameRateIndependentLerp(factorAt60Fps: Float, dtSeconds: Float): Float =
    (1.0 - Math.pow((1.0 - factorAt60Fps).coerceAtLeast(0.0001), (dtSeconds * 60f).toDouble())).toFloat()
        .coerceIn(0f, 1f)

@Composable
private fun FullScreenAuroraWaveSpectrumView(
    audioSpectrum: FloatArray,
    audioSpectrumState: androidx.compose.runtime.State<FloatArray>?,
    isPlaying: Boolean,
    brightColor: Color,
    accentColor: Color,
    followCoverColor: Boolean,
    topPadding: Dp,
    targetFps: Int = 0,
    vinylProgress: Float = 0f,
    resetTrigger: Any? = null,
    onDoubleTap: () -> Unit,
    onLongPress: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val subBandCount = 32
    val bandCount = 5
    val samplePoints = 96
    val waveHistorySize = 48
    LyricMotionFrameRateHint(enabled = isPlaying && (targetFps == 0 || targetFps >= 90))

    val smoothedBins = remember { FloatArray(subBandCount) }
    val binBaselines = remember { FloatArray(subBandCount) }
    val bandEnergies = remember { FloatArray(bandCount) }
    val bandPhases = remember { FloatArray(bandCount) { it * 1.35f } }
    // 每个频段维护一段向外传播的波前历史环形缓冲：声音在中心起伏后，能量波包向左右两侧连续流动扩散
    val bandWaveHistory = remember { Array(bandCount) { FloatArray(waveHistorySize) } }
    val waveHeadIndex = remember { androidx.compose.runtime.mutableIntStateOf(0) }
    val waveStepFraction = remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
    val animationTickState = remember { androidx.compose.runtime.mutableLongStateOf(0L) }

    val fillPath = remember { androidx.compose.ui.graphics.Path() }
    val strokePath = remember { androidx.compose.ui.graphics.Path() }
    val innerSilkPath1 = remember { androidx.compose.ui.graphics.Path() }
    val innerSilkPath2 = remember { androidx.compose.ui.graphics.Path() }
    val ysBuffer = remember { FloatArray(samplePoints + 1) }
    val drawCache = remember { AuroraWaveDrawCache(bandCount) }

    // 预计算与帧无关的窗函数与人声频段权重，消除每帧数百次 exp/sin 计算
    val edgeWindows = remember {
        FloatArray(samplePoints + 1) { s ->
            val u = s.toFloat() / samplePoints.toFloat()
            val edgeSin = kotlin.math.sin(u * Math.PI).toFloat().coerceAtLeast(0f)
            edgeSin * edgeSin
        }
    }
    val vocalGains = remember {
        FloatArray(subBandCount) { i ->
            val normPos = i.toFloat() / (subBandCount - 1).toFloat()
            val vocalDistance = (normPos - 0.42f) / 0.26f
            val vocalBell = kotlin.math.exp((-vocalDistance * vocalDistance).toDouble()).toFloat()
            0.88f + 0.68f * vocalBell
        }
    }
    val vocalTransientWeights = remember {
        FloatArray(subBandCount) { i ->
            val normPos = i.toFloat() / (subBandCount - 1).toFloat()
            val vocalDistance = (normPos - 0.42f) / 0.26f
            val vocalBell = kotlin.math.exp((-vocalDistance * vocalDistance).toDouble()).toFloat()
            1.15f + 1.15f * vocalBell
        }
    }

    var lastResetTrigger by remember { mutableStateOf(resetTrigger) }
    LaunchedEffect(resetTrigger) {
        if (lastResetTrigger != resetTrigger) {
            smoothedBins.fill(0f)
            binBaselines.fill(0f)
            bandEnergies.fill(0f)
            for (b in 0 until bandCount) bandWaveHistory[b].fill(0f)
            waveHeadIndex.intValue = 0
            waveStepFraction.floatValue = 0f
            lastResetTrigger = resetTrigger
        }
    }

    val latestIsPlaying by rememberUpdatedState(isPlaying)
    val latestSpectrum by rememberUpdatedState(audioSpectrum)
    val latestSpectrumState by rememberUpdatedState(audioSpectrumState)
    val latestTargetFps by rememberUpdatedState(targetFps)

    val palette = remember(followCoverColor, brightColor, accentColor) {
        buildAuroraPalette(
            followCoverColor = followCoverColor,
            brightColor = brightColor,
            accentColor = accentColor,
        )
    }

    val bandSpecs = remember(palette) {
        listOf(
            // 低频 / 鼓点：偏向左中、大幅向上主峰
            AuroraBandSpec(0.00f, 0.16f, 0.34f, 0.23f, -1f, 2.3f, 2.1f, 1.08f, palette[0].first, palette[0].second),
            // 低中频 / 节奏：偏向左中、向下错峰呼应
            AuroraBandSpec(0.14f, 0.34f, 0.41f, 0.25f, 1f, 2.8f, 2.5f, 0.96f, palette[1].first, palette[1].second),
            // 中频 / 人声核心：居中舒展、主丝带响应最灵敏
            AuroraBandSpec(0.30f, 0.58f, 0.52f, 0.27f, -1f, 3.2f, 3.0f, 1.05f, palette[2].first, palette[2].second),
            // 中高频 / 泛音与人声亮度：偏右中、向上与向下交错
            AuroraBandSpec(0.54f, 0.78f, 0.62f, 0.24f, 1f, 3.8f, 3.4f, 0.92f, palette[3].first, palette[3].second),
            // 高频 / 镲片与空气感：偏右轻盈细波
            AuroraBandSpec(0.74f, 1.00f, 0.70f, 0.22f, -1f, 4.6f, 3.9f, 0.80f, palette[4].first, palette[4].second),
        )
    }
    val spatialWeights = remember(bandSpecs) {
        Array(bandCount) { b ->
            val spec = bandSpecs[b]
            FloatArray(samplePoints + 1) { s ->
                val u = s.toFloat() / samplePoints.toFloat()
                val dist = (u - spec.centerPos) / spec.spread
                val spatialBell = kotlin.math.exp((-dist * dist).toDouble()).toFloat()
                0.24f + 0.76f * spatialBell
            }
        }
    }

    LaunchedEffect(Unit) {
        var lastTime = androidx.compose.runtime.withFrameNanos { it }
        var flowAccumSec = 0f
        // 固定传播步长（约 45 步/秒），保证 30/60/120fps 下波峰向两侧流动的速度完全一致
        val flowStepSec = 0.022f
        while (true) {
            val now = androidx.compose.runtime.withFrameNanos { it }
            val fpsCap = latestTargetFps
            if (fpsCap > 0) {
                val minIntervalNs = (1_000_000_000L / fpsCap) - 1_500_000L
                if (now - lastTime < minIntervalNs) continue
            }
            val dt = ((now - lastTime) / 1_000_000_000f).coerceIn(0.001f, 0.067f)
            lastTime = now

            val playing = latestIsPlaying
            val spectrum = latestSpectrumState?.value ?: latestSpectrum
            val effectiveLen = when {
                spectrum.isEmpty() -> 0
                spectrum.size >= 64 -> spectrum.size / 2
                else -> spectrum.size
            }

            val baseAlpha = frameRateIndependentLerp(0.08f, dt)
            val idleBaseDecay = Math.pow(0.85, (dt * 60f).toDouble()).toFloat()
            val binAttack = frameRateIndependentLerp(0.74f, dt)
            val binDecay = frameRateIndependentLerp(0.24f, dt)
            val bandAttack = frameRateIndependentLerp(0.68f, dt)
            val bandDecay = frameRateIndependentLerp(0.20f, dt)

            fun mergedBin(bin: Int): Float {
                val lv = spectrum[bin].coerceIn(0f, 1f)
                val rv = if (effectiveLen * 2 <= spectrum.size) spectrum[bin + effectiveLen].coerceIn(0f, 1f) else lv
                return maxOf(lv, rv)
            }

            var frameMin = 1f
            if (playing && effectiveLen > 0) {
                for (b in 0 until effectiveLen) {
                    val v = mergedBin(b)
                    if (v < frameMin) frameMin = v
                }
            } else {
                frameMin = 0f
            }
            val noiseFloor = (frameMin * 0.85f).coerceAtMost(0.45f)
            val invRange = 1f / (1f - noiseFloor).coerceAtLeast(0.25f)

            for (i in 0 until subBandCount) {
                val target = if (playing && effectiveLen > 0) {
                    val startBin = ((i * effectiveLen) / subBandCount).coerceIn(0, effectiveLen - 1)
                    val endBin = (((i + 1) * effectiveLen) / subBandCount)
                        .coerceAtLeast(startBin + 1)
                        .coerceAtMost(effectiveLen)
                    var peak = 0f
                    for (bin in startBin until endBin) {
                        val combined = mergedBin(bin)
                        if (combined > peak) peak = combined
                    }
                    val normalized = ((peak - noiseFloor) * invRange).coerceIn(0f, 1f)
                    val prevBase = binBaselines[i]
                    val nextBase = prevBase + (normalized - prevBase) * baseAlpha
                    binBaselines[i] = nextBase
                    val transientBoost = (normalized - nextBase).coerceAtLeast(0f)

                    val enhanced = (normalized * vocalGains[i] + transientBoost * vocalTransientWeights[i])
                        .coerceIn(0f, 1f)
                    Math.pow(enhanced.toDouble(), 1.25).toFloat()
                } else {
                    binBaselines[i] *= idleBaseDecay
                    0f
                }

                val prev = smoothedBins[i]
                val next = prev + (target - prev) * if (target >= prev) binAttack else binDecay
                smoothedBins[i] = if (next < 0.004f) 0f else next
            }

            // 聚合 5 个频段能量并推进各频段独立流动相位
            for (b in 0 until bandCount) {
                val spec = bandSpecs[b]
                val sIdx = (spec.startNorm * subBandCount).toInt().coerceIn(0, subBandCount - 1)
                val eIdx = (spec.endNorm * subBandCount).toInt().coerceIn(sIdx + 1, subBandCount)
                var peakE = 0f
                var avgE = 0f
                for (k in sIdx until eIdx) {
                    val v = smoothedBins[k]
                    if (v > peakE) peakE = v
                    avgE += v
                }
                avgE /= (eIdx - sIdx).coerceAtLeast(1)
                val combinedBand = (peakE * 0.65f + avgE * 0.35f).coerceIn(0f, 1f)
                val prevE = bandEnergies[b]
                val nextE = prevE + (combinedBand - prevE) * if (combinedBand >= prevE) bandAttack else bandDecay
                bandEnergies[b] = if (nextE < 0.003f) 0f else nextE
                bandPhases[b] += dt * (spec.phaseSpeed * (0.65f + bandEnergies[b] * 2.15f))
            }

            // 按固定时间步推进波前环形缓冲，让每个频段的起伏能量波包从中心持续向左右两侧流动
            flowAccumSec += dt
            var head = waveHeadIndex.intValue
            while (flowAccumSec >= flowStepSec) {
                flowAccumSec -= flowStepSec
                head = (head + 1) % waveHistorySize
                for (b in 0 until bandCount) {
                    bandWaveHistory[b][head] = bandEnergies[b]
                }
            }
            waveHeadIndex.intValue = head
            waveStepFraction.floatValue = (flowAccumSec / flowStepSec).coerceIn(0f, 1f)

            animationTickState.longValue = now
        }
    }

    val vp = vinylProgress.coerceIn(0f, 1f)
    val startPad = (20f + 8f * vp).dp
    val endPad = (20f - 6f * vp).dp
    val topPad = topPadding + (8f + 18f * vp).dp
    val bottomPad = (20f + 22f * vp).dp

    val latestOnDoubleTap by rememberUpdatedState(onDoubleTap)
    val latestOnLongPress by rememberUpdatedState(onLongPress)
    Box(
        modifier = modifier
            .pointerInput(Unit) {
                detectTapGestures(
                    onDoubleTap = { latestOnDoubleTap() },
                    onLongPress = { latestOnLongPress() },
                )
            }
            .padding(
                start = startPad,
                end = endPad,
                top = topPad,
                bottom = bottomPad,
            ),
        contentAlignment = Alignment.Center,
    ) {
        androidx.compose.foundation.Canvas(modifier = Modifier.fillMaxSize()) {
            @Suppress("UNUSED_VARIABLE")
            val tick = animationTickState.longValue
            val width = size.width
            val height = size.height
            if (width <= 4f || height <= 4f) return@Canvas

            drawCache.ensure(width = width, density = density, palette = palette, bandSpecs = bandSpecs)

            val centerY = height * 0.50f
            val maxHalfAmp = (height * 0.42f).coerceAtLeast(24.dp.toPx())
            val baseLinePx = 1.15f * density
            val strokeMain = drawCache.strokeMain ?: return@Canvas
            val strokeSilk = drawCache.strokeSilk ?: return@Canvas

            // 1. 静音/基础水平发光细线（两端渐隐至透明）
            var totalEnergy = 0f
            var maxWaveEnergy = 0f
            for (b in 0 until bandCount) {
                totalEnergy += bandEnergies[b]
                if (bandEnergies[b] > maxWaveEnergy) maxWaveEnergy = bandEnergies[b]
                val hist = bandWaveHistory[b]
                for (h in 0 until waveHistorySize step 4) {
                    if (hist[h] > maxWaveEnergy) maxWaveEnergy = hist[h]
                }
            }
            val avgEnergy = (totalEnergy / bandCount).coerceIn(0f, 1f)
            val baseLineAlpha = (0.42f + maxOf(avgEnergy, maxWaveEnergy * 0.6f) * 0.45f).coerceIn(0.38f, 0.88f)
            drawCache.baseLineBrush?.let { baseBrush ->
                drawLine(
                    brush = baseBrush,
                    start = Offset(0f, centerY),
                    end = Offset(width, centerY),
                    strokeWidth = baseLinePx,
                    alpha = baseLineAlpha,
                    blendMode = BlendMode.Screen,
                )
            }

            if (maxWaveEnergy <= 0.003f) return@Canvas

            val invSamplePoints = 1f / samplePoints.toFloat()
            val stepX = width * invSamplePoints
            val headIdx = waveHeadIndex.intValue
            val subStepFrac = waveStepFraction.floatValue
            // 从频段中心到最远边缘对应的传播延迟步数，让波峰起伏后清晰流向左右两侧并柔顺消散
            val flowSpanSteps = (waveHistorySize - 3).toFloat()

            // 2. 绘制 5 个独立频段的丝绸极光波浪（声音起伏后沿左右双向流动扩散）
            for (b in 0 until bandCount) {
                val energy = bandEnergies[b]
                val history = bandWaveHistory[b]
                var bandHasSignal = energy > 0.004f
                if (!bandHasSignal) {
                    for (h in 0 until waveHistorySize step 3) {
                        if (history[h] > 0.004f) {
                            bandHasSignal = true
                            break
                        }
                    }
                }
                if (!bandHasSignal) continue
                val spec = bandSpecs[b]
                val phase = bandPhases[b]
                val bandSpatialWeights = spatialWeights[b]
                val piFreqPrimary = (Math.PI * (spec.freqCycles * 1.45f)).toFloat()
                val piFreqHarmonic = (Math.PI * (spec.freqCycles * 2.35f)).toFloat()
                val harmonicPhase = phase * 1.38f
                val spanNorm = spec.endNorm - spec.startNorm
                val ampScale = spec.direction * spec.amplitudeWeight * maxHalfAmp

                // 在 96 个采样点上计算当前频段的连续起伏与向两侧扩散的流动波形
                for (s in 0..samplePoints) {
                    val u = s * invSamplePoints
                    val distFromCenter = kotlin.math.abs(u - spec.centerPos)

                    // 采样向外传播的延迟能量波包：中心处实时响应，越靠两侧越呈现刚刚起伏向外流动的波峰
                    val delaySteps = (distFromCenter * 1.55f * flowSpanSteps + subStepFrac)
                        .coerceIn(0f, flowSpanSteps)
                    val step0 = delaySteps.toInt()
                    val step1 = (step0 + 1).coerceAtMost(waveHistorySize - 1)
                    val frac = delaySteps - step0
                    val idx0 = (headIdx - step0 + waveHistorySize) % waveHistorySize
                    val idx1 = (headIdx - step1 + waveHistorySize) % waveHistorySize
                    val propagatedEnergy = history[idx0] * (1f - frac) + history[idx1] * frac

                    // 从该频段区间内插值取局部真实 FFT 细节，增强每一处峰谷的瞬态响应
                    val binPos = (spec.startNorm + u * spanNorm) * (subBandCount - 1)
                    val b0 = binPos.toInt().coerceIn(0, subBandCount - 1)
                    val b1 = (b0 + 1).coerceIn(0, subBandCount - 1)
                    val bf = binPos - b0
                    val localBin = smoothedBins[b0] * (1f - bf) + smoothedBins[b1] * bf

                    // 双向外行波（distFromCenter * k - phase）：波纹严格从频段中心同时向左右两边滑行流动
                    val wavePrimary = kotlin.math.sin((distFromCenter * piFreqPrimary - phase).toDouble()).toFloat()
                    val waveHarmonic = kotlin.math.sin((distFromCenter * piFreqHarmonic - harmonicPhase).toDouble()).toFloat()
                    val shapedWave = 0.56f + 0.30f * wavePrimary + 0.14f * waveHarmonic

                    // 融合「向外流动的传播波包」与「中心瞬态起伏」
                    val centerBlend = (1f - (distFromCenter * 2.2f).coerceIn(0f, 1f))
                    val combinedEnergy = propagatedEnergy * 0.72f +
                        energy * (0.14f + 0.14f * centerBlend) +
                        localBin * 0.18f * (0.45f + 0.55f * centerBlend)

                    val signedDisplacement = edgeWindows[s] *
                        (0.45f + 0.55f * bandSpatialWeights[s]) *
                        shapedWave *
                        combinedEnergy *
                        ampScale
                    ysBuffer[s] = centerY + signedDisplacement
                }

                // 组装主丝绸填充路径与轮廓路径
                fillPath.reset()
                strokePath.reset()
                innerSilkPath1.reset()
                innerSilkPath2.reset()

                fillPath.moveTo(0f, centerY)
                strokePath.moveTo(0f, ysBuffer[0])
                innerSilkPath1.moveTo(0f, centerY)
                innerSilkPath2.moveTo(0f, centerY)

                for (s in 1..samplePoints) {
                    val x = s * stepX
                    val y = ysBuffer[s]
                    val dy = y - centerY
                    fillPath.lineTo(x, y)
                    strokePath.lineTo(x, y)
                    // 两条内层丝绸细丝（0.66x 振幅与 -0.32x 反向柔和镜像波，形成多层薄纱交织感）
                    innerSilkPath1.lineTo(x, centerY + dy * 0.66f)
                    innerSilkPath2.lineTo(x, centerY - dy * 0.32f)
                }
                fillPath.lineTo(width, centerY)
                fillPath.close()

                val fillAlphaTop = (0.34f + energy * 0.24f).coerceIn(0.24f, 0.58f)

                // A. 半透明薄纱丝带主体填充
                drawCache.fillBrushes[b]?.let { fillBrush ->
                    drawPath(
                        path = fillPath,
                        brush = fillBrush,
                        alpha = fillAlphaTop,
                        blendMode = BlendMode.Screen,
                    )
                }

                // B. 内层细微丝绸谐波线条（叠加层次）
                drawCache.innerSilkBrushes1[b]?.let { brush1 ->
                    drawPath(
                        path = innerSilkPath1,
                        brush = brush1,
                        style = strokeSilk,
                        blendMode = BlendMode.Screen,
                    )
                }
                drawCache.innerSilkBrushes2[b]?.let { brush2 ->
                    drawPath(
                        path = innerSilkPath2,
                        brush = brush2,
                        style = strokeSilk,
                        blendMode = BlendMode.Screen,
                    )
                }

                // C. 波峰外缘高光主轮廓线
                drawCache.strokeBrushes[b]?.let { strokeBrush ->
                    drawPath(
                        path = strokePath,
                        brush = strokeBrush,
                        style = strokeMain,
                        blendMode = BlendMode.Screen,
                    )
                }
            }
        }
    }
}

/**
 * 全屏歌词页内的全屏实时柱状频谱可视化：
 * 算法移植自 OrBitPlayer 的 PowerampSpectrumVisualizer（BARS_WITH_PEAKS）：
 * 1. 基于容器真实宽度与用户可调单条宽度的自适应满宽柱数（最多 160 根）；
 * 2. V-Sync withFrameNanos 帧率无关物理追踪：Attack 极速爆发 (exp(-36*dt))，Decay 阻尼缓降 (exp(-14*dt))；
 * 3. Poweramp 经典悬浮顶峰缓降物理：顶峰滞留 120ms + 自由落体重力加速度 (2.4*dt)，支持开关；
 * 4. 支持底部柔和镜像倒影开关，封面最亮色渐变渲染；
 * 5. 横屏调出黑胶转盘时平滑调整上下边距与视觉基线，与右侧黑胶唱片保持同一水平重心。
 */
@Composable
private fun FullScreenBarSpectrumView(
    audioSpectrum: FloatArray,
    audioSpectrumState: androidx.compose.runtime.State<FloatArray>?,
    isPlaying: Boolean,
    brightColor: Color,
    accentColor: Color,
    topPadding: Dp,
    barWidthDp: Float = 7.5f,
    showPeakCaps: Boolean = true,
    showReflection: Boolean = true,
    targetFps: Int = 0,
    vinylProgress: Float = 0f,
    resetTrigger: Any? = null,
    onDoubleTap: () -> Unit,
    onLongPress: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val maxBars = 160
    LyricMotionFrameRateHint(enabled = isPlaying && (targetFps == 0 || targetFps >= 90))
    val displayBars = remember { FloatArray(maxBars) }
    val displayPeaks = remember { FloatArray(maxBars) }
    val peakVelocities = remember { FloatArray(maxBars) }
    val peakHoldTimes = remember { FloatArray(maxBars) }
    val barBaselines = remember { FloatArray(maxBars) }
    val drawCache = remember { FullScreenBarDrawCache(maxBars) }
    val animationTickState = remember { androidx.compose.runtime.mutableLongStateOf(0L) }

    var lastResetTrigger by remember { mutableStateOf(resetTrigger) }
    LaunchedEffect(resetTrigger) {
        if (lastResetTrigger != resetTrigger) {
            displayBars.fill(0f)
            displayPeaks.fill(0f)
            peakVelocities.fill(0f)
            peakHoldTimes.fill(0f)
            barBaselines.fill(0f)
            lastResetTrigger = resetTrigger
        }
    }

    val latestIsPlaying by rememberUpdatedState(isPlaying)
    val latestSpectrum by rememberUpdatedState(audioSpectrum)
    val latestSpectrumState by rememberUpdatedState(audioSpectrumState)
    val latestTargetFps by rememberUpdatedState(targetFps)

    val topBarColor = remember(brightColor) {
        androidx.compose.ui.graphics.lerp(brightColor.copy(alpha = 1f), Color.White, 0.22f)
    }
    val bottomBarColor = remember(brightColor, accentColor) {
        androidx.compose.ui.graphics.lerp(brightColor.copy(alpha = 1f), accentColor.copy(alpha = 1f), 0.30f)
            .copy(alpha = 0.85f)
    }
    val peakCapColor = remember(brightColor) {
        androidx.compose.ui.graphics.lerp(brightColor.copy(alpha = 1f), Color.White, 0.55f)
    }

    val vp = vinylProgress.coerceIn(0f, 1f)
    val startPad = (24f + 4f * vp).dp
    val endPad = (24f - 10f * vp).dp
    val topPad = topPadding + (10f + 26f * vp).dp
    val bottomPad = (24f + 42f * vp).dp

    androidx.compose.foundation.layout.BoxWithConstraints(
        modifier = modifier
            .pointerInput(Unit) {
                detectTapGestures(
                    onDoubleTap = { onDoubleTap() },
                )
            }
            .padding(
                start = startPad,
                end = endPad,
                top = topPad,
                bottom = bottomPad,
            ),
        contentAlignment = Alignment.Center,
    ) {
        val clampedBarWidthDp = barWidthDp.coerceIn(3f, 16f)
        val spacingDp = (clampedBarWidthDp * 0.35f).coerceIn(1.5f, 5.0f)
        val barStepDp = clampedBarWidthDp + spacingDp
        val availableWidthDp = maxWidth.value
        val dynamicCount = if (availableWidthDp > 0f) {
            ((availableWidthDp + spacingDp) / barStepDp).toInt().coerceIn(14, maxBars)
        } else {
            48
        }
        val currentDynamicCount by rememberUpdatedState(dynamicCount)
        val latestShowPeakCaps by rememberUpdatedState(showPeakCaps)
        val latestShowReflection by rememberUpdatedState(showReflection)

        LaunchedEffect(Unit) {
            var lastTime = androidx.compose.runtime.withFrameNanos { it }
            while (true) {
                val now = androidx.compose.runtime.withFrameNanos { it }
                val fpsCap = latestTargetFps
                if (fpsCap > 0) {
                    val minIntervalNs = (1_000_000_000L / fpsCap) - 1_500_000L
                    if (now - lastTime < minIntervalNs) continue
                }
                val dt = ((now - lastTime) / 1_000_000_000f).coerceIn(0.001f, 0.067f)
                lastTime = now

                val playing = latestIsPlaying
                val spectrum = latestSpectrumState?.value ?: latestSpectrum
                val activeCount = currentDynamicCount
                val effectiveLen = when {
                    spectrum.isEmpty() -> 0
                    spectrum.size >= 64 -> spectrum.size / 2
                    else -> spectrum.size
                }

                drawCache.ensureVocalWeights(activeCount)
                val vocalGains = drawCache.vocalGains
                val vocalTransientWeights = drawCache.vocalTransientWeights
                val baseAlpha = frameRateIndependentLerp(0.08f, dt)
                val idleBaseDecay = Math.pow(0.85, (dt * 60f).toDouble()).toFloat()
                val attackAlpha = frameRateIndependentLerp(0.78f, dt)
                val decayAlpha = frameRateIndependentLerp(0.30f, dt)

                fun mergedBin(bin: Int): Float {
                    val lv = spectrum[bin].coerceIn(0f, 1f)
                    val rv = if (effectiveLen * 2 <= spectrum.size) spectrum[bin + effectiveLen].coerceIn(0f, 1f) else lv
                    return maxOf(lv, rv)
                }

                // 复用三栏小频谱算法：计算当前帧动态底噪基线，扣除常驻底噪并拉开高低起伏落差
                var frameMin = 1f
                if (playing && effectiveLen > 0) {
                    for (b in 0 until effectiveLen) {
                        val v = mergedBin(b)
                        if (v < frameMin) frameMin = v
                    }
                } else {
                    frameMin = 0f
                }
                val noiseFloor = (frameMin * 0.85f).coerceAtMost(0.45f)
                val invRange = 1f / (1f - noiseFloor).coerceAtLeast(0.25f)

                for (i in 0 until activeCount) {
                    val targetMag = if (playing && effectiveLen > 0) {
                        val startBin = ((i * effectiveLen) / activeCount).coerceIn(0, effectiveLen - 1)
                        val endBin = (((i + 1) * effectiveLen) / activeCount)
                            .coerceAtLeast(startBin + 1)
                            .coerceAtMost(effectiveLen)
                        var peak = 0f
                        for (bin in startBin until endBin) {
                            val combined = mergedBin(bin)
                            if (combined > peak) peak = combined
                        }

                        // 扣除帧内底噪并做动态拉伸，避免柱子整体浮在半空显得平缓
                        val normalized = ((peak - noiseFloor) * invRange).coerceIn(0f, 1f)

                        // 跟踪单柱慢速能量基线，提取人声开口/咬字与鼓点带来的瞬态跃变
                        val prevBaseline = barBaselines[i]
                        val nextBaseline = prevBaseline + (normalized - prevBaseline) * baseAlpha
                        barBaselines[i] = nextBaseline
                        val transientBoost = (normalized - nextBaseline).coerceAtLeast(0f)

                        val enhanced = (normalized * vocalGains[i] + transientBoost * vocalTransientWeights[i])
                            .coerceIn(0f, 1f)
                        // 幂次对比度扩张：低谷压低、波峰拉高，波动层次更分明
                        Math.pow(enhanced.toDouble(), 1.28).toFloat()
                    } else {
                        barBaselines[i] = barBaselines[i] * idleBaseDecay
                        0f
                    }

                    // 帧率无关的快攻利落追踪（60fps 等价上升 0.78 / 回落 0.30）
                    val prev = displayBars[i]
                    val next = prev + (targetMag - prev) * if (targetMag >= prev) attackAlpha else decayAlpha
                    displayBars[i] = if (next < 0.005f) 0f else next

                    // 悬浮顶峰小块物理：滞留 120ms + 自由落体重力加速度 2.4*dt
                    val currentBar = displayBars[i]
                    if (currentBar >= displayPeaks[i]) {
                        displayPeaks[i] = currentBar
                        peakVelocities[i] = 0f
                        peakHoldTimes[i] = 0.12f
                    } else {
                        if (peakHoldTimes[i] > 0f) {
                            peakHoldTimes[i] -= dt
                        } else {
                            peakVelocities[i] += 2.4f * dt
                            displayPeaks[i] = (displayPeaks[i] - peakVelocities[i] * dt).coerceAtLeast(currentBar)
                        }
                    }
                    if (displayPeaks[i] < 0.005f) displayPeaks[i] = 0f
                }

                animationTickState.longValue = now
            }
        }

        androidx.compose.foundation.Canvas(modifier = Modifier.fillMaxSize()) {
            @Suppress("UNUSED_VARIABLE")
            val tick = animationTickState.longValue
            val count = dynamicCount
            if (count <= 0) return@Canvas

            val totalW = size.width
            val totalH = size.height
            if (totalW <= 0f || totalH <= 0f) return@Canvas
            val spacing = spacingDp * density
            val barW = ((totalW - (count - 1) * spacing) / count).coerceAtLeast(1.5f)
            val step = barW + spacing
            val capHeight = (clampedBarWidthDp * 0.34f).coerceIn(2.0f, 4.2f) * density
            val cornerPx = (clampedBarWidthDp * 0.26f).coerceIn(1.2f, 4.5f) * density
            val minBarH = 3f * density
            val capGap = 2f * density
            val reflGap = 3f * density

            // 开启倒影时主柱占 82% 高度、下方 18% 为倒影；关闭倒影时主柱拉满至 96%
            val baselineY = if (latestShowReflection) totalH * 0.82f else totalH * 0.96f
            val maxBarH = (baselineY - capHeight - 4f * density).coerceAtLeast(16f * density)

            val nativeCanvas = drawContext.canvas.nativeCanvas
            val barShader = drawCache.ensureBarShader(topBarColor, bottomBarColor, peakCapColor)
            val barPaint = drawCache.barPaint
            val barMatrix = drawCache.barMatrix
            val barHeights = drawCache.barHeights

            // Pass 1: 批量绘制全部主柱体（复用单个 LinearGradient + LocalMatrix，彻底消除每帧最多 160 次 Shader 分配）
            for (i in 0 until count) {
                val barH = (displayBars[i] * maxBarH).coerceAtLeast(minBarH)
                barHeights[i] = barH
                val x = i * step
                val y = baselineY - barH
                barMatrix.setScale(1f, barH)
                barMatrix.postTranslate(0f, y)
                barShader.setLocalMatrix(barMatrix)
                nativeCanvas.drawRoundRect(x, y, x + barW, baselineY, cornerPx, cornerPx, barPaint)
            }

            // Pass 2: 批量绘制全部悬浮缓降峰值帽（同一纯色 Paint）
            if (latestShowPeakCaps) {
                val peakPaint = drawCache.peakPaint
                for (i in 0 until count) {
                    val peak = displayPeaks[i]
                    if (peak > 0.04f) {
                        val barH = barHeights[i]
                        val peakH = (peak * maxBarH).coerceAtLeast(barH)
                        val peakY = (baselineY - peakH - capHeight - capGap).coerceAtLeast(0f)
                        val x = i * step
                        nativeCanvas.drawRoundRect(x, peakY, x + barW, peakY + capHeight, cornerPx, cornerPx, peakPaint)
                    }
                }
            }

            // Pass 3: 批量绘制全部底部柔和镜像倒影（同一渐变 Paint）
            if (latestShowReflection) {
                val reflTop = baselineY + reflGap
                val maxReflH = (totalH - reflTop).coerceAtLeast(0f)
                if (maxReflH > 1f) {
                    drawCache.ensureReflectionShader(reflTop, totalH, bottomBarColor)
                    val reflPaint = drawCache.reflectionPaint
                    for (i in 0 until count) {
                        val reflectionH = (barHeights[i] * 0.22f).coerceAtMost(maxReflH)
                        if (reflectionH > 1f) {
                            val x = i * step
                            nativeCanvas.drawRoundRect(x, reflTop, x + barW, reflTop + reflectionH, cornerPx, cornerPx, reflPaint)
                        }
                    }
                }
            }
        }
    }
}

/**
 * 全屏歌词页黑胶旋转浮层：
 * 1. 细腻过渡动画：封面从左上角原位沿柔和弧线飞移至右侧目标位置，尺寸同步放大，形状由圆角方形平滑变形为正圆；
 * 2. 黑胶背景：使用 heijiao.png（ic_vinyl_disc），随进度缩放淡入并与圆形封面同轴同步旋转；
 * 3. 精准回正转速：按歌曲总时长计算整数圈数（约 22 秒/圈），由实时播放进度推演角度，保证歌曲结束时封面严格回正至 0°；
 * 4. 退出黑胶模式时，沿最短路径平滑回正至 0° 并飞回左上角恢复方形。
 */
@Composable
private fun LyricVinylDiscOverlay(
    coverPath: String?,
    title: String,
    positionMs: Long,
    totalDurationMs: Long,
    isPlaying: Boolean,
    vinylProgress: Float,
    spectrumMode: Boolean = false,
    coverAlpha: Float = 1f,
    coverScale: Float = 0.73f,
    containerSizePx: androidx.compose.ui.unit.IntSize,
    containerRootOrigin: Offset,
    sourceCoverRectInRoot: PlayerLyricsRect?,
    onToggleVinyl: () -> Unit,
) {
    val density = LocalDensity.current
    val safeDurationMs = totalDurationMs.coerceAtLeast(1_000L)
    // 以每圈约 22 秒为基准取最近整数圈数，使 t = totalDurationMs 时恰好转完整数圈回到 0°
    val totalRotations = remember(safeDurationMs) {
        kotlin.math.round(safeDurationMs.toDouble() / 22_000.0).toInt().coerceAtLeast(1)
    }

    // 高帧率时间插值器：在外部 positionMs 回调之间按实际帧间隔平滑推进，暂停或拖动进度条时立即同步
    var anchorPositionMs by remember(safeDurationMs) { mutableStateOf(positionMs.coerceIn(0L, safeDurationMs)) }
    var anchorNanoTime by remember(safeDurationMs) { mutableStateOf(System.nanoTime()) }
    var livePositionMs by remember(safeDurationMs) { mutableStateOf(positionMs.coerceIn(0L, safeDurationMs)) }

    LaunchedEffect(positionMs, isPlaying, safeDurationMs) {
        val clamped = positionMs.coerceIn(0L, safeDurationMs)
        anchorPositionMs = clamped
        anchorNanoTime = System.nanoTime()
        livePositionMs = clamped
    }

    LaunchedEffect(isPlaying, safeDurationMs) {
        if (!isPlaying) return@LaunchedEffect
        while (true) {
            androidx.compose.runtime.withFrameNanos { now ->
                val elapsedMs = ((now - anchorNanoTime) / 1_000_000L).coerceAtLeast(0L)
                livePositionMs = (anchorPositionMs + elapsedMs).coerceIn(0L, safeDurationMs)
            }
        }
    }

    val rawDegrees = remember(livePositionMs, safeDurationMs, totalRotations) {
        val fraction = (livePositionMs.toDouble() / safeDurationMs.toDouble()).coerceIn(0.0, 1.0)
        ((fraction * totalRotations * 360.0) % 360.0).toFloat()
    }
    // 展开/收起过渡时沿最短角路径平滑回正到 0°（例如 350° 回正走 +10° 而非倒转 350°）
    val displayRotationDeg = remember(rawDegrees, vinylProgress) {
        if (vinylProgress >= 0.999f) {
            rawDegrees
        } else {
            val shortestFromZero = if (rawDegrees > 180f) rawDegrees - 360f else rawDegrees
            shortestFromZero * vinylProgress
        }
    }

    val defaultSourceSizePx = with(density) { 73.dp.toPx() }
    val originSizePx = sourceCoverRectInRoot?.let {
        minOf(it.right - it.left, it.bottom - it.top).takeIf { s -> s > 1f }
    } ?: defaultSourceSizePx
    val originCenterX = sourceCoverRectInRoot?.let {
        ((it.left + it.right) * 0.5f) - containerRootOrigin.x
    } ?: with(density) { (18.dp + 36.5.dp).toPx() }
    val originCenterY = sourceCoverRectInRoot?.let {
        ((it.top + it.bottom) * 0.5f) - containerRootOrigin.y
    } ?: with(density) { (8.dp + 36.5.dp).toPx() }

    val widthPx = containerSizePx.width.toFloat()
    val heightPx = containerSizePx.height.toFloat()
    val isLandscape = widthPx > heightPx

    // 目标中心：
    // 横屏频谱模式下悬停在右上方红圈位置（右侧 75%、垂直 34%），不压缩下方满屏频谱；
    // 横屏歌词模式下落在右侧 72%、垂直 48%；
    // 竖屏频谱模式下落在中上部 31%，不压缩下方满屏频谱。
    val targetCenterX = if (isLandscape) {
        if (spectrumMode) widthPx * 0.75f else widthPx * 0.72f
    } else {
        widthPx * 0.50f
    }
    val targetCenterY = if (isLandscape) {
        if (spectrumMode) heightPx * 0.34f else heightPx * 0.48f
    } else {
        if (spectrumMode) heightPx * 0.31f else heightPx * 0.46f
    }

    val minDiscPx = with(density) { (if (spectrumMode) 170.dp else 210.dp).toPx() }
    val maxDiscPx = with(density) { (if (spectrumMode) 300.dp else 376.dp).toPx() }
    val targetDiscDiameterPx = (if (isLandscape) {
        if (spectrumMode) {
            minOf(heightPx * 0.42f, widthPx * 0.27f)
        } else {
            minOf(heightPx * 0.56f, widthPx * 0.36f)
        }
    } else {
        if (spectrumMode) {
            minOf(widthPx * 0.58f, heightPx * 0.30f)
        } else {
            minOf(widthPx * 0.72f, heightPx * 0.42f)
        }
    }).coerceIn(minDiscPx, maxDiscPx)
    // 圆形封面直径相对黑胶底座外径的比例（默认 73%，最大 100% 完全覆盖底座，底座本身尺寸不变）
    val targetCoverDiameterPx = targetDiscDiameterPx * coverScale.coerceIn(0.73f, 1.0f)

    // 细腻弧线位移 + 尺寸插值 + 方形圆角(10dp)平滑变形为正圆(50%)
    val arcOffsetY = kotlin.math.sin(vinylProgress * Math.PI).toFloat() * with(density) { 18.dp.toPx() }
    val currentCenterX = originCenterX + (targetCenterX - originCenterX) * vinylProgress
    val currentCenterY = originCenterY + (targetCenterY - originCenterY) * vinylProgress + arcOffsetY
    val currentCoverSizePx = originSizePx + (targetCoverDiameterPx - originSizePx) * vinylProgress
    val startCornerPx = with(density) { 10.dp.toPx() }
    val currentCornerPx = startCornerPx + (currentCoverSizePx * 0.5f - startCornerPx) * vinylProgress

    val discReveal = ((vinylProgress - 0.14f) / 0.86f).coerceIn(0f, 1f)
    val currentDiscDiameterPx = targetDiscDiameterPx * (0.62f + 0.38f * discReveal)
    val currentDiscDiameterDp = with(density) { currentDiscDiameterPx.toDp() }
    val currentCoverSizeDp = with(density) { currentCoverSizePx.toDp() }
    val currentCornerDp = with(density) { currentCornerPx.toDp() }

    val resolvedCoverAlpha = coverAlpha.coerceIn(0.15f, 1.0f)
    val animatedCoverAlpha = 1f - (1f - resolvedCoverAlpha) * vinylProgress.coerceIn(0f, 1f)

    Box(modifier = Modifier.fillMaxSize()) {
        // 1. 黑胶唱片底盘（heijiao.png），随进度柔和缩放淡入并与封面同轴旋转
        if (discReveal > 0.005f) {
            Box(
                modifier = Modifier
                    .size(currentDiscDiameterDp)
                    .graphicsLayer {
                        translationX = currentCenterX - currentDiscDiameterPx * 0.5f
                        translationY = currentCenterY - currentDiscDiameterPx * 0.5f
                        rotationZ = displayRotationDeg
                        alpha = discReveal * resolvedCoverAlpha
                        shadowElevation = 24f * discReveal * resolvedCoverAlpha
                        shape = androidx.compose.foundation.shape.CircleShape
                        clip = false
                    }
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onToggleVinyl,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Image(
                    painter = painterResource(R.drawable.ic_vinyl_disc),
                    contentDescription = null,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }

        // 2. 变形飞行中的专辑封面（从左上角圆角方形无缝变形为黑胶中央正圆并同步旋转）
        Box(
            modifier = Modifier
                .size(currentCoverSizeDp)
                .graphicsLayer {
                    translationX = currentCenterX - currentCoverSizePx * 0.5f
                    translationY = currentCenterY - currentCoverSizePx * 0.5f
                    rotationZ = displayRotationDeg
                    alpha = animatedCoverAlpha
                }
                .clip(RoundedCornerShape(currentCornerDp))
                .background(Color.White.copy(alpha = 0.10f))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onToggleVinyl,
                ),
            contentAlignment = Alignment.Center,
        ) {
            if (!coverPath.isNullOrBlank()) {
                CrossfadeAlbumArt(
                    key = coverPath,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop,
                    lowResSize = 256,
                    hiResSize = 640,
                    fadeMillis = 120,
                    holdPreviousOnKeyChange = true,
                    priority = com.rawsmusic.core.ui.widget.bitmaps.BitmapRequest.Priority.LOADING_WIDGET,
                )
            } else {
                Text("*", color = Color.White.copy(alpha = 0.5f), fontSize = 22.sp)
            }
        }
    }
}
