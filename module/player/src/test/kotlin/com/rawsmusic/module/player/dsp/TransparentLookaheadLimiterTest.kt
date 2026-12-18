package com.rawsmusic.module.player.dsp

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class TransparentLookaheadLimiterTest {

    @After
    fun tearDown() {
        TransparentLookaheadLimiter.setEnabled(false)
        TransparentLookaheadLimiter.resetState()
    }

    @Test
    fun `below soft knee passes through transparently without attenuation`() {
        val sr = 48000
        val frames = sr / 4
        val buf = DoubleArray(frames * 2)
        for (i in 0 until frames) {
            val s = 0.5 * sin(2.0 * PI * 1000.0 * i / sr) // -6 dBFS
            buf[i * 2] = s
            buf[i * 2 + 1] = s
        }
        TransparentLookaheadLimiter.setEnabled(true)
        TransparentLookaheadLimiter.resetState()
        TransparentLookaheadLimiter.processDouble(buf, buf.size, channels = 2, sampleRate = sr)

        var maxAbs = 0.0
        for (i in 2000 until buf.size) {
            val a = abs(buf[i])
            if (a > maxAbs) maxAbs = a
        }
        assertEquals(0.5, maxAbs, 0.002)
        assertEquals(0f, TransparentLookaheadLimiter.currentGainReductionDb(), 0.01f)
    }

    @Test
    fun `heavy overload is cleanly limited below 0dBFS and reports GR`() {
        val sr = 48000
        val frames = sr / 4
        val buf = DoubleArray(frames * 2)
        for (i in 0 until frames) {
            val s = 2.8 * sin(2.0 * PI * 80.0 * i / sr) // ~+9 dBFS
            buf[i * 2] = s
            buf[i * 2 + 1] = s
        }
        TransparentLookaheadLimiter.setEnabled(true)
        TransparentLookaheadLimiter.resetState()
        TransparentLookaheadLimiter.processDouble(buf, buf.size, channels = 2, sampleRate = sr)

        var maxAbs = 0.0
        for (sample in buf) {
            val a = abs(sample)
            if (a > maxAbs) maxAbs = a
        }
        assertTrue("输出峰值必须严格受限不削波，实际=$maxAbs", maxAbs <= 0.995)
        assertTrue(
            "应上报明显增益衰减，实际=${TransparentLookaheadLimiter.currentGainReductionDb()}",
            TransparentLookaheadLimiter.currentGainReductionDb() > 7.5f
        )
    }
}
