package app.aamu.livechat

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

internal object ProtocolCodec {
    private val json = Json { ignoreUnknownKeys = true }

    fun encodeEnvelope(
        command: String,
        session: Session,
        config: LivechatConfig,
        username: String?,
        userEmail: String?,
        chatId: String = session.chatId,
        fields: Map<String, JsonElement> = emptyMap()
    ): String = buildJsonObject {
        put("c", command)
        put("userid", session.userId)
        put("chatid", chatId)
        put("host", config.host)
        put("pid", config.pid)
        username?.let { put("username", it) }
        userEmail?.let { put("useremail", it) }
        fields.forEach { (key, value) -> put(key, value) }
    }.toString()

    fun parse(text: String): JsonObject = json.parseToJsonElement(text).jsonObject

    fun message(objectValue: JsonObject): ChatMessage {
        val known = setOf("c", "id", "chatid", "msg", "html", "admin", "adminName", "adminAvatar", "avatar", "ai")
        return ChatMessage(
            id = objectValue.idString() ?: "",
            chatId = objectValue.string("chatid"),
            text = objectValue.string("msg"),
            html = objectValue.string("html"),
            admin = objectValue.boolean("admin") ?: false,
            adminName = objectValue.string("adminName"),
            adminAvatar = objectValue.string("adminAvatar"),
            avatar = objectValue.string("avatar"),
            ai = objectValue.boolean("ai") ?: false,
            additionalData = objectValue.filterKeys { it !in known }
        )
    }

    fun history(objectValue: JsonObject): List<ChatMessage> =
        objectValue["messages"]?.jsonArray?.map { message(it.jsonObject) }.orEmpty()

    fun JsonObject.string(key: String): String? = this[key]?.jsonPrimitive?.contentOrNull
    fun JsonObject.boolean(key: String): Boolean? = this[key]?.jsonPrimitive?.booleanOrNull
    fun JsonObject.int(key: String): Int? = this[key]?.jsonPrimitive?.intOrNull
    fun JsonObject.idString(): String? = this["id"]?.let {
        when (it) {
            is JsonPrimitive -> it.contentOrNull
            else -> null
        }
    }
}
