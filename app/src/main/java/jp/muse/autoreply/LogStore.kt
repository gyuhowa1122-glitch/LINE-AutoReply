package jp.muse.autoreply

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** ログの永続化（アプリ内ファイルに追記。最大300行を保持） */
object LogStore {
    private const val MAX_LINES = 300
    private val fmt = SimpleDateFormat("MM/dd HH:mm", Locale.JAPAN)

    @Synchronized
    fun add(context: Context, message: String) {
        try {
            val file = File(context.filesDir, "reply-log.txt")
            val line = "${fmt.format(Date())} $message"
            val lines = if (file.exists()) file.readLines().toMutableList() else mutableListOf()
            lines.add(line)
            while (lines.size > MAX_LINES) lines.removeAt(0)
            file.writeText(lines.joinToString("\n") + "\n")
        } catch (_: Exception) {
            // ログ失敗で本体を止めない
        }
    }

    fun read(context: Context): List<String> {
        val file = File(context.filesDir, "reply-log.txt")
        return if (file.exists()) file.readLines().filter { it.isNotBlank() }.asReversed()
        else emptyList()
    }

    fun clear(context: Context) {
        try { File(context.filesDir, "reply-log.txt").delete() } catch (_: Exception) {}
    }
}
