# Trata online backend (`server/`)

Implements [`app/API.md`](../app/API.md) v1: FastAPI + SQLite (`WAL`), responder dashboard (`responder.html` + `dash.css`), WebSocket live push (`/ws`), and background speech/tone/weather/earthquake enrichment (`analysis.py`).

**No external API keys are required.**

---

## Setup & Run

### Option 1 — Local Python (`3.11+`)
```sh
python3 -m venv server/.venv
server/.venv/bin/pip install -r server/requirements.txt
cp server/.env.example server/.env        # set RESPONDER_PASSWORD (8+ chars) and RESPONDER_PHONE
server/.venv/bin/python -m uvicorn server.trata_server:app --host 0.0.0.0 --port 8000
```

### Option 2 — Docker Compose (from repo root)
```sh
cp server/.env.example server/.env        # edit credentials
docker compose up --build
```

The server refuses to start with the placeholder password (`change-me`) or an emergency number (`112/100/101/102/108`).

---

## Environment Variables (`server/.env`)

| Variable | Default | Description |
|---|---|---|
| `RESPONDER_USERNAME` | `responder` | Dashboard login username |
| `RESPONDER_PASSWORD` | *(required)* | Dashboard password (`>= 8` chars, not `change-me`) |
| `RESPONDER_PHONE` | *(required)* | Team responder phone in E.164 format (e.g. `+91XXXXXXXXXX`) |
| `DATABASE_PATH` | `server/trata.db` | SQLite database file path (`/data/trata.db` in Docker) |
| `AUDIO_DIR` | `server/audio` | Directory for uploaded 10 s caller WAV files (`/data/audio` in Docker) |

---

## Models & External Endpoints (`analysis.py`)

- **Local ASR / offline translation:** `faster-whisper` (`small` int8 on CPU, ~480 MB auto-downloaded on first run; uses `large-v3-turbo` automatically if already present in the local HuggingFace cache).
- **Acoustic tone analysis:** `numpy` RMS loudness (dB), pitch variation, and speaking rate (`panicked`, `distressed`, `weak`, `calm`, `silent`).
- **Online translation:** Keyless Google Translate endpoint (`translate.googleapis.com`), with automatic fallback to Whisper `task="translate"` when offline.
- **Context enrichment (all keyless):** Open-Meteo weather + 48 h forecast, USGS FDSN earthquake feed (500 km, M3.0+), and OpenStreetMap Nominatim reverse geocoding.

---

## Connecting the Phone

| Setup | Phone "Server URL" |
|---|---|
| USB demo (most reliable) | `adb reverse tcp:8000 tcp:8000`, then `http://127.0.0.1:8000` |
| Same Wi-Fi | `http://<laptop-ip>:8000` (debug build) |
| Mobile data | `cloudflared tunnel --url http://localhost:8000`, then `https://….trycloudflare.com` |

**No mobile data but cellular signal:** the phone sends the SMS to `RESPONDER_PHONE` and calls it. When data returns, it uploads the same SOS (same UUID, no duplicate), and the dashboard card shows `sms_fallback_sent: true`.

---

## API & Responder Console

- **Dashboard:** `http://localhost:8000/` (`?annotate=1` loads the Agentation toolbar).
- **Healthcheck:** `GET /healthz`
- **Responder routes:**
  - `POST /api/responder/login` (sets HttpOnly session cookie)
  - `GET /api/sos[?state=open]` (urgency-sorted cards with timeline, analysis, context)
  - `POST /api/sos/{id}/ack` (`{eta_min, instruction}`)
  - `POST /api/sos/{id}/close` (`{reason}`)
  - `WS /ws` (`{"type":"sos.created"|"sos.updated","sos":card}`)

## End-to-End Browser Test (`e2e_test.py`)

```sh
server/.venv/bin/pip install -r server/requirements-dev.txt
server/.venv/bin/python server/e2e_test.py --wav /path/to/16khz-mono.wav
```
Runs an isolated server on port `8011` with a temp SQLite DB and drives Google Chrome via Playwright.
