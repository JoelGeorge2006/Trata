# Trata phone app

Offline, voice-first SOS for the victim's phone. The victim speaks Hindi or Tamil. The app extracts fixed fields, reads them back, and sends them as a 16-byte packet. Phase 1 uses `LogSender`; BLE to the case comes next.

No network permission. The app works in airplane mode.

- Plan: [`PLAN.md`](PLAN.md). Spec: [`../.plans/trata-v1-spec.md`](../.plans/trata-v1-spec.md) §5.
- Benchmark: [`BENCHMARK.md`](BENCHMARK.md).

## Layout

| Path | What it is |
|---|---|
| `core/` | Pure Kotlin/JVM: `TrataAlert`, `AlertSender`/`LogSender`, extraction, urgency, read-back, the SOS flow, and the `TrataAlert → packet` mapper (uses `packet/kotlin` via `srcDir`). All tested on the laptop. |
| `phone/` | Android app: armed foreground service, mic + Silero VAD + IndicConformer (sherpa-onnx), offline TTS, location, the mirror/setup/bench screens. |
| `tools/` | `fetch_models.sh` (laptop, once) and `push_models.sh` (to the phone over adb). |

## Build

Requirements: JDK 17 and the Android SDK (platform 36, build-tools 36). `app/local.properties` must point at the SDK, for example `sdk.dir=/opt/homebrew/share/android-commandlinetools`.

```sh
cd app
./gradlew :core:test              # 120+ JVM tests: extraction (≥30 per language), flow, mapper vs packet vectors
./gradlew :phone:assembleDebug    # → phone/build/outputs/apk/debug/phone-debug.apk (arm64-v8a)
```

The first build downloads the sherpa-onnx AAR (52 MB) from the k2-fsa GitHub release and checks its SHA-256. This is build time only: the app never downloads anything.

## Install on the phone (CMF Phone 2 Pro)

1. Turn on USB debugging: Settings → About phone → tap the build number 7×, then Settings → System → Developer options → USB debugging. Plug in the phone and **accept the "Allow USB debugging" prompt**.
2. Fetch the models (laptop, once, ~280 MB, checksums verified), install the APK, then push the models:
   ```sh
   app/tools/fetch_models.sh
   adb install -r app/phone/build/outputs/apk/debug/phone-debug.apk
   app/tools/push_models.sh
   ```
   The app must be installed before the push, because `push_models.sh` writes into `/sdcard/Android/data/app.trata/files/`.
3. Check the offline TTS voices: Settings → System → Languages → Text-to-speech → Google → Install voice data → install **Hindi (India)** and **Tamil (India)**.
4. Open **Trata → Setup**:
   - pick the language
   - tap **Grant permissions** (microphone, location, notifications)
   - tap **Battery exemption** and choose *Allow*. Nothing OS otherwise kills the service.
   - tap **Arm Trata**. A "Trata armed" notification appears.

   Every check should show ✓. For "Last-known location", go near a window for a GPS fix (GPS works in airplane mode), or enter coordinates under step 4 of the Setup screen.
5. Optional: record the voice medical profile under step 3 of the Setup screen. The demo profile is "मुझे शुगर है, इंसुलिन लेता हूँ, ब्लड ग्रुप O पॉज़िटिव", which gives diabetic/insulin and O+.

## Use

- **SOS:** tap the big SOS button (Mirror tab), tap *SOS* in the notification, or press the power button 3× within 2 s (best effort, works with the screen off).
- The phone says "बोलिए, क्या हुआ?" / "சொல்லுங்க, என்ன ஆச்சு?". Speak. It sends the SOS immediately and reads back the fields: "तीन लोग, एक घायल, तीसरी मंज़िल, सही?".
- Then answer:
  - **haan / aamaa / yes** → `SOS_CONFIRMED`
  - **nahi / illai / no** → "फिर से बोलिए": speak again, and it sends a new SOS and reads back once more
  - **5 s of silence** → keeps what was sent
- **Golden clip (stage fallback):** on the Mirror tab, press volume-down 3× in 2 s. It runs `files/golden/<hi|ta>.wav` through the same pipeline. Create it from the Bench tab ("Use as golden clip" on H0/T0), or push your own 16-bit WAV:
  ```sh
  adb push hi.wav /sdcard/Android/data/app.trata/files/golden/hi.wav
  ```

## Logs and data (adb pull)

| File in `/sdcard/Android/data/app.trata/files/` | Content |
|---|---|
| `sent.log` | Every alert + packet hex (`LogSender`) |
| `latency.csv` | Per SOS: audio, ASR, extraction, **end of speech → read-back** |
| `bench.csv` | Bench tab results (word accuracy, fields, decode ms, gate) |
| `utterances/*.wav` + `.txt` | Every utterance and its transcript: feed the misspellings back into `core` tests |

Logcat: `adb logcat -s Trata/Send Trata/Service Trata/Mic Trata/Engines Trata/TTS`.

## Models

| File | Source | Size |
|---|---|---|
| `silero_vad.onnx` (v5) | k2-fsa/sherpa-onnx `asr-models` release | 2.3 MB |
| `hi/model.int8.onnx`, `hi/tokens.txt` | [`daxpatel235/sherpa-onnx-indicconformer-hi-ctc-int8`](https://huggingface.co/daxpatel235/sherpa-onnx-indicconformer-hi-ctc-int8) @ `a8ffc13` | 137.5 MB |
| `ta/model.int8.onnx`, `ta/tokens.txt` | [`csndhanasekar/sherpa-onnx-indicconformer-ta-int8`](https://huggingface.co/csndhanasekar/sherpa-onnx-indicconformer-ta-int8) @ `a41ba03` | 137.6 MB |

Both ASR models are community int8 CTC exports of AI4Bharat's MIT-licensed IndicConformer checkpoints (`ai4bharat/indicconformer_stt_{hi,ta}_hybrid_ctc_rnnt_large`). Their model cards describe the conversion: the CTC head only, restricted to the language's 256 tokens, with dynamic int8 quantisation. The official checkpoints are gated on Hugging Face and no official sherpa-onnx export exists. To use your own export, replace the files in `app/models/<lang>/`.

Only the setup language is loaded, once, when the service is armed.
