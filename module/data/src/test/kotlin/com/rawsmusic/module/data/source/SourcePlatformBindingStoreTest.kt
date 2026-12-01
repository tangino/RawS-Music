package com.rawsmusic.module.data.source

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

class SourcePlatformBindingStoreTest {

    @Before
    fun setUp() {
        SourcePlatformBindingStore.applySnapshot(SourcePlatformBindingsSnapshot(), merge = false)
    }

    @Test
    fun `song binding overrides artist binding and supports multi artist matching`() {
        SourcePlatformBindingStore.bindArtist("周杰伦", "tx")
        SourcePlatformBindingStore.bindSong("千里之外", "周杰伦 / 费玉清", "wy")

        assertEquals(
            "tx",
            SourcePlatformBindingStore.resolveBoundPlatformId("晴天", "周杰伦"),
        )
        assertEquals(
            "tx",
            SourcePlatformBindingStore.resolveBoundPlatformId("屋顶", "吴宗宪 / 周杰伦"),
        )
        assertEquals(
            "wy",
            SourcePlatformBindingStore.resolveBoundPlatformId("千里之外", "周杰伦 / 费玉清"),
        )
        assertNull(
            SourcePlatformBindingStore.resolveBoundPlatformId("十年", "陈奕迅"),
        )
    }

    @Test
    fun `encode and decode snapshot preserves artists and songs`() {
        val snapshot = SourcePlatformBindingsSnapshot(
            artistBindings = listOf(
                ArtistPlatformBinding("林俊杰", "qq", 100L),
                ArtistPlatformBinding("邓紫棋", "netease", 200L),
            ),
            songBindings = listOf(
                SongPlatformBinding("江南", "林俊杰", "kg", 300L),
            ),
        )
        val encoded = SourcePlatformBindingStore.encodeSnapshot(snapshot)
        val decoded = SourcePlatformBindingStore.decodeSnapshot(encoded)

        assertEquals(2, decoded.artistBindings.size)
        assertEquals("tx", decoded.artistBindings.first { it.artist == "林俊杰" }.platformId)
        assertEquals("wy", decoded.artistBindings.first { it.artist == "邓紫棋" }.platformId)
        assertEquals(1, decoded.songBindings.size)
        assertEquals("kg", decoded.songBindings[0].platformId)
    }
}
