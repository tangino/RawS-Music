package com.rawsmusic.core.ui.scene

enum class NavScene(
    val id: Int,
    val tag: String,
    val label: String = tag,
    val icon: String = ""
) {
    HOME(0, "home", "主页", "home"),
    SONGS(1, "songs", "歌曲列表", "music_note"),
    FOLDERS(2, "folders", "文件夹", "folder"),
    FOLDER_HIERARCHY(3, "folder_hierarchy", "文件夹层次结构", "folder_open"),
    ALBUMS(4, "albums", "专辑", "album"),
    ALBUM_DETAIL(5, "album_detail", "专辑详情", "album"),
    ARTISTS(6, "artists", "艺术家", "person"),
    ARTIST_DETAIL(7, "artist_detail", "艺术家详情", "person"),
    PLAYLISTS(8, "playlists", "歌单", "queue_music"),
    PLAYLIST_DETAIL(9, "playlist_detail", "歌单详情", "queue_music"),
    QUEUE(10, "queue", "播放队列", "playlist_play"),
    RECENTLY_ADDED(11, "recently_added", "最近添加", "schedule"),
    WEBDAV(12, "webdav", "WebDAV", "cloud"),
    ABOUT(13, "about", "关于", "info"),
    SONG_STATS(14, "song_stats", "曲库分析", "bar_chart"),
    LOG_VIEWER(15, "log_viewer", "日志分析", "bug_report"),
    ANALYTICS(16, "analytics", "听歌统计", "analytics"),
    PLAYLIST_LIST(17, "playlist_list", "歌单列表", "queue_music"),
    PLAYLIST_DETAIL_PAGE(18, "playlist_detail_page", "歌单详情", "queue_music"),
    SEARCH(19, "search", "搜索", "search"),
    SETTINGS(20, "settings", "设置", "settings"),
    APPEARANCE(21, "appearance", "外观", "palette"),
    AUDIO_EFFECTS(22, "audio_effects", "音效", "equalizer"),
    AUDIO_SETTINGS(23, "audio_settings", "音频设置", "tune"),
    ALBUM_ART_SETTINGS(24, "album_art_settings", "专辑封面", "image"),
    BASS_TREBLE_BOOST(25, "bass_treble_boost", "低音增强", "volume_up"),
    COMPRESSOR(26, "compressor", "压缩器", "compress"),
    GLOBAL_FONT_SETTINGS(27, "global_font_settings", "全局字体", "font_download"),
    LYRIC_FONT_SETTINGS(28, "lyric_font_settings", "歌词字体", "lyrics"),
    LYRIC_MANAGEMENT(29, "lyric_management", "歌词管理", "description"),
    PANORAMIC_360(30, "panoramic_360", "全景360", "panorama"),
    PEQ(31, "peq", "参量均衡器", "graphic_eq"),
    PLAYER_INTERFACE(32, "player_interface", "播放器界面", "phone_android"),
    SPATIAL_SOUND(33, "spatial_sound", "空间音效", "spatial_audio"),
    STATUS_BAR_LYRIC(34, "status_bar_lyric", "状态栏歌词", "lyrics"),
    SURROUND_360(35, "surround_360", "环绕360", "surround_sound"),
    USB_DAC_SETTINGS(36, "usb_dac_settings", "USB DAC", "usb"),
    WEBDAV_BACKUP(37, "webdav_backup", "WebDAV 备份", "cloud_upload"),
    DAILY_20(38, "daily_20", "每日20首", "calendar_today"),
    GENRE(39, "genre", "流派", "local_offer"),
    YEAR(40, "year", "年份", "date_range"),
    COMPOSER(41, "composer", "作曲家", "edit_note"),
    GENRE_DETAIL(42, "genre_detail", "流派详情", "local_offer"),
    YEAR_DETAIL(43, "year_detail", "年份详情", "date_range"),
    COMPOSER_DETAIL(44, "composer_detail", "作曲家详情", "edit_note"),
    SCAN_SETTINGS(45, "scan_settings", "扫描设置", "scanner"),
    TRANSITION_SETTINGS(46, "transition_settings", "淡入淡出", "transition"),
    PERSONALIZATION_SETTINGS(47, "personalization_settings", "个性化", "tune"),
    SOURCE_IMPORT(48, "source_import", "音源导入", "cloud"),
    FOLDER_DETAIL(49, "folder_detail", "文件夹详情", "folder"),
    LIBRARY_ANALYSIS_DETAIL(50, "library_analysis_detail", "曲库分析详情", "bar_chart"),
    ARTIST_BIOGRAPHY(51, "artist_biography", "艺术家传记", "info"),
    ARTIST_ALL_SONGS(52, "artist_all_songs", "所有艺术家歌曲", "music_note"),
    HDR_SETTINGS(53, "hdr_settings", "HDR 显示", "display_settings"),
    ONLINE_MUSIC(54, "online_music", "在线音乐", "public"),
    ONLINE_PLAYLIST_DETAIL(55, "online_playlist_detail", "在线歌单详情", "queue_music"),
    ONLINE_ARTIST_DETAIL(56, "online_artist_detail", "在线歌手详情", "person"),
    CURRENT_PLAYLIST(57, "current_playlist", "当前播放歌单", "queue_music"),
    PREVIOUS_PLAYLIST(58, "previous_playlist", "上次播放歌单", "history"),
    PLAY_HISTORY(59, "play_history", "历史播放", "history"),
    GUESS_YOU_LIKE(60, "guess_you_like", "猜你喜欢", "favorite"),
    DAILY_RECOMMEND(61, "daily_recommend", "每日30首", "calendar"),
    PODCAST(62, "podcast", "播客", "podcast"),
    PODCAST_DETAIL(63, "podcast_detail", "播客详情", "podcast"),
    RADAR_SWIPE(64, "radar_swipe", "刷歌模式", "radar");

    companion object {
        private val idMap = entries.associateBy { it.id }

        fun fromId(id: Int): NavScene? = idMap[id]

        val topLevel = setOf(SONGS, FOLDERS, FOLDER_HIERARCHY, ALBUMS, ARTISTS, PLAYLISTS, QUEUE, RECENTLY_ADDED, WEBDAV)

        /**
         * 可供用户放进底部导航的场景（设置「底部导航栏」里那个选择器的数据源，
         * 见 `customizableBottomNavigationScenes` / `resolveBottomNavigationScenes`）。
         *
         * ⚠️ 往这里加条目**不会**改变任何现有用户的底栏：用户的选择是按 `tag` 存储的，
         * 只有主动去选择器里勾选才会出现。默认底栏另见 `defaultBottomNavigationScenes`。
         */
        val bottomNavigationEntries = listOf(
            HOME,
            SONGS,
            FOLDERS,
            ALBUMS,
            ARTISTS,
            PLAYLISTS,
            QUEUE,
            RECENTLY_ADDED,
            GENRE,
            AUDIO_EFFECTS,
            SEARCH,
            // 在线音乐此前**只**挂在侧栏，而侧栏要求关掉底部导航才启用（见 AppMainLayout 的
            // sideRailEnabled），默认配置下等于没有入口。放进这里后用户可在设置里把它加到底栏。
            ONLINE_MUSIC,
            SETTINGS,
        )

        val homeEntries = listOf(SONGS, FOLDERS, FOLDER_HIERARCHY, ALBUMS, ARTISTS, PLAYLISTS, QUEUE, RECENTLY_ADDED, WEBDAV, SETTINGS)
    }

    fun isDetail(): Boolean = this in setOf(
        LIBRARY_ANALYSIS_DETAIL,
        ALBUM_DETAIL,
        ARTIST_DETAIL,
        ARTIST_ALL_SONGS,
        ARTIST_BIOGRAPHY,
        PLAYLIST_DETAIL,
        PLAYLIST_DETAIL_PAGE,
        FOLDER_DETAIL,
        GENRE_DETAIL,
        YEAR_DETAIL,
        COMPOSER_DETAIL,
        ONLINE_PLAYLIST_DETAIL,
        ONLINE_ARTIST_DETAIL,
        GUESS_YOU_LIKE,
        DAILY_RECOMMEND,
        PODCAST_DETAIL,
        RADAR_SWIPE,
    )
}

fun isOnlineMusicScene(scene: NavScene?): Boolean =
    scene == NavScene.ONLINE_MUSIC ||
        scene == NavScene.ONLINE_PLAYLIST_DETAIL ||
        scene == NavScene.ONLINE_ARTIST_DETAIL ||
        scene == NavScene.GUESS_YOU_LIKE ||
        scene == NavScene.DAILY_RECOMMEND ||
        scene == NavScene.PODCAST ||
        scene == NavScene.PODCAST_DETAIL ||
        scene == NavScene.RADAR_SWIPE

fun isOnlineMusicDetailTransition(from: NavScene?, to: NavScene?): Boolean =
    from != null && to != null && from != to && isOnlineMusicScene(from) && isOnlineMusicScene(to)

