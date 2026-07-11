package app.aamu.livechat

import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProtocolCodecTest {
    private class MemoryStore : LivechatSessionStore {
        override var userId: String? = null
        override var chatId: String? = null
    }

    @Test fun envelopeContainsRequiredProtocolFields() {
        val session = Session(MemoryStore())
        val payload = ProtocolCodec.parse(ProtocolCodec.encodeEnvelope(
            command = "msg",
            session = session,
            config = LivechatConfig(host = "tenant", pid = "widget"),
            username = "Ada",
            userEmail = "ada@example.com",
            fields = mapOf("id" to JsonPrimitive("m-1"), "msg" to JsonPrimitive("Hei"))
        ))

        assertEquals("msg", payload["c"]?.toString()?.trim('"'))
        assertEquals(session.userId, payload["userid"]?.toString()?.trim('"'))
        assertEquals(session.chatId, payload["chatid"]?.toString()?.trim('"'))
        assertEquals("tenant", payload["host"]?.toString()?.trim('"'))
        assertEquals("widget", payload["pid"]?.toString()?.trim('"'))
    }

    @Test fun parserAcceptsLegacyAvailabilityAndUnknownFields() {
        val payload = ProtocolCodec.parse("""{"c":"get_agent","admin_available":true,"future":42}""")
        assertEquals(true, with(ProtocolCodec) { payload.boolean("admin_available") })
        assertTrue(payload.containsKey("future"))
    }

    @Test fun messagePreservesUnknownFields() {
        val message = ProtocolCodec.message(ProtocolCodec.parse(
            """{"c":"msg","id":123,"chatid":"chat","msg":"Hei","admin":true,"future":"value"}"""
        ))
        assertEquals("123", message.id)
        assertEquals("Hei", message.text)
        assertEquals(JsonPrimitive("value"), message.additionalData["future"])
    }

    @Test fun rotatingChatIdPersistsNewValue() {
        val store = MemoryStore()
        val session = Session(store)
        val old = session.chatId
        val new = session.rotateChatId()
        assertNotEquals(old, new)
        assertEquals(new, store.chatId)
    }

    @Test(expected = IllegalArgumentException::class)
    fun unsafeHostIsRejected() {
        LivechatConfig(host = "tenant/path", pid = "widget")
    }
}
