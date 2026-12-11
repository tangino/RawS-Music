package com.rawsmusic.core.ui.widget.flow

import android.graphics.Canvas as AndroidCanvas
import android.graphics.Paint as AndroidPaint
import android.graphics.RuntimeShader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.ui.graphics.Color

/**
 * API 33+ 单通道（Single-Pass）AGSL 流光背景渲染器。
 *
 * 与传统 1x 底色 + 5x 全屏 RadialGradient（6x Overdraw，且颜色过渡期间每帧重建 5 个 Shader）
 * 在数学上像素级等价，但合并为单次 drawRect（1x Overdraw、零 Framebuffer 混合回读、零每帧对象分配）。
 * 仅在硬件加速 Canvas 上启用，软件 Canvas 自动回退到 RetainedFlowRadialBlob。
 */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
internal class SinglePassFlowAgslRenderer(
    private val stop1: Float,
    private val stop2: Float,
    private val alpha1: Float,
    private val alpha2: Float,
) {
    private val shader = RuntimeShader(SINGLE_PASS_FLOW_AGSL).apply {
        setFloatUniform("stop1", stop1)
        setFloatUniform("stop2", stop2)
        setFloatUniform("alpha1", alpha1)
        setFloatUniform("alpha2", alpha2)
        setFloatUniform("invStop1", 1f / stop1.coerceAtLeast(0.0001f))
        setFloatUniform("invSpan12", 1f / (stop2 - stop1).coerceAtLeast(0.0001f))
        setFloatUniform("invSpan23", 1f / (1f - stop2).coerceAtLeast(0.0001f))
    }

    private val paint = AndroidPaint(AndroidPaint.DITHER_FLAG).apply {
        this.shader = this@SinglePassFlowAgslRenderer.shader
    }

    // 复用 uniform 数组，彻底消除每帧数组分配
    private val blobGeo = FloatArray(15) // 5 * (cx, cy, invRadius)
    private val blobColors = FloatArray(15) // 5 * (r, g, b)

    fun setBlob(index: Int, centerX: Float, centerY: Float, radius: Float, color: Color) {
        val base = index * 3
        blobGeo[base] = centerX
        blobGeo[base + 1] = centerY
        blobGeo[base + 2] = if (radius > 0f) 1f / radius else 0f
        blobColors[base] = color.red
        blobColors[base + 1] = color.green
        blobColors[base + 2] = color.blue
    }

    fun clearBlobsFrom(startIndex: Int) {
        for (i in startIndex until 5) {
            val base = i * 3
            blobGeo[base] = 0f
            blobGeo[base + 1] = 0f
            blobGeo[base + 2] = 0f
        }
    }

    fun draw(
        canvas: AndroidCanvas,
        width: Float,
        height: Float,
        baseColor: Color,
        coreAlpha: Float,
    ) {
        if (width <= 0f || height <= 0f) return
        shader.setFloatUniform("baseColor", baseColor.red, baseColor.green, baseColor.blue)
        shader.setFloatUniform("coreAlpha", coreAlpha)
        shader.setFloatUniform("blobGeo0", blobGeo[0], blobGeo[1], blobGeo[2])
        shader.setFloatUniform("blobGeo1", blobGeo[3], blobGeo[4], blobGeo[5])
        shader.setFloatUniform("blobGeo2", blobGeo[6], blobGeo[7], blobGeo[8])
        shader.setFloatUniform("blobGeo3", blobGeo[9], blobGeo[10], blobGeo[11])
        shader.setFloatUniform("blobGeo4", blobGeo[12], blobGeo[13], blobGeo[14])
        shader.setFloatUniform("blobColor0", blobColors[0], blobColors[1], blobColors[2])
        shader.setFloatUniform("blobColor1", blobColors[3], blobColors[4], blobColors[5])
        shader.setFloatUniform("blobColor2", blobColors[6], blobColors[7], blobColors[8])
        shader.setFloatUniform("blobColor3", blobColors[9], blobColors[10], blobColors[11])
        shader.setFloatUniform("blobColor4", blobColors[12], blobColors[13], blobColors[14])
        canvas.drawRect(0f, 0f, width, height, paint)
    }
}

private const val SINGLE_PASS_FLOW_AGSL = """
uniform float stop1;
uniform float stop2;
uniform float alpha1;
uniform float alpha2;
uniform float invStop1;
uniform float invSpan12;
uniform float invSpan23;

uniform half3 baseColor;
uniform half coreAlpha;

uniform float3 blobGeo0;
uniform float3 blobGeo1;
uniform float3 blobGeo2;
uniform float3 blobGeo3;
uniform float3 blobGeo4;

uniform half3 blobColor0;
uniform half3 blobColor1;
uniform half3 blobColor2;
uniform half3 blobColor3;
uniform half3 blobColor4;

half evalBlobAlpha(float2 xy, float3 geo) {
    if (geo.z <= 0.0) return half(0.0);
    float d = length(xy - geo.xy) * geo.z;
    if (d >= 1.0) return half(0.0);
    float m;
    if (d <= stop1) {
        m = mix(1.0, alpha1, d * invStop1);
    } else if (d <= stop2) {
        m = mix(alpha1, alpha2, (d - stop1) * invSpan12);
    } else {
        m = mix(alpha2, 0.0, (d - stop2) * invSpan23);
    }
    return clamp(coreAlpha * half(m), half(0.0), half(1.0));
}

half4 main(float2 xy) {
    half3 accum = baseColor;
    accum = mix(accum, blobColor0, evalBlobAlpha(xy, blobGeo0));
    accum = mix(accum, blobColor1, evalBlobAlpha(xy, blobGeo1));
    accum = mix(accum, blobColor2, evalBlobAlpha(xy, blobGeo2));
    accum = mix(accum, blobColor3, evalBlobAlpha(xy, blobGeo3));
    accum = mix(accum, blobColor4, evalBlobAlpha(xy, blobGeo4));
    return half4(accum, half(1.0));
}
"""
