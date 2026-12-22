package com.rawsmusic.module.player.dsp

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt

class PultecBassBoostProcessorTest {

    @After
    fun tearDown() {
        PultecBassBoostProcessor.updateParams(enabled = false, gainDB = 0f, frequency = 169f)
        PultecBassBoostProcessor.resetState()
    }

    private fun measureGainDb(freqHz: Double, sampleRate: Int = 48000): Double {
        val totalFrames = sampleRate / 2 // 0.5s
        val settleFrames = sampleRate / 4 // 跳过前 0.25s 瞬态
        val buf = DoubleArray(totalFrames * 2)
        for (i in 0 until totalFrames) {
            val v = 0.25 * sin(2.0 * PI * freqHz * i / sampleRate)
            buf[i * 2] = v
            buf[i * 2 + 1] = v
        }
        val inRms = rms(buf, settleFrames * 2)
        PultecBassBoostProcessor.resetState()
        PultecBassBoostProcessor.processDouble(buf, buf.size, channels = 2, sampleRate = sampleRate)
        val outRms = rms(buf, settleFrames * 2)
        return 20.0 * log10((outRms + 1e-12) / (inRms + 1e-12))
    }

    private fun rms(buf: DoubleArray, startIdx: Int): Double {
        var sum = 0.0
        val count = buf.size - startIdx
        for (i in startIdx until buf.size) {
            val v = buf[i]
            sum += v * v
        }
        return sqrt(sum / count)
    }

    @Test
    fun `positive boost lifts sub-bass and carves 250Hz mud region like Poweramp`() {
        PultecBassBoostProcessor.updateParams(enabled = true, gainDB = 12f, frequency = 169f, autoHeadroom = false)

        val g40 = measureGainDb(40.0)
        val g80 = measureGainDb(80.0)
        val g125 = measureGainDb(125.0)
        val g250 = measureGainDb(250.0)
        val g2000 = measureGainDb(2000.0)

        assertTrue("40Hz 应满额提升约 +13.7dB，实际=$g40", g40 in 13.0..14.4)
        assertTrue("80Hz 应保持高冲击力约 +13.6dB，实际=$g80", g80 in 12.9..14.3)
        assertTrue("125Hz 应保持饱满厚度约 +10.1dB，实际=$g125", g125 in 9.4..10.8)
        assertTrue("250Hz 浑浊区应精确反向避让约 -6.7dB，实际=$g250", g250 in -7.4..-5.9)
        assertEquals(0.0, g2000, 0.35)
    }

    @Test
    fun `negative bass cut does not boost mud region`() {
        PultecBassBoostProcessor.updateParams(enabled = true, gainDB = -6f, frequency = 169f)

        val g40 = measureGainDb(40.0)
        val g200 = measureGainDb(200.0)
        val g2000 = measureGainDb(2000.0)

        assertTrue("40Hz 应衰减约 -6dB，实际=$g40", g40 in -6.8..-5.2)
        assertTrue("负增益时 200Hz 不应被抬高，实际=$g200", g200 <= 0.3)
        assertEquals(0.0, g2000, 0.25)
    }
}
