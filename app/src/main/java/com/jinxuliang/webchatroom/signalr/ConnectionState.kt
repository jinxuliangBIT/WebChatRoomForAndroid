package com.jinxuliang.webchatroom.signalr

/**
 * SignalR 连接状态。
 */
sealed class ConnectionState {
    /** 未连接 */
    data object Disconnected : ConnectionState()

    /** 正在连接 */
    data object Connecting : ConnectionState()

    /** 已连接 */
    data object Connected : ConnectionState()

    /** 连接失败 */
    data class Failed(val error: Throwable) : ConnectionState()
}
