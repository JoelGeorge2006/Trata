package app.trata.phone.ui

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.trata.core.online.OnlineStatus
import app.trata.core.online.SosRecord
import app.trata.phone.data.Settings
import app.trata.phone.graph
import app.trata.phone.service.ArmedService
import kotlinx.coroutines.delay

/** Online spec §5 screens 3 + 5: Home (armed, connection, SOS) and the active SOS (status, ETA, "I am safe"). */
@Composable
fun HomeScreen() {
    val ctx = LocalContext.current
    val g = ctx.graph
    val armed by g.armed.collectAsStateWithLifecycle()
    val live by g.online.collectAsStateWithLifecycle()
    val rec by g.outbox.current.collectAsStateWithLifecycle()
    val settings by g.settings.flow.collectAsStateWithLifecycle(Settings())
    val wake by g.wake.stats.collectAsStateWithLifecycle()
    var online by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        while (true) {
            online = cm.getNetworkCapabilities(cm.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
            delay(2_000)
        }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Dot(if (armed) Palette.green else Palette.red)
            Text(if (armed) "Armed" else "Not armed", color = Palette.text, fontSize = 22.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.weight(1f))
            Dot(if (online) Palette.green else Palette.amber)
            Text(if (online) "Online" else "No internet (SMS + call still work)", color = Palette.dim, fontSize = 14.sp)
        }
        Text(
            if (wake.running) "Listening for \"Trata bachao\"" else if (armed) "Wake phrase off" else "Arm Trata in Setup",
            color = Palette.dim, fontSize = 15.sp,
        )
        if (settings.responderPhone == null) Text("No responder number yet: log in once with internet.", color = Palette.amber)

        val busy = live.status in setOf(OnlineStatus.PROMPTING, OnlineStatus.LISTENING, OnlineStatus.TRANSCRIBING, OnlineStatus.SENDING)
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Orb(level = 0.1f, size = 240)
            Button(
                onClick = { ArmedService.send(ctx, ArmedService.ACTION_SOS) },
                enabled = !busy,
                modifier = Modifier.size(150.dp),
                shape = CircleShape,
                colors = ButtonDefaults.buttonColors(containerColor = Color.Transparent, contentColor = Color.Black),
            ) { Text("SOS", fontSize = 44.sp, fontWeight = FontWeight.Black) }
        }
        Text("Say \"Trata bachao\" or tap the bubble. It records 10 s, sends your SOS and calls for help.",
            color = Palette.dim, fontSize = 14.sp)

        if (busy) {
            Text(
                when (live.status) {
                    OnlineStatus.PROMPTING, OnlineStatus.LISTENING -> "🎙 बोलिए… (Speak now)"
                    OnlineStatus.TRANSCRIBING -> "Understanding…"
                    else -> "Sending…"
                },
                color = Palette.amber, fontSize = 30.sp, fontWeight = FontWeight.Bold,
            )
        }
        rec?.let { ActiveSos(it, live.transcript.takeIf { _ -> live.record?.request?.id == it.request.id }) }
    }
}

@Composable
private fun ActiveSos(r: SosRecord, liveTranscript: String?) {
    val ctx = LocalContext.current
    val s = r.status
    val closed = s?.isClosed == true
    val (label, color) = when {
        closed -> "Closed by responder" to Palette.dim
        s?.ack != null -> ("Rescue team acknowledged ✓" + (s.ack?.etaMin?.let { " · ETA $it min" } ?: "")) to Palette.green
        r.uploaded -> "Received by server ✓" to Palette.green
        r.smsSent -> "Sent by SMS only · retrying upload" to Palette.amber
        else -> "Saved · retrying upload" to Palette.amber
    }
    Column(Modifier.fillMaxWidth().background(Palette.card, RoundedCornerShape(16.dp)).padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, color = color, fontSize = 24.sp, fontWeight = FontWeight.Bold)
        Text("SOS ${r.request.id.take(6)} · ${r.request.createdAt.take(16).replace('T', ' ')}" + if (r.called) " · call placed" else "", color = Palette.dim, fontSize = 13.sp)
        val t = liveTranscript ?: r.request.transcript
        Text(if (t.isNullOrBlank()) "(no speech recognised)" else "“$t”", color = Palette.text, fontSize = 22.sp)
        val f = r.request.fields
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Field("Crisis", f.crisis)
            Field("People", f.headcount?.toString())
            Field("Injured", f.injured?.toString())
            Field("Floor", f.floor?.let { if (it == 0) "G" else if (it < 0) "B${-it}" else "$it" })
        }
        Text("Urgency: ${r.request.urgency}" + (r.request.location?.let { " · %.4f, %.4f".format(it.lat, it.lon) + if (it.manual) " (manual)" else "" } ?: " · location ?"),
            color = Palette.dim, fontSize = 14.sp)
        if (r.userSafe) {
            Text(if (r.userSafeUploaded) "You reported you are safe ✓" else "\"I am safe\" saved · sending…", color = Palette.green, fontSize = 18.sp)
        } else if (!closed) {
            Button(
                onClick = { ArmedService.send(ctx, ArmedService.ACTION_SAFE, r.request.id) },
                modifier = Modifier.fillMaxWidth().height(64.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Palette.green, contentColor = Color.Black),
            ) { Text("I am safe · मैं सुरक्षित हूं", fontSize = 20.sp, fontWeight = FontWeight.Bold) }
        }
    }
}

@Composable
private fun Field(k: String, v: String?) {
    Column(Modifier.background(Palette.bg, RoundedCornerShape(10.dp)).padding(horizontal = 10.dp, vertical = 6.dp)) {
        Text(k, color = Palette.dim, fontSize = 12.sp)
        Text(v ?: "?", color = if (v == null) Palette.amber else Palette.text, fontSize = 22.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun Dot(c: Color) = Box(Modifier.size(14.dp).background(c, CircleShape))
