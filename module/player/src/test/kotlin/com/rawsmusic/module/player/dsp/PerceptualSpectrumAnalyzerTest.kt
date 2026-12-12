package com.rawsmusic.module.player.dsp

import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin

class PerceptualSpectrumAnalyzerTest {
    private val sampleRate = 48000

    private fun makeSineFloatPcm(
        frequencyHz: Float,
        amplitude: Float,
        dcOffset: Float,
        frames: Int,
        startFrame: Int = 0
    ): ByteArray {
        val buf = ByteBuffer.allocate(frames * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until frames) {
            val sample = dcOffset + amplitude * sin(
                2.0 * PI * frequencyHz * (startFrame + i) / sampleRate.toDouble()
            ).toFloat()
            buf.putFloat(sample)
        }
        return buf.array()
    }

    private data class MeasureResult(val minPeak: Float, val maxPeak: Float)

    private fun feedChunksAndMeasure(
        frequencyHz: Float,
        amplitude: Float,
        dcOffset: Float = 0f,
        totalFrames: Int = 32768,
        chunkFrames: Int = 384
    ): MeasureResult {
        var nowSeconds = 0.0
        val analyzer = PerceptualSpectrumAnalyzer(clockSeconds = { nowSeconds })
        val out = FloatArray(PerceptualSpectrumAnalyzer.BAND_COUNT)
        var minPeak = 1f
        var maxPeak = 0f
        var pos = 0
        while (pos < totalFrames) {
            val n = min(chunkFrames, totalFrames - pos)
            val pcm = makeSineFloatPcm(frequencyHz, amplitude, dcOffset, n, pos)
            nowSeconds += n.toDouble() / sampleRate.toDouble()
            assertTrue(
                analyzer.analyze(
                    buffer = pcm,
                    read = pcm.size,
                    channels = 1,
                    sampleRate = sampleRate,
                    sampleEncoding = NativeStereoSpectrumAnalyzer.PCM_FLOAT32_LE,
                    validBitsPerSample = 32,
                    output = out
                )
            )
            if (pos >= 16384) {
                val peak = out.maxOrNull() ?: 0f
                if (peak < minPeak) minPeak = peak
                if (peak > maxPeak) maxPeak = peak
            }
            pos += n
        }
        return MeasureResult(minPeak = minPeak, maxPeak = maxPeak)
    }

    @Test
    fun suppressesDcOffsetAndInfrasonicRumble() {
        val result = feedChunksAndMeasure(
            frequencyHz = 15f,
            amplitude = 0.25f,
            dcOffset = 0.15f
        )
        assertTrue("直流与 15Hz 次声波应保持静音，实际=${result.maxPeak}", result.maxPeak <= 0.05f)
    }

    @Test
    fun suppressesQuietSubBassRoomNoise() {
        val result = feedChunksAndMeasure(
            frequencyHz = 30f,
            amplitude = 0.0316f // -30 dBFS
        )
        assertTrue("30Hz 安静底噪应被听感加权压制，实际=${result.maxPeak}", result.maxPeak <= 0.05f)
    }

    @Test
    fun preservesAudibleMidrangeResponse() {
        val result = feedChunksAndMeasure(
            frequencyHz = 1000f,
            amplitude = 0.1259f // -18 dBFS
        )
        assertTrue("1kHz 中等响度信号应有清晰响应，实际=${result.maxPeak}", result.maxPeak >= 0.25f)
    }

    @Test
    fun preservesPunchyKickWithoutChunkPhaseRipple() {
        val result = feedChunksAndMeasure(
            frequencyHz = 60f,
            amplitude = 0.316f // -10 dBFS
        )
        assertTrue("60Hz 强鼓点应保留充足动感，实际=${result.maxPeak}", result.maxPeak >= 0.18f)
        val ripple = result.maxPeak - result.minPeak
        assertTrue("8ms 切片不应产生明显相位抖动，实际差值=$ripple", ripple <= 0.05f)
    }
}
