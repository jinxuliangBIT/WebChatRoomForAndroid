package com.jinxuliang.webchatroom.ui.chat

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jinxuliang.webchatroom.audio.AudioRecorderManager
import com.jinxuliang.webchatroom.signalr.ChatItem
import kotlinx.coroutines.delay

/**
 * 将 ChatItem.Audio 的音频数据保存为临时文件（如不存在），返回文件路径。
 * 用于 MediaPlayer 播放（MediaPlayer 需要文件路径，不支持直接播放 ByteArray）。
 */
fun ChatItem.Audio.getOrSaveTempFile(context: Context): String? {
    return try {
        val fileName = "chat_audio_${audioData.contentHashCode()}.m4a"
        val file = java.io.File(context.cacheDir, fileName)
        if (!file.exists()) {
            file.writeBytes(audioData)
        }
        file.absolutePath
    } catch (e: Exception) {
        null
    }
}

/**
 * 聊天室中的音频消息：显示小喇叭图标 + 描述文本，点击可播放/暂停/恢复，
 * 播放时显示进度条，播放完毕进度条消失。
 */
@Composable
fun ChatAudioMessage(
    item: ChatItem.Audio,
    isPlaying: Boolean,
    isPaused: Boolean,
    onClick: () -> Unit,
    audioRecorderManager: AudioRecorderManager
) {
    val showProgress = isPlaying || isPaused
    val playbackProgress by if (showProgress) {
        produceState(initialValue = 0f) {
            while (true) {
                val pos = audioRecorderManager.getPlaybackPosition().toFloat()
                val dur = audioRecorderManager.getPlaybackDuration().toFloat()
                value = if (dur > 0) pos / dur else 0f
                delay(100)
            }
        }
    } else {
        produceState(initialValue = 0f) { value = 0f }
    }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.clickable(onClick = onClick)
    ) {
        Icon(
            imageVector = Icons.AutoMirrored.Filled.VolumeUp,
            contentDescription = "播放音频",
            modifier = Modifier
                .size(20.dp)
                .padding(end = 4.dp),
            tint = if (showProgress) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = "${item.userName}发送了一段音频。",
            fontSize = 13.sp,
            color = if (showProgress) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
    if (showProgress) {
        LinearProgressIndicator(
            progress = { playbackProgress },
            modifier = Modifier
                .fillMaxWidth()
                .height(3.dp)
                .padding(top = 4.dp),
            color = MaterialTheme.colorScheme.primary,
            trackColor = MaterialTheme.colorScheme.surfaceVariant
        )
    }
}