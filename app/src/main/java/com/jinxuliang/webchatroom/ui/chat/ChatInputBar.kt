package com.jinxuliang.webchatroom.ui.chat

import android.Manifest
import android.content.pm.PackageManager
import android.view.MotionEvent
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AddCircle
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInteropFilter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.jinxuliang.webchatroom.audio.AudioRecorderManager
import com.jinxuliang.webchatroom.audio.RecordingResult
import kotlinx.coroutines.launch

/**
 * 底部输入栏（仿微信交互）：语音/键盘切换、按住说话、文本输入、发送/加号按钮。
 * 面板开合与录音中状态由调用方持有（遮罩、面板在调用方渲染），结果经回调交回。
 */
@Composable
fun ChatInputBar(
    showMorePanel: Boolean,
    onShowMorePanelChange: (Boolean) -> Unit,
    isRecording: Boolean,
    onIsRecordingChange: (Boolean) -> Unit,
    onRecordingResult: (RecordingResult?) -> Unit,
    audioRecorderManager: AudioRecorderManager,
    onSend: (String) -> Unit
) {
    var inputText by remember { mutableStateOf("") }
    var isVoiceMode by remember { mutableStateOf(false) }

    val focusManager = LocalFocusManager.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    // 录音权限状态
    var hasRecordPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        )
    }
    val recordPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasRecordPermission = granted
        if (!granted) {
            Toast.makeText(context, "录音权限被拒绝，无法使用语音功能", Toast.LENGTH_SHORT).show()
        }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 4.dp)
            .imePadding(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        // 语音/键盘切换按钮
        IconButton(onClick = {
            isVoiceMode = !isVoiceMode
            if (isVoiceMode) {
                // 切换到语音模式：收起键盘、关闭面板
                focusManager.clearFocus()
                onShowMorePanelChange(false)
            }
        }) {
            Icon(
                imageVector = if (isVoiceMode) Icons.Filled.Keyboard else Icons.Filled.GraphicEq,
                contentDescription = if (isVoiceMode) "键盘" else "语音消息"
            )
        }
        if (isVoiceMode) {
            // 语音模式：显示"按住 说话"按钮
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(44.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(
                        if (isRecording) Color(0xFFE0E0E0) else Color(0xFFF5F5F5)
                    )
                    .pointerInteropFilter {
                        when (it.action) {
                            MotionEvent.ACTION_DOWN -> {
                                if (hasRecordPermission) {
                                    // 这个标志只在真的开录成功时才动。多指同按的第二下、
                                    // 上一段还在收尾时的按键都会被管理器拒掉，拒掉时若把标志清掉，
                                    // 松手就不会去取结果——那段还在录的音频反而丢了。
                                    if (!isRecording) {
                                        val startedFile = audioRecorderManager.startRecording()
                                        if (startedFile == null) {
                                            Toast.makeText(context, "未能开始录音，上一段还在收尾或麦克风不可用", Toast.LENGTH_SHORT).show()
                                        }
                                        onIsRecordingChange(startedFile != null)
                                    }
                                } else {
                                    recordPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                }
                                true
                            }
                            MotionEvent.ACTION_UP -> {
                                if (isRecording) {
                                    // 收尾是阻塞等待，交给协程在后台跑，松手不再冻住界面
                                    scope.launch {
                                        onRecordingResult(audioRecorderManager.stopRecording())
                                    }
                                }
                                onIsRecordingChange(false)
                                true
                            }
                            MotionEvent.ACTION_CANCEL -> {
                                if (isRecording) {
                                    scope.launch {
                                        audioRecorderManager.stopRecording()
                                    }
                                }
                                onIsRecordingChange(false)
                                true
                            }
                            else -> false
                        }
                    },
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = if (isRecording) "松开结束" else "按住 说话",
                    fontSize = 16.sp,
                    color = Color(0xFF333333)
                )
            }
        } else {
            // 文本模式：显示输入框
            OutlinedTextField(
                value = inputText,
                onValueChange = { inputText = it },
                modifier = Modifier
                    .weight(1f)
                    .onFocusChanged { focusState ->
                        // 当文本框获得焦点时隐藏面板，正常输入文本
                        if (focusState.isFocused && showMorePanel) {
                            onShowMorePanelChange(false)
                        }
                    },
                placeholder = { Text("输入消息...") },
                singleLine = true
            )
        }
        // 加号/发送按钮：输入框为空时显示"+"（点击切换面板），有内容时显示纸飞机
        IconButton(
            onClick = {
                if (inputText.isNotBlank()) {
                    onSend(inputText)
                    inputText = ""
                    focusManager.clearFocus()
                } else {
                    onShowMorePanelChange(!showMorePanel)
                    // 清除焦点以隐藏键盘，让面板正常显示
                    focusManager.clearFocus()
                }
            }
        ) {
            if (inputText.isNotBlank()) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.Send,
                    contentDescription = "发送"
                )
            } else {
                Icon(
                    imageVector = Icons.Filled.AddCircle,
                    contentDescription = "更多"
                )
            }
        }
    }
}