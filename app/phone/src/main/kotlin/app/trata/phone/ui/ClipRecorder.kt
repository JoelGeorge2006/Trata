package app.trata.phone.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import app.trata.core.alert.Language
import app.trata.core.alert.TrataAlert
import app.trata.core.flow.ListenSpec
import app.trata.core.readback.PhraseBook
import app.trata.core.readback.ReadBack
import app.trata.core.readback.Utterance
import app.trata.phone.audio.Wav
import app.trata.phone.graph
import kotlinx.coroutines.launch

/**
 * Debug tool for the clip session (spec §5.4, target T+16): the native speaker reads each phrase once.
 * Clips are VAD-trimmed and saved where the stage voice reads them. Missing clips fall back to TTS.
 */
@Composable
fun ClipRecorder(lang: Language) {
    val g = LocalContext.current.graph
    val scope = rememberCoroutineScope()
    val keys = remember(lang) { PhraseBook.allKeys(lang) }
    var refresh by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf<String?>(null) }
    val done = remember(refresh, lang) { keys.count { g.mouth.clip(lang, it).isFile } }

    Text("Read-back clips · $done / ${keys.size} recorded", color = Palette.text, fontSize = 22.sp, fontWeight = FontWeight.Bold)
    Text("Quiet room, phone 20 cm away, natural pace. Each clip is trimmed automatically.", color = Palette.dim, fontSize = 13.sp)
    OutlinedButton(onClick = {
        scope.launch { g.mouth.say(ReadBack.build(TrataAlert(headcount = 3, injured = 1, floor = 3), lang)) }
    }) { Text("Preview demo read-back (clips + TTS for missing)") }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        for (k in keys) {
            val has = remember(refresh, k, lang) { g.mouth.clip(lang, k).isFile }
            Row(
                Modifier.fillMaxWidth().background(Palette.card, RoundedCornerShape(10.dp)).padding(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(PhraseBook.text(lang, k), color = Palette.text, fontSize = 17.sp)
                    Text(k + if (has) "  ✓" else "", color = if (has) Palette.green else Palette.dim, fontSize = 12.sp)
                }
                Button(enabled = busy == null, onClick = {
                    busy = k
                    scope.launch {
                        try {
                            val rec = g.ears.recordUtterance(ListenSpec(noSpeechTimeoutMs = 6_000, maxSpeechMs = 8_000), minSilenceS = 0.5f)
                            if (rec != null) Wav.write(g.mouth.clip(lang, k), rec.first)
                        } finally { busy = null; refresh++ }
                    }
                }) { Text(if (busy == k) "…" else "Rec") }
                if (has) OutlinedButton(onClick = { scope.launch { g.mouth.say(Utterance.of(k)) } }) { Text("▶") }
            }
        }
    }
}
