package jp.muse.autoreply

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * 返信履歴（元のアプリの ReplyHistoryStore 相当）。
 * 実際に送信した返信を「時刻・相手・受信文・返信文・モード」で残す。統計タブで表示する。
 * モードは AI返信なら使ったモデルの表示名、キーワード定型文なら「定型文」。
 */
object ReplyHistoryStore {

    data class Entry(
        val timestampMillis: Long,
        val senderName: String,
        val incomingMessage: String,
        val replyText: String,
        val mode: String,
    )

    private const val PREFS_NAME = "reply_history"
    private const val KEY_ENTRIES = "entries"
    private const val MAX_ENTRIES = 200

    @Synchronized
    fun add(context: Context, entry: Entry) {
        try {
            val entries = readAll(context).toMutableList()
            entries.add(0, entry)
            write(context, entries.take(MAX_ENTRIES))
        } catch (_: Exception) {
            // 履歴の記録失敗で返信処理を止めない
        }
    }

    @Synchronized
    fun readAll(context: Context): List<Entry> {
        return try {
            val raw = prefs(context).getString(KEY_ENTRIES, null) ?: return emptyList()
            val arr = JSONArray(raw)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                Entry(
                    timestampMillis = o.optLong("ts"),
                    senderName = o.optString("sender"),
                    incomingMessage = o.optString("incoming"),
                    replyText = o.optString("reply"),
                    mode = o.optString("mode"),
                )
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    @Synchronized
    fun clear(context: Context) {
        try {
            prefs(context).edit().remove(KEY_ENTRIES).apply()
        } catch (_: Exception) {
        }
    }

    private fun write(context: Context, entries: List<Entry>) {
        val arr = JSONArray()
        entries.forEach { e ->
            arr.put(
                JSONObject()
                    .put("ts", e.timestampMillis)
                    .put("sender", e.senderName)
                    .put("incoming", e.incomingMessage)
                    .put("reply", e.replyText)
                    .put("mode", e.mode)
            )
        }
        prefs(context).edit().putString(KEY_ENTRIES, arr.toString()).apply()
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
}
