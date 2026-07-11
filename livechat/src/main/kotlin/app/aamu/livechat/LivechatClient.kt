package app.aamu.livechat

import app.aamu.livechat.ProtocolCodec.boolean
import app.aamu.livechat.ProtocolCodec.idString
import app.aamu.livechat.ProtocolCodec.int
import app.aamu.livechat.ProtocolCodec.string
import java.io.Closeable
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener

public class LivechatClient(
    private val config: LivechatConfig,
    sessionStore: LivechatSessionStore,
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .build(),
    parentScope: CoroutineScope? = null
) : Closeable {
    private val ownJob = SupervisorJob()
    private val scope = parentScope ?: CoroutineScope(ownJob + Dispatchers.IO)
    private val session = Session(sessionStore)
    private val _state = MutableStateFlow(LivechatState())
    private val _events = MutableSharedFlow<LivechatEvent>(extraBufferCapacity = 32)
    private val sentMessageIds = mutableSetOf<String>()
    private val uploadMutex = Mutex()
    private var pendingUpload: CompletableDeferred<UploadUrls>? = null
    private var webSocket: WebSocket? = null
    private var heartbeatJob: Job? = null
    private var reconnectJob: Job? = null
    private var fallbackJob: Job? = null
    private var lastPongMillis: Long = 0
    private var serverContacted = false
    private var reconnectEnabled = false
    private var feedbackChatId: String? = null

    public val state: StateFlow<LivechatState> = _state.asStateFlow()
    public val events: SharedFlow<LivechatEvent> = _events.asSharedFlow()
    public val userId: String get() = session.userId
    public val chatId: String get() = session.chatId

    public var username: String? = null
    public var userEmail: String? = null

    public fun connect() {
        if (_state.value.connection != ConnectionState.DISCONNECTED) return
        reconnectEnabled = true
        updateState { copy(connection = ConnectionState.CONNECTING) }
        val request = Request.Builder().url(config.webSocketUrl).build()
        webSocket = httpClient.newWebSocket(request, SocketListener())
        scheduleInitialFallback()
    }

    public fun disconnect() {
        reconnectEnabled = false
        reconnectJob?.cancel()
        fallbackJob?.cancel()
        heartbeatJob?.cancel()
        webSocket?.close(1000, "client disconnect")
        webSocket = null
        updateState { copy(connection = ConnectionState.DISCONNECTED, chatAvailable = false, humanAvailable = false) }
    }

    public fun startChat(message: String, id: String = newId()): String {
        require(message.isNotBlank()) { "message must not be blank" }
        sentMessageIds += id
        send("start_chat", mapOf("id" to JsonPrimitive(id), "msg" to JsonPrimitive(message)))
        updateState { copy(status = LivechatStatus.CHAT_WAITING) }
        return id
    }

    public fun sendMessage(message: String, id: String = newId()): String {
        require(message.isNotBlank()) { "message must not be blank" }
        sentMessageIds += id
        send("msg", mapOf("id" to JsonPrimitive(id), "msg" to JsonPrimitive(message)))
        return id
    }

    public fun endChat(id: String = newId()): String {
        send("endchat", mapOf("id" to JsonPrimitive(id)))
        return id
    }

    public fun sendFeedback(rating: Int?, text: String = "", id: String = newId()): String {
        require(rating == null || rating in 1..5) { "rating must be null or 1..5" }
        val targetChatId = feedbackChatId ?: session.chatId
        send(
            "feedback",
            mapOf("id" to JsonPrimitive(id), "rating" to (rating?.let(::JsonPrimitive) ?: JsonNull), "text" to JsonPrimitive(text)),
            targetChatId
        )
        return id
    }

    public suspend fun requestUploadUrls(name: String, size: Long, mimeType: String): UploadUrls =
        uploadMutex.withLock {
            check(size >= 0) { "size must not be negative" }
            check(_state.value.connection == ConnectionState.CONNECTED) { "WebSocket is disconnected" }
            val deferred = CompletableDeferred<UploadUrls>()
            pendingUpload = deferred
            try {
                send("get-signed-url", mapOf("file" to buildJsonObject {
                    put("name", name)
                    put("size", size)
                    put("type", mimeType)
                }))
                deferred.await()
            } finally {
                pendingUpload = null
            }
        }

    public suspend fun sendEmail(username: String, email: String, message: String) {
        require(username.isNotBlank() && email.isNotBlank() && message.isNotBlank())
        this.username = username
        this.userEmail = email
        updateState { copy(status = LivechatStatus.EMAILING_SENDING) }
        val body = envelope("email", mapOf(
            "username" to JsonPrimitive(username),
            "useremail" to JsonPrimitive(email),
            "message" to JsonPrimitive(message)
        ))
        if (_state.value.connection == ConnectionState.CONNECTED && webSocket?.send(body) == true) return

        val request = Request.Builder()
            .url(config.emailFallbackUrl)
            .post(body.toRequestBody("application/json".toMediaType()))
            .build()
        val result = CompletableDeferred<Response>()
        httpClient.newCall(request).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) { result.completeExceptionally(e) }
            override fun onResponse(call: Call, response: Response) { result.complete(response) }
        })
        try {
            result.await().use { response ->
                if (response.isSuccessful) onEmailSent() else onEmailFailed(IOException("HTTP ${response.code}"))
            }
        } catch (error: Throwable) {
            onEmailFailed(error)
        }
    }

    override fun close() {
        disconnect()
        ownJob.cancel()
    }

    private fun send(command: String, fields: Map<String, JsonElement> = emptyMap(), chatId: String = session.chatId) {
        val payload = envelope(command, fields, chatId)
        if (_state.value.connection != ConnectionState.CONNECTED || webSocket?.send(payload) != true) {
            emit(LivechatEvent.ProtocolError("Cannot send $command while WebSocket is disconnected"))
        }
    }

    private fun envelope(command: String, fields: Map<String, JsonElement>, chatId: String = session.chatId): String =
        ProtocolCodec.encodeEnvelope(command, session, config, username, userEmail, chatId, fields)

    private inner class SocketListener : WebSocketListener() {
        override fun onOpen(socket: WebSocket, response: Response) {
            webSocket = socket
            lastPongMillis = now()
            updateState { copy(connection = ConnectionState.CONNECTED) }
            send("get_agent")
            startHeartbeat()
        }

        override fun onMessage(socket: WebSocket, text: String) {
            try {
                handle(ProtocolCodec.parse(text))
            } catch (error: Throwable) {
                emit(LivechatEvent.ProtocolError("Invalid server message", error))
            }
        }

        override fun onClosed(socket: WebSocket, code: Int, reason: String) = handleSocketClosed()

        override fun onFailure(socket: WebSocket, error: Throwable, response: Response?) {
            emit(LivechatEvent.ProtocolError("WebSocket failure", error))
            handleSocketClosed()
        }
    }

    private fun handle(objectValue: JsonObject) {
        val command = objectValue.string("c") ?: throw IllegalArgumentException("Missing c")
        val incomingStatus = LivechatStatus.fromWireValue(objectValue.string("status"))
        if (incomingStatus != null && !(command == "get_agent" && _state.value.status?.wireValue?.startsWith("emailing") == true)) {
            updateState { copy(status = incomingStatus) }
        }
        when (command) {
            "get_agent" -> {
                serverContacted = true
                fallbackJob?.cancel()
                lastPongMillis = now()
                applyAvailability(objectValue)
                val history = ProtocolCodec.history(objectValue)
                if (history.isNotEmpty()) emit(LivechatEvent.MessageHistory(history))
                val incomingVocabulary = objectValue["vocab"]?.jsonObject?.mapValues { it.value.toString().trim('"') }
                updateState {
                    copy(
                        vocabulary = incomingVocabulary ?: vocabulary,
                        aiLivechatEnabled = objectValue.boolean("aiLivechatEnabled") ?: aiLivechatEnabled,
                        aiName = objectValue.string("aiName") ?: aiName,
                        aiAvatar = objectValue.string("aiAvatar") ?: aiAvatar,
                        aiWelcomeMessage = objectValue.string("aiWelcomeMessage") ?: aiWelcomeMessage
                    )
                }
                if (objectValue.string("chatid") != null && incomingStatus == LivechatStatus.CHAT_ENDED) finishChat()
            }
            "change" -> {
                val available = availability(objectValue)
                updateState { copy(chatAvailable = aiLivechatEnabled || available.first, humanAvailable = available.second) }
            }
            "waiting_in_line_count" -> updateState { copy(waitingInLineCount = objectValue.int("count") ?: waitingInLineCount) }
            "ai_thinking" -> if (objectValue.string("chatid") == session.chatId) {
                updateState { copy(aiThinking = objectValue.boolean("thinking") ?: false) }
            }
            "msg" -> handleMessage(objectValue)
            "endchat" -> {
                val next = if (_state.value.status == LivechatStatus.CHAT_WAITING) null else LivechatStatus.CHAT_ENDED
                updateState { copy(status = next) }
                finishChat(keepStatus = true)
            }
            "email_done" -> onEmailSent()
            "email_failed" -> onEmailFailed(null)
            "open_email" -> if (objectValue.string("chatid") == session.chatId) {
                updateState { copy(status = LivechatStatus.EMAILING) }
                emit(LivechatEvent.EmailRequested(objectValue.string("message").orEmpty()))
            }
            "get-signed-url" -> {
                val urls = objectValue["urls"]?.jsonObject ?: throw IllegalArgumentException("Missing urls")
                pendingUpload?.complete(UploadUrls(
                    publicUrl = urls.string("publicUrl") ?: throw IllegalArgumentException("Missing publicUrl"),
                    signedUrl = urls.string("signedUrl") ?: throw IllegalArgumentException("Missing signedUrl")
                ))
            }
            "reg" -> Unit
            else -> emit(LivechatEvent.UnknownCommand(command, objectValue))
        }
    }

    private fun handleMessage(objectValue: JsonObject) {
        if (objectValue.string("chatid") != session.chatId) return
        val message = ProtocolCodec.message(objectValue)
        val acknowledgement = sentMessageIds.remove(message.id)
        if (acknowledgement || message.admin) {
            updateState { copy(aiThinking = false, waitingInLineCount = if (message.admin) 0 else waitingInLineCount) }
            emit(LivechatEvent.Message(message, acknowledgement))
        }
    }

    private fun applyAvailability(objectValue: JsonObject) {
        val available = availability(objectValue)
        updateState { copy(chatAvailable = available.first, humanAvailable = available.second) }
    }

    private fun availability(objectValue: JsonObject): Pair<Boolean, Boolean> {
        val legacy = objectValue.boolean("adminAvailable") ?: objectValue.boolean("admin_available")
        return (objectValue.boolean("chatAvailable") ?: legacy ?: false) to
            (objectValue.boolean("humanAvailable") ?: legacy ?: false)
    }

    private fun startHeartbeat() {
        heartbeatJob?.cancel()
        heartbeatJob = scope.launch {
            while (true) {
                delay(config.heartbeatIntervalMillis)
                send("get_agent")
                if (now() - lastPongMillis > config.heartbeatTimeoutMillis) {
                    updateState { copy(chatAvailable = false, humanAvailable = false) }
                }
            }
        }
    }

    private fun scheduleInitialFallback() {
        if (serverContacted) return
        fallbackJob?.cancel()
        fallbackJob = scope.launch {
            delay(config.initialFallbackDelayMillis)
            if (!serverContacted) updateState {
                copy(status = LivechatStatus.EMAILING, chatAvailable = false, humanAvailable = false)
            }
        }
    }

    private fun handleSocketClosed() {
        heartbeatJob?.cancel()
        pendingUpload?.completeExceptionally(IOException("WebSocket disconnected during upload URL request"))
        webSocket = null
        updateState { copy(connection = ConnectionState.DISCONNECTED, chatAvailable = false, humanAvailable = false) }
        if (reconnectEnabled && reconnectJob?.isActive != true) {
            reconnectJob = scope.launch {
                delay(config.reconnectDelayMillis)
                if (reconnectEnabled) connect()
            }
        }
    }

    private fun finishChat(keepStatus: Boolean = false) {
        feedbackChatId = session.chatId
        session.rotateChatId()
        sentMessageIds.clear()
        updateState { copy(status = if (keepStatus) status else LivechatStatus.CHAT_ENDED, aiThinking = false, waitingInLineCount = 0) }
    }

    private fun onEmailSent() {
        feedbackChatId = session.chatId
        session.rotateChatId()
        updateState { copy(status = LivechatStatus.EMAILING_SENT) }
        emit(LivechatEvent.EmailSent)
    }

    private fun onEmailFailed(error: Throwable?) {
        updateState { copy(status = LivechatStatus.EMAILING_FAILED) }
        emit(LivechatEvent.EmailFailed(error))
    }

    private fun updateState(transform: LivechatState.() -> LivechatState) {
        _state.value = _state.value.transform()
        emit(LivechatEvent.StateChanged(_state.value))
    }

    private fun emit(event: LivechatEvent) { _events.tryEmit(event) }
    private fun now(): Long = System.currentTimeMillis()
    private fun newId(): String = UUID.randomUUID().toString()
}
