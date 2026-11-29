# Trata phone app: plan (online-first)

Status: **building** (2026-11-29), on branch `phone-app-online`. Sources:
- `.plans/phone-app-online-spec.md` (draft). It wins over the v1 spec for the app.
- `app/API.md`: the server contract. It is a draft waiting for base-station review.
- The offline v1 baseline: PR #5 (`phone-app`). It contains `app/core`, the ASR pipeline and BLE, and stays as phase 2.

Decisions (user, 2026-11-29):
- Start now.
- Merge PR #5 first, then continue on top of it.
- The on-screen SOS button starts the 10 s countdown.
- I draft the API, and base-station reviews it.

## 1. What changes from v1

| v1 (PR #5) | Online (this branch) |
|---|---|
| No `INTERNET`, airplane mode | `INTERNET`, `CALL_PHONE`, `SEND_SMS`. Airplane/BLE is phase 2 |
| Hindi + Tamil | **Hindi only.** The Tamil code stays, switched off |
| Prompt → listen → send → read-back → yes/no (D19) | Activation → 10 s countdown → prompt → listen → **send (5 s) → SMS if no reply → dial** → spoken status after the call. **No read-back** |
| Triggers: power ×3, button, case | **"Trata bachao"** wake phrase, on-screen button (both → countdown), power press during countdown or with the phrase (skips the countdown) |
| `LogSender` / `BleSender` | `HttpSosClient` + local outbox with retry/backoff. Every send is still logged. BLE stays dormant |

Reused unchanged:
- `core`: extraction, urgency, normaliser, the `TrataAlert` model, the packet mapper (phase 2).
- `phone`: mic → VAD → IndicConformer, the armed foreground service, location, the profile recorder, settings, TTS.

## 2. Architecture additions

**`core/online` (pure Kotlin, JVM-tested):**

| Type | Role |
|---|---|
| `SosRecord` | The request body of API.md `POST /api/sos`, plus local state (uploaded, SMS sent, status). |
| `ActivationMachine` | Implements the §2 table: wake phrase, cancel phrase, cancel button, power press, countdown end. Driven by events and a clock. |
| `OnlineSosFlow` | prompt → listen → extract → urgency → save → upload (5 s) → SMS fallback → dial. Every step is behind an interface (`SosApi`, `SmsSender`, `Dialer`, `SosStore`), so the flow is tested with fakes. **Invariant:** an SOS is always saved and either uploaded or texted, and the call always happens. |
| `SmsFormat` | Builds the API.md SMS: ASCII, ≤160 characters. |
| `StatusSpeech` | Status changes → Hindi phrases (received, acknowledged, ETA, instruction, closed). |

**`phone`:**

| Component | Role |
|---|---|
| `HttpSosClient` | `HttpURLConnection` + kotlinx.serialization. No new dependencies. |
| `Outbox` | Retries un-uploaded SOS records and updates with exponential backoff (2 s → 60 s). Idempotent on UUID. Survives restarts (JSON files). |
| `WakeDetector` | Spike 1. Candidate A: sherpa-onnx streaming keyword spotter. Candidate B: VAD segments ≤ 2.5 s → IndicConformer → match "त्राता/ट्राटा बचाओ". Measured on the phone; on-screen button if both fail. |
| `CallPlacer` | `TelecomManager.placeCall` from the foreground service. Spike 2: whether it works on a locked phone. |
| Screens | Login/register, Setup (server URL, permissions, mic test, profile, responder number), Home, Countdown (`showWhenLocked` + `turnScreenOn`), Active SOS (state, ETA, "I am safe"). |

## 3. Build order (spec §9, app side)

| Step | Work | Done when |
|---|---|---|
| S | Spikes on the CMF Phone 2 Pro: wake phrase (false triggers over 30 min, misses out of 20, battery), background call when locked, power press vs screen timeout, ASR speed next to wake detection | Each has a yes/no answer. **Needs the phone on adb.** |
| 2 | Login, setup, on-screen SOS → countdown → send → status | Real phone on mobile data → laptop through the tunnel. **Needs base step 1.** |
| 3 | Voice capture + extraction wired in | The Hindi demo sentence shows collapse, 3, 1, floor 3 |
| 4 | Auto-call + SMS fallback | The call connects to the team phone. With the server stopped, the SMS arrives. |
| 5 | Wake phrase, countdown, power button | Every row of spec §2 passes with the screen off and locked |
| 6 | Spoken status, "I am safe" | The dashboard ACK is spoken after the call |
| 7 | Live location every 30 s (**cut first**) | The pin moves |

## 4. Open items

1. **Responder test number:** a team member's phone. Needed for step 4.
2. **API contract:** base-station review of `app/API.md`.
3. **Native Hindi check:** "Trata bachao" / "Trata ruko" and the status phrases.
4. **Token storage:** in app-private DataStore (not encrypted). It's acceptable for the demo; Keystore-backed later.
