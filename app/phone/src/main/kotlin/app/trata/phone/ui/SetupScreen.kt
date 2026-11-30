package app.trata.phone.ui

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.trata.core.alert.BloodGroup
import app.trata.core.alert.Language
import app.trata.core.alert.MedicalFlag
import app.trata.core.alert.MedicalProfile
import app.trata.core.extract.Extractor
import app.trata.core.flow.ListenSpec
import app.trata.core.readback.PhraseBook
import app.trata.phone.data.Settings as TrataSettings
import app.trata.phone.graph
import app.trata.phone.online.describe
import app.trata.phone.service.ArmedService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalLayoutApi::class)
@SuppressLint("BatteryLife")
@Composable
fun SetupScreen(activity: Activity) {
    val ctx = LocalContext.current
    val g = ctx.graph
    val scope = rememberCoroutineScope()
    val settings by g.settings.flow.collectAsStateWithLifecycle(TrataSettings())
    val armed by g.armed.collectAsStateWithLifecycle()
    val engine by g.engineStatus.collectAsStateWithLifecycle()
    val wake by g.wake.stats.collectAsStateWithLifecycle()
    val lang = g.language // online plan: Hindi only

    var tick by remember { mutableIntStateOf(0) } // re-evaluate checks after returning from system screens
    LaunchedEffect(Unit) { while (true) { delay(2_000); tick++ } }
    val perms = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { tick++ }

    fun granted(p: String) = ContextCompat.checkSelfPermission(ctx, p) == PackageManager.PERMISSION_GRANTED
    val mic = remember(tick) { granted(Manifest.permission.RECORD_AUDIO) }
    val loc = remember(tick) { granted(Manifest.permission.ACCESS_FINE_LOCATION) }
    val call = remember(tick) { granted(Manifest.permission.CALL_PHONE) }
    val sms = remember(tick) { granted(Manifest.permission.SEND_SMS) }
    val notif = remember(tick) { Build.VERSION.SDK_INT < 33 || granted(Manifest.permission.POST_NOTIFICATIONS) }
    val fullScreen = remember(tick) {
        Build.VERSION.SDK_INT < 34 || ctx.getSystemService(android.app.NotificationManager::class.java).canUseFullScreenIntent()
    }
    val battery = remember(tick) { ctx.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(ctx.packageName) }
    val models = remember(tick) { g.engines.modelsPresent(lang) }
    var voice by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(tick / 5) { voice = g.tts.offlineVoice(lang)?.name }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Header("1 · Account and server")
        AccountSection(settings)

        Header("2 · Checks")
        Check("Microphone", mic)
        Check("Location (GPS)", loc)
        Check("Phone calls (auto-dial the responder)", call)
        Check("SMS (fallback when the server is unreachable)", sms)
        Check("Notifications", notif)
        Check("Full-screen countdown over the lock screen", fullScreen, if (fullScreen) null else "Tap \"Full-screen permission\" and allow Trata")
        val overlay = remember(tick) { Settings.canDrawOverlays(ctx) }
        Check("Open over other apps (\"Trata bachao\" pops up the bubble)", overlay, if (overlay) null else "Tap \"Overlay permission\" and allow Trata")
        Check("Battery: Unrestricted (Nothing OS kills the service otherwise)", battery)
        Check("Hindi speech model on the phone", models, if (models) null else "Run app/tools/push_models.sh")
        Check("Hindi TTS voice (status updates)", voice != null, voice ?: "Install it: Settings → TTS → Google → Install voice data")
        val fix = settings.lastFix
        Check(
            "Last-known location", fix != null,
            fix?.let { "%.5f, %.5f · %s".format(it.lat, it.lon, if (it.manual) "MANUAL" else "GPS ${ageText(it.timeMs)}") }
                ?: "Go near a window to get a GPS fix",
        )
        Check("Armed", armed, engine)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = {
                perms.launch(buildList {
                    add(Manifest.permission.RECORD_AUDIO); add(Manifest.permission.ACCESS_FINE_LOCATION)
                    add(Manifest.permission.ACCESS_COARSE_LOCATION); add(Manifest.permission.CALL_PHONE); add(Manifest.permission.SEND_SMS)
                    if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
                }.toTypedArray())
            }) { Text("Grant permissions") }
            OutlinedButton(onClick = {
                runCatching {
                    activity.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${ctx.packageName}")))
                }.onFailure { activity.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
            }) { Text("Battery exemption") }
            if (Build.VERSION.SDK_INT >= 34 && !fullScreen) OutlinedButton(onClick = {
                runCatching { activity.startActivity(Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.parse("package:${ctx.packageName}"))) }
            }) { Text("Full-screen permission") }
            OutlinedButton(onClick = {
                runCatching { activity.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${ctx.packageName}"))) }
            }) { Text("Overlay permission") }
            OutlinedButton(onClick = { runCatching { activity.startActivity(Intent("com.android.settings.TTS_SETTINGS")) } }) { Text("TTS settings") }
            if (armed) {
                OutlinedButton(onClick = { ArmedService.send(ctx, ArmedService.ACTION_DISARM) }) { Text("Disarm") }
            } else {
                Button(onClick = { ArmedService.send(ctx, ArmedService.ACTION_ARM) }, enabled = mic) { Text("Arm Trata") }
            }
        }

        Header("3 · Microphone test")
        MicTest()

        Header("4 · Wake phrase \"Trata bachao\"")
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = settings.wakeEnabled, onCheckedChange = { on ->
                scope.launch {
                    g.settings.update { it.copy(wakeEnabled = on) }
                    if (!on) g.wake.stop() else if (armed) g.wake.start(g.scope)
                }
            })
            Text("Listen for \"Trata bachao\" / \"Trata ruko\" while armed", color = Palette.text)
        }
        val mins = if (wake.since > 0) (System.currentTimeMillis() - wake.since) / 60_000 else 0
        Text(
            "Spike counters (${mins} min): speech segments ${wake.segments}, decoded ${wake.decoded}, " +
                "wake ${wake.wakes}, cancel ${wake.cancels}, avg ASR ${if (wake.decoded > 0) wake.asrMsTotal / wake.decoded else 0} ms" +
                (if (wake.lastText.isNotEmpty()) "\nlast match: \"${wake.lastText}\"" else ""),
            color = Palette.dim, fontSize = 13.sp,
        )
        OutlinedButton(onClick = { g.wake.resetStats() }) { Text("Reset counters") }

        Header("5 · Voice medical profile")
        ProfileSection(lang, settings.profile)

        Header("6 · Manual location (only if GPS never got a fix)")
        ManualLocation()
        Spacer(Modifier.height(48.dp))
    }
}

@Composable
private fun AccountSection(settings: TrataSettings) {
    val g = LocalContext.current.graph
    val scope = rememberCoroutineScope()
    var url by remember(settings.serverUrl) { mutableStateOf(settings.serverUrl ?: "") }
    var msg by remember { mutableStateOf("") }
    Text("${settings.userName ?: "?"} · ${settings.userPhone ?: "?"}", color = Palette.text, fontSize = 18.sp)
    Check("Responder number (calls + SMS go here)", settings.responderPhone != null, settings.responderPhone ?: "Refresh with internet")
    OutlinedTextField(url, { url = it.trim() }, label = { Text("Server URL (changes when the temporary tunnel restarts)") },
        singleLine = true, modifier = Modifier.fillMaxWidth())
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = {
            scope.launch {
                g.settings.update { it.copy(serverUrl = url.trimEnd('/')) }
                val r = g.api.me()
                msg = if (r is app.trata.core.online.ApiResult.Ok) {
                    g.settings.update { it.copy(responderPhone = r.value.responderPhone, userName = r.value.user.name, userPhone = r.value.user.phone) }
                    "Connected ✓ · responder ${r.value.responderPhone ?: "not set on server"}"
                } else "Saved. " + r.describe()
            }
        }) { Text("Save + test") }
        OutlinedButton(onClick = {
            scope.launch {
                g.api.logout()
                g.settings.update { it.copy(token = null, userName = null, userPhone = null) }
            }
        }) { Text("Log out") }
    }
    if (msg.isNotEmpty()) Text(msg, color = Palette.text)
}

@Composable
private fun MicTest() {
    val g = LocalContext.current.graph
    val scope = rememberCoroutineScope()
    var msg by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    Button(enabled = !busy, onClick = {
        busy = true
        scope.launch {
            try {
                msg = "Loading speech model…"
                val err = withContext(Dispatchers.Default) { g.engines.ensureLoaded(g.language) }
                if (err != null) { msg = err; return@launch }
                g.wake.stop()
                msg = "Speak now, e.g. \"बचाओ, बिल्डिंग गिर गई, हम तीन लोग हैं\""
                val rec = g.ears.recordUtterance(ListenSpec(noSpeechTimeoutMs = 6_000, maxSpeechMs = 12_000))
                if (rec == null) { msg = "Didn't hear anything. Check the microphone."; return@launch }
                val t0 = System.nanoTime()
                val text = withContext(Dispatchers.Default) { g.engines.transcribe(rec.first) } ?: ""
                val ms = (System.nanoTime() - t0) / 1_000_000
                val e = Extractor(g.language).extract(text)
                msg = "\"$text\"\n→ ${e.crisis ?: "?"}, ${e.headcount} people, ${e.injured ?: "?"} injured, floor ${e.floor ?: "?"} · ASR $ms ms"
            } finally {
                busy = false
                if (g.armed.value && g.settings.get().wakeEnabled) g.wake.start(g.scope)
            }
        }
    }) { Text(if (busy) "Listening…" else "Test microphone + recognition") }
    if (msg.isNotEmpty()) Text(msg, color = Palette.text, fontSize = 16.sp)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProfileSection(lang: Language, saved: MedicalProfile?) {
    val g = LocalContext.current.graph
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf("") }
    var draft by remember(saved) { mutableStateOf(saved ?: MedicalProfile()) }
    var recording by remember { mutableStateOf(false) }

    Text(
        if (lang == Language.HINDI) "उदाहरण: \"मुझे शुगर है, इंसुलिन लेता हूँ, ब्लड ग्रुप O पॉज़िटिव\""
        else "உதாரணம்: \"எனக்கு சுகர் இருக்கு, இன்சுலின் போடுறேன், பிளட் குரூப் ஓ பாசிட்டிவ்\"",
        color = Palette.dim,
    )
    Button(enabled = !recording, onClick = {
        recording = true
        scope.launch {
            try {
                status = "Loading speech model…"
                val err = withContext(Dispatchers.Default) { g.engines.ensureLoaded(lang) }
                if (err != null) { status = err; return@launch }
                status = "Speak now (up to 30 s; stops after 3 s of silence)…"
                val rec = g.ears.recordUtterance(ListenSpec(noSpeechTimeoutMs = 8_000, maxSpeechMs = 30_000), minSilenceS = 3f)
                if (rec == null) { status = "Didn't hear anything. Try again."; return@launch }
                status = "Understanding…"
                val text = withContext(Dispatchers.Default) { g.engines.transcribe(rec.first) } ?: ""
                val p = Extractor(lang).profile(text)
                draft = MedicalProfile(p.flags, p.bloodGroup, text)
                status = "Heard: \"$text\". Check the boxes below, then Save."
            } finally {
                recording = false
            }
        }
    }) { Text(if (recording) "Recording…" else "Record profile (30 s)") }
    if (status.isNotEmpty()) Text(status, color = Palette.text)

    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        MedicalFlag.entries.forEach { f ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = f in draft.flags, onCheckedChange = { on ->
                    draft = draft.copy(flags = if (on) draft.flags + f else draft.flags - f)
                })
                Text(f.name.lowercase().replace('_', ' '), color = Palette.text)
            }
        }
    }
    Text("Blood group", color = Palette.dim)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        FilterChip(selected = draft.bloodGroup == null, onClick = { draft = draft.copy(bloodGroup = null) }, label = { Text("?") })
        BloodGroup.entries.forEach { b ->
            FilterChip(selected = draft.bloodGroup == b, onClick = { draft = draft.copy(bloodGroup = b) }, label = { Text(b.label) })
        }
    }
    Button(onClick = {
        scope.launch {
            g.settings.update { it.copy(profile = draft) }
            status = "Saved."
            if (g.settings.get().token != null) {
                val r = g.api.putProfile(app.trata.core.online.ApiEnums.profile(draft))
                status = "Saved" + if (r is app.trata.core.online.ApiResult.Ok) " · sent to server ✓" else " on the phone (server: ${r.describe()})"
            }
            // Spec §5.7: the profile is written to the case as a PROFILE packet (cached there, not radioed at setup).
            if (g.settings.get().caseMac != null) {
                val r = g.sender.send(app.trata.core.alert.TrataAlert(), app.trata.core.alert.SendKind.PROFILE, draft)
                status = "Saved. Case: " + if (r is app.trata.core.alert.SendResult.Accepted) "profile written ✓" else "not reachable, will retry on reconnect"
            }
            // Spoken confirmation (spec §5.7). BLE: also write the PROFILE packet to the case.
            runCatching { g.tts.speakText(PhraseBook.profileText(lang, draft), lang) }
                .onFailure { status = "Saved (no offline voice to read it back: ${it.message})" }
        }
    }) { Text("Save profile") }
    saved?.let { Text("Stored: ${it.flags.joinToString { f -> f.name }} ${it.bloodGroup?.label ?: ""}", color = Palette.dim) }
}

@Composable
private fun CaseSection(settings: TrataSettings) {
    val g = LocalContext.current.graph
    val scope = rememberCoroutineScope()
    val link by g.link.state.collectAsStateWithLifecycle()
    val found by g.scanner.found.collectAsStateWithLifecycle()
    val scanning by g.scanner.scanning.collectAsStateWithLifecycle()
    val cs by g.caseStatus.collectAsStateWithLifecycle()
    var msg by remember { mutableStateOf("") }
    Check(
        "Case ${settings.caseName ?: "(none paired)"}", link == app.trata.phone.ble.LinkState.READY,
        "Link: $link" + (cs?.let { " · state ${it.state} · battery ${it.batteryPct}%" } ?: ""),
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(enabled = !scanning, onClick = { scope.launch { g.scanner.scan()?.let { msg = it } } }) {
            Text(if (scanning) "Scanning…" else "Scan for TRATA case")
        }
        if (settings.caseMac != null) OutlinedButton(onClick = {
            scope.launch { g.link.stop(); g.settings.update { it.copy(caseMac = null, caseName = null) }; msg = "Case forgotten." }
        }) { Text("Forget case") }
    }
    for (f in found) {
        Row(
            Modifier.fillMaxWidth().background(Palette.card, RoundedCornerShape(10.dp)).padding(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("${f.name}  ${f.rssi} dBm", color = Palette.text, modifier = Modifier.weight(1f))
            Button(onClick = {
                scope.launch {
                    g.scanner.bond(f.address)
                    g.settings.update { it.copy(caseMac = f.address, caseName = f.name) }
                    g.link.start(f.address)
                    msg = "Connecting to ${f.name}…"
                    if (g.link.awaitReady(15_000)) {
                        // Setup happens at ground level: the case stores the pressure reference (spec §4 / §5.7).
                        g.link.control(app.trata.core.ble.CaseGatt.OP_SET_BARO_REF)
                        g.settings.get().profile?.let { p ->
                            g.sender.send(app.trata.core.alert.TrataAlert(), app.trata.core.alert.SendKind.PROFILE, p)
                        }
                        msg = "Paired with ${f.name}. Ground-level reference set" + if (g.settings.get().profile != null) ", profile written." else "."
                    } else {
                        msg = "Saved ${f.name}, but it did not connect yet. It keeps retrying while armed."
                    }
                }
            }) { Text("Pair") }
        }
    }
    if (msg.isNotEmpty()) Text(msg, color = Palette.text)
}

@Composable
private fun ManualLocation() {
    val g = LocalContext.current.graph
    val scope = rememberCoroutineScope()
    var lat by remember { mutableStateOf("") }
    var lon by remember { mutableStateOf("") }
    var msg by remember { mutableStateOf("") }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(lat, { lat = it }, label = { Text("Latitude") }, modifier = Modifier.weight(1f), singleLine = true)
        OutlinedTextField(lon, { lon = it }, label = { Text("Longitude") }, modifier = Modifier.weight(1f), singleLine = true)
    }
    Button(onClick = {
        val a = lat.trim().toDoubleOrNull()
        val o = lon.trim().toDoubleOrNull()
        if (a == null || o == null || a !in -90.0..90.0 || o !in -180.0..180.0) { msg = "Enter decimal degrees, e.g. 12.9716 and 77.5946"; return@Button }
        scope.launch { g.location.setManual(a, o); msg = "Saved as MANUAL location. A real GPS fix replaces it." }
    }) { Text("Set manual location") }
    if (msg.isNotEmpty()) Text(msg, color = Palette.text)
}

@Composable
private fun Header(t: String) = Text(t, color = Palette.text, fontSize = 22.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 8.dp))

@Composable
private fun Check(label: String, ok: Boolean, detail: String? = null) {
    Row(
        Modifier.fillMaxWidth().background(Palette.card, RoundedCornerShape(10.dp)).padding(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(if (ok) "✓" else "✗", color = if (ok) Palette.green else Palette.red, fontSize = 22.sp, fontWeight = FontWeight.Bold)
        Column(Modifier.padding(start = 10.dp)) {
            Text(label, color = Palette.text, fontSize = 16.sp)
            detail?.let { Text(it, color = Palette.dim, fontSize = 13.sp) }
        }
    }
}

private fun ageText(timeMs: Long): String {
    val s = (System.currentTimeMillis() - timeMs) / 1000
    return when { s < 120 -> "${s}s ago"; s < 7200 -> "${s / 60} min ago"; else -> "${s / 3600} h ago" }
}
