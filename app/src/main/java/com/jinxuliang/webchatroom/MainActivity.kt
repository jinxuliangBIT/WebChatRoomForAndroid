package com.jinxuliang.webchatroom

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.lifecycleScope
import com.jinxuliang.webchatroom.audio.AudioRecorderManager
import com.jinxuliang.webchatroom.ui.SplashScreen
import com.jinxuliang.webchatroom.ui.chat.WebChatRoom
import com.jinxuliang.webchatroom.ui.theme.WebChatRoomTheme
import com.jinxuliang.webchatroom.update.ApkUpdateManager
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.delay

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    @Inject
    lateinit var audioRecorderManager: AudioRecorderManager

    private val apkUpdateManager = ApkUpdateManager(this)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        // 清理上次更新后残留的 APK
        apkUpdateManager.cleanupResidualApk()

        setContent {
            WebChatRoomTheme {
                var showSplash by remember { mutableStateOf(true) }
                // 启动画面展示 3 秒后进入主界面
                LaunchedEffect(Unit) {
                    delay(3000)
                    showSplash = false
                }
                if (showSplash) {
                    SplashScreen()
                } else {
                    Scaffold(modifier = Modifier.fillMaxSize()) { innerPadding ->
                        WebChatRoom(
                            modifier = Modifier
                                .padding(innerPadding)
                                .consumeWindowInsets(innerPadding),
                            audioRecorderManager = audioRecorderManager,
                            onDownloadAndInstall = { url, onProgress ->
                                apkUpdateManager.downloadAndInstall(lifecycleScope, url, onProgress)
                            }
                        )
                    }
                }
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        audioRecorderManager.release()
    }
}