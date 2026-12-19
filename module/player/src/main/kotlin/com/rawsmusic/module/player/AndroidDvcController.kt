package com.rawsmusic.module.player

import com.rawsmusic.core.common.utils.AppLogger
import com.rawsmusic.module.data.prefs.AppPreferences

enum class DvcOutputRouteType {
    SPEAKER,
    WIRED,
    BLUETOOTH,
    USB,
    HDMI,
    OTHER,
}

enum class BluetoothAbsoluteVolumeState {
    NOT_BLUETOOTH,
    DISABLED,
    ENABLED,
    UNKNOWN,
}

data class AndroidDvcStatus(
    val requested: Boolean,
    val active: Boolean,
    val usbExclusive: Boolean,
    val outputRouteType: DvcOutputRouteType,
    val bluetoothAbsoluteVolumeState: BluetoothAbsoluteVolumeState,
    val disableOnBluetoothAbsoluteVolume: Boolean,
    val blockedByBluetoothAbsoluteVolume: Boolean,
    val noDvcHeadroomDb: Float,
)

internal class AndroidDvcController(
    private val callbacks: Callbacks,
) {
    data class Callbacks(
        val systemVolume: () -> Float,
        val systemVolumeStep: () -> Int,
        val systemVolumeMaxStep: () -> Int,
        val systemVolumeDbAt: (Int) -> Float?,
        val setSystemVolumeStepSilently: (Int, String) -> Unit,
        val setNativeDvc: (enabled: Boolean, gain: Float, noDvcHeadroomDb: Float) -> Unit,
        val outputRouteType: () -> DvcOutputRouteType = { DvcOutputRouteType.SPEAKER },
        val bluetoothAbsoluteVolumeState: () -> BluetoothAbsoluteVolumeState = {
            BluetoothAbsoluteVolumeState.NOT_BLUETOOTH
        },
    )

    private var routeActive = false

    fun isRequested(): Boolean = AppPreferences.Player.androidDvcEnabled

    fun isDisableOnBluetoothAbsoluteVolume(): Boolean =
        AppPreferences.Player.androidDvcDisableOnBluetoothAbsoluteVolume

    fun isBlockedByBluetoothAbsoluteVolume(): Boolean {
        if (!isDisableOnBluetoothAbsoluteVolume()) return false
        val route = callbacks.outputRouteType()
        if (route != DvcOutputRouteType.BLUETOOTH) return false
        val btState = callbacks.bluetoothAbsoluteVolumeState()
        return btState == BluetoothAbsoluteVolumeState.ENABLED ||
            btState == BluetoothAbsoluteVolumeState.UNKNOWN
    }

    fun isActive(usbExclusive: Boolean): Boolean =
        isRequested() && !usbExclusive && !isBlockedByBluetoothAbsoluteVolume()

    fun status(usbExclusive: Boolean): AndroidDvcStatus {
        val route = callbacks.outputRouteType()
        val btState = callbacks.bluetoothAbsoluteVolumeState()
        val disableOnBtAbsVol = isDisableOnBluetoothAbsoluteVolume()
        val blockedByBtAbsVol = isBlockedByBluetoothAbsoluteVolume()
        val requested = isRequested()
        val active = requested && !usbExclusive && !blockedByBtAbsVol
        return AndroidDvcStatus(
            requested = requested,
            active = active,
            usbExclusive = usbExclusive,
            outputRouteType = route,
            bluetoothAbsoluteVolumeState = btState,
            disableOnBluetoothAbsoluteVolume = disableOnBtAbsVol,
            blockedByBluetoothAbsoluteVolume = blockedByBtAbsVol,
            noDvcHeadroomDb = AppPreferences.Player.androidNoDvcHeadroomDb.coerceIn(-24f, 0f),
        )
    }

    fun logicalVolume(): Float = callbacks.systemVolume().coerceIn(0f, 1f)

    fun setEnabled(enabled: Boolean, usbExclusive: Boolean, reason: String) {
        if (enabled == isRequested()) {
            applyRoute(usbExclusive, reason)
            return
        }

        AppPreferences.Player.androidDvcEnabled = enabled
        applyRoute(usbExclusive, reason)
    }

    fun setDisableOnBluetoothAbsoluteVolume(
        disable: Boolean,
        usbExclusive: Boolean,
        reason: String,
    ) {
        AppPreferences.Player.androidDvcDisableOnBluetoothAbsoluteVolume = disable
        applyRoute(usbExclusive, reason)
    }

    fun applyRoute(usbExclusive: Boolean, reason: String) {
        val active = isActive(usbExclusive)
        val blockedByBtAbsVol = isBlockedByBluetoothAbsoluteVolume()

        if (active) {
            // 对齐 Poweramp：DVC 生效时，播放器输出固定保持满刻度（1.0f），
            // 不再叠加「无 DVC 前置放大器衰减」，也不在软件里做混合残差衰减。
            syncFromSystemVolume("route_active:$reason")
        } else {
            applyNative(enabled = false)
        }
        routeActive = active
        AppLogger.i(
            TAG,
            "DVC_ROUTE active=$active requested=${isRequested()} usb=$usbExclusive " +
                "blockedByBtAbsVol=$blockedByBtAbsVol route=${callbacks.outputRouteType()} " +
                "btAbsVol=${callbacks.bluetoothAbsoluteVolumeState()} reason=$reason"
        )
    }

    fun setLogicalVolume(linear: Float, reason: String) {
        val volume = linear.coerceIn(0f, 1f)
        AppPreferences.Player.androidDvcVolume = volume
        AppPreferences.Player.volume = volume
        // DVC 模式下保持程序输出满刻度，仅记录镜像值，音量由系统 STREAM_MUSIC 接管。
        applyNative(enabled = true)
        AppLogger.i(TAG, "DVC_VOLUME_UNITY mirror=$volume reason=$reason")
    }

    fun syncFromSystemVolume(reason: String) {
        val systemVolume = callbacks.systemVolume().coerceIn(0f, 1f)
        AppPreferences.Player.androidDvcVolume = systemVolume
        AppPreferences.Player.volume = systemVolume
        applyNative(enabled = true)
        AppLogger.i(
            TAG,
            "DVC_SYSTEM_SYNC systemVolume=$systemVolume nativeGain=1.0 headroomApplied=false reason=$reason"
        )
    }

    fun prepareForPlaybackTakeover(usbExclusive: Boolean, reason: String) {
        val active = isActive(usbExclusive)
        if (!active) {
            applyNative(enabled = false)
            routeActive = false
            return
        }
        syncFromSystemVolume("playback_takeover:$reason")
        routeActive = true
    }

    fun adjust(direction: Int, reason: String) {
        if (direction == 0) return
        AppLogger.i(TAG, "DVC_ADJUST_IGNORED_UNITY direction=$direction reason=$reason")
    }

    fun currentStep(): Int = AndroidDvcVolumeCurve.linearToStep(logicalVolume())

    fun release(reason: String) {
        applyNative(enabled = false)
        routeActive = false
        AppLogger.i(TAG, "DVC_RELEASE logical=${logicalVolume()} reason=$reason")
    }

    fun refreshHeadroom(usbExclusive: Boolean, reason: String) {
        val active = isActive(usbExclusive)
        applyNative(enabled = active)
        AppLogger.i(
            TAG,
            "DVC_HEADROOM_REFRESH active=$active headroomDb=${AppPreferences.Player.androidNoDvcHeadroomDb} " +
                "headroomApplied=${!active} reason=$reason"
        )
    }

    private fun applyNative(enabled: Boolean) {
        val headroomDb = AppPreferences.Player.androidNoDvcHeadroomDb.coerceIn(-24f, 0f)
        // 对齐 Poweramp：
        // - DVC 生效时：程序输出锁定满刻度 1.0f，不应用无 DVC 前置放大器衰减；
        // - DVC 关闭或自动禁用时：由 C++ AndroidDvcProcessor 应用 noDvcHeadroomDb。
        callbacks.setNativeDvc(
            enabled,
            1.0f,
            headroomDb,
        )
    }

    companion object {
        private const val TAG = "AndroidDvc"
    }
}
