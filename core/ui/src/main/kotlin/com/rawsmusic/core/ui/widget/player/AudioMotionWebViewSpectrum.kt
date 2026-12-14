package com.rawsmusic.core.ui.widget.player

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color as AndroidColor
import android.util.Base64
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import com.rawsmusic.core.common.utils.AppLogger
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.rawsmusic.core.common.spectrum.AudioMotionRawFftBridge
import org.json.JSONObject

/**
 * 触摸透传的透明硬件加速 WebView，保证外层 Compose 双击暂停/播放与侧滑返回完全不受干扰。
 */
private class PassThroughAudioMotionWebView(context: Context) : WebView(context) {
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent?): Boolean = false
}

private fun colorToHexRgb(color: Color): String {
    val argb = color.toArgb()
    val r = (argb ushr 16) and 0xFF
    val g = (argb ushr 8) and 0xFF
    val b = argb and 0xFF
    return String.format(java.util.Locale.US, "#%02x%02x%02x", r, g, b)
}

/**
 * 直接运行官方 `hvianna/audioMotion-analyzer`（v4.5.4）的全屏频谱视图。
 *
 * 通过 [AudioMotionRawFftBridge] 实时接收原生音频线程算出的 W3C Web Audio AnalyserNode
 * 标准原始 dBFS FFT（512 ~ 16384 频点），经透明硬件加速 WebView 交由官方
 * `audioMotion-analyzer.js` 原样渲染。
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun FullScreenAudioMotionWebView(
    isPlaying: Boolean,
    brightColor: Color,
    accentColor: Color,
    topPadding: Dp,
    drawMode: AudioMotionDrawMode = AudioMotionDrawMode.Bars,
    barColorMode: AudioMotionBarColorMode = AudioMotionBarColorMode.Gradient,
    sensitivity: AudioMotionSensitivity = AudioMotionSensitivity.Medium,
    gradient: AudioMotionGradient = AudioMotionGradient.Prism,
    minFreqHz: Int = 20,
    maxFreqHz: Int = 20000,
    frequencyScale: AudioMotionFrequencyScale = AudioMotionFrequencyScale.Log,
    linearAmplitude: Boolean = true,
    fftSize: Int = 4096,
    ledBars: Boolean = false,
    roundBars: Boolean = false,
    barWidthDp: Float = 7.5f,
    showPeakCaps: Boolean = true,
    showReflection: Boolean = true,
    showScaleX: Boolean = true,
    showScaleY: Boolean = true,
    mirrorMode: Int = 0,
    smoothing: Float = 0.70f,
    targetFps: Int = 0,
    vinylProgress: Float = 0f,
    resetTrigger: Any? = null,
    onDoubleTap: () -> Unit,
    modifier: Modifier = Modifier,
) {
    LyricMotionFrameRateHint(enabled = isPlaying && (targetFps == 0 || targetFps >= 90))

    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var pageReady by remember { mutableStateOf(false) }

    val latestIsPlaying by rememberUpdatedState(isPlaying)
    val latestTargetFps by rememberUpdatedState(targetFps)

    DisposableEffect(Unit) {
        AudioMotionRawFftBridge.acquire()
        onDispose {
            AudioMotionRawFftBridge.release()
            webViewRef?.let { wv ->
                wv.stopLoading()
                wv.destroy()
            }
            webViewRef = null
        }
    }

    val coverTopHex = remember(brightColor) {
        colorToHexRgb(lerp(brightColor.copy(alpha = 1f), Color.White, 0.28f))
    }
    val coverMidHex = remember(brightColor) {
        colorToHexRgb(brightColor.copy(alpha = 1f))
    }
    val coverBottomHex = remember(brightColor, accentColor) {
        colorToHexRgb(lerp(brightColor.copy(alpha = 1f), accentColor.copy(alpha = 1f), 0.34f))
    }

    val optionsJson = remember(
        drawMode,
        barColorMode,
        sensitivity,
        gradient,
        minFreqHz,
        maxFreqHz,
        frequencyScale,
        linearAmplitude,
        fftSize,
        ledBars,
        roundBars,
        barWidthDp,
        showPeakCaps,
        showReflection,
        showScaleX,
        showScaleY,
        mirrorMode,
        smoothing,
        targetFps,
        coverTopHex,
        coverMidHex,
        coverBottomHex,
    ) {
        JSONObject().apply {
            put("drawMode", drawMode.value)
            put("barColorMode", barColorMode.value)
            put("sensitivity", sensitivity.value)
            put("gradient", gradient.id)
            put("minFreq", minFreqHz)
            put("maxFreq", maxFreqHz)
            put("frequencyScale", frequencyScale.value)
            put("linearAmplitude", linearAmplitude)
            put("fftSize", fftSize)
            put("ledBars", ledBars)
            put("roundBars", roundBars)
            put("barWidthDp", barWidthDp.toDouble())
            put("showPeaks", showPeakCaps)
            put("showReflection", showReflection)
            put("showScaleX", showScaleX)
            put("showScaleY", showScaleY)
            put("mirrorMode", mirrorMode.coerceIn(-1, 1))
            put("smoothing", smoothing.toDouble())
            put("targetFps", targetFps)
            put("coverTop", coverTopHex)
            put("coverMid", coverMidHex)
            put("coverBottom", coverBottomHex)
        }.toString()
    }

    // 同步配置到官方 audioMotion 实例
    LaunchedEffect(pageReady, webViewRef, optionsJson) {
        val wv = webViewRef ?: return@LaunchedEffect
        if (!pageReady) return@LaunchedEffect
        val quoted = JSONObject.quote(optionsJson)
        wv.evaluateJavascript("window.__amApplyOptions($quoted);", null)
    }

    // 同步播放状态
    LaunchedEffect(pageReady, webViewRef, isPlaying) {
        val wv = webViewRef ?: return@LaunchedEffect
        if (!pageReady) return@LaunchedEffect
        wv.evaluateJavascript("window.__amSetPlaying(${if (isPlaying) "true" else "false"});", null)
    }

    // 切歌时清空历史频谱
    var lastResetTrigger by remember { mutableStateOf(resetTrigger) }
    LaunchedEffect(pageReady, webViewRef, resetTrigger) {
        if (lastResetTrigger != resetTrigger) {
            lastResetTrigger = resetTrigger
            val wv = webViewRef
            if (pageReady && wv != null) {
                wv.evaluateJavascript("window.__amReset();", null)
            }
        }
    }

    // 跟随 V-Sync 将原生 W3C 标准原始 dBFS FFT 实时喂给 audioMotion-analyzer.js
    // 按用户所选 targetFps 精确节流（0=自动跟随屏幕满帧，30/60/120=对应上限）+ evalInFlight 回调门控，消除 IPC 排队抖动
    LaunchedEffect(pageReady, webViewRef) {
        val wv = webViewRef ?: return@LaunchedEffect
        if (!pageReady) return@LaunchedEffect
        var lastSeq = -1L
        var lastFeedNs = 0L
        var evalInFlight = false
        var evalStartNs = 0L
        while (true) {
            val nowNs = withFrameNanos { it }
            if (!latestIsPlaying) continue
            if (evalInFlight && nowNs - evalStartNs < 80_000_000L) continue
            val minFeedIntervalNs = when (latestTargetFps) {
                30 -> 32_000_000L
                60 -> 15_500_000L
                120 -> 7_500_000L
                else -> 7_500_000L // 自动：跟随屏幕 V-Sync 满帧，由 evalInFlight 门控防积压
            }
            if (nowNs - lastFeedNs < minFeedIntervalNs) continue
            val snap = AudioMotionRawFftBridge.latestSnapshot ?: continue
            if (snap.sequence == lastSeq) continue
            lastSeq = snap.sequence
            lastFeedNs = nowNs
            evalInFlight = true
            evalStartNs = nowNs
            val b64 = Base64.encodeToString(snap.quantizedDb, 0, snap.binCount, Base64.NO_WRAP)
            wv.evaluateJavascript("window.__amFeed('$b64',${snap.binCount},${snap.sampleRate});") {
                evalInFlight = false
            }
        }
    }

    val vp = vinylProgress.coerceIn(0f, 1f)
    val startPad = (12f + 4f * vp).dp
    val endPad = (12f - 4f * vp).dp
    val topPad = topPadding + (8f + 26f * vp).dp
    // 不显示横坐标频率数字时，底部边距归零让频谱直接贴底
    val bottomPad = if (showScaleX) (8f + 40f * vp).dp else (0f + 40f * vp).dp

    Box(
        modifier = modifier
            .pointerInput(Unit) {
                detectTapGestures(
                    onDoubleTap = { onDoubleTap() },
                )
            }
            .padding(
                start = startPad,
                end = endPad,
                top = topPad,
                bottom = bottomPad,
            )
    ) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                PassThroughAudioMotionWebView(ctx).apply {
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                    )
                    setBackgroundColor(AndroidColor.TRANSPARENT)
                    setLayerType(View.LAYER_TYPE_HARDWARE, null)
                    isVerticalScrollBarEnabled = false
                    isHorizontalScrollBarEnabled = false
                    overScrollMode = View.OVER_SCROLL_NEVER
                    settings.apply {
                        javaScriptEnabled = true
                        domStorageEnabled = false
                        cacheMode = WebSettings.LOAD_NO_CACHE
                        allowFileAccess = true
                        @Suppress("DEPRECATION")
                        allowFileAccessFromFileURLs = true
                        @Suppress("DEPRECATION")
                        allowUniversalAccessFromFileURLs = true
                        setSupportZoom(false)
                        builtInZoomControls = false
                        displayZoomControls = false
                    }
                    webChromeClient = object : WebChromeClient() {
                        override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean {
                            if (consoleMessage != null && consoleMessage.messageLevel() == ConsoleMessage.MessageLevel.ERROR) {
                                AppLogger.e(
                                    "AudioMotionWebView",
                                    "${consoleMessage.message()} (${consoleMessage.sourceId()}:${consoleMessage.lineNumber()})",
                                )
                            }
                            return super.onConsoleMessage(consoleMessage)
                        }
                    }
                    webViewClient = object : WebViewClient() {
                        override fun onPageFinished(view: WebView?, url: String?) {
                            pageReady = true
                        }
                    }
                    loadUrl("file:///android_asset/audiomotion/index.html")
                    webViewRef = this
                }
            },
        )
    }
}
