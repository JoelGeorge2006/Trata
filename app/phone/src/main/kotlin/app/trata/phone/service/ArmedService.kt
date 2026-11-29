package app.trata.phone.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import app.trata.core.ble.CaseEvent
import app.trata.core.ble.CaseFeedback
import app.trata.core.ble.CaseStatus
import app.trata.core.flow.AlertContext
import app.trata.core.flow.Status
import app.trata.core.readback.Utterance
import app.trata.core.flow.Clock
import app.trata.core.flow.LocationSnapshot
import app.trata.core.flow.SosFlow
import app.trata.phone.R
import app.trata.phone.audio.WavEars
import app.trata.phone.audio.nowNanos
import app.trata.phone.graph
import app.trata.phone.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.io.File

/**
 * "Trata armed" foreground service (spec §5.1). Owns the mic, ASR, TTS and the SOS flow, so an emergency never
 * depends on an activity. Must be started from the foreground (Android 14+ mic FGS rule): setup does that.
 */
class ArmedService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var sosJob: Job? = null
    private var screenReceiver: BroadcastReceiver? = null
    private val powerPresses = PowerPressDetector { trigger(golden = false, source = "power x3") }
    private val feedback = CaseFeedback()
    private val speechQueue = java.util.concurrent.ConcurrentLinkedQueue<Utterance>()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!goForeground()) return START_NOT_STICKY
        when (intent?.action) {
            ACTION_SOS -> trigger(golden = false, source = "button")
            ACTION_GOLDEN -> trigger(golden = true, source = "golden clip")
            ACTION_DISARM -> { disarm(); return START_NOT_STICKY }
            else -> arm()
        }
        return START_STICKY
    }

    private fun arm() {
        val g = graph
        if (g.armed.value) return
        g.armed.value = true
        scope.launch { g.settings.update { it.copy(armed = true) } }
        g.loadEngines()
        g.location.start()
        g.onCaseStatus = ::onCaseStatus
        scope.launch { g.settings.get().caseMac?.let { g.link.start(it) } }
        if (screenReceiver == null) {
            screenReceiver = object : BroadcastReceiver() {
                override fun onReceive(c: Context, i: Intent) = powerPresses.onScreenEvent(System.currentTimeMillis())
            }
            ContextCompat.registerReceiver(
                this, screenReceiver,
                IntentFilter().apply { addAction(Intent.ACTION_SCREEN_ON); addAction(Intent.ACTION_SCREEN_OFF) },
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
        }
        Log.i(TAG, "armed")
    }

    private fun disarm() {
        graph.armed.value = false
        scope.launch { graph.settings.update { it.copy(armed = false) } }
        stopSelf()
    }

    /**
     * STATUS from the case: mirror state, §5.8 voice feedback, and the case-button trigger (primary on stage).
     * Feedback speech waits until the conversation ends, so it never talks over the yes/no listening window.
     */
    private fun onCaseStatus(s: CaseStatus, notify: Boolean) {
        val g = graph
        g.caseStatus.value = s
        if (notify && s.event == CaseEvent.BUTTON_SHORT) trigger(golden = false, source = "case button")
        val say = feedback.onStatus(s) ?: return
        val fs = g.flow.value
        when (s.state) {
            app.trata.core.ble.CaseState.DELIVERED -> g.flow.value = fs.copy(status = if (fs.status in DONE) Status.RECEIVED else fs.status)
            app.trata.core.ble.CaseState.RESCUE_ACK -> g.flow.value = fs.copy(status = if (fs.status in DONE) Status.RESCUE_COMING else fs.status)
            app.trata.core.ble.CaseState.BEACONING -> g.flow.value = fs.copy(status = if (fs.status in DONE) Status.FAILED else fs.status)
            else -> Unit
        }
        speechQueue.add(say)
        if (sosJob?.isActive != true) drainSpeech()
    }

    private fun drainSpeech() {
        scope.launch {
            while (true) {
                val u = speechQueue.poll() ?: break
                runCatching { graph.mouth.say(u) }
            }
        }
    }

    /** One SOS at a time. A trigger while a conversation is running is ignored (it is already doing the job). */
    private fun trigger(golden: Boolean, source: String) {
        if (!graph.armed.value) arm()
        if (sosJob?.isActive == true) { Log.i(TAG, "SOS already running; ignoring $source"); return }
        Log.i(TAG, "SOS trigger: $source")
        val g = graph
        feedback.newSos()
        g.caseStatus.value = null
        sosJob = scope.launch {
            val wake = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "trata:sos").apply { acquire(3 * 60_000L) }
            try {
                // If arming is still loading the model, this waits for it rather than failing the SOS.
                g.engines.ensureLoaded(g.language)
                val ctx = object : AlertContext {
                    override suspend fun profile() = g.settings.get().profile
                    override suspend fun location(): LocationSnapshot = g.location.snapshot()
                }
                val flow = SosFlow(
                    lang = g.language, ears = g.ears, mouth = g.mouth, sender = g.sender, context = ctx,
                    clock = Clock { nowNanos() },
                    onState = { g.flow.value = it },
                    onLatency = { l, s -> g.recordLatency(l, s) },
                    log = { Log.w(TAG, it) },
                )
                val goldenFile = File(getExternalFilesDir("golden"), if (g.language.name == "HINDI") "hi.wav" else "ta.wav")
                if (golden && goldenFile.isFile) flow.run(firstEars = WavEars(g.engines, goldenFile)) else flow.run()
            } finally {
                if (wake.isHeld) wake.release()
                // Apply any case status that arrived during the conversation, then speak queued feedback.
                g.caseStatus.value?.let { cs ->
                    val fs = g.flow.value
                    val st = when (cs.state) {
                        app.trata.core.ble.CaseState.DELIVERED -> Status.RECEIVED
                        app.trata.core.ble.CaseState.RESCUE_ACK -> Status.RESCUE_COMING
                        else -> null
                    }
                    if (st != null && fs.status in DONE) g.flow.value = fs.copy(status = st)
                }
                drainSpeech()
            }
        }
    }

    private fun goForeground(): Boolean {
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Trata armed", NotificationManager.IMPORTANCE_LOW))
        }
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val sos = PendingIntent.getService(
            this, 1, Intent(this, ArmedService::class.java).setAction(ACTION_SOS), PendingIntent.FLAG_IMMUTABLE,
        )
        val n: Notification = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_trata)
            .setContentTitle("Trata armed")
            .setContentText("Offline SOS ready. Power button ×3 or tap SOS.")
            .setOngoing(true)
            .setContentIntent(open)
            .addAction(0, "SOS", sos)
            .build()
        var types = 0
        if (Build.VERSION.SDK_INT >= 30) {
            if (granted(android.Manifest.permission.RECORD_AUDIO)) types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            if (granted(android.Manifest.permission.ACCESS_FINE_LOCATION)) types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
            if (graph.link.hasPermission()) types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        }
        try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, n, types)
            return true
        } catch (e: Exception) {
            // e.g. started from the background on Android 14+. Without a foreground state Android would kill the
            // process; stop cleanly instead (the UI shows "Not armed").
            Log.e(TAG, "startForeground failed: $e")
            graph.armed.value = false
            stopSelf()
            return false
        }
    }

    private fun granted(p: String) = ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED

    override fun onDestroy() {
        screenReceiver?.let { runCatching { unregisterReceiver(it) } }
        graph.location.stop()
        graph.link.stop()
        graph.armed.value = false
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        const val ACTION_ARM = "app.trata.ARM"
        const val ACTION_SOS = "app.trata.SOS"
        const val ACTION_GOLDEN = "app.trata.GOLDEN"
        const val ACTION_DISARM = "app.trata.DISARM"
        private const val CHANNEL = "armed"
        private val DONE = setOf(Status.SENT, Status.CONFIRMED, Status.RECEIVED, Status.RESCUE_COMING, Status.FAILED)
        private const val NOTIFICATION_ID = 7
        private const val TAG = "Trata/Service"

        /** Returns false (and does nothing) if the mic permission is missing: a mic FGS can't start without it. */
        fun send(context: Context, action: String): Boolean {
            if (action != ACTION_DISARM &&
                ContextCompat.checkSelfPermission(context, android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED
            ) {
                android.widget.Toast.makeText(context, "Open Setup and grant the microphone permission first", android.widget.Toast.LENGTH_LONG).show()
                return false
            }
            val i = Intent(context, ArmedService::class.java).setAction(action)
            if (action == ACTION_DISARM) context.startService(i) else ContextCompat.startForegroundService(context, i)
            return true
        }
    }
}

/**
 * Power button ×3 (spec §5.1, best effort): 3 SCREEN_ON/OFF toggles within 2 s. 10 s debounce after a trigger.
 * Pure logic so it is easy to reason about; [onScreenEvent] gets wall-clock ms.
 */
class PowerPressDetector(private val onTrigger: () -> Unit) {
    private val events = ArrayDeque<Long>()
    private var lastTrigger = 0L

    @Synchronized
    fun onScreenEvent(nowMs: Long) {
        events.addLast(nowMs)
        while (events.isNotEmpty() && nowMs - events.first() > WINDOW_MS) events.removeFirst()
        if (events.size >= 3 && nowMs - lastTrigger > DEBOUNCE_MS) {
            lastTrigger = nowMs
            events.clear()
            onTrigger()
        }
    }

    companion object {
        const val WINDOW_MS = 2_000L
        const val DEBOUNCE_MS = 10_000L
    }
}
