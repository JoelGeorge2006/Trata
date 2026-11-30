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
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import app.trata.core.flow.Clock
import app.trata.core.flow.LocationSnapshot
import app.trata.core.online.Activation
import app.trata.core.online.Commands
import app.trata.core.online.OnlineContext
import app.trata.core.online.OnlineSosFlow
import app.trata.core.readback.Keys
import app.trata.core.readback.PhraseBook
import app.trata.core.readback.Utterance
import app.trata.phone.R
import app.trata.phone.audio.WavEars
import app.trata.phone.audio.nowNanos
import app.trata.phone.graph
import app.trata.phone.online.AndroidDialer
import app.trata.phone.online.AndroidSms
import app.trata.phone.online.Outbox
import app.trata.phone.ui.CountdownActivity
import app.trata.phone.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.time.OffsetDateTime
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * "Trata armed" foreground service (online spec §2–§3). It owns the mic (wake phrase, then the SOS conversation),
 * the countdown, the upload/SMS/call flow and the outbox. Started from setup while the app is in the foreground
 * (Android 14+ mic rule).
 */
class ArmedService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val activation = Activation()
    private var sosJob: Job? = null
    @Volatile private var flow: OnlineSosFlow? = null
    private var countdownJob: Job? = null
    private var screenReceiver: BroadcastReceiver? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!goForeground()) return START_NOT_STICKY
        val now = System.currentTimeMillis()
        when (intent?.action) {
            ACTION_SOS -> { arm(); handle(synchronized(activation) { activation.screenButton(now) }) }
            ACTION_CANCEL -> cancelSos()
            ACTION_START_NOW -> handle(synchronized(activation) { activation.powerPress(now) })
            ACTION_SAFE -> intent.getStringExtra(EXTRA_ID)?.let { id ->
                scope.launch { graph.outbox.markSafe(id); say(Utterance.of(Keys.SAFE_NOTED)) }
            }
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
        g.outbox.start(scope)
        g.onCommand = { cmd, _ -> onCommand(cmd) }
        scope.launch { if (g.settings.get().wakeEnabled) g.wake.start(scope) }
        if (screenReceiver == null) {
            screenReceiver = object : BroadcastReceiver() {
                // Online spec §2: a power press shows up as a screen on/off toggle. Alone it does nothing; during the
                // countdown, or within 3 s of the wake phrase, it starts the SOS now.
                override fun onReceive(c: Context, i: Intent) =
                    handle(synchronized(activation) { activation.powerPress(System.currentTimeMillis()) })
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

    private fun onCommand(cmd: Commands.Command) {
        val now = System.currentTimeMillis()
        handle(synchronized(activation) {
            when (cmd) {
                Commands.Command.WAKE -> activation.wakePhrase(now)
                Commands.Command.WAKE_NOW -> null.also { startSos("wake_now", golden = false, immediate = true) }
                Commands.Command.CANCEL -> null.also { cancelSos() }
            }
        })
    }

    private fun handle(a: Activation.Action?) {
        when (a) {
            null -> Unit
            // MVP: no countdown. "Trata bachao" opens the bubble, says "calling for help" and records 10 s;
            // Cancel / "Trata ruko" during those 10 s stops it.
            is Activation.Action.StartCountdown -> startSos(a.trigger, golden = false)
            Activation.Action.Cancelled -> {
                countdownJob?.cancel()
                graph.countdownEndsAt.value = null
                dismissCountdown()
                Log.i(TAG, "countdown cancelled")
                scope.launch { say(Utterance.of(Keys.CANCELLED)) }
            }
            is Activation.Action.StartSos -> {
                countdownJob?.cancel()
                graph.countdownEndsAt.value = null
                dismissCountdown()
                startSos(a.trigger, golden = false)
            }
        }
    }

    /** 10 s countdown: full-screen Cancel and a beep every second. The wake listener keeps running for "ruko". */
    private fun startCountdown(endsAt: Long) {
        graph.countdownEndsAt.value = endsAt
        showCountdown()
        countdownJob?.cancel()
        countdownJob = scope.launch {
            launch { runCatching { graph.tts.speakText(PhraseBook.text(graph.language, Keys.COUNTDOWN)) } }
            val tone = runCatching { ToneGenerator(AudioManager.STREAM_ALARM, 90) }.getOrNull()
            try {
                var lastBeep = 0L
                while (isActive) {
                    val now = System.currentTimeMillis()
                    if (now - lastBeep >= 1_000) { lastBeep = now; tone?.startTone(ToneGenerator.TONE_PROP_BEEP, 150) }
                    handle(synchronized(activation) { activation.tick(now) })
                    delay(100)
                }
            } finally {
                tone?.release()
            }
        }
    }

    /** Cancel while recording: nothing is sent, no call. */
    private fun cancelSos() {
        val f = flow ?: return
        if (graph.online.value.status !in setOf(app.trata.core.online.OnlineStatus.PROMPTING, app.trata.core.online.OnlineStatus.LISTENING)) return
        f.cancel()
        sosJob?.cancel()
        Log.i(TAG, "SOS cancelled by the user")
    }

    private fun openOverlay() {
        // Works from the background with the "display over other apps" permission; the full-screen
        // notification covers the locked screen.
        runCatching {
            startActivity(Intent(this, app.trata.phone.ui.SosOverlayActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP))
        }.onFailure { Log.w(TAG, "overlay start blocked: ${it.javaClass.simpleName}") }
    }

    private fun startSos(trigger: String, golden: Boolean, immediate: Boolean = false) {
        if (sosJob?.isActive == true) return
        val g = graph
        g.online.value = app.trata.core.online.OnlineState(status = app.trata.core.online.OnlineStatus.PROMPTING)
        openOverlay()
        scope.launch { app.trata.phone.audio.Chime.play() }
        g.ears.onPartial = { t ->
            // "Trata cancel / ruko" while recording: stop immediately (checked on the live transcript every ~1 s).
            // "Trata bachao immediately" (or just "immediately" / "turant") while recording: skip the rest of the
            // 10 s window and call the base station now with what was recorded so far.
            if (Commands.match(t) == Commands.Command.CANCEL) cancelSos()
            else {
                if (Commands.isUrgent(t) && !g.ears.stopEarly) { Log.i(TAG, "immediate: ending the recording early"); g.ears.stopEarly = true }
                g.online.value = g.online.value.copy(transcript = t)
            }
        }
        showCountdown()
        sosJob = scope.launch {
            val wl = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "trata:sos").apply { acquire(3 * 60_000L) }
            try {
                g.wake.stop() // free the mic for the conversation
                g.engines.ensureLoaded(g.language)
                val settings = g.settings.get()
                val ctx = object : OnlineContext {
                    override suspend fun profile() = g.settings.get().profile
                    override suspend fun location(): LocationSnapshot = g.location.snapshot()
                    override suspend fun responderPhone() = settings.responderPhone
                    override suspend fun batteryPct() = Outbox.battery(this@ArmedService)
                    override fun newId() = UUID.randomUUID().toString()
                    override fun isoNow() = OffsetDateTime.now().toString()
                    override fun hhmm() = SimpleDateFormat("HH:mm", Locale.US).format(Date())
                }
                val goldenFile = listOf(File(filesDir, "golden/hi.wav"), File(getExternalFilesDir("golden"), "hi.wav")).firstOrNull { it.isFile } ?: File(filesDir, "golden/hi.wav")
                val ears = g.ears // always the real microphone
                val f = OnlineSosFlow(
                    ears = ears, mouth = g.mouth, api = g.api, sms = AndroidSms(this@ArmedService),
                    dialer = AndroidDialer(this@ArmedService), store = g.sosStore, ctx = ctx, clock = Clock { nowNanos() },
                    onState = { g.online.value = it }, log = { Log.w(TAG, it) },
                )
                flow = f
                // "Trata bachao turant / immediately": call and send now, no 10 s recording.
                val record = if (immediate) f.runImmediate(trigger) else f.run(trigger)
                if (record != null) g.outbox.onNewSos(record)
                else {
                    g.online.value = app.trata.core.online.OnlineState()
                    app.trata.phone.ui.SosOverlayActivity.finishIfOpen()
                    say(Utterance.of(Keys.CANCELLED))
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                g.online.value = app.trata.core.online.OnlineState()
                app.trata.phone.ui.SosOverlayActivity.finishIfOpen()
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { say(Utterance.of(Keys.CANCELLED)) }
            } finally {
                flow = null
                dismissCountdown()
                if (wl.isHeld) wl.release()
                synchronized(activation) { activation.finished() }
                // NonCancellable: after a user cancel this coroutine is cancelled, and the wake listener must still restart.
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                    if (g.armed.value && g.settings.get().wakeEnabled) g.wake.start(scope)
                }
            }
        }
    }

    private suspend fun say(u: Utterance) {
        // The wake listener may hear this; none of these phrases contains "Trata", so it can't trigger itself.
        runCatching { graph.mouth.say(u) }
    }

    // ---- notifications ------------------------------------------------------------------------------------

    private fun channels() {
        if (Build.VERSION.SDK_INT < 26) return
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Trata armed", NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(NotificationChannel(CHANNEL_ALERT, "SOS countdown", NotificationManager.IMPORTANCE_HIGH))
    }

    private fun pi(action: String, code: Int): PendingIntent =
        PendingIntent.getService(this, code, Intent(this, ArmedService::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE)

    private fun showCountdown() {
        val full = PendingIntent.getActivity(
            this, 3, Intent(this, app.trata.phone.ui.SosOverlayActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE,
        )
        val n = NotificationCompat.Builder(this, CHANNEL_ALERT)
            .setSmallIcon(R.drawable.ic_trata)
            .setContentTitle("Trata: calling for help")
            .setContentText("Speak now: what happened?")
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setFullScreenIntent(full, true)
            .setOngoing(true)
            .setContentIntent(full)
            // No action buttons: Nothing OS's in-call helper auto-fires the first action of a full-screen
            // notification (it cancelled the countdown on the CMF Phone 2 Pro). Cancel / Send now live on the
            // countdown screen; "Trata ruko" and the power button also work.
            .build()
        getSystemService(NotificationManager::class.java).notify(COUNTDOWN_ID, n)
    }

    private fun dismissCountdown() {
        getSystemService(NotificationManager::class.java).cancel(COUNTDOWN_ID)
        CountdownActivity.finishIfOpen()
    }

    private fun goForeground(): Boolean {
        channels()
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val n: Notification = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_trata)
            .setContentTitle("Trata armed")
            .setContentText("Say \"Trata bachao\" or tap SOS")
            .setOngoing(true)
            .setContentIntent(open)
            .addAction(0, "SOS", pi(ACTION_SOS, 1))
            .build()
        var types = 0
        if (Build.VERSION.SDK_INT >= 30) {
            if (granted(android.Manifest.permission.RECORD_AUDIO)) types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            if (granted(android.Manifest.permission.ACCESS_FINE_LOCATION)) types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
        }
        return try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, n, types)
            true
        } catch (e: Exception) {
            // e.g. started from the background on Android 14+: stop cleanly instead of being killed.
            Log.e(TAG, "startForeground failed: $e")
            graph.armed.value = false
            stopSelf()
            false
        }
    }

    private fun granted(p: String) = ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED

    override fun onDestroy() {
        screenReceiver?.let { runCatching { unregisterReceiver(it) } }
        val g = graph
        g.location.stop()
        g.outbox.stop()
        g.armed.value = false
        g.countdownEndsAt.value = null
        CoroutineScope(Dispatchers.Default).launch { g.wake.stop() }
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        const val ACTION_ARM = "app.trata.ARM"
        const val ACTION_SOS = "app.trata.SOS"
        const val ACTION_CANCEL = "app.trata.CANCEL"
        const val ACTION_START_NOW = "app.trata.START_NOW"
        const val ACTION_SAFE = "app.trata.SAFE"
        const val ACTION_GOLDEN = "app.trata.GOLDEN"
        const val ACTION_DISARM = "app.trata.DISARM"
        const val EXTRA_ID = "id"
        private const val CHANNEL = "armed"
        private const val CHANNEL_ALERT = "countdown"
        private const val NOTIFICATION_ID = 7
        private const val COUNTDOWN_ID = 8
        private const val TAG = "Trata/Service"

        /** Returns false (and does nothing) if the mic permission is missing: a mic FGS can't start without it. */
        fun send(context: Context, action: String, id: String? = null): Boolean {
            if (action != ACTION_DISARM && action != ACTION_CANCEL &&
                ContextCompat.checkSelfPermission(context, android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED
            ) {
                android.widget.Toast.makeText(context, "Open Setup and grant the microphone permission first", android.widget.Toast.LENGTH_LONG).show()
                return false
            }
            val i = Intent(context, ArmedService::class.java).setAction(action)
            id?.let { i.putExtra(EXTRA_ID, it) }
            if (action == ACTION_DISARM) context.startService(i) else ContextCompat.startForegroundService(context, i)
            return true
        }
    }
}
