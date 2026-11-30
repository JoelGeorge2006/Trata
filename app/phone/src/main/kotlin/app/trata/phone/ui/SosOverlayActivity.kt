package app.trata.phone.ui

import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.trata.core.online.OnlineStatus
import app.trata.phone.graph
import app.trata.phone.service.ArmedService
import kotlinx.coroutines.delay
import java.lang.ref.WeakReference
import kotlin.math.cos
import kotlin.math.sin

/**
 * The Trata bubble (MVP): opens over whatever is on screen when "Trata bachao" is heard.
 * Says "calling for help", records the next 10 s, sends, calls. Cancel works while recording.
 */
class SosOverlayActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        current = WeakReference(this)
        if (Build.VERSION.SDK_INT >= 27) { setShowWhenLocked(true); setTurnScreenOn(true) }
        @Suppress("DEPRECATION")
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        setContent { Overlay(onCancel = { ArmedService.send(this, ArmedService.ACTION_CANCEL); finish() }, onDone = { finish() }) }
    }

    override fun onDestroy() {
        if (current?.get() === this) current = null
        super.onDestroy()
    }

    companion object {
        @Volatile private var current: WeakReference<SosOverlayActivity>? = null
        fun finishIfOpen() { current?.get()?.let { a -> a.runOnUiThread { a.finish() } } }
    }
}

@Composable
private fun Overlay(onCancel: () -> Unit, onDone: () -> Unit) {
    val g = androidx.compose.ui.platform.LocalContext.current.graph
    val st by g.online.collectAsStateWithLifecycle()
    var level by remember { mutableFloatStateOf(0f) }
    var startedAt by remember { mutableLongStateOf(0L) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    val recording = st.status == OnlineStatus.LISTENING || st.status == OnlineStatus.PROMPTING
    LaunchedEffect(Unit) {
        while (true) {
            now = System.currentTimeMillis()
            level = level * 0.6f + g.ears.lastLevel * 0.4f
            delay(50)
        }
    }
    LaunchedEffect(st.status) {
        if (st.status == OnlineStatus.LISTENING) startedAt = System.currentTimeMillis()
        if (st.status == OnlineStatus.CALLING) { delay(2_500); onDone() }
    }
    val left = if (st.status == OnlineStatus.LISTENING && startedAt > 0) (10 - (now - startedAt) / 1000).coerceIn(0, 10) else 10

    val (title, sub) = when (st.status) {
        OnlineStatus.IDLE, OnlineStatus.PROMPTING -> "Calling for help" to "मदद बुला रहे हैं…"
        OnlineStatus.LISTENING -> "Tell us what happened" to "बोलिए, क्या हुआ?  ·  ${left}s"
        OnlineStatus.TRANSCRIBING, OnlineStatus.SENDING -> "Sending your SOS" to "भेज रहे हैं…"
        OnlineStatus.SENT -> "SOS received" to "Calling the rescue team…"
        OnlineStatus.SMS_ONLY -> "Sent by SMS" to "No internet · calling the rescue team…"
        OnlineStatus.QUEUED -> "Saved · will send" to "Calling the rescue team…"
        OnlineStatus.CALLING -> "Calling the rescue team" to "मदद आ रही है"
        else -> "Trata" to ""
    }

    Box(
        Modifier.fillMaxSize().background(
            Brush.verticalGradient(0f to Color(0x33000000), 0.45f to Color(0xCC0B0B0B), 1f to Color(0xFF0B0B0B)),
        ),
    ) {
        Column(
            Modifier.fillMaxSize().padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Bottom,
        ) {
            Orb(level = if (recording) level else 0.15f, size = 260)
            Spacer(Modifier.height(28.dp))
            Text(title, color = Color.White, fontSize = 30.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
            Text(sub, color = Palette.yellow, fontSize = 20.sp, textAlign = TextAlign.Center)
            st.transcript?.takeIf { it.isNotBlank() }?.let {
                Spacer(Modifier.height(10.dp))
                Text("“$it”", color = Palette.text, fontSize = 18.sp, textAlign = TextAlign.Center)
            }
            Spacer(Modifier.height(18.dp))
            if (st.status == OnlineStatus.LISTENING) {
                Box(Modifier.fillMaxWidth(0.8f).height(8.dp).background(Color(0x33FFFFFF), RoundedCornerShape(4.dp))) {
                    Box(Modifier.fillMaxWidth(((10 - left) / 10f).coerceIn(0f, 1f)).height(8.dp).background(Palette.yellow, RoundedCornerShape(4.dp)))
                }
                Spacer(Modifier.height(12.dp))
                Bars(level)
            }
            Spacer(Modifier.height(22.dp))
            if (recording) {
                Button(
                    onClick = onCancel, modifier = Modifier.fillMaxWidth().height(64.dp), shape = RoundedCornerShape(32.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Color.Black),
                ) { Text("Cancel  ·  रोकें", fontSize = 20.sp, fontWeight = FontWeight.Bold) }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

/** Soft gradient bubble in the logo palette; breathes with the voice level. */
@Composable
fun Orb(level: Float, size: Int) {
    val t = rememberInfiniteTransition(label = "orb")
    val phase by t.animateFloat(0f, 6.2832f, infiniteRepeatable(tween(6000, easing = LinearEasing), RepeatMode.Restart), label = "p")
    val pulse by t.animateFloat(0.96f, 1.04f, infiniteRepeatable(tween(1400), RepeatMode.Reverse), label = "s")
    Canvas(Modifier.size(size.dp)) {
        val r = this.size.minDimension / 2f * (pulse + level.coerceIn(0f, 1f) * 0.25f) * 0.82f
        val c = center
        // glow
        drawCircle(Brush.radialGradient(listOf(Color(0x66F7C21B), Color(0x00F7C21B)), c, r * 1.35f), r * 1.35f, c)
        // body
        drawCircle(Brush.radialGradient(listOf(Color(0xFFFFF4C2), Color(0xFFF7C21B), Color(0xFFE07A10)), Offset(c.x - r * 0.3f, c.y - r * 0.35f), r * 1.4f), r, c)
        // moving dark swirl (logo black) and light highlight
        val o1 = Offset(c.x + cos(phase) * r * 0.35f, c.y + sin(phase) * r * 0.3f)
        drawCircle(Brush.radialGradient(listOf(Color(0xAA111111), Color(0x00111111)), o1, r * 0.7f), r * 0.7f, o1)
        val o2 = Offset(c.x - cos(phase * 0.7f) * r * 0.4f, c.y - sin(phase * 0.7f) * r * 0.25f)
        drawCircle(Brush.radialGradient(listOf(Color(0xCCFFFFFF), Color(0x00FFFFFF)), o2, r * 0.55f), r * 0.55f, o2)
    }
}

@Composable
private fun Bars(level: Float) {
    val t = rememberInfiniteTransition(label = "bars")
    val ph by t.animateFloat(0f, 6.2832f, infiniteRepeatable(tween(900, easing = LinearEasing)), label = "b")
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
        repeat(14) { i ->
            val h = 6f + (level.coerceIn(0f, 1f) * 40f + 4f) * (0.5f + 0.5f * sin(ph + i * 0.6f))
            Box(Modifier.width(4.dp).height(h.dp).background(Color.White, RoundedCornerShape(2.dp)))
        }
    }
}
