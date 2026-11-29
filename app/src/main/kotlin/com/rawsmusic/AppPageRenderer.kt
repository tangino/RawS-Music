package com.rawsmusic

import android.net.Uri
import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import com.rawsmusic.core.common.ui.AppNoticeBus
import com.rawsmusic.core.common.model.isOnlineSongKey
import com.rawsmusic.core.common.model.FAVORITES_PLAYLIST_ID
import com.rawsmusic.core.common.model.DISLIKED_PLAYLIST_ID
import com.rawsmusic.module.online.playback.OnlinePlayResult
import com.rawsmusic.module.online.playback.OnlinePlaybackLauncher
import com.rawsmusic.module.online.playback.OnlineSourceMediaMapper
import com.rawsmusic.core.common.ui.AppNoticeIcon
import com.rawsmusic.core.ui.scene.pages.onlinePlaylistDetailArgument
import com.rawsmusic.module.online.model.OnlinePlatform
import com.rawsmusic.core.ui.scene.ExternalPageRenderer
import com.rawsmusic.core.ui.scene.GlobalSearchScope
import com.rawsmusic.core.ui.scene.NavScene
import com.rawsmusic.core.ui.scene.NavigationState
import com.rawsmusic.core.ui.widget.virtuallist.ComposeVirtualListState
import com.rawsmusic.helper.rememberSystemFileAccessGate
import com.rawsmusic.locale.localizedErrorMessage
import com.rawsmusic.module.data.prefs.PlaylistStore
import com.rawsmusic.module.data.prefs.PlaybackStatsStore
import com.rawsmusic.module.player.dsp.GraphicEQController
import com.rawsmusic.module.player.dsp.DynamicEqController
import com.rawsmusic.module.player.dsp.LoudnessBalanceController
import com.rawsmusic.module.player.dsp.MonoBassController
import com.rawsmusic.module.player.dsp.NativeDSPEngine
import com.rawsmusic.module.player.dsp.MoogLadderController
import com.rawsmusic.ui.analytics.AnalyticsScreen
import com.rawsmusic.ui.playlist.ATTITUDE_DISLIKED_PLAYLIST_ID
import com.rawsmusic.ui.playlist.ATTITUDE_FAVORITES_PLAYLIST_ID
import com.rawsmusic.ui.playlist.PlaylistDetailScreen
import com.rawsmusic.ui.playlist.attitudePlaylistView
import com.rawsmusic.ui.playlist.isAttitudePlaylistId
import com.rawsmusic.core.common.model.FAVORITES_PLAYLIST_ID
import com.rawsmusic.core.common.model.toAudioFile
import com.rawsmusic.core.common.model.playlistIdentityKey
import com.rawsmusic.core.common.prefs.PlayedPlaylistManager
import com.rawsmusic.module.data.repository.SongAttitudeRepository
import com.rawsmusic.ui.playlist.PlaylistScreen
import com.rawsmusic.ui.search.GlobalSearchScreen
import com.rawsmusic.ui.settings.LiquidGlassAudioSettingsScreen
import com.rawsmusic.ui.settings.LiquidGlassBassTrebleBoostScreen
import com.rawsmusic.ui.settings.LiquidGlassCompressorScreen
import com.rawsmusic.ui.settings.LiquidGlassAudioEffectsScreen
import com.rawsmusic.ui.settings.LiquidGlassPEQScreen
import com.rawsmusic.ui.settings.LiquidGlassPanoramic360Screen
import com.rawsmusic.ui.settings.LiquidGlassSpatialSoundScreen
import com.rawsmusic.ui.settings.LiquidGlassSurround360Screen
import com.rawsmusic.ui.settings.LiquidGlassUsbDacSettingsScreen
import com.rawsmusic.ui.settings.TransitionSettingsActivity
import com.rawsmusic.ui.albums.AlbumDetailPageCompose
import com.rawsmusic.ui.webdav.WebDavPageCompose
import java.io.BufferedReader
import java.io.InputStreamReader
import kotlinx.coroutines.launch

// 设置页面 Activity 映射（internal 供 MainActivity 使用）
internal val SETTINGS_ACTIVITY_MAP = mapOf<NavScene, Class<*>>(
    NavScene.HDR_SETTINGS to com.rawsmusic.ui.settings.HdrSettingsActivity::class.java,
    NavScene.APPEARANCE to com.rawsmusic.ui.settings.AppearanceActivity::class.java,
    NavScene.ALBUM_ART_SETTINGS to com.rawsmusic.ui.settings.AlbumArtActivity::class.java,
    NavScene.GLOBAL_FONT_SETTINGS to com.rawsmusic.ui.settings.GlobalFontSettingsActivity::class.java,
    NavScene.LYRIC_FONT_SETTINGS to com.rawsmusic.ui.settings.LyricFontSettingsActivity::class.java,
    NavScene.LYRIC_MANAGEMENT to com.rawsmusic.ui.settings.LyricManagementActivity::class.java,
    NavScene.PLAYER_INTERFACE to com.rawsmusic.ui.settings.PlayerInterfaceActivity::class.java,
    NavScene.STATUS_BAR_LYRIC to com.rawsmusic.ui.settings.StatusBarLyricActivity::class.java,
    NavScene.WEBDAV_BACKUP to com.rawsmusic.ui.settings.WebDavBackupActivity::class.java,
    NavScene.AUDIO_SETTINGS to com.rawsmusic.ui.settings.AudioSettingsActivity::class.java,
    NavScene.USB_DAC_SETTINGS to com.rawsmusic.ui.settings.UsbDacSettingsActivity::class.java,
    NavScene.ABOUT to com.rawsmusic.ui.settings.AboutActivity::class.java,
    NavScene.SCAN_SETTINGS to com.rawsmusic.ui.settings.ScanSettingsActivity::class.java,
    NavScene.TRANSITION_SETTINGS to TransitionSettingsActivity::class.java,
    NavScene.PERSONALIZATION_SETTINGS to com.rawsmusic.ui.settings.PersonalizationSettingsActivity::class.java,
    NavScene.AUDIO_EFFECTS to com.rawsmusic.ui.settings.AudioEffectsActivity::class.java,
)

/**
 * app 模块页面渲染器。
 *
 * - 设置子页面：启动独立 Activity（系统默认过渡动画），不修改 NavigationState
 * - 根设置页面：inline 渲染（主页 tab），回调直接启动 Activity
 * - 功能页面：inline 渲染
 */
class AppPageRendererImpl(
    private val navState: NavigationState? = null
) : ExternalPageRenderer {

    /** 启动设置子页面 Activity，不修改 NavigationState */
    private fun launchSettings(context: android.content.Context, scene: NavScene) {
        val cls = SETTINGS_ACTIVITY_MAP[scene] ?: return
        context.startActivity(Intent(context, cls))
    }

    @Composable
    override fun RenderPage(
        scene: NavScene,
        onBack: () -> Unit,
        argument: String,
        virtualListState: ComposeVirtualListState?,
    ): Boolean {
        val context = LocalContext.current
        val withSystemFileAccess = rememberSystemFileAccessGate()
        val activity = context as? MainActivity
        val pc = activity?.playerController

        // ==================== 设置子页面 → 启动 Activity，不渲染 ====================
        if (scene in SETTINGS_ACTIVITY_MAP) {
            // LaunchedEffect(Unit) 确保只启动一次，返回 true 避免底层渲染占位页。
            LaunchedEffect(Unit) {
                launchSettings(context, scene)
                navState?.navigateToSettings()
            }
            return true
        }

        when (scene) {
            // ==================== 功能页面（inline） ====================
            NavScene.WEBDAV -> WebDavPageCompose(onBack = onBack)

            NavScene.ANALYTICS -> {
                val statsStore = PlaybackStatsStore.getInstance(context)
                AnalyticsScreen(statsStore = statsStore, onBack = onBack)
            }

            NavScene.PLAYLISTS,
            NavScene.PLAYLIST_LIST -> {
                val playlistStore = PlaylistStore.getInstance(context)
                val librarySongs by com.rawsmusic.module.data.repository.MusicRepository.songs.collectAsState()
                val playState = pc?.playState?.collectAsState()?.value
                val isPlaying = playState == com.rawsmusic.core.common.model.PlayState.PLAYING
                val scope = rememberCoroutineScope()
                PlaylistScreen(
                    playlistStore = playlistStore,
                    librarySongs = librarySongs,
                    isPlaying = isPlaying,
                    onTogglePlayEngine = {
                        val controller = activity?.ensureRuntimeController("playlists_toggle") ?: pc
                        if (controller?.isPlaying == true) {
                            controller.pause()
                        } else {
                            controller?.resume()
                        }
                    },
                    onBack = onBack,
                    virtualListState = virtualListState,
                    onPlaylistClick = { playlistId, _ ->
                        navState?.navigateTo(NavScene.PLAYLIST_DETAIL_PAGE, playlistId)
                    },
                    onOnlinePlaylistClick = { platform, remoteId ->
                        navState?.navigateTo(
                            NavScene.ONLINE_PLAYLIST_DETAIL,
                            onlinePlaylistDetailArgument(platform, remoteId),
                        )
                    },
                    onNavigateToOnlineSquare = {
                        navState?.navigateTo(NavScene.ONLINE_MUSIC)
                    },
                    onPlayLocalPlaylist = { playlist ->
                        val songs = if (isAttitudePlaylistId(playlist.id)) {
                            val dislikedKeys = com.rawsmusic.module.data.repository.SongAttitudeRepository.dislikedKeys.value
                            attitudePlaylistView(context, playlistStore, librarySongs, playlist.id, dislikedKeys)?.songs
                                .orEmpty()
                                .map { it.toAudioFile() }
                        } else {
                            playlistStore.resolveOrderedPlaylistSongs(playlist, librarySongs)
                        }
                        if (songs.isNotEmpty()) {
                            val first = songs.first()
                            val cover = playlist.coverUrl?.takeIf { it.isNotBlank() }
                                ?: first.coverKey.takeIf { it.isNotBlank() }
                                ?: first.albumArtPath.takeIf { it.isNotBlank() }.orEmpty()
                            val controller = activity?.ensureRuntimeController("playlists_play_local") ?: pc
                            controller?.appendPlaylistToQueue(songs) { addedCount, startedPlayback ->
                                when {
                                    startedPlayback -> {
                                        PlayedPlaylistManager.recordPlayedPlaylist(
                                            id = playlist.id,
                                            name = playlist.name,
                                            isOnline = false,
                                            platformId = "",
                                            coverUrl = cover,
                                            trackCount = songs.size,
                                            lastPlayedSongTitle = first.title,
                                            lastPlayedSongArtist = first.artist,
                                        )
                                        AppNoticeBus.post(
                                            message = context.getString(
                                                R.string.playlist_started_and_queued_notice,
                                                playlist.name,
                                                addedCount,
                                            ),
                                            icon = AppNoticeIcon.QUEUE,
                                        )
                                    }
                                    addedCount > 0 -> {
                                        AppNoticeBus.post(
                                            message = context.getString(
                                                R.string.playlist_added_to_queue_notice,
                                                playlist.name,
                                                addedCount,
                                            ),
                                            icon = AppNoticeIcon.QUEUE,
                                        )
                                    }
                                    else -> {
                                        AppNoticeBus.post(
                                            message = context.getString(
                                                R.string.playlist_already_in_queue_notice,
                                                playlist.name,
                                            ),
                                            icon = AppNoticeIcon.QUEUE,
                                        )
                                    }
                                }
                            }
                        } else {
                            AppNoticeBus.error("歌单暂无可播放曲目")
                        }
                    },
                    onPlayOnlinePlaylist = { entity ->
                        val platform = OnlinePlatform.fromId(entity.platform)
                        if (platform != null) {
                            scope.launch {
                                AppNoticeBus.post("正在获取在线歌单...", AppNoticeIcon.PLAYLIST)
                                val repo = com.rawsmusic.module.online.repository.OnlineMusicRepository.getInstance()
                                repo.getPlaylistDetail(entity.remoteId, platform).onSuccess { (_, songs) ->
                                    if (songs.isNotEmpty()) {
                                        val first = songs.first()
                                        OnlinePlaybackLauncher.play(context, first, queue = songs, index = 0)
                                        PlayedPlaylistManager.recordPlayedPlaylist(
                                            id = entity.remoteId,
                                            name = entity.title,
                                            isOnline = true,
                                            platformId = entity.platform,
                                            coverUrl = entity.coverUrl.orEmpty(),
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
                    },
                )
            }

            NavScene.PLAYLIST_DETAIL_PAGE -> {
                val playlistStore = PlaylistStore.getInstance(context)
                val playlists by playlistStore.playlists.collectAsState()
                val librarySongs by com.rawsmusic.module.data.repository.MusicRepository.songs.collectAsState()
                // 读一次「不喜欢」集合，伪歌单详情的曲目才会随态度变化重组。
                val dislikedKeys by com.rawsmusic.module.data.repository.SongAttitudeRepository.dislikedKeys.collectAsState()
                val scope = rememberCoroutineScope()
                var rememberedArgument by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(argument) }
                if (argument.isNotBlank() && argument != rememberedArgument) {
                    rememberedArgument = argument
                }
                val effectiveArgument = argument.takeIf { it.isNotBlank() } ?: rememberedArgument
                // 伪歌单（喜欢 / 不喜欢）不落盘，按需即时构造并记忆，防止转场每一帧重复构造大列表；真实歌单照旧按 id 查。
                val playlist = androidx.compose.runtime.remember(effectiveArgument, playlists, librarySongs, dislikedKeys) {
                    if (isAttitudePlaylistId(effectiveArgument)) {
                        attitudePlaylistView(context, playlistStore, librarySongs, effectiveArgument, dislikedKeys)
                    } else {
                        playlists.find { it.id == effectiveArgument }
                    }
                }
                PlaylistDetailScreen(
                    playlistStore = playlistStore,
                    playlist = playlist,
                    librarySongs = librarySongs,
                    playingSongId = pc?.currentSong?.collectAsState()?.value?.id ?: -1L,
                    onBack = onBack,
                    onPlaySong = { songs, index ->
                        val clicked = songs.getOrNull(index)
                        if (clicked == null) {
                            com.rawsmusic.core.common.utils.AppLogger.w(
                                "PlaylistDetail",
                                "onPlaySong ignored: index=$index out of bounds size=${songs.size}",
                            )
                            return@PlaylistDetailScreen
                        }
                        val controller = activity?.ensureRuntimeController("playlist_detail_play") ?: pc
                        if (controller == null) {
                            com.rawsmusic.core.common.utils.AppLogger.w(
                                "PlaylistDetail",
                                "onPlaySong ignored: controller unavailable title=${clicked.title}",
                            )
                            return@PlaylistDetailScreen
                        }
                        controller.play(clicked, songs, index)
                        val coverPath = playlist?.coverUrl?.takeIf { it.isNotBlank() }
                            ?: clicked.coverKey.takeIf { it.isNotBlank() }
                            ?: songs.firstOrNull { it.coverKey.isNotBlank() }?.coverKey
                            ?: clicked.albumArtPath.takeIf { it.isNotBlank() }
                            ?: songs.firstOrNull { it.albumArtPath.isNotBlank() }?.albumArtPath.orEmpty()
                        if (playlist != null) {
                            PlayedPlaylistManager.recordPlayedPlaylist(
                                id = playlist.id,
                                name = playlist.name,
                                isOnline = false,
                                platformId = "",
                                coverUrl = coverPath,
                                trackCount = songs.size,
                            )
                        }
                    },
                    onRemoveSong = { song ->
                        val targetId = effectiveArgument
                        val targetName = playlist?.name ?: return@PlaylistDetailScreen
                        val candidateKeys = playlistStore.resolveStoredKeysForRemoval(playlist, listOf(song))
                        scope.launch {
                            try {
                                val changed = when (targetId) {
                                    ATTITUDE_FAVORITES_PLAYLIST_ID, FAVORITES_PLAYLIST_ID -> {
                                        val removedKeys = playlistStore.removeFavoriteSongs(listOf(song))
                                        val onlineKeys = removedKeys.filter {
                                            isOnlineSongKey(it) || isOnlineSongKey(it.removePrefix("path|"))
                                        }
                                        if (onlineKeys.isNotEmpty()) {
                                            SongAttitudeRepository.setOnlineFavorites(context, onlineKeys, false)
                                        }
                                        removedKeys.isNotEmpty()
                                    }
                                    ATTITUDE_DISLIKED_PLAYLIST_ID -> {
                                        candidateKeys.forEach { SongAttitudeRepository.removeDislike(context, it) }
                                        playlistStore.removeSongsFromPlaylist(DISLIKED_PLAYLIST_ID, candidateKeys)
                                        true
                                    }
                                    else -> playlistStore.removeSongsFromPlaylist(targetId, candidateKeys) > 0
                                }
                                if (changed) {
                                    com.rawsmusic.helper.playlistSongChangeMessage(context, listOf(song.title), targetName, true)
                                        ?.let { AppNoticeBus.post(it,
                                            AppNoticeIcon.PLAYLIST,
                                            com.rawsmusic.core.common.ui.AppNoticeAnimation.DELETE) }
                                }
                            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                                throw cancelled
                            } catch (error: Throwable) {
                                AppNoticeBus.error(context.getString(com.rawsmusic.R.string.ui_playlist_remove_failed))
                            }
                        }
                    },
                    onRemoveSongs = { selectedSongs ->
                        val targetId = effectiveArgument
                        val targetName = playlist?.name ?: return@PlaylistDetailScreen
                        if (selectedSongs.isEmpty()) return@PlaylistDetailScreen
                        val candidateKeys = playlistStore.resolveStoredKeysForRemoval(playlist, selectedSongs)
                        scope.launch {
                            try {
                                val removedCount = when (targetId) {
                                    ATTITUDE_FAVORITES_PLAYLIST_ID, FAVORITES_PLAYLIST_ID -> {
                                        val removedKeys = playlistStore.removeFavoriteSongs(selectedSongs)
                                        val onlineKeys = removedKeys.filter {
                                            isOnlineSongKey(it) || isOnlineSongKey(it.removePrefix("path|"))
                                        }
                                        if (onlineKeys.isNotEmpty()) {
                                            SongAttitudeRepository.setOnlineFavorites(context, onlineKeys, false)
                                        }
                                        removedKeys.size
                                    }
                                    ATTITUDE_DISLIKED_PLAYLIST_ID -> {
                                        candidateKeys.forEach { SongAttitudeRepository.removeDislike(context, it) }
                                        playlistStore.removeSongsFromPlaylist(DISLIKED_PLAYLIST_ID, candidateKeys)
                                        candidateKeys.size
                                    }
                                    else -> playlistStore.removeSongsFromPlaylist(targetId, candidateKeys)
                                }
                                if (removedCount > 0) {
                                    com.rawsmusic.helper.playlistSongChangeMessage(
                                        context,
                                        selectedSongs.map { it.title },
                                        targetName,
                                        true
                                    )?.let {
                                        AppNoticeBus.post(
                                            it,
                                            AppNoticeIcon.PLAYLIST,
                                            com.rawsmusic.core.common.ui.AppNoticeAnimation.DELETE
                                        )
                                    }
                                }
                            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                                throw cancelled
                            } catch (error: Throwable) {
                                AppNoticeBus.error(context.getString(com.rawsmusic.R.string.ui_playlist_remove_failed))
                            }
                        }
                    }
                )
            }

            NavScene.SEARCH -> {
                GlobalSearchScreen(
                    initialScope = GlobalSearchScope.fromToken(argument),
                    onBack = onBack,
                    onSongClick = { song -> activity?.playSongFromSearch(song) },
                    onCategoryClick = { scope, key ->
                        val target = when (scope) {
                            GlobalSearchScope.ALBUM -> NavScene.ALBUM_DETAIL
                            GlobalSearchScope.ARTIST -> NavScene.ARTIST_DETAIL
                            GlobalSearchScope.FOLDER -> NavScene.FOLDER_DETAIL
                            GlobalSearchScope.GENRE -> NavScene.GENRE_DETAIL
                            GlobalSearchScope.YEAR -> NavScene.YEAR_DETAIL
                            GlobalSearchScope.COMPOSER -> NavScene.COMPOSER_DETAIL
                            GlobalSearchScope.SONG -> null
                        }
                        target?.let { navState?.navigateTo(it, Uri.encode(key)) }
                    },
                    onShuffle = { songs -> activity?.playShuffledSearchResults(songs) }
                )
            }

            NavScene.AUDIO_EFFECTS -> {
                val peqController = remember(pc) {
                    try {
                        pc?.ensurePEQConnected()
                        pc?.peqController
                    } catch (_: Exception) {
                        null
                    }
                }
                val graphicEqController = remember(pc) {
                    try {
                        pc?.ensureGraphicEQConnected()
                        pc?.graphicEqController
                    } catch (_: Exception) {
                        null
                    }
                }
                val experimentalGainController = remember(pc) {
                    try {
                        pc?.ensureExperimentalGainConnected()
                        pc?.experimentalGainController
                    } catch (_: Exception) {
                        null
                    }
                }
                val loudnessBalanceController = remember(pc) {
                    try {
                        pc?.ensureLoudnessBalanceConnected()
                        pc?.loudnessBalanceController
                            ?: LoudnessBalanceController(NativeDSPEngine())
                    } catch (_: Exception) {
                        LoudnessBalanceController(NativeDSPEngine())
                    }
                }
                val monoBassController = remember(pc) {
                    try {
                        pc?.ensureMonoBassConnected()
                        pc?.monoBassController ?: MonoBassController(NativeDSPEngine())
                    } catch (_: Exception) {
                        MonoBassController(NativeDSPEngine())
                    }
                }
                val dynamicEqController = remember(pc) {
                    try {
                        pc?.ensureDynamicEqConnected()
                        pc?.dynamicEqController ?: DynamicEqController(NativeDSPEngine())
                    } catch (_: Exception) {
                        DynamicEqController(NativeDSPEngine())
                    }
                }
                val moogLadderController = remember(pc) {
                    try {
                        pc?.ensureMoogLadderConnected()
                        pc?.moogLadderController ?: MoogLadderController(NativeDSPEngine())
                    } catch (_: Exception) {
                        MoogLadderController(NativeDSPEngine())
                    }
                }
                var pendingPeqExportJson by remember { mutableStateOf<String?>(null) }
                var importedPeqFileContent by remember { mutableStateOf<String?>(null) }
                val peqExportLauncher = rememberLauncherForActivityResult(
                    ActivityResultContracts.CreateDocument("application/json")
                ) { uri: Uri? ->
                    uri?.let { writeJsonToUri(context, it, pendingPeqExportJson.orEmpty()) }
                    pendingPeqExportJson = null
                }
                val peqImportLauncher = rememberLauncherForActivityResult(
                    ActivityResultContracts.OpenDocument()
                ) { uri: Uri? ->
                    uri?.let { importedPeqFileContent = readJsonFromUri(context, it) }
                }
                val fftConvolverController = remember(pc) {
                    try {
                        pc?.ensureFftConvolverConnected()
                        pc?.fftConvolverController
                    } catch (_: Exception) {
                        null
                    }
                }
                val compressorController = remember(pc) {
                    try {
                        pc?.ensureCompressorConnected()
                        pc?.compressorController
                    } catch (_: Exception) {
                        null
                    }
                }
                val bassBoostController = remember(pc) {
                    try {
                        pc?.ensureBassBoostConnected()
                        pc?.bassBoostController
                    } catch (_: Exception) {
                        null
                    }
                }
                val trebleBoostController = remember(pc) {
                    try {
                        pc?.ensureTrebleBoostConnected()
                        pc?.trebleBoostController
                    } catch (_: Exception) {
                        null
                    }
                }
                val speakerOutputElasticityController = remember(pc) {
                    try {
                        pc?.ensureSpeakerOutputElasticityConnected()
                        pc?.speakerOutputElasticityController
                    } catch (_: Exception) {
                        null
                    }
                }
                val surround360Controller = remember(pc) {
                    try {
                        pc?.ensureSurround360Connected()
                        pc?.surround360Controller
                    } catch (_: Exception) {
                        null
                    }
                }
                val panoramic360Controller = remember(pc) {
                    try {
                        pc?.ensurePanoramic360Connected()
                        pc?.panoramic360Controller
                    } catch (_: Exception) {
                        null
                    }
                }

                LiquidGlassAudioEffectsScreen(
                    onNavigateToPEQ = { navState?.navigateTo(NavScene.PEQ) },
                    onTogglePEQ = { enabled -> peqController?.setEnabled(enabled) },
                    peqController = peqController,
                    graphicEqController = graphicEqController,
                    experimentalGainController = experimentalGainController,
                    loudnessBalanceController = loudnessBalanceController,
                    monoBassController = monoBassController,
                    dynamicEqController = dynamicEqController,
                    moogLadderController = moogLadderController,
                    fftConvolverController = fftConvolverController,
                    compressorController = compressorController,
                    bassBoostController = bassBoostController,
                    trebleBoostController = trebleBoostController,
                    speakerOutputElasticityController = speakerOutputElasticityController,
                    surround360Controller = surround360Controller,
                    panoramic360Controller = panoramic360Controller,
                    reverbController = pc?.reverbController,
                    onExportPeqToFile = { json ->
                        pendingPeqExportJson = json
                        withSystemFileAccess {
                            peqExportLauncher.launch("PEQ_preset_${System.currentTimeMillis()}.peq.json")
                        }
                    },
                    onImportPeqFromFile = {
                        withSystemFileAccess {
                            peqImportLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
                        }
                    },
                    importedPeqFileContent = importedPeqFileContent,
                    onImportedPeqFileContentConsumed = { importedPeqFileContent = null },
                    onBack = onBack
                )
            }

            NavScene.PEQ -> {
                val controller = remember(pc) {
                    try {
                        pc?.ensurePEQConnected()
                        pc?.peqController
                    } catch (_: Exception) {
                        null
                    }
                }
                var pendingExportJson by remember { mutableStateOf<String?>(null) }
                var importedFileContent by remember { mutableStateOf<String?>(null) }
                val exportLauncher = rememberLauncherForActivityResult(
                    ActivityResultContracts.CreateDocument("application/json")
                ) { uri: Uri? ->
                    uri?.let { writeJsonToUri(context, it, pendingExportJson.orEmpty()) }
                    pendingExportJson = null
                }
                val importLauncher = rememberLauncherForActivityResult(
                    ActivityResultContracts.OpenDocument()
                ) { uri: Uri? ->
                    uri?.let { importedFileContent = readJsonFromUri(context, it) }
                }

                if (controller != null) {
                    LiquidGlassPEQScreen(
                        peqController = controller,
                        onBack = onBack,
                        onExportToFile = { json ->
                            pendingExportJson = json
                            withSystemFileAccess {
                                exportLauncher.launch("PEQ_preset_${System.currentTimeMillis()}.peq.json")
                            }
                        },
                        onImportFromFile = {
                            withSystemFileAccess {
                                importLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
                            }
                        },
                        importedFileContent = importedFileContent,
                        onImportedFileContentConsumed = { importedFileContent = null }
                    )
                }
            }

            NavScene.SPATIAL_SOUND -> {
                LiquidGlassSpatialSoundScreen(onBack = onBack)
            }

            NavScene.COMPRESSOR -> {
                val controller = remember(pc) {
                    try {
                        pc?.ensureCompressorConnected()
                        pc?.compressorController
                    } catch (_: Exception) {
                        null
                    }
                }
                if (controller != null) {
                    LiquidGlassCompressorScreen(
                        compressorController = controller,
                        onBack = onBack
                    )
                }
            }

            NavScene.BASS_TREBLE_BOOST -> {
                val bassController = remember(pc) {
                    try {
                        pc?.ensureBassBoostConnected()
                        pc?.bassBoostController
                    } catch (_: Exception) {
                        null
                    }
                }
                val trebleController = remember(pc) {
                    try {
                        pc?.ensureTrebleBoostConnected()
                        pc?.trebleBoostController
                    } catch (_: Exception) {
                        null
                    }
                }
                if (bassController != null && trebleController != null) {
                    LiquidGlassBassTrebleBoostScreen(
                        bassBoostController = bassController,
                        trebleBoostController = trebleController,
                        onBack = onBack
                    )
                }
            }

            NavScene.SURROUND_360 -> {
                val controller = remember(pc) {
                    try {
                        pc?.ensureSurround360Connected()
                        pc?.surround360Controller
                    } catch (_: Exception) {
                        null
                    }
                }
                if (controller != null) {
                    LiquidGlassSurround360Screen(
                        controller = controller,
                        onBack = onBack
                    )
                }
            }

            NavScene.PANORAMIC_360 -> {
                val controller = remember(pc) {
                    try {
                        pc?.ensurePanoramic360Connected()
                        pc?.panoramic360Controller
                    } catch (_: Exception) {
                        null
                    }
                }
                if (controller != null) {
                    LiquidGlassPanoramic360Screen(
                        controller = controller,
                        onBack = onBack
                    )
                }
            }

            NavScene.AUDIO_SETTINGS -> {
                LaunchedEffect(Unit) {
                    context.startActivity(
                        Intent(context, com.rawsmusic.ui.settings.AudioSettingsActivity::class.java)
                            .setPackage(context.packageName)
                    )
                    navState?.navigateHome()
                }
            }

            NavScene.USB_DAC_SETTINGS -> {
                LaunchedEffect(Unit) {
                    context.startActivity(
                        Intent(context, com.rawsmusic.ui.settings.UsbDacSettingsActivity::class.java)
                            .setPackage(context.packageName)
                    )
                    navState?.navigateHome()
                }
            }

            NavScene.ALBUM_DETAIL -> {
                val parts = argument.split("|")
                if (parts.size >= 2) {
                    AlbumDetailPageCompose(
                        albumName = parts[0],
                        albumArtist = parts[1],
                        coverPath = parts.getOrElse(2) { "" },
                        onBack = onBack
                    )
                }
            }

            else -> return false
        }
        return true
    }

    private fun writeJsonToUri(context: android.content.Context, uri: Uri, json: String) {
        try {
            context.contentResolver.openOutputStream(uri)?.use { it.write(json.toByteArray()) }
            AppNoticeBus.post(
                message = context.getString(com.rawsmusic.R.string.preset_saved),
                icon = AppNoticeIcon.EQUALIZER,
            )
        } catch (e: Exception) {
            AppNoticeBus.error(
                context.getString(
                    com.rawsmusic.R.string.preset_save_failed,
                    context.localizedErrorMessage(e, com.rawsmusic.R.string.ui_unknown_error),
                )
            )
        }
    }

    private fun readJsonFromUri(context: android.content.Context, uri: Uri): String? {
        return try {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                BufferedReader(InputStreamReader(stream)).readText()
            }
        } catch (e: Exception) {
            AppNoticeBus.error(
                context.getString(
                    com.rawsmusic.R.string.preset_read_failed,
                    context.localizedErrorMessage(e, com.rawsmusic.R.string.ui_unknown_error),
                )
            )
            null
        }
    }
}
