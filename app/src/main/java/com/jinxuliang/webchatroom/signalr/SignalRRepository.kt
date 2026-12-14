package com.jinxuliang.webchatroom.signalr

import android.util.Log
import com.microsoft.signalr.HubConnection
import com.microsoft.signalr.HubConnectionBuilder
import com.microsoft.signalr.OnClosedCallback
import com.microsoft.signalr.messagepack.MessagePackHubProtocol
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * SignalR 仓库,封装与 SignalR 服务器的所有交互。
 *
 * Hub 地址：见下方 HUB_URL。服务端路由是 `MapHub<MessageHub>("/messageHub")`，
 * 部署在 `https://jinxuliang.com/OnlineChatRoomServer` 这个虚拟目录下，两者拼成完整地址。
 * 这里不重抄一遍 URL，免得以后改常量时注释又跟不上。
 *
 * 服务端方法:
 * - Register(userName):注册用户名
 * - SendMessage(message):发送聊天消息
 * - SendImage(imageData, contentType):发送图片
 * - SendAudio(audioData, contentType):发送音频
 * - GetOnlineUsers():获取在线用户列表
 * - Rename(oldName, newName):改名，返回 RenameResult
 * - StreamAnnouncement():流式播报(服务端→客户端)
 * - AskAI(question):AI 问答流式响应
 *
 * 客户端事件:
 * - ReceiveMessage(userName, message):聊天消息
 * - ReceiveImage(userName, imageData, contentType):图片消息
 * - ReceiveAudio(userName, audioData, contentType):音频消息
 * - UserOnline(userName):用户上线
 * - UserOffline(userName):用户下线
 * - UserRenamed(oldName, newName):用户改名
 */
@Singleton
class SignalRRepository @Inject constructor() {

    companion object {
        private const val HUB_URL = "https://jinxuliang.com/OnlineChatRoomServer/messageHub"
        private const val TAG = "SignalRDebug"

        /** 断开时等待服务端关闭往返的上限，超时即认定连接已不可用。 */
        private const val DISCONNECT_TIMEOUT_MS = 3_000L

        /**
         * 单条消息的字节上限，与服务端 Program.cs 里 HubOptions.MaximumReceiveMessageSize 对齐。
         * 超了服务端根本不收这条消息，客户端的 invoke 只会抛错，对面什么也收不到，
         * 所以只能发送前自己拦下来，不能等它报错。
         */
        const val MAX_SEND_MESSAGE_BYTES = 20 * 1024 * 1024

        /** 上面那个上限的可读写法，供提示文案拼"超过 20MB"。 */
        const val MAX_SEND_MESSAGE_MB: Int = MAX_SEND_MESSAGE_BYTES / (1024 * 1024)

        /** 服务端 Register 判定重名时，通过 HubException 回传给客户端的固定文案。 */
        private const val NAME_TAKEN_ERROR = "用户名已存在"

        /**
         * 连接失败是否由重名引起。
         *
         * 典型场景是上一次连接断得不干净：服务端要等心跳超时才把旧连接名下的用户名释放，
         * 这期间用同名重连必然被拒。
         */
        fun isUserNameConflict(error: Throwable): Boolean =
            error.message?.contains(NAME_TAKEN_ERROR) == true
    }

    private var hubConnection: HubConnection? = null

    /**
     * 串起 connect / disconnect，保证同一时刻只有一条连接生命周期在跑。
     *
     * 可重入性要注意：kotlinx 的 Mutex 不可重入，connect 的失败清理已在锁内，
     * 只能调 disconnectLocked()，走公开的 disconnect() 会当场自锁。
     */
    private val connectionMutex = Mutex()

    private val _connectionState = MutableStateFlow<ConnectionState>(ConnectionState.Disconnected)
    val connectionState: StateFlow<ConnectionState> = _connectionState.asStateFlow()

    private val _chatMessages = MutableSharedFlow<ChatMessage>(extraBufferCapacity = 64)
    val chatMessages: SharedFlow<ChatMessage> = _chatMessages.asSharedFlow()

    private val _imageMessages = MutableSharedFlow<ImageMessage>(extraBufferCapacity = 16)
    val imageMessages: SharedFlow<ImageMessage> = _imageMessages.asSharedFlow()

    private val _audioMessages = MutableSharedFlow<AudioMessage>(extraBufferCapacity = 16)
    val audioMessages: SharedFlow<AudioMessage> = _audioMessages.asSharedFlow()

    private val _presenceEvents = MutableSharedFlow<UserPresenceEvent>(extraBufferCapacity = 64)
    val presenceEvents: SharedFlow<UserPresenceEvent> = _presenceEvents.asSharedFlow()

    private val _renameEvents = MutableSharedFlow<UserRenamedEvent>(extraBufferCapacity = 64)
    val renameEvents: SharedFlow<UserRenamedEvent> = _renameEvents.asSharedFlow()

    /**
     * 连接到 SignalR Hub 并注册用户名。
     *
     * 返回即代表连接与注册真的就绪，失败则抛出：调用方据此挂收集器，不会有中间态。
     *
     * @param userName 要注册的用户名
     */
    suspend fun connect(userName: String) {
        connectionMutex.withLock {
            // 已经连着再调一次算幂等成功。但绝不在 Connecting 时就 return：
            // 那等于对第二次调用谎报"已就绪"，它会赶在 start()/Register 落地前
            // 挂出第二套收集器，还把没注册过的用户名当成当前身份。
            if (_connectionState.value is ConnectionState.Connected) return

            _connectionState.value = ConnectionState.Connecting

            try {
                // 服务端空闲超时那条路径上，onClosed 只改状态、不摘 hubConnection 引用，
                // 死实例会一直留在这儿；新建之前先把它停干净并 close。
                releaseConnection(hubConnection)
                hubConnection = null

                Log.d(TAG, "正在创建 HubConnection（使用 MessagePack 协议）")
                val protocol = MessagePackHubProtocol()
                val connection = HubConnectionBuilder.create(HUB_URL)
                    .withHubProtocol(protocol)
                    // ping 间隔须 ≤ 服务端 ClientTimeoutInterval(15s) 的一半，否则空闲时会被服务端误判超时
                    .withKeepAliveInterval(5000)
                    .build()

                setupHandlers(connection)
                hubConnection = connection

                Log.d(TAG, "正在启动 SignalR 连接...")
                // 使用 suspendCancellableCoroutine 包装 RxJava Completable
                suspendCancellableCoroutine<Unit> { cont ->
                    connection.start().subscribe(
                        { cont.resume(Unit) },
                        { error -> cont.resumeWithException(error) }
                    )
                }
                Log.d(TAG, "SignalR 连接已建立，正在注册用户名: $userName")

                // 注册用户名 (invoke 返回 Completable,无返回值)
                suspendCancellableCoroutine<Unit> { cont ->
                    connection.invoke("Register", userName).subscribe(
                        { cont.resume(Unit) },
                        { error -> cont.resumeWithException(error) }
                    )
                }

                Log.d(TAG, "用户名注册成功，连接就绪")
                _connectionState.value = ConnectionState.Connected
            } catch (e: Exception) {
                Log.e(TAG, "连接失败: ${e.message}", e)
                _connectionState.value = ConnectionState.Failed(e)
                disconnectLocked()
                throw e
            }
        }
    }

    /**
     * 断开 SignalR 连接，并释放该实例。
     *
     * 必须等 stop 真正跑完再返回：服务端是在收到关闭帧、走完 OnDisconnectedAsync 之后
     * 才把用户名从在线清单摘掉的，这里不等，紧随其后的重连就会撞上"用户名已存在"。
     * 网络已经断了的时候 stop 可能永远不回调，所以由 releaseConnection 加超时兜底。
     */
    suspend fun disconnect() {
        connectionMutex.withLock { disconnectLocked() }
    }

    /** [disconnect] 的实现体，供已持有 [connectionMutex] 的调用方使用。 */
    private suspend fun disconnectLocked() {
        try {
            releaseConnection(hubConnection)
        } finally {
            hubConnection = null
            _connectionState.value = ConnectionState.Disconnected
        }
    }

    /**
     * 停用并释放一个 HubConnection。
     *
     * 每次 connect() 都 build 一个新实例，而每个实例各自带一个 DefaultHttpClient
     * （OkHttp 的线程池 + 连接池）；旧实例不 close，就等于每重连一次泄漏一套。
     * close() 内部是 stop().blockingAwait()，会阻塞调用线程，
     * 所以先用协程把 stop 等完，再把 close 甩到 IO 线程上做。
     */
    private suspend fun releaseConnection(connection: HubConnection?) {
        if (connection == null) return
        try {
            withTimeoutOrNull(DISCONNECT_TIMEOUT_MS) { awaitStop(connection) }
        } catch (_: Exception) {
            // 停不干净也要继续 close
        }
        try {
            withContext(Dispatchers.IO) { connection.close() }
        } catch (_: Exception) {
            // close 失败已无更糟后果：这个实例马上就不再被引用
        }
    }

    /** 把 RxJava 的 stop Completable 转成挂起调用；成功和报错都照常恢复协程。 */
    private suspend fun awaitStop(connection: HubConnection) {
        suspendCancellableCoroutine<Unit> { cont ->
            connection.stop().subscribe(
                { cont.resume(Unit) },
                { cont.resume(Unit) }
            )
        }
    }

    /**
     * 发送聊天消息。
     *
     * @param message 消息内容
     */
    suspend fun sendMessage(message: String) {
        val connection = hubConnection ?: throw IllegalStateException("Not connected")
        suspendCancellableCoroutine<Unit> { cont ->
            connection.invoke("SendMessage", message).subscribe(
                { cont.resume(Unit) },
                { error -> cont.resumeWithException(error) }
            )
        }
    }

    /**
     * 发送图片。
     *
     * @param imageData 图片二进制数据
     * @param contentType MIME 类型（如 "image/png"、"image/jpeg"）
     */
    suspend fun sendImage(imageData: ByteArray, contentType: String) {
        val connection = hubConnection ?: throw IllegalStateException("Not connected")
        val sizeKB = imageData.size / 1024
        val sizeMB = String.format("%.2f", imageData.size / (1024.0 * 1024.0))
        Log.d(TAG, "准备发送图片: contentType=$contentType, 大小=${sizeKB}KB (${sizeMB}MB)")
        try {
            suspendCancellableCoroutine<Unit> { cont ->
                connection.invoke("SendImage", imageData, contentType).subscribe(
                    { cont.resume(Unit) },
                    { error -> cont.resumeWithException(error) }
                )
            }
            Log.d(TAG, "图片发送成功")
        } catch (e: Exception) {
            Log.e(TAG, "图片发送失败: ${e.message}", e)
            throw e
        }
    }

    /**
     * 发送音频。
     *
     * @param audioData 音频二进制数据
     * @param contentType MIME 类型（如 "audio/mp4"）
     */
    suspend fun sendAudio(audioData: ByteArray, contentType: String) {
        val connection = hubConnection ?: throw IllegalStateException("Not connected")
        val sizeKB = audioData.size / 1024
        val sizeMB = String.format("%.2f", audioData.size / (1024.0 * 1024.0))
        Log.d(TAG, "准备发送音频: contentType=$contentType, 大小=${sizeKB}KB (${sizeMB}MB)")
        try {
            suspendCancellableCoroutine<Unit> { cont ->
                connection.invoke("SendAudio", audioData, contentType).subscribe(
                    { cont.resume(Unit) },
                    { error -> cont.resumeWithException(error) }
                )
            }
            Log.d(TAG, "音频发送成功")
        } catch (e: Exception) {
            Log.e(TAG, "音频发送失败: ${e.message}", e)
            throw e
        }
    }

    /**
     * 获取当前在线用户列表。
     *
     * @return 在线用户名列表
     */
    suspend fun getOnlineUsers(): List<String> {
        val connection = hubConnection ?: throw IllegalStateException("Not connected")
        return suspendCancellableCoroutine { cont ->
            // invoke 带返回类型:第一个参数是返回类型 Class
            connection.invoke(Array<String>::class.java, "GetOnlineUsers").subscribe(
                { result -> cont.resume(result.toList()) },
                { error -> cont.resumeWithException(error) }
            )
        }
    }

    /**
     * 流式播报:服务端随机选取一条公告,逐字推送。
     *
     * @return 逐字符的 Flow
     */
    fun streamAnnouncement(): Flow<String> = callbackFlow {
        val connection = hubConnection ?: throw IllegalStateException("Not connected")
        val disposable = connection.stream(String::class.java, "StreamAnnouncement")
            .subscribe(
                { chunk -> trySend(chunk) },
                { error -> close(error) },
                { close() }
            )
        awaitClose { disposable.dispose() }
    }

    /**
     * AI 问答:流式返回 LLM 回复。
     *
     * @param question 用户提问
     * @return 逐块返回的 Flow
     */
    fun askAI(question: String): Flow<String> = callbackFlow {
        val connection = hubConnection ?: throw IllegalStateException("Not connected")
        val disposable = connection.stream(String::class.java, "AskAI", question)
            .subscribe(
                { chunk -> trySend(chunk) },
                { error -> close(error) },
                { close() }
            )
        awaitClose { disposable.dispose() }
    }

    /**
     * 改名:把在线用户名 oldName 改为 newName。
     *
     * 服务端返回三种文案:"改名成功"、"新用户名已存在"、"指定的用户名，不在在线用户清单中"。
     * 后两种意味着服务端没动名字，调用方必须保持本地用户名不变（用 [RenameResult.isAccepted] 判定）。
     *
     * @param oldName 原用户名
     * @param newName 新用户名
     * @return 服务端的改名结果
     */
    suspend fun rename(oldName: String, newName: String): RenameResult {
        val connection = hubConnection ?: throw IllegalStateException("Not connected")
        return suspendCancellableCoroutine { cont ->
            connection.invoke(RenameResult::class.java, "Rename", oldName, newName).subscribe(
                { result -> cont.resume(result) },
                { error -> cont.resumeWithException(error) }
            )
        }
    }

    /**
     * 设置 SignalR 事件处理器。
     */
    private fun setupHandlers(connection: HubConnection) {
        // 连接关闭回调:服务器超时断开、网络中断等场景下,同步更新连接状态,
        // 避免 UI 长期停留在"已连接"造成误解。
        // 通过连接实例比对,忽略旧连接在重连过程中迟到的关闭回调。
        connection.onClosed(OnClosedCallback { error ->
            if (hubConnection !== connection) {
                Log.d(TAG, "忽略旧连接的关闭回调")
                return@OnClosedCallback
            }
            // 仅在已连接状态下处理,避免覆盖 Connecting/Disconnected 等进行中的状态
            if (_connectionState.value !is ConnectionState.Connected) {
                return@OnClosedCallback
            }
            if (error != null) {
                Log.w(TAG, "SignalR 连接异常关闭: ${error.message}")
                _connectionState.value = ConnectionState.Failed(error)
            } else {
                Log.d(TAG, "SignalR 连接已关闭")
                _connectionState.value = ConnectionState.Disconnected
            }
        })

        // 接收聊天消息 (需要指定参数类型)
        connection.on(
            "ReceiveMessage",
            { userName: String, message: String ->
                _chatMessages.tryEmit(ChatMessage(userName, message))
            },
            String::class.java,
            String::class.java
        )

        // 接收图片消息
        connection.on(
            "ReceiveImage",
            { userName: String, imageData: ByteArray, contentType: String ->
                val sizeKB = imageData.size / 1024
                Log.d(TAG, "收到图片消息: userName=$userName, contentType=$contentType, 大小=${sizeKB}KB")
                _imageMessages.tryEmit(ImageMessage(userName, imageData, contentType))
            },
            String::class.java,
            ByteArray::class.java,
            String::class.java
        )

        // 接收音频消息
        connection.on(
            "ReceiveAudio",
            { userName: String, audioData: ByteArray, contentType: String ->
                val sizeKB = audioData.size / 1024
                Log.d(TAG, "收到音频消息: userName=$userName, contentType=$contentType, 大小=${sizeKB}KB")
                _audioMessages.tryEmit(AudioMessage(userName, audioData, contentType))
            },
            String::class.java,
            ByteArray::class.java,
            String::class.java
        )

        // 用户上线
        connection.on(
            "UserOnline",
            { userName: String ->
                _presenceEvents.tryEmit(UserPresenceEvent.Online(userName))
            },
            String::class.java
        )

        // 用户下线
        connection.on(
            "UserOffline",
            { userName: String ->
                _presenceEvents.tryEmit(UserPresenceEvent.Offline(userName))
            },
            String::class.java
        )

        // 用户改名
        connection.on(
            "UserRenamed",
            { oldName: String, newName: String ->
                _renameEvents.tryEmit(UserRenamedEvent(oldName, newName))
            },
            String::class.java,
            String::class.java
        )
    }
}
