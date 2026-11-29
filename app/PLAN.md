# Trata phone app: plan

Status: **APPROVED 2026-11-29**, with the changes in `.plans/handoffs/app.md`. §9 is resolved and the sections below are updated to match it.

Sources:
- The brief for this workstream.
- `.plans/trata-v1-spec.md`, merged into this branch from `origin/packet-protocol`. Mainly §0, §1, §2, §4 and §5.
- `.plans/handoffs/app.md`: the answers to §9.
- `packet/kotlin/.../TrataPacket.kt`: the wire encoder. The app consumes it read-only through a Gradle `srcDir`.

Scope:
- Only `app/` is edited.
- No byte format, CRC or bit-packing code lives in `app/`. All of it comes from `packet/`.
- BLE (spec §4) comes into scope after M4.

---

## 1. Architecture

### 1.1 Gradle layout (all inside `app/`)

```
app/
  settings.gradle.kts, build.gradle.kts, gradle/ (wrapper + libs.versions.toml)
  core/        pure Kotlin/JVM: no Android imports, unit-tested on the JVM; includes packet/kotlin via srcDir
  phone/       Android application (Compose, service, audio, ASR, TTS, location, storage, BLE)
  tools/       laptop scripts: fetch_models.sh, push_models.sh
  testdata/    benchmark sentence list (WAVs are git-ignored)
  PLAN.md, README.md, BENCHMARK.md
```

`core` holds everything that must be correct and tested without a phone:

| Package | Contents |
|---|---|
| `alert` | `TrataAlert`, `CrisisType`, `MedicalFlag`, `BloodGroup`, `Urgency`, `LatLon`, `MedicalProfile`, `AlertSender`, `LogSender`, `SendKind` |
| `text` | Normaliser (nukta/chandrabindu, ZWJ/ZWNJ, Indic + ASCII digits, Latin lowercase) and tokenizer |
| `extract` | Rule/keyword extractor (crisis, headcount, injured, floor), yes/no classifier and medical-profile extractor. The vocabulary per language is plain Kotlin tables: Devanagari, Tamil script **and** romanised (Hinglish/Tanglish) forms. |
| `urgency` | The spec §5.6 rule |
| `readback` | Builds the read-back phrase list per language from a `TrataAlert`. The same phrase keys work for TTS and for clips. |
| `flow` | SOS conversation state machine. Pure logic, driven by events, with an injected clock, so every timeout is JVM-testable. |
| `wire` | `TrataAlert → trata.packet.VictimPacket` / `ProfilePacket` mapper. It only calls `TrataPacket.encode`. |

`phone` holds the Android adapters behind small interfaces defined in `core`:

| Interface | Implementation |
|---|---|
| `AlertSender` | `LogSender` (M1): logs the alert and the encoded packet hex, and shows both on the mirror. `BleSender` (after M4): spec §4. |
| `Recognizer` | `SherpaRecognizer` (IndicConformer NeMo CTC). Whisper via sherpa-onnx is configured only if the T+7 gate fails. |
| `Vad` | Silero VAD via sherpa-onnx. End of speech is 700 ms of silence. Hard cap 12 s. |
| `Speaker` | `AndroidTtsSpeaker` (offline voices only) now. `ClipSpeaker` (per-language WAVs, spec §5.4) for the stage. A phrase with a missing clip falls back to TTS. |
| `LocationStore` | `LocationManager` GPS + fused/passive updates, all offline. Persists the last fix and its timestamp. Manual coordinate entry at setup. |
| `ProfileStore` | DataStore + kotlinx.serialization |

### 1.2 Process model

- **`ArmedService`** is a foreground service, started from setup.
  - Type `microphone|location`, plus `connectedDevice` once BLE lands.
  - It owns the mic, VAD, ASR, TTS, the sender and the flow state machine. An emergency never depends on an activity being open.
  - It must be armed in advance: Android 14+ forbids starting a mic FGS from the background.
- **Setup asks for an unrestricted battery exemption.** On Nothing OS (the CMF Phone 2 Pro) the FGS can be killed without it.
- **Triggers:**
  1. The case button, via BLE STATUS `event=1`. This is the primary trigger on stage. It arrives with BLE.
  2. Power button ×3: three SCREEN_OFF/ON toggles within 2 s. Best effort.
  3. The on-screen SOS button (testing), on the mirror screen and in the notification.
- **Volume-down ×3 on the mirror screen is not an SOS trigger.** It is the golden-clip fallback (spec §9): it feeds a pre-recorded demo WAV through the same pipeline.
- **The victim flow is voice-only.** The mirror screen only observes the service's `StateFlow`.

### 1.3 Voice SOS flow (spec §5.2, D19)

```
trigger ──► prompt "Boliye, kya hua?"                   ≤300 ms
        ──► listen (VAD, 700 ms end-silence, 12 s cap)
        ──► ASR (whole utterance)                       ≤1.2 s target
        ──► extract + urgency                           ≤50 ms
        ──► SEND SOS ║ read-back "… — sahi?"            ≤3 s hard from end of speech
        ──► listen for yes/no (5 s of silence → keep what was sent)
              haan  → send SOS_CONFIRMED (same fields)
              nahin → "phir se boliye" → listen → re-extract → send a new SOS → read-back (max 1 loop)
        ──► send PROFILE (if one exists) right after the first SOS
```

- The flow is "send first, correct after".
- There are no follow-up questions. A field that wasn't said is sent as unknown.
- One silence timeout applies everywhere: **5 s**.
- Each arrow is timestamped. "Read-back starts" is the moment the first audio buffer starts playing. Every run is appended to `files/latency.csv` and shown on the mirror screen.

### 1.4 Data model (core)

```kotlin
data class TrataAlert(
    val crisisType: CrisisType?,        // null = unknown
    val headcount: Int?,                // null = unknown; a voice SOS always has ≥1 (D21)
    val injured: Int?,
    val floor: Int?,                    // 0 = ground, negative = basement
    val medicalFlags: Set<MedicalFlag>, // from the profile
    val bloodGroup: BloodGroup?,
    val urgency: Urgency?,              // null only for "no SOS yet"; a voice SOS is ≥ LOW
    val lastKnownLocation: LatLon?,     // null = never had a fix
    val locationAgeSeconds: Long?,
    val locationIsManual: Boolean,
)
interface AlertSender { suspend fun send(alert: TrataAlert, kind: SendKind): SendResult }
```

The mapper turns these into wire fields:
- `CrisisType` → the 1:1 crisis code.
- `DIABETIC_INSULIN`, `CANNOT_WALK` and `SEVERE_ALLERGY` → the 3 SOS medical bits.
- `ELDERLY` / `CHILD` → the profile's `age_band`.
- `null` → the wire's unknown code, handled by `packet/`.

---

## 2. Libraries

- All versions are pinned in `gradle/libs.versions.toml`. Nothing makes a network call at runtime.
- **There is no `INTERNET` permission.** The manifest removes it with `tools:node="remove"`.

| Library | Use |
|---|---|
| Kotlin 2.3, AGP 9.1, Gradle 9.3, JDK 17, compileSdk 36, minSdk 26 | Toolchain |
| Jetpack Compose (BOM) + Material 3 | Setup and mirror screens |
| kotlinx.coroutines, kotlinx.serialization, DataStore | Flow, state, persistence |
| sherpa-onnx Android AAR v2.0.3 (k2-fsa GitHub release, fetched by Gradle at build time and verified by SHA-256) | Silero VAD + NeMo CTC ASR (+ Whisper fallback) |
| JUnit 5 (core) | Tests |

- Fonts and icons are bundled (system fonts plus vector drawables until STYLE.md exists).
- ABI: **arm64-v8a only**.

## 3. Model files

Models are **not** committed:
- `tools/fetch_models.sh` downloads them, pinned by revision, and verifies each SHA-256.
- `tools/push_models.sh` runs `adb push` into `/sdcard/Android/data/app.trata/files/models/`.

| File | Source | Size |
|---|---|---|
| `silero_vad.onnx` (v5) | k2-fsa/sherpa-onnx `asr-models` release | 2.3 MB |
| `hi/model.int8.onnx` + `tokens.txt` | `daxpatel235/sherpa-onnx-indicconformer-hi-ctc-int8`: a community int8 CTC export of `ai4bharat/indicconformer_stt_hi_hybrid_ctc_rnnt_large` | 137.5 MB |
| `ta/model.int8.onnx` + `tokens.txt` | `csndhanasekar/sherpa-onnx-indicconformer-ta-int8`: a community export of the Tamil checkpoint (FLEURS WER 33.5% int8 vs 32.1% fp32) | 137.6 MB |
| *(fallback A, only if the gate fails)* `sherpa-onnx-whisper-small` int8 | k2-fsa release | ~360 MB int8 |

- The official AI4Bharat `.nemo` checkpoints are gated on HF, and no official sherpa-onnx export exists. The community exports change only the file format, as described in their model cards. Swapping in our own export later means just a different file.
- Only the setup language's model is loaded (D17), once at arm time, never at SOS time.

## 4. Extraction (M3)

Rule/keyword based, no LLM, pure Kotlin. The vocabulary is spec §5.5 plus romanised forms ("3 log", "teen log", "moonu per", "ground floor", "teesri manzil").

**Process:** normalise → tokenise → keyword windows of ±3 tokens.

**Crisis:**
- The first match in spec priority order (fire > gas > flood > collapse > landslide > earthquake > cyclone > stampede > medical > trapped).
- All 10 codes are supported. No match gives `null` (wire: unspecified).

**Headcount (D21):**
- An explicit number within 2 tokens of a people word.
- Otherwise 1 + distinct family words.
- A bare "bachao" gives 1.
- A voice SOS never has a `null` headcount.

**Injured:** spec rules 1–5. With no injury word at all, it is `null`.

**Floor:**
- An ordinal or number + a floor word.
- Ground gives 0. Basement gives −1.
- Otherwise `null`.

**Yes/no:** the spec table plus romanised and English forms. Anything else counts as silence.

**Tests:** ≥30 transcripts per language, including both demo utterances, H0–H5 / T0–T5, negations, digits, code-mixing, and the ASR spellings observed in M2. The native speakers check the vocabulary before the tests are final.

## 5. Read-back

- Spec §5.4 templates. Unknown fields are skipped.
- `core/readback` produces a list of **phrase keys**, for example `NUM_3, PEOPLE, NUM_1, INJURED, FLOOR_3, CORRECT_Q`. The keys map to:
  - TTS text, e.g. "teen log, ek ghayal, teesri manzil, sahi?";
  - clip file names (`hi/num_3.wav`, …) for `ClipSpeaker`.
- Setup verifies the offline `hi-IN` / `ta-IN` TTS voices exist and shows install steps if they don't.

## 6. Urgency

Spec §5.6, verbatim. It uses only the transcript and the profile, and it is deterministic. Every voice SOS gets at least LOW.

## 7. ASR gate (M2, slim)

**Recordings:** one native speaker records H0–H5 or T0–T5 once each (the sentence table is in `testdata/sentences.tsv`), on the phone, using the debug Bench screen.

**Measurements:**
- word accuracy
- field accuracy
- decode time
- end of speech → read-back latency

These go into a short `BENCHMARK.md`.

**Gate (T+7):** an 8 s Hindi clip decodes in ≤1.5 s on the CMF Phone 2 Pro. Only if it fails, configure Whisper-small via sherpa-onnx (fallback A).

## 8. Milestones

The work does not stop at each milestone. Each milestone gets a report: what was built, and how to test it on the phone.

| M | Deliverable | Phone test |
|---|---|---|
| M1 | Gradle skeleton, `core` + `phone`, `TrataAlert`, `AlertSender`, `LogSender` + packet mapper (JVM round-trip vs `demo_sos`), armed FGS, battery-exemption prompt, location store, no INTERNET. Debug APK. | Install, airplane mode, arm, tap SOS → the mirror shows alert JSON + packet hex. |
| M2 | Mic + VAD + IndicConformer, Bench screen, `tools/` scripts, `BENCHMARK.md`. | Push models, record the 6 sentences, read decode times on screen. |
| M3 | Extractor, urgency, yes/no, ≥30 JVM tests per language. | `./gradlew :core:test`. On the phone: speak → fields. |
| M4 | TTS read-back, yes/no loop (D19), flow state machine, power ×3, golden clip, latency CSV. **CP2.** | Airplane mode, power ×3, speak H0 → hear the read-back < 3 s and see the correct hex on the mirror. |
| M5 | Voice medical profile (spec §5.7), manual coordinate entry. | Speak a profile → see and edit the fields → the demo SOS becomes critical. |
| BLE | `BleSender` (spec §4): GATT TX/STATUS/CONTROL, PING 10 s, STATUS → §5.8 voice feedback, case-button trigger, PROFILE write. `ClipSpeaker`. | With a case: SOS → "Message received". **CP3** with firmware. |
| M6 | Styling per `design/STYLE.md`, once the design assets exist. Until then: plain, legible screens. | n/a |

## 9. Decisions (resolved 2026-11-29)

| # | Question | Decision |
|---|---|---|
| 1 | Headcount when nothing is said | Spec D21: a bare "bachao" → 1. Never `null` for a voice SOS. |
| 2 | Send vs confirm | Send first, correct after. **No follow-up questions.** 5 s silence everywhere. |
| 3 | Whisper runtime | sherpa-onnx only. Whisper is fallback A, used only if the gate fails. |
| 4 | Read-back voice | Android offline TTS first. `ClipSpeaker` for the stage. TTS is the fallback for a missing clip. |
| 5 | Crisis set | The full spec set, 1:1 with the wire. |
| 6 | Urgency speech signal | Dropped. Spec §5.6 only. |
| 7 | Demo phone | CMF Phone 2 Pro (Dimensity 7300 Pro, 8 GB). Unrestricted battery exemption at setup. Native hi + ta speakers are available. |
| 8 | Volume trigger | Not an SOS trigger. Volume-down ×3 on the mirror screen = golden clip. |
| 9 | Manual location | Coordinate entry at setup only. Low priority, after M4. No map. |

## 10. Open items

- **Design assets:** `design/inspo/` and `design/logo/` are still empty. M6 waits for them.
- **Vocabulary check:** the native speakers check the vocabulary and the H/T sentences before M3 is final.

## 11. Progress (2026-11-29)

| Item | State |
|---|---|
| M1 skeleton, `TrataAlert`, `AlertSender`/`LogSender`, mapper | Done. The JVM round-trip equals `demo_sos` / `demo_sos_confirmed`. |
| M2 ASR gate | App side done: Bench tab, scripts, models pinned. Laptop proxy in `BENCHMARK.md`. **The on-phone gate has not been run.** |
| M3 extraction, urgency, yes/no | Done. 34 Hindi + 34 Tamil transcripts plus observed-ASR regression. Native-speaker vocabulary check pending. |
| M4 read-back, D19 loop, power ×3, golden clip, latency CSV | Done in code. **Not yet verified on the phone (CP2).** |
| M5 voice profile, manual coordinates | Done in code. |
| BLE (`BleSender`, STATUS feedback, case-button trigger, PROFILE write) + `ClipSpeaker` + clip recorder | Done in code. Needs the case firmware (CP3). |
| M6 styling | Waiting for `design/` assets. |
