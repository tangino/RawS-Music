package com.rawsmusic.module.online.model

import com.rawsmusic.module.data.source.SourcePlatformBindingStore
import com.rawsmusic.module.data.source.SourcePlatformBindingsSnapshot
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

class OnlinePlatformFromIdTest {

    @Before
    fun setUp() {
        SourcePlatformBindingStore.applySnapshot(SourcePlatformBindingsSnapshot(), merge = false)
    }

    @Test
    fun `fromId maps all lx short codes and full names accurately`() {
        assertEquals(OnlinePlatform.NETEASE, OnlinePlatform.fromId("wy"))
        assertEquals(OnlinePlatform.NETEASE, OnlinePlatform.fromId("netease"))
        assertEquals(OnlinePlatform.QQ, OnlinePlatform.fromId("tx"))
        assertEquals(OnlinePlatform.QQ, OnlinePlatform.fromId("qq"))
        assertEquals(OnlinePlatform.KUGOU, OnlinePlatform.fromId("kg"))
        assertEquals(OnlinePlatform.KUGOU, OnlinePlatform.fromId("kugou"))
        assertEquals(OnlinePlatform.KUWO, OnlinePlatform.fromId("kw"))
        assertEquals(OnlinePlatform.KUWO, OnlinePlatform.fromId("kuwo"))
        assertEquals(OnlinePlatform.MIGU, OnlinePlatform.fromId("mg"))
        assertEquals(OnlinePlatform.MIGU, OnlinePlatform.fromId("migu"))
    }

    @Test
    fun `artist binding resolves to OnlinePlatform NETEASE end to end`() {
        SourcePlatformBindingStore.bindArtist("梁咏琪", "wy")
        val boundId = SourcePlatformBindingStore.resolveBoundPlatformId("新鲜", "梁咏琪")
        assertEquals("wy", boundId)
        assertEquals(OnlinePlatform.NETEASE, OnlinePlatform.fromId(boundId))
    }
}
