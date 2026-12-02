package com.rawsmusic.poweramp

import com.rawsmusic.module.online.model.OnlinePlatform
import com.rawsmusic.module.online.model.OnlineSongItem
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PowerampGuessLikeSyncManagerTest {

    private fun sampleSongs(): List<OnlineSongItem> = listOf(
        OnlineSongItem(id = "1", platform = OnlinePlatform.QQ, title = "晴天", artist = "周杰伦", album = "叶惠美"),
        OnlineSongItem(id = "2", platform = OnlinePlatform.QQ, title = "七里香", artist = "周杰伦", album = "七里香"),
        OnlineSongItem(id = "3", platform = OnlinePlatform.QQ, title = "夜曲", artist = "周杰伦", album = "十一月的萧邦"),
        OnlineSongItem(id = "4", platform = OnlinePlatform.QQ, title = "稻香", artist = "周杰伦", album = "魔杰座"),
    )

    @Test
    fun `triggers auto refresh near end of guess like playlist`() {
        val batch = PowerampGuessLikeSyncManager.GuessLikeBatch(
            batchVersion = 3L,
            updatedAtMs = 1_000L,
            songs = sampleSongs(),
        )

        // 前半段播放不触发
        assertFalse(
            PowerampGuessLikeSyncManager.shouldTriggerAutoRefreshForTrack(
                batch = batch,
                path = "@com.rawsmusic.extension.poweramp.provider/猜你喜欢/晴天",
                title = "晴天",
                posInList = 0,
                listSize = 4,
            )
        )

        // 播放到倒数第 2 首触发自动续批
        assertTrue(
            PowerampGuessLikeSyncManager.shouldTriggerAutoRefreshForTrack(
                batch = batch,
                path = "@com.rawsmusic.extension.poweramp.provider/猜你喜欢/夜曲",
                title = "夜曲",
                posInList = 2,
                listSize = 4,
            )
        )

        // listSize 缺失时，标题命中末尾 2 首同样触发兜底续批
        assertTrue(
            PowerampGuessLikeSyncManager.shouldTriggerAutoRefreshForTrack(
                batch = batch,
                path = "content://com.rawsmusic.extension.poweramp.provider/document/gltrack:3:abcd",
                title = "稻香",
                posInList = -1,
                listSize = 0,
            )
        )

        // 非猜你喜欢目录绝不误触发
        assertFalse(
            PowerampGuessLikeSyncManager.shouldTriggerAutoRefreshForTrack(
                batch = batch,
                path = "@com.rawsmusic.extension.poweramp.provider/歌单/我喜欢的音乐/稻香",
                title = "稻香",
                posInList = 3,
                listSize = 4,
            )
        )
    }

    @Test
    fun `triggers auto refresh when opening last two guess like tracks directly`() {
        val batch = PowerampGuessLikeSyncManager.GuessLikeBatch(
            batchVersion = 5L,
            updatedAtMs = 2_000L,
            songs = sampleSongs(),
        )
        assertFalse(PowerampGuessLikeSyncManager.shouldTriggerAutoRefreshOnOpen(batch, trackOrder = 1))
        assertFalse(PowerampGuessLikeSyncManager.shouldTriggerAutoRefreshOnOpen(batch, trackOrder = 2))
        assertTrue(PowerampGuessLikeSyncManager.shouldTriggerAutoRefreshOnOpen(batch, trackOrder = 3))
        assertTrue(PowerampGuessLikeSyncManager.shouldTriggerAutoRefreshOnOpen(batch, trackOrder = 4))
    }

    @Test
    fun `merge preserves currently playing anchor songs at front without duplicates`() {
        val currentTail = listOf(
            OnlineSongItem(id = "3", platform = OnlinePlatform.QQ, title = "夜曲", artist = "周杰伦", album = "十一月的萧邦"),
            OnlineSongItem(id = "4", platform = OnlinePlatform.QQ, title = "稻香", artist = "周杰伦", album = "魔杰座"),
        )
        val incoming = listOf(
            OnlineSongItem(id = "4", platform = OnlinePlatform.QQ, title = "稻香", artist = "周杰伦", album = "魔杰座"),
            OnlineSongItem(id = "5", platform = OnlinePlatform.QQ, title = "七里香", artist = "周杰伦", album = "七里香"),
            OnlineSongItem(id = "6", platform = OnlinePlatform.QQ, title = "青花瓷", artist = "周杰伦", album = "我很忙"),
        )

        val merged = PowerampGuessLikeSyncManager.mergePreservingActiveSongs(
            incomingSongs = incoming,
            preservedSongs = currentTail,
            maxSize = 4,
        )

        org.junit.Assert.assertEquals(listOf("3", "4", "5", "6"), merged.map { it.id })
    }

    @Test
    fun `guess like directory resolves root ancestor`() {
        assertArrayEquals(
            arrayOf(PowerampLibraryCatalog.DOC_ROOT),
            PowerampLibraryCatalog.resolveAncestors(PowerampLibraryCatalog.DOC_DIR_GUESS_LIKE),
        )
    }
}
