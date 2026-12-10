package com.rawsmusic.module.online.sync

import android.content.Context
import com.rawsmusic.core.common.model.FAVORITES_PLAYLIST_ID
import com.rawsmusic.core.common.ui.AppNoticeBus
import com.rawsmusic.core.common.ui.AppNoticeIcon
import com.rawsmusic.core.common.utils.AppLogger
import com.rawsmusic.module.data.prefs.AppPreferences
import com.rawsmusic.module.data.prefs.PlaylistGroupOpResult
import com.rawsmusic.module.data.prefs.PlaylistGroupStore
import com.rawsmusic.module.data.prefs.PlaylistStore
import com.rawsmusic.module.data.repository.SongAttitudeRepository
import com.rawsmusic.module.online.store.OnlinePlaylistFavoriteStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicBoolean

/** 一次上传所需的三个 JSON 串 + 统计（统计用于 UI 提示与自检）。 */
data class CloudPlaylistPayload(
    val playlistsJson: String,
    /** 普通歌单数（不含两个系统歌单）。 */
    val localPlaylistCount: Int,
    val onlineFavoriteCount: Int,
    /** 系统歌单里承载的喜欢 / 不喜欢条目数，便于「上传了多少」的提示。 */
    val favoriteCount: Int,
    val dislikedCount: Int,
)

/** 还原结果，用于给用户「还原了多少」的明确反馈。 */
data class CloudRestoreReport(
    val playlistsWritten: Int,
    val groupsCreated: Int,
    val favoritesApplied: Int,
    val dislikedApplied: Int,
    val onlineFavoritesApplied: Int,
    val updatedAt: Long,
)

/**
 * 歌单云同步的业务编排（P2-12 的上传侧）。
 *
 * 分工：[CloudPlaylistJson] 负责**格式**，[CloudSyncClient] 负责**传输**，
 * 这里负责**把本地四处数据源装配成一次上传**。
 *
 * ## 为什么上传前必须先把四个 Store 都 refresh 一遍
 *
 * 本工程的 DAO 全是 `suspend`、不返回 `Flow`（`AGENTS.MD` §5.3），各 Store 的 `StateFlow`
 * 只在被 `refresh` 之后才是新鲜数据。云同步是「一次性快照」操作，**用陈旧的内存态上传会把
 * 云端数据写回旧版本**（而且因为服务端是 last-write-wins，旧数据会真的覆盖掉新数据）。
 * 所以这里宁可多查四次库，也要保证快照是最新的。
 *
 * ## 喜欢/不喜欢为什么要拆进两个系统歌单
 *
 * 契约（`docs/cloud-sync-contract.md` §4）里喜欢/不喜欢**没有独立表或接口**，
 * 而是作为 `我喜欢的音乐` / `不喜欢的音乐` 两个系统歌单塞进 `playlists_json`，
 * 每首歌上带 `isFavorite` / `isDisliked` 标记。这是跨端互认的锚点，不要改成自定义结构。
 *
 * 在线曲的「喜欢」没有本地元数据（只有 `online://` key），所以用
 * [CloudPlaylistJson.songOfKey] 上传 —— 身份在 `path` 里，服务端按 `path` 去重，认得出。
 */
object CloudPlaylistSyncService {

    private const val TAG = "CloudSync"
    private const val AUTO_UPLOAD_DELAY_MS = 3_000L
    private const val COLD_START_PULL_DELAY_MS = 800L

    private val autoUploadScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val autoUploadMutex = Mutex()
    private val autoUploadInstalled = AtomicBoolean(false)
    private val coldStartPullTriggered = AtomicBoolean(false)
    private val isRestoring = AtomicBoolean(false)

    @Volatile
    private var pendingAutoUploadJob: Job? = null

    /**
     * 冷启动自动增量同步：
     * 每次应用进程冷启动进入主界面时仅执行一次；若用户已登录 Cloudflare D1 同步账号，
     * 则延迟片刻避开首帧渲染高峰后，在后台从云端拉取歌单并以增量合并模式（`merge`）落盘，
     * 完成后通过全局 Toast（`AppNoticeBus`）提示用户。
     */
    fun triggerColdStartIncrementalPullIfNeeded(context: Context) {
        if (!CloudSyncClient.isConfigured()) return
        if (!coldStartPullTriggered.compareAndSet(false, true)) return
        val appContext = context.applicationContext
        autoUploadScope.launch {
            delay(COLD_START_PULL_DELAY_MS)
            if (!CloudSyncClient.isConfigured()) return@launch
            autoUploadMutex.withLock {
                if (!CloudSyncClient.isConfigured()) return@withLock
                AppLogger.i(TAG, "触发冷启动云端歌单自动增量同步")
                when (val result = restore(context = appContext, mode = CloudSyncClient.MODE_MERGE)) {
                    is CloudSyncResult.Success -> {
                        val report = result.data
                        AppLogger.i(
                            TAG,
                            "冷启动云端歌单增量同步完成: playlists=${report.playlistsWritten}, " +
                                "favorites=${report.favoritesApplied}, disliked=${report.dislikedApplied}, " +
                                "onlineFavorites=${report.onlineFavoritesApplied}",
                        )
                        val msg = if (report.playlistsWritten > 0) {
                            "云端歌单已自动增量同步（${report.playlistsWritten} 个歌单）"
                        } else {
                            "云端歌单已自动增量同步"
                        }
                        AppNoticeBus.post(
                            message = msg,
                            icon = AppNoticeIcon.PLAYLIST,
                        )
                    }
                    is CloudSyncResult.Failure -> {
                        if (result.code == 404) {
                            AppLogger.i(TAG, "冷启动云端歌单增量同步跳过：云端暂无歌单备份")
                        } else {
                            AppLogger.w(TAG, "冷启动云端歌单增量同步失败: code=${result.code}, msg=${result.message}")
                            AppNoticeBus.error("云端歌单自动同步失败：${result.message}")
                        }
                    }
                }
            }
        }
    }

    /**
     * 安装歌单歌曲增删自动同步监听：
     * 当用户向歌单添加歌曲或从歌单移除歌曲时，防抖延迟 3 秒后自动在后台以覆盖模式（`overwrite`）上传同步至云端，
     * 完成后通过全局 Toast（`AppNoticeBus`）提示用户。
     */
    fun installAutoUploadObserver(context: Context) {
        if (!autoUploadInstalled.compareAndSet(false, true)) return
        val appContext = context.applicationContext
        PlaylistStore.addOnPlaylistSongsMutatedListener { playlistId, reason ->
            scheduleAutoOverwriteUpload(appContext, playlistId, reason)
        }
        AppLogger.i(TAG, "已启用歌单歌曲增删 3 秒延迟自动后台覆盖同步监听")
    }

    private fun scheduleAutoOverwriteUpload(
        context: Context,
        playlistId: String,
        reason: String,
    ) {
        if (isRestoring.get()) return
        if (!CloudSyncClient.isConfigured()) return

        pendingAutoUploadJob?.cancel()
        pendingAutoUploadJob = autoUploadScope.launch {
            delay(AUTO_UPLOAD_DELAY_MS)
            if (isRestoring.get() || !CloudSyncClient.isConfigured()) return@launch
            autoUploadMutex.withLock {
                if (isRestoring.get() || !CloudSyncClient.isConfigured()) return@withLock
                AppLogger.i(TAG, "触发歌单自动后台覆盖同步: playlistId=$playlistId, reason=$reason")
                when (val result = upload(context = context, mode = CloudSyncClient.MODE_OVERWRITE)) {
                    is CloudSyncResult.Success -> {
                        AppLogger.i(TAG, "歌单自动覆盖同步完成: count=${result.data}")
                        AppNoticeBus.post(
                            message = "歌单已自动同步至云端",
                            icon = AppNoticeIcon.PLAYLIST,
                        )
                    }
                    is CloudSyncResult.Failure -> {
                        AppLogger.w(TAG, "歌单自动覆盖同步失败: ${result.message}")
                        AppNoticeBus.error("歌单自动同步失败：${result.message}")
                    }
                }
            }
        }
    }

    /** 组装上传载荷。会先刷新四个数据源，确保快照新鲜。 */
    suspend fun buildPayload(
        context: Context,
        selectedLocalIds: Set<String>? = null,
        selectedOnlineKeys: Set<String>? = null,
        includeFavorites: Boolean = true,
        includeDisliked: Boolean = true,
    ): CloudPlaylistPayload {
        val store = PlaylistStore.getInstance(context)
        // 等 Room 侧完成首次水合，否则可能拿到空列表。
        store.awaitBackupReady()

        PlaylistGroupStore.refresh(context)
        SongAttitudeRepository.refresh(context)
        OnlinePlaylistFavoriteStore.refresh(context)

        val playlists = store.playlists.value
        val groupOf = PlaylistGroupStore.playlistGroups.value
        val favoriteKeys = store.favoriteSongKeys()
        val dislikedKeys = SongAttitudeRepository.dislikedKeys.value
        val onlineFavoriteKeys = SongAttitudeRepository.onlineFavoriteKeys.value

        // ① 普通歌单：排除系统 favorites —— 它由下面的系统歌单承载，重复上传会让服务端按 name
        //    合并出两个同名歌单（一个是真歌单、一个是系统语义），语义混乱。
        val localDtos = playlists
            .filterNot { it.isFavorites }
            .filter { selectedLocalIds == null || it.id in selectedLocalIds }
            .map { playlist ->
                CloudPlaylistJson.localPlaylist(
                    playlist = playlist,
                    groupName = groupOf[playlist.id] ?: CloudPlaylistJson.DEFAULT_GROUP_NAME,
                    favoriteKeys = favoriteKeys,
                    dislikedKeys = dislikedKeys,
                )
            }

        // ② 「我喜欢的音乐」：本地喜欢的完整行（有元数据）+ 在线喜欢的 key（只有 key）。
        val favoritesPlaylist = playlists.firstOrNull { it.isFavorites }
        val favoriteSongs = if (!includeFavorites) emptyList() else buildList {
            favoritesPlaylist?.songs?.forEach { song ->
                add(CloudPlaylistJson.songOf(song, isFavorite = true, isDisliked = song.key in dislikedKeys))
            }
            val alreadyIncluded = favoritesPlaylist?.songs?.mapTo(mutableSetOf()) { it.key } ?: mutableSetOf()
            onlineFavoriteKeys.filterNot { it in alreadyIncluded }.forEach { key ->
                add(CloudPlaylistJson.songOfKey(key, isFavorite = true, isDisliked = key in dislikedKeys))
            }
        }

        // ③ 「不喜欢的音乐」：持久化歌单完整行（有元数据）+ 仅有 key 的项（无元数据）。
        val dislikedPlaylist = playlists.firstOrNull { it.id == com.rawsmusic.core.common.model.DISLIKED_PLAYLIST_ID }
        val dislikedSongs = if (!includeDisliked) emptyList() else buildList {
            dislikedPlaylist?.songs?.forEach { song ->
                add(CloudPlaylistJson.songOf(song, isFavorite = song.key in favoriteKeys || song.key in onlineFavoriteKeys, isDisliked = true))
            }
            val alreadyIncluded = dislikedPlaylist?.songs?.mapTo(mutableSetOf()) { it.key } ?: mutableSetOf()
            dislikedKeys.filterNot { it in alreadyIncluded }.forEach { key ->
                add(
                    CloudPlaylistJson.songOfKey(
                        key = key,
                        isFavorite = key in favoriteKeys || key in onlineFavoriteKeys,
                        isDisliked = true,
                    )
                )
            }
        }

        val allPlaylists = mutableListOf<CloudPlaylistDto>().apply {
            addAll(localDtos)
            if (includeFavorites) {
                add(CloudPlaylistJson.systemPlaylist(CloudPlaylistJson.SYSTEM_PLAYLIST_FAVORITE, favoriteSongs))
            }
            if (includeDisliked) {
                add(CloudPlaylistJson.systemPlaylist(CloudPlaylistJson.SYSTEM_PLAYLIST_DISLIKED, dislikedSongs))
            }
        }

        val onlineFavoritesToUpload = if (selectedOnlineKeys == null) {
            OnlinePlaylistFavoriteStore.favorites.value
        } else {
            OnlinePlaylistFavoriteStore.favorites.value.filter {
                it.playlistKey in selectedOnlineKeys || "${it.platform}_${it.remoteId}" in selectedOnlineKeys
            }
        }

        val payload = CloudPlaylistPayload(
            playlistsJson = CloudPlaylistJson.buildPlaylistsJson(allPlaylists),
            localPlaylistCount = localDtos.size,
            onlineFavoriteCount = onlineFavoritesToUpload.size,
            favoriteCount = favoriteSongs.size,
            dislikedCount = dislikedSongs.size,
        )
        AppLogger.i(
            TAG,
            "云同步载荷：本地歌单 ${payload.localPlaylistCount}、" +
                "喜欢 ${payload.favoriteCount}、不喜欢 ${payload.dislikedCount}、" +
                "在线收藏 ${payload.onlineFavoriteCount}、JSON ${payload.playlistsJson.length} 字节",
        )
        return payload
    }

    /**
     * 从云端下载并**落回本地**。
     *
     * ## 合并语义在服务端，客户端只负责「把云端结果落回本地」
     *
     * `mode=merge` 的合并是**服务端**做的，restore 拿到的已经是合并后的结果。
     * 所以客户端这边只需要幂等地写入：普通歌单按**同名**合并（`importResolvedPlaylist` 已保证
     * 按 key 去重），重复还原不会产生重复行。
     *
     * ## 三个必须处理的契约细节
     *
     * 1. **「我喜欢的音乐」/「不喜欢的音乐」不能当成普通歌单建** —— 它们是契约用来承载
     *    like/dislike 的载体（契约里没有独立表或接口）。认名字跳过，改走 `song_attitude`
     *    与既有 `favorites` 系统歌单。否则会建出两个与伪歌单重名、语义又不同的真歌单。
     * 2. **态度从「所有歌单里的所有歌」的 `isFavorite`/`isDisliked` 标记读**，而不是只读那两个
     *    系统歌单 —— 同一首歌可能出现在普通歌单里也带标记，全都认才幂等。
     * 3. **`groups_json` 里的「系统」不建成分组** —— 它是契约内部标记，RawS 把系统歌单建模成
     *    伪卡而不是分组行；建出来只会得到一个永远空的分组。
     *
     * ⚠️ 本地曲的 `song_key` 必须让 core 去算（`path|…` 前缀），不能拿 `path` 顶替 ——
     * 见 [CloudPlaylistJson.localSongKeyOf]。
     */
    /**
     * 从云端拉取备份数据（仅获取，不落盘），供 UI 预览和细粒度选择。
     */
    suspend fun fetchCloudPlaylists(context: Context): CloudSyncResult<CloudPlaylistBackup> =
        CloudSyncClient.restorePlaylists(context)

    /**
     * 从云端下载并**落回本地**。
     *
     * @param selectedLocalNames 选中的本地歌单名称集合；null 表示还原全部。
     * @param selectedOnlineFavoriteIds 选中的在线收藏歌单 ID 集合；null 表示还原全部。
     * @param restoreFavorites 是否还原「我喜欢的音乐」。
     * @param restoreDisliked 是否还原「不喜欢的音乐」。
     * @param backup 已预拉取的云端备份；若为 null 则自动请求云端拉取。
     * @param mode 还原模式，默认增量合并 [CloudSyncClient.MODE_MERGE]，或全量覆盖 [CloudSyncClient.MODE_OVERWRITE]。
     */
    suspend fun restore(
        context: Context,
        selectedLocalNames: Set<String>? = null,
        selectedOnlineFavoriteIds: Set<String>? = null,
        restoreFavorites: Boolean = true,
        restoreDisliked: Boolean = true,
        backup: CloudPlaylistBackup? = null,
        mode: String = CloudSyncClient.MODE_MERGE,
    ): CloudSyncResult<CloudRestoreReport> = try {
        isRestoring.set(true)
        val downloadedBackup = backup ?: when (val downloaded = CloudSyncClient.restorePlaylists(context)) {
            is CloudSyncResult.Failure -> return downloaded
            is CloudSyncResult.Success -> downloaded.data
        }
        CloudSyncResult.Success(
            applyBackup(
                context = context,
                backup = downloadedBackup,
                selectedLocalNames = selectedLocalNames,
                selectedOnlineFavoriteIds = selectedOnlineFavoriteIds,
                restoreFavorites = restoreFavorites,
                restoreDisliked = restoreDisliked,
                mode = mode,
            ),
        )
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Throwable) {
        AppLogger.e(TAG, "还原云端歌单失败", error)
        CloudSyncResult.Failure(error.message.orEmpty().ifBlank { "还原失败" })
    } finally {
        isRestoring.set(false)
    }

    private suspend fun applyBackup(
        context: Context,
        backup: CloudPlaylistBackup,
        selectedLocalNames: Set<String>? = null,
        selectedOnlineFavoriteIds: Set<String>? = null,
        restoreFavorites: Boolean = true,
        restoreDisliked: Boolean = true,
        mode: String = CloudSyncClient.MODE_MERGE,
    ): CloudRestoreReport {
        val store = PlaylistStore.getInstance(context)
        store.awaitBackupReady()
        PlaylistGroupStore.refresh(context)
        SongAttitudeRepository.refresh(context)
        OnlinePlaylistFavoriteStore.refresh(context)

        val downloaded = CloudPlaylistJson.parsePlaylists(backup.playlistsJson)

        // ① 先建分组：只为实际被歌单或在线收藏引用的分组建，避免把云端预置的空分组硬灌进本地。
        val downloadedOnlineFavorites = CloudPlaylistJson.parseOnlineFavorites(backup.onlineFavoritesJson)
        val usedGroupNames = (downloaded.map { it.groupName.trim() } + downloadedOnlineFavorites.map { it.customGroup.trim() })
            .filter {
                it.isNotEmpty() &&
                    it != CloudPlaylistJson.SYSTEM_GROUP_NAME &&
                    it != CloudPlaylistJson.DEFAULT_GROUP_NAME
            }
            .toSet()
        val wantedGroups = CloudPlaylistJson.parseGroups(backup.groupsJson)
            .map { it.trim() }
            .filter { it in usedGroupNames }
            .distinct()
        var groupsCreated = 0
        wantedGroups.forEach { name ->
            if (PlaylistGroupStore.create(context, name) == PlaylistGroupOpResult.Success) {
                groupsCreated++
            }
        }

        // ② 普通歌单（跳过两个系统歌单，并按用户选定名称筛选）。
        var playlistsWritten = 0
        val isOverwrite = mode == CloudSyncClient.MODE_OVERWRITE
        downloaded
            .filter { CloudPlaylistJson.systemKindOf(it) == null && it.name.isNotBlank() }
            .filter { selectedLocalNames == null || it.name in selectedLocalNames }
            .forEach { dto ->
                val orderedSongs = dto.songs
                    .filter { it.path.isNotBlank() }
                    .map(CloudPlaylistJson::toUserPlaylistSong)
                val playlistCover = orderedSongs
                    .firstOrNull { it.albumArtPath.startsWith("http://", true) || it.albumArtPath.startsWith("https://", true) }
                    ?.albumArtPath
                    ?: dto.songs.firstOrNull { it.coverUrl.isNotBlank() }?.coverUrl
                val imported = store.importResolvedPlaylistPreservingOrder(
                    name = dto.name,
                    songs = orderedSongs,
                    coverUrl = playlistCover,
                    overwrite = isOverwrite,
                )
                if (imported != null) {
                    playlistsWritten++
                    val group = dto.groupName.trim()
                    if (group.isNotEmpty() &&
                        group != CloudPlaylistJson.DEFAULT_GROUP_NAME &&
                        group != CloudPlaylistJson.SYSTEM_GROUP_NAME
                    ) {
                        PlaylistGroupStore.movePlaylist(context, imported.id, group)
                    }
                    OnlineArtworkResolver.prefetchArtworksForSongs(orderedSongs)
                }
            }

        // ③ 态度：从所有歌单里的所有歌读标记，保证幂等。
        val allSongs = downloaded.flatMap { it.songs }
            .distinctBy { CloudPlaylistJson.localSongKeyOf(it) }

        var favoritesAppliedCount = 0
        var dislikedAppliedCount = 0

        if (restoreFavorites) {
            val favSystemPlaylist = downloaded.firstOrNull {
                CloudPlaylistJson.systemKindOf(it) == CloudPlaylistJson.SystemPlaylistKind.FAVORITE
            }
            val favoriteSongDtos = (favSystemPlaylist?.songs.orEmpty() + allSongs.filter { it.isFavorite })
                .distinctBy { CloudPlaylistJson.localSongKeyOf(it) }

            val favoriteSongRows = favoriteSongDtos
                .filter { it.path.isNotBlank() }
                .map(CloudPlaylistJson::toUserPlaylistSong)

            // 将本地曲目与在线曲目完整保序写入 FAVORITES_PLAYLIST_ID 系统歌单中
            store.importFavoritesPlaylistPreservingOrder(
                songs = favoriteSongRows,
                overwrite = isOverwrite,
            )
            OnlineArtworkResolver.prefetchArtworksForSongs(favoriteSongRows)

            val favoriteOnlineKeys = favoriteSongDtos
                .filter(CloudPlaylistJson::isOnlineSong)
                .map(CloudPlaylistJson::localSongKeyOf)
            if (favoriteOnlineKeys.isNotEmpty()) {
                SongAttitudeRepository.setOnlineFavorites(context, favoriteOnlineKeys, true)
            }
            favoritesAppliedCount = favoriteSongRows.size
        }

        if (restoreDisliked) {
            val disSystemPlaylist = downloaded.firstOrNull {
                CloudPlaylistJson.systemKindOf(it) == CloudPlaylistJson.SystemPlaylistKind.DISLIKED
            }
            val dislikedSongDtos = (disSystemPlaylist?.songs.orEmpty() + allSongs.filter { it.isDisliked })
                .distinctBy { CloudPlaylistJson.localSongKeyOf(it) }

            val dislikedSongRows = dislikedSongDtos
                .filter { it.path.isNotBlank() }
                .map(CloudPlaylistJson::toUserPlaylistSong)

            // 将本地曲目与在线曲目完整保序写入 DISLIKED_PLAYLIST_ID 系统歌单中
            store.importDislikedPlaylistPreservingOrder(
                songs = dislikedSongRows,
                overwrite = isOverwrite,
            )

            val dislikedKeys = dislikedSongDtos
                .map(CloudPlaylistJson::localSongKeyOf)
                .filter { it.isNotBlank() }
            dislikedKeys.forEach { key ->
                SongAttitudeRepository.setDisliked(context, key, true)
            }
            dislikedAppliedCount = dislikedKeys.size
        }

        // ④ 在线歌单收藏。
        var onlineFavoritesApplied = 0
        CloudPlaylistJson.parseOnlineFavorites(backup.onlineFavoritesJson).forEach { dto ->
            if (selectedOnlineFavoriteIds != null &&
                dto.id !in selectedOnlineFavoriteIds &&
                "${dto.platform}_${dto.id}" !in selectedOnlineFavoriteIds
            ) {
                return@forEach
            }
            val playlist = CloudPlaylistJson.toOnlinePlaylist(dto) ?: return@forEach
            val group = dto.customGroup.trim()
                .ifEmpty { CloudPlaylistJson.DEFAULT_GROUP_NAME }
            OnlinePlaylistFavoriteStore.add(context, playlist, group)
            onlineFavoritesApplied++
        }

        val report = CloudRestoreReport(
            playlistsWritten = playlistsWritten,
            groupsCreated = groupsCreated,
            favoritesApplied = favoritesAppliedCount,
            dislikedApplied = dislikedAppliedCount,
            onlineFavoritesApplied = onlineFavoritesApplied,
            updatedAt = backup.updatedAt,
        )
        AppLogger.i(
            TAG,
            "云端还原完成：歌单 ${report.playlistsWritten}、新建分组 ${report.groupsCreated}、" +
                "喜欢 ${report.favoritesApplied}、不喜欢 ${report.dislikedApplied}、" +
                "在线收藏 ${report.onlineFavoritesApplied}",
        )
        return report
    }

    /**
     * 上传到云端。
     *
     * @param mode [CloudSyncClient.MODE_MERGE]（增量合并，默认）或 [CloudSyncClient.MODE_OVERWRITE]。
     * @param selectedLocalIds 选中的本地歌单 ID 集合；为 null 时上传全部本地歌单。
     * @param selectedOnlineKeys 选中的在线收藏唯一键集合；为 null 时上传全部在线收藏。
     * @param includeFavorites 是否包含我喜欢的音乐。
     * @param includeDisliked 是否包含不喜欢的音乐。
     */
    suspend fun upload(
        context: Context,
        mode: String = AppPreferences.CloudSync.uploadMode,
        selectedLocalIds: Set<String>? = null,
        selectedOnlineKeys: Set<String>? = null,
        includeFavorites: Boolean = true,
        includeDisliked: Boolean = true,
    ): CloudSyncResult<Int> = try {
        val payload = buildPayload(
            context = context,
            selectedLocalIds = selectedLocalIds,
            selectedOnlineKeys = selectedOnlineKeys,
            includeFavorites = includeFavorites,
            includeDisliked = includeDisliked,
        )
        val onlineFavorites = OnlinePlaylistFavoriteStore.favorites.value.filter { fav ->
            selectedOnlineKeys == null ||
                fav.playlistKey in selectedOnlineKeys ||
                "${fav.platform}_${fav.remoteId}" in selectedOnlineKeys
        }
        CloudSyncClient.backupPlaylists(
            context = context,
            playlistsJson = payload.playlistsJson,
            onlineFavoritesJson = CloudPlaylistJson.buildOnlineFavoritesJson(onlineFavorites),
            groupsJson = CloudPlaylistJson.buildGroupsJson(
                PlaylistGroupStore.groups.value.map { it.name },
            ),
            mode = mode,
        )
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Throwable) {
        AppLogger.e(TAG, "组装上传载荷失败", error)
        CloudSyncResult.Failure(error.message.orEmpty().ifBlank { "上传失败" })
    }

    /**
     * 删除云端选中的歌单。
     */
    suspend fun deleteSelectedCloudPlaylists(
        context: Context,
        localPlaylistNames: List<String>,
        onlinePlaylistIds: List<String>,
    ): CloudSyncResult<Int> =
        CloudSyncClient.deletePlaylists(
            context = context,
            deleteAll = false,
            localPlaylistNames = localPlaylistNames,
            onlinePlaylistIds = onlinePlaylistIds,
        )

    /**
     * 清空云端所有歌单备份。
     */
    suspend fun clearAllCloudPlaylists(context: Context): CloudSyncResult<Int> =
        CloudSyncClient.deletePlaylists(
            context = context,
            deleteAll = true,
        )
}
