package app.aamu.livechat

import android.content.Context
import java.util.UUID

public interface LivechatSessionStore {
    public var userId: String?
    public var chatId: String?
}

public class SharedPreferencesSessionStore(
    context: Context,
    name: String = "aamu_livechat"
) : LivechatSessionStore {
    private val preferences = context.applicationContext.getSharedPreferences(name, Context.MODE_PRIVATE)

    override var userId: String?
        get() = preferences.getString("userid", null)
        set(value) { preferences.edit().putString("userid", value).apply() }

    override var chatId: String?
        get() = preferences.getString("chatid", null)
        set(value) { preferences.edit().putString("chatid", value).apply() }
}

internal class Session(private val store: LivechatSessionStore) {
    val userId: String = store.userId?.takeIf(String::isNotBlank) ?: newId().also { store.userId = it }
    var chatId: String = store.chatId?.takeIf(String::isNotBlank) ?: newId().also { store.chatId = it }
        private set

    fun rotateChatId(): String {
        chatId = newId()
        store.chatId = chatId
        return chatId
    }

    private fun newId(): String = UUID.randomUUID().toString()
}
