package com.jinxuliang.webchatroom.audio

import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.jinxuliang.webchatroom.ui.theme.WebChatRoomTheme
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.delay
import javax.inject.Inject

/**
 * 音频文件管理界面：展示本 App 录制的所有音频文件列表。
 */
@AndroidEntryPoint
class AudioFileManagementActivity : ComponentActivity() {
    @Inject
    lateinit var audioRecorderManager: AudioRecorderManager

    override fun onDestroy() {
        super.onDestroy()
        audioRecorderManager.stopPlayback()
    }

    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val userName = intent.getStringExtra("userName") ?: ""
        val isConnected = intent.getBooleanExtra("isConnected", false)
        setContent {
            WebChatRoomTheme {
                val viewModel: AudioFileManagementViewModel = hiltViewModel()
                val uiState by viewModel.uiState.collectAsState()

                Scaffold(
                    modifier = Modifier.fillMaxSize(),
                    topBar = {
                        TopAppBar(
                            title = { Text("音频文件管理") },
                            navigationIcon = {
                                IconButton(onClick = { finish() }) {
                                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                                }
                            }
                        )
                    }
                ) { innerPadding ->
                    AudioFileList(
                        recordings = uiState.recordings,
                        isLoading = uiState.isLoading,
                        playingFilePath = uiState.playingFilePath,
                        isPaused = uiState.isPaused,
                        showClearAllDialog = uiState.showClearAllDialog,
                        onTogglePlayback = { filePath ->
                            if (!viewModel.togglePlayback(filePath)) {
                                Toast.makeText(
                                    this@AudioFileManagementActivity,
                                    "文件已损坏或不可用，播放失败",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        },
                        onDelete = { filePath -> viewModel.deleteRecording(filePath) },
                        onSend = { filePath ->
                            if (!isConnected) {
                                Toast.makeText(
                                    this@AudioFileManagementActivity,
                                    "未连接聊天室，无法收发消息",
                                    Toast.LENGTH_SHORT
                                ).show()
                                return@AudioFileList
                            }
                            
                            viewModel.sendAudio(filePath, userName, isConnected) { message ->
                                Toast.makeText(
                                    this@AudioFileManagementActivity,
                                    message,
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        },
                        onClearAll = { viewModel.clearAllRecordings() },
                        onShowClearAllDialog = { viewModel.showClearAllDialog() },
                        onDismissClearAllDialog = { viewModel.dismissClearAllDialog() },
                        getPlaybackPosition = { viewModel.getPlaybackPosition() },
                        getPlaybackDuration = { viewModel.getPlaybackDuration() },
                        modifier = Modifier.padding(innerPadding)
                    )
                }
            }
        }
    }
}

/**
 * 音频文件列表：展示录音文件，空状态时显示提示文字。
 */
@Composable
fun AudioFileList(
    recordings: List<RecordingItem>,
    isLoading: Boolean,
    playingFilePath: String?,
    isPaused: Boolean,
    showClearAllDialog: Boolean,
    onTogglePlayback: (String) -> Unit,
    onDelete: (String) -> Unit,
    onSend: (String) -> Unit,
    onClearAll: () -> Unit,
    onShowClearAllDialog: () -> Unit,
    onDismissClearAllDialog: () -> Unit,
    getPlaybackPosition: () -> Int,
    getPlaybackDuration: () -> Int,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier.fillMaxSize()) {
        if (!isLoading && recordings.isEmpty()) {
            // 空状态提示
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Icon(
                    imageVector = Icons.Filled.MusicNote,
                    contentDescription = null,
                    modifier = Modifier.size(64.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                )
                Spacer(modifier = Modifier.height(16.dp))
                Text(
                    text = "暂无录音文件",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            // “全部清空”按钮
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.End
            ) {
                OutlinedButton(onClick = onShowClearAllDialog) {
                    Text("全部清空")
                }
            }

            LazyColumn(modifier = Modifier.fillMaxSize()) {
                // key 用绝对路径：一个文件一条目，天然唯一。
                // 原来取 lastModified 当 id，同毫秒落盘的两个文件必然撞 key，LazyList 直接抛异常。
                items(recordings, key = { it.filePath }) { item ->
                    val isThisPlaying = playingFilePath == item.filePath
                    val isThisPaused = isThisPlaying && isPaused
                    AudioFileListItem(
                        item = item,
                        isPlaying = isThisPlaying && !isThisPaused,
                        isPaused = isThisPaused,
                        onClick = { onTogglePlayback(item.filePath) },
                        onDelete = { onDelete(item.filePath) },
                        onSend = { onSend(item.filePath) },
                        getPlaybackPosition = getPlaybackPosition,
                        getPlaybackDuration = getPlaybackDuration
                    )
                    HorizontalDivider(
                        modifier = Modifier.padding(horizontal = 16.dp),
                        color = MaterialTheme.colorScheme.outlineVariant
                    )
                }
            }
        }

        // “全部清空”确认对话框
        if (showClearAllDialog) {
            AlertDialog(
                onDismissRequest = onDismissClearAllDialog,
                title = { Text("全部清空") },
                text = { Text("真的全部删除所有历史音频文件？删除之后，无法恢复。") },
                confirmButton = {
                    TextButton(onClick = onClearAll) {
                        Text("确定", color = MaterialTheme.colorScheme.error)
                    }
                },
                dismissButton = {
                    TextButton(onClick = onDismissClearAllDialog) { Text("取消") }
                }
            )
        }
    }
}

/**
 * 单个音频文件列表项：显示文件名、时长、文件大小，支持点击播放/暂停/恢复，
 * 正在播放时显示进度条。
 */
@Composable
fun AudioFileListItem(
    item: RecordingItem,
    isPlaying: Boolean,
    isPaused: Boolean,
    onClick: () -> Unit,
    onDelete: () -> Unit,
    onSend: () -> Unit,
    getPlaybackPosition: () -> Int,
    getPlaybackDuration: () -> Int,
    modifier: Modifier = Modifier
) {
    // 播放或暂停时轮询播放进度
    val showProgress = isPlaying || isPaused
    val playbackProgress by if (showProgress) {
        produceState(initialValue = 0f) {
            while (true) {
                val pos = getPlaybackPosition().toFloat()
                val dur = getPlaybackDuration().toFloat()
                value = if (dur > 0) pos / dur else 0f
                delay(100)
            }
        }
    } else {
        produceState(initialValue = 0f) { value = 0f }
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // 左侧：播放/暂停图标
        Icon(
            imageVector = when {
                isPlaying -> Icons.Filled.Pause
                else -> Icons.Filled.PlayArrow
            },
            contentDescription = when {
                isPlaying -> "暂停"
                isPaused -> "继续"
                else -> "播放"
            },
            modifier = Modifier.size(32.dp),
            tint = MaterialTheme.colorScheme.primary
        )

        Spacer(modifier = Modifier.width(12.dp))

        // 中间：文件名 + 时长/大小 + 进度条
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = item.fileName,
                style = MaterialTheme.typography.bodyLarge,
                color = if (showProgress) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurface
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = "${formatDuration(item.durationMs)}  ·  ${formatFileSize(item.fileSizeBytes)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (showProgress) {
                Spacer(modifier = Modifier.height(4.dp))
                LinearProgressIndicator(
                    progress = { playbackProgress },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(3.dp),
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.surfaceVariant
                )
            }
        }

        // 右侧：发送图标 + 删除图标
        Spacer(modifier = Modifier.width(8.dp))
        IconButton(onClick = onSend) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.Send,
                contentDescription = "发送",
                modifier = Modifier.size(28.dp),
                tint = MaterialTheme.colorScheme.primary
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Icon(
            imageVector = Icons.Filled.Delete,
            contentDescription = "删除",
            modifier = Modifier
                .size(28.dp)
                .clickable(onClick = onDelete),
            tint = MaterialTheme.colorScheme.error
        )
    }
}

/** 将毫秒时长格式化为 mm:ss 形式。 */
fun formatDuration(durationMs: Long): String {
    val totalSeconds = durationMs / 1000
    val minutes = totalSeconds / 60
    val seconds = totalSeconds % 60
    return "%02d:%02d".format(minutes, seconds)
}

/** 将字节数格式化为人类可读的文件大小。 */
fun formatFileSize(bytes: Long): String {
    return when {
        bytes < 1024 -> "$bytes B"
        bytes < 1024 * 1024 -> "%.1f KB".format(bytes / 1024.0)
        else -> "%.1f MB".format(bytes / (1024.0 * 1024.0))
    }
}
