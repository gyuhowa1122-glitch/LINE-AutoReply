package harness

import android.content.Context
import jp.muse.autoreply.Stats
import java.time.LocalDate

private var failures = 0
private fun check(name: String, cond: Boolean, detail: String = "") {
    if (cond) println("PASS: $name")
    else { println("FAIL: $name $detail"); failures++ }
}
private fun eq(name: String, actual: Any?, expected: Any?) =
    check(name, actual == expected, "(expected=$expected actual=$actual)")

fun main(args: Array<String>) {
    when (args.getOrNull(0)) {
        "roundtrip" -> roundtrip()
        "aggregate" -> aggregate()
        "record" -> record()
        "migrate" -> migrate()
        "reset" -> resetScenario()
        else -> { println("unknown scenario"); failures++ }
    }
    if (failures > 0) kotlin.system.exitProcess(1)
    println("ALL CHECKS PASSED")
}

/** シリアライズ往復 */
private fun roundtrip() {
    val map = mutableMapOf(
        "2026-11-20" to Stats.DayData(
            requests = 5, replies = 2,
            talks = mutableMapOf("田中" to 1, "佐藤" to 1),
            modelUses = mutableMapOf("gemini\u0001gemini-flash-latest" to 2),
            modelRequests = mutableMapOf("gemini\u0001gemini-flash-latest" to 4, "custom\u0001openai/gpt-oss-120b" to 1),
        ),
        "2026-11-21" to Stats.DayData(requests = 1, replies = 0),
    )
    val back = Stats.parseDaily(Stats.serializeDaily(map))
    eq("days", back.keys, map.keys)
    val d = back.getValue("2026-11-20")
    eq("req", d.requests, 5)
    eq("rep", d.replies, 2)
    eq("talks", d.talks, map.getValue("2026-11-20").talks)
    eq("uses", d.modelUses, map.getValue("2026-11-20").modelUses)
    eq("reqs", d.modelRequests, map.getValue("2026-11-20").modelRequests)
    eq("empty day req", back.getValue("2026-11-21").requests, 1)
    eq("empty parse", Stats.parseDaily("").size, 0)
}

/** 期間集計（相対日付で種をまく） */
private fun aggregate() {
    val ctx = Context()
    val today = LocalDate.now()
    fun day(daysAgo: Long, req: Int, rep: Int, talk: Pair<String, Int>?, use: Int) =
        (today.minusDays(daysAgo).toString()) to Stats.DayData(
            requests = req, replies = rep,
            talks = if (talk != null) mutableMapOf(talk.first to talk.second) else mutableMapOf(),
            modelUses = if (use > 0) mutableMapOf("gemini\u0001m1" to use) else mutableMapOf(),
            modelRequests = mutableMapOf("gemini\u0001m1" to req),
        )
    val seed = mutableMapOf(
        day(0, 10, 3, "田中" to 3, 3),      // 今日
        day(3, 20, 5, "田中" to 5, 4),      // 1週間以内
        day(10, 30, 7, "佐藤" to 7, 6),     // 1ヶ月以内
        day(40, 40, 9, "田中" to 9, 8),     // 半年以内
        day(200, 50, 11, "佐藤" to 11, 10), // 1年以内
        day(400, 60, 13, "田中" to 13, 12), // 累計のみ
    )
    val prefs = ctx.getSharedPreferences("stats", 0) as android.content.FakePrefs
    prefs.map["daily_v2"] = Stats.serializeDaily(seed)
    Stats.init(ctx)

    eq("今日 req", Stats.statsFor(1).totalRequests, 10L)
    eq("今日 rep", Stats.statsFor(1).totalReplies, 3L)
    eq("1週間 req", Stats.statsFor(7).totalRequests, 30L)
    eq("1週間 rep", Stats.statsFor(7).totalReplies, 8L)
    eq("1ヶ月 req", Stats.statsFor(30).totalRequests, 60L)
    eq("半年 req", Stats.statsFor(182).totalRequests, 100L)
    eq("1年 req", Stats.statsFor(365).totalRequests, 150L)
    eq("累計 req", Stats.statsFor(null).totalRequests, 210L)
    eq("累計 rep", Stats.statsFor(null).totalReplies, 48L)
    val talks = Stats.statsFor(null).talkReplies.toMap()
    eq("田中 累計", talks["田中"], 30)
    eq("佐藤 累計", talks["佐藤"], 18)
    eq("1週間 田中", Stats.statsFor(7).talkReplies.toMap()["田中"], 8)
    val uses = Stats.statsFor(null).modelUses
    eq("モデル使用 累計", uses.firstOrNull()?.third, 43)
    eq("モデルreq 累計", Stats.statsFor(null).modelRequests["gemini\u0001m1"], 210)
    eq("activeDays 累計", Stats.statsFor(null).activeDays, 6)
    eq("activeDays 1週間", Stats.statsFor(7).activeDays, 2)
}

/** 記録API（今日のバケットに積まれる） */
private fun record() {
    val ctx = Context()
    Stats.init(ctx)
    Stats.addRequest("gemini", "gemini-flash-latest")
    Stats.addRequest("gemini", "gemini-flash-latest")
    Stats.addRequest("custom", "openai/gpt-oss-120b")
    Stats.addModelUse("gemini", "gemini-flash-latest")
    Stats.addReply("田中")
    Stats.addReply("田中")
    Stats.addReply("佐藤")
    val s = Stats.statsFor(1)
    eq("req", s.totalRequests, 3L)
    eq("rep", s.totalReplies, 3L)
    eq("田中", s.talkReplies.toMap()["田中"], 2)
    eq("uses", s.modelUses.firstOrNull()?.third, 1)
    eq("modelReq gemini", s.modelRequests["gemini\u0001gemini-flash-latest"], 2)
    eq("modelReq custom", s.modelRequests["custom\u0001openai/gpt-oss-120b"], 1)
    // 永続化されているか（生データを読み直して確認）
    val prefs = ctx.fakePrefs("stats")!!
    val raw = prefs.map["daily_v2"] as String
    val parsed = Stats.parseDaily(raw)
    eq("persisted days", parsed.size, 1)
    eq("persisted req", parsed.values.first().requests, 3)
}

/** v0.14.0 旧形式からの移行 */
private fun migrate() {
    val ctx = Context()
    val prefs = ctx.getSharedPreferences("stats", 0) as android.content.FakePrefs
    prefs.map["total_requests"] = 10L
    prefs.map["total_replies"] = 4L
    prefs.map["talk_replies"] = "田中\t3\n佐藤\t1"
    prefs.map["model_uses"] = "gemini\u0001gemini-flash-latest\t4"
    prefs.map["model_requests"] = "gemini\u0001gemini-flash-latest\t9"
    Stats.init(ctx)
    val s = Stats.statsFor(null)
    eq("req", s.totalRequests, 10L)
    eq("rep", s.totalReplies, 4L)
    eq("田中", s.talkReplies.toMap()["田中"], 3)
    eq("uses", s.modelUses.firstOrNull()?.third, 4)
    eq("modelReq", s.modelRequests["gemini\u0001gemini-flash-latest"], 9)
    check("旧キー削除", !prefs.map.containsKey("total_requests"))
    check("新形式あり", prefs.map.containsKey("daily_v2"))
    // 移行後に記録を足しても壊れない
    Stats.addReply("田中")
    eq("移行後 田中", Stats.statsFor(null).talkReplies.toMap()["田中"], 4)
}

/** リセット */
private fun resetScenario() {
    val ctx = Context()
    Stats.init(ctx)
    Stats.addRequest("gemini", "m")
    Stats.addReply("田中")
    Stats.reset()
    val s = Stats.statsFor(null)
    eq("req 0", s.totalRequests, 0L)
    eq("rep 0", s.totalReplies, 0L)
    eq("talks 空", s.talkReplies.size, 0)
}
