package com.rawsmusic.module.online.source.kuwo

import org.junit.Assert.assertEquals
import org.junit.Test

class KuwoMusicSourceCoverTest {
    private val source = KuwoMusicSource()

    @Test
    fun formatKuwoShortCover_doesNotCorruptSubdirContaining70Or120() {
        val url = source.formatKuwoShortCover(
            shortPath = "120/s4s70/95/4239591119.png",
            baseUrl = "https://img1.kuwo.cn/star/albumcover",
        )
        assertEquals(
            "https://img1.kuwo.cn/star/albumcover/500/s4s70/95/4239591119.png",
            url,
        )
    }

    @Test
    fun formatKuwoShortCover_upgradesLeading70Only() {
        val url = source.formatKuwoShortCover(
            shortPath = "/70/170/120/999.jpg",
            baseUrl = "https://img1.kuwo.cn/star/albumcover",
        )
        assertEquals(
            "https://img1.kuwo.cn/star/albumcover/500/170/120/999.jpg",
            url,
        )
    }

    @Test
    fun formatKuwoShortCover_preservesFullUrlAndUpgradesHttp() {
        val url = source.formatKuwoShortCover(
            shortPath = "http://img1.kuwo.cn/star/albumcover/120/s4s70/95/4239591119.png",
            baseUrl = "https://img1.kuwo.cn/star/albumcover",
        )
        assertEquals(
            "https://img1.kuwo.cn/star/albumcover/120/s4s70/95/4239591119.png",
            url,
        )
    }
}
