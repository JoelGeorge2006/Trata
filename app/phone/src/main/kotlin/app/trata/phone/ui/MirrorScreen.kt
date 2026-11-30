package app.trata.phone.ui

import android.provider.Settings
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.trata.core.alert.TrataAlert
import app.trata.core.flow.Status
import app.trata.phone.R
import app.trata.phone.graph
import app.trata.phone.service.ArmedService
import kotlinx.coroutines.delay

/** Demo mirror (projected for an audience): big transcript, fields with "?" for unknowns, read-back, status, hex. */
@Composable
fun MirrorScreen() {
    val ctx = LocalContext.current
    val g = ctx.graph
    val s by g.flow.collectAsStateWithLifecycle()
    val armed by g.armed.collectAsStateWithLifecycle()
    val engine by g.engineStatus.collectAsStateWithLifecycle()
    var airplane by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        while (true) {
            airplane = Settings.Global.getInt(ctx.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) == 1
            delay(1_000)
        }
    }

    Box(Modifier.fillMaxSize().padding(16.dp)) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusLine(s.status, Modifier.weight(1f))
                Pill(if (airplane) "✈ Airplane mode ON" else "✈ Airplane OFF", if (airplane) Palette.green else Palette.amber)
            }
            Spacer(Modifier.height(16.dp))
            Text(
                s.transcript?.ifBlank { "(silence)" } ?: "Press SOS, power ×3, or the case button, then speak.",
                color = if (s.transcript == null) Palette.dim else Palette.text,
                fontSize = if (s.transcript == null) 22.sp else 40.sp, lineHeight = 48.sp, fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.height(20.dp))
            Fields(s.alert)
            s.readBack?.let {
                Spacer(Modifier.height(16.dp))
                Text("Read-back", color = Palette.dim, fontSize = 14.sp)
                Text("🔊 $it", color = Palette.text, fontSize = 26.sp)
            }
            s.answer?.let { Text("Answer: $it", color = Palette.dim, fontSize = 18.sp) }
            Spacer(Modifier.height(16.dp))
            s.packetHex?.let {
                Text("${s.sentKind} packet (phone: device 0, seq 0; the case stamps both)", color = Palette.dim, fontSize = 14.sp)
                Text(it.chunked(2).joinToString(" "), color = Palette.green, fontSize = 22.sp, fontFamily = FontFamily.Monospace)
            }
            s.latency?.let { l ->
                val e2r = l.endToReadbackMs
                Text(
                    "End of speech → read-back: ${e2r ?: "?"} ms  ·  ASR ${l.asrMs ?: "?"} ms  ·  extract ${l.extractMs} ms  ·  audio ${l.audioMs} ms",
                    color = if (e2r != null && e2r <= 3000) Palette.green else Palette.amber, fontSize = 16.sp,
                )
            }
            s.note?.let { Text(it, color = Palette.amber, fontSize = 14.sp) }
            Spacer(Modifier.height(8.dp))
            val link by g.link.state.collectAsStateWithLifecycle()
            val cs by g.caseStatus.collectAsStateWithLifecycle()
            Text(
                "Case: $link" + (cs?.let { c ->
                    " · ${c.state ?: c.stateCode}" + (c.etaMin?.let { " · ETA $it min" } ?: "") + " · battery ${c.batteryPct}%"
                } ?: ""),
                color = if (link == app.trata.phone.ble.LinkState.READY) Palette.green else Palette.dim, fontSize = 15.sp,
            )
            Text((if (armed) "Armed · " else "Not armed · ") + engine, color = Palette.dim, fontSize = 13.sp)
            Spacer(Modifier.height(24.dp))
            val busy = s.status !in setOf(Status.IDLE, Status.CONFIRMED, Status.SENT, Status.RECEIVED, Status.RESCUE_COMING, Status.FAILED)
            Button(
                onClick = { ArmedService.send(ctx, ArmedService.ACTION_SOS) },
                enabled = !busy,
                modifier = Modifier.fillMaxWidth().height(120.dp),
                shape = RoundedCornerShape(24.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Palette.red, contentColor = Color.White),
            ) { Text("SOS", fontSize = 48.sp, fontWeight = FontWeight.Black) }
            Spacer(Modifier.height(48.dp))
        }
        // Logo, small, in a corner (placeholder mark until design/logo exists).
        Image(
            painterResource(R.drawable.ic_trata), contentDescription = "Trata",
            modifier = Modifier.align(Alignment.BottomEnd).size(28.dp),
        )
    }
}

@Composable
private fun StatusLine(status: Status, modifier: Modifier) {
    val (label, color) = when (status) {
        Status.IDLE -> "Ready" to Palette.dim
        Status.PROMPTING -> "Speak now…" to Palette.amber
        Status.LISTENING -> "Listening…" to Palette.amber
        Status.TRANSCRIBING -> "Understanding…" to Palette.amber
        Status.SENDING -> "Sending…" to Palette.amber
        Status.CONFIRMING -> "Confirming…" to Palette.amber
        Status.CONFIRMED -> "Sent · confirmed ✓" to Palette.green
        Status.SENT -> "Sent ✓" to Palette.green
        Status.RECEIVED -> "Received ✓" to Palette.green
        Status.RESCUE_COMING -> "Rescue coming ✓" to Palette.green
        Status.FAILED -> "Not delivered" to Palette.red
    }
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(18.dp).background(color, CircleShape))
        Text("  $label", color = color, fontSize = 30.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun Pill(text: String, color: Color) {
    Text(
        text, color = Color.Black, fontSize = 14.sp, fontWeight = FontWeight.Bold,
        modifier = Modifier.background(color, RoundedCornerShape(50)).padding(horizontal = 12.dp, vertical = 6.dp),
    )
}

@Composable
private fun Fields(a: TrataAlert?) {
    fun v(x: Any?) = x?.toString()
    val loc = a?.lastKnownLocation?.let {
        "%.4f, %.4f".format(it.lat, it.lon) + (a.locationAgeSeconds?.let { s -> " · ${age(s)}" } ?: "") +
            if (a.locationIsManual) " · MANUAL" else ""
    }
    val floor = a?.floor?.let { if (it == 0) "Ground" else if (it < 0) "Basement ${-it}" else "$it" }
    val rows = listOf(
        "Crisis" to v(a?.crisisType),
        "People" to v(a?.headcount),
        "Injured" to v(a?.injured),
        "Floor" to floor,
        "Urgency" to v(a?.urgency),
        "Medical" to a?.medicalFlags?.takeIf { it.isNotEmpty() }?.joinToString(", "),
        "Location" to loc,
    )
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        for ((k, value) in rows) {
            Row(Modifier.fillMaxWidth().background(Palette.card, RoundedCornerShape(12.dp)).padding(12.dp)) {
                Text(k, color = Palette.dim, fontSize = 20.sp, modifier = Modifier.weight(0.35f))
                Text(
                    if (a == null) "—" else value ?: "?",
                    color = if (a != null && value == null) Palette.amber else Palette.text,
                    fontSize = 26.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(0.65f),
                )
            }
        }
    }
}

private fun age(s: Long) = when {
    s < 90 -> "${s}s old"
    s < 5400 -> "${s / 60} min old"
    else -> "${s / 3600} h old"
}

