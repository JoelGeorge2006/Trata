package app.trata.phone.ui

import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.trata.phone.graph
import app.trata.phone.service.ArmedService
import kotlinx.coroutines.delay
import java.lang.ref.WeakReference

/** Online spec §2 / §5 screen 4: the 10 s countdown with a large Cancel. Shows over the lock screen. */
class CountdownActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        current = WeakReference(this)
        if (Build.VERSION.SDK_INT >= 27) { setShowWhenLocked(true); setTurnScreenOn(true) }
        @Suppress("DEPRECATION")
        window.addFlags(
            WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON,
        )
        setContent {
            val endsAt by graph.countdownEndsAt.collectAsStateWithLifecycle()
            var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
            LaunchedEffect(Unit) { while (true) { now = System.currentTimeMillis(); delay(100) } }
            LaunchedEffect(endsAt) { if (endsAt == null) finish() }
            val left = (((endsAt ?: now) - now + 999) / 1000).coerceAtLeast(0)
            Column(
                Modifier.fillMaxSize().background(Color(0xFF2A0A0A)).padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
            ) {
                Text("SOS in", color = Palette.text, fontSize = 32.sp)
                Text("$left", color = Palette.red, fontSize = 160.sp, fontWeight = FontWeight.Black)
                Text("मदद बुलाई जा रही है", color = Palette.text, fontSize = 26.sp)
                Text("Say \"Trata ruko\" to stop · power button = send now", color = Palette.dim, fontSize = 16.sp, textAlign = TextAlign.Center)
                Spacer(Modifier.height(32.dp))
                Button(
                    onClick = { ArmedService.send(this@CountdownActivity, ArmedService.ACTION_CANCEL) },
                    modifier = Modifier.fillMaxWidth().height(160.dp), shape = RoundedCornerShape(28.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Color.Black),
                ) { Text("CANCEL  ·  रोकें", fontSize = 40.sp, fontWeight = FontWeight.Black) }
                Spacer(Modifier.height(16.dp))
                OutlinedButton(
                    onClick = { ArmedService.send(this@CountdownActivity, ArmedService.ACTION_START_NOW) },
                    modifier = Modifier.fillMaxWidth().height(64.dp),
                ) { Text("Send now", fontSize = 20.sp, color = Palette.text) }
            }
        }
    }

    override fun onDestroy() {
        if (current?.get() === this) current = null
        super.onDestroy()
    }

    companion object {
        @Volatile private var current: WeakReference<CountdownActivity>? = null
        fun finishIfOpen() { current?.get()?.let { a -> a.runOnUiThread { a.finish() } } }
    }
}
