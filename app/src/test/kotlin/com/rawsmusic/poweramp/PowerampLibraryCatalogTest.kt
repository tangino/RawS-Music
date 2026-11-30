package com.rawsmusic.poweramp

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PowerampLibraryCatalogTest {

    @Test
    fun buildPlaylistM3u8Content_usesParentFolderAndTrackDisplayName() {
        val tracks = listOf(
            PowerampLibraryCatalog.CatalogTrack(
                documentId = "utrack:fav:0",
                parentDocumentId = "uplaylist:fav",
                parentDisplayName = "我喜欢的音乐",
                displayName = "晴天",
                mimeType = "audio/flac",
                title = "晴天",
                artist = "周杰伦",
                album = "叶惠美",
                durationMs = 269_000L,
                sizeBytes = 0L,
                sampleRate = 44_100,
                bitRate = 960_000,
                bitsPerSample = 16,
                trackOrder = 1,
                lastModifiedMs = 1L,
                coverUrlOrPath = "",
                sourceKind = PowerampLibraryCatalog.TrackSourceKind.ONLINE_DYNAMIC,
                rawPath = "online://qq/0039MnYb0qxYhV",
                onlinePlatformId = "qq",
                onlineSongId = "0039MnYb0qxYhV",
            ),
        )

        val m3u8 = PowerampLibraryCatalog.buildPlaylistM3u8Content(tracks)
        assertEquals(
            "#EXTM3U\n" +
                "#EXTINF:269,周杰伦 - 晴天\n" +
                "我喜欢的音乐/晴天\n",
            m3u8,
        )
    }

    @Test
    fun buildTrackDisplayName_returnsPureTitleOnly() {
        assertEquals(
            "晴天",
            PowerampLibraryCatalog.buildTrackDisplayName(0, "晴天", "周杰伦", "flac"),
        )
        assertEquals(
            "Track 2",
            PowerampLibraryCatalog.buildTrackDisplayName(1, "   ", "周杰伦", "mp3"),
        )
    }

    @Test
    fun formatPowerampHeaders_mergesUserAgentWithCrlf() {
        val formatted = PowerampLibraryCatalog.formatPowerampHeaders(
            headers = linkedMapOf(
                "Referer" to "https://y.qq.com/",
                "Authorization" to "Basic abc123",
            ),
            userAgent = "RawSMusic/2.3.5",
        )
        assertEquals(
            "Referer: https://y.qq.com/\r\n" +
                "Authorization: Basic abc123\r\n" +
                "User-Agent: RawSMusic/2.3.5\r\n",
            formatted,
        )
    }

    @Test
    fun formatPowerampHeaders_doesNotDuplicateExistingUserAgent() {
        val formatted = PowerampLibraryCatalog.formatPowerampHeaders(
            headers = linkedMapOf("user-agent" to "CustomUA/1.0"),
            userAgent = "FallbackUA/2.0",
        )
        assertEquals("user-agent: CustomUA/1.0\r\n", formatted)
    }

    @Test
    fun formatPowerampHeaders_returnsNullWhenEmpty() {
        assertNull(PowerampLibraryCatalog.formatPowerampHeaders(emptyMap(), null))
    }

    @Test
    fun sanitizeDisplaySegment_stripsIllegalPathCharacters() {
        assertEquals(
            "A B C",
            PowerampLibraryCatalog.sanitizeDisplaySegment("A/B:C*?", fallback = "fallback"),
        )
        assertEquals(
            "fallback",
            PowerampLibraryCatalog.sanitizeDisplaySegment("///...", fallback = "fallback"),
        )
    }

    @Test
    fun resolveAncestors_returnsExpectedHierarchy() {
        assertArrayEquals(
            arrayOf(PowerampLibraryCatalog.DOC_ROOT, PowerampLibraryCatalog.DOC_DIR_USER_PLAYLISTS),
            PowerampLibraryCatalog.resolveAncestors("uplaylist:favorites"),
        )
        assertArrayEquals(
            arrayOf(PowerampLibraryCatalog.DOC_ROOT, PowerampLibraryCatalog.DOC_DIR_ONLINE_FAVORITES),
            PowerampLibraryCatalog.resolveAncestors("oplaylist:qq:12345"),
        )
    }

    @Test
    fun parseTotalLength_handlesContentRangeAndContentLength() {
        assertEquals(
            12_345_678L,
            PowerampProxyAudioOpener.parseTotalLength("bytes 0-65535/12345678", "65536", isPartial = true),
        )
        assertEquals(
            5_000_000L,
            PowerampProxyAudioOpener.parseTotalLength(null, "5000000", isPartial = false),
        )
        assertEquals(
            -1L,
            PowerampProxyAudioOpener.parseTotalLength(null, "65536", isPartial = true),
        )
    }

    @Test
    fun looksLikeErrorDocument_detectsHtmlAndJsonErrorPages() {
        assertEquals(true, PowerampProxyAudioOpener.looksLikeErrorDocument("<html><body>403</body></html>".toByteArray()))
        assertEquals(true, PowerampProxyAudioOpener.looksLikeErrorDocument("{\"code\":403,\"msg\":\"denied\"}".toByteArray()))
        assertEquals(false, PowerampProxyAudioOpener.looksLikeErrorDocument(byteArrayOf('f'.code.toByte(), 'L'.code.toByte(), 'a'.code.toByte(), 'C'.code.toByte(), 0, 0, 0, 34)))
    }

    @Test
    fun resolveNonCollidingAlbum_fallsBackToTitleForBlankOrUnknown() {
        assertEquals("晴天", PowerampLibraryCatalog.resolveNonCollidingAlbum("", "晴天"))
        assertEquals("晴天", PowerampLibraryCatalog.resolveNonCollidingAlbum("未知专辑", "晴天"))
        assertEquals("晴天", PowerampLibraryCatalog.resolveNonCollidingAlbum("<unknown>", "晴天"))
        assertEquals("叶惠美", PowerampLibraryCatalog.resolveNonCollidingAlbum("叶惠美", "晴天"))
    }

    @Test
    fun stableTrackHash_isDeterministicAndDistinct() {
        val h1 = PowerampLibraryCatalog.stableTrackHash("online://qq/001")
        val h2 = PowerampLibraryCatalog.stableTrackHash("online://qq/001")
        val h3 = PowerampLibraryCatalog.stableTrackHash("online://qq/002")
        assertEquals(h1, h2)
        assertEquals(16, h1.length)
        assertEquals(true, h1 != h3)
    }

    @Test
    fun parseContentRangeStart_extractsExactByteOffset() {
        assertEquals(262_144L, PowerampProxyAudioOpener.parseContentRangeStart("bytes 262144-524287/10485760"))
        assertEquals(0L, PowerampProxyAudioOpener.parseContentRangeStart("bytes 0-65535/10485760"))
        assertNull(PowerampProxyAudioOpener.parseContentRangeStart(null))
        assertNull(PowerampProxyAudioOpener.parseContentRangeStart("items 0-10/100"))
    }
}
