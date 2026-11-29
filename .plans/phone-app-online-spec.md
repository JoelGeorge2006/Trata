# Trata phone app: online-first plan

Status: **draft for review** (interview 2026-11-29).
Covers the victim app ("user"), the responder dashboard ("client") and the backend between them.

## 0. What this replaces

This plan changes parts of `.plans/trata-v1-spec.md`. Where they disagree about the app or the online path, this plan wins once approved. The main spec must then be updated.

| Old spec / hand-off | Now |
|---|---|
| 100% offline; no `INTERNET` permission | Online mode comes first. The app needs internet, call, SMS permissions |
| Hindi and Tamil | Hindi voice only. Tamil code may stay, switched off |
| Wake word is a cut stretch item | Wake phrase is part of activation |
| Send, read back, yes/no correction (D19) | Countdown, listen, send, call. No read-back step |
| Order: base, app, firmware with LoRa demo | Phase 1 online, phase 2 airplane mode, phone-dead later |

Unchanged: packet v1 (`packet/`), on-device speech recognition and rule-based extraction, urgency rule (§5.6), no cloud AI.

## 1. Phases

1. **Phase 1, online:** mobile data or Wi-Fi plus calling. This is the only thing to build now.
2. **Phase 2, airplane mode:** phone to case over BLE, case to base over LoRa.
3. **Later:** phone switched off or dead, case beacons by itself, knock detection.

## 2. Activation

| Event | Result |
|---|---|
| "Trata bachao" heard | 10 s countdown with sound and a large Cancel button |
| "Trata ruko" / "Trata stop" during countdown | Cancel. Nothing is sent |
| Cancel button during countdown | Cancel |
| Power button pressed during countdown, or together with the wake phrase | Skip the countdown, start now |
| Countdown ends with no cancel | Start now |

- Every voice command starts with "Trata".
- Wake detection runs offline in the "armed" foreground service, started at setup.
- A power press alone, without the wake phrase, does nothing.
- Assumption to confirm: an on-screen SOS button also starts the countdown.

## 3. SOS flow

1. Prompt in Hindi, record until 700 ms of silence, hard cap 12 s.
2. Recognise on the phone, extract crisis, headcount, injured, floor and medical bits, score urgency (words + profile).
3. Create the SOS with a phone-generated UUID and save it locally.
4. Send it to the server. Do not wait more than 5 s for the reply.
5. If there is no reply, send the SMS fallback and keep retrying the upload with backoff.
6. Dial the responder number.
7. After the call, speak status updates in Hindi: received, rescue team acknowledged, ETA.

- No speech or failed recognition: still send, with unknown fields, headcount 1, urgency low, and still call.
- Worst case from wake phrase to dialing is about 10 s countdown + 12 s recording + 5 s send. The power button removes the first 10 s.
- **"I am safe" button:** marks the SOS "user reports safe". The responder closes it. Nothing is deleted. If offline, it retries.
- A retry with the same UUID must never create a second SOS.

## 4. Data sent

UUID, time, user name and phone, medical profile, extracted fields, urgency, Hindi transcript, location with accuracy and age, battery.
While the SOS is open: location and battery about every 30 s (**first item to cut** if time runs short).
No audio is uploaded or stored on the server.

SMS fallback: one ASCII message (target 160 characters) with a short SOS ID, urgency, crisis, counts, floor and a coordinates link. No transcript. The call goes ahead either way.

## 5. User app screens

1. Register / log in (phone number + password).
2. Setup: permissions, battery exemption, microphone test, medical profile, server URL, paired case (phase 2).
3. Home: armed state, connection state, SOS button.
4. Countdown: large Cancel.
5. Active SOS: sent / SMS only / acknowledged, ETA, "I am safe".

Login is needed once. An SOS is never blocked by a login screen: the stored device token keeps working for SOS calls until the user logs out or it is revoked.

## 6. Backend and client dashboard

Extend the existing FastAPI app in `base/`. Online and radio SOS share one queue and one set of cards.

| Endpoint | Who | Purpose |
|---|---|---|
| `POST /api/auth/register`, `/login`, `/logout` | user | Account and device token |
| `PUT /api/me/profile` | user | Medical profile |
| `POST /api/sos` | user | Create; idempotent on UUID |
| `POST /api/sos/{id}/updates` | user | Location, battery, "I am safe" |
| `GET /api/sos/{id}/status` | user | Poll every 3-5 s while open |
| `POST /api/sos/{id}/ack`, `/close` | responder | ETA, instruction, close |
| `WS /ws` | responder | Live dashboard |

- One responder account is created at first start from `.env`. There is no responder sign-up.
- The dashboard shows labels in English or Hindi. The transcript stays in Hindi; it is not translated.
- Dashboard additions: login page, source badge (internet / radio), transcript, caller number, "user reports safe", close action. Keep urgency ordering, map and speech alerts.
- The dashboard is on a public URL, so: HTTPS through the tunnel, hashed passwords, login rate limit, every route and the WebSocket check the role, a user can read only their own SOS, no secrets or personal data in logs.

## 7. Running it: Docker, tunnel, README

`docker compose up` on a fresh clone starts the backend, dashboard, database (SQLite on a volume) and a Cloudflare tunnel.

| Variable (`.env`, template in `.env.example`) | Purpose |
|---|---|
| `RESPONDER_USERNAME`, `RESPONDER_PASSWORD` | Seeded responder login. Refuse to start on the placeholder password |
| `RESPONDER_PHONE` | Number the app calls and texts. Refuse emergency numbers (112, 100, 101, 102, 108) |
| `SECRET_KEY` | Signs sessions and tokens |
| `DATABASE_PATH` | SQLite file location |
| `CLOUDFLARE_TUNNEL_TOKEN` | Optional. Without it, a temporary tunnel address is used |

- **API keys:** none are required; recognition runs on the phone. The tunnel token is the only optional external secret. The README states this.
- The app gets the responder number from the server at login and keeps it for offline use.
- The temporary tunnel address changes on restart, so the server URL is editable in the app.
- A fresh clone must start without map tiles or speech voices present: fetch them in the build, or show a clear notice and continue.
- Docker does not build the Android app. The README lists the Android SDK steps, the model fetch and push scripts, and how to install the APK.

## 8. Phase 2: airplane mode (plan only)

- The user turns Bluetooth on. Calls and SMS are impossible.
- The phone hands its 16-byte SOS to the case (spec §4); the case transmits it over LoRa (spec §3).
- While the phone heartbeat exists, the case only relays and **never beacons on its own**.
- Check against spec §3.2-3.3: today the case falls back to beaconing after failed retries even with the phone alive. That rule needs changing.
- The transcript does not fit the packet, so radio cards show structured fields only.

## 9. Build order and checks

| Step | Work | Done when |
|---|---|---|
| S | **Spikes first** (below) | Each has a yes/no answer on the CMF Phone 2 Pro |
| 1 | Backend auth + `/api/sos` + Docker + `.env.example` | Fresh clone: one command, log in, a test SOS appears |
| 2 | App login, setup, on-screen SOS, send, status | Real phone on mobile data to laptop through the tunnel |
| 3 | Voice capture and extraction wired in (reuse `app/core`) | The Hindi demo sentence shows: collapse, 3, 1, floor 3 |
| 4 | Auto-call and SMS fallback | Call connects to a team phone; with server stopped, SMS arrives |
| 5 | Wake phrase, countdown, power button | All rows of §2 pass with the screen off and locked |
| 6 | Spoken status, "I am safe" | Dashboard ACK is spoken on the phone after the call |
| 7 | Live location (cut first) | Pin moves during an open SOS |

**Spikes (none verified yet):**
1. Offline "Trata bachao" detection: find a keyword spotter or train one, or run recognition on short voice segments. Measure false triggers over 30 min of speech and TV, misses out of 20 tries, and battery drain. If it fails, use the on-screen button.
2. Automatic dialing from a background service on a locked phone (Android limits this; may need full-screen notification or overlay permission).
3. Power-press detection through screen on/off events. A screen timeout looks the same, so confirm it can be told apart.
4. Hindi recognition speed on the phone, and whether it runs alongside wake detection.

## 10. Ownership

| Part | Workspace | Model (spec table) |
|---|---|---|
| Android app | `phone-app` | Gemini 4 Carbon, highest |
| Backend, dashboard, Docker, README | `base-station` | Gemini 4 Hydrogen, high |

Agree the §6 API (request and response JSON) before both start. Cross-review by Claude Sonnet 5.5 before each merge.

## 11. Open items

1. The responder phone number for testing (a team member's phone).
2. Confirm the on-screen SOS button behaviour (§2).
3. How long the server keeps transcripts and locations, and who can delete them.
4. Phase 2: how the server links an online SOS and a radio packet from the same user (proposal: pair the case's device ID to the account).
5. Phase 2: what happens when the phone has signal but the server is unreachable (SMS only, or also hand to the case).
6. Native Hindi check of the wake and cancel phrases.
