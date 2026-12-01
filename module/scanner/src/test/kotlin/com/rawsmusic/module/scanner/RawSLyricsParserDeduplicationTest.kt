package com.rawsmusic.module.scanner

import com.rawsmusic.module.scanner.parser.RawSLyricsParser
import org.junit.Assert.assertEquals
import org.junit.Test

class RawSLyricsParserDeduplicationTest {

    @Test
    fun parseLrc_sortsAndDeduplicatesAppendedDuplicateTranslationBlock() {
        val lrc = """
            [00:10.00]又过了一年冰冷的冬天
            [00:15.00]心痛的画面好像电影浮在眼前
            [00:20.00]还记得你说要各自好好过
            [00:10.00]又过了一年冰冷的冬天
            [00:15.00]心痛的画面好像电影浮在眼前
            [00:20.00]还记得你说要各自好好过
        """.trimIndent()

        val parsed = RawSLyricsParser.parse(lrc)
        assertEquals(3, parsed.lines.size)
        assertEquals("又过了一年冰冷的冬天", parsed.lines[0].text)
        assertEquals("", parsed.lines[0].translation)
        assertEquals("心痛的画面好像电影浮在眼前", parsed.lines[1].text)
        assertEquals("", parsed.lines[1].translation)
        assertEquals("还记得你说要各自好好过", parsed.lines[2].text)
        assertEquals("", parsed.lines[2].translation)
    }

    @Test
    fun parseLrc_deduplicatesCloseTimestampRepeatedLinesButKeepsRealChorusRepeats() {
        val lrc = """
            [00:15.00]心痛的画面好像电影浮在眼前
            [00:15.08]心痛的画面好像电影浮在眼前
            [00:20.00]还记得你说要各自好好过
            [00:20.05]还记得你说要各自好好过
            [01:35.00]心痛的画面好像电影浮在眼前
        """.trimIndent()

        val parsed = RawSLyricsParser.parse(lrc)
        assertEquals(3, parsed.lines.size)
        assertEquals(15_000L, parsed.lines[0].timeStamp)
        assertEquals(20_000L, parsed.lines[1].timeStamp)
        assertEquals(95_000L, parsed.lines[2].timeStamp)
    }

    @Test
    fun parseLrc_mergesAppendedForeignTranslationBlockCorrectly() {
        val lrc = """
            [00:10.00]Hello world
            [00:15.00]Good night
            [00:10.00]你好世界
            [00:15.00]晚安
        """.trimIndent()

        val parsed = RawSLyricsParser.parse(lrc)
        assertEquals(2, parsed.lines.size)
        assertEquals("Hello world", parsed.lines[0].text)
        assertEquals("你好世界", parsed.lines[0].translation)
        assertEquals("Good night", parsed.lines[1].text)
        assertEquals("晚安", parsed.lines[1].translation)
    }
}
