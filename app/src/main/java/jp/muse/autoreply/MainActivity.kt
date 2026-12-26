package jp.muse.autoreply

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings as AndroidSettings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.IconButton
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 返信後のお知らせ通知のため、通知権限を要求する（Android 13+）
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
            != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        // アプリを開いたタイミングでも再接続を促す（イベント駆動の死活回復）
        ReplyService.requestRebind(this)
        Stats.init(this)
        setContent { AppRoot() }
    }
}

private fun fmtTime(ms: Long): String =
    if (ms <= 0) "―" else SimpleDateFormat("MM/dd HH:mm", Locale.JAPAN).format(Date(ms))

/** 元アプリの返信履歴と同じ日時形式 */
private fun fmtDateTime(ms: Long): String =
    if (ms <= 0) "―" else SimpleDateFormat("yyyy/MM/dd HH:mm:ss", Locale.JAPAN).format(Date(ms))

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AppRoot() {
    MaterialTheme {
        var tab by remember { mutableIntStateOf(0) }
        Scaffold(
            bottomBar = {
                NavigationBar {
                    NavigationBarItem(
                        selected = tab == 0, onClick = { tab = 0 },
                        icon = { Icon(Icons.Filled.Home, contentDescription = null) },
                        label = { Text("ホーム") })
                    NavigationBarItem(
                        selected = tab == 1, onClick = { tab = 1 },
                        icon = { Icon(Icons.Filled.Info, contentDescription = null) },
                        label = { Text("統計") })
                    NavigationBarItem(
                        selected = tab == 2, onClick = { tab = 2 },
                        icon = { Icon(Icons.Filled.List, contentDescription = null) },
                        label = { Text("履歴") })
                    NavigationBarItem(
                        selected = tab == 3, onClick = { tab = 3 },
                        icon = { Icon(Icons.Filled.PlayArrow, contentDescription = null) },
                        label = { Text("テスト") })
                    NavigationBarItem(
                        selected = tab == 4, onClick = { tab = 4 },
                        icon = { Icon(Icons.Filled.Settings, contentDescription = null) },
                        label = { Text("設定") })
                }
            }
        ) { padding ->
            Column(Modifier.fillMaxSize().padding(padding)) {
                when (tab) {
                    0 -> HomeScreen()
                    1 -> StatsScreen()
                    2 -> HistoryScreen()
                    3 -> TestScreen()
                    else -> SettingsScreen()
                }
            }
        }
    }
}

@Composable
private fun HomeScreen() {
    val context = LocalContext.current
    val settings = remember { Settings(context) }
    var tick by remember { mutableIntStateOf(0) }
    @Suppress("UNUSED_EXPRESSION") tick // 再描画トリガ
    var enabled by remember { mutableStateOf(settings.enabled) }
    var allow by remember { mutableStateOf(settings.allowListRaw) }
    val stats = remember(tick) { Stats.statsFor(null) }

    val accessGranted = remember(tick) {
        val flat = AndroidSettings.Secure.getString(
            context.contentResolver, "enabled_notification_listeners") ?: ""
        flat.contains(context.packageName)
    }

    LazyColumn(
        Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Text("LINE自動返信", style = MaterialTheme.typography.headlineSmall)
        }
        item {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("接続状態", style = MaterialTheme.typography.titleMedium)
                    when {
                        !accessGranted -> Text("通知アクセスが未許可です。下のボタンから許可してください。")
                        settings.isConnected() -> Text("接続中")
                        else -> Text("切断されています（再接続を試してください）")
                    }
                    Text("最終接続: ${fmtTime(settings.lastConnectedAt)}")
                    if (settings.lastDisconnectedAt > 0) {
                        Text("最終切断: ${fmtTime(settings.lastDisconnectedAt)}")
                    }
                    Spacer(Modifier.height(4.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = {
                            ReplyService.requestRebind(context)
                            LogStore.add(context, "手動で再接続を要求")
                            tick++
                        }) { Text("再接続を試す") }
                        OutlinedButton(onClick = { tick++ }) { Text("更新") }
                    }
                }
            }
        }
        item {
            Card(Modifier.fillMaxWidth()) {
                Row(
                    Modifier.fillMaxWidth().padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("自動返信", style = MaterialTheme.typography.titleMedium)
                        Text(if (enabled) "ON：LINEの通知に自動で返信します" else "OFF：返信しません")
                    }
                    Switch(checked = enabled, onCheckedChange = {
                        enabled = it; settings.enabled = it
                    })
                }
            }
        }
        item {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("利用状況（累計）", style = MaterialTheme.typography.titleMedium)
                    Text("返信した回数: ${stats.totalReplies} 回")
                    Text("APIリクエスト: ${stats.totalRequests} 回")
                    Text("期間別の内訳は「統計」タブで見られます",
                        style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        item {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("返信する人", style = MaterialTheme.typography.titleMedium)
                    Text("名前の一部でも一致すれば対象になります。変更はその場で反映されます",
                        style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(
                        value = allow,
                        onValueChange = { allow = it; settings.allowListRaw = it },
                        label = { Text("返す相手の名前（1行に1人）。空なら全員") },
                        modifier = Modifier.fillMaxWidth(), minLines = 2, maxLines = 5)
                }
            }
        }
        item {
            OutlinedButton(
                onClick = {
                    context.startActivity(Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS"))
                }, modifier = Modifier.fillMaxWidth()
            ) { Text("通知アクセスの設定を開く") }
        }
        item {
            OutlinedButton(
                onClick = {
                    context.startActivity(Intent(AndroidSettings.ACTION_USAGE_ACCESS_SETTINGS))
                }, modifier = Modifier.fillMaxWidth()
            ) { Text("使用履歴へのアクセス設定を開く（LINE使用中の判定用）") }
        }
    }
}

@Composable
private fun LogScreen(onBack: (() -> Unit)? = null) {
    val context = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    val lines = remember(tick) { LogStore.read(context) }
    Column(Modifier.fillMaxSize().padding(16.dp)) {
        if (onBack != null) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("ログ", style = MaterialTheme.typography.titleMedium)
                TextButton(onClick = onBack) { Text("← 設定に戻る") }
            }
            Spacer(Modifier.height(8.dp))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { tick++ }) { Text("更新") }
            OutlinedButton(onClick = { LogStore.clear(context); tick++ }) { Text("クリア") }
        }
        Spacer(Modifier.height(8.dp))
        if (lines.isEmpty()) {
            Text("ログはまだありません")
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                items(lines) { line -> Text(line, style = MaterialTheme.typography.bodySmall) }
            }
        }
    }
}

/** 統計タブの展開式セクション見出し（タップで開閉する） */
@Composable
private fun StatsSectionHeader(title: String, expanded: Boolean, onToggle: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable { onToggle() }.padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
        Text(if (expanded) "▲" else "▼", style = MaterialTheme.typography.bodyMedium)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun StatsScreen() {
    val context = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    @Suppress("UNUSED_EXPRESSION") tick // 再描画トリガ
    // 期間（値は「今日を含む日数」。null は累計）
    val periods: List<Pair<String, Int?>> = listOf(
        "今日" to 1, "1週間" to 7, "1ヶ月" to 30, "半年" to 182, "1年" to 365, "累計" to null)
    var periodIdx by remember { mutableIntStateOf(1) }
    val window = periods[periodIdx].second
    val stats = remember(tick, periodIdx) { Stats.init(context); Stats.statsFor(window) }
    // モデル別: 使用回数の多い順。使用0回でもリクエストがあれば出す
    val modelRows = remember(stats) {
        val keys = LinkedHashSet<String>()
        stats.modelUses.forEach { (p, m, _) -> keys.add(Stats.key(p, m)) }
        keys.addAll(stats.modelRequests.keys)
        keys.map { k ->
            val parts = k.split("\u0001", limit = 2)
            val provider = parts.getOrNull(0) ?: ""
            val model = parts.getOrNull(1) ?: ""
            val uses = stats.modelUses
                .firstOrNull { it.first == provider && it.second == model }?.third ?: 0
            Triple(provider, model, uses) to (stats.modelRequests[k] ?: 0)
        }.sortedWith(
            compareByDescending<Pair<Triple<String, String, Int>, Int>> { it.first.third }
                .thenByDescending { it.second })
    }
    val talkMax = stats.talkReplies.maxOfOrNull { it.second } ?: 0
    val modelMax = modelRows.maxOfOrNull { it.first.third } ?: 0
    // セクションの開閉（返信履歴だけ常時表示で、ほかは既定で閉じる）
    var showSummary by remember { mutableStateOf(false) }
    var showTalks by remember { mutableStateOf(false) }
    var showModels by remember { mutableStateOf(false) }

    LazyColumn(
        Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item { Text("統計", style = MaterialTheme.typography.headlineSmall) }
        item { StatsSectionHeader("概要", showSummary) { showSummary = !showSummary } }
        if (showSummary) {
        item {
            Row(
                Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                periods.forEachIndexed { i, (label, _) ->
                    FilterChip(
                        selected = periodIdx == i,
                        onClick = { periodIdx = i },
                        label = { Text(label) })
                }
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Card(Modifier.weight(1f)) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text("返信した回数", style = MaterialTheme.typography.bodySmall)
                        Text("${stats.totalReplies}", style = MaterialTheme.typography.headlineMedium)
                    }
                }
                Card(Modifier.weight(1f)) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text("APIリクエスト", style = MaterialTheme.typography.bodySmall)
                        Text("${stats.totalRequests}", style = MaterialTheme.typography.headlineMedium)
                    }
                }
            }
        }
        if (window != null) {
            item {
                Text(
                    "1日平均: 返信 ${"%.1f".format(stats.totalReplies.toDouble() / window)} 回" +
                        " ・ リクエスト ${"%.1f".format(stats.totalRequests.toDouble() / window)} 回",
                    style = MaterialTheme.typography.bodySmall)
            }
        }
        }
        item { StatsSectionHeader("相手別の返信数", showTalks) { showTalks = !showTalks } }
        if (showTalks) {
        if (stats.talkReplies.isEmpty()) {
            item { Text("この期間の返信はまだありません") }
        } else {
            items(stats.talkReplies) { (name, count) ->
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(Modifier.fillMaxWidth()) {
                        Text(name, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                        Text("${count} 回", style = MaterialTheme.typography.bodyMedium)
                    }
                    Box(
                        Modifier.fillMaxWidth().height(6.dp)
                            .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(3.dp))
                    ) {
                        if (talkMax > 0) {
                            Box(
                                Modifier.fillMaxWidth(count.toFloat() / talkMax).height(6.dp)
                                    .background(MaterialTheme.colorScheme.primary, RoundedCornerShape(3.dp)))
                        }
                    }
                }
            }
        }
        }
        item { StatsSectionHeader("モデル別", showModels) { showModels = !showModels } }
        if (showModels) {
        if (modelRows.isEmpty()) {
            item { Text("この期間の記録はまだありません") }
        } else {
            items(modelRows) { (info, requests) ->
                val (provider, model, uses) = info
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                AiClient.displayModel(provider, model).ifBlank { model },
                                style = MaterialTheme.typography.bodyMedium)
                            Text("${Settings.providerLabel(provider)} / $model",
                                style = MaterialTheme.typography.bodySmall)
                        }
                        Text("使用 ${uses} 回 ・ リクエスト ${requests} 回",
                            style = MaterialTheme.typography.bodyMedium)
                    }
                    Box(
                        Modifier.fillMaxWidth().height(6.dp)
                            .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(3.dp))
                    ) {
                        if (modelMax > 0 && uses > 0) {
                            Box(
                                Modifier.fillMaxWidth(uses.toFloat() / modelMax).height(6.dp)
                                    .background(MaterialTheme.colorScheme.primary, RoundedCornerShape(3.dp)))
                        }
                    }
                }
            }
        }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { tick++ }) { Text("更新") }
                OutlinedButton(onClick = { Stats.reset(); tick++ }) { Text("統計をリセット") }
            }
        }
    }
}

/**
 * 履歴タブ。元アプリ（com.example.linemarkovreply）の返信履歴画面に寄せた表示。
 * 上部バー: タイトル「返信履歴」（16sp太字）＋右に小さい「全削除」ボタン、その下に区切り線。
 * 空のとき: 「まだ返信履歴はありません」（グレー・中央寄せ）。
 * 各エントリ（余白12dp）:
 *   1行目 日時 yyyy/MM/dd HH:mm:ss（12sp・グレー #888888）＋右端にモードのバッジ
 *         （11sp・白文字・背景 #8888AA・左右8dp/上下2dpの余白）
 *   2行目 相手名（13sp・太字）
 *   3行目 「相手：〜」（13sp・文字 #222222・背景 #EEEEEE・余白8dp）
 *   4行目 「返信：〜」（13sp・文字 #222222・背景 #DDEEFF・余白8dp）
 *   最後に区切り線（#DDDDDD）
 * ログ表示は元アプリではこの画面のトグルだったが、本アプリでは設定画面側にあるため含めない。
 */
@Composable
private fun HistoryScreen() {
    val context = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    @Suppress("UNUSED_EXPRESSION") tick // 再描画トリガ
    val history = remember(tick) { ReplyHistoryStore.readAll(context) }
    var showClearHistory by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("返信履歴", Modifier.weight(1f), fontSize = 16.sp, fontWeight = FontWeight.Bold)
            Button(
                onClick = { showClearHistory = true },
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                modifier = Modifier.height(36.dp)
            ) { Text("全削除", fontSize = 13.sp) }
        }
        HorizontalDivider(color = Color(0xFFDDDDDD))
        if (history.isEmpty()) {
            Text(
                "まだ返信履歴はありません",
                Modifier.fillMaxWidth().padding(24.dp),
                color = Color(0xFF888888),
                textAlign = TextAlign.Center)
        } else {
            LazyColumn(Modifier.fillMaxSize()) {
                items(history) { e ->
                    Column(Modifier.padding(12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                fmtDateTime(e.timestampMillis),
                                Modifier.weight(1f),
                                color = Color(0xFF888888),
                                fontSize = 12.sp)
                            if (e.mode.isNotBlank()) {
                                Text(
                                    e.mode,
                                    color = Color.White,
                                    fontSize = 11.sp,
                                    modifier = Modifier.background(Color(0xFF8888AA))
                                        .padding(horizontal = 8.dp, vertical = 2.dp))
                            }
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(e.senderName, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "相手：${e.incomingMessage}",
                            Modifier.fillMaxWidth().background(Color(0xFFEEEEEE)).padding(8.dp),
                            color = Color(0xFF222222),
                            fontSize = 13.sp)
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "返信：${e.replyText}",
                            Modifier.fillMaxWidth().background(Color(0xFFDDEEFF)).padding(8.dp),
                            color = Color(0xFF222222),
                            fontSize = 13.sp)
                        Spacer(Modifier.height(12.dp))
                        Box(Modifier.fillMaxWidth().height(1.dp).background(Color(0xFFDDDDDD)))
                    }
                }
            }
        }
    }

    if (showClearHistory) {
        AlertDialog(
            onDismissRequest = { showClearHistory = false },
            title = { Text("返信履歴を削除") },
            text = { Text("保存されている返信履歴をすべて削除します。よろしいですか？") },
            confirmButton = {
                TextButton(onClick = {
                    ReplyHistoryStore.clear(context)
                    showClearHistory = false
                    tick++
                    Toast.makeText(context, "削除しました", Toast.LENGTH_SHORT).show()
                }) { Text("削除する") }
            },
            dismissButton = {
                TextButton(onClick = { showClearHistory = false }) { Text("キャンセル") }
            })
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsScreen() {
    val context = LocalContext.current
    val settings = remember { Settings(context) }
    val scope = rememberCoroutineScope()

    var provider by remember { mutableStateOf(settings.provider) }
    var entries by remember(provider) {
        mutableStateOf(
            settings.keyEntries(provider)
                .ifEmpty { listOf(KeyEntry("", Settings.defaultModel(provider))) })
    }
    var baseUrl by remember { mutableStateOf(settings.customBaseUrl) }
    var priority by remember { mutableStateOf(settings.priorityOrder()) }
    var randomSel by remember { mutableStateOf(settings.randomSelection) }
    var style by remember { mutableStateOf(settings.styleProfile) }
    var skipFg by remember { mutableStateOf(settings.skipWhenLineForeground) }
    var delayOn by remember { mutableStateOf(settings.sendDelay) }
    var offSlots by remember { mutableStateOf(settings.offSlots()) }
    var wordRules by remember { mutableStateOf(settings.wordRules()) }
    var muteSel by remember { mutableStateOf(settings.muteApps()) }
    var showAppPicker by remember { mutableStateOf(false) }
    var showLog by remember { mutableStateOf(false) }
    var appList by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }

    // 設定は変更した瞬間に保存する（保存ボタンなし）
    fun updateEntries(new: List<KeyEntry>) {
        entries = new; settings.setKeyEntries(provider, new)
    }
    fun updateOffSlots(new: List<OffSlot>) {
        offSlots = new; settings.setOffSlots(new)
    }
    fun updateWordRules(new: List<WordRule>) {
        wordRules = new; settings.setWordRules(new)
    }
    fun updateMuteSel(new: Set<String>) {
        muteSel = new; settings.setMuteApps(new)
    }

    // アプリ選択ダイアログを開いたら、起動できるアプリの一覧を読み込む
    LaunchedEffect(showAppPicker) {
        if (showAppPicker && appList.isEmpty()) {
            appList = withContext(Dispatchers.IO) {
                try {
                    val pm = context.packageManager
                    val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                    pm.queryIntentActivities(intent, 0)
                        .map { it.activityInfo.packageName to it.loadLabel(pm).toString() }
                        .distinctBy { it.first }
                        .sortedBy { it.second }
                } catch (_: Exception) { emptyList() }
            }
        }
    }

    // 選択済みアプリの表示名
    val muteLabels = remember(muteSel) {
        muteSel.map { pkg ->
            val label = try {
                context.packageManager.getApplicationLabel(
                    context.packageManager.getApplicationInfo(pkg, 0)).toString()
            } catch (_: Exception) { pkg }
            pkg to label
        }.sortedBy { it.second }
    }

    // 優先順位の表示用：全APIのキー一覧を、保存済みの優先順で並べる
    val allEntries: List<Pair<String, KeyEntry>> = Settings.PROVIDERS.flatMap { p ->
        val es = if (p == provider) entries else settings.keyEntries(p)
        es.filter { it.key.isNotBlank() }.map { p to it }
    }
    val entryById = allEntries.associateBy { (p, e) -> Settings.entryId(p, e) }
    val displayIds: List<String> = entryById.keys.sortedBy { id ->
        val i = priority.indexOf(id); if (i < 0) Int.MAX_VALUE else i
    }
    fun movePriority(idx: Int, dir: Int) {
        val l = displayIds.toMutableList()
        val j = idx + dir
        if (idx in l.indices && j in l.indices) {
            val t = l[idx]; l[idx] = l[j]; l[j] = t
            priority = l
            settings.setPriorityOrder(l)
        }
    }

    if (showLog) {
        LogScreen(onBack = { showLog = false })
        return
    }

    LazyColumn(
        Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("設定", style = MaterialTheme.typography.headlineSmall)
                TextButton(onClick = { showLog = true }) { Text("ログ") }
            }
        }
        item { Text("優先順位（上から順に試します。失敗したら次へ）", style = MaterialTheme.typography.titleMedium) }
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("ランダム選出")
                    Text("ONの間は優先順位を使わず、毎回ランダムに選びます", style = MaterialTheme.typography.bodySmall)
                }
                Switch(checked = randomSel, onCheckedChange = {
                    randomSel = it; settings.randomSelection = it
                })
            }
        }
        // ランダム選出の間は、優先順位を決めるリストは出さない
        if (!randomSel) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (displayIds.isEmpty()) {
                        Text("キーがまだ登録されていません", style = MaterialTheme.typography.bodySmall)
                    }
                    displayIds.forEachIndexed { idx, id ->
                        val (p, e) = entryById.getValue(id)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                "${idx + 1}. ${Settings.providerLabel(p)} / " +
                                    e.model.ifBlank { Settings.defaultModel(p).ifBlank { "モデル未設定" } } +
                                    " / …${e.key.takeLast(4)}",
                                Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                            TextButton(onClick = { movePriority(idx, -1) }, enabled = idx > 0) { Text("↑") }
                            TextButton(onClick = { movePriority(idx, 1) }, enabled = idx < displayIds.size - 1) { Text("↓") }
                        }
                    }
                }
            }
        }
        item { Text("APIキー・モデル（編集するAPI）", style = MaterialTheme.typography.titleMedium) }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (p in Settings.PROVIDERS) {
                    FilterChip(
                        selected = provider == p,
                        onClick = { provider = p; settings.provider = p },
                        label = { Text(Settings.providerLabel(p)) })
                }
            }
        }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (provider == "custom") {
                    OutlinedTextField(
                        value = baseUrl, onValueChange = {
                            baseUrl = it; settings.customBaseUrl = it.trim()
                        },
                        label = { Text("標準の接続先URL（例: https://api.groq.com/openai/v1）") },
                        modifier = Modifier.fillMaxWidth(), singleLine = true)
                }
                entries.forEachIndexed { idx, entry ->
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedTextField(
                            value = entry.key,
                            onValueChange = { v ->
                                updateEntries(entries.toMutableList().also { it[idx] = entry.copy(key = v) })
                            },
                            label = { Text("APIキー ${idx + 1}（${Settings.providerLabel(provider)}）") },
                            modifier = Modifier.fillMaxWidth(), singleLine = true)
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            OutlinedTextField(
                                value = entry.model,
                                onValueChange = { v ->
                                    updateEntries(entries.toMutableList().also { it[idx] = entry.copy(model = v) })
                                },
                                label = { Text("このキーのモデル名") },
                                modifier = Modifier.weight(1f), singleLine = true)
                            if (entries.size > 1) {
                                OutlinedButton(onClick = {
                                    updateEntries(entries.toMutableList().also { it.removeAt(idx) })
                                }) { Text("削除") }
                            }
                        }
                        if (provider == "custom") {
                            OutlinedTextField(
                                value = entry.url,
                                onValueChange = { v ->
                                    updateEntries(entries.toMutableList().also { it[idx] = entry.copy(url = v) })
                                },
                                label = { Text("このキーの接続先URL（空なら標準URL）") },
                                modifier = Modifier.fillMaxWidth(), singleLine = true)
                        }
                    }
                }
                OutlinedButton(onClick = {
                    updateEntries(entries + KeyEntry("", Settings.defaultModel(provider)))
                }) { Text("＋ キーを追加") }
                if (provider == "gemini") {
                    Text("モデル名に gemini-flash-latest と入れると、実際に使われるモデルは Google 側が決めます（最新に寄ります）",
                        style = MaterialTheme.typography.bodySmall)
                }
                if (provider == "custom") {
                    Text("Groq（https://api.groq.com/openai/v1）や OpenRouter（https://openrouter.ai/api/v1）など、OpenAI互換APIの無料枠が使えます",
                        style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        item { Text("文体プロファイル", style = MaterialTheme.typography.titleMedium) }
        item {
            OutlinedTextField(
                value = style, onValueChange = { style = it; settings.styleProfile = it },
                label = { Text("PCスクリプトで作った style-profile.txt の中身を貼る") },
                modifier = Modifier.fillMaxWidth(), minLines = 6, maxLines = 12)
        }
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("LINE使用中は返さない")
                    Text("使用履歴へのアクセス許可が必要です", style = MaterialTheme.typography.bodySmall)
                }
                Switch(checked = skipFg, onCheckedChange = {
                    skipFg = it; settings.skipWhenLineForeground = it
                })
            }
        }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("対象アプリ")
                Text("選んだアプリを使っている間は自動返信を止めます。そのアプリを開いたら、このアプリの返信通知も消します", style = MaterialTheme.typography.bodySmall)
                muteLabels.forEach { (pkg, label) ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                        OutlinedButton(onClick = { updateMuteSel(muteSel - pkg) }) { Text("削除") }
                    }
                }
                OutlinedButton(onClick = { showAppPicker = true }) { Text("アプリを選ぶ") }
            }
        }
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("送信前に少し待つ")
                    Text("生成後、2〜5秒ランダムに待ってから送信します", style = MaterialTheme.typography.bodySmall)
                }
                Switch(checked = delayOn, onCheckedChange = {
                    delayOn = it; settings.sendDelay = it
                })
            }
        }
        item { Text("時間帯オフ", style = MaterialTheme.typography.titleMedium) }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("この時間帯は自動返信しません（例: 23:00〜07:00。日跨ぎOK）",
                    style = MaterialTheme.typography.bodySmall)
                offSlots.forEachIndexed { idx, slot ->
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedTextField(
                            value = slot.start,
                            onValueChange = { v ->
                                updateOffSlots(offSlots.toMutableList().also { it[idx] = slot.copy(start = v) })
                            },
                            label = { Text("開始 HH:MM") },
                            modifier = Modifier.weight(1f), singleLine = true)
                        OutlinedTextField(
                            value = slot.end,
                            onValueChange = { v ->
                                updateOffSlots(offSlots.toMutableList().also { it[idx] = slot.copy(end = v) })
                            },
                            label = { Text("終了 HH:MM") },
                            modifier = Modifier.weight(1f), singleLine = true)
                        OutlinedButton(onClick = {
                            updateOffSlots(offSlots.toMutableList().also { it.removeAt(idx) })
                        }) { Text("削除") }
                    }
                }
                OutlinedButton(onClick = { updateOffSlots(offSlots + OffSlot("23:00", "07:00")) }) {
                    Text("＋ 時間帯を追加")
                }
            }
        }
        item { Text("キーワードルール", style = MaterialTheme.typography.titleMedium) }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("相手の文にキーワードが含まれていたら、AI生成せずに適用します",
                    style = MaterialTheme.typography.bodySmall)
                wordRules.forEachIndexed { idx, rule ->
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            OutlinedTextField(
                                value = rule.keyword,
                                onValueChange = { v ->
                                    updateWordRules(wordRules.toMutableList().also { it[idx] = rule.copy(keyword = v) })
                                },
                                label = { Text("キーワード") },
                                modifier = Modifier.weight(1f), singleLine = true)
                            OutlinedButton(onClick = {
                                updateWordRules(wordRules.toMutableList().also { it.removeAt(idx) })
                            }) { Text("削除") }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(
                                selected = rule.mode == "skip",
                                onClick = {
                                    updateWordRules(wordRules.toMutableList().also { it[idx] = rule.copy(mode = "skip") })
                                },
                                label = { Text("返信しない") })
                            FilterChip(
                                selected = rule.mode == "fixed",
                                onClick = {
                                    updateWordRules(wordRules.toMutableList().also { it[idx] = rule.copy(mode = "fixed") })
                                },
                                label = { Text("定型文を返す") })
                        }
                        if (rule.mode == "fixed") {
                            OutlinedTextField(
                                value = rule.text,
                                onValueChange = { v ->
                                    updateWordRules(wordRules.toMutableList().also { it[idx] = rule.copy(text = v) })
                                },
                                label = { Text("定型文（そのまま送信されます）") },
                                modifier = Modifier.fillMaxWidth(), singleLine = true)
                        }
                    }
                }
                OutlinedButton(onClick = { updateWordRules(wordRules + WordRule("", "skip", "")) }) {
                    Text("＋ ルールを追加")
                }
            }
        }
        item {
            Text("設定は変更した瞬間に自動で保存されます", style = MaterialTheme.typography.bodySmall)
        }
        item {
            Text("返信の試し打ちは「テスト」タブでできます", style = MaterialTheme.typography.bodySmall)
        }
    }

    if (showAppPicker) {
        var tempSel by remember { mutableStateOf(muteSel) }
        AlertDialog(
            onDismissRequest = { showAppPicker = false },
            title = { Text("対象アプリ") },
            text = {
                if (appList.isEmpty()) {
                    Text("読み込み中…")
                } else {
                    LazyColumn(Modifier.heightIn(max = 420.dp)) {
                        items(appList) { (pkg, label) ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(
                                    checked = tempSel.contains(pkg),
                                    onCheckedChange = { checked ->
                                        tempSel = if (checked) tempSel + pkg else tempSel - pkg
                                    })
                                Text(label)
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    updateMuteSel(tempSel); showAppPicker = false
                }) { Text("決定") }
            },
            dismissButton = {
                TextButton(onClick = { showAppPicker = false }) { Text("キャンセル") }
            })
    }
}

private data class TestEntry(val role: String, val text: String, val suffix: String = "") // user / assistant / note

/**
 * テスト画面の状態と生成処理を画面の外（プロセス内）に保持する。
 * タブを切り替えて画面が破棄されても、生成は止まらず結果も残る。
 */
private object TestSession {
    var entries by mutableStateOf<List<TestEntry>>(emptyList())
    var sending by mutableStateOf(false)
    private var loaded = false
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    fun ensureLoaded(context: Context) {
        if (loaded) return
        loaded = true
        entries = HistoryStore(context.applicationContext).getEntries(TEST_TALK_KEY)
            .map { TestEntry(it.role, it.text, it.suffix) }
    }

    fun clear(context: Context) {
        HistoryStore(context.applicationContext).clearTalk(TEST_TALK_KEY)
        entries = emptyList()
    }

    fun send(context: Context, text: String) {
        if (sending) return
        val app = context.applicationContext
        Stats.init(app)
        entries = entries + TestEntry("user", text)
        sending = true
        scope.launch {
            try {
                val settings = Settings(app)
                val history = HistoryStore(app)
                val (reply, used) = withContext(Dispatchers.IO) {
                    AiClient.generateWithFallback(
                        AiClient.buildAttempts(settings),
                        AiClient.buildSystemPrompt(settings.styleProfile),
                        history.get(TEST_TALK_KEY), text,
                        onFail = { a, e, ms ->
                            LogStore.add(app, "テスト生成失敗（${Settings.providerLabel(a.provider)}/${a.model}・${"%.1f".format(ms / 1000.0)}秒）: ${e.message?.take(160)}${if (a.url.isNotBlank()) " URL=${AiClient.endpointFor(a.url)}" else ""} → 次の候補へ")
                        },
                        onSuccess = { a, _, total ->
                            LogStore.add(app, "テスト生成（${a.model}）合計${"%.1f".format(total / 1000.0)}秒")
                        },
                        settings = settings)
                }
                if (reply.isBlank()) throw IllegalStateException("生成結果が空でした")
                val suffix = AiClient.suffixFor(used)
                history.append(TEST_TALK_KEY, text, reply, suffix)
                entries = entries + TestEntry("assistant", reply, suffix)
            } catch (e: Exception) {
                val msg = "（生成されませんでした。APIキー未設定やモード設定を確認してください）詳細: ${e.message}"
                entries = entries + TestEntry("note", msg)
                LogStore.add(app, "テスト生成エラー: ${e.message?.take(80)}")
            }
            sending = false
        }
    }
}

/** 旧アプリのテスト画面に寄せた、チャット形式のテスト。相手役は「テスト相手」で履歴も続く */
@Composable
private fun TestScreen() {
    val context = LocalContext.current
    val settings = remember { Settings(context) }
    val listState = rememberLazyListState()

    LaunchedEffect(Unit) { TestSession.ensureLoaded(context) }
    val entries = TestSession.entries
    val sending = TestSession.sending
    var input by remember { mutableStateOf("") }

    LaunchedEffect(entries.size) {
        if (entries.isNotEmpty()) listState.animateScrollToItem(entries.size - 1)
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("テスト相手とのトーク", style = MaterialTheme.typography.titleMedium)
            OutlinedButton(onClick = { TestSession.clear(context) }) { Text("会話をクリア") }
        }
        if (AiClient.buildAttempts(settings).isEmpty()) {
            Text(
                "APIキーが未設定です。設定タブで入力してください。",
                Modifier.padding(horizontal = 16.dp),
                style = MaterialTheme.typography.bodySmall)
        }
        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f).fillMaxWidth().padding(horizontal = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(entries) { entry ->
                when (entry.role) {
                    "note" -> Text(
                        entry.text,
                        Modifier.fillMaxWidth().padding(vertical = 2.dp),
                        style = MaterialTheme.typography.bodySmall)
                    "user" -> Row(Modifier.fillMaxWidth()) {
                        Column {
                            Text("テスト相手", style = MaterialTheme.typography.labelSmall)
                            Text(
                                entry.text,
                                Modifier.widthIn(max = 280.dp)
                                    .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(12.dp))
                                    .padding(horizontal = 12.dp, vertical = 8.dp))
                        }
                    }
                    else -> Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        Text(
                            entry.text + entry.suffix,
                            Modifier.widthIn(max = 280.dp)
                                .background(MaterialTheme.colorScheme.primaryContainer, RoundedCornerShape(12.dp))
                                .padding(horizontal = 12.dp, vertical = 8.dp))
                    }
                }
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = input, onValueChange = { input = it },
                label = { Text("テスト相手として送信") },
                modifier = Modifier.weight(1f), singleLine = true)
            IconButton(
                enabled = !sending && input.isNotBlank(),
                onClick = {
                    val text = input.trim()
                    input = ""
                    TestSession.send(context, text)
                }) {
                Icon(Icons.Filled.Send, contentDescription = "送信")
            }
        }
        if (sending) {
            Text("生成中…", Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall)
        }
    }
}

private const val TEST_TALK_KEY = "テスト相手"
