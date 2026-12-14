package com.jinxuliang.webchatroom.ui.chat

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.core.content.FileProvider
import com.jinxuliang.webchatroom.audio.AudioRecorderManager
import com.jinxuliang.webchatroom.audio.RecordingResult
import com.jinxuliang.webchatroom.signalr.ChatItem
import com.jinxuliang.webchatroom.ui.image.saveToGallery
import com.jinxuliang.webchatroom.ui.recording.RecordingOverlay
import com.jinxuliang.webchatroom.ui.recording.RecordingResultDialog
import kotlinx.coroutines.flow.distinctUntilChanged

/**
 * 聊天室 Tab 页面：上部消息列表 + 下部输入栏。
 *
 * 自己的消息靠右对齐，显示“我”；其他用户消息靠左对齐。
 * AI 响应靠右显示，等待时显示加载动画。
 */
@Composable
fun ChatRoomTab(
    chatItems: List<ChatItem>,
    canSendImage: Boolean,
    aiWaiting: Boolean,
    aiStreamResponse: String,
    audioRecorderManager: AudioRecorderManager,
    onSend: (String) -> Unit,
    onAskAI: () -> Unit,
    onSendImage: (Uri) -> Unit,
    onSendAudio: (RecordingResult) -> Unit,
    onLaunchExternalIntent: () -> Unit = {},
    onViewImage: (ByteArray) -> Unit = {},
    modifier: Modifier = Modifier
) {
    var showMorePanel by remember { mutableStateOf(false) }
    var isRecording by remember { mutableStateOf(false) }
    var recordingResult by remember { mutableStateOf<RecordingResult?>(null) }

    val context = LocalContext.current

    // 音频播放状态
    var playingAudioPath by remember { mutableStateOf<String?>(null) }
    var isAudioPaused by remember { mutableStateOf(false) }

    fun toggleAudioPlayback(item: ChatItem.Audio) {
        val filePath = item.getOrSaveTempFile(context)
        if (filePath == null) return
        if (playingAudioPath == filePath) {
            if (isAudioPaused) {
                audioRecorderManager.resumePlayback()
                isAudioPaused = false
            } else {
                audioRecorderManager.pausePlayback()
                isAudioPaused = true
            }
        } else {
            val started = audioRecorderManager.play(filePath) {
                playingAudioPath = null
                isAudioPaused = false
            }
            playingAudioPath = if (started) filePath else null
            isAudioPaused = false
            if (!started) {
                Toast.makeText(context, "该条语音已损坏或不可用，播放失败", Toast.LENGTH_SHORT).show()
            }
        }
    }

    val listState = rememberLazyListState()

    // 相册图片选择器
    val galleryLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        if (uri != null) {
            onSendImage(uri)
        }
        showMorePanel = false
    }

    // 相机拍照启动器：拍照由外部相机应用完成，本应用不需要 CAMERA 权限
    var cameraUri by remember { mutableStateOf<Uri?>(null) }
    val cameraLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.TakePicture()
    ) { success ->
        if (success && cameraUri != null) {
            // 将照片保存到系统相册
            val savedUri = saveToGallery(context, cameraUri!!)
            if (savedUri != null) {
                onSendImage(savedUri)
                Toast.makeText(context, "照片已保存到相册", Toast.LENGTH_SHORT).show()
            } else {
                // 保存失败，使用临时文件发送
                onSendImage(cameraUri!!)
            }
        }
        cameraUri = null
        showMorePanel = false
    }

    // 返回键关闭更多面板
    BackHandler(enabled = showMorePanel) {
        showMorePanel = false
    }

    // 自动滚动到底部相关：判定"贴底"的容差，以及是否跟随最新内容
    val bottomTolerancePx = with(LocalDensity.current) { BottomToleranceDp.roundToPx() }

    // 是否跟随最新内容贴底。用户上翻看历史就关掉，他自己滑回底部再打开
    var followsLatest by remember { mutableStateOf(true) }

    // 用"视口在内容里的锚点"（首个可见项下标 + 它在视口内的偏移）来分辨谁在滚动：
    // 末项内容变高（流式回答逐字增长）不动这个锚点，自动滚动只会让它往前走，
    // 锚点后退才是用户真的往上翻了
    LaunchedEffect(listState) {
        var anchor = listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset
        snapshotFlow {
            listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset
        }.distinctUntilChanged().collect { current ->
            val scrolledBackward = current.first < anchor.first ||
                (current.first == anchor.first && current.second < anchor.second)
            anchor = current
            val overflow = listState.bottomOverflowPx()
            followsLatest = when {
                // 贴底优先认：清空列表后各项全可见、溢出为 0，
                // 若不先判这一条，下标从几十退回 0 会被误当成用户上翻，之后新消息就再也不跟了
                overflow <= bottomTolerancePx -> true
                scrolledBackward -> false
                else -> followsLatest
            }
        }
    }

    LaunchedEffect(chatItems.size, aiWaiting, aiStreamResponse) {
        // 自己刚发出去的那条（含 AI 回答）例外，它是要立刻看到的
        if (!followsLatest && chatItems.lastOrNull()?.isMine != true) return@LaunchedEffect
        listState.scrollToRealBottom()
    }

    Box(modifier = modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.fillMaxWidth()
        ) {
            // 消息列表（占据剩余空间）
            MessageList(
                chatItems = chatItems,
                aiWaiting = aiWaiting,
                aiStreamResponse = aiStreamResponse,
                listState = listState,
                playingAudioPath = playingAudioPath,
                isAudioPaused = isAudioPaused,
                audioRecorderManager = audioRecorderManager,
                onToggleAudio = { toggleAudioPlayback(it) },
                onViewImage = onViewImage
            )

            // 底部输入栏（仿微信交互：左侧问AI，右侧图片+发送/加号）
            ChatInputBar(
                showMorePanel = showMorePanel,
                onShowMorePanelChange = { showMorePanel = it },
                isRecording = isRecording,
                onIsRecordingChange = { isRecording = it },
                onRecordingResult = { recordingResult = it },
                audioRecorderManager = audioRecorderManager,
                onSend = onSend
            )

            // 仿微信"+"号弹出面板
            if (showMorePanel) {
                MoreActionPanel(
                    onAskAI = onAskAI,
                    isImageEnabled = canSendImage,
                    onAlbum = {
                        onLaunchExternalIntent()
                        galleryLauncher.launch("image/*")
                    },
                    onCamera = {
                        // 创建临时文件用于存储拍照结果
                        val photoFile = java.io.File(
                            context.cacheDir,
                            "photo_${System.currentTimeMillis()}.jpg"
                        )
                        cameraUri = FileProvider.getUriForFile(
                            context,
                            "${context.packageName}.fileprovider",
                            photoFile
                        )
                        onLaunchExternalIntent()
                        cameraLauncher.launch(cameraUri!!)
                    }
                )
            }
        }

        // 正在录音遮罩对话框（浮在 Box 层，不影响 Column 布局）
        if (isRecording) {
            RecordingOverlay(audioRecorderManager = audioRecorderManager)
        }
    }

    // 录音结果对话框
    val result = recordingResult
    if (result != null) {
        RecordingResultDialog(
            result = result,
            audioRecorderManager = audioRecorderManager,
            onDismiss = {
                audioRecorderManager.stopPlayback()
                recordingResult = null
            },
            onSendAudio = {
                audioRecorderManager.stopPlayback()
                onSendAudio(result)
                recordingResult = null
            }
        )
    }
}