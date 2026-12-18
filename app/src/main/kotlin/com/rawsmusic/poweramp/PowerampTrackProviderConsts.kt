package com.rawsmusic.poweramp

import android.content.Context
import android.content.Intent
import com.rawsmusic.core.common.utils.AppLogger

/**
 * Poweramp Track Provider API 官方协议常量。
 *
 * 严格对齐 `maxmpz/powerampapi` 的 `TrackProviderConsts.java`（Poweramp v3 build 862+）。
 */
internal object PowerampTrackProviderConsts {
    const val COLUMN_ALBUM_ARTIST = "album_artist"
    const val COLUMN_GENRE = "genre"
    const val COLUMN_TRACK_ALT = "track_alt"
    const val COLUMN_BITS_PER_SAMPLE = "bits_per_sample"
    const val COLUMN_URL = "url"
    const val COLUMN_TRACK_LYRICS = "lyrics"
    const val COLUMN_TRACK_LYRICS_SYNCED = "lyrics_synced"
    const val COLUMN_TRACK_WAVE = "track_wave"
    const val COLUMN_HEADERS = "headers"
    const val COLUMN_COOKIES = "cookies"
    const val COLUMN_HTTP_METHOD = "method"

    /**
     * 扩展标志位列（注意：与 `DocumentsContract.Document.COLUMN_FLAGS` 不同）。
     */
    const val COLUMN_FLAGS = "__flags"

    const val FLAG_NO_SUBDIRS = 0x0001
    const val FLAG_HAS_SUBDIRS = 0x0002
    const val FLAG_HAS_LYRICS = 0x0004

    /**
     * 动态 URL 占位符：通知 Poweramp 在真正播放时通过 [CALL_GET_URL] 拉取实时直链。
     */
    const val DYNAMIC_URL = "__dynamic_url"

    const val CALL_GET_URL = "com.maxmpz.audioplayer:get_url"
    const val CALL_RESCAN = "com.maxmpz.audioplayer:rescan"
    const val CALL_GET_DIR_METADATA = "com.maxmpz.audioplayer:get_dir_metadata"
    const val EXTRA_ANCESTORS = "ancestors"

    const val POWERAMP_PACKAGE = "com.maxmpz.audioplayer"
    const val POWERAMP_API_RECEIVER = "com.maxmpz.audioplayer.player.PowerampAPIReceiver"
    const val ACTION_SCAN_DIRS = "com.maxmpz.audioplayer.ACTION_SCAN_DIRS"
    const val ACTION_TRACK_CHANGED = "com.maxmpz.audioplayer.TRACK_CHANGED"
    const val ACTION_TRACK_CHANGED_EXPLICIT = "com.maxmpz.audioplayer.TRACK_CHANGED_EXPLICIT"
    const val EXTRA_TRACK = "track"
    const val EXTRA_PATH = "path"
    const val EXTRA_FAST_SCAN = "fastScan"
    const val EXTRA_SCAN_PROVIDERS = "scanProviders"
    const val EXTRA_PROVIDER = "provider"

    fun authority(context: Context): String = "${context.packageName}.poweramp.provider"

    /** 通知系统 SAF / Poweramp 对应虚拟文档节点已变更。 */
    fun notifyProviderDocumentsChanged(context: Context, documentIds: List<String>) {
        val auth = authority(context)
        val resolver = context.contentResolver
        documentIds.forEach { docId ->
            runCatching {
                val docUri = android.provider.DocumentsContract.buildDocumentUri(auth, docId)
                resolver.notifyChange(docUri, null)
                val childrenUri = android.provider.DocumentsContract.buildChildDocumentsUri(auth, docId)
                resolver.notifyChange(childrenUri, null)
            }
        }
    }

    /**
     * 主动通知 Poweramp 增量重扫本应用的 Track Provider。
     * 优先投递给 Poweramp 导出的显式广播接收器 `PowerampAPIReceiver`（不受 Android 8+ 后台 startService 限制），
     * 失败时再降级尝试 `startService`。
     */
    fun requestPowerampRescan(context: Context, fastScan: Boolean = true, subPath: String? = null) {
        val auth = authority(context)
        val cleanSubPath = subPath?.trim()?.trim('/')?.takeIf { it.isNotEmpty() }
        val scanPath = if (cleanSubPath != null) {
            "@$auth/$cleanSubPath"
        } else {
            "@$auth/"
        }
        val broadcastSent = runCatching {
            val broadcastIntent = Intent(ACTION_SCAN_DIRS).apply {
                setClassName(POWERAMP_PACKAGE, POWERAMP_API_RECEIVER)
                putExtra(EXTRA_SCAN_PROVIDERS, true)
                putExtra(EXTRA_PROVIDER, auth)
                putExtra(EXTRA_PATH, scanPath)
                putExtra(EXTRA_FAST_SCAN, fastScan)
            }
            context.sendBroadcast(broadcastIntent)
            AppLogger.i(
                "PowerampProvider",
                "已通过 PowerampAPIReceiver 通知 Poweramp 定向重扫 provider=$auth path=$scanPath fastScan=$fastScan",
            )
            true
        }.getOrElse { error ->
            AppLogger.w("PowerampProvider", "广播通知 Poweramp 重扫失败: ${error.message}")
            false
        }
        if (!broadcastSent) {
            runCatching {
                val serviceIntent = Intent(ACTION_SCAN_DIRS).apply {
                    setPackage(POWERAMP_PACKAGE)
                    putExtra(EXTRA_SCAN_PROVIDERS, true)
                    putExtra(EXTRA_PROVIDER, auth)
                    putExtra(EXTRA_PATH, scanPath)
                    putExtra(EXTRA_FAST_SCAN, fastScan)
                }
                context.startService(serviceIntent)
            }.onFailure { error ->
                AppLogger.d("PowerampProvider", "服务方式通知 Poweramp 重扫跳过/失败: ${error.message}")
            }
        }
    }
}
