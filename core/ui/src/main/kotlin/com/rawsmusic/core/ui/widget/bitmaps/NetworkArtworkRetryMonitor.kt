package com.rawsmusic.core.ui.widget.bitmaps

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 全局网络变化/恢复监听器（用于异常封面自动重新拉取）。
 *
 * - 监听默认网络可用与传输类型切换（Wi-Fi ↔ 移动网络）；
 * - 带 600ms 防抖避免网络切换瞬间重复触发；
 * - 仅在检测到网络恢复或切换至新网络时，先清空 [BitmapProvider] 的失败负缓存，
 *   再递增 [retryEpoch]，由处于异常态的 [BitmapImage] 精准重新往网络拉取。
 */
internal object NetworkArtworkRetryMonitor {
    private const val DEBOUNCE_MS = 600L

    private val registered = AtomicBoolean(false)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val _retryEpoch = MutableStateFlow(0)
    val retryEpoch: StateFlow<Int> = _retryEpoch.asStateFlow()

    @Volatile
    private var lastNetworkHandle: Long = 0L

    @Volatile
    private var lastTransportMask: Int = 0

    @Volatile
    private var wasLost: Boolean = false

    private val dispatchRetryRunnable = Runnable {
        BitmapProvider.clearFailureCaches()
        _retryEpoch.value = _retryEpoch.value + 1
    }

    fun ensureRegistered(context: Context) {
        if (!registered.compareAndSet(false, true)) return
        val appContext = context.applicationContext
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        if (cm == null) {
            registered.set(false)
            return
        }
        runCatching {
            cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    val handle = network.networkHandle
                    val changed = wasLost || (lastNetworkHandle != 0L && lastNetworkHandle != handle)
                    lastNetworkHandle = handle
                    wasLost = false
                    if (changed) {
                        scheduleRetry()
                    }
                }

                override fun onCapabilitiesChanged(
                    network: Network,
                    networkCapabilities: NetworkCapabilities,
                ) {
                    val validated = networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    if (!validated) return
                    val mask = transportMaskOf(networkCapabilities)
                    val changed = wasLost || (lastTransportMask != 0 && mask != 0 && mask != lastTransportMask)
                    lastNetworkHandle = network.networkHandle
                    if (mask != 0) lastTransportMask = mask
                    if (changed) {
                        wasLost = false
                        scheduleRetry()
                    }
                }

                override fun onLost(network: Network) {
                    if (lastNetworkHandle == network.networkHandle) {
                        wasLost = true
                    }
                }
            })
        }.onFailure {
            registered.set(false)
        }
    }

    private fun transportMaskOf(caps: NetworkCapabilities): Int {
        var mask = 0
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) mask = mask or 1
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) mask = mask or 2
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) mask = mask or 4
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) mask = mask or 8
        return mask
    }

    private fun scheduleRetry() {
        mainHandler.removeCallbacks(dispatchRetryRunnable)
        mainHandler.postDelayed(dispatchRetryRunnable, DEBOUNCE_MS)
    }
}
