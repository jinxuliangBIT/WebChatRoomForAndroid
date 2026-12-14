package com.jinxuliang.webchatroom

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * 应用更新完成后自动重启的广播接收器。
 *
 * 当系统发送 [Intent.ACTION_MY_PACKAGE_REPLACED] 广播（即 APK 被替换安装完成）时，
 * 自动启动 App 的 Launcher Activity，实现“更新后无缝重启”的体验。
 */
class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            val launchIntent = context.packageManager.getLaunchIntentForPackage(context.packageName)
            launchIntent?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            launchIntent?.let { context.startActivity(it) }
        }
    }
}
