package com.jinxuliang.webchatroom

import android.app.Application
import dagger.hilt.android.HiltAndroidApp

/**
 * 应用级 Application 类，作为 Hilt 依赖注入容器的根节点。
 *
 * 标注 @HiltAndroidApp 会触发 Hilt 的代码生成，
 * 创建应用级别的依赖容器，供整个 App 使用。
 */
@HiltAndroidApp
class WebChatRoomApplication : Application()
