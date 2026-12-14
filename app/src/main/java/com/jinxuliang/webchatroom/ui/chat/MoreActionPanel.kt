package com.jinxuliang.webchatroom.ui.chat

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.SmartToy
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 仿微信"+"号弹出面板：4列网格布局，每个选项包含图标和文字标签。
 * 各功能入口暂为占位，后续按需实现。
 */
@Composable
fun MoreActionPanel(
    onAskAI: () -> Unit,
    isImageEnabled: Boolean,
    onAlbum: () -> Unit,
    onCamera: () -> Unit
) {
    val context = LocalContext.current
    // 图片入口不给用要说出来：静默吞掉点击，看着像面板卡住，不像"没连上"
    val notifyImageBlocked: () -> Unit = {
        Toast.makeText(context, "尚未连接聊天室，图片未发送", Toast.LENGTH_SHORT).show()
    }
    val panelItems = listOf(
        Icons.Filled.Image to "相册",
        Icons.Filled.PhotoCamera to "拍摄",
        Icons.Filled.SmartToy to "问AI"
    )
    val columns = 4
    val rows = (panelItems.size + columns - 1) / columns

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp)
    ) {
        repeat(rows) { row ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                repeat(columns) { col ->
                    val index = row * columns + col
                    if (index < panelItems.size) {
                        val (icon, label) = panelItems[index]
                        val isAskAI = label == "问AI"
                        val isAlbum = label == "相册"
                        val isCamera = label == "拍摄"
                        val isImageEntry = isAlbum || isCamera
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .padding(vertical = 8.dp)
                                .alpha(if (isImageEntry && !isImageEnabled) 0.4f else 1f)
                                .clickable(enabled = isAskAI || isAlbum || isCamera) {
                                    when (label) {
                                        "问AI" -> onAskAI()
                                        "相册" -> if (isImageEnabled) onAlbum() else notifyImageBlocked()
                                        "拍摄" -> if (isImageEnabled) onCamera() else notifyImageBlocked()
                                    }
                                },
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(56.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(Color(0xFFF5F5F5)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = icon,
                                    contentDescription = label,
                                    modifier = Modifier.size(28.dp),
                                    tint = if (isAskAI) Color(0xFF7C4DFF) else Color(0xFF333333)
                                )
                            }
                            Text(
                                text = label,
                                fontSize = 12.sp,
                                color = Color(0xFF666666),
                                modifier = Modifier.padding(top = 6.dp)
                            )
                        }
                    } else {
                        Modifier.weight(1f)
                    }
                }
            }
        }
    }
}