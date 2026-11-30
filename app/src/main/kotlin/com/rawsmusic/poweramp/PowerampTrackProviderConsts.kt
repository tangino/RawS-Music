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
    const val ACTION_SCAN_DIRS = "com.maxmpz.audioplayer.ACTION_SCAN_DIRS"
    const val EXTRA_PATH = "path"
    const val EXTRA_FAST_SCAN = "fastScan"

    fun authority(context: Context): String = "${context.packageName}.poweramp.provider"

    /**
     * 主动通知 Poweramp 增量重扫本应用的 Track Provider。
     * 注意：Android 8+ 仅当本应用或 Poweramp 位于前台时 Poweramp 才会接收此扫描指令。
     */
    fun requestPowerampRescan(context: Context, fastScan: Boolean = true) {
        runCatching {
            val intent = Intent(ACTION_SCAN_DIRS).apply {
                setPackage(POWERAMP_PACKAGE)
                putExtra(EXTRA_PATH, "@${authority(context)}/")
                putExtra(EXTRA_FAST_SCAN, fastScan)
            }
            context.startService(intent)
        }.onFailure { error ->
            AppLogger.d("PowerampProvider", "通知 Poweramp 重扫跳过/失败: ${error.message}")
        }
    }
}
