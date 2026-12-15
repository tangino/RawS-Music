package com.rawsmusic.module.player.dsp

import android.os.Handler
import android.os.Looper
import android.util.Log
import com.rawsmusic.module.data.prefs.AppPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Independent fixed-band equalizer backed by its own native filter bank. */
class GraphicEQController(private var nativeEngine: NativeDSPEngine) {
    companion object {
        private const val TAG = "GraphicEQController"
        private const val CUSTOM_PRESET_NAME = "Custom"
        private const val PERSIST_DEBOUNCE_MS = 250L
    }

    private val persistHandler = Handler(Looper.getMainLooper())
    private val persistGainsRunnable = Runnable {
        AppPreferences.GraphicEQ.gains = _gains.value
    }

    private val _bandCount = MutableStateFlow(AppPreferences.GraphicEQ.bandCount)
    val bandCount: StateFlow<Int> = _bandCount.asStateFlow()

    private val _isEnabled = MutableStateFlow(AppPreferences.GraphicEQ.isEnabled)
    val isEnabled: StateFlow<Boolean> = _isEnabled.asStateFlow()

    private val _preamp = MutableStateFlow(AppPreferences.GraphicEQ.preamp)
    val preamp: StateFlow<Float> = _preamp.asStateFlow()

    /** 自动防削波余量修正后实际下发到原生引擎的前置增益 (dB) */
    private val _effectivePreamp = MutableStateFlow(AppPreferences.GraphicEQ.preamp)
    val effectivePreamp: StateFlow<Float> = _effectivePreamp.asStateFlow()

    /** 当前自动防削波余量衰减量 (dB) */
    private val _autoHeadroomReduction = MutableStateFlow(0f)
    val autoHeadroomReduction: StateFlow<Float> = _autoHeadroomReduction.asStateFlow()

    private val _gains = MutableStateFlow(normalizeSavedGains(AppPreferences.GraphicEQ.gains, _bandCount.value))
    val gains: StateFlow<List<Float>> = _gains.asStateFlow()

    private val _presetName = MutableStateFlow(AppPreferences.GraphicEQ.presetName)
    val presetName: StateFlow<String> = _presetName.asStateFlow()

    private val _userPresets = MutableStateFlow(loadUserPresets())
    val userPresets: StateFlow<List<GraphicEQPreset>> = _userPresets.asStateFlow()

    private val _presets = MutableStateFlow(buildCombinedPresets(_bandCount.value, _userPresets.value))
    val presets: StateFlow<List<GraphicEQPreset>> = _presets.asStateFlow()

    /** Called before GEQ is enabled so the owner can disable PEQ state. */
    var onExclusiveEnable: (() -> Unit)? = null

    init {
        if (nativeEngine.isInitialized()) {
            syncAllToNative()
        } else {
            refreshHeadroomStateOnly()
        }
    }

    fun connectEngine(engine: NativeDSPEngine) {
        nativeEngine = engine
        syncAllToNative()
    }

    fun setEnabled(enabled: Boolean) {
        if (enabled) onExclusiveEnable?.invoke()
        _isEnabled.value = enabled
        AppPreferences.GraphicEQ.isEnabled = enabled
        if (nativeEngine.isInitialized()) {
            if (enabled) syncFiltersAndHeadroomToNative(clearFirst = true)
            nativeEngine.setGraphicEQEnabled(enabled)
        }
    }

    internal fun disableForMutualExclusion() {
        if (!_isEnabled.value) return
        _isEnabled.value = false
        AppPreferences.GraphicEQ.isEnabled = false
        if (nativeEngine.isInitialized()) nativeEngine.setGraphicEQEnabled(false)
    }

    fun setPreamp(gainDB: Float) {
        val safeGain = gainDB.coerceIn(-12f, 12f)
        _preamp.value = safeGain
        AppPreferences.GraphicEQ.preamp = safeGain
        syncFiltersAndHeadroomToNative(clearFirst = false)
    }

    fun setBandCount(count: Int) {
        val target = count.coerceIn(PEQFilter.MIN_FILTERS, PEQFilter.MAX_FILTERS)
        if (target == _bandCount.value) return

        val converted = GraphicEQPreset.resamplePreset(
            GraphicEQPreset(CUSTOM_PRESET_NAME, _bandCount.value, _gains.value.toFloatArray()),
            target
        )
        _bandCount.value = target
        _gains.value = converted.gains.toList()
        _presetName.value = CUSTOM_PRESET_NAME
        _presets.value = buildCombinedPresets(target, _userPresets.value)
        persistAll()
        syncAllToNative()
        Log.d(TAG, "Band count changed to $target")
    }

    fun setGain(index: Int, gainDB: Float) {
        val current = _gains.value.toMutableList()
        if (index !in current.indices) return

        val safeGain = gainDB.coerceIn(-12f, 12f)
        current[index] = safeGain
        _gains.value = current
        _presetName.value = CUSTOM_PRESET_NAME
        AppPreferences.GraphicEQ.presetName = CUSTOM_PRESET_NAME
        persistHandler.removeCallbacks(persistGainsRunnable)
        persistHandler.postDelayed(persistGainsRunnable, PERSIST_DEBOUNCE_MS)
        // 实时拖动滑块时不清空滤波器状态，直接平滑更新解耦后的各段参数与自动余量，避免爆音
        syncFiltersAndHeadroomToNative(clearFirst = false)
    }

    fun resetBand(index: Int) = setGain(index, 0f)

    fun resetToFlat() {
        _gains.value = List(_bandCount.value) { 0f }
        _presetName.value = "Normal"
        persistAll()
        syncAllToNative()
    }

    fun applyPreset(preset: GraphicEQPreset) {
        val resolved = if (preset.bandCount == _bandCount.value) {
            preset
        } else {
            GraphicEQPreset.resamplePreset(preset, _bandCount.value)
        }
        _gains.value = resolved.gains.map { it.coerceIn(-12f, 12f) }
        if (!preset.isBuiltIn) {
            _preamp.value = preset.preamp.coerceIn(-12f, 12f)
        }
        _presetName.value = resolved.name
        persistAll()
        syncAllToNative()
        Log.d(TAG, "Applied preset: ${resolved.name}, bands=${_bandCount.value}")
    }

    /** 将当前图形均衡器配置保存为用户预设（同名覆盖更新） */
    fun saveUserPreset(name: String): Boolean {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return false
        val newPreset = GraphicEQPreset(
            name = trimmed,
            bandCount = _bandCount.value,
            gains = _gains.value.map { it.coerceIn(-12f, 12f) }.toFloatArray(),
            isBuiltIn = false,
            preamp = _preamp.value.coerceIn(-12f, 12f),
        )
        val updated = buildList {
            add(newPreset)
            addAll(_userPresets.value.filterNot { it.name.equals(trimmed, ignoreCase = true) })
        }
        _userPresets.value = updated
        _presetName.value = trimmed
        _presets.value = buildCombinedPresets(_bandCount.value, updated)
        AppPreferences.GraphicEQ.userPresetsJson = GraphicEQPreset.encodeUserPresets(updated)
        persistAll()
        Log.d(TAG, "Saved user graphic EQ preset: $trimmed (bands=${newPreset.bandCount})")
        return true
    }

    /** 删除指定名称的用户预设 */
    fun deleteUserPreset(name: String): Boolean {
        val updated = _userPresets.value.filterNot { it.name == name }
        if (updated.size == _userPresets.value.size) return false
        _userPresets.value = updated
        _presets.value = buildCombinedPresets(_bandCount.value, updated)
        AppPreferences.GraphicEQ.userPresetsJson = GraphicEQPreset.encodeUserPresets(updated)
        if (_presetName.value == name) {
            _presetName.value = CUSTOM_PRESET_NAME
            AppPreferences.GraphicEQ.presetName = CUSTOM_PRESET_NAME
        }
        Log.d(TAG, "Deleted user graphic EQ preset: $name")
        return true
    }

    private fun loadUserPresets(): List<GraphicEQPreset> {
        return GraphicEQPreset.decodeUserPresets(AppPreferences.GraphicEQ.userPresetsJson)
    }

    private fun buildCombinedPresets(
        bandCount: Int,
        userList: List<GraphicEQPreset>,
    ): List<GraphicEQPreset> {
        return userList + GraphicEQPreset.builtInPresetsForCount(bandCount)
    }

    private fun syncAllToNative() {
        if (!nativeEngine.isInitialized()) {
            refreshHeadroomStateOnly()
            return
        }
        syncFiltersAndHeadroomToNative(clearFirst = true)
        nativeEngine.setGraphicEQEnabled(_isEnabled.value)
    }

    private fun refreshHeadroomStateOnly() {
        val frequencies = PEQFilter.defaultFreqsForCount(_bandCount.value)
        val solved = GraphicEqCascadeSolver.solve(
            frequencies = frequencies,
            targetGains = _gains.value,
            requestedPreampDb = _preamp.value,
        )
        _effectivePreamp.value = solved.headroomDecision.effectivePreampDb
        _autoHeadroomReduction.value = solved.headroomDecision.reductionDb
    }

    private fun syncFiltersAndHeadroomToNative(clearFirst: Boolean) {
        val frequencies = PEQFilter.defaultFreqsForCount(_bandCount.value)
        val solved = GraphicEqCascadeSolver.solve(
            frequencies = frequencies,
            targetGains = _gains.value,
            requestedPreampDb = _preamp.value,
        )
        val decision = solved.headroomDecision
        _effectivePreamp.value = decision.effectivePreampDb
        _autoHeadroomReduction.value = decision.reductionDb

        if (!nativeEngine.isInitialized()) return
        if (clearFirst) {
            nativeEngine.clearGraphicEQFilters()
        }
        for (band in solved.bands) {
            nativeEngine.setGraphicEQFilter(
                index = band.index,
                frequency = band.frequency,
                gainDB = band.gainDB,
                Q = band.q,
                enabled = band.enabled,
            )
        }
        nativeEngine.setGraphicEQPreamp(decision.effectivePreampDb)
    }

    private fun persistAll() {
        persistHandler.removeCallbacks(persistGainsRunnable)
        AppPreferences.GraphicEQ.bandCount = _bandCount.value
        AppPreferences.GraphicEQ.preamp = _preamp.value
        AppPreferences.GraphicEQ.presetName = _presetName.value
        AppPreferences.GraphicEQ.gains = _gains.value
    }

    private fun normalizeSavedGains(saved: List<Float>, count: Int): List<Float> {
        if (saved.isEmpty()) return List(count) { 0f }
        if (saved.size == count) return saved.map { it.coerceIn(-12f, 12f) }
        return GraphicEQPreset.resamplePreset(
            GraphicEQPreset(CUSTOM_PRESET_NAME, saved.size, saved.toFloatArray()),
            count
        ).gains.map { it.coerceIn(-12f, 12f) }
    }
}
