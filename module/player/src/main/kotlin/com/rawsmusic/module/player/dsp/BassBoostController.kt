package com.rawsmusic.module.player.dsp

import android.util.Log
import android.os.Handler
import android.os.Looper
import com.rawsmusic.module.data.prefs.AppPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 低音增强控制器
 * 管理低音增强状态并桥接NativeDSPEngine
 */
class BassBoostController(private var nativeEngine: NativeDSPEngine) {

    companion object {
        private const val TAG = "BassBoostController"
        private const val PERSIST_DEBOUNCE_MS = 350L
        // Native 层采用单阶 Butterworth Low-Shelf (Q=0.707)，其过渡带裙边较宽；
        // 将等效转折频率收敛至标称值的 0.78 倍，聚焦 30~80Hz 下潜，避免抬高 100~180Hz 浑浊区。
        private const val NATIVE_SHELF_FREQ_SCALE = 0.78f
    }

    private val persistHandler = Handler(Looper.getMainLooper())
    private val persistRunnable = Runnable { persistState() }

    // 启用状态
    private val _isEnabled = MutableStateFlow(false)
    val isEnabled: StateFlow<Boolean> = _isEnabled.asStateFlow()

    // 增益 (dB)
    private val _gainDB = MutableStateFlow(0f)
    val gainDB: StateFlow<Float> = _gainDB.asStateFlow()

    // 转折频率 (Hz)：默认 75Hz，聚焦超低频下潜与弹性，避免过早抬高 200~350Hz 浑浊区
    private val _frequency = MutableStateFlow(75f)
    val frequency: StateFlow<Float> = _frequency.asStateFlow()

    init {
        loadPersistedState()
        syncAllToNative()
    }

    /**
     * 重新连接到新的 DSP 引擎实例
     */
    fun connectEngine(engine: NativeDSPEngine) {
        this.nativeEngine = engine
        syncAllToNative()
        Log.d(TAG, "Reconnected to DSP engine, enabled=${_isEnabled.value}")
    }

    /**
     * 启用/禁用低音增强
     */
    fun setEnabled(enabled: Boolean) {
        _isEnabled.value = enabled
        if (nativeEngine.isInitialized()) {
            nativeEngine.setBassBoostEnabled(enabled)
        }
        persistImmediately()
        Log.d(TAG, "BassBoost ${if (enabled) "enabled" else "disabled"}")
    }

    /**
     * 设置增益
     * @param dB 增益 (dB)，范围 -12 ~ +12
     */
    fun setGain(dB: Float) {
        val clamped = dB.coerceIn(-12f, 12f)
        _gainDB.value = clamped
        syncParamsToNative()
        persistDebounced()
    }

    /**
     * 设置转折频率
     * @param freq 转折频率 (Hz)，范围 50 ~ 500
     */
    fun setFrequency(freq: Float) {
        val clamped = freq.coerceIn(50f, 500f)
        _frequency.value = clamped
        syncParamsToNative()
        persistDebounced()
    }

    /**
     * 同步所有参数到native
     */
    private fun syncAllToNative() {
        if (!nativeEngine.isInitialized()) return
        nativeEngine.setBassBoostEnabled(_isEnabled.value)
        syncParamsToNative()
    }

    /**
     * 同步参数到native
     */
    private fun syncParamsToNative() {
        if (!nativeEngine.isInitialized()) return
        val effectiveFreq = (_frequency.value * NATIVE_SHELF_FREQ_SCALE).coerceIn(50f, 500f)
        nativeEngine.setBassBoostParams(_gainDB.value, effectiveFreq)
    }

    /**
     * 从持久化存储加载状态
     */
    private fun loadPersistedState() {
        try {
            _isEnabled.value = AppPreferences.BassBoost.isEnabled
            _gainDB.value = AppPreferences.BassBoost.gainDB
            _frequency.value = AppPreferences.BassBoost.frequency
            Log.d(TAG, "Loaded state from preferences")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to load state", e)
        }
    }

    /**
     * 持久化当前状态
     */
    private fun persistState() {
        try {
            AppPreferences.BassBoost.isEnabled = _isEnabled.value
            AppPreferences.BassBoost.gainDB = _gainDB.value
            AppPreferences.BassBoost.frequency = _frequency.value
        } catch (e: Exception) {
            Log.e(TAG, "Failed to persist state", e)
        }
    }

    private fun persistDebounced() {
        persistHandler.removeCallbacks(persistRunnable)
        persistHandler.postDelayed(persistRunnable, PERSIST_DEBOUNCE_MS)
    }

    private fun persistImmediately() {
        persistHandler.removeCallbacks(persistRunnable)
        persistState()
    }
}
