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
        window.statusBarColor = android.graphics.Color.parseColor("#F7F4EC")
        androidx.core.view.WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightStatusBars = true
        // Re-arm after an app update / process restart, so "Trata bachao" keeps listening (must start from the foreground).
        val g = graph
        g.scope.launch {
            val s = g.settings.get()
            if (s.armed && s.token != null && !g.armed.value) runOnUiThread { ArmedService.send(this@MainActivity, ArmedService.ACTION_ARM) }
        }
        setContent {
            MaterialTheme(colorScheme = androidx.compose.material3.lightColorScheme(background = Palette.bg, surface = Palette.bg, primary = Palette.ink, onPrimary = Color.White, secondary = Palette.yellow)) {
                Column(Modifier.fillMaxSize().background(Palette.bg).statusBarsPadding()) {
                    val settings by graph.settings.flow.collectAsStateWithLifecycle(app.trata.phone.data.Settings(token = "loading"))
                    if (settings.token == null) {
                        LoginScreen()
                    } else {
                        val tabs = listOf("Home", "Settings")
                        TabRow(selectedTabIndex = tab, containerColor = Palette.bg, contentColor = Palette.text) {
                            tabs.forEachIndexed { i, t -> Tab(selected = tab == i, onClick = { tab = i }, text = { Text(t) }) }
                        }
                        when (tab) {
                            0 -> HomeScreen()
                            1 -> SetupScreen(this@MainActivity)
                            else -> HomeScreen()
                        }
                    }
                }
            }
        }
    }

    /** No hidden triggers: only the real voice (or the on-screen button) can start an SOS. */
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (false && keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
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

/** Logo palette, light (calm, modern): cream background, white cards, black + Trata yellow accents. */
object Palette {
    val bg = Color(0xFFF7F4EC)
    val card = Color(0xFFFFFFFF)
    val text = Color(0xFF111111)
    val dim = Color(0xFF7A7568)
    val ink = Color(0xFF111111)
    val yellow = Color(0xFFF7C21B)
    val amber = Color(0xFFF7C21B)
    val green = Color(0xFF3DDC84)
    val red = Color(0xFFFF4D4F)
}
