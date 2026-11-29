# Trata phone app (online-first)

The victim says **"Trata bachao"**, or taps SOS. A 10 s countdown starts, which can be cancelled with **"Trata ruko"**, the Cancel button, or nothing at all. A power press skips the countdown. Then:

1. The phone asks "बोलिए, क्या हुआ?" and records.
2. It recognises the Hindi on the phone and extracts the fields.
3. It **uploads the SOS (≤ 5 s)**, falls back to **SMS** if there's no reply, and **calls the responder**.
4. After the call, it speaks the status updates in Hindi.

Speech recognition runs on the phone. No audio leaves the phone, and no cloud AI is used.

| | |
|---|---|
| Plan | [`PLAN.md`](PLAN.md) and [`../.plans/phone-app-online-spec.md`](../.plans/phone-app-online-spec.md) |
| Server contract | [`API.md`](API.md): a draft for base-station review |
| Benchmark | [`BENCHMARK.md`](BENCHMARK.md) |
| Phase 2 | Airplane mode / BLE / LoRa. The offline v1 code (PR #5) is still here and dormant |

## Layout

| Path | What it is |
|---|---|
| `core/` | Pure Kotlin, tested on the JVM: Hindi extraction, urgency, the online SOS flow, the activation state machine (spec §2), the SMS format, the API models. Also v1: read-back, BLE STATUS, the packet mapper. |
| `phone/` | Android app. Armed foreground service with wake listener, countdown, mic + VAD + IndicConformer, upload / SMS / call, and an outbox that retries and polls status. Screens: Login, Home, Setup, Countdown, Bench (debug). |
| `tools/` | `fetch_models.sh` and `push_models.sh` (models), and `mock_server.py` (a mock of API.md for testing without `base/`) |

## Build

Requirements: JDK 17 and the Android SDK (platform 36). `app/local.properties` contains `sdk.dir=…`.

```sh
cd app
./gradlew :core:test              # JVM tests
./gradlew :phone:assembleDebug    # phone/build/outputs/apk/debug/phone-debug.apk (arm64-v8a)
```

The debug build allows plain `http://` so it can reach a laptop on the same Wi-Fi. Release builds are HTTPS-only (the tunnel).

## Install on the phone (CMF Phone 2 Pro)

1. **USB debugging:** Developer options → USB debugging. Plug in the phone and **accept the prompt** on it.
2. **Install and load the model:**
   ```sh
   app/tools/fetch_models.sh hi
   adb install -r app/phone/build/outputs/apk/debug/phone-debug.apk
   app/tools/push_models.sh
   ```
   `fetch_models.sh` downloads ~140 MB once, with checksums verified. The app must be installed before `push_models.sh`.
3. **Hindi TTS voice:** Settings → Text-to-speech → Google → Install voice data → **Hindi (India)**.
4. **Start a server.** Either the real one in `base/` (`docker compose up`, once base-station ships it) or the mock:
   ```sh
   python3 app/tools/mock_server.py --port 8000 --responder +91XXXXXXXXXX   # a TEAM phone, never 112/100/101/102/108
   ```
   - Phone on the same Wi-Fi: server URL `http://<laptop-ip>:8000`.
   - Phone on mobile data: put a tunnel in front of the server (`cloudflared tunnel --url http://localhost:8000`) and use its `https://…trycloudflare.com` URL.
5. **In the app:**
   - Create an account (server URL, phone, password).
   - Go to **Setup**: tap **Grant permissions** (mic, location, call, SMS, notifications), **Battery exemption**, and **Full-screen permission** (Android 14).
   - Tap **Arm Trata**.

   Every check should show ✓, and "Responder number" should show the team phone.

## Test (online spec §9, app side)

| Step | Do this | Expect |
|---|---|---|
| 2 | Home → SOS, let the countdown run, say nothing | The mock prints `NEW SOS … transcript=None`; the team phone rings |
| 3 | Setup → **Test microphone**, say the demo sentence | `collapse, 3 people, 1 injured, floor 3` |
| 3 | Home → SOS, then say "बचाओ! बिल्डिंग गिर गई, हम तीन लोग हैं, माँ घायल है, तीसरी मंज़िल" | The mock shows `collapse 3/1/3`, `urgency critical` if the profile has diabetic/insulin |
| 4 | Stop the mock server, then trigger an SOS | An SMS arrives on the team phone (`TRATA SOS … CRIT collapse P3 I1 F3 …`), then the call; restart the server and the SOS uploads by itself |
| 5 | Screen off and locked: say "Trata bachao" → "Trata ruko" | The countdown appears, then cancels; nothing is sent |
| 5 | Locked: "Trata bachao", then press power | The SOS starts at once |
| 6 | After the call: `curl -X POST localhost:8000/mock/ack/<first 6 chars> -d '{"eta_min":15,"instruction":1}'` | The phone says "…मदद आ रही है…, 15 मिनट में, …" |
| 6 | Home → **I am safe** | The mock prints `USER REPORTS SAFE` |

**Spike 1 (wake phrase):** leave the phone armed for 30 min next to speech or TV, then read the counters on the Setup tab (wake count = false triggers). Then try 20 "Trata bachao" and count the misses. Every matched text is logged in `wake.log`.

## Files on the phone (`/sdcard/Android/data/app.trata/files/`)

| File | Content |
|---|---|
| `wake.log` | Every wake/cancel match with its recognised text |
| `utterances/*.wav, .txt` | Every SOS recording and its transcript (local only, never uploaded) |
| `bench.csv` | Bench tab results |

SOS records are app-private JSON (`files/sos/`). The outbox retries them until they upload.

## Models

| File | Source | Size |
|---|---|---|
| `silero_vad.onnx` (v5) | k2-fsa/sherpa-onnx release | 2.3 MB |
| `hi/model.int8.onnx`, `hi/tokens.txt` | [`daxpatel235/sherpa-onnx-indicconformer-hi-ctc-int8`](https://huggingface.co/daxpatel235/sherpa-onnx-indicconformer-hi-ctc-int8) @ `a8ffc13`: a community int8 CTC export of AI4Bharat's MIT IndicConformer Hindi | 137.5 MB |

**API keys:** none. The only optional external secret is the Cloudflare tunnel token, which is server side.
