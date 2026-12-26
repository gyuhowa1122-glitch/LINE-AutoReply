package jp.muse.autoreply

import org.json.JSONArray
import org.json.JSONObject
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

data class ChatMessage(val role: String, val text: String) // role: user / assistant

/** 生成の試行候補（プロバイダ×キー×モデル×接続先URL）。優先順に並べる */
data class AiAttempt(val provider: String, val apiKey: String, val model: String, val url: String = "")

/** 複数AIサービスへの共通の生成クライアント（依存ゼロ: HttpURLConnection + org.json） */
object AiClient {

    // モデルごとに「効いた思考オフ指定」を覚えておく（プロセス内のみ）。
    // 思考オフ指定がパラメータ拒否されるモデルでは、拒否→通常指定の再試行で
    // 1回の生成に2リクエストかかってしまうため、成功した指定を次回から先に試す。
    private val geminiThinkingCache = ConcurrentHashMap<String, Int>()
    private val plainFirstCache = ConcurrentHashMap<String, Boolean>()

    /**
     * 設定から試行候補を作る。
     * キー単位の優先順位リスト（設定）があればその順、なければ
     * 優先API → そのキーの複数 → 他のAPI の順。
     */
    fun buildAttempts(settings: Settings): List<AiAttempt> {
        val order = listOf(settings.primaryProvider) +
            Settings.PROVIDERS.filter { it != settings.primaryProvider }
        val natural = mutableListOf<Pair<AiAttempt, String>>() // attempt と 優先順位用ID
        for (p in order) {
            for (e in settings.keyEntries(p)) {
                val url = if (p == "custom") e.url.ifBlank { settings.customBaseUrl } else ""
                natural.add(
                    AiAttempt(p, e.key, e.model.ifBlank { Settings.defaultModel(p) }, url)
                        to Settings.entryId(p, e))
            }
        }
        val prio = settings.priorityOrder()
        var list: List<AiAttempt> = when {
            settings.randomSelection -> natural.map { it.first }.shuffled()
            prio.isEmpty() -> natural.map { it.first }
            else -> natural.sortedBy { (_, id) ->
                val i = prio.indexOf(id); if (i < 0) Int.MAX_VALUE else i
            }.map { it.first }
        }
        // 失敗クールダウン: 直近30分に失敗した候補は後ろへ（最後の手段としては残す）
        val fails = settings.failedMap()
        if (fails.isNotEmpty()) {
            val now = System.currentTimeMillis()
            val (cooling, fresh) = list.partition { a ->
                fails[attemptKey(a)]?.let { now - it < FAIL_COOLDOWN_MS } == true
            }
            list = fresh + cooling
        }
        // ランダム時: 直前に選ばれたモデル（同名すべて。キー違いの同モデルも含む）は後ろへ
        if (settings.randomSelection && settings.lastWinnerModel.isNotBlank()) {
            val last = settings.lastWinnerModel
            val (same, diff) = list.partition { it.model == last }
            list = diff + same
        }
        return list
    }

    /** 候補の識別キー（失敗記録用） */
    fun attemptKey(a: AiAttempt): String =
        a.provider + "\u0001" + a.apiKey + "\u0001" + a.model + "\u0001" + a.url

    private const val FAIL_COOLDOWN_MS = 30 * 60 * 1000L

    /** 返信末尾に付けるモデル表示。
     *  OpenAI互換は google/ や qwen/ のようなメーカー接頭辞と :free を落とす。
     *  Gemini は gemini の部分も落として短くする */
    fun displayModel(provider: String, model: String): String {
        val bare = model.substringAfterLast("/").removeSuffix(":free")
        if (provider != "gemini") return bare
        var m = bare.removePrefix("gemini-").removePrefix("gemini")
        // 例: 4-hydrogen → "4 hydrogen"（3.5-flash-lite のような複合名はそのまま）
        val single = Regex("""^(\d+(?:\.\d+)?)-([a-z]+)$""").find(m)
        if (single != null) m = "${single.groupValues[1]} ${single.groupValues[2]}"
        return m
    }

    /** ベースURLから実際に叩くエンドポイントを作る（末尾が /chat/completions ならそのまま）。
     *  URL欄に空白区切りで余分な文字列が混ざっていても、先頭のURLだけを使う */
    fun endpointFor(baseUrl: String): String {
        val first = baseUrl.trim().split(Regex("\\s+")).firstOrNull().orEmpty()
        val base = first.trimEnd('/')
        return if (base.endsWith("/chat/completions")) base else "$base/chat/completions"
    }

    fun suffixFor(attempt: AiAttempt): String =
        "（${displayModel(attempt.provider, attempt.model)}）"

    /** 失敗したら次の候補へ自動でフォールバックする生成。
     *  settings を渡すと、失敗候補の記録と前回勝者モデルの記録も行う */
    fun generateWithFallback(
        attempts: List<AiAttempt>,
        systemPrompt: String,
        history: List<ChatMessage>,
        userText: String,
        onFail: (AiAttempt, Exception, Long) -> Unit = { _, _, _ -> },
        onSuccess: (AiAttempt, Long, Long) -> Unit = { _, _, _ -> },
        settings: Settings? = null,
    ): Pair<String, AiAttempt> {
        require(attempts.isNotEmpty()) { "APIキーが未設定です" }
        var last: Exception? = null
        val totalStart = System.currentTimeMillis()
        for (a in attempts) {
            val start = System.currentTimeMillis()
            try {
                val text = generate(a.provider, a.apiKey, a.model, systemPrompt, history, userText, a.url)
                // 空の結果は成功扱いにしない（推論モデルがトークン上限を推論で使い切ると本文が空になる）
                if (text.isBlank()) throw IllegalStateException("生成結果が空でした")
                settings?.clearFailure(attemptKey(a))
                settings?.lastWinnerModel = a.model
                Stats.addModelUse(a.provider, a.model)
                onSuccess(a, System.currentTimeMillis() - start, System.currentTimeMillis() - totalStart)
                return text to a
            } catch (e: Exception) {
                last = e
                settings?.recordFailure(attemptKey(a))
                onFail(a, e, System.currentTimeMillis() - start)
            }
        }
        throw last ?: IllegalStateException("生成に失敗しました")
    }

    fun generate(
        provider: String,
        apiKey: String,
        model: String,
        systemPrompt: String,
        history: List<ChatMessage>,
        userText: String,
        url: String = "",
    ): String {
        require(apiKey.isNotBlank()) { "APIキーが未設定です" }
        if (provider == "custom") require(url.isNotBlank()) { "接続先URLが未設定です" }
        val messages = history + ChatMessage("user", userText)
        // 笑笑を入れるかはコード側で決める（約25%）。プロンプト任せだと確率が安定しない
        val laugh = kotlin.random.Random.nextInt(4) == 0
        val sys = if (laugh) systemPrompt +
            "\n\n【この返信だけの追加指示】楽しそうな感情を出すため、文末か文中に「笑笑」を入れること。"
        else systemPrompt
        val raw = when (provider) {
            "openai" -> callOpenAi("openai", apiKey, model, sys, messages)
            "custom" -> callOpenAi("custom", apiKey, model, sys, messages, url)
            "claude" -> callClaude(apiKey, model, sys, messages)
            else -> callGemini(apiKey, model, sys, messages)
        }
        var result = raw.trim().trim('"', '「', '」').trim()
        if (laugh && result.isNotBlank() && !result.contains("笑")) result += "笑笑"
        return result
    }

    private fun postJson(url: String, headers: Map<String, String>, body: JSONObject): JSONObject {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.requestMethod = "POST"
        // 候補1つに7秒程度以上かけない（接続3秒・読み取り7秒）。超えたら例外でフォールバックへ
        conn.connectTimeout = 3_000
        conn.readTimeout = 7_000
        conn.doOutput = true
        conn.setRequestProperty("Content-Type", "application/json")
        headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
        OutputStreamWriter(conn.outputStream, "UTF-8").use { it.write(body.toString()) }
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val text = stream?.bufferedReader()?.readText() ?: ""
        if (code !in 200..299) {
            throw IllegalStateException("APIエラー($code): ${text.take(200)}")
        }
        return JSONObject(text)
    }

    private fun callGemini(apiKey: String, model: String, system: String, messages: List<ChatMessage>): String {
        // 自動返信に思考（推論）は不要で遅さの主因になるため、思考オフで試す。
        // モデルごとに受け付ける指定が違うので段階的に試す:
        // 両方 → thinkingLevelのみ → thinkingBudgetのみ → 指定なし。
        // パラメータ拒否（HTTP 4xx）のときだけ次の指定へ進み、タイムアウト等はフォールバックに任せる
        // 前回成功した指定を最初に試す（拒否→別指定の往復でリクエストが2倍になるのを防ぐ）
        val cached = geminiThinkingCache[model]
        val modes = if (cached != null) {
            listOf(cached) + listOf(2, 1, 0, -1).filter { it != cached }
        } else {
            listOf(2, 1, 0, -1)
        }
        var last: Exception? = null
        for (mode in modes) {
            try {
                Stats.addRequest("gemini", model)
                val result = callGeminiOnce(apiKey, model, system, messages, mode)
                geminiThinkingCache[model] = mode
                return result
            } catch (e: IllegalStateException) {
                if (e.message?.startsWith("APIエラー(4") == true) { last = e; continue }
                throw e
            }
        }
        throw last ?: IllegalStateException("生成に失敗しました")
    }

    private fun callGeminiOnce(
        apiKey: String, model: String, system: String, messages: List<ChatMessage>,
        thinkingMode: Int, // 2=両方, 1=thinkingLevelのみ, 0=thinkingBudgetのみ, -1=指定なし
    ): String {
        val contents = JSONArray()
        for (m in messages) {
            contents.put(JSONObject()
                .put("role", if (m.role == "assistant") "model" else "user")
                .put("parts", JSONArray().put(JSONObject().put("text", m.text))))
        }
        val gen = JSONObject()
            .put("maxOutputTokens", 300)
            .put("temperature", 0.7)
        if (thinkingMode >= 0) {
            val tc = JSONObject()
            if (thinkingMode == 2 || thinkingMode == 0) tc.put("thinkingBudget", 0)
            if (thinkingMode == 2 || thinkingMode == 1) tc.put("thinkingLevel", "minimal")
            gen.put("thinkingConfig", tc)
        }
        val body = JSONObject()
            .put("system_instruction", JSONObject()
                .put("parts", JSONArray().put(JSONObject().put("text", system))))
            .put("contents", contents)
            .put("generationConfig", gen)
        val res = postJson(
            "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent",
            mapOf("x-goog-api-key" to apiKey), body)
        val parts = res.getJSONArray("candidates").getJSONObject(0)
            .getJSONObject("content").getJSONArray("parts")
        val sb = StringBuilder()
        for (i in 0 until parts.length()) sb.append(parts.getJSONObject(i).optString("text"))
        return sb.toString()
    }

    private fun callOpenAi(
        provider: String,
        apiKey: String, model: String, system: String, messages: List<ChatMessage>,
        baseUrl: String = "https://api.openai.com/v1",
    ): String {
        // Gemini と同じく、まず推論オフで試し、パラメータ拒否（HTTP 4xx）のときだけ通常指定で再試行
        // 前回成功した指定を最初に試す（毎回拒否→再試行でリクエストが2倍になるのを防ぐ）
        val key = provider + "\u0001" + model
        val order = if (plainFirstCache[key] == true) listOf(false, true) else listOf(true, false)
        var last: Exception? = null
        for (off in order) {
            try {
                Stats.addRequest(provider, model)
                val result = callOpenAiOnce(apiKey, model, system, messages, baseUrl, reasoningOff = off)
                plainFirstCache[key] = !off
                return result
            } catch (e: IllegalStateException) {
                if (e.message?.startsWith("APIエラー(4") == true) { last = e; continue }
                throw e
            }
        }
        throw last ?: IllegalStateException("生成に失敗しました")
    }

    private fun callOpenAiOnce(
        apiKey: String, model: String, system: String, messages: List<ChatMessage>,
        baseUrl: String, reasoningOff: Boolean,
    ): String {
        val arr = JSONArray()
        arr.put(JSONObject().put("role", "system").put("content", system))
        for (m in messages) arr.put(JSONObject().put("role", m.role).put("content", m.text))
        val body = JSONObject()
            .put("model", model)
            .put("messages", arr)
            .put("max_tokens", 300)
        if (reasoningOff) {
            body.put("reasoning_effort", "none")
            body.put("reasoning", JSONObject().put("effort", "none")) // OpenRouter形式も併記
        }
        val res = postJson(endpointFor(baseUrl), mapOf("Authorization" to "Bearer $apiKey"), body)
        // content が JSON null のモデルがある（getString だと文字列 "null" になるので optString で読む）
        return res.getJSONArray("choices").getJSONObject(0)
            .getJSONObject("message").optString("content")
    }

    private fun callClaude(apiKey: String, model: String, system: String, messages: List<ChatMessage>): String {
        // まず思考オフで試し、パラメータ拒否（HTTP 4xx）のときだけ通常指定で再試行
        // （思考が常時ONで切れない上位モデル等）
        // 前回成功した指定を最初に試す（毎回拒否→再試行でリクエストが2倍になるのを防ぐ）
        val key = "claude\u0001" + model
        val order = if (plainFirstCache[key] == true) listOf(false, true) else listOf(true, false)
        var last: Exception? = null
        for (off in order) {
            try {
                Stats.addRequest("claude", model)
                val result = callClaudeOnce(apiKey, model, system, messages, thinkingOff = off)
                plainFirstCache[key] = !off
                return result
            } catch (e: IllegalStateException) {
                if (e.message?.startsWith("APIエラー(4") == true) { last = e; continue }
                throw e
            }
        }
        throw last ?: IllegalStateException("生成に失敗しました")
    }

    private fun callClaudeOnce(
        apiKey: String, model: String, system: String, messages: List<ChatMessage>,
        thinkingOff: Boolean,
    ): String {
        val arr = JSONArray()
        for (m in messages) arr.put(JSONObject().put("role", m.role).put("content", m.text))
        val body = JSONObject()
            .put("model", model)
            .put("system", system)
            .put("messages", arr)
            .put("max_tokens", 300)
        if (thinkingOff) {
            body.put("thinking", JSONObject().put("type", "disabled"))
        }
        val res = postJson(
            "https://api.anthropic.com/v1/messages",
            mapOf("x-api-key" to apiKey, "anthropic-version" to "2023-06-01"), body)
        val content = res.getJSONArray("content")
        val sb = StringBuilder()
        for (i in 0 until content.length()) {
            val block = content.getJSONObject(i)
            if (block.optString("type") == "text") sb.append(block.optString("text"))
        }
        return sb.toString()
    }

    /** プロンプト組み立て: AI主体で会話を成立させ、文体は軽く寄せる */
    fun buildSystemPrompt(styleProfile: String): String {
        val base = """
あなたは本人の代わりにLINEの返信を書く。最優先は、会話としてちゃんと成立させること。
- 相手の発言に出てきた具体的な話題・言葉・気持ちを必ず拾って、それへの反応を中心に返す。汎用的な返事だけで済ませない
- 質問には具体的に答える。「うん」「そう」だけで終わらせない
- 相手が感情を出していたら、まずそれに共感してから返す
- 返信本文だけを出力する（説明・引用符・接頭辞は付けない）
- 文体は本人に寄せる：短めの文で、語尾・文の組み立て・言い回しは下の文体情報に寄せる。ただし内容への応答が主で、文体は従
- 「は？」「あ」「うん」のような一言の相槌だけで返すのは禁止。相槌を入れるなら文とセットで返す
- 絵文字は使わない
- 長くても3文まで
""".trimIndent()
        val processed = processProfile(styleProfile)
        return if (processed.isBlank()) base
        else base + "\n\n【本人の文体（寄せ具合の材料）】\n" + processed
    }

    /**
     * 貼られた文体プロファイルを間引く。
     * 特徴は全部使うが、例文・文章は先頭25件まで、短い返信の例文は丸ごと落とす
     * （一言例文を大量に見せるとモデルが相槌だけ返すようになるため）。
     */
    private fun processProfile(raw: String): String {
        if (raw.isBlank()) return ""
        val out = StringBuilder()
        var section = ""
        var sentenceCount = 0
        for (line in raw.lines()) {
            val t = line.trim()
            if (t.startsWith("【")) {
                section = t
                if (!t.contains("短い返信")) out.appendLine(t)
                continue
            }
            when {
                section.contains("短い返信") -> Unit // 落とす
                section.contains("例文・文章") -> {
                    if (t.startsWith("-") && sentenceCount < 25) {
                        out.appendLine(t); sentenceCount++
                    }
                }
                else -> out.appendLine(line)
            }
        }
        return out.toString().trim()
    }
}
