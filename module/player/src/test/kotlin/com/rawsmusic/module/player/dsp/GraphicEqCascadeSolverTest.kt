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
    fun `heavy bass boost suppresses 250Hz mud buildup and applies auto headroom`() {
        val freqs = PEQFilter.defaultFreqsForCount(10)
        // 典型低音拉升：31.5Hz +5, 63Hz +4, 125Hz +3, 250Hz 归零
        val targets = listOf(5f, 4f, 3f, 0f, 0f, 0f, 0f, 0f, 0f, 0f)

        val result = GraphicEqCascadeSolver.solve(
            frequencies = freqs,
            targetGains = targets,
            requestedPreampDb = 0f,
        )

        // 1. 中心频点真实级联响应应精准贴合用户目标（误差 < 0.25dB），不再出现 +2~3dB 重叠隆起
        val responseAt63 = GraphicEqCascadeSolver.evaluateCompositeMagnitudeDb(result.bands, 63f)
        val responseAt125 = GraphicEqCascadeSolver.evaluateCompositeMagnitudeDb(result.bands, 125f)
        val responseAt250 = GraphicEqCascadeSolver.evaluateCompositeMagnitudeDb(result.bands, 250f)

        assertEquals(4.0f, responseAt63, 0.25f)
        assertEquals(3.0f, responseAt125, 0.25f)
        // 250Hz 浑浊区未被拖高，保持在 0dB 附近
        assertTrue("Expected clean 250Hz response near 0dB, got $responseAt250", abs(responseAt250) < 0.35f)

        // 2. 温和自动余量仅做轻度补偿（不压死音量），且用户手动 Preamp 必须 1:1 生效
        assertTrue("Expected positive filterPeakDb", result.filterPeakDb > 4.5f)
        assertTrue(
            "Expected gentle auto headroom reduction in (0, 2.5], got ${result.headroomDecision.reductionDb}",
            result.headroomDecision.reductionDb in 0.1f..2.5f,
        )

        val boostedPreampResult = GraphicEqCascadeSolver.solve(
            frequencies = freqs,
            targetGains = targets,
            requestedPreampDb = 6f,
        )
        assertEquals(
            "Manual preamp boost must increase effectivePreampDb 1:1",
            result.headroomDecision.effectivePreampDb + 6f,
            boostedPreampResult.headroomDecision.effectivePreampDb,
            0.01f,
        )
    }

    @Test
    fun `adaptive Q tightens for heavy low-band boost and stays smooth for high air band`() {
        val baseQ = PEQFilter.qForGraphicBand(10)
        val flatLowQ = GraphicEqCascadeSolver.computeAdaptiveQ(baseQ, 63f, 0f)
        val boostedLowQ = GraphicEqCascadeSolver.computeAdaptiveQ(baseQ, 63f, 8f)
        val airBandQ = GraphicEqCascadeSolver.computeAdaptiveQ(baseQ, 16000f, 2f)

        assertTrue("Heavy bass boost should tighten Q", boostedLowQ > flatLowQ)
        assertTrue("Air band should remain smoother/wider than boosted bass", airBandQ < boostedLowQ)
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
