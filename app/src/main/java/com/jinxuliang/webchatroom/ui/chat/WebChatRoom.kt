package com.jinxuliang.webchatroom.ui.chat

import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.jinxuliang.webchatroom.MainViewModel
import com.jinxuliang.webchatroom.audio.AudioFileManagementActivity
import com.jinxuliang.webchatroom.audio.AudioRecorderManager
import com.jinxuliang.webchatroom.ui.image.ImageViewer
import com.jinxuliang.webchatroom.update.AboutDialog
import com.jinxuliang.webchatroom.update.DownloadProgressDialog
import com.jinxuliang.webchatroom.update.UpdateDialog
import com.jinxuliang.webchatroom.update.UpdateViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WebChatRoom(
    modifier: Modifier = Modifier,
    viewModel: MainViewModel = hiltViewModel(),
    updateViewModel: UpdateViewModel = hiltViewModel(),
    audioRecorderManager: AudioRecorderManager,
    onDownloadAndInstall: (String, (Int) -> Unit) -> Unit
) {
    val uiState by viewModel.uiState.collectAsState()
    val updateState by updateViewModel.uiState.collectAsState()
    val context = LocalContext.current
    var showOverflowMenu by remember { mutableStateOf(false) }
    var viewingImage by remember { mutableStateOf<ByteArray?>(null) }

    // App 启动时自动连接服务端
    LaunchedEffect(Unit) {
        viewModel.toggleConnection()
    }

    // 消息没发出去的那句提示：气泡不入列，用户能看到的就只有这一句
    LaunchedEffect(Unit) {
        viewModel.sendNotices.collect { notice ->
            Toast.makeText(context, notice, Toast.LENGTH_LONG).show()
        }
    }

    // 检查更新结果的一次性提示
    LaunchedEffect(Unit) {
        updateViewModel.updateNotices.collect { notice ->
            Toast.makeText(context, notice, Toast.LENGTH_SHORT).show()
        }
    }

    // Activity 可见性转发给 ViewModel。观察者在 splash 结束、VM 创建后才注册，
    // 与原先 onStart/onStop 的生效时机一致；注册时补发的 ON_START 对新建 VM 是空操作
    // （此刻 pendingReconnect 必为 false），不会多触发一次重连。
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(viewModel, lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> viewModel.onAppStart()
                Lifecycle.Event.ON_STOP -> viewModel.onAppStop()
                else -> {}
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // 键盘可见性：弹出时折叠上方内容，腾出空间给输入框

    Column(
        modifier = modifier
            .fillMaxSize()
    ) {
        // 顶部栏：标题 + 连接/断开按钮 + 溢出菜单
        TopAppBar(
            title = { Text("聊天室", fontSize = 20.sp) },
            actions = {
                // 连接/断开按钮始终可见
                OutlinedButton(
                    onClick = { viewModel.toggleConnection() },
                    enabled = !uiState.isLoading,
                    border = BorderStroke(
                        width = 1.dp,
                        color = if (uiState.isConnected) Color.Red else MaterialTheme.colorScheme.primary
                    ),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = if (uiState.isConnected) "断开" else "连接",
                        fontSize = 14.sp,
                        color = if (uiState.isConnected) Color.Red else MaterialTheme.colorScheme.primary
                    )
                }
                Spacer(modifier = Modifier.width(4.dp))
                IconButton(onClick = { showOverflowMenu = true }) {
                    Icon(Icons.Filled.MoreVert, contentDescription = "更多")
                }
                DropdownMenu(
                    expanded = showOverflowMenu,
                    onDismissRequest = { showOverflowMenu = false }
                ) {
                    DropdownMenuItem(
                        text = { Text("改名") },
                        onClick = {
                            showOverflowMenu = false
                            viewModel.showRenameDialog()
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("音频文件管理") },
                        onClick = {
                            showOverflowMenu = false
                            viewModel.isLaunchingExternalIntent = true
                            context.startActivity(
                                Intent(context, AudioFileManagementActivity::class.java).apply {
                                    putExtra("userName", uiState.currentUserName)
                                    putExtra("isConnected", uiState.isConnected)
                                }
                            )
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("清空所有消息") },
                        onClick = {
                            showOverflowMenu = false
                            viewModel.clearAllMessages()
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("关于") },
                        onClick = {
                            showOverflowMenu = false
                            updateViewModel.showAboutDialog()
                        }
                    )
                }
            }
        )

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {

            // 连接状态提示
            Text(
                text = uiState.message,
                fontSize = 16.sp
            )

            // 网络不可用提示
            if (!uiState.isNetworkAvailable) {
                Text(
                    text = "网络不可用",
                    fontSize = 16.sp,
                    color = Color.Red
                )
            }

            // 流式公告显示区域（仿参考图样式：浅黄背景 + 圆角边框）
            if (uiState.announcement.isNotEmpty()) {
                Text(
                    text = uiState.announcement,
                    fontSize = 16.sp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 120.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .border(1.dp, Color(0xFFE0C080), RoundedCornerShape(8.dp))
                        .background(Color(0xFFFFF8E1))
                        .verticalScroll(rememberScrollState())
                        .padding(12.dp)
                )
            }

            // Tab 控件及内容（填满剩余空间）
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(top = 16.dp)
            ) {
                PrimaryTabRow(
                    selectedTabIndex = uiState.selectedTab,
                    modifier = Modifier.alpha(if (uiState.isConnected && uiState.isNetworkAvailable) 1f else 0.4f)
                ) {
                    Tab(
                        selected = uiState.selectedTab == 0,
                        onClick = { viewModel.selectTab(0) },
                        text = { Text("聊天室") }
                    )
                    Tab(
                        selected = uiState.selectedTab == 1,
                        onClick = { viewModel.selectTab(1) },
                        text = { Text("在线用户（${uiState.onlineUsers.size}人）") }
                    )
                }

                // Tab 内容区域（断开或网络不可用时置灰）
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .alpha(if (uiState.isConnected && uiState.isNetworkAvailable) 1f else 0.4f)
                ) {
                    when (uiState.selectedTab) {
                        0 -> {
                            ChatRoomTab(
                                chatItems = uiState.chatItems,
                                canSendImage = uiState.isConnected && uiState.isNetworkAvailable,
                                aiWaiting = uiState.aiWaiting,
                                aiStreamResponse = uiState.aiStreamResponse,
                                audioRecorderManager = audioRecorderManager,
                                onSend = { viewModel.sendMessage(it) },
                                onAskAI = { viewModel.showAskAIDialog() },
                                onSendImage = { viewModel.sendImage(it) },
                                onSendAudio = { viewModel.sendAudio(it) },
                                onLaunchExternalIntent = { viewModel.isLaunchingExternalIntent = true },
                                onViewImage = { viewingImage = it }
                            )
                        }
                        1 -> {
                            if (uiState.onlineUsers.isNotEmpty()) {
                                LazyColumn(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .weight(1f)
                                        .padding(top = 8.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    items(uiState.onlineUsers) { userName ->
                                        Text(
                                            text = "• $userName",
                                            fontSize = 14.sp,
                                            modifier = Modifier.padding(horizontal = 8.dp)
                                        )
                                    }
                                }
                            } else {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .weight(1f),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.Center
                                ) {
                                    Text("暂无在线用户", fontSize = 16.sp)
                                }
                            }
                        }
                    }
                }
            }
        } // 内层 Column 结束
    } // 外层 Column 结束

    // 全屏图片查看器（放在顶层，真正占满整个屏幕）
    val imageData = viewingImage
    if (imageData != null) {
        ImageViewer(
            imageData = imageData,
            onDismiss = { viewingImage = null }
        )
    }

    // 问 AI 对话框
    if (uiState.showAIDialog) {
        AskAIDialog(
            onDismiss = { viewModel.hideAskAIDialog() },
            onConfirm = { viewModel.askAI(it) }
        )
    }

    // 改名对话框
    if (uiState.showRenameDialog) {
        RenameDialog(
            currentUserName = uiState.currentUserName,
            error = uiState.renameError,
            isRenaming = uiState.isRenaming,
            onNameChange = { viewModel.clearRenameError() },
            onDismiss = { viewModel.hideRenameDialog() },
            onConfirm = { viewModel.confirmRename(it) }
        )
    }

    // 关于对话框
    if (updateState.showAboutDialog) {
        AboutDialog(
            versionName = updateState.versionName,
            isChecking = updateState.isCheckingUpdate,
            onCheckUpdate = { updateViewModel.checkForUpdate() },
            onDismiss = { updateViewModel.hideAboutDialog() }
        )
    }

    // 更新对话框
    val pendingUpdate = updateState.updateInfo
    if (updateState.showUpdateDialog && pendingUpdate != null) {
        UpdateDialog(
            versionName = pendingUpdate.versionName,
            releaseNotes = pendingUpdate.releaseNotes,
            onDismiss = { updateViewModel.dismissUpdateDialog() },
            onUpdate = {
                updateViewModel.confirmUpdate()?.let { url ->
                    onDownloadAndInstall(url) { progress ->
                        updateViewModel.onDownloadProgress(progress)
                    }
                }
            }
        )
    }

    // 下载进度对话框
    if (updateState.isDownloading) {
        DownloadProgressDialog(progress = updateState.downloadProgress)
    }
}