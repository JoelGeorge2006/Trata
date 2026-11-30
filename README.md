# Trata — Voice-First Disaster SOS System

Trata is a voice-first disaster SOS platform for India:

> *"If you can speak, Trata listens. If you can't, Trata listens for you. When your phone dies, Trata keeps calling for help."*

The repository contains both the **Online MVP** (`app/` + `server/`) and the **Offline LoRa / BLE Architecture** (`packet/` + `base/` + `sim/` + hardware/firmware specs in `.plans/`).

---

## Architecture

### Online MVP (`app/` + `server/`)
```text
[Victim Voice: "Trata bachao"]
        │
        ▼ (On-device Silero VAD + IndicConformer ASR — no audio sent for wake)
[Android App (app/)]
   ├── Data available ──▶ POST /api/sos + 10s WAV ──▶ [FastAPI Server (server/)]
   │                                                       ├── faster-whisper (transcribe / offline translate)
   │                                                       ├── Tone + issue classifier (numpy + keywords)
   │                                                       ├── Open-Meteo + USGS Quakes + OSM Nominatim
   │                                                       └── WebSocket (/ws) ──▶ Responder Dashboard
   └── No data / offline ─▶ SMS summary + TelecomManager call to RESPONDER_PHONE
                            (auto-uploads same UUID to server/ when data returns)
```

### Offline LoRa / BLE Path (`packet/` + `base/` + `sim/`)
```text
[Phone] ──BLE GATT──▶ [ESP32 Case] ──16-byte LoRa v1──▶ [Base Board] ──USB Serial──▶ [base/ + Piper TTS]
```

---

## Tech Stack

| Layer | Technologies & Versions |
|---|---|
| **Android App (`app/`)** | Kotlin `2.4.21`, AGP `9.1.0`, Jetpack Compose (BOM `2026.06.01`, Material 3), Coroutines `1.11.0`, `kotlinx-serialization-json` `1.13.0`, AndroidX DataStore `1.3.0`, `sherpa-onnx` `2.0.3` (`arm64-v8a`), Android `TextToSpeech`, `TelecomManager` / `SmsManager`, `compileSdk 36`, `minSdk 26`, JDK 17 |
| **Online Backend (`server/`)** | Python `3.11+`, FastAPI (`>=0.110`), Uvicorn (`>=0.29`), SQLite (`WAL` mode), PBKDF2-SHA256 (`200,000` rounds), WebSockets, `faster-whisper` (`>=1.0`, `ctranslate2`), `numpy` (`>=1.26`), `httpx` (`>=0.27`), Vanilla HTML/CSS/JS + Leaflet dashboard |
| **Offline Base & Sim (`base/`, `sim/`)** | Python `3.11+`, FastAPI, SQLite, `pyserial`, `piper-tts` (`>=1.3`), Protomaps `PMTiles`/`MBTiles` + `protomaps-leaflet`, Python `pty` simulator |
| **Wire Protocol (`packet/`)** | 16-byte binary packet v1 (big-endian, CRC-8/SMBUS) implemented in Python `3.9+`, C (`C99`), and Kotlin with shared vectors (`packet/vectors/v1.json`) |
| **Containers & CI** | Docker (`Dockerfile`, `docker-compose.yml`), GitHub Actions (`.github/workflows/packet.yml`, `.github/workflows/base.yml`) |

---

## AI / ML Models & Voices

| Component | Model / Voice | Source | Size & Runtime |
|---|---|---|---|
| **Phone VAD** | `silero_vad.onnx` (Silero VAD v5) | `k2-fsa/sherpa-onnx` release | ~2.3 MB, on-device via `sherpa-onnx` |
| **Phone Hindi ASR** | `sherpa-onnx-indicconformer-hi-ctc-int8` (`a8ffc13`) | HuggingFace `daxpatel235` (AI4Bharat IndicConformer CTC int8) | ~137.5 MB, on-device offline CTC |
| **Phone Tamil ASR** *(Phase 2)* | `sherpa-onnx-indicconformer-ta-int8` (`a41ba03`) | HuggingFace `csndhanasekar` | On-device offline CTC |
| **Phone TTS** | Android offline `hi-IN` / `ta-IN` voice | Google Speech Services (Android) | On-device via `TextToSpeech` |
| **Server ASR & Offline Translation** | `faster-whisper` `small` (or `large-v3-turbo` if cached locally) | `SYSTRAN/faster-whisper` (HuggingFace) | ~480 MB (`small` int8), CPU `int8` |
| **Base Station Offline TTS (`base/`)** | Piper `en_US-lessac-medium.onnx` & `hi_IN-priyamvada-medium.onnx` | `rhasspy/piper` (`piper.download_voices`) | ~63 MB each, local ONNX |

Models are gitignored and fetched via scripts (`app/tools/fetch_models.sh`, `base/voices/fetch_voices.sh`, or auto-cached on first Whisper run).

---

## API Keys & External Services

**No external API keys are required.**

| Service | Usage | Auth / Key | Offline Fallback |
|---|---|---|---|
| **Open-Meteo** (`api.open-meteo.com`) | Current weather + 48 h rain/wind forecast (`server/analysis.py`) | Keyless | Returns `weather unavailable` |
| **USGS FDSN** (`earthquake.usgs.gov`) | Recent M3.0+ earthquakes within 500 km (`server/analysis.py`) | Keyless | Returns empty quake list |
| **OSM Nominatim** (`nominatim.openstreetmap.org`) | Reverse-geocoded street address (`server/analysis.py`) | Keyless (`User-Agent` header) | Coordinates shown directly |
| **Google Translate `gtx`** (`translate.googleapis.com`) | Text translation to English (`server/analysis.py`) | Keyless | Falls back to local Whisper `task="translate"` |

All secrets are **local credentials** in `server/.env` (never committed):
- `RESPONDER_USERNAME` / `RESPONDER_PASSWORD` (min 8 chars, must not be `change-me`)
- `RESPONDER_PHONE` (E.164 team test number; emergency numbers `112/100/101/102/108` are rejected)

---

## Quickstart

### 1. Environment Setup
```sh
cp server/.env.example server/.env
# Edit server/.env and set a strong RESPONDER_PASSWORD and your team RESPONDER_PHONE
```

See [`.env.example`](.env.example), [`server/.env.example`](server/.env.example), and [`base/.env.example`](base/.env.example) for all available variables.

### 2. Run the Online Server (`server/`)

**Option A — Docker Compose (recommended):**
```sh
docker compose up --build
```
Dashboard: <http://localhost:8000> (SQLite DB and WAV audio persist in the `trata-data` Docker volume; Whisper models cache in `whisper-cache`).

**Option B — Local Python venv:**
```sh
python3 -m venv server/.venv
server/.venv/bin/pip install -r server/requirements.txt
server/.venv/bin/python -m uvicorn server.trata_server:app --host 0.0.0.0 --port 8000
```

### 3. Build & Install the Android App (`app/`)
Requires JDK 17, Android SDK (platform 36), and `app/local.properties` (`sdk.dir=...`).
```sh
app/tools/fetch_models.sh hi
cd app && ./gradlew :phone:assembleDebug && cd ..
adb install -r app/phone/build/outputs/apk/debug/phone-debug.apk
app/tools/push_models.sh
adb reverse tcp:8000 tcp:8000
```
Full device permission & demo steps are in [`RUN.md`](RUN.md) and [`app/README.md`](app/README.md).

### 4. Run the Offline Base Station + Simulator (`base/` + `sim/`)
```sh
python3 -m venv .venv
.venv/bin/pip install -e packet/python -r base/requirements-dev.txt
base/tiles/fetch_tiles.sh
base/voices/fetch_voices.sh
.venv/bin/python -m base --port "$(.venv/bin/python -m sim demo30)" --open
```
Or via Docker:
```sh
docker compose --profile offline up --build base   # exposes dashboard on http://localhost:8001
```

---

## Deploying to AWS

One EC2 instance with Docker, SQLite on a persistent EBS volume, audio in a private S3 bucket, and logs in CloudWatch.
Copy-paste steps, IAM policy, health checks and rollback: [deploy/aws/README.md](deploy/aws/README.md).
API smoke test against any running server: `RESPONDER_PASSWORD=... python server/smoke_test.py <url> [--whisper]`.

## Tests

```sh
# Android core unit tests (JVM)
cd app && ./gradlew :core:test

# Cross-language 16-byte packet vectors (Python, C, Kotlin)
make -C packet test

# Base station + simulator tests
.venv/bin/pytest

# Browser E2E test for server/ (requires Playwright + Google Chrome + a sample 16kHz WAV)
server/.venv/bin/pip install -r server/requirements-dev.txt
server/.venv/bin/python server/e2e_test.py --wav /path/to/16khz-mono.wav
```

---

## Repository Map

| Path | Description | Docs |
|---|---|---|
| `app/` | Android app (`core` pure Kotlin + `phone` Compose/Service/ASR) | [`app/README.md`](app/README.md), [`app/API.md`](app/API.md), [`app/PLAN.md`](app/PLAN.md) |
| `server/` | Online FastAPI backend, Whisper analysis, responder dashboard | [`server/README.md`](server/README.md) |
| `base/` | Offline LoRa/serial + SMS base station & Piper speech | [`base/README.md`](base/README.md) |
| `sim/` | Virtual serial (`pty`) LoRa & GSM modem simulator | [`base/README.md`](base/README.md) |
| `packet/` | Locked 16-byte packet v1 in Python, C, and Kotlin + vectors | [`packet/README.md`](packet/README.md) |
| `.plans/` | System specs, handoffs, voice recording script, reviews | [`.plans/trata-v1-spec.md`](.plans/trata-v1-spec.md), [`RUN.md`](RUN.md) |
