package app.trata.phone

import android.content.Context
import android.util.Log
import app.trata.core.alert.AlertSender
import app.trata.core.alert.Language
import app.trata.core.alert.LogSender
import app.trata.core.ble.CaseStatus
import app.trata.phone.ble.BleSender
import app.trata.phone.ble.CaseLink
import app.trata.phone.ble.CaseScanner
import app.trata.phone.ble.RoutingSender
import app.trata.core.flow.FlowState
import app.trata.core.flow.Latency
import app.trata.phone.audio.Engines
import app.trata.phone.audio.MicEars
import app.trata.phone.data.SettingsStore
import app.trata.phone.location.LocationStore
import app.trata.phone.tts.ClipMouth
import app.trata.phone.tts.TtsMouth
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Process-wide singletons. The service and the screens share these; the screens only observe. */
class Graph(context: Context) {
    val app: Context = context.applicationContext
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val settings = SettingsStore(app, scope)
    val location = LocationStore(app, settings, scope)
    val engines = Engines(app)

    @Volatile var language: Language = Language.HINDI
        private set

    val tts = TtsMouth(app) { language }
    /** Stage voice: recorded clips where present, offline TTS for the rest (D18). */
    val mouth = ClipMouth(app, tts) { language }
    val ears = MicEars(engines, app.getExternalFilesDir("utterances"))

    /** Live SOS state for the mirror screen. */
    val flow = MutableStateFlow(FlowState())
    val armed = MutableStateFlow(false)
    val engineStatus = MutableStateFlow("ASR not loaded")

    private val stamp get() = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSZ", Locale.US).format(Date())

    val sentLog = File(app.getExternalFilesDir(null), "sent.log")
    val latencyCsv = File(app.getExternalFilesDir(null), "latency.csv")

    /** Latest STATUS from the case (spec §4), for the mirror. Set by the service. */
    val caseStatus = MutableStateFlow<CaseStatus?>(null)

    /** Status handler installed by the armed service (voice feedback + case-button trigger). */
    @Volatile var onCaseStatus: (CaseStatus, Boolean) -> Unit = { s, _ -> caseStatus.value = s }

    val link = CaseLink(app, scope) { s, notify -> onCaseStatus(s, notify) }
    val scanner = CaseScanner(app)
    @Volatile private var casePaired = false

    private val logSender: AlertSender = LogSender { line ->
        Log.i("Trata/Send", line)
        runCatching { sentLog.appendText("$stamp $line\n") }
    }
    private val bleSender = BleSender(link)

    /** Every send is logged (sent.log); with a paired case it also goes over BLE and that result is returned. */
    val sender: AlertSender = RoutingSender(logSender) { if (casePaired) bleSender else null }

    fun recordLatency(l: Latency, s: FlowState) {
        runCatching {
            if (!latencyCsv.exists()) latencyCsv.writeText("time,language,audio_ms,asr_ms,extract_ms,end_to_readback_ms,transcript\n")
            val t = (s.transcript ?: "").replace("\"", "'")
            latencyCsv.appendText("$stamp,${language.name},${l.audioMs},${l.asrMs ?: ""},${l.extractMs},${l.endToReadbackMs ?: ""},\"$t\"\n")
        }
    }

    init {
        scope.launch {
            settings.flow.collect { s ->
                s.language?.let { language = it }
                casePaired = s.caseMac != null
            }
        }
    }

    /** Load the ASR model for the current language off the main thread. */
    fun loadEngines() {
        scope.launch {
            val l = settings.get().language ?: language
            language = l
            engineStatus.value = "Loading ${l.name} ASR…"
            val err = engines.ensureLoaded(l)
            engineStatus.value = err ?: "ASR ${l.name} ready (${engines.loadMs} ms load)"
        }
    }
}
