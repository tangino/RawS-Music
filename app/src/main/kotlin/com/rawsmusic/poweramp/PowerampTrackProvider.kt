package com.rawsmusic.poweramp

import android.content.res.AssetFileDescriptor
import android.database.Cursor
import android.database.MatrixCursor
import android.graphics.Point
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.DocumentsContract.Root
import android.provider.DocumentsProvider
import android.provider.MediaStore
import com.rawsmusic.R
import com.rawsmusic.core.common.utils.AppLogger
import com.rawsmusic.module.online.sync.OnlineArtworkResolver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileNotFoundException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * Poweramp Track Provider（SAF `DocumentsProvider` 扩展实现）。
 *
 * 将 RawS-Music 的本地歌单、我喜欢的音乐、导入/云同步歌单及收藏的网络歌单暴露为 Poweramp 原生音乐库：
 * - 歌单同时以「虚拟文件夹」和 `.m3u8` 歌单文件呈现，Poweramp 的「文件夹」与「播放列表」分类均可直接识别；
 * - 本地曲目通过 `openDocument` 直接返回本地文件描述符；
 * - 在线歌单与 WebDAV 曲目使用 Poweramp 官方 `DYNAMIC_URL` + `CALL_GET_URL` 机制，在真正播放时才实时解析直链与请求头。
 */
class PowerampTrackProvider : DocumentsProvider() {

    private val thumbHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    override fun onCreate(): Boolean = true

    override fun queryRoots(projection: Array<out String>?): Cursor {
        val cols = projection?.takeIf { it.isNotEmpty() } ?: DEFAULT_ROOT_PROJECTION
        val cursor = MatrixCursor(cols)
        return try {
            val ctx = context ?: return cursor
            val appName = runCatching { ctx.getString(R.string.app_name) }.getOrDefault("RawS-Music")
            val row = cursor.newRow()
            row.addIfRequested(cols, Root.COLUMN_ROOT_ID, PowerampLibraryCatalog.ROOT_ID)
            row.addIfRequested(cols, Root.COLUMN_DOCUMENT_ID, PowerampLibraryCatalog.DOC_ROOT)
            row.addIfRequested(cols, Root.COLUMN_TITLE, appName)
            row.addIfRequested(cols, Root.COLUMN_SUMMARY, "歌单与在线曲库")
            row.addIfRequested(cols, Root.COLUMN_FLAGS, Root.FLAG_SUPPORTS_IS_CHILD)
            row.addIfRequested(cols, Root.COLUMN_ICON, R.mipmap.ic_launcher)
            row.addIfRequested(cols, Root.COLUMN_MIME_TYPES, "audio/*\napplication/vnd.apple.mpegurl")
            cursor
        } catch (t: Throwable) {
            AppLogger.e(TAG, "queryRoots 异常", t)
            cursor
        }
    }

    override fun isChildDocument(parentDocumentId: String?, documentId: String?): Boolean {
        if (parentDocumentId.isNullOrBlank() || documentId.isNullOrBlank()) return false
        return try {
            when (parentDocumentId) {
                PowerampLibraryCatalog.DOC_ROOT -> documentId != PowerampLibraryCatalog.DOC_ROOT
                PowerampLibraryCatalog.DOC_DIR_PLAYLISTS -> {
                    documentId.startsWith(PowerampLibraryCatalog.PREFIX_USER_M3U) ||
                        documentId.startsWith(PowerampLibraryCatalog.PREFIX_ONLINE_M3U)
                }
                PowerampLibraryCatalog.DOC_DIR_USER_PLAYLISTS -> {
                    documentId.startsWith(PowerampLibraryCatalog.PREFIX_USER_PLAYLIST) ||
                        documentId.startsWith(PowerampLibraryCatalog.PREFIX_USER_TRACK)
                }
                PowerampLibraryCatalog.DOC_DIR_ONLINE_FAVORITES -> {
                    documentId.startsWith(PowerampLibraryCatalog.PREFIX_ONLINE_PLAYLIST) ||
                        documentId.startsWith(PowerampLibraryCatalog.PREFIX_ONLINE_TRACK)
                }
                else -> {
                    when {
                        parentDocumentId.startsWith(PowerampLibraryCatalog.PREFIX_USER_PLAYLIST) -> {
                            val pid = parentDocumentId.removePrefix(PowerampLibraryCatalog.PREFIX_USER_PLAYLIST)
                            documentId.startsWith("${PowerampLibraryCatalog.PREFIX_USER_TRACK}$pid:")
                        }
                        parentDocumentId.startsWith(PowerampLibraryCatalog.PREFIX_ONLINE_PLAYLIST) -> {
                            val rest = parentDocumentId.removePrefix(PowerampLibraryCatalog.PREFIX_ONLINE_PLAYLIST)
                            documentId.startsWith("${PowerampLibraryCatalog.PREFIX_ONLINE_TRACK}$rest:")
                        }
                        else -> false
                    }
                }
            }
        } catch (t: Throwable) {
            AppLogger.e(TAG, "isChildDocument 异常 parent=$parentDocumentId doc=$documentId", t)
            false
        }
    }

    override fun queryDocument(documentId: String?, projection: Array<out String>?): Cursor {
        val cols = projection?.takeIf { it.isNotEmpty() } ?: DEFAULT_TRACK_AND_METADATA_PROJECTION
        val cursor = MatrixCursor(cols)
        val ctx = context ?: return cursor
        val docId = documentId ?: return cursor
        return try {
            when {
                docId == PowerampLibraryCatalog.DOC_ROOT -> {
                    val appName = runCatching { ctx.getString(R.string.app_name) }.getOrDefault("RawS-Music")
                    fillFolderRow(
                        cols = cols,
                        row = cursor.newRow(),
                        documentId = docId,
                        displayName = appName,
                        lastModifiedMs = PowerampLibraryCatalog.getLastModifiedForDirectory(ctx, docId),
                        hasThumb = false,
                        subdirFlag = PowerampTrackProviderConsts.FLAG_HAS_SUBDIRS,
                    )
                }
                docId == PowerampLibraryCatalog.DOC_DIR_PLAYLISTS -> {
                    fillFolderRow(
                        cols = cols,
                        row = cursor.newRow(),
                        documentId = docId,
                        displayName = PowerampLibraryCatalog.DISPLAY_DIR_PLAYLISTS,
                        lastModifiedMs = PowerampLibraryCatalog.getLastModifiedForDirectory(ctx, docId),
                        hasThumb = false,
                        subdirFlag = PowerampTrackProviderConsts.FLAG_NO_SUBDIRS,
                    )
                }
                docId == PowerampLibraryCatalog.DOC_DIR_USER_PLAYLISTS -> {
                    fillFolderRow(
                        cols = cols,
                        row = cursor.newRow(),
                        documentId = docId,
                        displayName = PowerampLibraryCatalog.DISPLAY_DIR_USER_PLAYLISTS,
                        lastModifiedMs = PowerampLibraryCatalog.getLastModifiedForDirectory(ctx, docId),
                        hasThumb = false,
                        subdirFlag = PowerampTrackProviderConsts.FLAG_HAS_SUBDIRS,
                    )
                }
                docId == PowerampLibraryCatalog.DOC_DIR_ONLINE_FAVORITES -> {
                    fillFolderRow(
                        cols = cols,
                        row = cursor.newRow(),
                        documentId = docId,
                        displayName = PowerampLibraryCatalog.DISPLAY_DIR_ONLINE_FAVORITES,
                        lastModifiedMs = PowerampLibraryCatalog.getLastModifiedForDirectory(ctx, docId),
                        hasThumb = false,
                        subdirFlag = PowerampTrackProviderConsts.FLAG_HAS_SUBDIRS,
                    )
                }
                docId.startsWith(PowerampLibraryCatalog.PREFIX_USER_PLAYLIST) ||
                    docId.startsWith(PowerampLibraryCatalog.PREFIX_ONLINE_PLAYLIST) -> {
                    val playlist = PowerampLibraryCatalog.findPlaylistByDocumentId(ctx, docId)
                    if (playlist != null) {
                        fillFolderRow(
                            cols = cols,
                            row = cursor.newRow(),
                            documentId = playlist.documentId,
                            displayName = playlist.folderDisplayName,
                            lastModifiedMs = playlist.lastModifiedMs,
                            // 用户杂锦歌单不设目录封面，防止 Poweramp 将歌单首曲封面当作文件夹回退图套用到其他歌曲
                            hasThumb = playlist.isOnlineFavorite && playlist.coverUrlOrPath.isNotBlank(),
                            subdirFlag = PowerampTrackProviderConsts.FLAG_NO_SUBDIRS,
                        )
                    }
                }
                docId.startsWith(PowerampLibraryCatalog.PREFIX_USER_M3U) ||
                    docId.startsWith(PowerampLibraryCatalog.PREFIX_ONLINE_M3U) -> {
                    val playlist = PowerampLibraryCatalog.findPlaylistByDocumentId(ctx, docId)
                    if (playlist != null) {
                        fillPlaylistRow(cols, cursor.newRow(), playlist)
                    }
                }
                docId.startsWith(PowerampLibraryCatalog.PREFIX_USER_TRACK) ||
                    docId.startsWith(PowerampLibraryCatalog.PREFIX_ONLINE_TRACK) -> {
                    val track = PowerampLibraryCatalog.findTrackByDocumentId(ctx, docId)
                    if (track != null) {
                        fillTrackRow(cols, cursor.newRow(), track)
                    }
                }
            }
            cursor
        } catch (t: Throwable) {
            AppLogger.e(TAG, "queryDocument 异常 docId=$docId", t)
            cursor
        }
    }

    override fun queryChildDocuments(
        parentDocumentId: String?,
        projection: Array<out String>?,
        sortOrder: String?,
    ): Cursor {
        val cols = projection?.takeIf { it.isNotEmpty() } ?: DEFAULT_TRACK_AND_METADATA_PROJECTION
        val cursor = MatrixCursor(cols)
        val ctx = context ?: return cursor
        val parentId = parentDocumentId ?: return cursor
        return try {
            when {
                parentId == PowerampLibraryCatalog.DOC_ROOT -> {
                    fillFolderRow(
                        cols = cols,
                        row = cursor.newRow(),
                        documentId = PowerampLibraryCatalog.DOC_DIR_PLAYLISTS,
                        displayName = PowerampLibraryCatalog.DISPLAY_DIR_PLAYLISTS,
                        lastModifiedMs = PowerampLibraryCatalog.getLastModifiedForDirectory(
                            ctx,
                            PowerampLibraryCatalog.DOC_DIR_PLAYLISTS,
                        ),
                        hasThumb = false,
                        subdirFlag = PowerampTrackProviderConsts.FLAG_NO_SUBDIRS,
                    )
                    fillFolderRow(
                        cols = cols,
                        row = cursor.newRow(),
                        documentId = PowerampLibraryCatalog.DOC_DIR_USER_PLAYLISTS,
                        displayName = PowerampLibraryCatalog.DISPLAY_DIR_USER_PLAYLISTS,
                        lastModifiedMs = PowerampLibraryCatalog.getLastModifiedForDirectory(
                            ctx,
                            PowerampLibraryCatalog.DOC_DIR_USER_PLAYLISTS,
                        ),
                        hasThumb = false,
                        subdirFlag = PowerampTrackProviderConsts.FLAG_HAS_SUBDIRS,
                    )
                    val onlineFavs = PowerampLibraryCatalog.getOnlineFavoritePlaylists(ctx)
                    if (onlineFavs.isNotEmpty()) {
                        fillFolderRow(
                            cols = cols,
                            row = cursor.newRow(),
                            documentId = PowerampLibraryCatalog.DOC_DIR_ONLINE_FAVORITES,
                            displayName = PowerampLibraryCatalog.DISPLAY_DIR_ONLINE_FAVORITES,
                            lastModifiedMs = PowerampLibraryCatalog.getLastModifiedForDirectory(
                                ctx,
                                PowerampLibraryCatalog.DOC_DIR_ONLINE_FAVORITES,
                            ),
                            hasThumb = false,
                            subdirFlag = PowerampTrackProviderConsts.FLAG_HAS_SUBDIRS,
                        )
                    }
                }
                parentId == PowerampLibraryCatalog.DOC_DIR_PLAYLISTS -> {
                    val allPlaylists = PowerampLibraryCatalog.getAllPlaylists(ctx)
                    for (playlist in allPlaylists) {
                        fillPlaylistRow(cols, cursor.newRow(), playlist)
                    }
                }
                parentId == PowerampLibraryCatalog.DOC_DIR_USER_PLAYLISTS -> {
                    for (playlist in PowerampLibraryCatalog.getUserPlaylists(ctx)) {
                        fillFolderRow(
                            cols = cols,
                            row = cursor.newRow(),
                            documentId = playlist.documentId,
                            displayName = playlist.folderDisplayName,
                            lastModifiedMs = playlist.lastModifiedMs,
                            hasThumb = false,
                            subdirFlag = PowerampTrackProviderConsts.FLAG_NO_SUBDIRS,
                        )
                    }
                }
                parentId == PowerampLibraryCatalog.DOC_DIR_ONLINE_FAVORITES -> {
                    for (playlist in PowerampLibraryCatalog.getOnlineFavoritePlaylists(ctx)) {
                        fillFolderRow(
                            cols = cols,
                            row = cursor.newRow(),
                            documentId = playlist.documentId,
                            displayName = playlist.folderDisplayName,
                            lastModifiedMs = playlist.lastModifiedMs,
                            hasThumb = playlist.coverUrlOrPath.isNotBlank(),
                            subdirFlag = PowerampTrackProviderConsts.FLAG_NO_SUBDIRS,
                        )
                    }
                }
                parentId.startsWith(PowerampLibraryCatalog.PREFIX_USER_PLAYLIST) ||
                    parentId.startsWith(PowerampLibraryCatalog.PREFIX_ONLINE_PLAYLIST) -> {
                    val playlist = PowerampLibraryCatalog.findPlaylistByDocumentId(ctx, parentId)
                    if (playlist != null) {
                        val tracks = PowerampLibraryCatalog.getTracksForPlaylist(ctx, playlist)
                        for (track in tracks) {
                            fillTrackRow(cols, cursor.newRow(), track)
                        }
                    }
                }
            }
            cursor
        } catch (t: Throwable) {
            AppLogger.e(TAG, "queryChildDocuments 异常 parentId=$parentId", t)
            cursor
        }
    }

    override fun openDocument(
        documentId: String?,
        mode: String?,
        signal: CancellationSignal?,
    ): ParcelFileDescriptor {
        val ctx = context ?: throw FileNotFoundException("Context unavailable")
        val docId = documentId ?: throw FileNotFoundException("Null documentId")
        try {
            // 1. 虚拟 .m3u8 歌单文件：实时生成并写入临时缓存文件返回只读 FD
            if (docId.startsWith(PowerampLibraryCatalog.PREFIX_USER_M3U) ||
                docId.startsWith(PowerampLibraryCatalog.PREFIX_ONLINE_M3U)
            ) {
                val playlist = PowerampLibraryCatalog.findPlaylistByDocumentId(ctx, docId)
                    ?: throw FileNotFoundException("Playlist not found: $docId")
                val tracks = PowerampLibraryCatalog.getTracksForPlaylist(ctx, playlist)
                val content = PowerampLibraryCatalog.buildPlaylistM3u8Content(tracks)
                val dir = File(ctx.cacheDir, "poweramp_m3u8").apply { mkdirs() }
                val outFile = File(dir, "${sha256Short(docId)}.m3u8")
                outFile.writeText(content, Charsets.UTF_8)
                return ParcelFileDescriptor.open(outFile, ParcelFileDescriptor.MODE_READ_ONLY)
            }

            // 2. 本地曲目文件：直接返回只读文件描述符，支持 Seek 与原生解码
            val track = PowerampLibraryCatalog.findTrackByDocumentId(ctx, docId)
                ?: throw FileNotFoundException("Track not found: $docId")
            if (track.sourceKind == PowerampLibraryCatalog.TrackSourceKind.LOCAL_FILE) {
                val file = File(track.rawPath)
                if (!file.isFile || !file.canRead()) {
                    throw FileNotFoundException("Local audio unreadable: ${track.rawPath}")
                }
                return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            }

            // 3. 在线曲目 / WebDAV 曲目：通过 StorageManager.openProxyFileDescriptor 提供可 Seek 代理流，
            // 完全避开 Poweramp native HTTP 栈在 Android 16 上的 Scudo double-free 崩溃，
            // 同时由 OkHttp 透明处理防盗链头、重定向与非音频错误页拦截。
            AppLogger.i(TAG, "openDocument 代理拉流 title=${track.title} source=${track.sourceKind}")
            return PowerampProxyAudioOpener.openRemoteTrack(ctx, track, signal)
        } catch (e: FileNotFoundException) {
            throw e
        } catch (t: Throwable) {
            AppLogger.e(TAG, "openDocument 异常 docId=$docId", t)
            throw FileNotFoundException("openDocument failed: $docId")
        }
    }

    override fun openDocumentThumbnail(
        documentId: String?,
        sizeHint: Point?,
        signal: CancellationSignal?,
    ): AssetFileDescriptor {
        val ctx = context ?: throw FileNotFoundException("Context unavailable")
        val docId = documentId ?: throw FileNotFoundException("Null documentId")
        try {
            val track = if (docId.startsWith(PowerampLibraryCatalog.PREFIX_USER_TRACK) ||
                docId.startsWith(PowerampLibraryCatalog.PREFIX_ONLINE_TRACK)
            ) {
                PowerampLibraryCatalog.findTrackByDocumentId(ctx, docId)
            } else {
                null
            }
            val coverRef = when {
                track != null -> track.coverUrlOrPath
                docId.startsWith(PowerampLibraryCatalog.PREFIX_ONLINE_PLAYLIST) -> {
                    PowerampLibraryCatalog.findPlaylistByDocumentId(ctx, docId)?.coverUrlOrPath.orEmpty()
                }
                else -> ""
            }

            // 1. content:// URI（MediaStore 专辑图或 SAF 封面）
            if (coverRef.startsWith("content://", ignoreCase = true)) {
                val afd = runCatching {
                    ctx.contentResolver.openAssetFileDescriptor(Uri.parse(coverRef), "r")
                }.getOrNull()
                if (afd != null) return afd
            }

            // 2. 本地图片文件
            if (coverRef.isNotBlank() &&
                !coverRef.startsWith("http://", ignoreCase = true) &&
                !coverRef.startsWith("https://", ignoreCase = true) &&
                !coverRef.startsWith("content://", ignoreCase = true)
            ) {
                val localFile = File(coverRef.removePrefix("file://"))
                if (localFile.isFile && localFile.canRead()) {
                    val pfd = ParcelFileDescriptor.open(localFile, ParcelFileDescriptor.MODE_READ_ONLY)
                    return AssetFileDescriptor(pfd, 0L, AssetFileDescriptor.UNKNOWN_LENGTH)
                }
            }

            // 3. 网络封面 URL（带平台防盗链 Referer 与磁盘缓存）
            if (coverRef.startsWith("http://", ignoreCase = true) ||
                coverRef.startsWith("https://", ignoreCase = true)
            ) {
                return openRemoteCoverThumbnail(ctx, coverRef, signal)
            }

            // 4. 本地音频文件内嵌封面兜底
            if (track != null && track.sourceKind == PowerampLibraryCatalog.TrackSourceKind.LOCAL_FILE) {
                val audioFile = File(track.rawPath)
                if (audioFile.isFile && audioFile.canRead()) {
                    val thumbDir = File(ctx.cacheDir, "poweramp_thumbs").apply { mkdirs() }
                    val thumbFile = File(thumbDir, "emb_${sha256Short("${track.rawPath}:${audioFile.lastModified()}")}.img")
                    if (!thumbFile.isFile || thumbFile.length() <= 0L) {
                        val embedded = extractEmbeddedPicture(track.rawPath)
                        if (embedded != null && embedded.isNotEmpty()) {
                            thumbFile.writeBytes(embedded)
                        }
                    }
                    if (thumbFile.isFile && thumbFile.length() > 0L) {
                        val pfd = ParcelFileDescriptor.open(thumbFile, ParcelFileDescriptor.MODE_READ_ONLY)
                        return AssetFileDescriptor(pfd, 0L, AssetFileDescriptor.UNKNOWN_LENGTH)
                    }
                }
            }

            // 5. 复用玹音网络封面自愈：先查缓存，未命中则按歌名+歌手实时向在线平台自愈封面并回写缓存
            if (track != null && track.title.isNotBlank()) {
                if (signal?.isCanceled == true) {
                    throw FileNotFoundException("Cancelled")
                }
                val healedUrl = OnlineArtworkResolver.getCachedArtworkUrl(
                    title = track.title,
                    artist = track.artist,
                    songKey = track.rawPath,
                ) ?: runBlocking(Dispatchers.IO) {
                    withTimeoutOrNull(COVER_HEAL_TIMEOUT_MS) {
                        OnlineArtworkResolver.resolveArtworkUrlOrFetch(
                            title = track.title,
                            artist = track.artist,
                            songKey = track.rawPath,
                        )
                    }
                }
                if (!healedUrl.isNullOrBlank()) {
                    return openRemoteCoverThumbnail(ctx, healedUrl, signal)
                }
            }

            throw FileNotFoundException("No cover for $docId")
        } catch (e: FileNotFoundException) {
            throw e
        } catch (t: Throwable) {
            AppLogger.w(TAG, "openDocumentThumbnail 失败 docId=$docId: ${t.message}")
            throw FileNotFoundException("Thumbnail unavailable: $docId")
        }
    }

    @Throws(FileNotFoundException::class)
    private fun openRemoteCoverThumbnail(
        ctx: android.content.Context,
        coverUrl: String,
        signal: CancellationSignal?,
    ): AssetFileDescriptor {
        if (signal?.isCanceled == true) {
            throw FileNotFoundException("Cancelled")
        }
        val thumbDir = File(ctx.cacheDir, "poweramp_thumbs").apply { mkdirs() }
        val thumbFile = File(thumbDir, "${sha256Short(coverUrl)}.img")
        if (!thumbFile.isFile || thumbFile.length() <= 0L) {
            val reqBuilder = Request.Builder()
                .url(coverUrl)
                .header("User-Agent", "Mozilla/5.0 (Android)")
            refererForCoverUrl(coverUrl)?.let { reqBuilder.header("Referer", it) }
            thumbHttpClient.newCall(reqBuilder.build()).execute().use { resp ->
                if (!resp.isSuccessful) {
                    throw FileNotFoundException("Cover HTTP ${resp.code}: $coverUrl")
                }
                val bytes = resp.body?.bytes()
                    ?: throw FileNotFoundException("Empty cover body: $coverUrl")
                val tmpFile = File(thumbDir, "${thumbFile.name}.tmp")
                tmpFile.writeBytes(bytes)
                if (!tmpFile.renameTo(thumbFile)) {
                    thumbFile.writeBytes(bytes)
                    tmpFile.delete()
                }
            }
        }
        val pfd = ParcelFileDescriptor.open(thumbFile, ParcelFileDescriptor.MODE_READ_ONLY)
        return AssetFileDescriptor(pfd, 0L, AssetFileDescriptor.UNKNOWN_LENGTH)
    }

    private fun refererForCoverUrl(url: String): String? {
        val lower = url.lowercase()
        return when {
            lower.contains("gtimg.cn") || lower.contains("y.qq.com") -> "https://y.qq.com/"
            lower.contains("126.net") || lower.contains("163.com") -> "https://music.163.com/"
            lower.contains("kuwo.cn") -> "http://www.kuwo.cn/"
            lower.contains("kugou.com") -> "https://www.kugou.com/"
            else -> null
        }
    }

    private fun extractEmbeddedPicture(audioPath: String): ByteArray? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(audioPath)
            retriever.embeddedPicture
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        return try {
            val superResult = super.call(method, arg, extras)
            if (superResult != null) return superResult

            when (method) {
                PowerampTrackProviderConsts.CALL_GET_URL -> handleGetUrl(arg)
                PowerampTrackProviderConsts.CALL_RESCAN -> {
                    PowerampLibraryCatalog.invalidateCache()
                    Bundle()
                }
                PowerampTrackProviderConsts.CALL_GET_DIR_METADATA -> handleGetDirMetadata(arg)
                else -> null
            }
        } catch (t: Throwable) {
            AppLogger.e(TAG, "call 异常 method=$method arg=$arg", t)
            null
        }
    }

    private fun handleGetUrl(arg: String?): Bundle? {
        val ctx = context ?: return null
        if (arg.isNullOrBlank()) return null
        val uri = Uri.parse(arg)
        val documentId = runCatching { DocumentsContract.getDocumentId(uri) }.getOrNull() ?: return null
        val track = PowerampLibraryCatalog.findTrackByDocumentId(ctx, documentId) ?: return null
        val resolved = PowerampLibraryCatalog.resolveDynamicUrl(ctx, track) ?: return null
        AppLogger.i(TAG, "CALL_GET_URL 兼容返回 title=${track.title} source=${track.sourceKind}")
        return Bundle().apply {
            // 兼容尚未重扫的旧索引：仅返回干净 URL，避免传递 HTTP_METHOD/HEADERS 触发部分 Poweramp 版本的 native 释放异常
            putString(PowerampTrackProviderConsts.COLUMN_URL, resolved.url)
        }
    }

    private fun handleGetDirMetadata(arg: String?): Bundle? {
        if (arg.isNullOrBlank()) return null
        val uri = Uri.parse(arg)
        val documentId = runCatching {
            DocumentsContract.getDocumentId(uri)
        }.getOrElse {
            runCatching { DocumentsContract.getTreeDocumentId(uri) }.getOrNull()
        } ?: return null
        val ancestors = PowerampLibraryCatalog.resolveAncestors(documentId) ?: return null
        return Bundle().apply {
            putStringArray(PowerampTrackProviderConsts.EXTRA_ANCESTORS, ancestors)
        }
    }

    private fun fillFolderRow(
        cols: Array<out String>,
        row: MatrixCursor.RowBuilder,
        documentId: String,
        displayName: String,
        lastModifiedMs: Long,
        hasThumb: Boolean,
        subdirFlag: Int,
    ) {
        row.addIfRequested(cols, Document.COLUMN_DOCUMENT_ID, documentId)
        row.addIfRequested(cols, Document.COLUMN_MIME_TYPE, Document.MIME_TYPE_DIR)
        row.addIfRequested(cols, Document.COLUMN_DISPLAY_NAME, displayName)
        row.addIfRequested(cols, Document.COLUMN_LAST_MODIFIED, lastModifiedMs.coerceAtLeast(1L) + TRACK_TRANSPORT_REVISION_OFFSET_MS)
        row.addIfRequested(cols, Document.COLUMN_SIZE, 0L)
        row.addIfRequested(
            cols,
            Document.COLUMN_FLAGS,
            if (hasThumb) Document.FLAG_SUPPORTS_THUMBNAIL else 0,
        )
        if (subdirFlag != 0) {
            row.addIfRequested(cols, PowerampTrackProviderConsts.COLUMN_FLAGS, subdirFlag)
        }
    }

    private fun fillPlaylistRow(
        cols: Array<out String>,
        row: MatrixCursor.RowBuilder,
        playlist: PowerampLibraryCatalog.CatalogPlaylist,
    ) {
        row.addIfRequested(cols, Document.COLUMN_DOCUMENT_ID, playlist.m3uDocumentId)
        row.addIfRequested(cols, Document.COLUMN_MIME_TYPE, "audio/mpegurl")
        row.addIfRequested(cols, Document.COLUMN_DISPLAY_NAME, playlist.m3uDisplayName)
        row.addIfRequested(cols, Document.COLUMN_LAST_MODIFIED, playlist.lastModifiedMs.coerceAtLeast(1L) + TRACK_TRANSPORT_REVISION_OFFSET_MS)
        row.addIfRequested(cols, Document.COLUMN_SIZE, 0L)
        row.addIfRequested(cols, Document.COLUMN_FLAGS, 0)
    }

    private fun fillTrackRow(
        cols: Array<out String>,
        row: MatrixCursor.RowBuilder,
        track: PowerampLibraryCatalog.CatalogTrack,
    ) {
        val isDynamicUrl = track.sourceKind != PowerampLibraryCatalog.TrackSourceKind.LOCAL_FILE
        // 对动态 URL 曲目确保 DURATION > 0，Poweramp 才会将其识别为可 Seek 的远端曲目而非无时长直播流
        val effectiveDurationMs = if (isDynamicUrl && track.durationMs <= 0L) {
            DEFAULT_DYNAMIC_TRACK_DURATION_MS
        } else {
            track.durationMs.coerceAtLeast(0L)
        }

        row.addIfRequested(cols, Document.COLUMN_DOCUMENT_ID, track.documentId)
        row.addIfRequested(cols, Document.COLUMN_MIME_TYPE, track.mimeType)
        row.addIfRequested(cols, Document.COLUMN_DISPLAY_NAME, track.displayName)
        // 使用带通道版本偏移的 lastModified，确保 Poweramp 增量扫描时自动从旧 DYNAMIC_URL 切换到安全代理 FD 通道
        row.addIfRequested(cols, Document.COLUMN_LAST_MODIFIED, (track.lastModifiedMs.coerceAtLeast(1L) + TRACK_TRANSPORT_REVISION_OFFSET_MS))
        row.addIfRequested(cols, Document.COLUMN_SIZE, track.sizeBytes.coerceAtLeast(0L))
        // 所有曲目统一声明支持缩略图：即使数据库里暂缺封面，openDocumentThumbnail 也会触发玹音网络封面自愈
        row.addIfRequested(cols, Document.COLUMN_FLAGS, Document.FLAG_SUPPORTS_THUMBNAIL)

        // 只要提供了 TITLE / DURATION，Poweramp 即信任 Provider 元数据，不会在扫描期打开文件读标签
        row.addIfRequested(cols, MediaStore.MediaColumns.TITLE, track.title)
        row.addIfRequested(cols, MediaStore.Audio.AudioColumns.DURATION, effectiveDurationMs)
        row.addIfRequested(cols, MediaStore.Audio.AudioColumns.ARTIST, track.artist)
        row.addIfRequested(cols, MediaStore.Audio.AudioColumns.ALBUM, track.album)
        row.addIfRequested(cols, PowerampTrackProviderConsts.COLUMN_ALBUM_ARTIST, track.artist.ifBlank { track.title })
        row.addIfRequested(cols, MediaStore.Audio.AudioColumns.TRACK, track.trackOrder)
        row.addIfRequested(cols, PowerampTrackProviderConsts.COLUMN_TRACK_ALT, track.trackOrder)

        if (track.sampleRate > 0) {
            row.addIfRequested(cols, MediaFormat.KEY_SAMPLE_RATE, track.sampleRate)
        }
        if (track.bitRate > 0) {
            row.addIfRequested(cols, MediaFormat.KEY_BIT_RATE, track.bitRate)
        }
        if (track.bitsPerSample > 0) {
            row.addIfRequested(cols, PowerampTrackProviderConsts.COLUMN_BITS_PER_SAMPLE, track.bitsPerSample)
        }

        if (isDynamicUrl) {
            // 返回空波形数组，避免 Poweramp 扫描期间预下载在线音频计算波形；
            // 不再返回 COLUMN_URL=DYNAMIC_URL，统一由 Poweramp 在播放时走 openDocument -> openProxyFileDescriptor。
            row.addIfRequested(cols, PowerampTrackProviderConsts.COLUMN_TRACK_WAVE, ByteArray(0))
        }
    }

    private fun MatrixCursor.RowBuilder.addIfRequested(
        cols: Array<out String>,
        columnName: String,
        value: Any?,
    ) {
        if (cols.any { it == columnName }) {
            add(columnName, value)
        }
    }

    private fun sha256Short(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        return digest.take(12).joinToString("") { "%02x".format(it) }
    }

    companion object {
        private const val TAG = "PowerampProvider"
        private const val DEFAULT_DYNAMIC_TRACK_DURATION_MS = 180_000L
        private const val COVER_HEAL_TIMEOUT_MS = 6_000L
        private const val TRACK_TRANSPORT_REVISION_OFFSET_MS = 8_000L

        private val DEFAULT_ROOT_PROJECTION = arrayOf(
            Root.COLUMN_ROOT_ID,
            Root.COLUMN_DOCUMENT_ID,
            Root.COLUMN_TITLE,
            Root.COLUMN_SUMMARY,
            Root.COLUMN_FLAGS,
            Root.COLUMN_ICON,
            Root.COLUMN_MIME_TYPES,
        )

        private val DEFAULT_TRACK_AND_METADATA_PROJECTION = arrayOf(
            Document.COLUMN_DOCUMENT_ID,
            Document.COLUMN_MIME_TYPE,
            Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_LAST_MODIFIED,
            Document.COLUMN_FLAGS,
            Document.COLUMN_SIZE,
            PowerampTrackProviderConsts.COLUMN_FLAGS,
            PowerampTrackProviderConsts.COLUMN_URL,
            PowerampTrackProviderConsts.COLUMN_TRACK_WAVE,
            MediaStore.MediaColumns.TITLE,
            MediaStore.Audio.AudioColumns.DURATION,
            MediaStore.Audio.AudioColumns.ARTIST,
            MediaStore.Audio.AudioColumns.ALBUM,
            PowerampTrackProviderConsts.COLUMN_ALBUM_ARTIST,
            MediaStore.Audio.AudioColumns.TRACK,
            PowerampTrackProviderConsts.COLUMN_TRACK_ALT,
            MediaFormat.KEY_SAMPLE_RATE,
            MediaFormat.KEY_BIT_RATE,
            PowerampTrackProviderConsts.COLUMN_BITS_PER_SAMPLE,
        )
    }
}
