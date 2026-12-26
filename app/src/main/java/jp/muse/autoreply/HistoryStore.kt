package jp.muse.autoreply

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** 履歴の1件（assistant の場合は表示用サフィックス＝使用モデルも持つ） */
data class StoredMessage(val role: String, val text: String, val suffix: String = "")

/** トークごとの会話履歴（直近5往復）をJSONファイルに保持する */
class HistoryStore(context: Context) {
    private val file = File(context.filesDir, "history.json")
    private val root: JSONObject = load()

    private fun load(): JSONObject {
        return try {
            if (file.exists()) JSONObject(file.readText()) else JSONObject()
        } catch (_: Exception) { JSONObject() }
    }

    @Synchronized
    fun get(talkKey: String): List<ChatMessage> =
        getEntries(talkKey).map { ChatMessage(it.role, it.text) }

    @Synchronized
    fun getEntries(talkKey: String): List<StoredMessage> {
        val arr = root.optJSONArray(talkKey) ?: return emptyList()
        val out = mutableListOf<StoredMessage>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            out.add(StoredMessage(o.getString("r"), o.getString("t"), o.optString("s")))
        }
        return out
    }

    @Synchronized
    fun append(talkKey: String, userText: String, replyText: String, suffix: String = "") {
        val list = getEntries(talkKey).toMutableList()
        list.add(StoredMessage("user", userText))
        list.add(StoredMessage("assistant", replyText, suffix))
        val trimmed = list.takeLast(MAX_MESSAGES)
        val arr = JSONArray()
        for (m in trimmed) {
            val o = JSONObject().put("r", m.role).put("t", m.text)
            if (m.suffix.isNotEmpty()) o.put("s", m.suffix)
            arr.put(o)
        }
        root.put(talkKey, arr)
        try { file.writeText(root.toString()) } catch (_: Exception) {}
    }

    @Synchronized
    fun clearTalk(talkKey: String) {
        root.remove(talkKey)
        try { file.writeText(root.toString()) } catch (_: Exception) {}
    }

    companion object { private const val MAX_MESSAGES = 10 } // 5往復
}
