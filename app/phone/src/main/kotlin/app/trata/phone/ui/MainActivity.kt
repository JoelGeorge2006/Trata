package app.trata.phone.ui

import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.trata.phone.BuildConfig
import app.trata.phone.graph
import kotlinx.coroutines.launch
import app.trata.phone.service.ArmedService

/**
 * Setup + demo mirror. The victim flow never needs this screen (it runs in [ArmedService]).
 * Plain, high-contrast styling until design/STYLE.md exists (M6).
 */
class MainActivity : ComponentActivity() {
    private var tab by mutableIntStateOf(0)
    private val volumeDowns = ArrayDeque<Long>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Re-arm after an app update / process restart, so "Trata bachao" keeps listening (must start from the foreground).
        val g = graph
        g.scope.launch {
            val s = g.settings.get()
            if (s.armed && s.token != null && !g.armed.value) runOnUiThread { ArmedService.send(this@MainActivity, ArmedService.ACTION_ARM) }
        }
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(background = Palette.bg, surface = Palette.bg, primary = Palette.yellow, onPrimary = Color.Black)) {
                Column(Modifier.fillMaxSize().background(Palette.bg).statusBarsPadding()) {
                    val settings by graph.settings.flow.collectAsStateWithLifecycle(app.trata.phone.data.Settings(token = "loading"))
                    if (settings.token == null) {
                        LoginScreen()
                    } else {
                        val tabs = buildList { add("Home"); add("Setup"); if (BuildConfig.DEBUG) add("Bench") }
                        TabRow(selectedTabIndex = tab, containerColor = Palette.bg, contentColor = Color.White) {
                            tabs.forEachIndexed { i, t -> Tab(selected = tab == i, onClick = { tab = i }, text = { Text(t) }) }
                        }
                        when (tab) {
                            0 -> HomeScreen()
                            1 -> SetupScreen(this@MainActivity)
                            else -> BenchScreen()
                        }
                    }
                }
            }
        }
    }

    /** Volume-down ×3 within 2 s on Home = golden-clip fallback (stage, debug). Not an SOS trigger. */
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (tab == 0 && keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
            val now = System.currentTimeMillis()
            volumeDowns.addLast(now)
            while (volumeDowns.isNotEmpty() && now - volumeDowns.first() > 2_000) volumeDowns.removeFirst()
            if (volumeDowns.size >= 3) {
                volumeDowns.clear()
                ArmedService.send(this, ArmedService.ACTION_GOLDEN)
            }
            return true
        }
        return super.onKeyDown(keyCode, event)
    }
}

/** Logo palette: black, white, Trata yellow. */
object Palette {
    val bg = Color(0xFF0B0B0B)
    val card = Color(0xFF1A1A1A)
    val text = Color(0xFFFFFFFF)
    val dim = Color(0xFFA3A3A3)
    val yellow = Color(0xFFF7C21B)
    val amber = Color(0xFFF7C21B)
    val green = Color(0xFF3DDC84)
    val red = Color(0xFFFF4D4F)
}
