package com.rawsmusic.module.online.sync

import com.rawsmusic.module.data.source.ArtistPlatformBinding
import com.rawsmusic.module.data.source.ResolveStrategy
import com.rawsmusic.module.data.source.SongPlatformBinding
import com.rawsmusic.module.data.source.SourcePlatformBindingsSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class CloudSettingsSyncServiceTest {

    @Test
    fun `encode and decode settings payload preserves preferences and bindings`() {
        val payload = CloudSettingsPayload(
            preferredQuality = "flac24bit",
            resolveStrategyId = ResolveStrategy.CLASSIC_POLLING.id,
            preloadNextSongEnabled = false,
            platformBindings = SourcePlatformBindingsSnapshot(
                artistBindings = listOf(ArtistPlatformBinding("周杰伦", "tx", 100L)),
                songBindings = listOf(SongPlatformBinding("晴天", "周杰伦", "wy", 200L)),
            ),
        )

        val encoded = CloudSettingsSyncService.encodePayload(payload)
        val decoded = CloudSettingsSyncService.decodePayload(encoded)

        assertEquals("flac24bit", decoded.preferredQuality)
        assertEquals(ResolveStrategy.CLASSIC_POLLING.id, decoded.resolveStrategyId)
        assertFalse(decoded.preloadNextSongEnabled)
        assertEquals(1, decoded.platformBindings.artistBindings.size)
        assertEquals("tx", decoded.platformBindings.artistBindings[0].platformId)
        assertEquals(1, decoded.platformBindings.songBindings.size)
        assertEquals("wy", decoded.platformBindings.songBindings[0].platformId)
    }
}
