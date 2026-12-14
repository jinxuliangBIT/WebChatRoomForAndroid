package com.jinxuliang.webchatroom.audio

import android.content.Context
import android.util.Log
import com.google.gson.Gson
import com.jinxuliang.webchatroom.signalr.SignalRRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 音频消息发送器：负责读取音频文件、通过 SignalR 发送，并把实时交付不成的消息暂存到本地。
 * 
 * 设计原因：
 * - AudioFileManagementActivity 和 MainActivity 有各自的 ViewModel，不能互相注入
 * - 后端 SendAudio 使用 Clients.Others 不回传给发送者，需要手动加入本地聊天列表
 * - 发送那一刻若 MainViewModel 没在订阅（进程重启、它的协程已取消），实时列表这条路就断了，
 *   只有本地缓存能把这条消息留给下次连接时的恢复，见 sendAndCache 的 deliveredLive
 * - 聊天页录音和历史音频页两条发送入口都走这里，删源文件也归这里做，否则两条路只有一条会清理文件
 */
@Singleton
class AudioMessageSender @Inject constructor(
    @ApplicationContext private val appContext: Context,
    private val signalRRepository: SignalRRepository
) {
    companion object {
        private const val SENT_AUDIO_CACHE_FILE = "sent_audio_messages.json"
    }

    // 暴露已发送的音频消息流，供 MainViewModel 订阅
    private val _sentMessages = MutableSharedFlow<CachedAudioMessage>(extraBufferCapacity = 16)
    val sentMessages: SharedFlow<CachedAudioMessage> = _sentMessages.asSharedFlow()

    // 缓存文件是"整份读走再删掉"的：两次消费挤在一起时，第二个读者可能赶在 delete 之前
    // 把同一批行也读走，那些消息就补进聊天列表两遍。读删排到这把锁后面，一次只让一个读者过。
    private val cacheFileMutex = Mutex()

    // 缓存行里有用户可改的内容（用户名）：手工插值碰上双引号或反斜杠，写出的行自己就解析不回来了。
    // 序列化/反序列化统一交给依赖里已有的 Gson。
    private val gson = Gson()

    /**
     * 发送音频文件，并让本地聊天列表拿到这条消息：优先实时投给订阅者，
     * 没人接得住时才落缓存，等下次连接再恢复。两条路只走一条。
     * 本地已经有了这份音频的另一落点后，删掉发送用的录音文件。
     *
     * @param filePath 音频文件路径
     * @param userName 当前用户名（用于构造 ChatItem.Audio）
     */
    suspend fun sendAndCache(filePath: String, userName: String): AudioSendResult {
        return try {
            // 1. 读取文件字节
            val audioData = withContext(Dispatchers.IO) {
                File(filePath).readBytes()
            }
            Log.d("AudioSender", "音频读取完成，大小: ${audioData.size / 1024}KB")

            if (audioData.isEmpty()) {
                // 录音失败留下的空壳文件也能被点发送，而对端收到的是彻底没内容的音频。
                // 列表那边已经过滤了，这里再挡一道：入口不止一个。
                Log.w("AudioSender", "音频文件为空，拒绝发送: $filePath")
                return AudioSendResult.Failed
            }

            // 2. 超过服务端单条消息上限的语音根本进不了服务端，等 invoke 抛错等于对端静默收不到。
            //    拦在这儿，源文件一个字节没动，用户裁短了还能再发。
            if (audioData.size > SignalRRepository.MAX_SEND_MESSAGE_BYTES) {
                Log.w("AudioSender", "音频超过 ${SignalRRepository.MAX_SEND_MESSAGE_MB}MB 上限，拒绝发送：${audioData.size} 字节")
                return AudioSendResult.TooLarge
            }

            // 3. 通过 SignalR 发送
            signalRRepository.sendAudio(audioData, "audio/mp4")
            Log.d("AudioSender", "SignalR 发送成功")

            // 4. 先实时通知 MainViewModel 把消息加进聊天列表，再决定要不要落缓存。
            //    两条路必须只有一条生效：都走等于同一条消息进列表两次
            //    （发送时一次，下一次 connect 里 loadCachedAudioMessages 再补一次）。
            val message = CachedAudioMessage(userName, audioData, "audio/mp4")
            // 判据只能看 subscriptionCount：replay = 0 的 SharedFlow 在没有订阅者时
            // tryEmit 照样返回 true，值却当场没人接、直接丢掉，只按返回值决定
            // 要不要落缓存就会两头都不写——列表里没有、重连也恢复不出来。
            val deliveredLive = _sentMessages.subscriptionCount.value > 0 && _sentMessages.tryEmit(message)

            // 5. 缓存只留给"这条消息没能实时交付"的人：下次连接时由 MainViewModel 补进列表
            val keptLocally = deliveredLive || cacheSentAudio(userName, audioData, "audio/mp4")

            // 6. 发出去的录音不该继续躺在 filesDir 里堆积，但删之前得确认本地还留得住这份音频：
            //    实时列表拿到的是字节，缓存拿到的是同一份数据。两头都没接住就留着源文件，
            //    否则本地交付一失败，用户手里最后一份也就跟着没了。
            if (keptLocally) {
                val deleted = withContext(Dispatchers.IO) {
                    val source = File(filePath)
                    !source.exists() || source.delete()
                }
                if (!deleted) {
                    Log.w("AudioSender", "已发送的录音删除失败，历史音频里会多留一条：$filePath")
                }
            }

            AudioSendResult.Sent
        } catch (e: Exception) {
            Log.e("AudioSender", "音频发送失败: ${e.message}", e)
            AudioSendResult.Failed
        }
    }

    /**
     * 将已发送的音频元数据追加到缓存文件。
     * 格式：每行一个 JSON 对象 {"userName":"...","audioDataBase64":"...","contentType":"..."}
     *
     * @return true 表示这条消息确实落盘了，调用方才可以删源文件
     */
    private suspend fun cacheSentAudio(userName: String, audioData: ByteArray, contentType: String): Boolean {
        return withContext(Dispatchers.IO) {
            try {
                val cacheFile = File(appContext.filesDir, SENT_AUDIO_CACHE_FILE)
                // 使用 Base64 编码避免二进制数据问题
                val base64Data = android.util.Base64.encodeToString(audioData, android.util.Base64.NO_WRAP)
                val jsonLine = gson.toJson(AudioCacheLine(userName, base64Data, contentType))

                cacheFile.appendText(jsonLine + "\n")
                Log.d("AudioSender", "音频元数据已缓存，文件大小: ${cacheFile.length()} bytes")
                true
            } catch (e: Exception) {
                Log.e("AudioSender", "缓存音频元数据失败: ${e.message}", e)
                false
            }
        }
    }

    /**
     * 把缓存里的音频消息整份读走并清空文件，一次调用消费一次。
     * 返回后缓存文件会被删除，避免下次连接再补一遍。
     */
    suspend fun loadAndClearCachedMessages(): List<CachedAudioMessage> = withContext(Dispatchers.IO) {
        cacheFileMutex.withLock {
            val cacheFile = File(appContext.filesDir, SENT_AUDIO_CACHE_FILE)
            if (!cacheFile.exists()) {
                return@withLock emptyList()
            }

            val messages = mutableListOf<CachedAudioMessage>()
            try {
                cacheFile.readLines().forEach { line ->
                    if (line.isBlank()) return@forEach
                    // 一行解不开只丢这一行：以前整份共用一个 try，一条烂行能把后面所有待恢复的语音带走
                    try {
                        val entry = gson.fromJson(line, AudioCacheLine::class.java)
                        val userName = entry?.userName
                        val base64Data = entry?.audioDataBase64
                        val contentType = entry?.contentType ?: "audio/mp4"
                        if (userName == null || base64Data == null) {
                            Log.w("AudioSender", "缓存行缺字段，跳过这一条")
                            return@forEach
                        }
                        val audioData = android.util.Base64.decode(base64Data, android.util.Base64.NO_WRAP)
                        messages.add(CachedAudioMessage(userName, audioData, contentType))
                    } catch (e: Exception) {
                        Log.e("AudioSender", "缓存行解析失败，跳过这一条: ${e.message}", e)
                    }
                }
                Log.d("AudioSender", "加载了 ${messages.size} 条缓存音频消息")
            } catch (e: Exception) {
                Log.e("AudioSender", "加载缓存音频消息失败: ${e.message}", e)
            } finally {
                // 加载后删除缓存文件，避免重复
                cacheFile.delete()
            }
            messages
        }
    }
}

/**
 * 语音发送结果。"太大发不了"和"发不出去"要分开提示：前一件用户得去裁短录音，
 * 后一件重试就行，合成一句"发送失败"等于把该做的事告诉用户了。
 */
sealed interface AudioSendResult {
    /** 已发出，且本地列表或缓存接住了，源录音文件可以删。 */
    data object Sent : AudioSendResult

    /** 超过服务端单条消息上限，没有发出，源录音文件保留。 */
    data object TooLarge : AudioSendResult

    /** 读取、发送或本地交付失败，源录音文件保留。 */
    data object Failed : AudioSendResult
}

/** 缓存文件里一行的结构：字段可空，缺哪个由读取方决定是跳过还是给默认值。 */
private data class AudioCacheLine(
    val userName: String?,
    val audioDataBase64: String?,
    val contentType: String?
)

/** 缓存的音频消息数据结构。 */
data class CachedAudioMessage(
    val userName: String,
    val audioData: ByteArray,
    val contentType: String
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is CachedAudioMessage) return false
        return userName == other.userName && 
               audioData.contentEquals(other.audioData) && 
               contentType == other.contentType
    }

    override fun hashCode(): Int {
        var result = userName.hashCode()
        result = 31 * result + audioData.contentHashCode()
        result = 31 * result + contentType.hashCode()
        return result
    }
}
