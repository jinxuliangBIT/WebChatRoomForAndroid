package com.jinxuliang.webchatroom

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.jinxuliang.webchatroom.audio.AudioMessageSender
import com.jinxuliang.webchatroom.audio.AudioSendResult
import com.jinxuliang.webchatroom.audio.RecordingResult
import com.jinxuliang.webchatroom.network.NetworkMonitor
import com.jinxuliang.webchatroom.signalr.ChatItem
import com.jinxuliang.webchatroom.signalr.ChatMessage
import com.jinxuliang.webchatroom.signalr.ConnectionState
import com.jinxuliang.webchatroom.signalr.ImageMessage
import com.jinxuliang.webchatroom.signalr.SignalRRepository
import com.jinxuliang.webchatroom.signalr.UserPresenceEvent
import com.jinxuliang.webchatroom.signalr.UserRenamedEvent
import com.jinxuliang.webchatroom.webapi.repository.UserNameRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject
import kotlin.coroutines.cancellation.CancellationException

/** 问 AI 的前缀记号：只标本机气泡，不进 SignalR 通道。 */
private const val AI_PREFIX = "@AI"

/**
 * 主界面 ViewModel，与 [MainActivity] 相互配套。
 *
 * 通过 Hilt 构造器注入 [UserNameRepository] 和 [SignalRRepository]，
 * 负责触发“获取用户名”并维护界面状态，
 * 使 UI 层（Composable）与数据来源解耦；协程随 ViewModel 生命周期自动取消。
 */
@HiltViewModel
class MainViewModel @Inject constructor(
    @ApplicationContext private val appContext: Context,
    private val userNameRepository: UserNameRepository,
    private val signalRRepository: SignalRRepository,
    private val networkMonitor: NetworkMonitor,
    private val audioMessageSender: AudioMessageSender
) : ViewModel() {

    private val _uiState = MutableStateFlow(MainUiState())
    val uiState: StateFlow<MainUiState> = _uiState.asStateFlow()

    /** 其他用户发来的图片消息流，供 UI 层展示。 */
    val imageMessages: SharedFlow<ImageMessage> = signalRRepository.imageMessages

    // 消息没发出去时的那句提示。走独立的事件流而不是 uiState.message：
    // 那行字是连接状态，混进去要么被下一次状态更新顶掉，要么把连接信息顶掉。
    private val _sendNotices = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val sendNotices: SharedFlow<String> = _sendNotices.asSharedFlow()

    /** 连接后启动的收集协程，断开时统一取消。 */
    private var collectJobs: List<Job> = emptyList()

    /** 事件触发的在线列表防抖对账协程。 */
    private var onlineUsersRefreshJob: Job? = null

    /** 正在进行中的连接流程，用于挡掉并发的重复连接请求。 */
    private var connectJob: Job? = null

    /** 正在进行的问 AI 流式收集，用于顶掉上一次提问。 */
    private var aiAskJob: Job? = null

    /** 网络断开前是否处于已连接状态，用于网络恢复后自动重连。 */
    private var pendingReconnect: Boolean = false

    /** 是否正在启动外部 Intent（相机/相册），用于跳过 onPause 中的断开操作。 */
    var isLaunchingExternalIntent: Boolean = false

    init {
        observeNetwork()
        observeSentAudioMessages()
        observeConnectionState()
    }

    /** 监听仓库连接状态：闲置超时等导致的意外断开时，同步更新 UI 为未连接。 */
    private fun observeConnectionState() {
        viewModelScope.launch {
            signalRRepository.connectionState.collect { state ->
                val unexpectedDisconnect = state is ConnectionState.Disconnected || state is ConnectionState.Failed
                // 仅在 UI 认为已连接且不在连接/断开流程中时处理，避免覆盖主动操作的状态提示
                if (unexpectedDisconnect && _uiState.value.isConnected && !_uiState.value.isLoading) {
                    Log.w("SignalRDebug", "检测到连接意外断开，更新 UI 状态: $state")
                    cancelCollectors()
                    val reason = if (state is ConnectionState.Failed) "：${state.error.message}" else ""
                    _uiState.update {
                        it.copy(
                            isConnected = false,
                            message = "连接已断开$reason，请点击重新连接"
                        ).withConnectionScopedStateCleared()
                    }
                }
            }
        }
    }

    /** 监听网络可达性变化：断开时中断连接并标记待重连，恢复时按需自动重连。 */
    private fun observeNetwork() {
        viewModelScope.launch {
            networkMonitor.isOnline.collect { online ->
                val wasOnline = _uiState.value.isNetworkAvailable
                if (online == wasOnline) return@collect
                _uiState.update { it.copy(isNetworkAvailable = online) }
                if (!online) {
                    // 网络变为不可用：若当前已连接，标记待重连并中断连接
                    if (_uiState.value.isConnected) {
                        pendingReconnect = true
                        handleNetworkLost()
                    }
                } else {
                    // 网络恢复：若之前因断网中断，则自动重连
                    if (pendingReconnect) {
                        pendingReconnect = false
                        connect(_uiState.value.currentUserName.ifEmpty { null })
                    }
                }
            }
        }
    }

    /** 监听 AudioMessageSender 发送的音频消息，立即加入本地聊天列表。 */
    private fun observeSentAudioMessages() {
        viewModelScope.launch {
            audioMessageSender.sentMessages.collect { msg ->
                _uiState.update {
                    it.copy(chatItems = it.chatItems + ChatItem.Audio(msg.userName, msg.audioData, msg.contentType, isMine = true))
                }
                Log.d("AudioDebug", "从 AudioMessageSender 收到已发送音频消息")
            }
        }
    }

    /** 网络不可用时中断 SignalR 连接并取消收集协程。 */
    private fun handleNetworkLost() {
        viewModelScope.launch {
            cancelCollectors()
            try {
                signalRRepository.disconnect()
            } catch (_: Exception) {
                // 断网时断开可能失败，忽略
            }
            _uiState.update {
                it.copy(isLoading = false, isConnected = false, message = "网络不可用，连接已中断")
                    .withConnectionScopedStateCleared()
            }
        }
    }

    /** Activity 不可见时调用：主动断开连接并标记待重连。
     *  但如果正在启动相机/相册/音频管理等外部 Intent，则跳过断开，避免不必要的断连。 */
    fun onAppStop() {
        if (isLaunchingExternalIntent) {
            // 正在启动外部 Activity，不视为真正的离开，保持连接
            isLaunchingExternalIntent = false
            Log.d("LifecycleDebug", "正在启动外部 Intent，跳过断开连接")
            return
        }
        if (_uiState.value.isConnected) {
            pendingReconnect = true
            handleNetworkLost()
            Log.d("LifecycleDebug", "Activity 不可见，已断开连接并标记待重连")
        }
    }

    /** Activity 重新可见时调用：如果之前标记了待重连，则尝试重新连接。 */
    fun onAppStart() {
        // 安全清理：确保标记不会残留
        isLaunchingExternalIntent = false
        if (pendingReconnect && _uiState.value.isNetworkAvailable) {
            pendingReconnect = false
            Log.d("LifecycleDebug", "Activity 重新可见，尝试重新连接，用户名：${_uiState.value.currentUserName}")
            connect(_uiState.value.currentUserName.ifEmpty { null })
        }
    }

    /** 切换连接状态：未连接时获取用户名并连接 SignalR；已连接时断开。 */
    fun toggleConnection() {
        if (_uiState.value.isConnected) {
            disconnect()
        } else {
            connect()
        }
    }

    /** 切换 Tab 页面。 */
    fun selectTab(index: Int) {
        _uiState.update { it.copy(selectedTab = index) }
    }

    /** 清空聊天列表中的所有消息。 */
    fun clearAllMessages() {
        _uiState.update { it.copy(chatItems = emptyList()) }
    }

    /** 获取用户名并连接 SignalR 服务器。
     *
     * 同一时刻只允许一条连接流程在跑：[onAppStart] 与网络恢复回调可能几乎同时进来，
     * 两条流水线并行就是两套收集器、两次 Register。
     *
     * @param existingUserName 非空时直接复用该用户名（用于断网重连），否则向后端申请新用户名。
     *                         复用旧名被服务端拒绝时自动改用新发放的用户名，不让重连停在错误上。
     */
    private fun connect(existingUserName: String? = null) {
        if (connectJob?.isActive == true) {
            Log.d("SignalRDebug", "连接流程已在进行中，忽略本次重复请求")
            return
        }
        connectJob = viewModelScope.launch {
            // 连接过程中不更新状态文本，避免中间状态快速闪烁看不清；只在结束时显示最终结果
            // 聊天记录不在复位范围内：回前台 / 断网恢复的重连曾把整个历史抹掉，
            // 它只在用户点"清空消息"（clearAllMessages）时才消失
            _uiState.update {
                it.copy(isLoading = true).withConnectionScopedStateCleared()
            }
            try {
                // 先订阅，再连接。理由见 startEventCollectors()。
                startEventCollectors()
                var userName = existingUserName ?: userNameRepository.getUserName()
                try {
                    signalRRepository.connect(userName)
                } catch (e: Exception) {
                    // 重连时旧连接可能还挂在服务端（断网瞬间服务端要等心跳超时才释放用户名），
                    // 此时坚持用原名只会一直报"用户名已存在"。换个后端新发的名字，保证能重新进房。
                    if (existingUserName == null || !SignalRRepository.isUserNameConflict(e)) throw e
                    Log.w("SignalRDebug", "原名 $userName 仍被旧连接占用，改用新发放的用户名重连")
                    userName = userNameRepository.getUserName()
                    signalRRepository.connect(userName)
                }
                // 重连不往消息列表补通知：断线与重连的过程在加载动画和状态文本上都看得见，
                // 列表里那条"已重新连接"只是把同一件事再说一遍
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        isConnected = true,
                        currentUserName = userName,
                        message = "$userName 已经连接"
                    )
                }
                // 公告流是唯一必须等连接就绪才能挂的：streamAnnouncement() 内部直接取
                // hubConnection，提前订阅会在收集协程里抛 Not connected，把整个 App 带崩。
                // 它也不存在丢事件的问题——connection.stream 一订阅就等于向服务端发起
                // StreamAnnouncement 调用，流是从这一刻才开始推的，没有更早的内容可丢。
                collectJobs += viewModelScope.launch { collectAnnouncement() }
                // 连接成功后并行启动：获取在线用户列表 + 恢复本地缓存的音频消息
                fetchOnlineUsers()
                loadCachedAudioMessages()
            } catch (e: Exception) {
                Log.w("SignalRDebug", "连接失败：${e.message}", e)
                // 连接没成，提前挂上的收集器就没人再喂数据了，摘干净别空转
                cancelCollectors()
                _uiState.update { it.copy(isLoading = false, isConnected = false, message = "未能连接服务器") }
            }
        }
    }

    /**
     * 启动事件收集协程，必须在建立连接之前调用。
     *
     * 仓库那五个 SharedFlow 都是 replay = 0：没有订阅者时 tryEmit 直接丢值，
     * extraBufferCapacity 只服务已经存在的订阅者。而服务端在 `start()` 与 `Register`
     * 这两趟往返期间就会往这个连接推东西（别人的消息、上下线广播），
     * 收集器若等到 Register 返回、fetchOnlineUsers 再返回之后才挂上，
     * 这段窗口里推进来的事件就永久丢了——表现是刚连上时在线人数长期偏差、消息漏收。
     *
     * 顺序是硬要求：viewModelScope 是 Main.immediate，下面的 launch 会立刻把协程体
     * 执行到第一个挂起点，订阅登记就在 connect() 被调用之前完成。
     * 退一步讲，即便这些 launch 只是排进主线程队列，[SignalRRepository.connect] 紧接着
     * 就挂在网络 I/O 上，而任何服务端事件都得等 WebSocket 握手走完——订阅仍先于事件到达。
     */
    private fun startEventCollectors() {
        // 上一轮遗留的收集器必须先摘掉：它们收的是同一批 SharedFlow，
        // 直接覆盖引用等于让旧协程永生，之后每条消息都会被成倍刷屏。
        cancelCollectors()
        collectJobs = listOf(
            viewModelScope.launch { collectPresenceEvents() },
            viewModelScope.launch { collectChatMessages() },
            viewModelScope.launch { collectImageMessages() },
            viewModelScope.launch { collectAudioMessages() },
            viewModelScope.launch { collectRenameEvents() }
        )
    }

    /** 取消并摘掉当前这批收集协程。没有收集器时调用也安全。 */
    private fun cancelCollectors() {
        collectJobs.forEach { it.cancel() }
        collectJobs = emptyList()
        onlineUsersRefreshJob?.cancel()
        onlineUsersRefreshJob = null
    }

    /** 收集流式公告并累积到状态中。 */
    private suspend fun collectAnnouncement() {
        signalRRepository.streamAnnouncement().collect { chunk ->
            _uiState.update { it.copy(announcement = it.announcement + chunk) }
        }
    }

    /** 获取当前在线用户列表。 */
    private suspend fun fetchOnlineUsers() {
        try {
            val users = signalRRepository.getOnlineUsers()
            _uiState.update { it.copy(onlineUsers = users) }
        } catch (_: Exception) {
            // 获取失败时保持当前列表
        }
    }

    // 增量事件可能丢失，事件后防抖全量重拉替换，防止列表永久漂移（与 WPF 端对齐）
    private fun scheduleOnlineUsersRefresh() {
        onlineUsersRefreshJob?.cancel()
        onlineUsersRefreshJob = viewModelScope.launch {
            delay(300)
            fetchOnlineUsers()
        }
    }

    /** 监听用户上下线事件，实时更新在线用户列表，并在聊天列表中显示系统消息。 */
    private suspend fun collectPresenceEvents() {
        signalRRepository.presenceEvents.collect { event ->
            when (event) {
                is UserPresenceEvent.Online -> {
                    _uiState.update {
                        val current = it.onlineUsers.toMutableList()
                        if (!current.contains(event.userName)) {
                            current.add(event.userName)
                        }
                        // 在聊天列表中添加上线通知
                        val systemMessage = ChatItem.System("用户 '${event.userName}' 已上线")
                        it.copy(
                            onlineUsers = current,
                            chatItems = it.chatItems + systemMessage
                        )
                    }
                    scheduleOnlineUsersRefresh()
                }
                is UserPresenceEvent.Offline -> {
                    _uiState.update {
                        val current = it.onlineUsers.toMutableList()
                        current.remove(event.userName)
                        // 在聊天列表中添加下线通知
                        val systemMessage = ChatItem.System("用户 '${event.userName}' 已下线")
                        it.copy(
                            onlineUsers = current,
                            chatItems = it.chatItems + systemMessage
                        )
                    }
                    scheduleOnlineUsersRefresh()
                }
            }
        }
    }

    /** 接收聊天消息并追加到聊天列表（跳过来自当前用户的回传，已在本地添加）。 */
    private suspend fun collectChatMessages() {
        signalRRepository.chatMessages.collect { msg ->
            val currentUserName = _uiState.value.currentUserName
            // 来自当前用户的消息已在 sendMessage() 中本地添加，跳过以避免重复
            if (msg.userName == currentUserName) return@collect
            _uiState.update { it.copy(chatItems = it.chatItems + ChatItem.Text(msg.userName, msg.message)) }
        }
    }

    /** 接收图片消息并追加到聊天列表。 */
    private suspend fun collectImageMessages() {
        signalRRepository.imageMessages.collect { imgMsg ->
            val currentUserName = _uiState.value.currentUserName
            // 来自当前用户的图片已在 sendImage() 中本地添加，跳过以避免重复
            if (imgMsg.userName == currentUserName) return@collect
            _uiState.update { it.copy(chatItems = it.chatItems + ChatItem.Image(imgMsg.userName, imgMsg.imageData, imgMsg.contentType)) }
        }
    }

    /** 接收音频消息并追加到聊天列表。 */
    private suspend fun collectAudioMessages() {
        signalRRepository.audioMessages.collect { audioMsg ->
            _uiState.update { it.copy(chatItems = it.chatItems + ChatItem.Audio(audioMsg.userName, audioMsg.audioData, audioMsg.contentType)) }
        }
    }

    /** 监听其他用户的改名事件，同步更新在线用户列表，并在聊天列表中显示系统消息。 */
    private suspend fun collectRenameEvents() {
        signalRRepository.renameEvents.collect { event ->
            _uiState.update {
                val current = it.onlineUsers.toMutableList()
                val index = current.indexOf(event.oldName)
                if (index >= 0) {
                    current[index] = event.newName
                }
                // 在聊天列表中添加改名通知
                val systemMessage = ChatItem.System("用户 '${event.oldName}' 已改名为 '${event.newName}'")
                it.copy(
                    onlineUsers = current,
                    chatItems = it.chatItems + systemMessage
                )
            }
            scheduleOnlineUsersRefresh()
        }
    }

    /** 发送聊天消息：先加入本地列表即时显示，再通过 SignalR 广播给其他用户。 */
    fun sendMessage(message: String) {
        if (message.isBlank()) return
        val userName = _uiState.value.currentUserName
        if (userName.isEmpty()) return
        // 立即加入本地消息列表，确保发送者即时看到
        _uiState.update {
            it.copy(chatItems = it.chatItems + ChatItem.Text(userName, message, isMine = true))
        }
        viewModelScope.launch {
            try {
                signalRRepository.sendMessage(message)
            } catch (_: Exception) {
                // 发送失败时消息已在本地显示
            }
        }
    }

    /** 发送图片：读取并整理成三个端都认的格式，超过服务端单条消息上限先拦下，服务端收下后才加入本地列表。 */
    fun sendImage(uri: Uri) {
        val state = _uiState.value
        // 未连接（含网络不可达、还没拿到用户名）时不发。UI 侧的入口已置灰，这层是兜底：
        // 早先这里只有一句 userName.isEmpty() 的静默 return，选完图片屏幕上一点反应都没有
        if (!state.isConnected || !state.isNetworkAvailable || state.currentUserName.isEmpty()) {
            Log.w("ImageDebug", "未连接，忽略图片发送请求: isConnected=${state.isConnected}, network=${state.isNetworkAvailable}, uri=$uri")
            notifySendFailed("尚未连接聊天室，图片未发送")
            return
        }
        val userName = state.currentUserName
        viewModelScope.launch {
            try {
                Log.d("ImageDebug", "开始读取图片: uri=$uri")
                val prepared = withContext(Dispatchers.IO) {
                    val resolver = appContext.contentResolver
                    val originalType = resolver.getType(uri) ?: "image/*"
                    Log.d("ImageDebug", "图片 MIME 类型: $originalType")
                    val bytes = resolver.openInputStream(uri)?.use { it.readBytes() }
                        ?: throw IllegalStateException("无法读取图片数据")
                    Log.d("ImageDebug", "图片读取完成，大小: ${bytes.size / 1024}KB (${bytes.size}字节)")
                    ImageCompressor.prepareForSend(bytes, originalType)
                }
                if (prepared == null) {
                    // 本机 BitmapFactory 都解不开，就没法转成另外两端认得的格式：
                    // 照原样发出去，对面收到的就是一张破图，而自己这边预览还正常
                    Log.w("ImageDebug", "图片无法解码，拒绝发送: uri=$uri")
                    notifySendFailed("图片格式无法识别，未发送")
                    return@launch
                }
                val (imageData, contentType) = prepared
                Log.d("ImageDebug", "整理后大小: ${imageData.size / 1024}KB (${imageData.size}字节), MIME: $contentType")
                // 拦在真正要发出去的那份字节上：转码本身会把大图压小，按原图尺寸误杀不合适；
                // 而透传那条路（对面本来就认得的格式）万一压不动，退回的就是原字节，照样可能超限
                if (imageData.size > SignalRRepository.MAX_SEND_MESSAGE_BYTES) {
                    Log.w("ImageDebug", "图片超过 ${SignalRRepository.MAX_SEND_MESSAGE_MB}MB 上限，拒绝发送：${imageData.size}字节")
                    notifySendFailed("图片超过 ${SignalRRepository.MAX_SEND_MESSAGE_MB}MB，未发送")
                    return@launch
                }
                Log.d("ImageDebug", "准备调用 signalRRepository.sendImage...")
                signalRRepository.sendImage(imageData, contentType)
                // 服务端收下之后才入列：先进列表等于给用户看一条对面根本没收到的消息
                _uiState.update {
                    it.copy(chatItems = it.chatItems + ChatItem.Image(userName, imageData, contentType, isMine = true))
                }
                Log.d("ImageDebug", "图片发送流程完成")
            } catch (e: Exception) {
                Log.e("ImageDebug", "图片发送异常: ${e.message}", e)
                notifySendFailed("图片发送失败，未加入聊天列表")
            }
        }
    }

    /** 发送音频：交给 AudioMessageSender 统一处理——发送、入列、发送后删录音源文件。 */
    fun sendAudio(result: RecordingResult) {
        val userName = _uiState.value.currentUserName
        if (userName.isEmpty()) return
        viewModelScope.launch {
            when (audioMessageSender.sendAndCache(result.file.absolutePath, userName)) {
                AudioSendResult.Sent -> Unit
                // 过大和失败都不动源文件，历史音频页里还留着这条，可以裁短了重发
                AudioSendResult.TooLarge ->
                    notifySendFailed("语音超过 ${SignalRRepository.MAX_SEND_MESSAGE_MB}MB，未发送")
                AudioSendResult.Failed -> {
                    Log.w("AudioDebug", "语音发送失败，录音已保留：${result.file.name}")
                    notifySendFailed("语音发送失败，未加入聊天列表")
                }
            }
        }
    }

    /** 把一句发送失败的提示推给界面弹出来。 */
    private fun notifySendFailed(text: String) {
        _sendNotices.tryEmit(text)
    }

    /** 加载缓存的音频消息并加入聊天列表。 */
    private fun loadCachedAudioMessages() {
        viewModelScope.launch {
            try {
                val cachedMessages = audioMessageSender.loadAndClearCachedMessages()
                if (cachedMessages.isNotEmpty()) {
                    _uiState.update {
                        it.copy(chatItems = it.chatItems + cachedMessages.map { msg ->
                            ChatItem.Audio(msg.userName, msg.audioData, msg.contentType, isMine = true)
                        })
                    }
                    Log.d("AudioDebug", "加载了 ${cachedMessages.size} 条缓存音频消息")
                }
            } catch (e: Exception) {
                Log.e("AudioDebug", "加载缓存音频消息失败: ${e.message}", e)
            }
        }
    }

    /** 显示问 AI 对话框。 */
    fun showAskAIDialog() {
        _uiState.update { it.copy(showAIDialog = true) }
    }

    /** 隐藏问 AI 对话框。 */
    fun hideAskAIDialog() {
        _uiState.update { it.copy(showAIDialog = false) }
    }

    /** 显示改名对话框。 */
    fun showRenameDialog() {
        _uiState.update { it.copy(showRenameDialog = true, renameError = "", isRenaming = false) }
    }

    /** 隐藏改名对话框。 */
    fun hideRenameDialog() {
        _uiState.update { it.copy(showRenameDialog = false, renameError = "", isRenaming = false) }
    }

    /** 用户在对话框中修改输入时，清除之前的错误提示。 */
    fun clearRenameError() {
        _uiState.update { it.copy(renameError = "") }
    }

    /**
     * 确认改名：先检查新用户名是否被占用，可用则通过 SignalR 改名。
     *
     * 以服务端返回的文案为准：只有"改名成功"才更新本地用户名与在线列表，
     * 被拒绝时对话框保持打开，并把服务端的原因原样显示出来。
     */
    fun confirmRename(newName: String) {
        val trimmed = newName.trim()
        if (trimmed.isEmpty()) return
        val oldName = _uiState.value.currentUserName
        if (oldName.isEmpty() || trimmed == oldName || _uiState.value.isRenaming) return

        _uiState.update { it.copy(isRenaming = true, renameError = "") }
        viewModelScope.launch {
            try {
                // 1. 检查新用户名是否已被其他用户占用
                if (userNameRepository.isUserNameTaken(trimmed)) {
                    _uiState.update { it.copy(isRenaming = false, renameError = "该用户名已被占用，请换一个") }
                    return@launch
                }
                // 2. 通过 SignalR 改名，并采信服务端的结论
                val result = signalRRepository.rename(oldName, trimmed)
                if (!result.isAccepted) {
                    // 服务端没有改名，本地一个字都不能改：
                    // currentUserName 一旦跑在注册名前面，chatMessages 的自发去重和气泡左右归属就永久错位。
                    Log.w("RenameDebug", "服务端拒绝改名：$oldName -> $trimmed，原因：${result.message}")
                    _uiState.update { it.copy(isRenaming = false, renameError = result.message) }
                    return@launch
                }
                // 3. 服务端确认成功后才更新本地当前用户名与在线用户列表
                _uiState.update {
                    val current = it.onlineUsers.toMutableList()
                    val index = current.indexOf(oldName)
                    if (index >= 0) {
                        current[index] = trimmed
                    }
                    it.copy(
                        isRenaming = false,
                        showRenameDialog = false,
                        renameError = "",
                        currentUserName = trimmed,
                        onlineUsers = current,
                        message = "$trimmed 已经连接"
                    )
                }
            } catch (e: Exception) {
                _uiState.update { it.copy(isRenaming = false, renameError = "改名失败：${e.message}") }
            }
        }
    }

    /** 问 AI：将问题加入消息列表，流式接收 LLM 响应，不广播给其他用户。 */
    fun askAI(question: String) {
        // 用户可能照公告的说法在对话框里自己写了 "@AI"，不剥掉就补前缀会显示成 "@AI @AI ..."，
        // 多出来的那个还会当成问题正文发给 LLM。规则与 WPF/Vue 一致：忽略大小写、允许紧贴问题。
        val trimmed = question.trim()
        val body = if (trimmed.startsWith(AI_PREFIX, ignoreCase = true)) {
            trimmed.drop(AI_PREFIX.length).trim()
        } else {
            trimmed
        }
        if (body.isEmpty()) {
            notifySendFailed("请在 @AI 后面输入你的问题")
            return
        }
        hideAskAIDialog()
        val userName = _uiState.value.currentUserName
        if (userName.isEmpty()) return
        // 将问题加入消息列表（靠右显示）
        _uiState.update {
            it.copy(chatItems = it.chatItems + ChatItem.Text(userName, "$AI_PREFIX $body", isMine = true))
        }
        // 同一时刻只留一条 AI 流：两条流并行写同一个 aiStreamResponse，
        // 内容会互相穿插，先结束的一方还会替另一方取值落列，多出一条半截气泡。
        aiAskJob?.cancel()
        // 显示等待动画
        _uiState.update { it.copy(aiWaiting = true, aiStreamResponse = "") }
        // 3. 流式接收 LLM 响应
        aiAskJob = viewModelScope.launch {
            // 一问一份缓冲：落列只读自己这份，不碰全局字段
            val buffer = StringBuilder()
            var interrupted = false
            try {
                signalRRepository.askAI(body).collect { chunk ->
                    buffer.append(chunk)
                    _uiState.update { it.copy(aiWaiting = false, aiStreamResponse = buffer.toString()) }
                }
            } catch (e: Exception) {
                interrupted = true
                if (e is CancellationException) throw e
                Log.w("AIDebug", "AI 回答流中断：${e.message}", e)
            } finally {
                // 报错、断线、被下一次提问顶掉都走到这里：已经打出来的字要落列，不能整体丢弃
                val response = buffer.toString()
                _uiState.update { state ->
                    val answer = if (response.isEmpty()) null else ChatItem.Text(
                        // 流式块本来就靠右显示，落列后必须同一侧；isMine 定格在创建时，
                        // 不能再靠 userName 和当前名比较来判断归属
                        userName = ChatItem.AI_USER_NAME,
                        message = if (interrupted) "$response\n\n（回答已中断）" else response,
                        isMine = true
                    )
                    val items = when {
                        answer != null -> state.chatItems + answer
                        interrupted -> state.chatItems + ChatItem.System("AI 回答已中断")
                        else -> state.chatItems
                    }
                    // 被顶掉的旧流只补自己那条气泡，流式显示区已经归新提问在用，不能清
                    if (isActive) {
                        state.copy(aiWaiting = false, aiStreamResponse = "", chatItems = items)
                    } else {
                        state.copy(chatItems = items)
                    }
                }
            }
        }
    }

    /** 断开 SignalR 连接。 */
    private fun disconnect() {
        viewModelScope.launch {
            // 取消所有收集协程
            cancelCollectors()
            _uiState.update { it.copy(isLoading = true, message = "正在断开连接...") }
            try {
                signalRRepository.disconnect()
                _uiState.update {
                    it.copy(isLoading = false, isConnected = false, message = "已断开连接")
                        .withConnectionScopedStateCleared()
                }
            } catch (e: Exception) {
                _uiState.update { it.copy(isLoading = false, message = "断开失败：${e.message}") }
            }
        }
    }

    /**
     * 复位"只在连接期间有意义"的字段：在线用户列表、公告、AI 回答缓冲。
     *
     * 三条断开路径此前各清各的（有的只动 isConnected，有的顺手清了 onlineUsers，
     * 谁都没管公告和 AI），所以断开后"在线用户"页还挂着全部人、公告和转圈不停。
     * 聊天记录不在这里：它跨连接保留，只有用户点"清空消息"才消失。
     */
    private fun MainUiState.withConnectionScopedStateCleared(): MainUiState = copy(
        onlineUsers = emptyList(),
        announcement = "",
        aiWaiting = false,
        aiStreamResponse = ""
    )
}

/** 主界面的 UI 状态。 */
data class MainUiState(
    val isLoading: Boolean = false,
    val isConnected: Boolean = false,
    val currentUserName: String = "",
    val message: String = "",
    val announcement: String = "",
    val onlineUsers: List<String> = emptyList(),
    val chatItems: List<ChatItem> = emptyList(),
    val showAIDialog: Boolean = false,  // 是否显示问 AI 对话框
    val showRenameDialog: Boolean = false,  // 是否显示改名对话框
    val isRenaming: Boolean = false,        // 是否正在执行改名（检查/提交中）
    val renameError: String = "",           // 改名对话框中的错误提示
    val aiWaiting: Boolean = false,     // 是否正在等待 AI 响应
    val aiStreamResponse: String = "",  // AI 流式响应累积文本
    val selectedTab: Int = 0,  // 0: 聊天室, 1: 在线用户
    val isNetworkAvailable: Boolean = true  // 互联网是否可达（已验证）
)
