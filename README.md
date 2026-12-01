<div align="center">

<img src="server/logo.jpg" alt="Trata" width="120"/>

# Trata

### Voice-first, offline-capable disaster SOS for India

*If you can speak, Trata listens. If you cannot, Trata listens for you. When your phone dies, Trata keeps calling for help.*

![Python](https://img.shields.io/badge/Python-3.11-3776AB?logo=python&logoColor=white)
![FastAPI](https://img.shields.io/badge/FastAPI-0.110+-009688?logo=fastapi&logoColor=white)
![Kotlin](https://img.shields.io/badge/Kotlin-2.4-7F52FF?logo=kotlin&logoColor=white)
![Jetpack Compose](https://img.shields.io/badge/Jetpack_Compose-Material_3-4285F4?logo=jetpackcompose&logoColor=white)
![ESP32](https://img.shields.io/badge/ESP32-LoRa_433_MHz-E7352C?logo=espressif&logoColor=white)
![Whisper](https://img.shields.io/badge/faster--whisper-CTranslate2_int8-412991)
![SQLite](https://img.shields.io/badge/SQLite-WAL-003B57?logo=sqlite&logoColor=white)
![Docker](https://img.shields.io/badge/Docker_Compose-ready-2496ED?logo=docker&logoColor=white)
![AWS](https://img.shields.io/badge/AWS-EC2_%7C_S3_%7C_ECR_%7C_CloudWatch-FF9900?logo=amazonwebservices&logoColor=white)
![License](https://img.shields.io/badge/License-MIT-green)

</div>

---

## Contents

1. [Quick start (Docker Compose)](#1-quick-start-docker-compose)
2. [Environment variables and API keys](#2-environment-variables-and-api-keys)
3. [What Trata does](#3-what-trata-does)
4. [System architecture](#4-system-architecture)
5. [Technology stack](#5-technology-stack)
6. [AI and ML models](#6-ai-and-ml-models)
7. [External services](#7-external-services)
8. [Components in detail](#8-components-in-detail)
9. [LoRa hardware](#9-lora-hardware)
10. [Packet protocol v1](#10-packet-protocol-v1)
11. [HTTP API reference](#11-http-api-reference)
12. [Deployment](#12-deployment)
13. [Security and privacy](#13-security-and-privacy)
14. [Testing](#14-testing)
15. [Repository map](#15-repository-map)
16. [License](#16-license)

---

## 1. Quick start (Docker Compose)

**Requirements:** Docker Engine 24+ with Docker Compose v2.24+, 4 GB of free RAM, and about 3 GB of disk space.

```bash
git clone https://github.com/JoelGeorge2006/Trata.git
cd Trata
docker compose up --build
```

| What | Where |
|---|---|
| Responder dashboard | <http://localhost:8000> |
| Health check | <http://localhost:8000/healthz> (add `?deep=1` for database, storage and model status) |
| Dashboard user name | `responder` |
| Dashboard password | Printed in the logs on the first start: `docker compose logs server \| grep password` |

No configuration is necessary for the first start. To set your own password and the responder phone number, copy the template and edit it before you start:

```bash
cp .env.example .env      # edit RESPONDER_PASSWORD and RESPONDER_PHONE
docker compose up --build -d
```

> **First SOS:** the server loads the Whisper speech model in the background at start-up. The first start downloads it (about 480 MB) into the `whisper-cache` volume. Later starts use the cached model.

**Optional offline base station** (LoRa / SMS receiver with a simulated radio):

```bash
docker compose --profile offline up --build     # second dashboard on http://localhost:8001
```

**Stop and clean up**

```bash
docker compose down        # stop; data stays in the trata-data volume
docker compose down -v     # stop and delete all data and the model cache
```

---

## 2. Environment variables and API keys

> **No third-party API keys are required.** All speech models run locally. The enrichment services (weather, earthquakes, geocoding, translation, news) are keyless public endpoints.

All variables are optional for `docker compose up`. Set them in `.env` (template: [`.env.example`](.env.example)).

### Online server (`server/`)

| Variable | Default | Required | Description |
|---|---|:---:|---|
| `RESPONDER_USERNAME` | `responder` | No | Dashboard user name |
| `RESPONDER_PASSWORD` | *(generated)* | Recommended | Dashboard password, 8 or more characters. If it is empty, the server generates a random password at start and prints it once in the logs |
| `RESPONDER_PHONE` | *(empty)* | Recommended | E.164 number (for example `+910000000000`) that the phone app calls and texts when the internet path fails. Emergency numbers `112`, `100`, `101`, `102` and `108` are rejected. If it is empty, phones use the internet path only |
| `DEMO_LOGIN` | `0` | No | `1` shows and pre-fills the responder user name and password on the login page. Use only for public demonstrations |
| `WHISPER_MODEL` | `small` | No | `small` (about 480 MB, 4 GB RAM) or `large-v3-turbo` (better accuracy for Indic languages, about 6 GB RAM) |
| `S3_BUCKET` | *(empty)* | No | Store recordings in this private Amazon S3 bucket. If it is empty, recordings stay in the `trata-data` volume |
| `S3_PREFIX` | `audio/` | No | Object key prefix in the bucket |
| `AWS_REGION` | `ap-south-1` | With S3 | Bucket region. Credentials come from the IAM role or the standard AWS credential chain, never from `.env` |
| `DATABASE_PATH` | `/data/trata.db` | No | SQLite file (set by the image) |
| `AUDIO_DIR` | `/data/audio` | No | Local recording folder (set by the image) |
| `FORWARDED_ALLOW_IPS` | `127.0.0.1` | No | Proxies that Uvicorn trusts for `X-Forwarded-*` headers (`*` behind a reverse proxy) |
| `TRATA_PORT` | `8000` | No | Host port for the dashboard and API |

### Offline base station (`base/`, Compose profile `offline`)

| Variable | Default | Description |
|---|---|---|
| `TRATA_HOST` / `TRATA_HTTP_PORT` | `127.0.0.1` / `8000` | Dashboard bind address and port |
| `TRATA_SERIAL` | *(empty)* | Serial port of the LoRa base board, for example `/dev/ttyUSB0` |
| `TRATA_DB` | `base/trata.db` | SQLite file |
| `TRATA_MBTILES` | `base/tiles/bengaluru.mbtiles` | Offline map tiles |
| `TRATA_SPEECH` | `auto` | `auto`, `piper` or `none` (spoken alerts) |
| `TRATA_VOICES`, `TRATA_VOICE_EN`, `TRATA_VOICE_HI` | `base/voices`, Piper voice files | Offline text-to-speech voices |
| `TRATA_BASE_LAT` / `TRATA_BASE_LON` | `12.9784` / `77.6408` | Base location (map centre and distances) |
| `TRATA_SMS_PORT`, `TRATA_SMS_BAUD`, `TRATA_SMS_TOKEN` | *(empty)*, `115200`, *(empty)* | GSM modem for SMS reception, and the token for the SMS webhook |
| `TRATA_BASE_PORT` | `8001` | Host port in Docker Compose |
| `TRATA_DEV` | `0` | `1` enables the simulator controls |

---

## 3. What Trata does

| Situation | Trata behaviour |
|---|---|
| The victim says **"Trata bachao"** | The phone wakes on-device (no audio leaves the phone), plays a chime, records a 10-second message, calls the responder, and sends the SOS with location, medical profile and transcript |
| The victim says **"Trata bachao immediately"** (or *turant*) | The 10-second window is skipped. The phone calls the responder immediately and sends the SOS |
| The victim says **"Trata ruko"** / **"cancel"** during the window | The SOS is cancelled. Nothing is sent and no call is placed |
| Mobile data is available | `POST /api/sos` plus the WAV recording. The dashboard updates live over WebSocket |
| No data, but a mobile network | SMS summary with the spoken words, and a phone call. The same SOS ID uploads automatically when data returns |
| No network at all, or the phone is dead | The **LoRa case** sends the cached SOS and beacons its location over several kilometres to the base board |
| A responder acknowledges | The phone speaks the acknowledgement and ETA in the caller's language. The case flashes green and beeps |

**On the responder side**, every SOS is enriched automatically:

- **Speech:** Whisper detects the language, transcribes and translates the message to English.
- **Tone:** loudness, pitch variation and speech rate are classified as *panicked*, *distressed*, *weak* or *calm*.
- **Issue:** the crisis type (collapse, flood, fire, earthquake, landslide, medical, cyclone, stampede, assault) with reasons.
- **Severity score (0–100):** combines words, tone, injuries, medical flags, weather, news, GDACS alerts and nearby SOS reports.
- **Context:** street address, current weather and 48-hour forecast, recent earthquakes, disaster news and GDACS events near the caller.
- **Two-way messages:** text or voice notes to the caller, translated into the caller's language and spoken on the phone.

---

## 4. System architecture

```mermaid
flowchart LR
    subgraph Phone["📱 Android app"]
        W["Wake word<br/>Silero VAD + IndicConformer<br/>(on-device)"] --> R["10 s recording<br/>+ live transcript"]
        R --> X["Keyword extraction<br/>crisis · people · injured · floor"]
    end

    subgraph Cloud["☁️ Online backend (Docker)"]
        API["FastAPI<br/>REST + WebSocket"]
        DB[("SQLite WAL")]
        S3[("Audio<br/>local volume or Amazon S3")]
        AI["Whisper · tone · issue<br/>severity · context"]
        DASH["Responder dashboard"]
        API --- DB
        API --- S3
        API --> AI
        API <--> DASH
    end

    subgraph Offline["📡 Offline path"]
        CASE["ESP32 case<br/>BLE + LoRa"]
        BB["ESP32 base board"]
        BASE["Base station<br/>FastAPI + Piper TTS + offline map"]
    end

    X -- "HTTPS (data)" --> API
    X -- "SMS + call (no data)" --> RESP["👤 Responder phone"]
    X -- "BLE" --> CASE
    CASE -- "LoRa 433 MHz<br/>16-byte packet" --> BB
    BB -- "ACK" --> CASE
    BB -- "USB serial" --> BASE
```

### SOS lifecycle (online path)

```mermaid
sequenceDiagram
    autonumber
    participant V as Victim
    participant P as Phone app
    participant S as Server
    participant D as Dashboard
    V->>P: "Trata bachao"
    P->>P: Wake on-device, chime, record 10 s
    P->>V: Calls responder (call first)
    P->>S: POST /api/sos (JSON)
    S-->>D: WebSocket sos.created
    P->>S: POST /api/sos/{id}/audio (WAV)
    S->>S: Whisper + tone + issue + context + severity
    S-->>D: WebSocket sos.updated (translation, map, score)
    D->>S: POST /api/sos/{id}/ack (ETA)
    P->>S: GET /api/sos/{id}/status (poll)
    P->>V: Speaks "Rescue team coming, ETA 15 min"
```

---

## 5. Technology stack

| Layer | Technologies |
|---|---|
| **Android app** (`app/`) | Kotlin 2.4, Android Gradle Plugin 9.1, Jetpack Compose (Material 3), Kotlin Coroutines, kotlinx-serialization, AndroidX DataStore, sherpa-onnx 2.0.3 (arm64-v8a), Android `TextToSpeech`, `TelecomManager`, `SmsManager`, foreground service, BLE GATT client. `compileSdk 36`, `minSdk 26`, JDK 17 |
| **Online backend** (`server/`) | Python 3.11, FastAPI, Uvicorn, WebSockets, SQLite (WAL mode), PBKDF2-SHA256 password hashing (200,000 rounds), faster-whisper (CTranslate2), NumPy, httpx, boto3 (optional S3) |
| **Responder dashboard** | HTML, CSS and JavaScript without a framework, Leaflet maps, WebSocket live updates, MediaRecorder voice notes |
| **Offline base station** (`base/`, `sim/`) | Python 3.11, FastAPI, SQLite, pyserial, Piper TTS (ONNX), PMTiles / MBTiles offline maps with protomaps-leaflet, `pty` radio and GSM simulator |
| **Firmware** (`firmware/`) | C++ (Arduino framework) on ESP32-WROOM-32, PlatformIO, RadioLib 7.1.2 (SX1278), NimBLE-Arduino 2.2.3, I2S microphone, deep sleep |
| **Wire protocol** (`packet/`) | 16-byte binary packet v1 (big-endian, CRC-8/SMBUS) in Python, C99 and Kotlin, with shared test vectors |
| **Containers** | Docker multi-stage `Dockerfile` (`server` and `base` targets), Docker Compose |
| **Cloud** | AWS: EC2, EBS, S3, ECR, IAM, CloudWatch Logs, Systems Manager. Also Amazon Lightsail, Hugging Face Spaces and Cloudflare Tunnel configurations |
| **CI** | GitHub Actions (`packet.yml`, `base.yml`) |

---

## 6. AI and ML models

| Where | Task | Model | Size | Runtime |
|---|---|---|---|---|
| Phone | Voice activity detection | **Silero VAD v5** (`silero_vad.onnx`) | 2.3 MB | sherpa-onnx, on-device |
| Phone | Hindi speech recognition (wake word, commands, live transcript) | **AI4Bharat IndicConformer** CTC, int8 (`sherpa-onnx-indicconformer-hi-ctc-int8`) | 137.5 MB | sherpa-onnx, on-device, offline |
| Phone | Tamil speech recognition (optional) | **IndicConformer Tamil**, int8 | ~130 MB | sherpa-onnx, on-device |
| Phone | Spoken read-back and messages | Android offline TTS (`hi-IN`, `ta-IN`) | system | Android `TextToSpeech` |
| Phone | Field extraction (crisis, headcount, injured, floor, urgency) | Rule-based Hindi/English keyword extractor | – | Kotlin, on-device |
| Server | Language detection, transcription, translation to English | **OpenAI Whisper `small`** via faster-whisper (optionally **`large-v3-turbo`**) | 480 MB (int8) | CTranslate2, CPU, int8 |
| Server | Caller tone | Signal features: RMS loudness, pitch variation (autocorrelation), words per second | – | NumPy |
| Server | Crisis classification | Weighted keyword classifier plus weather and earthquake context | – | Python |
| Server | Severity score 0–100 | Transparent additive scoring with reasons | – | Python |
| Base station | Offline spoken alerts | **Piper** `en_US-lessac-medium`, `hi_IN-priyamvada-medium` | 63 MB each | ONNX Runtime |
| Case firmware | Knock detection (signs of life) | Energy and onset detector on 16 kHz I2S audio | – | ESP32 |

The models are not stored in Git. They download through `app/tools/fetch_models.sh`, `base/voices/fetch_voices.sh`, or automatically on the first server start (Whisper).

---

## 7. External services

All services are keyless and optional. If a service is unreachable, the server returns a safe fallback value and the SOS flow continues.

| Service | Purpose | Fallback |
|---|---|---|
| Open-Meteo | Current weather and 48-hour rain and wind forecast | "Weather unavailable" |
| USGS FDSN | Earthquakes of magnitude 3.0 or more within 500 km | Empty list |
| GDACS | Active global disaster alerts near the caller | Empty list |
| OpenStreetMap Nominatim | Reverse geocoding to a street address | Coordinates only |
| Google News RSS | Recent disaster news for the place | Empty list |
| Google Translate (`gtx`) | Fast text translation | Local Whisper translation |
| Amazon S3 *(optional)* | Private, encrypted recording storage | Local volume |

---

## 8. Components in detail

<details open>
<summary><b>📱 Android app (<code>app/</code>)</b></summary>

- **Modules:** `core` (pure Kotlin, unit-tested on the JVM: activation state machine, command matching, SOS flow, outbox, extraction, API models) and `phone` (Compose UI, foreground service, microphone, ASR engines, BLE, telephony).
- **Always-listening wake word:** 3-second segments pass through Silero VAD and then IndicConformer. "Trata"-like words and "bachao" are matched with tolerant spelling rules. Audio is never uploaded for wake-word detection.
- **Voice commands:** `WAKE` ("Trata bachao"), `WAKE_NOW` ("… immediately" or "turant": no recording window), `CANCEL` ("ruko", "roko", "stop", "cancel").
- **Delivery order:** call the responder first, then upload (5-second timeout), then SMS fallback. An outbox retries the upload with the same SOS ID.
- **Live updates:** location and battery updates, "I am safe", rescue acknowledgement and ETA, and responder messages spoken in the caller's language.
- **Medical profile:** blood group and medical flags (insulin dependence, cannot walk, severe allergy, and others) are attached to every SOS.

</details>

<details open>
<summary><b>☁️ Online backend and dashboard (<code>server/</code>)</b></summary>

- **FastAPI** application (`trata_server.py`) with SQLite in WAL mode. Tables: `users`, `tokens`, `profiles`, `sos`, `updates`, `extra` (audio reference and analysis), `messages`.
- **Idempotent SOS creation:** the phone generates the UUID, so retries return `200` instead of creating duplicates.
- **Background analysis** (`analysis.py`) in worker threads: Whisper, tone, issue, context, severity and disaster assessment, pushed to dashboards over `/ws`.
- **Storage abstraction** (`storage.py`): the local filesystem, or Amazon S3 when `S3_BUCKET` is set. Objects are private and use server-side encryption (SSE-S3). Analysis uses a temporary local copy that is always deleted.
- **Dashboard** (`responder.html`): live queue sorted by urgency, map, exact words and English translation, tone, severity with reasons, timeline, recording playback, acknowledgement with ETA, close, and voice or text replies.

</details>

<details>
<summary><b>📡 Offline base station (<code>base/</code>, <code>sim/</code>)</b></summary>

- Reads base-board lines over USB serial, decodes 16-byte packets, deduplicates by `(device_id, seq)`, and tracks location age.
- Offline map from MBTiles / PMTiles, alert queue, spoken alerts in English and Hindi with Piper, and rescue acknowledgements sent back over LoRa.
- SMS reception from a GSM modem or a webhook (`/api/sms/inbound`).
- `sim/` provides a virtual serial port with scripted scenarios (`python -m sim demo30`) for development without hardware.

</details>

<details>
<summary><b>🔧 Firmware (<code>firmware/</code>)</b></summary>

- PlatformIO environments: `case`, `base` and `native` (host unit tests).
- **Case:** BLE GATT server (service `54524154-4100-4000-8000-000000000000`), LoRa transmission with acknowledgement window, retries, tiered beacons, button gestures, knock detection, LEDs and buzzer, deep sleep.
- **Base board:** LoRa receiver, automatic `RECEIVED` acknowledgement within the case's 600 ms receive window, queued `RESCUE_ACK`, and a USB serial line protocol at 115200 8N1.
- `gateway/trata_gateway.py` decodes base-board output into readable alerts.

</details>

---

## 9. LoRa hardware

```mermaid
flowchart LR
    BAT["3.7 V LiPo<br/>+ TP4056 + 3.3 V LDO"] --> ESP["ESP32-WROOM-32"]
    ESP -- "SPI: SCK 18 · MISO 19 · MOSI 23<br/>NSS 5 · RST 14 · DIO0 4" --> LORA["LoRa-02 SX1278<br/>433 MHz"]
    ESP -- "I2C: SDA 21 · SCL 22" --> I2C["MPU6050 0x68<br/>BMP280 0x76<br/>SSD1306 0x3C"]
    ESP -- "I2S: SCK 16 · WS 17 · SD 34" --> MIC["INMP441 mic"]
    ESP -- "GPIO 25 / 26 / 27" --> LED["Yellow / green / red LEDs"]
    ESP -- "GPIO 33 → NPN" --> BUZ["5 V buzzer"]
    BTN["BOOT button GPIO 0"] --> ESP
```

| Radio parameter | Value |
|---|---|
| Module | Ai-Thinker LoRa-02 (Semtech SX1278) |
| Frequency | 433.0 MHz |
| Modulation | LoRa, spreading factor 9, bandwidth 125 kHz, coding rate 4/5 |
| Sync word, preamble | `0x12` (private), 8 symbols |
| Transmit power | 14 dBm |
| Acknowledgement window | 600 ms after each transmission; the base replies after 40 ms |
| Retries | +2, +4, +8, +16 s (±500 ms jitter), then beacon mode |
| Beacon tiers | Every 5 s for 1 min, then every 30 s up to 10 min, then every 2 min |

| Case control | Action |
|---|---|
| Short press | Voice SOS or beacon |
| Long press (2 s or more) | Phone-dead mode: beacon without the phone |
| Very long press (8 s or more) | Stand down |

| Indicator | Meaning |
|---|---|
| 🟡 Yellow | Sending or waiting |
| 🟢 Green | Solid for 3 s: received. Double flash: rescue acknowledgement |
| 🔴 Red | 2 Hz: retrying. 1 Hz: phone-dead beacon |

The complete bill of materials, pin-by-pin wiring, power budget and bring-up checklist are in [`firmware/HARDWARE_PLAN.md`](firmware/HARDWARE_PLAN.md) and [`firmware/WIRING.md`](firmware/WIRING.md).

---

## 10. Packet protocol v1

A fixed **16-byte** big-endian frame protected by **CRC-8/SMBUS**. Implementations in Python, C99 and Kotlin share one set of test vectors ([`packet/vectors/v1.json`](packet/vectors/v1.json)).

| Byte | Bits | Field | Notes |
|---|---|---|---|
| 0 | 7–4 | `version` | `1` |
| 0 | 3–0 | `type` | 1 SOS · 2 BEACON · 3 ACK · 4 PROFILE · 5 SOS_CONFIRMED · 6 CANCEL |
| 1–2 | 16 | `device_id` | Low 16 bits of the case's MAC address |
| 3 | 8 | `seq` | Wraps from 255 to 0 |
| 4–7 | 32 | `lat` | Degrees × 10⁷. `0x7FFFFFFF` = no fix |
| 8–11 | 32 | `lon` | Degrees × 10⁷ |
| 12 | 7–4 | `crisis` | Collapse, flood, fire, earthquake, landslide, trapped, medical, cyclone, stampede |
| 12 | 3–2 | `urgency` | 0 unknown, 1 low, 2 high, 3 critical |
| 12 | 1 | `phone_alive` | Live phone heartbeat |
| 12 | 0 | `signs_of_life` | Knock pattern detected |
| 13 | 7–4 / 3–0 | `headcount` / `injured` | 0–14, `0xF` = unknown |
| 14 | 7–3 | `floor` | −15 to +15, −16 = unknown |
| 14 | 2–0 | medical flags | Insulin, cannot walk, severe allergy |
| 15 | 8 | `crc8` | CRC-8/SMBUS over bytes 0–14 |

Full specification: [`packet/README.md`](packet/README.md) and [`.plans/trata-v1-spec.md`](.plans/trata-v1-spec.md).

---

## 11. HTTP API reference

| Method | Path | Auth | Purpose |
|---|---|---|---|
| `POST` | `/api/auth/register` | – | Register a caller and get a bearer token |
| `POST` | `/api/auth/login` · `/api/auth/logout` | – / Bearer | Caller session |
| `GET` · `PUT` | `/api/me` · `/api/me/profile` | Bearer | Caller and medical profile |
| `POST` | `/api/sos` | Bearer | Create an SOS (idempotent by UUID) |
| `POST` | `/api/sos/{id}/updates` | Bearer | Location, battery, "I am safe" |
| `POST` | `/api/sos/{id}/audio` | Bearer | Upload the 10-second WAV (up to 3 MB) |
| `GET` | `/api/sos/{id}/status` | Bearer | Acknowledgement, ETA and responder messages |
| `POST` | `/api/responder/login` · `/logout` | – / cookie | Responder session (HttpOnly, SameSite=Strict cookie) |
| `GET` | `/api/sos` | Responder | Live queue |
| `GET` | `/api/sos/{id}/audio` | Responder | Stream the recording (local or S3) |
| `POST` | `/api/sos/{id}/ack` · `/close` | Responder | Acknowledge with ETA, or close |
| `POST` | `/api/sos/{id}/messages` | Responder | Text or voice reply to the caller |
| `GET` | `/api/sos/{id}/messages/{mid}/audio` | Responder or owner | Voice reply audio |
| `WS` | `/ws` | Responder | `sos.created` and `sos.updated` events |
| `GET` | `/healthz` | – | Liveness; `?deep=1` adds `db_ok`, `s3_ok`, `whisper_loaded` |

Phone API contract: [`app/API.md`](app/API.md).

---

## 12. Deployment

| Target | Files | Summary |
|---|---|---|
| **Docker Compose** (any host) | [`docker-compose.yml`](docker-compose.yml) | `docker compose up --build` |
| **AWS** (EC2 + EBS + S3 + ECR + CloudWatch) | [`deploy/aws/`](deploy/aws/README.md) | One EC2 instance, SQLite on an encrypted EBS volume, recordings in a private S3 bucket, least-privilege IAM role, Caddy for HTTPS, build and roll-out through ECR and Systems Manager, rollback by image tag |
| **Amazon Lightsail** | [`deploy/lightsail/`](deploy/lightsail/docker-compose.yml) | Single instance with local storage and Caddy for HTTPS |
| **Hugging Face Spaces** | [`deploy/hf-space/`](deploy/hf-space/) | Docker Space with the Whisper model built into the image |
| **Vercel** (front door) | [`deploy/vercel/`](deploy/vercel/README.md) | Vercel serves the public URL and proxies the dashboard and API to the backend container. The dashboard falls back to 8-second polling because Vercel rewrites do not carry WebSockets |
| **Local host + Cloudflare Tunnel** | – | `docker compose up -d` then `cloudflared tunnel --url http://localhost:8000` for a public HTTPS address |

### AWS architecture

```mermaid
flowchart LR
    U["Phones and responders"] -- HTTPS --> C["Caddy (TLS)"]
    subgraph EC2["Amazon EC2 (t3.medium)"]
        C --> T["trata-server container"]
        T --> E[("EBS gp3, encrypted<br/>SQLite + model cache")]
    end
    T -- "IAM role" --> S3[("Amazon S3<br/>private, SSE")]
    T -- "awslogs" --> CW["CloudWatch Logs"]
    ECR["Amazon ECR"] -- "image" --> T
    SSM["Systems Manager"] -. "deploy / rollback" .-> EC2
```

**Why a single instance with EBS:** the server uses SQLite (WAL), in-memory responder sessions and WebSockets in one process. A local block device keeps WAL reliable. Fargate storage is ephemeral, and SQLite over a network file system is not reliable. Recordings, which are the bulk of the data, go to S3. To scale out later, replace the SQLite access layer with Amazon RDS for PostgreSQL.

> **HTTPS is required in production.** Browsers allow microphone access for dashboard voice replies only on secure origins, and the session cookie becomes `Secure` behind HTTPS.

---

## 13. Security and privacy

- **Wake-word privacy:** wake-word and command detection run entirely on the phone. Audio is uploaded only after an SOS starts.
- **Passwords:** caller passwords are hashed with PBKDF2-SHA256 (200,000 rounds). Bearer tokens are stored as SHA-256 hashes.
- **Responder session:** random token in an `HttpOnly`, `SameSite=Strict` cookie (`Secure` behind HTTPS), valid for 12 hours.
- **Rate limiting** on login endpoints (lock-out after repeated failures).
- **Access control:** recordings are served only to logged-in responders, or to the caller who owns the SOS. S3 objects are never public.
- **Safety guard:** the server refuses emergency numbers (`112`, `100`, `101`, `102`, `108`) as `RESPONDER_PHONE`, so tests can never call real emergency services.
- **Secrets:** `.env` files, databases and recordings are excluded by `.gitignore` and `.dockerignore`. AWS access uses IAM roles; there are no keys in code or configuration.

---

## 14. Testing

| Suite | Command | Covers |
|---|---|---|
| API smoke test (any running server) | `RESPONDER_PASSWORD=… python server/smoke_test.py http://localhost:8000 --whisper` | Health, dashboard, login, register, SOS, upload, playback, access control, Whisper |
| Browser end-to-end | `python server/e2e_test.py --wav sample.wav` | Full dashboard flow with Playwright |
| Android core | `cd app && ./gradlew :core:test` | Activation, commands, SOS flow, outbox, extraction |
| Packet vectors | `make -C packet test` | Python, C and Kotlin against shared vectors |
| Base station and simulator | `pytest` | Decoding, deduplication, ACK queue, SMS |
| Firmware (host) | `cd firmware && pio test -e native` | Case state machine, button, beacons, knock detector |

---

## 15. Repository map

```text
Trata/
├── docker-compose.yml        # docker compose up → server (+ optional offline base)
├── Dockerfile                # multi-stage: server, base
├── .env.example              # all environment variables
├── server/                   # FastAPI backend, analysis, storage, dashboard, tests
├── app/                      # Android app (core + phone modules)
├── base/                     # offline LoRa / SMS base station
├── sim/                      # virtual radio and GSM simulator
├── packet/                   # 16-byte protocol: Python, C, Kotlin + vectors
├── firmware/                 # ESP32 case and base-board firmware, wiring, hardware plan
├── gateway/                  # serial gateway decoder
├── deploy/
│   ├── aws/                  # EC2 + S3 + ECR + CloudWatch + IAM
│   ├── lightsail/            # Amazon Lightsail
│   └── hf-space/             # Hugging Face Docker Space
├── .plans/                   # system specification and design notes
└── RUN.md                    # device setup and demonstration script
```

---

## 16. License

[MIT](LICENSE). See [`CONTRIBUTING.md`](CONTRIBUTING.md) and [`CODE_OF_CONDUCT.md`](CODE_OF_CONDUCT.md).
