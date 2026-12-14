package com.jinxuliang.webchatroom.ui.chat

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.BitmapFactory
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jinxuliang.webchatroom.audio.AudioRecorderManager
import com.jinxuliang.webchatroom.signalr.ChatItem
import com.jinxuliang.webchatroom.ui.common.MarkdownText

/**
 * 消息列表：系统消息、文本/图片/音频气泡、AI 等待动画与流式响应。
 * 占据 Column 的剩余空间，滚动状态由调用方持有（自动贴底逻辑在调用方）。
 */
@Composable
fun ColumnScope.MessageList(
    chatItems: List<ChatItem>,
    aiWaiting: Boolean,
    aiStreamResponse: String,
    listState: LazyListState,
    playingAudioPath: String?,
    isAudioPaused: Boolean,
    audioRecorderManager: AudioRecorderManager,
    onToggleAudio: (ChatItem.Audio) -> Unit,
    onViewImage: (ByteArray) -> Unit
) {
    val context = LocalContext.current

    LazyColumn(
        state = listState,
        modifier = Modifier
            .weight(1f)
            .fillMaxWidth(),
        contentPadding = PaddingValues(top = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        items(chatItems, key = { it.id }) { item ->
            // 系统消息居中显示，使用不同样式
            if (item is ChatItem.System) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.Center
                ) {
                    Text(
                        text = item.message,
                        fontSize = 12.sp,
                        color = Color.Gray,
                        modifier = Modifier
                            .background(
                                Color(0xFFF0F0F0),
                                RoundedCornerShape(4.dp)
                            )
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            } else {
                // 普通消息（文本、图片、音频）
                // 归属看入列时定格的 isMine，不拿 userName 跟当前用户名现比：
                // 那样一改名，此前发出的历史气泡会整排翻到对面、署名退回旧名
                val isMe = item.isMine
                // AI 回答算自己这一侧（否则流式块在右、落列后翻左），但它不是"我"说的：
                // 署名保留 AI、不戴头像，跟流式块那半截长得一样
                val isAiAnswer = item is ChatItem.Text && item.isAiAnswer
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp),
                    horizontalArrangement = if (isMe) Arrangement.End else Arrangement.Start
                ) {
                    // 头像始终摆在气泡外侧：别人的在左，自己的在右
                    if (!isMe) {
                        MessageAvatar(modifier = Modifier.padding(end = 8.dp))
                    }
                    Column(
                        horizontalAlignment = if (isMe) Alignment.End else Alignment.Start,
                        modifier = Modifier.widthIn(max = 280.dp)
                    ) {
                        Text(
                            text = if (isMe && !isAiAnswer) "我" else when (item) {
                                is ChatItem.Text -> item.userName
                                is ChatItem.Image -> item.userName
                                is ChatItem.Audio -> item.userName
                            },
                            fontSize = 12.sp,
                            color = if (isAiAnswer) Color(0xFF7C4DFF) else Color.Gray
                        )
                        when (item) {
                            is ChatItem.Text -> {
                                if (item.isAiAnswer) {
                                    // 复制的是 Markdown 原文：表格、加粗渲染后在剪贴板里没有对应形态，原文贴到别处还读得懂
                                    MarkdownText(
                                        markdown = item.message,
                                        modifier = Modifier.copyOnDoubleTap(context, item.message)
                                    )
                                } else {
                                    Text(
                                        text = item.message,
                                        fontSize = 16.sp,
                                        modifier = Modifier.copyOnDoubleTap(context, item.message)
                                    )
                                }
                            }
                            is ChatItem.Image -> {
                                ChatImage(
                                    imageData = item.imageData,
                                    onClick = { onViewImage(item.imageData) }
                                )
                            }
                            is ChatItem.Audio -> {
                                val isThisPlaying = playingAudioPath == item.getOrSaveTempFile(context)
                                val isThisPaused = isThisPlaying && isAudioPaused
                                ChatAudioMessage(
                                    item = item,
                                    isPlaying = isThisPlaying && !isThisPaused,
                                    isPaused = isThisPaused,
                                    onClick = { onToggleAudio(item) },
                                    audioRecorderManager = audioRecorderManager
                                )
                            }
                            is ChatItem.System -> {} // 系统消息已在外层处理
                        }
                    }
                    if (isMe && !isAiAnswer) {
                        MessageAvatar(modifier = Modifier.padding(start = 8.dp))
                    }
                }
            }
        }

        // 下面两块也得给稳定 key：不写 key 的项按下标生成占位 key，新消息一到就整体后移，
        // 它们会被当成换了项、状态重建（加载动画从头转、流式文本重排一次）
        // AI 等待动画
        if (aiWaiting) {
            item(key = "ai_waiting") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp),
                    horizontalArrangement = Arrangement.End
                ) {
                    Column(
                        horizontalAlignment = Alignment.End,
                        modifier = Modifier.widthIn(max = 280.dp)
                    ) {
                        Text(ChatItem.AI_USER_NAME, fontSize = 12.sp, color = Color(0xFF7C4DFF))
                        CircularProgressIndicator(
                            modifier = Modifier
                                .padding(top = 4.dp)
                                .size(14.dp),
                            strokeWidth = 1.5.dp
                        )
                    }
                }
            }
        }

        // AI 流式响应（靠右显示；回答落列后是 isMine = true 的 AI 文本气泡，仍在右侧）
        if (aiStreamResponse.isNotEmpty()) {
            item(key = "ai_stream_response") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp),
                    horizontalArrangement = Arrangement.End
                ) {
                    Column(
                        horizontalAlignment = Alignment.End,
                        modifier = Modifier.widthIn(max = 280.dp)
                    ) {
                        Text(ChatItem.AI_USER_NAME, fontSize = 12.sp, color = Color(0xFF7C4DFF))
                        MarkdownText(aiStreamResponse)
                    }
                }
            }
        }
    }
}

/**
 * 双击复制：把这条消息的原文写进系统剪贴板，并用 Toast 确认。
 * pointerInput 以文本为 key，回调里闭包住的始终是这条消息自己的内容。
 */
private fun Modifier.copyOnDoubleTap(context: Context, message: String): Modifier =
    pointerInput(message) {
        detectTapGestures(onDoubleTap = {
            context.getSystemService(ClipboardManager::class.java)
                ?.setPrimaryClip(ClipData.newPlainText("chat_message", message))
            Toast.makeText(context, "已复制到剪贴板", Toast.LENGTH_SHORT).show()
        })
    }

/**
 * 消息头像：所有用户共用的占位图标。
 * 收到的消息摆在左边、自己发出的摆在右边，由调用方决定它在 Row 里的前后位置。
 */
@Composable
private fun MessageAvatar(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .size(40.dp)
            .clip(CircleShape)
            .background(Color(0xFFE0E0E0)),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = Icons.Filled.Person,
            contentDescription = null,
            tint = Color(0xFF9E9E9E),
            modifier = Modifier.size(26.dp)
        )
    }
}

/**
 * 聊天图片缩略图组件：将 ByteArray 解码为 Bitmap 并以缩略图形式显示。
 * 点击可触发全屏查看。
 */
@Composable
private fun ChatImage(imageData: ByteArray, onClick: () -> Unit = {}) {
    val bitmap = remember(imageData) {
        // 先解码边界获取原始尺寸
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(imageData, 0, imageData.size, opts)
        // 计算采样率，缩略图最大 300px
        val maxDim = 300
        var sampleSize = 1
        while (opts.outWidth / sampleSize > maxDim || opts.outHeight / sampleSize > maxDim) {
            sampleSize *= 2
        }
        val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
        BitmapFactory.decodeByteArray(imageData, 0, imageData.size, decodeOpts)
    }
    if (bitmap != null) {
        val displayWidth = minOf(bitmap.width, 150).dp
        val aspectRatio = bitmap.height.toFloat() / bitmap.width.toFloat()
        val displayHeight = (displayWidth.value * aspectRatio).dp
        Image(
            bitmap = bitmap.asImageBitmap(),
            contentDescription = "图片消息",
            modifier = Modifier
                .size(displayWidth, displayHeight)
                .clip(RoundedCornerShape(8.dp))
                .clickable(onClick = onClick),
            contentScale = ContentScale.Crop
        )
    } else {
        Text("[图片加载失败]", color = Color.Gray, fontSize = 14.sp)
    }
}