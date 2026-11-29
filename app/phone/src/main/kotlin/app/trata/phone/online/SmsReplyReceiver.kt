package app.trata.phone.online

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony
import android.util.Log
import app.trata.phone.graph
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Mobile network but no internet: the base station answers the fallback SMS by SMS
 * ("TRATA RCVD/ACK/CLOSED <id6> …", base/sms.py). Hand those to the outbox, which updates
 * the SOS and speaks the change exactly like an online status update.
 */
class SmsReplyReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return
        val parts = runCatching { Telephony.Sms.Intents.getMessagesFromIntent(intent) }.getOrNull() ?: return
        val bySender = parts.filterNotNull().groupBy { it.originatingAddress ?: "" }
        for ((sender, msgs) in bySender) {
            val body = msgs.joinToString("") { it.messageBody ?: "" }
            if (!body.contains("TRATA ")) continue
            val pending = goAsync()
            scope.launch {
                try {
                    context.graph.outbox.onSmsReply(sender, body)
                } catch (e: Exception) {
                    Log.e(TAG, "SMS reply failed: ${e.javaClass.simpleName}")
                } finally {
                    pending.finish()
                }
            }
        }
    }

    companion object {
        private const val TAG = "Trata/SmsReply"
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    }
}
