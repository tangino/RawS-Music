package com.rawsmusic.module.player.dsp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class GraphicEqCascadeSolverTest {

    @Test
    fun `flat gains keep all bands disabled and apply zero headroom reduction`() {
        val freqs = PEQFilter.defaultFreqsForCount(10)
        val result = GraphicEqCascadeSolver.solve(
            frequencies = freqs,
            targetGains = List(10) { 0f },
            requestedPreampDb = 0f,
        )

        assertTrue(result.bands.all { !it.enabled && it.gainDB == 0f })
        assertEquals(0f, result.filterPeakDb, 0.001f)
        assertEquals(0f, result.headroomDecision.reductionDb, 0.001f)
        assertEquals(0f, result.headroomDecision.effectivePreampDb, 0.001f)
    }

    @Test
    fun `heavy bass boost preserves natural octave cascade and 1to1 preamp without static darkening`() {
        val freqs = PEQFilter.defaultFreqsForCount(10)
        // 对齐 Poweramp 实测低音拉升：31.5Hz +6, 63Hz +6, 125Hz +3, 250Hz 归零
        val targets = listOf(6f, 6f, 3f, 0f, -1.5f, -1.5f, 0f, 1.5f, 2.5f, 1.5f)

        val result = GraphicEqCascadeSolver.solve(
            frequencies = freqs,
            targetGains = targets,
            requestedPreampDb = 0f,
        )

        // 1. 经典级联允许相邻低频段自然平滑叠加，250Hz 零增益段保持旁路不倒扣
        val responseAt63 = GraphicEqCascadeSolver.evaluateCompositeMagnitudeDb(result.bands, 63f)
        val responseAt125 = GraphicEqCascadeSolver.evaluateCompositeMagnitudeDb(result.bands, 125f)
        val responseAt1k = GraphicEqCascadeSolver.evaluateCompositeMagnitudeDb(result.bands, 1000f)

        assertTrue("Expected full cascaded bass at 63Hz (>6.5dB), got $responseAt63", responseAt63 > 6.5f)
        assertTrue("Expected smooth bass transition at 125Hz (>3.8dB), got $responseAt125", responseAt125 > 3.8f)
        assertEquals(-1.5f, responseAt1k, 0.35f)
        assertFalse("Zero-gain 250Hz band should stay bypassed", result.bands[3].enabled)

        // 2. 不再静态扣减 Preamp，用户手动 Preamp 1:1 生效
        assertEquals(0f, result.headroomDecision.reductionDb, 0.001f)
        assertEquals(0f, result.headroomDecision.effectivePreampDb, 0.001f)

        val boostedPreampResult = GraphicEqCascadeSolver.solve(
            frequencies = freqs,
            targetGains = targets,
            requestedPreampDb = 6f,
        )
        assertEquals(
            "Manual preamp boost must increase effectivePreampDb 1:1",
            6f,
            boostedPreampResult.headroomDecision.effectivePreampDb,
            0.01f,
        )
    }

    @Test
    fun `smooth octave Q keeps low and air bands slightly wider than mid band`() {
        val baseQ = PEQFilter.qForGraphicBand(10)
        val lowQ = GraphicEqCascadeSolver.computeAdaptiveQ(baseQ, 63f, 6f)
        val midQ = GraphicEqCascadeSolver.computeAdaptiveQ(baseQ, 1000f, -1.5f)
        val airBandQ = GraphicEqCascadeSolver.computeAdaptiveQ(baseQ, 16000f, 1.5f)

        assertTrue("Low band Q should be slightly wider than mid band for smooth cascade", lowQ < midQ)
        assertTrue("Air band Q should be slightly wider than mid band", airBandQ < midQ)
    }

    @Test
    fun `deep and airy preset converges cleanly on both 10 and 31 bands`() {
        for (bandCount in listOf(10, 31)) {
            val preset = GraphicEQPreset.builtInPresetsForCount(bandCount).first { it.name == "Deep & Airy" }
            val freqs = PEQFilter.defaultFreqsForCount(bandCount)
            val result = GraphicEqCascadeSolver.solve(
                frequencies = freqs,
                targetGains = preset.gains.toList(),
                requestedPreampDb = 0f,
            )

            assertEquals(bandCount, result.bands.size)
            assertFalse(result.bands.any { it.gainDB.isNaN() || it.q.isNaN() })
            assertTrue(result.filterPeakDb.isFinite())
            assertTrue(result.headroomDecision.effectivePreampDb <= 0f)
        }
    }
}
