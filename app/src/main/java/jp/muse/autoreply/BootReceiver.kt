package jp.muse.autoreply

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** 端末起動時に通知リスナーの再接続を促す（常駐はしない） */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED) {
            ReplyService.requestRebind(context)
            LogStore.add(context, "端末起動 → 再接続を要求")
        }
    }
}
