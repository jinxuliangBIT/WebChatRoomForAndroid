package com.jinxuliang.webchatroom.ui.recording

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jinxuliang.webchatroom.audio.AudioRecorderManager
import com.jinxuliang.webchatroom.audio.RecordingResult
import kotlinx.coroutines.delay

/**
 * 录音结果对话框：显示录音文件信息（文件名、大小、时长），提供试听/发送/放弃等操作按钮。
 * “试听”按钮可播放录音，播放完毕不关闭对话框；其余三个按钮关闭对话框。
 */
@Composable
fun RecordingResultDialog(
    result: RecordingResult,
    audioRecorderManager: AudioRecorderManager,
    onDismiss: () -> Unit,
    onSendAudio: () -> Unit
) {
    val context = LocalContext.current
    var isPlaying by remember { mutableStateOf(false) }

    // 播放进度（0f ~ 1f）
    val playbackProgress by if (isPlaying) {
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

    val fileSizeBytes = result.file.length()
    val fileSizeText = when {
        fileSizeBytes < 1024 -> "$fileSizeBytes B"
        fileSizeBytes < 1024 * 1024 -> "${fileSizeBytes / 1024} KB"
        else -> "${String.format("%.1f", fileSizeBytes / (1024.0 * 1024.0))} MB"
    }
    val totalSeconds = result.durationMs / 1000
    val durationText = "%02d:%02d".format(totalSeconds / 60, totalSeconds % 60)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("录音完成") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row {
                    Text("文件名：", fontWeight = FontWeight.Bold)
                    Text(result.file.name)
                }
                Row {
                    Text("大 小：", fontWeight = FontWeight.Bold)
                    Text(fileSizeText)
                }
                Row {
                    Text("时 长：", fontWeight = FontWeight.Bold)
                    Text(durationText)
                }
            }
        },
        confirmButton = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                // 播放进度条
                if (isPlaying) {
                    LinearProgressIndicator(
                        progress = { playbackProgress },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(3.dp),
                        color = MaterialTheme.colorScheme.primary,
                        trackColor = MaterialTheme.colorScheme.surfaceVariant
                    )
                }
                OutlinedButton(
                    onClick = {
                        if (isPlaying) {
                            audioRecorderManager.stopPlayback()
                            isPlaying = false
                        } else {
                            isPlaying = audioRecorderManager.play(result.file.absolutePath) {
                                isPlaying = false
                            }
                            if (!isPlaying) {
                                Toast.makeText(context, "试听失败，录音文件可能已损坏", Toast.LENGTH_SHORT).show()
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                ) { Text(if (isPlaying) "停止播放" else "试听") }
                OutlinedButton(
                    onClick = onSendAudio,
                    modifier = Modifier.fillMaxWidth()
                ) { Text("立即发送") }
                OutlinedButton(
                    onClick = onDismiss,
                    modifier = Modifier.fillMaxWidth()
                ) { Text("稍后发送") }
                OutlinedButton(
                    onClick = {
                        audioRecorderManager.deleteRecording(result.file.absolutePath)
                        onDismiss()
                    },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("放弃") }
            }
        },
        dismissButton = { }
    )
}