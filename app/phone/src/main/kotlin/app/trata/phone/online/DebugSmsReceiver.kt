package app.trata.phone.online

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import app.trata.phone.graph
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Debug builds only (registered in src/debug/AndroidManifest.xml, and it refuses to run in a
 * non-debuggable build): feeds a fake base-station SMS reply through the same path as a real one.
 *   adb shell am broadcast -n app.trata/.phone.online.DebugSmsReceiver --es text "TRATA ACK 6f1c2a ETA15 I1"
 */
class DebugSmsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE == 0) return
        val text = intent.getStringExtra("text") ?: return
        val pending = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
            try { context.graph.outbox.onSmsReply(intent.getStringExtra("from") ?: "debug", text) } finally { pending.finish() }
        }
    }
}
