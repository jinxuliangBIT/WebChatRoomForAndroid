package com.jinxuliang.webchatroom.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 网络可用性监控器。
 *
 * 通过 [ConnectivityManager] 的 NetworkCallback 监听网络变化。
 * 判断策略：只要存在活动网络即视为在线，不再依赖特定能力标志位
 * （模拟器环境下 NET_CAPABILITY_VALIDATED / INTERNET 可能均缺失，
 * 但实际网络是通的）。
 *
 * 对外暴露 [isOnline] 冷流，订阅期间保持回调注册，取消订阅时自动注销。
 */
@Singleton
class NetworkMonitor @Inject constructor(
    @ApplicationContext private val context: Context
) {

    private val connectivityManager: ConnectivityManager =
        context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

    /**
     * 互联网可达性数据流：true 表示已连接，false 表示不可用。
     * 订阅时立即发射当前状态，之后随网络变化更新；相邻重复值会被过滤。
     */
    val isOnline: Flow<Boolean> = callbackFlow {
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                trySend(true)
            }

            override fun onLost(network: Network) {
                trySend(currentlyOnline())
            }

            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                // 回调触发说明注册的网络仍活跃，视为在线
                trySend(true)
            }
        }

        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        connectivityManager.registerNetworkCallback(request, callback)

        // 发射初始状态
        trySend(currentlyOnline())

        awaitClose {
            connectivityManager.unregisterNetworkCallback(callback)
        }
    }.distinctUntilChanged()

    /** 查询当前是否存在活动网络。 */
    private fun currentlyOnline(): Boolean {
        val network = connectivityManager.activeNetwork ?: return false
        // 活动网络存在且能获取到 capabilities 即视为在线；
        // 不依赖特定标志位（VALIDATED / INTERNET），以兼容模拟器环境。
        return connectivityManager.getNetworkCapabilities(network) != null
    }
}
