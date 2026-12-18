package com.rawsmusic.module.player.dsp

import android.util.Log
import com.rawsmusic.module.data.prefs.AppPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Controls the final-output automatic linked limiter.
 *
 * The native engine exposes only the automatic linked peak limiter. Attack,
 * release, ceiling and channel linking are fixed by the DSP implementation.
 */
class CompressorController(private var nativeEngine: NativeDSPEngine) {

    companion object {
        private const val TAG = "CompressorController"
    }

    private val _isEnabled = MutableStateFlow(false)
    val isEnabled: StateFlow<Boolean> = _isEnabled.asStateFlow()

    private val _currentGR = MutableStateFlow(0f)
    val currentGR: StateFlow<Float> = _currentGR.asStateFlow()

    init {
        loadPersistedState()
        syncAllToNative()
    }

    fun connectEngine(engine: NativeDSPEngine) {
        nativeEngine = engine
        syncAllToNative()
        Log.d(TAG, "Reconnected automatic limiter, enabled=${_isEnabled.value}")
    }

    fun setEnabled(enabled: Boolean) {
        _isEnabled.value = enabled
        syncAllToNative()
        AppPreferences.Compressor.isEnabled = enabled
        if (!enabled) _currentGR.value = 0f
        Log.d(TAG, "Automatic limiter ${if (enabled) "enabled" else "disabled"}")
    }

    fun updateGR() {
        _currentGR.value = if (_isEnabled.value) {
            TransparentLookaheadLimiter.currentGainReductionDb()
        } else {
            0f
        }
    }

    private fun syncAllToNative() {
        // 旁路旧版 Native 无前瞻硬压限器，由 64-bit Look-ahead 透明双阶段压限器统一接管
        if (nativeEngine.isInitialized()) {
            nativeEngine.setCompressorEnabled(false)
        }
        TransparentLookaheadLimiter.setEnabled(_isEnabled.value)
    }

    private fun loadPersistedState() {
        runCatching {
            _isEnabled.value = AppPreferences.Compressor.isEnabled
        }.onFailure { error ->
            Log.e(TAG, "Failed to load automatic limiter state", error)
        }
    }
}
