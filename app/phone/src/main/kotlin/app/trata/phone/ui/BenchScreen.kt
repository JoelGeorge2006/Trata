package app.trata.phone.ui

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.trata.core.alert.Language
import app.trata.core.bench.BenchSentence
import app.trata.core.bench.BenchSentences
import app.trata.core.bench.Metrics
import app.trata.core.extract.Extractor
import app.trata.core.flow.ListenSpec
import app.trata.phone.audio.Wav
import app.trata.phone.data.Settings
import app.trata.phone.graph
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** M2 gate (spec §5.3, slim): one speaker reads 6 sentences; word accuracy, fields, decode time; 8 s decode gate. */
@Composable
fun BenchScreen() {
    val ctx = LocalContext.current
    val g = ctx.graph
    val scope = rememberCoroutineScope()
    val settings by g.settings.flow.collectAsStateWithLifecycle(Settings())
    val lang = g.language // online plan: Hindi only
    val dir = remember { ctx.getExternalFilesDir("bench")!! }
    val csv = remember { File(ctx.getExternalFilesDir(null), "bench.csv") }
    val results = remember { mutableStateMapOf<String, String>() }
    var busy by remember { mutableStateOf<String?>(null) }
    var gate by remember { mutableStateOf("") }

    suspend fun ensureModel(): Boolean {
        val err = withContext(Dispatchers.Default) { g.engines.ensureLoaded(lang) }
        if (err != null) gate = err
        return err == null
    }

    fun run(s: BenchSentence) {
        busy = s.id
        scope.launch {
            try {
                if (!ensureModel()) return@launch
                results[s.id] = "Speak now…"
                val rec = g.ears.recordUtterance(ListenSpec(noSpeechTimeoutMs = 8_000, maxSpeechMs = 12_000))
                if (rec == null) { results[s.id] = "No speech heard"; return@launch }
                val samples = rec.first
                Wav.write(File(dir, "${s.id}.wav"), samples)
                val t0 = System.nanoTime()
                val text = withContext(Dispatchers.Default) { g.engines.transcribe(samples) } ?: ""
                val decodeMs = (System.nanoTime() - t0) / 1_000_000
                val e = Extractor(lang).extract(text)
                val wa = Metrics.wordAccuracy(s.native, text)
                val fields = Metrics.fieldsCorrect(s, e)
                val audioMs = samples.size / 16
                results[s.id] = "\"$text\"\nword acc ${"%.0f".format(wa * 100)}% · fields $fields/4 · audio $audioMs ms · decode $decodeMs ms" +
                    "\n→ ${e.crisis ?: "?"}, ${e.headcount}, ${e.injured ?: "?"}, ${e.floor ?: "?"}"
                if (!csv.exists()) csv.writeText("device,language,id,audio_ms,decode_ms,word_acc,fields,transcript\n")
                csv.appendText("${Build.MODEL},${lang.name},${s.id},$audioMs,$decodeMs,${"%.3f".format(wa)},$fields,\"${text.replace("\"", "'")}\"\n")
            } finally {
                busy = null
            }
        }
    }

    fun runGate() {
        busy = "gate"
        scope.launch {
            try {
                if (!ensureModel()) return@launch
                // Build an 8 s clip from this speaker's recordings (the gate is "an 8 s Hindi clip").
                val all = BenchSentences.forLanguage(lang).mapNotNull { s ->
                    File(dir, "${s.id}.wav").takeIf { it.isFile }?.let { Wav.read(it).samples }
                }
                if (all.isEmpty()) { gate = "Record at least two sentences first."; return@launch }
                val joined = all.reduce { a, b -> a + FloatArray(4_800) + b }
                val clip = if (joined.size >= 128_000) joined.copyOf(128_000) else joined
                val times = (1..3).map {
                    val t0 = System.nanoTime()
                    withContext(Dispatchers.Default) { g.engines.transcribe(clip) }
                    (System.nanoTime() - t0) / 1_000_000
                }.sorted()
                val median = times[1]
                gate = "Gate: ${clip.size / 16} ms clip decoded in $times ms (median $median ms) → " +
                    if (median <= 1500 && clip.size >= 128_000) "PASS (≤ 1500 ms)" else if (clip.size < 128_000) "clip < 8 s, record more" else "FAIL → try Whisper fallback"
                csv.appendText("${Build.MODEL},${lang.name},GATE,${clip.size / 16},$median,,,\"${times.joinToString(" ")}\"\n")
            } finally {
                busy = null
            }
        }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("ASR gate · ${lang.name} · ${Build.MODEL}", color = Palette.text, fontSize = 22.sp, fontWeight = FontWeight.Bold)
        Text("Model load: ${g.engines.loadMs?.let { "$it ms" } ?: "not loaded"} · results → ${csv.absolutePath}", color = Palette.dim, fontSize = 13.sp)
        for (s in BenchSentences.forLanguage(lang)) {
            Column(Modifier.fillMaxWidth().background(Palette.card, RoundedCornerShape(12.dp)).padding(12.dp)) {
                Text("${s.id}  ${s.native}", color = Palette.text, fontSize = 18.sp)
                Text(s.romanised, color = Palette.dim, fontSize = 14.sp)
                Text("expect: ${s.crisis ?: "?"}, ${s.headcount}, ${s.injured ?: "?"}, ${s.floor ?: "?"}", color = Palette.dim, fontSize = 13.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { run(s) }, enabled = busy == null) { Text(if (busy == s.id) "Listening…" else "Record") }
                    if (s.id == "H0" || s.id == "T0") OutlinedButton(enabled = File(dir, "${s.id}.wav").isFile || results[s.id] != null, onClick = {
                        val dst = File(ctx.getExternalFilesDir("golden"), if (lang == Language.HINDI) "hi.wav" else "ta.wav")
                        File(dir, "${s.id}.wav").copyTo(dst, overwrite = true)
                        gate = "Saved ${s.id} as the golden clip ($dst)"
                    }) { Text("Use as golden clip") }
                }
                results[s.id]?.let { Text(it, color = Palette.green, fontSize = 15.sp) }
            }
        }
        Button(onClick = { runGate() }, enabled = busy == null) { Text("Run 8 s decode gate") }
        if (gate.isNotEmpty()) Text(gate, color = Palette.amber, fontSize = 16.sp)
        Spacer(Modifier.height(24.dp))
        ClipRecorder(lang)
        Spacer(Modifier.height(48.dp))
    }
}
