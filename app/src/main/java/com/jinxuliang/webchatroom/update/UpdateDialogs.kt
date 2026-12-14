package com.jinxuliang.webchatroom.update

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 更新对话框：显示新版本信息和更新内容，用户可选择立即更新或关闭。
 */
@Composable
fun UpdateDialog(
    versionName: String,
    releaseNotes: String?,
    onDismiss: () -> Unit,
    onUpdate: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("发现新版本") },
        text = {
            Column {
                Text("新版本: $versionName")
                if (!releaseNotes.isNullOrEmpty()) {
                    Text("更新内容:")
                    Text(releaseNotes)
                }
            }
        },
        confirmButton = {
            Button(onClick = onUpdate) {
                Text("立即更新")
            }
        },
        dismissButton = {
            Button(onClick = onDismiss) {
                Text("关闭")
            }
        }
    )
}

/**
 * 下载进度对话框：不可关闭，显示百分比与进度条。
 */
@Composable
fun DownloadProgressDialog(progress: Int) {
    AlertDialog(
        onDismissRequest = { },
        title = { Text("正在下载") },
        text = {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("$progress%", fontSize = 24.sp)
                LinearProgressIndicator(
                    progress = { progress / 100f },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 12.dp),
                )
            }
        },
        confirmButton = { }
    )
}

/**
 * 关于对话框：显示开发者信息、版本号，以及检查更新按钮。
 * 点击右上角“×”或对话框外区域关闭。
 * 点击“检查更新”按钮后，按钮旁显示加载动画，等待服务端响应后关闭对话框。
 */
@Composable
fun AboutDialog(
    versionName: String,
    isChecking: Boolean,
    onCheckUpdate: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("关于")
                TextButton(onClick = onDismiss) {
                    Text("×", fontSize = 20.sp, color = Color.Gray)
                }
            }
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.Start,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "开发者：金旭亮",
                    fontSize = 14.sp,
                    color = Color(0xFF555555)
                )
                Text(
                    text = "版 本 ：$versionName",
                    fontSize = 14.sp,
                    color = Color(0xFF555555)
                )

                Spacer(modifier = Modifier.height(8.dp))



                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Button(
                        onClick = onCheckUpdate,
                        modifier = Modifier.weight(1f),
                        enabled = !isChecking
                    ) {
                        Text("检查更新")
                    }
                    if (isChecking) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(24.dp),
                            strokeWidth = 2.dp
                        )
                    }
                }
            }
        },
        confirmButton = { }
    )
}