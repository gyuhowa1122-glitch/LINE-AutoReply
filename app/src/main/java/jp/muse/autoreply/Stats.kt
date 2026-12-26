package jp.muse.autoreply

import android.content.Context
import android.content.SharedPreferences
import java.time.LocalDate

/**
 * 利用統計（相手別の返信数・APIリクエスト数・モデル別の使用回数）。
 * 日別のバケットで端末内にだけ保存し、期間（今日／1週間／1ヶ月／半年／1年／累計）で集計する。
 * AiClient / ReplyService が記録し、ホームと統計タブが読む。
 * init されていない間は記録しない（安全側）。
 */
object Stats {
    private var prefs: SharedPreferences? = null
    private var cache: MutableMap<String, DayData>? = null

    class DayData(
        var requests: Int = 0,
        var replies: Int = 0,
        val talks: MutableMap<String, Int> = mutableMapOf(),
        val modelUses: MutableMap<String, Int> = mutableMapOf(),
        val modelRequests: MutableMap<String, Int> = mutableMapOf(),
    )

    data class PeriodStats(
        val totalRequests: Long,
        val totalReplies: Long,
        /** 相手名 → 返信数（多い順） */
        val talkReplies: List<Pair<String, Int>>,
        /** (provider, model, 使用回数)（多い順） */
        val modelUses: List<Triple<String, String, Int>>,
        /** "provider\u0001model" → リクエスト数 */
        val modelRequests: Map<String, Int>,
        /** 期間内に記録のある日数 */
        val activeDays: Int,
    )

    fun init(context: Context) {
        if (prefs == null) {
            prefs = context.applicationContext
                .getSharedPreferences("stats", Context.MODE_PRIVATE)
        }
    }

    // --- 記録 ---

    /** APIリクエストを1回叩いた（候補の試行1回＝1回。思考オフ再試行も別に数える） */
    @Synchronized
    fun addRequest(provider: String, model: String) {
        val day = today() ?: return
        day.requests++
        val k = key(provider, model)
        day.modelRequests[k] = (day.modelRequests[k] ?: 0) + 1
        save()
    }

    /** モデルが実際に返信生成に使われた（成功した） */
    @Synchronized
    fun addModelUse(provider: String, model: String) {
        val day = today() ?: return
        val k = key(provider, model)
        day.modelUses[k] = (day.modelUses[k] ?: 0) + 1
        save()
    }

    /** 相手への返信が1件送信できた */
    @Synchronized
    fun addReply(talk: String) {
        val day = today() ?: return
        day.replies++
        val name = sanitize(talk).ifBlank { "（不明）" }
        day.talks[name] = (day.talks[name] ?: 0) + 1
        save()
    }

    // --- 集計 ---

    /**
     * 期間で集計する。windowDays は「今日を含む日数」（1=今日、7=1週間、30=1ヶ月、
     * 182=半年、365=1年）。null なら累計（全期間）。
     */
    @Synchronized
    fun statsFor(windowDays: Int?): PeriodStats {
        val all = load() ?: return PeriodStats(0, 0, emptyList(), emptyList(), emptyMap(), 0)
        val todayDate = LocalDate.now()
        val from = if (windowDays == null) null
            else todayDate.minusDays((windowDays - 1).toLong())
        var req = 0L
        var rep = 0L
        var active = 0
        val talks = mutableMapOf<String, Int>()
        val uses = mutableMapOf<String, Int>()
        val reqs = mutableMapOf<String, Int>()
        for ((dateStr, d) in all) {
            if (from != null) {
                val date = runCatching { LocalDate.parse(dateStr) }.getOrNull() ?: continue
                if (date.isBefore(from)) continue
            }
            active++
            req += d.requests
            rep += d.replies
            for ((k, v) in d.talks) talks[k] = (talks[k] ?: 0) + v
            for ((k, v) in d.modelUses) uses[k] = (uses[k] ?: 0) + v
            for ((k, v) in d.modelRequests) reqs[k] = (reqs[k] ?: 0) + v
        }
        return PeriodStats(
            totalRequests = req,
            totalReplies = rep,
            talkReplies = talks.entries.sortedByDescending { it.value }
                .map { it.key to it.value },
            modelUses = uses.entries.sortedByDescending { it.value }.map { e ->
                val parts = e.key.split("\u0001", limit = 2)
                Triple(parts.getOrNull(0) ?: "", parts.getOrNull(1) ?: "", e.value)
            },
            modelRequests = reqs,
            activeDays = active,
        )
    }

    @Synchronized
    fun reset() {
        cache = mutableMapOf()
        prefs?.edit()?.clear()?.apply()
    }

    fun key(provider: String, model: String): String = provider + "\u0001" + model

    // --- 内部（読み込み・保存・移行） ---

    private fun today(): DayData? {
        val all = load() ?: return null
        return all.getOrPut(LocalDate.now().toString()) { DayData() }
    }

    @Synchronized
    private fun load(): MutableMap<String, DayData>? {
        cache?.let { return it }
        val p = prefs ?: return null
        val raw = p.getString("daily_v2", null)
        val map: MutableMap<String, DayData> =
            if (raw != null) parseDaily(raw) else mutableMapOf()
        if (raw == null) migrateLegacy(p, map)
        cache = map
        return map
    }

    private fun save() {
        val p = prefs ?: return
        val map = cache ?: return
        p.edit().putString("daily_v2", serializeDaily(map)).apply()
    }

    /** v0.14.0 の累計カウンタ（旧形式）を、今日のバケットへ寄せて引き継ぐ */
    private fun migrateLegacy(p: SharedPreferences, map: MutableMap<String, DayData>) {
        val totalReq = p.getLong("total_requests", 0)
        val totalRep = p.getLong("total_replies", 0)
        val hasLegacy = totalReq > 0 || totalRep > 0 ||
            p.contains("model_requests") || p.contains("model_uses") ||
            p.contains("talk_replies")
        if (!hasLegacy) return
        val day = map.getOrPut(LocalDate.now().toString()) { DayData() }
        day.requests += totalReq.toInt()
        day.replies += totalRep.toInt()
        for ((k, v) in readLegacyMap(p, "talk_replies")) day.talks[k] = (day.talks[k] ?: 0) + v
        for ((k, v) in readLegacyMap(p, "model_uses")) day.modelUses[k] = (day.modelUses[k] ?: 0) + v
        for ((k, v) in readLegacyMap(p, "model_requests")) day.modelRequests[k] = (day.modelRequests[k] ?: 0) + v
        p.edit()
            .putString("daily_v2", serializeDaily(map))
            .remove("total_requests").remove("total_replies")
            .remove("model_requests").remove("model_uses").remove("talk_replies")
            .apply()
    }

    private fun readLegacyMap(p: SharedPreferences, name: String): Map<String, Int> =
        (p.getString(name, "") ?: "").lines().mapNotNull { line ->
            val t = line.lastIndexOf('\t')
            if (t < 0) null
            else line.substring(0, t) to (line.substring(t + 1).toIntOrNull() ?: return@mapNotNull null)
        }.toMap()

    private fun sanitize(s: String): String =
        s.replace('\u0001', ' ').replace('\u0002', ' ').replace('\u0003', ' ')
            .replace('\t', ' ').replace('\n', ' ').trim()

    // --- 日別バケットのシリアライズ（純粋関数。ハーネスで検証する） ---
    // 1行 = 日付 \t リクエスト総数 \t 返信総数 \t 相手別 \t モデル使用 \t モデル別リクエスト
    // 内側のマップは「キー\u0002数」を \u0003 区切りで並べる

    fun serializeDaily(map: Map<String, DayData>): String =
        map.entries.sortedBy { it.key }.joinToString("\n") { (date, d) ->
            listOf(
                date,
                d.requests.toString(),
                d.replies.toString(),
                encodeMap(d.talks),
                encodeMap(d.modelUses),
                encodeMap(d.modelRequests),
            ).joinToString("\t")
        }

    fun parseDaily(raw: String): MutableMap<String, DayData> {
        val out = mutableMapOf<String, DayData>()
        for (line in raw.lines()) {
            if (line.isBlank()) continue
            val p = line.split("\t")
            val date = p.getOrNull(0)?.trim().orEmpty()
            if (date.isEmpty()) continue
            out[date] = DayData(
                requests = p.getOrNull(1)?.toIntOrNull() ?: 0,
                replies = p.getOrNull(2)?.toIntOrNull() ?: 0,
                talks = decodeMap(p.getOrNull(3)),
                modelUses = decodeMap(p.getOrNull(4)),
                modelRequests = decodeMap(p.getOrNull(5)),
            )
        }
        return out
    }

    private fun encodeMap(m: Map<String, Int>): String =
        m.entries.joinToString("\u0003") { "${it.key}\u0002${it.value}" }

    private fun decodeMap(s: String?): MutableMap<String, Int> {
        val out = mutableMapOf<String, Int>()
        if (s.isNullOrEmpty()) return out
        for (part in s.split("\u0003")) {
            val i = part.lastIndexOf('\u0002')
            if (i < 0) continue
            val v = part.substring(i + 1).toIntOrNull() ?: continue
            out[part.substring(0, i)] = v
        }
        return out
    }
}
