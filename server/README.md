# Trata online backend (`server/`)

Implements [`app/API.md`](../app/API.md) v1. FastAPI + SQLite. No API keys are needed: speech recognition runs on the phone.

```sh
python3 -m venv .venv && .venv/bin/pip install -r server/requirements.txt
cp server/.env.example server/.env        # set RESPONDER_PASSWORD; RESPONDER_PHONE=+918921901612
.venv/bin/python -m uvicorn server.trata_server:app --host 0.0.0.0 --port 8000
```

The server refuses to start with the placeholder password or with an emergency number (112/100/101/102/108).

## Connecting the phone

| Setup | Phone "Server URL" |
|---|---|
| USB demo, the most reliable | `adb reverse tcp:8000 tcp:8000`, then `http://127.0.0.1:8000` |
| Same Wi-Fi | `http://<laptop-ip>:8000` (debug build) |
| Mobile data | `cloudflared tunnel --url http://localhost:8000`, then `https://….trycloudflare.com` |

**No mobile data but cellular signal:** the phone sends the SMS to `RESPONDER_PHONE` and calls it. When data comes back, it uploads the same SOS (same UUID, no duplicate), and the dashboard card shows `sms_fallback_sent: true`.

## Responder

- **Fallback console:** `http://localhost:8000/`. Log in with `RESPONDER_USERNAME` / `RESPONDER_PASSWORD`.
- **For the dashboard team:**
  - `POST /api/responder/login` sets an HttpOnly cookie.
  - `GET /api/sos[?state=open]` returns the cards in urgency order.
  - `POST /api/sos/{id}/ack {eta_min, instruction}` and `POST /api/sos/{id}/close {reason}`.
  - `WS /ws` pushes `{"type":"sos.created"|"sos.updated","sos":card}`.
