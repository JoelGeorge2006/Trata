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
    val lang = settings.language ?: Language.HINDI

    var tick by remember { mutableIntStateOf(0) } // re-evaluate checks after returning from system screens
    LaunchedEffect(Unit) { while (true) { delay(2_000); tick++ } }
    val perms = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { tick++ }

    fun granted(p: String) = ContextCompat.checkSelfPermission(ctx, p) == PackageManager.PERMISSION_GRANTED
    val mic = remember(tick) { granted(Manifest.permission.RECORD_AUDIO) }
    val loc = remember(tick) { granted(Manifest.permission.ACCESS_FINE_LOCATION) }
    val notif = remember(tick) { Build.VERSION.SDK_INT < 33 || granted(Manifest.permission.POST_NOTIFICATIONS) }
    val battery = remember(tick) { ctx.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(ctx.packageName) }
    val models = remember(tick, lang) { g.engines.modelsPresent(lang) }
    var voice by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(lang, tick / 5) { voice = g.tts.offlineVoice(lang)?.name }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Header("1 · Language")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Language.entries.forEach { l ->
                FilterChip(
                    selected = lang == l,
                    onClick = { scope.launch { g.settings.update { it.copy(language = l) }; if (armed) g.loadEngines() } },
                    label = { Text(if (l == Language.HINDI) "हिन्दी Hindi" else "தமிழ் Tamil", fontSize = 18.sp) },
                )
            }
        }

        Header("2 · Checks")
        Check("Microphone permission", mic)
        Check("Location permission (GPS works offline)", loc)
        Check("Notifications", notif)
        Check("Battery: Unrestricted (Nothing OS kills the service otherwise)", battery)
        Check("Speech models on phone (${lang.name})", models, if (models) null else "Run app/tools/push_models.sh")
        Check("Offline TTS voice ${lang.bcp47}", voice != null, voice ?: "Install it: Settings → TTS → Google → Install voice data")
        val fix = settings.lastFix
        Check(
            "Last-known location", fix != null,
            fix?.let { "%.5f, %.5f · %s".format(it.lat, it.lon, if (it.manual) "MANUAL" else "GPS ${ageText(it.timeMs)}") }
                ?: "Open near a window to get a GPS fix",
        )
        val bt = remember(tick) { Build.VERSION.SDK_INT < 31 || granted(Manifest.permission.BLUETOOTH_CONNECT) }
        Check("Bluetooth permission (case link)", bt)
        Check("Armed", armed, engine)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = {
                perms.launch(buildList {
                    add(Manifest.permission.RECORD_AUDIO); add(Manifest.permission.ACCESS_FINE_LOCATION)
                    add(Manifest.permission.ACCESS_COARSE_LOCATION)
                    if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
                    if (Build.VERSION.SDK_INT >= 31) { add(Manifest.permission.BLUETOOTH_SCAN); add(Manifest.permission.BLUETOOTH_CONNECT) }
                }.toTypedArray())
            }) { Text("Grant permissions") }
            OutlinedButton(onClick = {
                runCatching {
                    activity.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${ctx.packageName}")))
                }.onFailure { activity.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
            }) { Text("Battery exemption") }
            OutlinedButton(onClick = {
                runCatching { activity.startActivity(Intent("com.android.settings.TTS_SETTINGS")) }
            }) { Text("TTS settings") }
            if (armed) {
                OutlinedButton(onClick = { ArmedService.send(ctx, ArmedService.ACTION_DISARM) }) { Text("Disarm") }
            } else {
                Button(onClick = { ArmedService.send(ctx, ArmedService.ACTION_ARM) }, enabled = mic) { Text("Arm Trata") }
            }
        }

        Header("3 · Voice medical profile")
        ProfileSection(lang, settings.profile)

        Header("4 · Case (BLE)")
        CaseSection(settings)

        Header("5 · Manual location (only if GPS never got a fix)")
        ManualLocation()
        Spacer(Modifier.height(48.dp))
    }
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
