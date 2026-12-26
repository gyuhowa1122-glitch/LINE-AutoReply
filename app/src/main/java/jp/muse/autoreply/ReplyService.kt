package jp.muse.autoreply

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.app.usage.UsageStatsManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.widget.RemoteViews
import java.util.concurrent.Executors

class ReplyService : NotificationListenerService() {

    private val executor = Executors.newSingleThreadExecutor()
    private val claimed = HashMap<String, Long>()       // 通知キー → 処理時刻（重複防止）
    private val recentlySent = HashMap<String, Long>()  // 送信した返信文 → 時刻（自己ループ防止）

    override fun onListenerConnected() {
        super.onListenerConnected()
        Stats.init(this)
        val s = Settings(this)
        s.lastConnectedAt = System.currentTimeMillis()
        LogStore.add(this, "リスナー接続")
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        val s = Settings(this)
        s.lastDisconnectedAt = System.currentTimeMillis()
        LogStore.add(this, "リスナー切断 → 再接続を要求")
        requestRebind(this)
    }

    override fun onDestroy() {
        executor.shutdown()
        super.onDestroy()
    }

    /** 通知が消えたタイミングでも「対象アプリが開かれているか」を確認する */
    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        clearIfTargetAppOpen(Settings(this))
    }

    /** 対象アプリ（LINE＋対象アプリ一覧）が前面で開かれていたら、返信通知を全部消す。
     *  確認は通知イベントのタイミングだけ（常時監視はしない＝電池を食わない） */
    private fun clearIfTargetAppOpen(settings: Settings) {
        val fg = foregroundPackage() ?: return
        if (fg == LINE_PACKAGE || settings.muteApps().contains(fg)) {
            cancelReplyNotifications()
        }
    }

    private fun cancelReplyNotifications() {
        try {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.cancelAll()
        } catch (_: Exception) {}
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        Stats.init(this)
        if (sbn.packageName != LINE_PACKAGE) {
            // LINE以外でも、対象アプリが開かれていたら返信通知を消す確認だけはする
            clearIfTargetAppOpen(Settings(this))
            return
        }
        val ctx = this
        val settings = Settings(ctx)

        val extras = sbn.notification.extras
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        var text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        if (text.isEmpty()) {
            text = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim().orEmpty()
        }

        fun skip(reason: String) { LogStore.add(ctx, "スキップ: $reason（$title）") }

        if (!settings.enabled) { skip("自動返信OFF"); return }
        if (text.isEmpty()) { skip("本文なし"); return }
        if (text.contains("自動返信bot")) { skip("bot自身の返信"); return }
        // 新形式: 末尾の（モデル名）サフィックスでも bot 自身の返信を判定する
        val knownSuffixes = AiClient.buildAttempts(settings).map { AiClient.suffixFor(it) }
        if (knownSuffixes.any { text.endsWith(it) }) { skip("bot自身の返信"); return }
        if (MEDIA_TEXTS.contains(text)) { skip("メディアのみ: $text"); return }

        // 自己返信ループ防止（送信直後の自分の文が通知に現れた場合）
        val now = System.currentTimeMillis()
        recentlySent.entries.removeIf { now - it.value > SENT_TTL_MS }
        if (recentlySent.keys.any { text.contains(it) }) { skip("自分の送信と一致"); return }

        // 重複処理の防止は「本文」で判断する（通知キーでは判断しない）。
        // LINEは同じトークの通知を同じキーで更新し続けるため、キーで弾くと2通目以降が
        // 全部重複扱いになる。同じトークで同じ本文が短時間に再掲された場合だけ重複とする。
        val claimKey = title + "|" + text
        claimed.entries.removeIf { now - it.value > CLAIM_TTL_MS }
        if (claimed.containsKey(claimKey)) { skip("重複通知"); return }
        claimed[claimKey] = now

        // 許可リスト
        val allow = settings.allowList()
        if (allow.isNotEmpty() && allow.none { title.contains(it) || text.startsWith("$it") }) {
            skip("許可リスト外"); return
        }

        // 時間帯オフ
        if (settings.isInOffSlotNow()) { skip("時間帯オフ"); return }

        // キーワードルール（返信しない）
        val rule = settings.wordRules().firstOrNull { text.contains(it.keyword) }
        if (rule != null && rule.mode == "skip") { skip("キーワード: ${rule.keyword}"); return }

        // 指定アプリの使用中は返さない
        val fg = foregroundPackage()
        if (fg != null) {
            // 対象アプリを開いているなら、溜まった返信通知も消しておく
            if (fg == LINE_PACKAGE || settings.muteApps().contains(fg)) {
                cancelReplyNotifications()
            }
            if (settings.skipWhenLineForeground && fg == LINE_PACKAGE) {
                skip("LINE使用中"); return
            }
            if (settings.muteApps().contains(fg)) {
                skip("アプリ使用中: ${appLabel(fg)}"); return
            }
        }

        // 返信アクション（RemoteInput）を探す
        val action = sbn.notification.actions?.firstOrNull {
            it.remoteInputs?.isNotEmpty() == true
        }
        if (action == null) { skip("返信アクションなし"); return }

        // キーワードルール（定型文）: AI生成せず、そのまま返す
        if (rule != null && rule.mode == "fixed" && rule.text.isNotBlank()) {
            LogStore.add(ctx, "受信: $title「${text.take(30)}」")
            executor.execute { sendFixed(settings, title, text, rule.text, action) }
            return
        }

        LogStore.add(ctx, "受信: $title「${text.take(30)}」")
        executor.execute { generateAndSend(settings, title, text, action) }
    }

    /** キーワードルールの定型文を送信する（モデル名サフィックスは付けない） */
    private fun sendFixed(
        settings: Settings,
        title: String,
        text: String,
        fixed: String,
        action: Notification.Action,
    ) {
        val ctx = this
        try {
            if (settings.sendDelay) {
                Thread.sleep(kotlin.random.Random.nextLong(2000, 5001))
            }
            if (sendReply(action, fixed)) {
                recentlySent[fixed] = System.currentTimeMillis()
                Stats.addReply(title)
                ReplyHistoryStore.add(ctx, ReplyHistoryStore.Entry(
                    System.currentTimeMillis(), title, text, fixed, "定型文"))
                HistoryStore(ctx).append(title, text, fixed, "")
                LogStore.add(ctx, "返信（定型文）: $title「${fixed.take(30)}」")
                notifyReply(title, text, fixed)
            } else {
                LogStore.add(ctx, "送信に失敗（$title）")
            }
        } catch (e: Exception) {
            LogStore.add(ctx, "定型文送信エラー: ${e.message?.take(60)}")
        }
    }

    private fun generateAndSend(
        settings: Settings,
        title: String,
        text: String,
        action: Notification.Action,
    ) {
        val ctx = this
        try {
            val history = HistoryStore(ctx)
            val attempts = AiClient.buildAttempts(settings)
            var usedMs = 0L
            val (reply, used) = AiClient.generateWithFallback(
                attempts = attempts,
                systemPrompt = AiClient.buildSystemPrompt(settings.styleProfile),
                history = history.get(title),
                userText = text,
                onFail = { a, e, ms ->
                    LogStore.add(ctx, "生成失敗（${Settings.providerLabel(a.provider)}/${a.model}・${"%.1f".format(ms / 1000.0)}秒）: ${e.message?.take(160)}${if (a.url.isNotBlank()) " URL=${AiClient.endpointFor(a.url)}" else ""} → 次の候補へ")
                },
                onSuccess = { _, _, total -> usedMs = total },
                settings = settings,
            )
            if (used.provider != settings.primaryProvider) {
                LogStore.add(ctx, "フォールバック成功: ${Settings.providerLabel(used.provider)}/${used.model}")
            }
            if (reply.isBlank()) { LogStore.add(ctx, "生成結果が空（$title）"); return }
            // 送信前ディレイ（人間っぽく、少し待ってから送る）
            var waitSec = 0.0
            if (settings.sendDelay) {
                val waitMs = kotlin.random.Random.nextLong(2000, 5001)
                waitSec = waitMs / 1000.0
                Thread.sleep(waitMs)
            }
            val suffix = AiClient.suffixFor(used)
            val sendText = reply + suffix
            if (sendReply(action, sendText)) {
                recentlySent[reply] = System.currentTimeMillis()
                Stats.addReply(title)
                ReplyHistoryStore.add(ctx, ReplyHistoryStore.Entry(
                    System.currentTimeMillis(), title, text, reply,
                    AiClient.displayModel(used.provider, used.model).ifBlank { used.model }))
                history.append(title, text, reply, suffix)
                LogStore.add(ctx, "返信: $title「${reply.take(30)}」（${used.model}・${"%.1f".format(usedMs / 1000.0)}秒${if (waitSec > 0) "・送信前${"%.0f".format(waitSec)}秒" else ""}）")
                notifyReply(title, text, reply)
            } else {
                LogStore.add(ctx, "送信に失敗（$title）")
            }
        } catch (e: Exception) {
            LogStore.add(ctx, "生成エラー: ${e.message?.take(80)}")
        }
    }

    private fun sendReply(action: Notification.Action, sendText: String): Boolean {
        val inputs = action.remoteInputs ?: return false
        repeat(2) { attempt ->
            try {
                val intent = Intent()
                val bundle = Bundle()
                for (input in inputs) bundle.putCharSequence(input.resultKey, sendText)
                RemoteInput.addResultsToIntent(inputs, intent, bundle)
                action.actionIntent.send(this, 0, intent)
                return true
            } catch (e: Exception) {
                if (attempt == 0) try { Thread.sleep(800) } catch (_: InterruptedException) {}
            }
        }
        return false
    }

    /** 返信したら元のアプリのように通知で知らせる（何への返信か・何を返したか分かるように） */
    private fun notifyReply(title: String, incoming: String, reply: String) {
        try {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val channel = NotificationChannel(
                CHANNEL_ID, "返信のお知らせ", NotificationManager.IMPORTANCE_DEFAULT)
            nm.createNotificationChannel(channel)
            val openIntent = PendingIntent.getActivity(
                this, 0,
                Intent(this, MainActivity::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            // 展開しなくても「誰に・何へ・何と返したか」が見える固定3行レイアウト
            val rv = RemoteViews(packageName, R.layout.notify_reply)
            rv.setTextViewText(R.id.notify_title, "$title に返信しました")
            rv.setTextViewText(R.id.notify_incoming, incoming)
            rv.setTextViewText(R.id.notify_reply, reply)
            val notification = Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.sym_action_chat)
                .setContentTitle("$title に返信しました")
                .setContentText(reply)
                .setCustomContentView(rv)
                .setStyle(Notification.DecoratedCustomViewStyle())
                .setContentIntent(openIntent)
                .setAutoCancel(true)
                .build()
            nm.notify((System.currentTimeMillis() % Int.MAX_VALUE).toInt(), notification)
        } catch (_: Exception) {
            // 通知失敗で返信処理を止めない（権限がない場合は静かに諦める）
        }
    }

    /** 直近に使われた（前面とみなす）アプリのパッケージ名 */
    private fun foregroundPackage(): String? {
        return try {
            val usm = getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
            val now = System.currentTimeMillis()
            val stats = usm.queryUsageStats(UsageStatsManager.INTERVAL_DAILY, now - 60_000, now)
            val top = stats?.maxByOrNull { it.lastTimeUsed } ?: return null
            if (now - top.lastTimeUsed < 60_000) top.packageName else null
        } catch (_: Exception) { null }
    }

    private fun appLabel(pkg: String): String = try {
        packageManager.getApplicationLabel(
            packageManager.getApplicationInfo(pkg, 0)).toString()
    } catch (_: Exception) { pkg }

    companion object {
        const val LINE_PACKAGE = "jp.naver.line.android"
        private const val CHANNEL_ID = "reply_notifications"
        private const val CLAIM_TTL_MS = 3_000L
        private const val SENT_TTL_MS = 120_000L
        private val MEDIA_TEXTS = setOf("[スタンプ]", "[写真]", "[動画]", "[ボイスメッセージ]", "[ファイル]")

        fun requestRebind(context: Context) {
            try {
                requestRebind(ComponentName(context, ReplyService::class.java))
            } catch (_: Exception) {}
        }
    }
}
