package com.rawsmusic.core.ui.scene

import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import com.rawsmusic.module.data.prefs.AppPreferences
import com.rawsmusic.module.data.prefs.BottomBarMaterial
import com.rawsmusic.module.data.prefs.PersonalizationPreferences
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.zIndex
import com.rawsmusic.core.ui.R
import com.rawsmusic.core.common.utils.AppLogger
import com.rawsmusic.core.ui.widget.virtuallist.LocalReferenceLibraryBodyRender
import com.rawsmusic.core.ui.widget.virtuallist.LocalReferenceLibraryProviderIdentity
import com.rawsmusic.core.ui.widget.virtuallist.LocalReferenceLibraryProviderRegistry
import com.rawsmusic.core.ui.widget.virtuallist.LocalReferenceLibraryProviderScene
import com.rawsmusic.core.ui.widget.virtuallist.LocalReferenceLibraryProviderPublicationOnly
import com.rawsmusic.core.ui.widget.virtuallist.LocalReferenceRetainedVirtualListProvider
import com.rawsmusic.core.ui.widget.virtuallist.ReferenceLibraryProviderRegistry
import com.rawsmusic.core.ui.widget.virtuallist.ComposeReferenceLibraryProviderBody
import com.rawsmusic.core.ui.widget.virtuallist.ComposeReferencePreparedCustomPopulation
import com.rawsmusic.core.ui.widget.virtuallist.ComposeReferencePreparedOrdinaryPopulation
import com.rawsmusic.core.ui.widget.virtuallist.ComposeReferencePreparedPersistentHeader
import com.rawsmusic.core.ui.widget.virtuallist.LocalVirtualListPersistentRuntime
import com.rawsmusic.core.ui.widget.virtuallist.LocalVirtualListPresentationHostExternal
import com.rawsmusic.core.ui.widget.virtuallist.ReferenceLibraryPresentationHostBackend
import com.rawsmusic.core.ui.widget.virtuallist.VirtualListPresentationHostBackend
import com.rawsmusic.core.ui.widget.virtuallist.virtualListPresentationHost
import com.rawsmusic.core.ui.widget.virtuallist.VirtualListPersistentRuntime
import com.rawsmusic.core.ui.systemui.rawStableStatusBarTopPadding
import dev.chrisbanes.haze.hazeSource
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** True only for the retained provider/layout population inside the single library owner. */
internal val LocalReferenceRetainedLibraryPopulation = staticCompositionLocalOf { false }

/**
 * Compose only the destination TopNav shell for a retained HOME/category handoff.
 *
 * The persistent host keeps the source controller mounted for the whole GenericPivot so its input
 * and list provider identity remain stable. reference player still has both retained scene layout child states
 * available during the handoff, however, so Raw composes one lightweight destination-chrome pass
 * beneath the source chrome. Pages must return before publishing/rendering their list body when
 * this flag is true.
 */
internal val LocalReferenceLibraryTopChromeOverlayOnly = staticCompositionLocalOf { false }

internal val ReferenceLibraryScenes: Set<NavScene> = setOf(
    NavScene.SONG_STATS,
    NavScene.LIBRARY_ANALYSIS_DETAIL,
    NavScene.HOME,
    NavScene.SONGS,
    NavScene.FOLDERS,
    NavScene.FOLDER_HIERARCHY,
    NavScene.FOLDER_DETAIL,
    NavScene.ALBUMS,
    NavScene.ALBUM_DETAIL,
    NavScene.ARTISTS,
    NavScene.ARTIST_DETAIL,
    NavScene.ARTIST_ALL_SONGS,
    NavScene.ARTIST_BIOGRAPHY,
    NavScene.GENRE,
    NavScene.GENRE_DETAIL,
    NavScene.YEAR,
    NavScene.YEAR_DETAIL,
    NavScene.COMPOSER,
    NavScene.COMPOSER_DETAIL,
    NavScene.PLAYLISTS,
    NavScene.PLAYLIST_LIST,
    NavScene.PLAYLIST_DETAIL,
    NavScene.QUEUE,
    NavScene.RECENTLY_ADDED,
)

internal fun isReferenceLibraryScene(scene: NavScene): Boolean = scene in ReferenceLibraryScenes

internal val PersistentLibraryRailSupportedScenes: Set<NavScene> = ReferenceLibraryScenes + setOf(
    NavScene.PLAYLIST_DETAIL_PAGE,
    NavScene.ONLINE_MUSIC,
    NavScene.ONLINE_PLAYLIST_DETAIL,
    NavScene.ONLINE_ARTIST_DETAIL,
    NavScene.PLAY_HISTORY,
    NavScene.GUESS_YOU_LIKE,
    NavScene.RADAR_SWIPE,
    NavScene.DAILY_RECOMMEND,
    NavScene.PODCAST,
    NavScene.PODCAST_DETAIL,
)

internal fun supportsPersistentLibraryRailScene(scene: NavScene): Boolean =
    scene in PersistentLibraryRailSupportedScenes

private val ReferenceLibraryTopChromeScenes = setOf(
    NavScene.SONG_STATS,
    NavScene.LIBRARY_ANALYSIS_DETAIL,
    NavScene.SONGS,
    NavScene.FOLDERS,
    NavScene.FOLDER_HIERARCHY,
    NavScene.ALBUMS,
    NavScene.ARTISTS,
    NavScene.GENRE,
    NavScene.YEAR,
    NavScene.COMPOSER,
    NavScene.PLAYLISTS,
    NavScene.QUEUE,
    NavScene.RECENTLY_ADDED,
)

private val PersistentLibraryRailScenes = listOf(
    NavScene.HOME,
    NavScene.SONGS,
    NavScene.FOLDERS,
    NavScene.ALBUMS,
    NavScene.ARTISTS,
    NavScene.PLAYLISTS,
    NavScene.GENRE,
    NavScene.RECENTLY_ADDED,
    NavScene.QUEUE,
    NavScene.ONLINE_MUSIC,
    NavScene.PODCAST,
)

private fun resolveOrderedPersistentLibraryRailScenes(orderTags: List<String>): List<NavScene> {
    if (orderTags.isEmpty()) return PersistentLibraryRailScenes
    val byTag = PersistentLibraryRailScenes.associateBy { it.tag }
    val seen = LinkedHashSet<NavScene>(PersistentLibraryRailScenes.size)
    orderTags.forEach { tag ->
        byTag[tag]?.let { seen.add(it) }
    }
    PersistentLibraryRailScenes.forEach { scene ->
        seen.add(scene)
    }
    return seen.toList()
}

private fun NavScene.persistentLibraryRailRoot(): NavScene = when (this) {
    NavScene.ALBUM_DETAIL -> NavScene.ALBUMS
    NavScene.ARTIST_DETAIL,
    NavScene.ARTIST_ALL_SONGS,
    NavScene.ARTIST_BIOGRAPHY -> NavScene.ARTISTS
    NavScene.FOLDER_DETAIL,
    NavScene.FOLDER_HIERARCHY -> NavScene.FOLDERS
    NavScene.GENRE_DETAIL -> NavScene.GENRE
    NavScene.PLAYLIST_DETAIL,
    NavScene.PLAYLIST_DETAIL_PAGE,
    NavScene.PLAYLIST_LIST -> NavScene.PLAYLISTS
    NavScene.ONLINE_PLAYLIST_DETAIL,
    NavScene.ONLINE_ARTIST_DETAIL -> NavScene.ONLINE_MUSIC
    NavScene.GUESS_YOU_LIKE,
    NavScene.RADAR_SWIPE,
    NavScene.DAILY_RECOMMEND -> NavScene.HOME
    NavScene.PODCAST_DETAIL -> NavScene.PODCAST
    else -> this
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun PersistentLibraryRail(
    selectedScene: NavScene,
    onNavigate: (NavScene) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MiuixTheme.colorScheme
    val selectedRoot = selectedScene.persistentLibraryRailRoot()
    val railShape = RoundedCornerShape(28.dp)
    val bottomBarMaterial by PersonalizationPreferences.bottomBarMaterial.collectAsState()
    val isGlass = bottomBarMaterial == BottomBarMaterial.LIQUID_GLASS || bottomBarMaterial == BottomBarMaterial.ACRYLIC
    var hiddenTags by remember { mutableStateOf(AppPreferences.UI.persistentLibraryRailHiddenTags) }
    var orderTags by remember { mutableStateOf(AppPreferences.UI.persistentLibraryRailOrderTags) }
    var showEditDialog by remember { mutableStateOf(false) }

    val orderedScenes = remember(orderTags) {
        resolveOrderedPersistentLibraryRailScenes(orderTags)
    }
    val visibleScenes = remember(orderedScenes, hiddenTags) {
        orderedScenes.filter { scene ->
            scene == NavScene.HOME || scene.tag !in hiddenTags
        }
    }

    Column(
        modifier = modifier
            .sidebarGlassModifier(shape = railShape)
            .fillMaxHeight()
            .padding(horizontal = 10.dp, vertical = 14.dp),
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState()),
        ) {
            visibleScenes.forEach { scene ->
                val selected = scene == selectedRoot
                val itemShape = RoundedCornerShape(18.dp)
                val selectedBgColor = if (isGlass) {
                    colors.primary.copy(alpha = 0.20f)
                } else {
                    colors.primary.copy(alpha = 0.14f)
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .clip(itemShape)
                        .then(
                            if (selected && isGlass) {
                                Modifier.border(0.5.dp, colors.primary.copy(alpha = 0.35f), itemShape)
                            } else {
                                Modifier
                            }
                        )
                        .background(
                            color = if (selected) selectedBgColor else Color.Transparent,
                            shape = itemShape,
                        )
                        .combinedClickable(
                            onClick = {
                                if (selectedScene != scene) onNavigate(scene)
                            },
                            onLongClick = { showEditDialog = true },
                        )
                        .padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    BottomNavigationEntryIcon(
                        scene = scene,
                        tint = if (selected) colors.primary else colors.onSurface,
                        modifier = Modifier.size(22.dp),
                    )
                    Spacer(Modifier.width(12.dp))
                    Text(
                        text = scene.bottomNavigationLabel(),
                        color = if (selected) colors.primary else colors.onSurface,
                        maxLines = 1,
                    )
                }
                Spacer(Modifier.height(4.dp))
            }
        }

        // 底部极简编辑入口：允许用户自由增删侧栏菜单项
        Spacer(Modifier.height(6.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(0.5.dp)
                .background(colors.onSurface.copy(alpha = 0.10f)),
        )
        Spacer(Modifier.height(8.dp))
        val editShape = RoundedCornerShape(16.dp)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(40.dp)
                .clip(editShape)
                .background(colors.onSurface.copy(alpha = 0.06f))
                .clickable { showEditDialog = true }
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            val editTint = colors.onSurface.copy(alpha = 0.72f)
            Canvas(modifier = Modifier.size(15.dp)) {
                val stroke = 1.5.dp.toPx()
                // 极简滑块调节图标
                val y1 = size.height * 0.30f
                val y2 = size.height * 0.70f
                drawLine(editTint, Offset(0f, y1), Offset(size.width, y1), strokeWidth = stroke, cap = StrokeCap.Round)
                drawLine(editTint, Offset(0f, y2), Offset(size.width, y2), strokeWidth = stroke, cap = StrokeCap.Round)
                drawCircle(editTint, radius = 2.4.dp.toPx(), center = Offset(size.width * 0.32f, y1))
                drawCircle(editTint, radius = 2.4.dp.toPx(), center = Offset(size.width * 0.68f, y2))
            }
            Spacer(Modifier.width(8.dp))
            Text(
                text = stringResource(R.string.side_rail_edit_button),
                color = editTint,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
            )
        }
    }

    if (showEditDialog) {
        PersistentLibraryRailEditDialog(
            orderedScenes = orderedScenes,
            hiddenTags = hiddenTags,
            onToggleScene = { scene, visible ->
                if (scene == NavScene.HOME) return@PersistentLibraryRailEditDialog
                val next = if (visible) hiddenTags - scene.tag else hiddenTags + scene.tag
                hiddenTags = next
                AppPreferences.UI.persistentLibraryRailHiddenTags = next
            },
            onReorder = { nextScenes ->
                val nextOrder = nextScenes.map { it.tag }
                orderTags = nextOrder
                AppPreferences.UI.persistentLibraryRailOrderTags = nextOrder
            },
            onReset = {
                hiddenTags = emptySet()
                orderTags = emptyList()
                AppPreferences.UI.persistentLibraryRailHiddenTags = emptySet()
                AppPreferences.UI.persistentLibraryRailOrderTags = emptyList()
            },
            onDismiss = { showEditDialog = false },
        )
    }
}

@Composable
private fun PersistentLibraryRailEditDialog(
    orderedScenes: List<NavScene>,
    hiddenTags: Set<String>,
    onToggleScene: (NavScene, Boolean) -> Unit,
    onReorder: (List<NavScene>) -> Unit,
    onReset: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    val dialogShape = RoundedCornerShape(22.dp)
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val itemHeightDp = 48.dp
    val itemSpacingDp = 2.dp
    val itemStepPx = with(density) { (itemHeightDp + itemSpacingDp).toPx() }
    val latestOrderedScenes by rememberUpdatedState(orderedScenes)
    val latestOnReorder by rememberUpdatedState(onReorder)

    var draggingTag by remember { mutableStateOf<String?>(null) }
    var dragOffsetY by remember { mutableFloatStateOf(0f) }

    Dialog(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .widthIn(min = 320.dp, max = 420.dp)
                .clip(dialogShape)
                .background(colors.surface)
                .border(0.6.dp, colors.outline.copy(alpha = 0.22f), dialogShape)
                .padding(horizontal = 20.dp, vertical = 18.dp),
        ) {
            Text(
                text = stringResource(R.string.side_rail_edit_dialog_title),
                color = colors.onSurface,
                fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = stringResource(R.string.side_rail_edit_dialog_hint),
                color = colors.onSurfaceVariantSummary,
                fontSize = 12.sp,
            )
            Spacer(Modifier.height(12.dp))

            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 380.dp),
                verticalArrangement = Arrangement.spacedBy(itemSpacingDp),
            ) {
                items(
                    items = orderedScenes,
                    key = { it.tag },
                ) { scene ->
                    val isHome = scene == NavScene.HOME
                    val checked = isHome || scene.tag !in hiddenTags
                    val isDragging = draggingTag == scene.tag
                    val rowShape = RoundedCornerShape(12.dp)

                    Row(
                        modifier = Modifier
                            .then(if (isDragging) Modifier.zIndex(10f) else Modifier.animateItem())
                            .fillMaxWidth()
                            .height(itemHeightDp)
                            .graphicsLayer {
                                if (isDragging) {
                                    translationY = dragOffsetY
                                    scaleX = 1.02f
                                    scaleY = 1.02f
                                    shadowElevation = 10f
                                }
                            }
                            .clip(rowShape)
                            .background(
                                color = if (isDragging) {
                                    colors.primary.copy(alpha = 0.14f)
                                } else {
                                    Color.Transparent
                                },
                                shape = rowShape,
                            )
                            .then(
                                if (isDragging) {
                                    Modifier.border(0.8.dp, colors.primary.copy(alpha = 0.40f), rowShape)
                                } else {
                                    Modifier
                                }
                            )
                            .clickable(enabled = !isHome && draggingTag == null) {
                                onToggleScene(scene, !checked)
                            }
                            .padding(horizontal = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        BottomNavigationEntryIcon(
                            scene = scene,
                            tint = if (checked) colors.primary else colors.onSurface.copy(alpha = 0.45f),
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(Modifier.width(12.dp))
                        Text(
                            text = scene.bottomNavigationLabel(),
                            color = if (checked) colors.onSurface else colors.onSurface.copy(alpha = 0.50f),
                            fontSize = 14.5.sp,
                            modifier = Modifier.weight(1f),
                            maxLines = 1,
                        )
                        Switch(
                            checked = checked,
                            enabled = !isHome,
                            onCheckedChange = { onToggleScene(scene, it) },
                        )
                        Spacer(Modifier.width(6.dp))
                        // 拖动排序手柄：按住即可上下拖动重排，不与列表滚动和开关点击冲突
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .pointerInput(scene.tag) {
                                    detectDragGestures(
                                        onDragStart = {
                                            draggingTag = scene.tag
                                            dragOffsetY = 0f
                                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        },
                                        onDrag = { change, dragAmount ->
                                            change.consume()
                                            if (draggingTag != scene.tag) return@detectDragGestures
                                            dragOffsetY += dragAmount.y
                                            val currentList = latestOrderedScenes
                                            val currentIdx = currentList.indexOfFirst { it.tag == scene.tag }
                                            if (currentIdx >= 0) {
                                                val swapThreshold = itemStepPx * 0.55f
                                                if (dragOffsetY > swapThreshold && currentIdx < currentList.lastIndex) {
                                                    val nextList = currentList.toMutableList()
                                                    val moved = nextList.removeAt(currentIdx)
                                                    nextList.add(currentIdx + 1, moved)
                                                    dragOffsetY -= itemStepPx
                                                    latestOnReorder(nextList)
                                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                    // 拖近底部可见项时温和自动向下滚动
                                                    val lastVisibleIdx = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
                                                    if (currentIdx + 1 >= lastVisibleIdx) {
                                                        scope.launch { listState.scrollBy(itemStepPx) }
                                                    }
                                                } else if (dragOffsetY < -swapThreshold && currentIdx > 0) {
                                                    val nextList = currentList.toMutableList()
                                                    val moved = nextList.removeAt(currentIdx)
                                                    nextList.add(currentIdx - 1, moved)
                                                    dragOffsetY += itemStepPx
                                                    latestOnReorder(nextList)
                                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                    // 拖近顶部可见项时温和自动向上滚动
                                                    val firstVisibleIdx = listState.firstVisibleItemIndex
                                                    if (currentIdx - 1 <= firstVisibleIdx) {
                                                        scope.launch { listState.scrollBy(-itemStepPx) }
                                                    }
                                                }
                                            }
                                        },
                                        onDragEnd = {
                                            if (draggingTag == scene.tag) {
                                                draggingTag = null
                                                dragOffsetY = 0f
                                            }
                                        },
                                        onDragCancel = {
                                            if (draggingTag == scene.tag) {
                                                draggingTag = null
                                                dragOffsetY = 0f
                                            }
                                        },
                                    )
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            val handleTint = if (isDragging) {
                                colors.primary
                            } else {
                                colors.onSurface.copy(alpha = 0.42f)
                            }
                            Canvas(modifier = Modifier.size(width = 16.dp, height = 14.dp)) {
                                val stroke = 1.6.dp.toPx()
                                val ys = floatArrayOf(0.20f, 0.50f, 0.80f)
                                ys.forEach { frac ->
                                    val y = size.height * frac
                                    drawLine(
                                        color = handleTint,
                                        start = Offset(0f, y),
                                        end = Offset(size.width, y),
                                        strokeWidth = stroke,
                                        cap = StrokeCap.Round,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(14.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    text = stringResource(R.string.side_rail_edit_reset),
                    onClick = onReset,
                )
                Spacer(Modifier.width(8.dp))
                TextButton(
                    text = stringResource(R.string.side_rail_edit_done),
                    onClick = onDismiss,
                )
            }
        }
    }
}

/**
 * Resolve the destination whose provider must be bound as VirtualList's next/retained provider.
 * The visible owner remains one persistent VirtualList. The destination page is composed only in
 * an invisible publication slot while it is being prepared; the visible page slot is never moved
 * between parents at the endpoint. List holders themselves remain owned by the one persistent
 * VirtualList runtime.
 */
internal fun resolveReferenceLibraryStandbyScene(
    frame: ReferenceLibraryLayoutFrame,
    currentScene: NavScene,
): NavScene? = frame.preparingScene
    ?.takeIf { it != currentScene && isReferenceLibraryScene(it) && !isOnlineMusicScene(it) }
    ?: frame.retainedScene?.takeIf {
        frame.active && it != currentScene && isReferenceLibraryScene(it) && !isOnlineMusicScene(it)
    }

internal data class ReferenceLibraryHostFrameResolution(
    val frame: ReferenceLibraryLayoutFrame,
    val presentationScene: NavScene,
    val presentsRetainedRole: Boolean,
)

/**
 * Keep the settled presentation/controller on the true visual source at transition start.
 *
 * Forward HOME/category navigation promotes displayedScene to the destination before GenericPivot
 * starts. Reference keeps the old VirtualList layout as the source LayoutRes instead of switching the
 * whole controller geometry first. Back motion already leaves displayedScene on the visual source.
 */
internal fun resolveReferenceLibraryHostFrame(
    frame: ReferenceLibraryLayoutFrame,
    requestedScene: NavScene,
): ReferenceLibraryHostFrameResolution {
    val requestedCurrentScene = frame.currentScene ?: requestedScene
    val presentationScene = frame.presentationScene
        ?.takeIf(::isReferenceLibraryScene)
        ?: requestedCurrentScene
    val presentsRetainedRole = frame.active &&
        presentationScene == frame.retainedScene &&
        presentationScene != requestedCurrentScene
    val effectiveFrame = if (presentsRetainedRole) {
        frame.copy(
            retainedScene = requestedCurrentScene,
            currentScene = presentationScene,
            retainedProviderIdentity = frame.currentProviderIdentity,
            currentProviderIdentity = frame.retainedProviderIdentity,
            retainedTransform = frame.currentTransform,
            currentTransform = frame.retainedTransform,
        )
    } else {
        frame.copy(currentScene = presentationScene)
    }
    return ReferenceLibraryHostFrameResolution(
        frame = effectiveFrame,
        presentationScene = presentationScene,
        presentsRetainedRole = presentsRetainedRole,
    )
}

/**
 * One persistent VirtualList owner for HOME and the root library providers.
 *
 * ReferenceGenericPivotTransitionBase owns exactly one VirtualList.  The previous provider does not
 * survive by keeping a second Fragment/page/View tree alive; it survives as VirtualList's retained
 * provider/layout state.  Raw mirrors that boundary here: only the current controller/page is
 * composed in the fixed visible slot. Its ComposeVirtualList call publishes the current provider
 * and immediately renders the one physical list body at that same page-owned call site. The prior
 * provider is a plain retained snapshot in
 * [ReferenceLibraryProviderRegistry], while a prepared destination uses a separate invisible
 * publication pass until the endpoint.
 */
@Composable
internal fun ReferenceLibraryVirtualListHost(
    requestedScene: NavScene,
    registry: ReferenceLibraryProviderRegistry,
    physicalRuntime: VirtualListPersistentRuntime,
    presentationVisible: Boolean = true,
    controllerVisible: Boolean = true,
    providerIdentity: (NavScene) -> String = { "" },
    onNavigate: (NavScene) -> Unit = {},
    modifier: Modifier = Modifier,
    content: @Composable (NavScene) -> Unit,
) {
    val windowLayoutProfile = LocalRawWindowLayoutProfile.current
    val libraryRailTopInset = rawStableStatusBarTopPadding()
    val libraryRailBottomInset = LocalBottomChromeInsets.current.contentBottom
    val appHazeState = LocalAppHazeState.current
    val pageFrameAnimationActive = LocalUiFrameAnimationActive.current && presentationVisible
    // Ordinary VirtualList pixels are drawn by this fixed presentation owner, not by the page
    // publisher. Keep the real presentation inside the shared Haze source graph so the fixed top
    // chrome can progressively blur rows/artwork after the external-presentation migration.
    val persistentListHazeSource = if (
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && appHazeState != null
    ) {
        Modifier.hazeSource(appHazeState)
    } else {
        Modifier
    }
    val frame = LocalReferenceLibraryLayoutFrame.current
    val resolvedFrame = resolveReferenceLibraryHostFrame(frame, requestedScene)
    val effectiveFrame = resolvedFrame.frame
    val presentationScene = resolvedFrame.presentationScene
    val currentScene = effectiveFrame.currentScene ?: presentationScene
    // The engine can request a freeze without a retained dual-LayoutRes pivot (mixed
    // library/non-library transitions such as HOME -> ONLINE_MUSIC). Combine that external
    // request with the frame's own motion flag so HOME's live carousel/lyric/snapshot clocks
    // stop while its page is being scaled as the transition source.
    val externallySceneFrozen = LocalSceneBackgroundFrozen.current
    val sceneContentFrozen = effectiveFrame.active || externallySceneFrozen
    fun roleProviderIdentity(scene: NavScene): String {
        if (!scene.isDetail()) return ""
        return when (scene) {
            effectiveFrame.currentScene -> effectiveFrame.currentProviderIdentity
            effectiveFrame.retainedScene -> effectiveFrame.retainedProviderIdentity
            effectiveFrame.preparingScene -> effectiveFrame.preparingProviderIdentity
            effectiveFrame.presentationScene -> effectiveFrame.presentationProviderIdentity
            else -> providerIdentity(scene)
        }
    }
    val currentProvider = registry[currentScene]
    // Local provider navigation (Folders Hierarchy) publishes its transition into the persistent
    // provider object rather than the outer SceneTransitionHost CompositionLocal. Observe the
    // behavior clock so physical shared-holder ownership sees the same transaction as the body.
    currentProvider?.behaviorRevision
    val providerMotionActive = currentProvider?.providerNavigationActive == true
    val currentContent by rememberUpdatedState(content)
    val sharedCoverRegistry = LocalSharedCoverRegistry.current
    val outerSharedTransitionSpec = LocalSharedTransitionSpec.current
    val sharedTransitionSpec = if (providerMotionActive && !effectiveFrame.active) {
        currentProvider.providerSharedTransitionSpec
    } else {
        outerSharedTransitionSpec
    }
    val preparedSharedPair = if (sharedTransitionSpec.transitionKey.isNotBlank()) {
        sharedCoverRegistry.getPreparedPair(sharedTransitionSpec.transitionKey)
    } else {
        null
    }
    val collectionSession = sharedCoverRegistry.collectionSessionSnapshot()
    val sharedTransitionActiveState = rememberUpdatedState(sharedTransitionSpec.active)
    val requestedSceneState = rememberUpdatedState(requestedScene)
    // baseline implementation owns exactly one VirtualList object throughout GenericPivot. Keep the physical
    // holder allocator/LayoutRes table and the presentation node beside the retained provider
    // registry for the complete HOME/root-library owner lifetime.
    val externalPresentationTransform =
        LocalExternalRetainedSceneItemTransform.current.takeUnless { effectiveFrame.active }

    SideEffect {
        val runtime = physicalRuntime.settledNodeRuntime
        val pair = preparedSharedPair
        val localHeader = currentProvider?.providerNavigationFrame?.settledSharedTarget
        when {
            sharedTransitionSpec.active &&
                pair != null &&
                runtime.hasPromotedSharedHolder(pair.first.elementId) -> {
                runtime.updateSharedHolderGeometry(
                    transitionKey = sharedTransitionSpec.transitionKey,
                    target = pair.second,
                    progressProvider = sharedTransitionSpec.progressProvider,
                    animateFromCurrent = true,
                    originOverscrollXProvider = sharedTransitionSpec.originOverscrollXProvider,
                )
            }

            !effectiveFrame.active && !providerMotionActive && !sharedTransitionSpec.active &&
                localHeader != null && runtime.hasPromotedSharedHolder(localHeader.elementId) -> {
                // Pin a settled recursive header to its live endpoint and detach the old gesture
                // clock. Reusing that clock lets the next gesture reset the previous actor to p=0.
                runtime.updateSharedHolderGeometry(
                    transitionKey = "provider-header:${localHeader.elementId}",
                    target = localHeader,
                    progressProvider = null,
                    animateFromCurrent = false,
                )
            }

            !sharedTransitionSpec.active &&
                collectionSession != null &&
                requestedScene.name == collectionSession.detailSceneId &&
                runtime.hasPromotedSharedHolder(collectionSession.elementId) -> {
                val liveHeader = sharedCoverRegistry.liveSnapshot(
                    sceneId = collectionSession.detailSceneId,
                    elementId = collectionSession.elementId,
                ) ?: collectionSession.headerEndpoint
                runtime.updateSharedHolderGeometry(
                    transitionKey = "detail:${collectionSession.elementId}",
                    target = liveHeader,
                    progressProvider = null,
                    animateFromCurrent = false,
                )
            }

        }
    }

    DisposableEffect(sharedCoverRegistry, physicalRuntime) {
        val owner = Any()
        sharedCoverRegistry.attachPhysicalReturnFinalizer(owner) { elementId ->
            physicalRuntime.settledNodeRuntime.finishSharedHolderReturn(elementId)
        }
        sharedCoverRegistry.attachPhysicalPromotionCanceller(owner) { elementId ->
            physicalRuntime.settledNodeRuntime.cancelSharedHolderPromotion(elementId)
        }
        sharedCoverRegistry.attachPhysicalPromotionStarter(owner) { source, target, transitionKey ->
            val runtime = physicalRuntime.settledNodeRuntime
            val promoted = runtime.beginSharedHolderPromotion(
                slotId = source.physicalSlotId,
                elementId = source.elementId,
            )
            if (promoted) {
                // holder migration in reference player runs only after NEXT LayoutRes exists, so the migrated View
                // already belongs to a transition with both endpoints. Seed Raw's promoted holder
                // with that target synchronously too; progress stays at source=0 until the scene
                // clock starts, then the normal SideEffect swaps in the live provider.
                runtime.updateSharedHolderGeometry(
                    transitionKey = transitionKey,
                    target = target,
                    progressProvider = { 0f },
                    animateFromCurrent = true,
                )
            }
            promoted
        }
        sharedCoverRegistry.attachPhysicalPromotionStasher(owner) { elementId ->
            physicalRuntime.settledNodeRuntime.stashSharedHolderPromotion(elementId)
        }
        sharedCoverRegistry.attachPhysicalPromotionActivator(owner) { elementId, source, transitionKey ->
            val runtime = physicalRuntime.settledNodeRuntime
            val activated = runtime.activateStashedSharedHolder(elementId)
            if (activated) {
                // HeaderToItem may start after the user scrolled the child header. The parked
                // concrete View still carries its ItemToHeader commit geometry, so first snap it
                // to the live source header LayoutRes, then let the transition clock move it to
                // the destination item. Reuse the live collection-header slot.
                runtime.updateSharedHolderGeometry(
                    transitionKey = "$transitionKey:source",
                    target = source,
                    progressProvider = null,
                    animateFromCurrent = false,
                )
            }
            activated
        }
        sharedCoverRegistry.attachPhysicalPromotionStashClearer(owner) {
            physicalRuntime.settledNodeRuntime.clearStashedSharedHolders()
        }
        sharedCoverRegistry.attachPhysicalRoleEndpointResolver(owner) { sceneId, elementId, retainedRole ->
            physicalRuntime.settledNodeRuntime.resolveOuterSharedCoverEndpoint(
                sceneId = sceneId,
                elementId = elementId,
                retainedRole = retainedRole,
            )
        }
        sharedCoverRegistry.attachPhysicalPromotionLiveness(owner) { elementId ->
            physicalRuntime.settledNodeRuntime.hasPromotedSharedHolder(elementId)
        }
        sharedCoverRegistry.attachPhysicalEndpointListener(owner) { snapshot ->
            val requested = requestedSceneState.value
            val localProviderMotionActive = registry[requested]?.providerNavigationActive == true
            if (sharedTransitionActiveState.value || localProviderMotionActive) {
                return@attachPhysicalEndpointListener
            }
            val session = sharedCoverRegistry.collectionSessionSnapshot()
            if (session != null) {
                if (
                    session.elementId != snapshot.elementId ||
                    session.detailSceneId != snapshot.sceneId ||
                    requested.name != session.detailSceneId
                ) return@attachPhysicalEndpointListener
                physicalRuntime.settledNodeRuntime.updateSharedHolderGeometry(
                    transitionKey = "detail:${session.elementId}",
                    target = snapshot,
                    progressProvider = null,
                    animateFromCurrent = false,
                )
            }
        }
        sharedCoverRegistry.attachCollectionReturnTargetPreparer(owner) returnPreparer@{ session ->
            val targetScene = NavScene.entries.firstOrNull { it.name == session.listSceneId }
                ?: return@returnPreparer null
            val provider = registry[targetScene] ?: return@returnPreparer null
            val targetState = provider.state ?: return@returnPreparer null
            val oldEndpoint = session.listEndpoint
            val holderBounds = oldEndpoint.itemViewportBounds ?: return@returnPreparer null
            val itemIndex = oldEndpoint.itemIndex.takeIf { it in provider.songs.indices }
                ?: provider.songs.indices.firstOrNull { index ->
                    provider.sharedCoverElementIdProvider(provider.songs[index], index) == session.elementId
                }
                ?: return@returnPreparer null
            val scrollDelta = targetState.prepareCollectionReturnCenter(
                itemTopPx = holderBounds.top,
                itemBottomPx = holderBounds.bottom,
            ) ?: return@returnPreparer null

            // A positive destination scroll moves every retained LayoutRes upward by the same
            // amount. Publish the centered shared target from that exact pre-layout result so the
            // promoted cover and the whole retained list never disagree about the return endpoint.
            oldEndpoint.copy(
                itemIndex = itemIndex,
                boundsInWindow = Rect(
                    left = oldEndpoint.boundsInWindow.left,
                    top = oldEndpoint.boundsInWindow.top - scrollDelta,
                    right = oldEndpoint.boundsInWindow.right,
                    bottom = oldEndpoint.boundsInWindow.bottom - scrollDelta,
                ),
                itemViewportBounds = Rect(
                    left = holderBounds.left,
                    top = holderBounds.top - scrollDelta,
                    right = holderBounds.right,
                    bottom = holderBounds.bottom - scrollDelta,
                ),
            )
        }
        onDispose {
            sharedCoverRegistry.detachPhysicalPromotionStarter(owner)
            sharedCoverRegistry.detachPhysicalPromotionStasher(owner)
            sharedCoverRegistry.detachPhysicalPromotionActivator(owner)
            sharedCoverRegistry.detachPhysicalPromotionStashClearer(owner)
            sharedCoverRegistry.detachPhysicalRoleEndpointResolver(owner)
            sharedCoverRegistry.detachPhysicalPromotionLiveness(owner)
            sharedCoverRegistry.detachPhysicalPromotionCanceller(owner)
            sharedCoverRegistry.detachPhysicalReturnFinalizer(owner)
            sharedCoverRegistry.detachPhysicalEndpointListener(owner)
            sharedCoverRegistry.detachCollectionReturnTargetPreparer(owner)
        }
    }
    val presentationVisibleProvider = remember(
        presentationVisible,
        externalPresentationTransform,
    ) {
        {
            // Keep the physical holder population attached and synchronized while PLAYER owns
            // the screen.  Gating visibility on external alpha==0 used to hide every child and
            // reset the parent transform at the PLAYER endpoint; the first downward-return frame
            // then exposed a full-alpha list before the next runtime sync restored the current
            // scale/alpha.  reference player keeps the same holders alive at alpha=0 and only changes their
            // presentation properties, so return starts from the exact hidden endpoint.
            presentationVisible
        }
    }
    LaunchedEffect(externalPresentationTransform, physicalRuntime) {
        if (externalPresentationTransform == null) {
            physicalRuntime.settledNodeRuntime.invalidatePresentation()
            return@LaunchedEffect
        }
        snapshotFlow {
            externalPresentationTransform.scaleProvider().coerceIn(0.5f, 1.5f) to
                externalPresentationTransform.alphaProvider().coerceIn(0f, 1f)
        }
            .distinctUntilChanged()
            .collect {
                // MAIN <-> PLAYER is a parent-View affine, equivalent to reference player changing
                // VirtualList/View scaleX/scaleY/alpha. Do not turn each ratio tick into CONTENT:
                // that rebuilds ViewGroup presentation state and walks every resident holder.
                physicalRuntime.settledNodeRuntime.invalidateParentTransform()
            }
    }
    LaunchedEffect(requestedScene, currentScene, presentationScene, effectiveFrame.active) {
        AppLogger.i(
            "SceneHandoff",
            "HOST_FRAME requested=$requestedScene current=$currentScene presentation=$presentationScene" +
                " retained=${effectiveFrame.retainedScene} preparing=${effectiveFrame.preparingScene}" +
                " active=${effectiveFrame.active} swapped=${resolvedFrame.presentsRetainedRole}" +
                " runtime=${System.identityHashCode(physicalRuntime)}",
        )
    }
    val transitionStandbyScene = resolveReferenceLibraryStandbyScene(effectiveFrame, currentScene)
    @Composable
    fun VisibleController(scene: NavScene) {
        val sceneProviderIdentity = roleProviderIdentity(scene)
        Box(
            modifier = Modifier
                .fillMaxSize()
                .zIndex(20f)
                .graphicsLayer {
                    alpha = if (controllerVisible) 1f else 0f
                },
        ) {
            CompositionLocalProvider(
                LocalReferenceLibraryProviderScene provides scene,
                LocalReferenceLibraryProviderIdentity provides sceneProviderIdentity,
                LocalReferenceLibraryBodyRender provides false,
                LocalReferenceLibraryProviderPublicationOnly provides false,
                LocalReferenceLibraryFullScenePreflight provides false,
                LocalReferenceRetainedVirtualListProvider provides null,
                LocalVirtualListPersistentRuntime provides physicalRuntime,
                LocalVirtualListPresentationHostExternal provides true,
                LocalSceneBackgroundFrozen provides sceneContentFrozen,
                LocalUiFrameAnimationActive provides pageFrameAnimationActive,
                LocalReferenceRetainedLibraryPopulation provides false,
                LocalRetainedSceneMotionActive provides effectiveFrame.active,
                LocalRetainedScenePreflightOwnership provides false,
                LocalRetainedSceneItemTransform provides null,
            ) {
                DisposableEffect(scene, sceneProviderIdentity) {
                    AppLogger.i(
                        "SceneHandoff",
                        "VISIBLE_CONTROLLER_ATTACH scene=$scene runtime=${System.identityHashCode(physicalRuntime)}",
                    )
                    onDispose {
                        AppLogger.i(
                            "SceneHandoff",
                            "VISIBLE_CONTROLLER_DETACH scene=$scene runtime=${System.identityHashCode(physicalRuntime)}",
                        )
                    }
                }
                currentContent(scene)
            }
        }
    }

    @Composable
    fun ProviderPreflight(scene: NavScene) {
        if (effectiveFrame.active || scene == presentationScene) return
        val expectedProviderIdentity = roleProviderIdentity(scene)
        val retainedProvider = registry[scene]?.takeIf {
            it.providerIdentity == expectedProviderIdentity
        }
        // Scene-level readiness alone is not enough: the permanent VirtualList host may have reused a
        // physical slot since this scene was last visible. Always revalidate the prepared endpoint;
        // the runtime's residency-aware prewarm key makes the steady-state path a strict no-op.
        Box(
            modifier = Modifier
                .fillMaxSize()
                .zIndex(10f)
                // reference player endpoint preparation binds NEXT provider/LayoutRes/holder state without drawing a hidden
                // target frame. Keep this subtree composition/layout-only; alpha zero lets the
                // permanent holder host materialize NEXT while HWUI submits no target pixels.
                .graphicsLayer { alpha = 0f },
        ) {
            CompositionLocalProvider(
                LocalReferenceLibraryProviderScene provides scene,
                LocalReferenceLibraryProviderIdentity provides expectedProviderIdentity,
                LocalReferenceLibraryBodyRender provides false,
                // NEXT is a provider/LayoutRes record, not a second page controller. Every root
                // library page has a bounded publication-only branch which returns before chrome,
                // dialogs, Haze and the visual list body are composed.
                LocalReferenceLibraryProviderPublicationOnly provides true,
                LocalReferenceLibraryFullScenePreflight provides true,
                LocalReferenceRetainedVirtualListProvider provides null,
                LocalVirtualListPersistentRuntime provides physicalRuntime,
                LocalVirtualListPresentationHostExternal provides true,
                LocalSceneBackgroundFrozen provides true,
                LocalUiFrameAnimationActive provides false,
                LocalReferenceRetainedLibraryPopulation provides false,
                LocalRetainedSceneMotionActive provides false,
                LocalRetainedScenePreflightOwnership provides true,
                LocalRetainedSceneItemTransform provides null,
            ) {
                DisposableEffect(scene, expectedProviderIdentity) {
                    AppLogger.i(
                        "SceneHandoff",
                        "PROVIDER_PREFLIGHT_ATTACH scene=$scene runtime=${System.identityHashCode(physicalRuntime)}",
                    )
                    onDispose {
                        AppLogger.i(
                            "SceneHandoff",
                            "PROVIDER_PREFLIGHT_DETACH scene=$scene runtime=${System.identityHashCode(physicalRuntime)}",
                        )
                    }
                }
                // A scene which already owned the persistent list keeps its provider/LayoutState
                // record in the registry after the page controller is disposed. Reuse that record
                // directly; recreating the destination page tree just to publish the same provider
                // would reintroduce the dual-Compose-owner architecture this host is removing.
                // Only a never-before-bound destination gets one publication-only composition, and
                // this preflight subtree is gone before GenericPivot becomes active.
                if (retainedProvider == null) {
                    currentContent(scene)
                }

                // Revalidate/materialize NEXT while this provider-only subtree exists. Exact
                // endpoint + exact resident slot identity returns immediately inside the runtime,
                // so a warm return does not touch structure generation or child attachment.
                registry[scene]
                    ?.takeIf { it.providerIdentity == expectedProviderIdentity }
                    ?.let { preparedProvider ->
                    ComposeReferencePreparedCustomPopulation(
                        provider = preparedProvider,
                        runtime = physicalRuntime,
                        modifier = Modifier.fillMaxSize(),
                    )
                    ComposeReferencePreparedOrdinaryPopulation(
                        provider = preparedProvider,
                        runtime = physicalRuntime,
                        onMaterialized = {
                            registry.markPreparedProviderMaterialized(preparedProvider)
                        },
                        modifier = Modifier.fillMaxSize(),
                    )
                    ComposeReferencePreparedPersistentHeader(
                        provider = preparedProvider,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
    }

    /**
     * Keep both navigation scene children attached for GenericPivot and animate their
     * properties from the same scene clock. Raw already has the matching ENTER chrome renderer in
     * LibraryTopChromeTransitionOverlay, but until now no owner ever provided
     * LocalReferenceLibraryTopChromeOverlayOnly=true. As a result the source TopNav could EXIT,
     * while the destination title/text/actions were first composed only after commit and appeared
     * instantly in their IDLE state.
     *
     * Keep this deliberately chrome-only: destination provider/list preparation remains owned by
     * ProviderPreflight and the one persistent VirtualList. The page returns immediately after
     * composing LibraryTopChromeTransitionOverlay when the local below is true.
     */
    @Composable
    fun IncomingTopChrome(scene: NavScene) {
        if (scene == presentationScene || scene !in ReferenceLibraryTopChromeScenes) return
        val sceneProviderIdentity = roleProviderIdentity(scene)
        Box(
            modifier = Modifier
                .fillMaxSize()
                .zIndex(30f),
        ) {
            CompositionLocalProvider(
                LocalReferenceLibraryProviderScene provides scene,
                LocalReferenceLibraryProviderIdentity provides sceneProviderIdentity,
                LocalReferenceLibraryBodyRender provides false,
                LocalReferenceLibraryProviderPublicationOnly provides false,
                LocalReferenceLibraryFullScenePreflight provides false,
                LocalReferenceLibraryTopChromeOverlayOnly provides true,
                LocalReferenceRetainedVirtualListProvider provides null,
                LocalVirtualListPersistentRuntime provides physicalRuntime,
                LocalVirtualListPresentationHostExternal provides true,
                LocalSceneBackgroundFrozen provides true,
                LocalUiFrameAnimationActive provides false,
                LocalReferenceRetainedLibraryPopulation provides false,
                LocalRetainedSceneMotionActive provides true,
                LocalRetainedScenePreflightOwnership provides true,
                LocalRetainedSceneItemTransform provides null,
            ) {
                currentContent(scene)
            }
        }
    }

    CompositionLocalProvider(
        LocalReferenceLibraryLayoutFrame provides effectiveFrame,
        LocalReferenceLibraryProviderRegistry provides registry,
        LocalReferenceLibraryProviderScene provides null,
        LocalReferenceLibraryProviderIdentity provides "",
        LocalReferenceLibraryBodyRender provides false,
        LocalReferenceLibraryProviderPublicationOnly provides false,
        LocalReferenceRetainedVirtualListProvider provides null,
        LocalVirtualListPersistentRuntime provides physicalRuntime,
        LocalVirtualListPresentationHostExternal provides true,
        LocalSceneBackgroundFrozen provides sceneContentFrozen,
        LocalReferenceRetainedLibraryPopulation provides false,
        LocalRetainedSceneMotionActive provides effectiveFrame.active,
        // GenericPivot is owned exactly once by the persistent VirtualList holder/LayoutRes layer.
        LocalRetainedSceneItemTransform provides null,
        ) {
        // One retained-layout VirtualList presentation owner for the complete library lifetime.
        // Pages only publish their viewport/provider/LayoutRes into the persistent runtime; this
        // Modifier.Node never moves between HOME/category parents.
        Box(modifier = modifier.fillMaxSize()) {
            val supportsRail = windowLayoutProfile.supportsPersistentLibraryRail
            val rowModifier = if (supportsRail) {
                Modifier.fillMaxSize()
            } else {
                Modifier
                    .widthIn(max = windowLayoutProfile.contentMaxWidth)
                    .fillMaxWidth()
                    .fillMaxHeight()
                    .align(Alignment.Center)
            }
            Row(modifier = rowModifier) {
                if (supportsRail) {
                    Spacer(
                        Modifier.width(
                            12.dp + windowLayoutProfile.libraryRailWidth + windowLayoutProfile.libraryRailGap
                        )
                    )
                }

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight(),
                contentAlignment = Alignment.Center,
            ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = windowLayoutProfile.libraryContentMaxWidth)
                    .fillMaxHeight()
                    .onGloballyPositioned { coordinates ->
                        val bounds = coordinates.boundsInRoot()
                        physicalRuntime.settledNodeRuntime.updatePresentationHostBoundsInRoot(
                            left = bounds.left,
                            top = bounds.top,
                        )
                    },
            ) {
            when (ReferenceLibraryPresentationHostBackend) {
                VirtualListPresentationHostBackend.COMPOSE_NODE -> {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .then(persistentListHazeSource)
                            .virtualListPresentationHost(
                                runtime = physicalRuntime.settledNodeRuntime,
                                externalTransform = externalPresentationTransform,
                                presentationVisibleProvider = presentationVisibleProvider,
                            ),
                    )
                }

                // Android View backend is mounted inside the one fixed ComposeVirtualList body so
                // its holder Views are descendants of the list's scrollable input owner. Keeping
                // it here as a sibling made the full-screen Compose scroll layer win hit testing and
                // prevented HOME ComposeView holders from receiving their own clicks.
                VirtualListPresentationHostBackend.ANDROID_VIEW -> Unit
            }

            // Exactly one real page/controller tree is mounted. NEXT exists only during the
            // preflight boundary below and is disposed before GenericPivot starts; from then on
            // CURRENT/NEXT are plain provider/LayoutRes records owned by the persistent list.
            VisibleController(presentationScene)
            transitionStandbyScene?.let { standby ->
                ProviderPreflight(standby)
                IncomingTopChrome(standby)
            }

            // One fixed VirtualList body consumes the provider pair. Only these record references
            // change at commit; neither a second page tree nor a second physical body exists.
            val bodyProvider = registry[currentScene]?.takeIf { provider ->
                !currentScene.isDetail() || provider.providerIdentity == roleProviderIdentity(currentScene)
            }
            val retainedBodyProvider = if (effectiveFrame.active) {
                val retainedScene = effectiveFrame.retainedScene
                registry[retainedScene]?.takeIf { provider ->
                    retainedScene == null ||
                        !retainedScene.isDetail() ||
                        provider.providerIdentity == roleProviderIdentity(retainedScene)
                }
            } else {
                null
            }
            if (bodyProvider != null) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .zIndex(5f),
                ) {
                    ComposeReferenceLibraryProviderBody(
                        provider = bodyProvider,
                        retainedProvider = retainedBodyProvider,
                        physicalPresentationExternalTransform = externalPresentationTransform,
                        physicalPresentationVisibleProvider = presentationVisibleProvider,
                        onOuterPopulationPublished = {
                            registry.markOuterPopulationBound(bodyProvider, retainedBodyProvider)
                        },
                        modifier = Modifier
                            .fillMaxSize()
                            .then(
                                if (ReferenceLibraryPresentationHostBackend == VirtualListPresentationHostBackend.ANDROID_VIEW) {
                                    persistentListHazeSource
                                } else {
                                    Modifier
                                }
                            ),
                    )
                }
                if (controllerVisible && currentScene == NavScene.HOME && !effectiveFrame.active) {
                    bodyProvider.state?.let { homeState ->
                        com.rawsmusic.core.ui.widget.index.LibraryScrollThumb(
                            state = homeState,
                            modifier = Modifier.align(Alignment.CenterEnd).zIndex(35f),
                        )
                    }
                }
            }

                if (!controllerVisible) {
                // reference player does not destroy the attached HOME/category Views merely because a
                // Settings/other scene covers VirtualList. Ordinary Raw holders already survive in
                // settledNodeRuntime; heterogeneous HOME/category holders are Compose-backed and
                // previously disappeared with the page controller, then re-entered at scroll=0 for
                // one layout before the remembered viewport was restored. Keep those exact movable
                // physical holders parked in the same owner instead. Alpha zero is intentional here:
                // these holders have already had a visible/display-list pass, so RenderThread may
                // prune drawing while their composition/identity/layout record remains retained.
                registry[presentationScene]?.takeIf { it.customProvider != null }?.let { parkedProvider ->
                    CompositionLocalProvider(LocalUiFrameAnimationActive provides false) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer { alpha = 0f },
                    ) {
                        ComposeReferencePreparedCustomPopulation(
                            provider = parkedProvider,
                            runtime = physicalRuntime,
                            modifier = Modifier.fillMaxSize(),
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
