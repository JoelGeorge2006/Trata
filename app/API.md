# Trata online API v1: contract between the phone app and `base/`

Status: **DRAFT for base-station review** (2026-11-29). Source: `.plans/phone-app-online-spec.md` §3, §4, §6.
Once both sides agree, freeze this file. Any change after that is a PR that touches both sides.

## Conventions

- **Base URL:** whatever the user enters in the app, e.g. `https://abc.trycloudflare.com`. All paths start with `/api`.
- **Format:** JSON (`Content-Type: application/json; charset=utf-8`). Keys are snake_case.
- **Times:** ISO 8601 with offset. The server stamps its own `received_at` and never trusts phone clocks for ordering.
- **Phone numbers:** E.164 (`+919876543210`).
- **IDs:**
  - The SOS `id` is a **UUID v4 generated on the phone**.
  - Update `id`s are UUID v4 too.
  - Both make retries idempotent.
- **Auth:**
  - **User (phone):** `Authorization: Bearer <device_token>`. The token is opaque, issued at register/login, and does not expire. It stays valid until logout or revocation, so an SOS is never blocked by a login.
  - **Responder (dashboard):** an HttpOnly session cookie from `POST /api/responder/login`. Each role is rejected on the other role's routes (403).
- **Ownership:** a user can read and update only their own SOS. Another user's SOS returns **404**, so the endpoint doesn't reveal whether the SOS exists.
- **Errors:** `{"error": {"code": "<machine_code>", "message": "<human text>"}}`

  | Status | Codes |
  |---|---|
  | 400 | `invalid_request` |
  | 401 | `unauthorized` |
  | 403 | `forbidden` |
  | 404 | `not_found` |
  | 409 | `phone_taken`, `id_conflict` |
  | 422 | `validation_error` |
  | 429 | `rate_limited`, with `Retry-After` |
  | 5xx | Server errors |

- **Client timeouts (app):**
  - `POST /api/sos`: 5 s, then the app falls back to SMS and keeps retrying in the background.
  - Other calls: 10 s.

### Shared enums (strings)

| Enum | Values |
|---|---|
| `crisis` | `collapse` `flood` `fire` `earthquake` `landslide` `trapped` `medical` `cyclone` `stampede` `gas_leak` `other`, or `null` = unknown. 1:1 with packet crisis codes 1–10, 15 (radio cards use the same labels). |
| `urgency` | `low` `high` `critical`. The phone computes it (spec §5.6); the server never rewrites it. |
| `medical_flags` | `diabetic_insulin` `cannot_walk` `severe_allergy` `cardiac` `pregnant` `elderly` `child` `dialysis` |
| `blood_group` | `A+` `A-` `B+` `B-` `AB+` `AB-` `O+` `O-`, or `null` |
| `trigger` | `wake_phrase` `power_button` `screen_button` `case_button` |
| `sos.state` | `open` → `acknowledged` → `closed`. `user_safe` is a flag, not a state, because the responder still closes the SOS. |
| `instruction` | 0–8, the same codes as packet spec §2.6b, so the phone speaks the same phrases online and over radio |

---

## User endpoints (phone)

### `POST /api/auth/register`

Request:

```json
{ "phone": "+919876543210", "password": "≥8 chars", "name": "Asha Kumar", "device_name": "CMF Phone 2 Pro" }
```

Response **201**:

```json
{
  "token": "opaque-device-token",
  "user": { "id": "u_8f2c", "phone": "+919876543210", "name": "Asha Kumar" },
  "responder_phone": "+919800000000"
}
```

Errors: `409 phone_taken`, `422 validation_error`.

### `POST /api/auth/login`

Request:

```json
{ "phone": "+919876543210", "password": "…", "device_name": "CMF Phone 2 Pro" }
```

Response **200**: the same body as register.

- Wrong phone or password → `401 unauthorized`, with the same message for both.
- Rate limit: **5 failures per phone and per IP per 15 min** → `429`.

### `POST /api/auth/logout`

Bearer. Revokes this device token. Response **204**.

### `GET /api/me`

Bearer. Response **200**:

```json
{ "user": { "id": "u_8f2c", "phone": "+919876543210", "name": "Asha Kumar" },
  "profile": { "medical_flags": ["diabetic_insulin"], "blood_group": "O+", "updated_at": "2026-11-29T12:00:00+05:30" },
  "responder_phone": "+919800000000" }
```

The app calls it on start and on setup to refresh `responder_phone`, which it caches for offline use.

### `PUT /api/me/profile`

Bearer. Request:

```json
{ "medical_flags": ["diabetic_insulin", "elderly"], "blood_group": "O+" }
```

Response **200**: the stored profile, in the same shape as `GET /api/me` → `profile`.

### `POST /api/sos`: create, idempotent on `id`

Bearer. Request:

```json
{
  "id": "6f1c2a8e-3b4d-4c5e-9f00-1a2b3c4d5e6f",
  "created_at": "2026-11-29T14:03:12.345+05:30",
  "trigger": "wake_phrase",
  "language": "hi",
  "transcript": "बचाओ बिल्डिंग गिर गई हम तीन लोग हैं माँ घायल है तीसरी मंजिल",
  "asr_ok": true,
  "fields": { "crisis": "collapse", "headcount": 3, "injured": 1, "floor": 3 },
  "urgency": "critical",
  "medical": { "medical_flags": ["diabetic_insulin"], "blood_group": "O+" },
  "location": { "lat": 12.9716, "lon": 77.5946, "accuracy_m": 12.0, "age_s": 40, "manual": false },
  "battery_pct": 54,
  "sms_fallback_sent": false
}
```

Field rules:
- **`fields`:** `null` = unknown, never 0. `floor` 0 is the ground floor, and negative values are basement levels.
- **`headcount`:** ≥ 1 when present.
- **`transcript`:** `null` if nothing was recognised. Then `asr_ok: false`, the fields are unknown, `headcount` is 1 and `urgency` is `low` (spec §3). The transcript is stored as Hindi text and never translated. **No audio is ever sent.**
- **`location`:** `null` = the phone never had a fix. `manual: true` = typed in at setup; the dashboard must show it as manual.
- **`medical`:** a snapshot at SOS time, so the card doesn't change if the profile is edited later.
- **Name and phone number:** not in the body. The server attaches them from the token, so a caller can't be spoofed.

Response:
- **201** if the SOS is new.
- **200** if this user already created this `id`. The stored SOS is **unchanged**: first write wins, and later changes go through `/updates`.
- Both return the status object below.
- The same `id` owned by another user → `409 id_conflict`.

### `POST /api/sos/{id}/updates`

Bearer, owner only. It is idempotent on the update `id`, so a retried update is applied once. Every key besides `id` and `sent_at` is optional.

```json
{
  "id": "0b7d…uuid",
  "sent_at": "2026-11-29T14:04:12+05:30",
  "location": { "lat": 12.97161, "lon": 77.59458, "accuracy_m": 8.0, "age_s": 3, "manual": false },
  "battery_pct": 52,
  "user_safe": true,
  "sms_fallback_sent": true
}
```

- `user_safe: true` sets the "user reports safe" flag. Nothing is deleted. Only the responder closes the SOS.
- An update to a `closed` SOS is accepted and stored, but does not reopen it.

Response **200**: the status object.

### `GET /api/sos/{id}/status`

Bearer, owner only. The app polls it every **4 s** while the SOS is open, and every 30 s after it closes, for 10 min.

Response **200**, the **status object**:

```json
{
  "id": "6f1c2a8e-3b4d-4c5e-9f00-1a2b3c4d5e6f",
  "state": "acknowledged",
  "received_at": "2026-11-29T14:03:13.010+05:30",
  "user_safe": false,
  "ack": { "at": "2026-11-29T14:05:40+05:30", "eta_min": 15, "instruction": 1 },
  "closed_at": null,
  "close_reason": null,
  "updated_at": "2026-11-29T14:05:40+05:30"
}
```

- `ack` is `null` until a responder acknowledges. `eta_min` is `null` when not given.
- `close_reason` is one of `resolved`, `user_safe`, `false_alarm`, `duplicate`.
- The phone speaks the Hindi phrase for every change of `state`, `ack.eta_min` or `ack.instruction`: "received" on the first 2xx, "rescue team acknowledged", "ETA N minutes", the instruction, and the close.

---

## Responder endpoints (dashboard; cookie session)

| Method + path | Body | Response |
|---|---|---|
| `POST /api/responder/login` | `{"username","password"}` | 204 + HttpOnly, Secure, SameSite=Strict cookie. Same rate limit as user login. |
| `POST /api/responder/logout` | | 204 |
| `GET /api/sos?state=open` | | `{"items":[card…]}`, urgency-ordered (critical first, then newest) |
| `POST /api/sos/{id}/ack` | `{"eta_min": 15 or null, "instruction": 0-8}` | 200 status object. Repeating it updates the ETA and instruction. |
| `POST /api/sos/{id}/close` | `{"reason": "resolved"}` | 200 status object |
| `WS /ws` | | Cookie-authenticated. Server → client `{"type":"sos.created" or "sos.updated","sos":card}` |

- **Card:** the create body + `user: {name, phone}` + the status object + `last_location`, `last_battery_pct`, `last_update_at` + `source: "internet"`. Radio cards use `source: "radio"` and structured fields only.
- **Seeding:** the responder account comes from `.env` at first start. There is no sign-up route.

---

## SMS fallback (phone → `responder_phone`, no server involved)

- **When:** sent only when `POST /api/sos` has no 2xx within 5 s. If the upload later succeeds, the next `/updates` carries `sms_fallback_sent: true`.
- **Format:** one ASCII message, at most 160 characters, no transcript.

```
TRATA SOS 6f1c2a CRIT collapse P3 I1 F3 DIAB 14:03 maps.google.com/?q=12.97160,77.59460
```

| Token | Meaning |
|---|---|
| `6f1c2a` | The first 6 hex characters of the UUID (the dashboard searches by prefix) |
| `CRIT`, `HIGH`, `LOW` | Urgency |
| `collapse` | Crisis, or `?` if unknown |
| `P3`, `I1`, `F3` | People, injured, floor. Unknown → `P?`, `I?`, `F?`. Ground floor → `FG`. Basement → `FB1`, `FB2`. |
| `DIAB`, `NOWALK`, `ALRG` | Optional medical tags: the 3 SOS medical bits |
| `14:03` | Phone local time |
| link | A Google Maps link with 5 decimals. `LOC?` if there was never a fix, with ` (manual)` appended if the location was typed in. |

## SMS replies (base station → phone, mobile network but no internet)

When the SOS arrived by SMS, the base station answers by SMS to the sender. The phone's SMS receiver turns each reply into the same status object as `GET /api/sos/{id}/status`, so it speaks the same Hindi phrases. ASCII, at most 160 characters. The text after the codes is for humans and is ignored.

```
TRATA RCVD 6f1c2a Rescue team got your SOS. Stay where you are.          → state open          → "received"
TRATA ACK 6f1c2a ETA15 I1 Rescue team acknowledged. ETA 15 min. ...      → state acknowledged  → ack + ETA + instruction
TRATA CLOSED 6f1c2a resolved                                             → state closed        → "closed"
```

- `ETA?` means no ETA. `I0`–`I8` are the instruction codes.
- `RCVD` is sent automatically on the first copy of an SOS. A retried copy gets no second reply.
- A reply never reopens a closed SOS.

## Not in v1

- Audio upload.
- Responder sign-up.
- Push notifications: the app polls instead.
- Location history beyond the last fix: the update rows are kept, but the dashboard shows the last one.
