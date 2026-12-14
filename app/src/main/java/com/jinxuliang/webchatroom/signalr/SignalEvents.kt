package com.jinxuliang.webchatroom.signalr

import com.fasterxml.jackson.annotation.JsonProperty
import java.util.concurrent.atomic.AtomicLong

/**
 * 聊天消息事件。
 */
data class ChatMessage(
    val userName: String,
    val message: String
)

/**
 * 图片消息事件（来自 SignalR 服务端）。
 *
 * @param userName 发送者用户名
 * @param imageData 图片二进制数据
 * @param contentType MIME 类型（如 "image/png"、"image/jpeg"）
 */
data class ImageMessage(
    val userName: String,
    val imageData: ByteArray,
    val contentType: String
)

/**
 * 音频消息事件（来自 SignalR 服务端）。
 *
 * @param userName 发送者用户名
 * @param audioData 音频二进制数据
 * @param contentType MIME 类型（如 "audio/mp4"）
 */
data class AudioMessage(
    val userName: String,
    val audioData: ByteArray,
    val contentType: String
)

/**
 * UI 层统一的聊天项，支持文本、图片、音频和系统消息四种类型。
 */
sealed class ChatItem {
    /**
     * 列表项的稳定标识，只给 LazyColumn 当 key 用。
     * 放在构造器外而不是当参数：data class 的 equals / hashCode 因此不含它，
     * 两条内容相同的消息照旧相等，业务比较不受影响。
     */
    abstract val id: Long

    /**
     * 是否显示在自己这一侧（右侧）：自己发出的消息，以及只给本机看的 AI 回答。
     * 入列那一刻定格，不能拿 item.userName 和当前用户名现算：改名后 currentUserName 变了，
     * 此前发出的历史气泡会整排翻到对面去，署名也跟着退回旧名。
     */
    abstract val isMine: Boolean

    /** 文本消息 */
    data class Text(
        val userName: String,
        val message: String,
        override val isMine: Boolean = false
    ) : ChatItem() {
        override val id: Long = nextChatItemId()

        /** AI 的回答：气泡走自己这一侧，但署名保持 [ChatItem.AI_USER_NAME]、内容按 Markdown 渲染。 */
        val isAiAnswer: Boolean get() = userName == ChatItem.AI_USER_NAME
    }

    /** 图片消息 */
    data class Image(
        val userName: String,
        val imageData: ByteArray,
        val contentType: String,
        override val isMine: Boolean = false
    ) : ChatItem() {
        override val id: Long = nextChatItemId()
    }

    /** 音频消息 */
    data class Audio(
        val userName: String,
        val audioData: ByteArray,
        val contentType: String,
        override val isMine: Boolean = false
    ) : ChatItem() {
        override val id: Long = nextChatItemId()
    }

    /** 系统消息（上线、下线、改名等通知） */
    data class System(val message: String) : ChatItem() {
        override val id: Long = nextChatItemId()

        // 居中显示，不参与左右分边
        override val isMine: Boolean = false
    }

    companion object {
        /** AI 回答落列时用的署名。它不是聊天室里某个用户的名字，只在本机的列表里出现。 */
        const val AI_USER_NAME: String = "AI"
    }
}

private val chatItemIdGenerator = AtomicLong()

private fun nextChatItemId(): Long = chatItemIdGenerator.incrementAndGet()

/**
 * 用户上下线事件。
 */
sealed class UserPresenceEvent {
    data class Online(val userName: String) : UserPresenceEvent()
    data class Offline(val userName: String) : UserPresenceEvent()
}

/**
 * 用户改名事件：某在线用户将 oldName 改为 newName，由服务端广播给其他用户。
 */
data class UserRenamedEvent(
    val oldName: String,
    val newName: String
)

/**
 * 改名接口的返回体，对应后端 RenameResult 记录。
 *
 * MessagePack 严格区分大小写，服务端 C# 属性为 PascalCase（Message），
 * 因此通过 @JsonProperty 映射，JSON 协议下同样兼容。
 */
data class RenameResult(
    @JsonProperty("Message") val message: String
) {

    /**
     * 服务端是否真的改掉了名字。
     *
     * 除 [SUCCESS_MESSAGE] 外的文案都表示服务端保持原样，
     * 此时客户端的本地用户名、在线列表必须一律不动，否则名字和注册名会永久错位。
     */
    val isAccepted: Boolean
        get() = message == SUCCESS_MESSAGE

    companion object {
        /** 服务端 RenameResult.Message 表示改名成功的固定文案。 */
        const val SUCCESS_MESSAGE: String = "改名成功"
    }
}
