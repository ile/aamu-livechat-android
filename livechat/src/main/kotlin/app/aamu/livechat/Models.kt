package app.aamu.livechat

import kotlinx.serialization.json.JsonElement

public enum class LivechatStatus(public val wireValue: String) {
    CHAT_PREVIEW("chat_preview"),
    CHAT_WAITING("chat_waiting"),
    CHAT_ACTIVE("chat_active"),
    CHAT_ENDED("chat_ended"),
    EMAILING("emailing"),
    EMAILING_SENDING("emailing_email_sending"),
    EMAILING_SENT("emailing_email_sent"),
    EMAILING_FAILED("emailing_email_failed");

    public companion object {
        public fun fromWireValue(value: String?): LivechatStatus? =
            entries.firstOrNull { it.wireValue == value }
    }
}

public enum class ConnectionState { DISCONNECTED, CONNECTING, CONNECTED }

public data class LivechatState(
    val connection: ConnectionState = ConnectionState.DISCONNECTED,
    val status: LivechatStatus? = null,
    val chatAvailable: Boolean = false,
    val humanAvailable: Boolean = false,
    val waitingInLineCount: Int = 0,
    val aiThinking: Boolean = false,
    val aiLivechatEnabled: Boolean = false,
    val aiName: String? = null,
    val aiAvatar: String? = null,
    val aiWelcomeMessage: String? = null,
    val vocabulary: Map<String, String> = emptyMap()
)

public data class ChatMessage(
    val id: String,
    val chatId: String? = null,
    val text: String? = null,
    val html: String? = null,
    val admin: Boolean = false,
    val adminName: String? = null,
    val adminAvatar: String? = null,
    val avatar: String? = null,
    val ai: Boolean = false,
    val additionalData: Map<String, JsonElement> = emptyMap()
)

public data class UploadUrls(val publicUrl: String, val signedUrl: String)

public sealed interface LivechatEvent {
    public data class StateChanged(val state: LivechatState) : LivechatEvent
    public data class Message(val message: ChatMessage, val acknowledgement: Boolean) : LivechatEvent
    public data class MessageHistory(val messages: List<ChatMessage>) : LivechatEvent
    public data class EmailRequested(val message: String) : LivechatEvent
    public data object EmailSent : LivechatEvent
    public data class EmailFailed(val cause: Throwable? = null) : LivechatEvent
    public data class ProtocolError(val description: String, val cause: Throwable? = null) : LivechatEvent
    public data class UnknownCommand(val command: String, val payload: JsonElement) : LivechatEvent
}

public data class LivechatConfig(
    val host: String,
    val pid: String,
    val webSocketUrl: String = "wss://$host.aamu.app/ws2",
    val emailFallbackUrl: String = "https://st.aamu.app/api/livechat/email",
    val heartbeatIntervalMillis: Long = 10_000,
    val heartbeatTimeoutMillis: Long = 12_000,
    val reconnectDelayMillis: Long = 5_000,
    val initialFallbackDelayMillis: Long = 3_500
) {
    init {
        require(host.matches(Regex("[A-Za-z0-9.-]+"))) { "host contains unsafe characters" }
        require(pid.isNotBlank()) { "pid must not be blank" }
        require(webSocketUrl.startsWith("wss://")) { "webSocketUrl must use wss" }
        require(emailFallbackUrl.startsWith("https://")) { "emailFallbackUrl must use https" }
    }
}
