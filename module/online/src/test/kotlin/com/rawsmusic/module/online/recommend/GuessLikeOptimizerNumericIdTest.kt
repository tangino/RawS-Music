package com.rawsmusic.module.online.recommend

import com.rawsmusic.module.online.model.OnlinePlatform
import com.rawsmusic.module.online.model.OnlineSongItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GuessLikeOptimizerNumericIdTest {

    @Test
    fun `recordNumericSongIds and resolveNumericIds map mids and raw numeric ids`() {
        GuessLikeOptimizer.recordNumericSongIds(
            listOf(
                "0039MnYb0qxYhV" to 97773L,
                "001fXNWa3t8EQQ" to 102065756L,
            ),
        )

        val resolved = GuessLikeOptimizer.resolveNumericIds(
            listOf("0039MnYb0qxYhV", "255808", "001fXNWa3t8EQQ", "unknown_mid"),
        )
        assertEquals(listOf(97773L, 255808L, 102065756L), resolved)
    }

    @Test
    fun `recent exposed numeric ids return newly exposed tracks in reverse order`() {
        val midA = "test_mid_alpha_1"
        val midB = "test_mid_beta_2"
        GuessLikeOptimizer.recordNumericSongIds(listOf(midA to 700001L, midB to 700002L))
        GuessLikeOptimizer.recordSongsExposed(
            listOf(
                OnlineSongItem(id = midA, platform = OnlinePlatform.QQ, title = "Song A", artist = "Artist A", album = ""),
                OnlineSongItem(id = midB, platform = OnlinePlatform.QQ, title = "Song B", artist = "Artist B", album = ""),
            ),
        )

        val recent = GuessLikeOptimizer.getRecentExposedNumericIds(limit = 10)
        assertTrue(recent.contains(700001L))
        assertTrue(recent.contains(700002L))
        assertEquals(700002L, recent.first())
    }
}
