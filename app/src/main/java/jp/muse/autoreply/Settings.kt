package jp.muse.autoreply

import android.content.Context
import android.content.SharedPreferences

/** APIキー1つ分の設定（キー＋そのキーで使うモデル名＋接続先URL（OpenAI互換用）） */
data class KeyEntry(val key: String, val model: String, val url: String = "")

/** 自動返信オフの時間帯（"HH:MM" 表記。日跨ぎ可） */
data class OffSlot(val start: String, val end: String)

/** キーワードルール（mode: skip=返信しない / fixed=定型文を返す） */
data class WordRule(val keyword: String, val mode: String, val text: String)

/** 設定の保持（SharedPreferences）。APIキーは端末内のみに保存する。 */
class Settings(context: Context) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var enabled: Boolean
        get() = prefs.getBoolean("enabled", true)
        set(v) = prefs.edit().putBoolean("enabled", v).apply()

    /** gemini / openai / claude（編集対象のAPIとしても使う） */
    var provider: String
        get() = prefs.getString("provider", "gemini") ?: "gemini"
        set(v) = prefs.edit().putString("provider", v).apply()

    /** 優先的に使うAPI（生成はここから試し、失敗したら他へフォールバック） */
    var primaryProvider: String
        get() = prefs.getString("primary_provider", null) ?: provider
        set(v) = prefs.edit().putString("primary_provider", v).apply()

    /** APIキーは複数登録できる（1行に1つ）。同じプロバイダ・同じモデルでも複数可 */
    fun apiKeys(provider: String): List<String> {
        val raw = prefs.getString("keys_$provider", null)
            ?: prefs.getString("key_$provider", "") // 旧形式（単一キー）からの移行
            ?: ""
        return raw.split("\n").map { it.trim() }.filter { it.isNotEmpty() }
    }
    fun apiKeysRaw(provider: String): String =
        (prefs.getString("keys_$provider", null)
            ?: prefs.getString("key_$provider", "") ?: "")
    fun setApiKeys(provider: String, raw: String) =
        prefs.edit().putString("keys_$provider", raw).apply()

    fun apiKey(provider: String): String = apiKeys(provider).firstOrNull() ?: ""

    /** APIキーごとのエントリ（キー＋モデル名＋URL） */
    fun keyEntries(provider: String): List<KeyEntry> {
        val raw = prefs.getString("entries_$provider", null)
        if (raw != null) {
            return raw.lines().mapNotNull { line ->
                val parts = line.split("\t")
                val k = parts.getOrNull(0)?.trim().orEmpty()
                if (k.isEmpty()) null else KeyEntry(
                    k,
                    fixModel(provider, parts.getOrNull(1)?.trim().orEmpty()),
                    parts.getOrNull(2)?.trim().orEmpty())
            }
        }
        // 移行：従来の「複数キー＋プロバイダ共通モデル」から変換
        val m = model(provider)
        return apiKeys(provider).map { KeyEntry(it, m) }
    }

    fun setKeyEntries(provider: String, entries: List<KeyEntry>) {
        val raw = entries.filter { it.key.isNotBlank() }
            .joinToString("\n") { "${it.key.trim()}\t${it.model.trim()}\t${it.url.trim()}" }
        prefs.edit().putString("entries_$provider", raw).apply()
    }

    /** OpenAI互換プロバイダの標準接続先URL（エントリ側が空ならこれを使う） */
    var customBaseUrl: String
        get() = prefs.getString("custom_base_url", "") ?: ""
        set(v) = prefs.edit().putString("custom_base_url", v).apply()

    /** キー単位の優先順位（entryId の並び順リスト。上から試す） */
    fun priorityOrder(): List<String> =
        (prefs.getString("priority_order", "") ?: "")
            .split("\n").map { it.trim() }.filter { it.isNotEmpty() }
    fun setPriorityOrder(order: List<String>) =
        prefs.edit().putString("priority_order", order.joinToString("\n")).apply()

    fun model(provider: String): String {
        val stored = prefs.getString("model_$provider", null)
        // 旧デフォルトのままなら、新デフォルト（API側おまかせエイリアス）に寄せる
        if (provider == "gemini" && stored == "gemini-3.5-flash-lite") return defaultModel(provider)
        if (provider == "claude" && stored == "claude-haiku-5.5") return defaultModel(provider)
        return stored ?: defaultModel(provider)
    }
    fun setModel(provider: String, model: String) =
        prefs.edit().putString("model_$provider", model).apply()

    /** 文体プロファイル（PCスクリプトで生成したテキストを貼る） */
    var styleProfile: String
        get() = prefs.getString("style_profile", "") ?: ""
        set(v) = prefs.edit().putString("style_profile", v).apply()

    /** 許可リスト（改行区切り）。空なら全トーク対象 */
    var allowListRaw: String
        get() = prefs.getString("allow_list", "") ?: ""
        set(v) = prefs.edit().putString("allow_list", v).apply()

    fun allowList(): List<String> =
        allowListRaw.split("\n", "、", ",").map { it.trim() }.filter { it.isNotEmpty() }

    /** LINEを前面で使っている間は返信しない */
    var skipWhenLineForeground: Boolean
        get() = prefs.getBoolean("skip_fg", true)
        set(v) = prefs.edit().putBoolean("skip_fg", v).apply()

    /** 使用中は返信しないアプリ（パッケージ名の集合。LINE以外を指定する） */
    fun muteApps(): Set<String> =
        (prefs.getString("mute_apps", "") ?: "")
            .split("\n").map { it.trim() }.filter { it.isNotEmpty() }.toSet()
    fun setMuteApps(apps: Set<String>) =
        prefs.edit().putString("mute_apps", apps.joinToString("\n")).apply()

    /** 候補を優先順位ではなく毎回ランダムに選ぶ */
    var randomSelection: Boolean
        get() = prefs.getBoolean("random_selection", false)
        set(v) = prefs.edit().putBoolean("random_selection", v).apply()

    /** 送信前ディレイ（生成後、2〜5秒ランダムに待ってから送る） */
    var sendDelay: Boolean
        get() = prefs.getBoolean("send_delay", true)
        set(v) = prefs.edit().putBoolean("send_delay", v).apply()

    /** 自動返信オフの時間帯 */
    fun offSlots(): List<OffSlot> =
        (prefs.getString("off_slots", "") ?: "").lines().mapNotNull { line ->
            val p = line.split("-")
            if (p.size == 2) OffSlot(p[0].trim(), p[1].trim()) else null
        }
    fun setOffSlots(slots: List<OffSlot>) =
        prefs.edit().putString("off_slots",
            slots.joinToString("\n") { "${it.start}-${it.end}" }).apply()

    /** いまが自動返信オフの時間帯かどうか */
    fun isInOffSlotNow(): Boolean {
        val cal = java.util.Calendar.getInstance()
        val now = cal.get(java.util.Calendar.HOUR_OF_DAY) * 60 +
            cal.get(java.util.Calendar.MINUTE)
        return offSlots().any { s ->
            val st = parseHm(s.start); val en = parseHm(s.end)
            if (st < 0 || en < 0 || st == en) false
            else if (st < en) now in st until en
            else now >= st || now < en // 日跨ぎ
        }
    }

    /** キーワードルール */
    fun wordRules(): List<WordRule> =
        (prefs.getString("word_rules", "") ?: "").lines().mapNotNull { line ->
            val p = line.split("\t")
            val kw = p.getOrNull(0)?.trim().orEmpty()
            if (kw.isEmpty()) null
            else WordRule(kw, p.getOrNull(1)?.trim() ?: "skip", p.getOrNull(2) ?: "")
        }
    fun setWordRules(rules: List<WordRule>) =
        prefs.edit().putString("word_rules",
            rules.filter { it.keyword.isNotBlank() }
                .joinToString("\n") {
                    "${it.keyword.trim()}\t${it.mode}\t${it.text.replace("\n", " ")}"
                }).apply()

    // --- 候補の失敗記録と前回の勝者（候補の並び替えに使う） ---
    fun failedMap(): Map<String, Long> =
        (prefs.getString("failed_map", "") ?: "").lines().mapNotNull { line ->
            val t = line.lastIndexOf('\t')
            if (t < 0) null
            else line.substring(0, t) to
                (line.substring(t + 1).toLongOrNull() ?: return@mapNotNull null)
        }.toMap()
    fun recordFailure(key: String) {
        val m = failedMap().toMutableMap(); m[key] = System.currentTimeMillis()
        saveFailedMap(m)
    }
    fun clearFailure(key: String) {
        val m = failedMap().toMutableMap()
        if (m.remove(key) != null) saveFailedMap(m)
    }
    private fun saveFailedMap(m: Map<String, Long>) =
        prefs.edit().putString("failed_map",
            m.entries.joinToString("\n") { "${it.key}\t${it.value}" }).apply()

    /** 直前の生成で選ばれたモデル名（ランダム選出時の重複回避用） */
    var lastWinnerModel: String
        get() = prefs.getString("last_winner_model", "") ?: ""
        set(v) = prefs.edit().putString("last_winner_model", v).apply()

    private fun parseHm(s: String): Int {
        val p = s.trim().split(":")
        if (p.size != 2) return -1
        val h = p[0].toIntOrNull() ?: return -1
        val m = p[1].toIntOrNull() ?: return -1
        return if (h in 0..23 && m in 0..59) h * 60 + m else -1
    }

    // --- 接続状態（サービスが書き、ホーム画面が読む） ---
    var lastConnectedAt: Long
        get() = prefs.getLong("last_connected", 0L)
        set(v) = prefs.edit().putLong("last_connected", v).apply()

    var lastDisconnectedAt: Long
        get() = prefs.getLong("last_disconnected", 0L)
        set(v) = prefs.edit().putLong("last_disconnected", v).apply()

    fun isConnected(): Boolean = lastConnectedAt > 0 && lastConnectedAt >= lastDisconnectedAt

    companion object {
        fun defaultModel(provider: String): String = when (provider) {
            "openai" -> "gpt-5.6-luna"
            "claude" -> "claude-haiku-5-5"
            "custom" -> ""
            // gemini はエイリアス指定：実際に使われるモデルは Google 側が決める（最新に寄る）
            else -> "gemini-flash-latest"
        }
        val PROVIDERS = listOf("gemini", "openai", "claude", "custom")
        fun providerLabel(provider: String): String = when (provider) {
            "openai" -> "OpenAI"
            "claude" -> "Claude"
            "custom" -> "OpenAI互換"
            else -> "Gemini"
        }

        /** 優先順位リストで使うエントリの識別子（プロバイダ＋キー＋モデル名（未加工）） */
        fun entryId(provider: String, entry: KeyEntry): String =
            provider + "\u0001" + entry.key + "\u0001" + entry.model

        /** 旧表記のモデル名を正しい表記に直す（Claude の 5.5 → 5-5） */
        fun fixModel(provider: String, model: String): String =
            if (provider == "claude" && model == "claude-haiku-5.5") "claude-haiku-5-5" else model
    }
}
