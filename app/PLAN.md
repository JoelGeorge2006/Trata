# Trata phone app: Phase 1 plan

Status: **DRAFT, waiting for OK.** Nothing gets built until you approve this plan and answer the questions in §9.

Sources:
- The brief for this workstream.
- `.plans/trata-v1-spec.md` (on `origin/packet-protocol`, not on this branch yet), mainly §0, §1, §5 and §2 (reference only).
- `packet/kotlin/.../TrataPacket.kt` (reference only, for field names and code values).

Scope: `app/` only. No `packet/`. No byte format, CRC or bit-packing code. No BLE.

---

## 1. Architecture

### 1.1 Gradle layout (all inside `app/`)

```
app/
  settings.gradle.kts, build.gradle.kts, gradle/ (wrapper + libs.versions.toml)
  core/        pure Kotlin/JVM: no Android imports, unit-tested on the JVM
  phone/       Android application (Compose, service, audio, ASR, TTS, location, storage)
  tools/       laptop scripts: fetch_models.sh, push_models.sh, export_indicconformer.py
  testdata/    benchmark WAVs + reference transcripts (WAVs git-ignored, list committed)
  PLAN.md, README.md, BENCHMARK.md
```

`core` holds everything that must be correct and tested without a phone:

| Package | Contents |
|---|---|
| `alert` | `TrataAlert`, `CrisisType`, `MedicalFlag`, `BloodGroup`, `Urgency`, `LatLon`, `AlertSender`, `LogSender`, `SendKind` |
| `text` | Normaliser (nukta/chandrabindu, ZWJ/ZWNJ, Indic + ASCII digits, Latin lowercase), tokenizer |
| `extract` | Rule/keyword extractor (crisis, headcount, injured, floor), yes/no classifier, medical-profile extractor. Vocabulary per language in plain Kotlin tables (Devanagari, Tamil script **and** romanised/Hinglish/Tanglish forms) |
| `urgency` | Deterministic urgency rule (§6) |
| `readback` | Builds the read-back and follow-up sentences per language from a `TrataAlert` |
| `flow` | SOS conversation state machine. Pure logic, driven by events (`SpeechEnded`, `Transcript`, `Silence`, `TtsDone`, ...) with an injected clock, so all timeouts are JVM-testable |

`phone` holds the Android adapters behind small interfaces defined in `core`:

| Interface | Phase 1 implementation |
|---|---|
| `AlertSender` | `LogSender`: logs the alert (Logcat + an on-device JSONL log) and shows it on the mirror. Phase 2 adds `BleSender` with the `TrataAlert → packet` mapper. |
| `Recognizer` | `SherpaIndicConformer`, `WhisperRecognizer` (benchmark only; the loser is removed from the APK after M2) |
| `Vad` | Silero VAD via sherpa-onnx. End of speech = 700 ms of silence, hard cap 12 s (spec §5.2) |
| `Speaker` | `AndroidTtsSpeaker` (offline voices only). The interface also fits a later pre-recorded clip player (spec D18). |
| `LocationStore` | Fused provider (GPS, works in airplane mode) with a `LocationManager` GPS fallback. Persists the last fix + timestamp. Manual override. |
| `ProfileStore` | DataStore + kotlinx.serialization (one small record; Room is overkill for it) |

### 1.2 Process model

- **`ArmedService`**: a foreground service (`microphone|location`; `connectedDevice` is added in phase 2), started from the setup screen. It owns the mic, VAD, ASR, TTS and the flow state machine, so an emergency never depends on an activity being open. Android 14+ forbids starting a mic FGS from the background, so it must be armed in advance. The "Trata armed" notification is part of setup.
- **Triggers:**
  1. Big SOS button (testing), on the mirror screen and in the notification.
  2. Power button ×3: three SCREEN_OFF/ON toggles within 2 s, detected inside the service. Works with the screen off. Behaviour varies by OEM, so this is best effort.
  3. Volume-down ×3 within 2 s: **only while the app is in the foreground** (see Q8).
  4. Wake word: skipped.
- **The victim flow is voice-only.** It never needs the screen. The mirror screen only *observes* the service state via a `StateFlow`.

### 1.3 Voice SOS flow (with timings)

```
trigger ──► prompt "Boliye, kya hua?" (TTS)            ≤300 ms
        ──► listen (VAD, 700 ms end-silence, 12 s cap)
        ──► ASR (whole utterance)                       ≤1.2 s target
        ──► extract + urgency                           ≤50 ms
        ──► SEND SOS (LogSender) ║ read-back starts     ≤3 s hard from end of speech
        ──► follow-up if headcount or injured is null   (ONE question, 5 s silence → skip)
        ──► "sahi?" → listen yes/no                     (5 s silence → keep what was sent)
              yes  → send SOS_CONFIRMED
              no   → "phir se boliye" → listen → re-extract → send new SOS → read back (max 1 loop)
```

This is "send first, correct after" (spec D19). The SOS is sent **before** any question is asked, so nothing blocks it. See Q2.

Latency is timestamped at each arrow (`SystemClock.elapsedRealtimeNanos`). "Read-back starts" = `UtteranceProgressListener.onStart`. Each run is appended to `files/latency.csv` and shown on the mirror as a breakdown.

### 1.4 Data model (core)

```kotlin
data class TrataAlert(
    val crisisType: CrisisType?,        // null = unknown
    val headcount: Int?,                // null = unknown, never 0-as-unknown
    val injured: Int?,
    val floor: Int?,                    // 0 = ground, negative = basement
    val medicalFlags: Set<MedicalFlag>, // from the profile; empty = none known
    val bloodGroup: BloodGroup?,
    val urgency: Urgency?,              // null = unknown
    val lastKnownLocation: LatLon?,     // null = never had a fix
    val locationAgeSeconds: Long?,
    val locationIsManual: Boolean,
)
enum class CrisisType { COLLAPSE, FLOOD, FIRE, EARTHQUAKE, LANDSLIDE, TRAPPED, MEDICAL, CYCLONE, STAMPEDE, GAS_LEAK, OTHER }
enum class MedicalFlag { DIABETIC_INSULIN, CANNOT_WALK, SEVERE_ALLERGY, CARDIAC, PREGNANT, ELDERLY, CHILD, DIALYSIS }
enum class Urgency { LOW, HIGH, CRITICAL }
enum class SendKind { SOS, SOS_CONFIRMED, PROFILE }

interface AlertSender { suspend fun send(alert: TrataAlert, kind: SendKind): SendResult }
```

These are domain types, not wire types. No byte layout lives in `app/`. In phase 2, one mapper converts `TrataAlert → trata.packet.VictimPacket`. `ELDERLY`/`CHILD` become the profile's `age_band`, and `DIABETIC_INSULIN`/`CANNOT_WALK`/`SEVERE_ALLERGY` become the 3 SOS bits.

---

## 2. Libraries

All versions are pinned in `libs.versions.toml`. Nothing makes a network call at runtime. The app requests **no `INTERNET` permission**: the manifest removes it with `tools:node="remove"`, so a transitive library cannot add it back. That gives a hard airplane-mode guarantee.

| Library | Use |
|---|---|
| Kotlin 2.x, AGP 8.x, JDK 17, compileSdk 35, minSdk 26, targetSdk 35 | Toolchain (already installed on this Mac: JDK 17, SDK 34–36, NDK 28) |
| Jetpack Compose (BOM) + Material 3 | Setup and mirror screens only, themed per `design/STYLE.md` |
| kotlinx.coroutines, kotlinx.serialization | Flow, state, persistence |
| DataStore | Profile, language, settings, last-known location |
| play-services-location | Fused provider (works offline). `LocationManager` fallback if GMS is missing |
| sherpa-onnx Android AAR (k2-fsa) | Silero VAD + IndicConformer CTC (+ Whisper, if chosen in Q3) |
| whisper.cpp (built from source with the NDK via CMake, JNI) | Benchmark candidate (a) only. See Q3 |
| osmdroid + MBTiles (optional) | Offline "tap to set location" map, only if a tile file is provided (Q9) |
| JUnit 5 (core), AndroidX Test (instrumented) | Tests |

Fonts and icons are bundled as resources (e.g. Material Symbols subset + the STYLE.md fonts). No downloadable fonts, no Google Fonts provider.

ABI: **arm64-v8a only**, which keeps the native libraries small.

---

## 3. Model files

Models are **not** committed. `tools/fetch_models.sh` downloads/exports them on the laptop. `tools/push_models.sh` runs `adb push` into `/sdcard/Android/data/<pkg>/files/models/`. The app checks they are present at setup and says so on screen. Sizes are estimates, to be confirmed in M2.

| File | Purpose | Est. size | RAM at runtime |
|---|---|---|---|
| `silero_vad.onnx` (v5) | VAD | ~2 MB | <20 MB |
| `indicconformer-hi-ctc-int8.onnx` + `tokens.txt` | Hindi ASR (AI4Bharat IndicConformer large, hybrid CTC head, exported via NeMo → ONNX → int8) | ~120–140 MB | ~300–400 MB |
| `indicconformer-ta-ctc-int8.onnx` + `tokens.txt` | Tamil ASR | ~120–140 MB | ~300–400 MB |
| `ggml-base-q5_1.bin` | whisper.cpp base (benchmark) | ~57 MB | ~200 MB |
| `ggml-small-q5_1.bin` | whisper.cpp small (benchmark) | ~180 MB | ~500 MB |

Only the setup language's ASR model is loaded (spec D17), and it is loaded once when the service is armed, never at SOS time. After M2, only the winning engine is pushed. Expected on-device total: ~145 MB (one language) or ~280 MB (both).

The IndicConformer ONNX export is the riskiest step in phase 1. If no ready-made sherpa-onnx export exists, `tools/export_indicconformer.py` does it with NeMo on the laptop (one-time, needs internet on the laptop only).

---

## 4. Extraction (M3)

Rule/keyword based, no LLM, pure Kotlin. Vocabulary = spec §5.5 tables, plus romanised forms, because Whisper may emit Latin script and the brief requires Hinglish ("3 log", "teen log", "moonu per", "ground floor", "teesri manzil").

- Normalise → tokenise → keyword windows of ±3 tokens.
- **Crisis:** spec priority order (fire > gas > flood > collapse > landslide > earthquake > cyclone > stampede > medical > trapped). No match → `null`.
- **Numbers:** Hindi/Tamil cardinals and ordinals in native script and romanised; ASCII + Devanagari + Tamil digits; "3rd", "teesri", "moonaavathu".
- **Headcount:** explicit number within 2 tokens of a people word; else 1 + distinct family words; **else `null`** (see Q1).
- **Injured:** spec rules 1–4 (number + injury word, family attribution, unattributed = 1, negation = 0). No injury word → `null`.
- **Floor:** ordinal/number + floor word; ground = 0; basement = −1 (or "−N basement" if a number is given). Else `null`.
- **Yes/no:** haan/hāṁ/ji/sahi/theek, aamaa/aamaam/sari, yes/yeah/ok vs nahi/na/galat, illai/illa/vendaam/thappu, no. Anything else = silence.
- Tests: **≥30 transcripts per language** with expected fields, including both spec demo utterances, the 12 benchmark sentences (§7), negations, digits, code-mixing, and the ASR misspellings seen in M2.

## 5. Read-back and follow-up (M4)

- Templates per spec §5.4. Unknown fields are skipped. Example, Hindi: "Teen log, ek ghayal, teesri manzil — sahi?". Tamil: "Moonu per, oruthar-ukku kaayam, moonaavathu maadi — sariyaa?"
- Follow-up: one question for the first missing field (headcount first, then injured): "Kitne log hain?" / "Ethana per irukkeenga?". The answer is parsed with the same extractor and merged. 5 s of silence → skip.
- Engine: Android `TextToSpeech` with an explicitly selected **offline** `hi-IN` / `ta-IN` voice (`isNetworkConnectionRequired == false`). Setup checks the voice exists and shows a warning if it doesn't, with steps to install it. See Q4.

## 6. Urgency (M3)

Spec §5.6 rule, verbatim (critical keywords, fire/gas, flood + water rising, insulin/cannot-walk + collapse-type crisis → critical; injured ≥1 or a serious crisis type → high; else low), **plus** the brief's speech signal:

- The speech signal can only bump **low → high**. It never decides critical and never downgrades.
- Trigger: utterance RMS energy above the level recorded during setup by ≥ X dB **and** speech rate (VAD voiced-segment rate) above Y. Thresholds are calibrated in M2 from the recorded clips.
- The rule stays deterministic for a given recording, so tests can pin it.

## 7. ASR benchmark (M2)

**Sentences** (demo + 5 variations per language; romanised here, references stored in native script). The Tamil needs a native speaker's check (spec open item 4).

| # | Hindi | Expected (crisis, people, injured, floor) |
|---|---|---|
| H0 | Bachao! Building gir gayi, hum teen log hain, maa ghayal hai, teesri manzil. | collapse, 3, 1, 3 |
| H1 | Bachao, ghar mein paani bhar gaya, hum paanch log hain, koi ghayal nahi, ground floor. | flood, 5, 0, 0 |
| H2 | Madad karo! Aag lagi hai, 2 log hain, papa ko chot lagi hai, doosri manzil. | fire, 2, 1, 2 |
| H3 | Pahad gir gaya, landslide hua, hum chaar log hain, do log ghayal hain. | landslide, 4, 2, ? |
| H4 | Building collapse ho gayi, main aur meri beti basement mein phanse hain, beti ko chot lagi. | collapse, 2, 1, −1 |
| H5 | Help! 3rd floor pe aag lagi, 6 log hain. | fire, 6, ?, 3 |

| # | Tamil | Expected |
|---|---|---|
| T0 | Kaappaathunga! Building idinjiduchu, naanga moonu peru irukkom, ammaavukku kaayam, moonaavathu maadi. | collapse, 3, 1, 3 |
| T1 | Kaappaathunga, veettukulla thanni varuthu, naanga anju peru, yaarukkum kaayam illa, ground floor. | flood, 5, 0, 0 |
| T2 | Udhavi! Thee pidichiduchu, rendu peru irukkom, appaavukku adipattuduchu, rendaavathu maadi. | fire, 2, 1, 2 |
| T3 | Mann sarivu aayiduchu, naanga naalu peru, rendu perukku kaayam. | landslide, 4, 2, ? |
| T4 | Building vizhunthuduchu, naanum en magalum basement-la maattikittom, magalukku kaayam. | collapse, 2, 1, −1 |
| T5 | Help! 3rd floor-la neruppu, aaru per irukkom. | fire, 6, ?, 3 |

**Method:**
- A debug-only "Bench" screen prompts each sentence and records a 16 kHz WAV. Ideally ≥2 speakers × 3 takes; WAVs can also be `adb push`ed.
- Every recording runs through each candidate engine on the phone.
- Report per engine and language:
  - Word accuracy (1 − WER, on normalised text)
  - Field-extraction accuracy (4 fields × N clips)
  - Decode time (p50/p90)
  - End of speech → read-back latency
  - Model size and peak RAM
- Results go to `app/BENCHMARK.md`.

**Decision rule:** pick the engine with the best field-extraction accuracy that meets the latency budget. Spec gate: an 8 s Hindi clip decodes in ≤1.5 s. Expectation (not a result): IndicConformer wins on Tamil by a wide margin. Whisper small may be too slow on a mid-range phone, and Whisper base is weak on Tamil.

## 8. Milestones

Each milestone ends with: exact phone test steps + what you should see. **Then I stop and wait for your results.**

| M | Deliverable | How you'll test it |
|---|---|---|
| M1 | Gradle skeleton, `core` + `phone`, `TrataAlert`, `AlertSender`, `LogSender`. Unarmed/armed service with notification. SOS button → `LogSender` logs a hard-coded alert. Location store (last fix + age). No INTERNET permission. Debug APK builds. | `adb install`, airplane mode on, arm, tap SOS → Logcat line + JSON on screen. Location age ticks. |
| M2 | Mic + VAD + both ASR engines + Bench screen + `tools/` scripts. `BENCHMARK.md` (WER + latency). Engine chosen. | Push models, record the 12 sentences, read the results table on the phone. Send me the CSV. |
| M3 | Extractor, urgency, normaliser, yes/no, ≥30 JVM tests per language. Field accuracy added to `BENCHMARK.md`. | `./gradlew :core:test` (laptop). On the phone: speak → fields on the debug screen. |
| M4 | Offline TTS read-back, follow-up, yes/no loop, full flow state machine, power ×3 trigger, latency CSV. | Airplane mode, screen off, press power ×3, speak H0 → hear the read-back < 3 s, say "haan" → Logcat `SOS_CONFIRMED`. |
| M5 | Voice medical profile: 30 s recording → flags + blood group → spoken confirmation → DataStore. Manual location entry. Profile flags flow into `TrataAlert` and urgency. | Record "mujhe sugar hai, insulin leta hoon, blood group O positive" → hears it back, flags saved; the demo SOS becomes critical. |
| M6 | Setup + demo mirror screens styled per `design/STYLE.md`. Each screen names the inspo image it follows. README + final debug APK. | Walk through setup; project the mirror; run H0 and T0 end to end. |

---

## 9. Decisions I need from you

The brief and the spec disagree in places. My recommendation comes first in each.

1. **Headcount when nothing is said.** The brief says unsaid → `null`, and `null` triggers one follow-up. Spec D21 says a bare "bachao" → 1. *Recommend the brief's rule:* explicit number → that number; family words → 1 + family; otherwise `null` → follow-up. The phase 2 mapper sends `null` as unknown.
2. **Order of send vs confirm.** The brief's order is read-back → yes/no → follow-up → send. Spec D19 is send first, correct after. *Recommend D19 + the brief's follow-up:*
   - send the SOS right after extraction;
   - ask the follow-up;
   - "haan" → `SOS_CONFIRMED`; "nahi" → listen again and re-send.
   - One silence timeout: 5 s (the spec says 8 s for yes/no; I'd use 5 s everywhere for a tighter demo).
3. **Whisper runtime for the bake-off.** The brief says whisper.cpp via JNI. sherpa-onnx can also run Whisper (it is the spec's fallback A), which means one native runtime and one API, and less JNI work. *Recommend sherpa-onnx for both candidates.* If you want whisper.cpp specifically, I'll build it, at a cost of roughly half a day.
4. **Read-back voice.** The brief says Android offline voices or Indic-TTS. Spec D18 says pre-recorded clips. *Recommend Android offline TTS now* (no recording session needed), behind the `Speaker` interface so clips can replace it later. Risk: some OEM TTS engines lack an offline Tamil voice, so the demo phone needs Google TTS with hi-IN and ta-IN downloaded.
5. **Crisis set.** The brief lists 5 types; the spec has 10 wire codes. *Recommend extracting the full spec set,* so phase 2 maps 1:1. The brief's 5 are a subset; the rest cost only a few keywords each.
6. **Urgency speech signal.** *Recommend the bump-only rule in §6* (low → high, never critical). The alternative is to drop it and use the spec rule only.
7. **Demo phone.** Which model and how much RAM (spec open item 1)? This decides whether IndicConformer large can meet the latency gate. I'd like it before M2.
8. **Volume-button trigger.** It only works while the app is in the foreground, unless you enable an Accessibility Service (intrusive; Play-store-hostile). *Recommend:* power ×3 (works with the screen off) + volume-down ×3 in the foreground only.
9. **Manual location.** *Recommend coordinate entry now,* plus an osmdroid tap-map only if the base station's Bengaluru MBTiles file is available (same file → same map as the base). Otherwise coordinates only.

## 10. Blockers outside my folder

- **Design assets are missing.** `design/inspo/` and `design/logo/` contain only `.gitkeep` (branch `paradev-workspace-setup-af244018`). `design/NOTES.md` and `design/STYLE.md` don't exist, and the base station has no style yet. I can't extract a palette or map screens to inspo images until they are added. This doesn't block M1–M5. Once the images land, I'll propose `design/STYLE.md` and wait for your OK before M6.
- **`.plans/` is not on this branch.** I read the spec from `origin/packet-protocol`. Fine for now; it arrives with the packet merge.
- **Tamil vocabulary** (spec §5.5 and the T-sentences above) needs a native-speaker check before the M3 tests are final.
