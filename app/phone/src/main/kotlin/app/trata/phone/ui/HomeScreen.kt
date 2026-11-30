package app.trata.phone.ui

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.trata.core.online.SosRecord
import app.trata.phone.R
import app.trata.phone.graph
import app.trata.phone.service.ArmedService
import kotlinx.coroutines.delay

/** Home: calm and uncluttered. Status chips, the Trata orb, one black mic button, the latest SOS. */
@Composable
fun HomeScreen() {
    val ctx = LocalContext.current
    val g = ctx.graph
    val armed by g.armed.collectAsStateWithLifecycle()
    val rec by g.outbox.current.collectAsStateWithLifecycle()
    val wake by g.wake.stats.collectAsStateWithLifecycle()
    var online by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        while (true) {
            online = cm.getNetworkCapabilities(cm.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
            delay(2_000)
        }
    }

    Column(
        Modifier.fillMaxSize()
            .background(Brush.verticalGradient(listOf(Color(0xFFF7F4EC), Color(0xFFFBF0C9), Color(0xFFF7F4EC))))
            .verticalScroll(rememberScrollState()).padding(20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Image(painterResource(R.drawable.trata_logo), "Trata", Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)))
            Text("  Trata", color = Palette.text, fontSize = 24.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.weight(1f))
            Chip(if (armed) "Armed" else "Off", if (armed) Palette.ink else Color(0xFFD9D4C7), if (armed) Color.White else Palette.text)
            Spacer(Modifier.size(6.dp))
            Chip(if (online) "Online" else "SMS mode", if (online) Palette.yellow else Color(0xFFD9D4C7), Palette.text)
        }
        Spacer(Modifier.height(36.dp))
        Text(if (wake.running) "Listening for" else "Arm Trata in Settings", color = Palette.dim, fontSize = 16.sp)
        Text("“Trata bachao”", color = Palette.text, fontSize = 34.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(20.dp))
        Orb(level = if (wake.running) 0.12f else 0.02f, size = 260)
        Spacer(Modifier.height(20.dp))
        Box(
            Modifier.size(96.dp).clip(CircleShape).background(Palette.ink)
                .semantics { contentDescription = "Ask for help. Records 10 seconds, sends your SOS and calls the rescue team." }
                .clickable { ArmedService.send(ctx, ArmedService.ACTION_SOS) },
            contentAlignment = Alignment.Center,
        ) { MicGlyph(Color.White) }
        Spacer(Modifier.height(10.dp))
        Text("Tap to ask for help", color = Palette.dim, fontSize = 14.sp)
        Spacer(Modifier.height(28.dp))
        rec?.let { LastSos(it) }
    }
}

@Composable
private fun LastSos(r: SosRecord) {
    val ctx = LocalContext.current
    val s = r.status
    val closed = s?.isClosed == true
    val label = when {
        closed -> "Closed by the rescue team"
        s?.ack != null -> "Rescue team coming" + (s.ack?.etaMin?.let { " · $it min" } ?: "")
        r.uploaded -> "Received by the rescue team"
        r.smsSent -> "Sent by SMS · will upload"
        else -> "Saved · sending…"
    }
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(Palette.card).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(10.dp).clip(CircleShape).background(if (s?.ack != null || r.uploaded) Palette.green else Palette.yellow))
            Text("  $label", color = Palette.text, fontSize = 18.sp, fontWeight = FontWeight.Bold)
        }
        val t = r.request.transcript
        Text(if (t.isNullOrBlank()) "(no speech recognised)" else "“$t”", color = Palette.text, fontSize = 17.sp)
        Text(r.request.createdAt.take(16).replace('T', ' ') + if (r.called) " · call placed" else "", color = Palette.dim, fontSize = 13.sp)
        r.status?.messages?.filter { it.ready }?.takeIf { it.isNotEmpty() }?.let { ms ->
            Text("Messages from the rescue team", color = Palette.dim, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            ms.takeLast(3).forEach { m ->
                Text((if (m.hasAudio) "🎙 " else "💬 ") + (m.textNative ?: m.text ?: "(voice note)"), color = Palette.text, fontSize = 16.sp,
                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Color(0xFFFFF4CC)).padding(10.dp))
            }
        }
        if (!closed && !r.userSafe) {
            Button(
                onClick = { ArmedService.send(ctx, ArmedService.ACTION_SAFE, r.request.id) },
                modifier = Modifier.fillMaxWidth().height(52.dp), shape = RoundedCornerShape(26.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Palette.ink, contentColor = Color.White),
            ) { Text("I am safe · मैं सुरक्षित हूं", fontSize = 16.sp, fontWeight = FontWeight.SemiBold) }
        } else if (r.userSafe) {
            Text("You told the team you are safe ✓", color = Palette.green, fontSize = 15.sp, textAlign = TextAlign.Start)
        }
    }
}

@Composable
private fun Chip(text: String, bg: Color, fg: Color) {
    Text(text, color = fg, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
        modifier = Modifier.clip(RoundedCornerShape(50)).background(bg).padding(horizontal = 12.dp, vertical = 6.dp))
}

/** Simple microphone glyph (no icon dependency). */
@Composable
fun MicGlyph(c: Color) {
    androidx.compose.foundation.Canvas(Modifier.size(34.dp)) {
        val w = size.width
        drawRoundRect(c, topLeft = androidx.compose.ui.geometry.Offset(w * 0.34f, 0f),
            size = androidx.compose.ui.geometry.Size(w * 0.32f, w * 0.58f), cornerRadius = androidx.compose.ui.geometry.CornerRadius(w * 0.16f))
        drawArc(c, 0f, 180f, false, topLeft = androidx.compose.ui.geometry.Offset(w * 0.2f, w * 0.25f),
            size = androidx.compose.ui.geometry.Size(w * 0.6f, w * 0.5f), style = androidx.compose.ui.graphics.drawscope.Stroke(w * 0.07f))
        drawLine(c, androidx.compose.ui.geometry.Offset(w * 0.5f, w * 0.75f), androidx.compose.ui.geometry.Offset(w * 0.5f, w * 0.92f), w * 0.07f)
    }
}
