# Trata v1: locked system spec and workstream plans

> **Trata**: offline, voice-first disaster SOS for India.
> Hackathon: Scaler "India Runs on Voice" (theme: public infrastructure and civic services).
> Pitch: *"If you can speak, Trata listens. If you can't, Trata listens for you. When your phone dies, Trata keeps calling for help."*

Status: **DRAFT FOR LOCK.** Merging this file to `main` with `packet/` locks §2–§4. After the lock, any wire change needs sign-off from all workstreams and a version bump (§2.9).

Timeline: **24–36 h**. All times below are `T+h` from the start of the build.

---

## 0. Hard constraints (from the brief; amended 2026-11-29, see §4.5)

- **Two paths (amended 2026-11-29):**
  - **Phone alive and online** (mobile data or Wi-Fi): the phone sends the SOS **over the internet only** to the base (§4.5).
  - **Phone offline or dead (the extreme case):** phone → BLE → case → LoRa, as before. When the phone is dead, the case beacons alone.
- Still no cloud AI APIs: ASR, extraction and TTS stay on-device. The LoRa path must work with no network at all.
- Demo: the first part runs **with the network on** (internet path). The phone-dead part uses the case over LoRa.
- The victim side is voice-only during an emergency (the screen may be broken). Only the base station has a full UI.
- Reliability over features: build only what can be demoed live 19 times out of 20.
- Input languages: Hindi and Tamil. Base output: English and Hindi.
- Extraction is rule- and keyword-based into fixed fields. **No free-form LLM.**

## 1. Decisions log (from the interview)

| # | Topic | Decision |
|---|---|---|
| D1 | No GPS fix | Last-known fix. The case caches it for beacons. `0x7FFFFFFF` in both lat and lon = "never had a fix". The base tracks the age of the location. |
| D2 | Sequence number | SOS / SOS_CONFIRMED / PROFILE: per message (retries reuse the seq). BEACON: a new seq on every tick. |
| D3 | Unknown values | Reserved codes: headcount/injured `0xF` = unknown, floor `-16` = unknown, crisis `0` = unspecified, urgency `0` = unknown. |
| D4 | Medical | The SOS carries 3 critical bits. A separate PROFILE packet carries blood group, age band, 16 flags and an allergen. |
| D5 | ACK model | Two levels. The base **board** auto-sends RECEIVED in the case's RX window. The operator's button queues RESCUE_ACK, which is delivered after the next packet. |
| D6 | Beacon rate | Fast-then-slow: 5 s → 30 s → 120 s. ACKs move the case to a slower tier sooner. |
| D7 | SOS retries | Retries at +2, +4, +8, +16 s (±500 ms jitter), same seq. After 5 failed attempts the case falls into beacon mode. |
| D8 | LoRa | 866.0 MHz, SF9, BW125, CR 4/5, private sync word, 14 dBm on stage. |
| D9 | Device ID | Owned by the case: the low 16 bits of the ESP32 MAC. The case stamps the ID **and the seq** on everything it transmits. |
| D10 | ACK body | Ack level, ETA in minutes, instruction code, acked type. |
| D11 | Encoding | **Big-endian.** Bitfields MSB-first. CRC-8/SMBUS (poly 0x07, init 0x00, no reflection, no xorout). |
| D12 | Crisis codes | India disaster set (§2.5). |
| D13 | Urgency | Deterministic rule score computed on the phone (§5.6), from the transcript and profile only: **no loudness or speech-rate signal** (re-confirmed 2026-11-29). The base never rewrites it on the wire. |
| D14 | BLE | One service with 3 characteristics (TX, STATUS, CONTROL), 10 s heartbeat, phone considered dead after 30 s. Just Works bonding. |
| D15 | Phone dead (demo) | A 2 s long-press on the case button forces beacon mode with `phone_alive=0` and ignores BLE. On stage, the presenter also force-stops the app. |
| D16 | ASR | AI4Bharat IndicConformer through sherpa-onnx, one model per language (offline CTC, **not streaming**). |
| D17 | Language | Chosen once at profile setup and used for ASR, extraction and read-back. |
| D18 | Phone TTS | **Current:** Android offline TTS (hi-IN / ta-IN) behind a `Speaker` interface; **this is the demo read-back until further notice**. Recording Session B (pre-recorded clips) is **deferred** (2026-11-29). Only Session A (test sentences, yes/no, golden clip) is being recorded. If Session B happens later, a clip player replaces TTS phrase by phrase, and TTS remains the fallback. |
| D19 | Confirmation | Send first, correct after. "Haan" sends SOS_CONFIRMED. "Nahin" re-asks and re-sends. 5 s of silence keeps what was sent. **No follow-up questions** for missing fields (amended 2026-11-29: timeout 8 s → 5 s). |
| D20 | Confirmed flag | Type code 5 `SOS_CONFIRMED`, same body as SOS. |
| D21 | Headcount | Explicit number if spoken, else 1 (speaker) + distinct family mentions. |
| D22 | Floor | Spoken floor wins. Barometer is a fallback in beacon mode only, and is cut if drift exceeds ±1 floor. |
| D23 | Signs of life | **Knock pattern** detector on the INMP441 (not a loudness threshold). |
| D24 | Base serial | ASCII lines with a hex payload, 115200 baud. |
| D25 | sim/ | Fake serial port (pty) running the same line protocol, with scripted scenarios. Also the on-stage fallback. |
| D26 | Base speech | Spoken on a new victim and on escalations only. Queued, one utterance at a time, with a mute button. |
| D27 | Base stack | FastAPI + SQLite + WebSocket + vanilla JS / Leaflet + MBTiles + Piper. |
| D28 | Stage plan | Layered fallbacks: lavalier mic → golden clip → sim/ → backup video. |
| D29 | Network path | Phone alive + online → SOS goes **over the internet only** (HTTP to the base), same 16-byte packet. No LoRa transmission while the internet path is working (§4.5). |
| D30 | Path switch | Internet is tried first when the phone has a validated network. Any failure (no network, timeout 3 s, non-200) falls back to BLE → case → LoRa for that message, with no user action. |
| D31 | Identity on both paths | The phone uses the **case's device_id** (learned at pairing) on the internet path, so the base merges both paths into one victim card. |
| D32 | Case in net mode | While the phone sends over the internet, it still writes every SOS / PROFILE to the case over BLE as **cache-only** (CONTROL `0x05`), so the case can beacon the latest content when the phone dies. |

---

## 2. Packet format v1 (LOCKED)

### 2.1 General rules

- Every packet is exactly **16 bytes**: LoRa payload, BLE TX write and serial hex alike. Any other length is invalid.
- Multi-byte integers are **big-endian**.
- Bitfields are packed **MSB-first**, in the order listed. "Bits 7–4" means the high nibble.
- **C implementations must use explicit shifts and masks, never `struct` bitfields or `memcpy` of a packed struct.** Bitfield order is compiler-defined.
- Byte 15 is the CRC-8/SMBUS of bytes 0–14: poly `0x07`, init `0x00`, refin/refout false, xorout `0x00`. Check value: `crc8("123456789") = 0xF4`.
- All reserved bits and bytes are **sent as 0** and **ignored on receive**. They are not validated, which leaves room for forward compatibility.

### 2.2 Common header (bytes 0–3, all types)

| Byte | Bits | Field | Notes |
|---|---|---|---|
| 0 | 7–4 | `version` | `1` for this spec. Receivers drop any other version. The base board does not ACK it. |
| 0 | 3–0 | `type` | See §2.3. |
| 1–2 | 16 | `device_id` | u16 BE. For SOS, BEACON and PROFILE: the *sender's* case. For ACK: the *target* case. `0x0000` = invalid / unassigned (used by the phone before stamping). `0xFFFF` = reserved for the base / broadcast. |
| 3 | 8 | `seq` | u8, wraps 255→0. See §2.7. For ACK: the seq being acknowledged. |

### 2.3 Types

| Code | Name | Sender | Body |
|---|---|---|---|
| 0 | *(invalid)* | | Rejected. |
| 1 | `SOS` | phone → case → base | Victim body (§2.4). Not yet voice-confirmed. |
| 2 | `BEACON` | case → base | Victim body (§2.4). |
| 3 | `ACK` | base → case | ACK body (§2.6). |
| 4 | `PROFILE` | phone → case → base | Profile body (§2.5b). |
| 5 | `SOS_CONFIRMED` | phone → case → base | Victim body. The victim said "yes" to the read-back. |
| 6 | `CANCEL` | case → base | *Reserved, not implemented in the demo.* Victim body. Means "false alarm". |
| 7–15 | *(reserved)* | | Rejected by v1 decoders. |

### 2.4 Victim body (types SOS, BEACON, SOS_CONFIRMED, CANCEL)

| Byte | Bits | Field | Encoding |
|---|---|---|---|
| 4–7 | 32 | `lat` | i32 BE, degrees × 1e7. Valid range ±900000000. `0x7FFFFFFF` = no fix ever. |
| 8–11 | 32 | `lon` | i32 BE, degrees × 1e7. Valid range ±1800000000. `0x7FFFFFFF` = no fix ever. |
| 12 | 7–4 | `crisis` | §2.5. |
| 12 | 3–2 | `urgency` | 0 unknown, 1 low, 2 high, 3 critical. |
| 12 | 1 | `phone_alive` | 1 = the case has a live phone heartbeat (and no forced-dead override). |
| 12 | 0 | `signs_of_life` | 1 = knock pattern detected recently (§6.6). Always 0 in packets that come from the phone. |
| 13 | 7–4 | `headcount` | 0–14 literal (14 = "14 or more"). `0xF` = unknown. |
| 13 | 3–0 | `injured` | 0–14 literal (14 = "14 or more"). `0xF` = unknown. |
| 14 | 7–3 | `floor` | 5-bit two's complement, −15…+15. 0 = ground floor (Indian convention: "teesri manzil" = 3). **−16 (`0b10000`) = unknown.** |
| 14 | 2 | `med_insulin` | Diabetic or insulin-dependent. |
| 14 | 1 | `med_cannot_walk` | |
| 14 | 0 | `med_severe_allergy` | |

Location rules:
- Lat and lon form one unit. If **either** is `0x7FFFFFFF`, both are treated as no fix.
- A non-sentinel value out of range does **not** reject the packet. The decoder returns `location_valid=false`. We never drop an SOS because of a bad coordinate.

Encoder rules (all three libraries, identical):
- Clamp headcount and injured above 14 to 14. Clamp floor above 15 to 15 and below −15 to −15.
- If both headcount and injured are known and `injured > headcount`, set headcount = injured.

### 2.5 Crisis codes

| Code | English | Hindi (base label) |
|---|---|---|
| 0 | Unspecified | अनिर्दिष्ट |
| 1 | Building collapse | इमारत गिरी |
| 2 | Flood / water rising | बाढ़ / पानी बढ़ रहा |
| 3 | Fire | आग |
| 4 | Earthquake | भूकंप |
| 5 | Landslide | भूस्खलन |
| 6 | Trapped | फँसे हुए |
| 7 | Medical emergency | चिकित्सा आपातकाल |
| 8 | Cyclone / storm | चक्रवात / तूफ़ान |
| 9 | Stampede / crowd crush | भगदड़ |
| 10 | Gas leak / chemical | गैस रिसाव |
| 11–14 | *(reserved: render as "Other")* | |
| 15 | Other | अन्य |

### 2.5b Profile body (type PROFILE)

| Byte | Bits | Field | Encoding |
|---|---|---|---|
| 4 | 7–4 | `blood_group` | 0 unknown, 1 A+, 2 A−, 3 B+, 4 B−, 5 AB+, 6 AB−, 7 O+, 8 O−, 9–15 reserved. |
| 4 | 3–0 | `age_band` | 0 unknown, 1 child (<12), 2 teen (12–17), 3 adult (18–59), 4 elder (60+), 5–15 reserved. |
| 5–6 | 16 | `med_flags` | u16 BE bitmask: b0 diabetic, b1 insulin-dependent, b2 cannot walk, b3 severe allergy, b4 cardiac, b5 pregnant, b6 asthma / respiratory, b7 epilepsy, b8 hearing impaired, b9 visually impaired, b10 dialysis, b11 on blood thinners, b12–15 reserved. |
| 7 | 8 | `allergen` | 0 none/unknown, 1 penicillin, 2 sulfa drugs, 3 nuts, 4 insect sting, 5 latex, 6 other drug, 255 other. |
| 8–14 | | reserved | 0. |

The 3 SOS medical bits are derived from the profile:
- `med_insulin = diabetic | insulin_dependent`
- `med_cannot_walk = cannot_walk`
- `med_severe_allergy = severe_allergy`

### 2.6 ACK body (type ACK)

| Byte | Field | Encoding |
|---|---|---|
| 4 | `ack_level` | 1 = RECEIVED (auto, from the base board). 2 = RESCUE_ACK (the operator acknowledged; implies received). Other values are invalid. |
| 5 | `eta_min` | 0–254 minutes. `0xFF` = unknown / not given. |
| 6 | `instruction` | §2.6b. 0 = none. |
| 7 | `acked_type` | The type of the packet being ACKed (1, 2, 4 or 5). |
| 8–14 | reserved | 0. |

### 2.6b Instruction codes (spoken by the phone in the victim's language, from pre-recorded clips)

| Code | Meaning |
|---|---|
| 0 | (none) |
| 1 | Help is on the way. Stay where you are. |
| 2 | Tap on pipes or walls when you hear rescuers. |
| 3 | Cover your nose and mouth with cloth. |
| 4 | Move to a higher floor or the roof if it is safe. |
| 5 | Stay away from windows and glass. |
| 6 | Do not use the lift. |
| 7 | Save your phone battery. Keep the screen off. |
| 8 | Shout or make noise when you hear rescuers. |
| 9–15 | reserved (phone plays nothing) |

### 2.7 Sequence numbers and dedup

- The **case** owns one seq counter per device, kept in RTC memory or NVS across deep sleep. The phone writes `device_id=0x0000, seq=0` over BLE. The case overwrites both and recomputes the CRC.
- A new seq is assigned when: (a) a new SOS / SOS_CONFIRMED / PROFILE arrives from the phone, or (b) each BEACON tick is sent.
- Retries of an SOS / SOS_CONFIRMED / PROFILE reuse the seq unchanged. Retries are byte-identical.
- The base dedup key is `(device_id, type, seq)` within a 10-minute window. A duplicate is stored with `dup=1` and the card is not changed. **The base board still ACKs duplicates.** A retry means the earlier ACK was lost.
- "Newer than" uses serial-number arithmetic: `b` is newer than `a` if `(b − a) mod 256 ∈ [1, 127]`. The base uses receive time for the "latest state". Seq is only used for dedup and ordering hints.

### 2.8 Normative example vectors

These go into `packet/vectors/v1.json`. The JSON file is the source of truth. If it ever disagrees with this table, the JSON wins.

| Name | Hex | Meaning |
|---|---|---|
| `demo_sos` | `114A2F0707BB4F202E3FFF101E311C6E` | SOS, dev 4A2F, seq 7, 12.9716 N 77.5946 E (Bengaluru), collapse, critical, phone alive, 3 people, 1 injured, floor 3, insulin |
| `demo_sos_confirmed` | `154A2F0807BB4F202E3FFF101E311CC6` | Same body, type 5, seq 8 |
| `demo_profile` | `144A2F0A73000300000000000000003E` | O+, adult, diabetic + insulin-dependent |
| `demo_beacon_dead_life` | `124A2F0907BB4F202E3FFF101D311C24` | BEACON, phone_alive=0, signs_of_life=1 |
| `beacon_no_fix_no_sos` | `124A2F007FFFFFFF7FFFFFFF00FF80F4` | Beacon before any SOS: no fix, everything unknown |
| `sos_southern_basement` | `110001FFEBC778980AFB4B682AE0F343` | Negative lat, seq 255, flood/high, 14+ people, 0 injured, floor −2, cannot walk + allergy |
| `ack_received` | `134A2F0801FF0005000000000000008A` | RECEIVED for seq 8 (SOS_CONFIRMED) |
| `ack_rescue` | `134A2F09020F0102000000000000008D` | RESCUE_ACK, ETA 15 min, instruction 1, for beacon seq 9 |

The vectors file must also contain these **invalid** cases, each with its expected error:
- 15 bytes and 17 bytes → `LENGTH`
- one flipped bit in byte 13 → `CRC`
- version 2 → `VERSION`
- type 0 → `TYPE`, type 7 → `TYPE`
- ACK with ack_level 0 → `FIELD`

It must also contain **encode-only** cases:
- headcount 20 clamps to 14
- floor 30 clamps to 15
- injured 5 with headcount 3 raises headcount to 5

### 2.9 Change control

- `version` is bumped for any change to the meaning of existing bits. New type codes or reserved-byte uses in a compatible direction also bump the version, unless all four workstreams agree in writing in the PR.
- Every change to the wire format updates `v1.json` (or adds `v2.json`) and the libraries in all 3 languages **in the same PR**. CI runs all three.

---

## 3. Radio link: LoRa (case ↔ base board)

| Parameter | Value |
|---|---|
| Frequency | 866.0 MHz (inside the India 865–867 MHz licence-free band) |
| SF / BW / CR | SF9 / 125 kHz / 4/5. LDRO off. |
| Header / CRC | Explicit header, LoRa CRC on. The packet CRC-8 is still checked as well. |
| Preamble | 8 symbols |
| Sync word | Private (`0x12`, i.e. `0x1424` on SX126x via RadioLib `setSyncWord(0x12)`) |
| TX power | 14 dBm on stage (configurable, max 22 dBm in the field) |
| Airtime (16 B) | ≈ 165 ms |

### 3.1 ACK timing (Class-A-style RX window)

1. The case finishes TX at `t0`, switches to RX immediately, and keeps the **RX window open for 600 ms**.
2. The base board finishes receiving at `t0 + ~0 ms`. It validates the length, the CRC and `version==1`, and that the type is not ACK. It then waits **40 ms** for the case to settle in RX and transmits the ACK (≈165 ms). The ACK arrives at roughly `t0 + 210 ms`, well inside the window.
3. ACK content: if a **RESCUE_ACK is queued** for that `device_id` (set by the laptop), the board sends level 2 with the queued ETA and instruction. Otherwise it sends level 1 RECEIVED. RESCUE_ACK is **sticky**: it is sent in reply to every later packet from that device until the laptop sends `ACKCLR`.
4. The case accepts an ACK only if `device_id` matches its own and `seq` equals the seq it just sent. Anything else is ignored.

### 3.2 SOS retry policy (case)

- Attempt 1 goes out immediately. Retries at +2 s, +4 s, +8 s and +16 s after the previous attempt, each with ±500 ms of uniform jitter, and the same bytes.
- Any ACK (level ≥ 1) stops the retries.
- After 5 attempts with no ACK, the case enters **beacon mode** (§3.3), carrying the SOS content, with `phone_alive` reflecting the real heartbeat state.
- The phone hears "trying again" (one clip) **once**, at the first retry. It does not hear it on every attempt.

### 3.3 Beacon scheduling (case)

Beacons start in any of these situations:
- After an SOS has been sent and acked. This is "follow" mode, with `phone_alive=1`, and it is what lets a later RESCUE_ACK reach the case.
- After retries are exhausted.
- On the button long-press (forced dead, `phone_alive=0`).
- When the heartbeat is lost while disaster mode is active.

| Tier | Interval | Lasts |
|---|---|---|
| Fast | 5 s (±300 ms jitter) | First 60 s after entering beacon/follow mode |
| Medium | 30 s (±2 s) | Until 10 min |
| Slow | 120 s (±5 s) | Until cancelled or the battery dies |

Tier changes on ACK:
- RECEIVED moves the case to at least the Medium tier, **but not during the first 60 s after a forced-dead long-press.** That keeps the stage demo fast.
- RESCUE_ACK moves the case straight to Slow.
- A new SOS from the phone, or the forced-dead long-press, resets the case to Fast.

Battery estimate (to be confirmed on the bench). Per beacon: TX 165 ms at ~120 mA + RX 600 ms at ~15 mA + knock listen 3 s at ~40 mA ≈ 0.15 As. In the Slow tier that is ≈ 30 mAh/day, plus deep-sleep current (to be measured on the Heltec V3). The demo case uses a **500 mAh** LiPo. At ≈30 mAh/day plus the measured deep-sleep current (the Heltec V3's is not known to be low), that is roughly 9–16 days in theory. **Target: at least 5 days in the Slow tier.** The pitch claim is "days", **not** a number we haven't measured.

### 3.4 Beacon body content (case)

- Lat/lon: the last fix from any phone packet, cached in NVS. Sentinel if there has never been one.
- crisis, urgency, headcount, injured and the medical bits: from the last SOS / SOS_CONFIRMED. If none was ever sent: crisis 0, urgency 0, counts `0xF`, medical bits from the cached PROFILE if there is one.
- floor: the last spoken floor. Otherwise the barometer floor (§6.5), if that feature survived the cut. Otherwise −16 (unknown).
- `phone_alive`: the heartbeat state, AND NOT the forced-dead override.
- `signs_of_life`: from the knock detector (§6.6).
- After entering beacon mode, the case also transmits the cached PROFILE once (with its own seq and retries), right after the first beacon.

---

## 4. BLE: phone ↔ case

Service UUID `54524154-4100-4000-8000-000000000000` ("TRAT"). The case advertises the name `TRATA-XXXX`, where XXXX is the device_id in hex. Bonding is Just Works. One phone per case. The app stores the case MAC at setup.

| Characteristic | UUID suffix | Props | Payload |
|---|---|---|---|
| TX | `…0001` | write with response | 16-byte packet (SOS, SOS_CONFIRMED or PROFILE). The phone sets `device_id=0`, `seq=0` and a valid CRC. The case checks the CRC and the type, then answers with ATT error `0x80` if they are invalid, or success if they are accepted. The case then stamps the ID and seq, recomputes the CRC and transmits. |
| STATUS | `…0002` | read + notify | 9 bytes, listed below. |
| CONTROL | `…0003` | write | opcode + arguments, listed below. |

STATUS bytes:

| Byte | Field | Values |
|---|---|---|
| 0 | `state` | 0 idle, 1 sending, 2 retrying, 3 delivered (RECEIVED), 4 rescue acknowledged, 5 beacon (forced dead), 6 retries exhausted / beaconing |
| 1 | `event` | 0 none, 1 button short-press, 2 button long-press, 3 low battery |
| 2 | `last_seq` | |
| 3 | `ack_level` | |
| 4 | `eta_min` | |
| 5 | `instruction` | |
| 6–7 | `device_id` | big-endian |
| 8 | `battery_pct` | |

The case sends a notify on every state change and on every button event.

CONTROL opcodes:

| Opcode | Name | Effect |
|---|---|---|
| `0x01` | PING | Heartbeat. The phone sends it every 10 s while bonded. |
| `0x02` | ENTER_DISASTER | Arms the case. Normally implied by the first SOS. |
| `0x03` | STAND_DOWN | Stops beacons. Not sent on the wire in v1, because CANCEL is reserved. |
| `0x04` | SET_BARO_REF | The case stores the current pressure as ground level (sent at setup, at ground level). |
| `0x05` | NET_MODE `<0|1>` | 1 = the phone is delivering over the internet. TX writes are **cached only** (stored as the last SOS/PROFILE for beacons) and **not** sent over LoRa. 0 = normal relay. The phone sets it on every path switch. A lost heartbeat clears it. |

Liveness:
- No PING for 30 s while disaster mode is active means `phone_alive=0` and the case enters beacon mode.
- If disaster mode is not active, losing the phone does nothing. The phone may simply have been switched off normally.

Case button:
- **Short press:**
  - If the phone is connected: notify `event=1`. The phone starts the voice SOS flow.
  - If the phone is not connected: enter beacon mode.
- **Long press (≥2 s):** forced dead. Beacon mode with `phone_alive=0`, BLE input ignored until the next long-press. This is the stage gesture at 18–24 s.
- **Very long press (≥8 s):** stand down. Local only in v1.

---

## 4.5 Internet path (phone alive and online)

- **When:** Android reports a validated network (`NET_CAPABILITY_VALIDATED`). Otherwise use the LoRa path.
- **Transport:** `POST <base_url>/api/packet` with body `{"hex": "<32 hex>"}`. `base_url` is set at app setup. On stage, the base laptop and phone share a Wi-Fi hotspot, so the URL is the laptop's LAN address. A public relay is roadmap.
- **Packet:** the same 16-byte v1 packet, built with `packet/kotlin`. `device_id` = the case's ID from pairing (D31). If the phone was never paired, it uses a random ID in `0x8000–0xFFFE`, stored at setup. `seq` comes from a phone-side counter (persisted).
- **Response:** HTTP 200 with `{"ack": "<32 hex ACK packet>"}`, RECEIVED or a queued RESCUE_ACK, decoded with the same library. The phone speaks it exactly like a LoRa ACK (§5.8).
- **Rescue ACK later:** while in disaster mode, the phone polls `GET <base_url>/api/ack/<device_id hex>` every 15 s. It returns the latest ACK packet, or 204 if there is none.
- **Failure:** timeout 3 s, or any non-200 → send that message via BLE → case → LoRa (clear NET_MODE first), and keep trying the internet path for the next message.
- **Base side:** `/api/packet` feeds the same decode → SQLite → victim-card pipeline as serial `RX` lines. It records `source=net` (no RSSI/SNR). Dedup for net packets is keyed `(device_id, type, seq, source)`, because the phone's seq counter is independent of the case's.
- **Security:** none in v1 (LAN demo). Roadmap: per-device key + HMAC in a v2 packet.

## 5. Android app (victim phone)

### 5.1 Process model

- The app runs a persistent **"Trata armed" foreground service** (type `microphone|connectedDevice|location`), started from the UI at setup. It holds the BLE connection, the heartbeat and the mic.
- Android 14+ blocks starting a microphone foreground service from the background. The service must therefore already be running before an emergency. The "armed" notification is part of the setup flow.
- Triggers:
  1. Case button short-press, via the STATUS notify. **This is the primary trigger on stage.**
  2. Power button ×3, detected as three SCREEN_OFF/ON toggles within 2 s inside the foreground service. Behaviour varies by OEM. Best effort only.
  3. Wake word "Bachao": stretch, cut by default.
  4. Fall detection: stretch, cut by default.

### 5.2 Voice SOS flow and latency budget

| Step | Budget |
|---|---|
| Trigger → prompt clip ("बोलिए, क्या हुआ?" / "சொல்லுங்க, என்ன ஆச்சு?") | ≤ 300 ms |
| Record with Silero VAD (sherpa-onnx). End of speech = 700 ms of silence. Hard cap 12 s. | n/a |
| End of speech → ASR final text (IndicConformer CTC, int8, offline decode) | ≤ 1.2 s target |
| Extraction (§5.5) | ≤ 50 ms |
| **Send the SOS** (BLE write), in parallel with the next step | |
| Read-back clip sequence starts | ≤ 200 ms |
| **End of speech → read-back starts** | **≤ 3 s hard, ~1.5 s target** |
| Listen for yes/no: VAD, max 4 s, then ASR + keyword match | n/a |

Then, per D19:
- **Yes:** send SOS_CONFIRMED (same fields).
- **No:** play "please say it again", record once more, re-extract, send a new SOS, and run the read-back again (at most 1 correction loop).
- **Silence for 5 s:** keep what was sent. (The same 5 s silence timeout applies everywhere in the flow. There are no follow-up questions for missing fields.)

After an SOS, the app sends the PROFILE (if one exists) right after it.

The mirror screen (demo only) shows the live state: transcript, extracted fields, packet hex, BLE/ACK state and a latency breakdown.

### 5.3 ASR

- Model: AI4Bharat IndicConformer for **hi** and **ta**, exported to ONNX (CTC head) and int8-quantised, run with sherpa-onnx Android. Only the language chosen at setup is loaded (D17).
- This model is **offline (whole-utterance)**, not streaming. The mirror transcript appears after the utterance, not word by word.
- **Go/no-go gate at T+7:** the model must decode an 8 s Hindi clip in ≤1.5 s on the demo phone. If it doesn't:
  - Fallback A: sherpa-onnx Whisper-small int8 for Hindi only.
  - Fallback B: the golden-clip stage path (§9).
  There is no time for a full WER bake-off. The gate is checked against the 20 recorded demo-script clips (10 per language).
- Output is native script (Devanagari / Tamil). Before keyword matching, normalisation does the following:
  - strips nukta and chandrabindu variants (ज़→ज, ँ→ं)
  - collapses ZWJ/ZWNJ
  - maps ASCII digits and Devanagari/Tamil digits to integers
  - lowercases any Latin text (code-mixed words such as "building" or "floor")

### 5.4 Read-back TTS (pre-recorded clips for stage; Android offline TTS first)

- **Build order (D18):** implement read-back with Android `TextToSpeech` using an explicitly offline `hi-IN` / `ta-IN` voice (`isNetworkConnectionRequired == false`), behind a `Speaker` interface. **TTS is the demo read-back for now:** recording Session B is deferred, so there is no T+16 clip target. If clips are recorded later, a clip player implements the same interface and replaces TTS phrase by phrase, and any missing clip falls back to TTS. The pre-demo checklist must confirm that the offline hi-IN and ta-IN voices are installed on the CMF Phone 2 Pro.

- **The normative clip list (file names, wording, ETA buckets) is `.plans/voice/recording-script.md`: 85 clips per language.** It supersedes the summary below. People and injured counts are whole phrases, and ETA uses buckets.
- Clips are 16 kHz mono WAVs per language, recorded by a native speaker in one quiet session. Summary:
  - cardinal numbers 0–14
  - "14 or more"
  - floor ordinals −2…15 + "ground" + "basement"
  - 11 crisis names
  - "people" / "injured" / "floor" connectors
  - "correct?"
  - "say again"
  - prompt clips
  - ACK clips: "message received", "rescue team acknowledged", "ETA N minutes" (numbers reused)
  - instructions 1–8
  - "trying again"
  - "case battery low"
- The read-back template skips unknown fields:
  - Hindi: `[N] लोग, [M] घायल, [ordinal] मंज़िल — सही?`
  - Tamil: `[N] பேர், [M] பேருக்கு காயம், [ordinal] மாடி — சரியா?`

### 5.5 Extraction rules (v0 vocabulary, to be validated against real ASR output by T+10)

The text is tokenised, then each field is matched with keyword windows of ±3 tokens. Rules:

**Crisis:** the first match in priority order fire > gas > flood > collapse > landslide > earthquake > cyclone > stampede > medical > trapped. Code 6 "trapped" is used only if nothing else matches.

| Code | Hindi | Tamil |
|---|---|---|
| 1 collapse | गिर गई, गिर गया, गिरी, ढह, मलबा, बिल्डिंग, इमारत | இடிந்து, இடிஞ்சு, இடிஞ்சிடுச்சு, விழுந்துச்சு, கட்டிடம், பில்டிங் |
| 2 flood | बाढ़, पानी भर, पानी बढ़, डूब | வெள்ளம், தண்ணி, தண்ணீர், மூழ்கி |
| 3 fire | आग, जल रहा, धुआं | தீ, நெருப்பு, புகை |
| 4 earthquake | भूकंप, भूचाल | நிலநடுக்கம் |
| 5 landslide | भूस्खलन, पहाड़ गिरा, मिट्टी धंस | நிலச்சரிவு, மண் சரிவு |
| 6 trapped | फंस, फँसे, निकल नहीं | மாட்டி, சிக்கி |
| 7 medical | दिल का दौरा, बेहोश, सांस नहीं | மாரடைப்பு, மயக்கம், மூச்சு இல்லை |
| 8 cyclone | तूफान, चक्रवात, आंधी | புயல், சூறாவளி |
| 9 stampede | भगदड़ | நெரிசல், கூட்ட நெரிசல் |
| 10 gas | गैस, बदबू | கேஸ், வாயு கசிவு |

**Numbers:**

| | Hindi | Tamil |
|---|---|---|
| Cardinals | एक दो तीन चार पांच छह छः सात आठ नौ दस ग्यारह बारह तेरह चौदह | ஒன்று ஒரு ஒருத்தர் இரண்டு ரெண்டு மூன்று மூணு நான்கு நாலு ஐந்து அஞ்சு ஆறு ஏழு எட்டு ஒன்பது பத்து |
| Ordinals (floors) | पहली दूसरी तीसरी चौथी पांचवीं छठी सातवीं आठवीं नौवीं दसवीं | முதல் இரண்டாவது மூன்றாவது மூணாவது நான்காவது நாலாவது ஐந்தாவது |

Digits are always accepted.

**Headcount (D21):**
1. An explicit number within 2 tokens of a people word (लोग, जन, आदमी, लोगों / பேர், பேரு, நபர், ஆளு) is the headcount, **including the speaker**.
2. Otherwise headcount = 1 + the number of distinct family words. Hindi: माँ/मां/मम्मी, पापा/पिता, बच्चा/बच्चे, बेटा, बेटी, दादी, दादा, नानी, नाना, पत्नी, पति, भाई, बहन. Tamil: அம்மா, அப்பா, குழந்தை, பையன், பொண்ணு, மகன், மகள், பாட்டி, தாத்தா, மனைவி, கணவர், அண்ணா, தம்பி, அக்கா, தங்கை.
3. An utterance with only "bachao" gives headcount 1.

**Injured:** the injury words are घायल, चोट, जख्मी, खून, हड्डी टूट, बेहोश / காயம், அடிபட்டு, ரத்தம், எலும்பு முறிவு, மயக்கம்.
1. An explicit number + injury word gives that number.
2. Otherwise, the number of distinct family words (or the speaker, via मुझे / मेरे / எனக்கு) within the window of an injury word.
3. An injury word with no attribution gives 1.
4. Negation (नहीं / नही / இல்லை / இல்ல within 2 tokens after the injury word, e.g. "कोई घायल नहीं") gives 0.
5. No injury word at all gives `0xF` (unknown).

**Floor:**
1. Ordinal or number + floor word (मंजिल, माला, फ्लोर / மாடி, தளம், ஃப்ளோர்).
2. Ground floor (ग्राउंड, भूतल / தரை தளம், கிரவுண்ட்) gives 0.
3. Basement (बेसमेंट, तहखाना / அடித்தளம், பேஸ்மென்ட்) gives −1.
4. Otherwise −16 (unknown).

**Yes / no:**

| | Hindi | Tamil |
|---|---|---|
| Yes | हाँ, हां, हा, जी, सही, ठीक | ஆமா, ஆமாம், சரி, ஆம் |
| No | नहीं, नही, ना, गलत | இல்லை, இல்ல, வேண்டாம், தப்பு |

Anything else counts as silence.

The demo utterances must extract exactly these fields:
- HI: "बचाओ! बिल्डिंग गिर गई, हम तीन लोग हैं, माँ घायल है, तीसरी मंज़िल।" → collapse, 3, 1, floor 3
- TA: "காப்பாத்துங்க! பில்டிங் இடிஞ்சிடுச்சு, நாங்க மூணு பேரு இருக்கோம், அம்மாக்கு காயம், மூணாவது மாடி." → collapse, 3, 1, floor 3

Extraction is pure Kotlin with no Android dependencies, so the tests run on the JVM. The test file has ≥30 transcripts per language with their expected fields, including the ASR misspellings we actually observe.

### 5.6 Urgency rule (D13, deterministic)

```
critical (3) if any:
  - a critical keyword: बेहोश, सांस नहीं, बहुत खून / மயக்கம், மூச்சு இல்லை, நிறைய ரத்தம்
  - crisis ∈ {fire, gas}
  - crisis == flood AND a "water rising" phrase (पानी बढ़ / தண்ணி ஏறுது)
  - (med_insulin OR med_cannot_walk) AND crisis ∈ {collapse, trapped, landslide, earthquake}
high (2) if any:
  - injured ∈ 1..14
  - crisis ∈ {collapse, trapped, landslide, earthquake, flood, cyclone, stampede, medical}
low (1) otherwise, for any SOS
unknown (0) only for beacons with no prior SOS
```

The demo is collapse + insulin (from the profile), which gives **critical**.

### 5.7 Voice medical profile (setup)

- The screen works during setup. The user picks a language, then speaks for ≤30 s ("मुझे शुगर है, इंसुलिन लेता हूँ, ब्लड ग्रुप O पॉज़िटिव…").
- The same extraction engine with a profile vocabulary fills blood group, age band, flags and allergen.
- The extracted values are **shown on screen for confirmation and can be edited** at setup.
- The profile is stored on the phone and written to the case as a PROFILE packet over BLE TX. The case caches it in NVS and does **not** transmit it over LoRa at setup.
- Setup also takes a GPS fix (stored as the last-known location) and sends SET_BARO_REF.

### 5.8 Voice feedback from STATUS

| State | What the phone says |
|---|---|
| 3 | "Message received by rescue team." |
| 4 | "Rescue team acknowledged", then "ETA N minutes" if `eta≠0xFF`, then the instruction clip. |
| 2 (first time) | "Trying again." |
| 6 | "Message not delivered yet; your case will keep calling for help." |

---

## 6. Firmware (Heltec WiFi LoRa 32 V3: ESP32-S3 + SX1262)

PlatformIO project in `firmware/` with two envs: `case` and `base`. Uses RadioLib. Links `packet/c` through `lib_extra_dirs`.

### 6.1 Base board (`env:base`)

- Always in RX. On RX, it prints an `RX` line for **every** packet, including bad CRCs, so the base can log them.
- Auto-ACK per §3.1, only if the packet is valid, `version==1` and the type is not ACK.
- Keeps a per-device sticky RESCUE_ACK table set by the serial `ACK` command (up to 32 entries).

### 6.2 Serial line protocol (base board ↔ laptop, 115200 8N1, `\n`-terminated ASCII)

Board → host:
```
HELLO trata-base fw=<ver> f=866000000 sf=9 bw=125
RX <32 hex uppercase> rssi=<int dBm> snr=<float dB> t=<board ms>
TXOK <dev 4hex> <seq> <level>          # an ACK went out
PONG
LOG <free text>
ERR <free text>
```
Host → board:
```
ACK <dev 4hex> <level 1|2> <eta 0-255> <instr 0-15>   # level 2 = sticky RESCUE_ACK for that device
ACKCLR <dev 4hex>
PING
```
The board ignores unknown lines and answers them with `ERR`.

### 6.3 Case (`env:case`)

- Modes: IDLE (BLE advertising, LoRa asleep) → DISASTER (relay + retries) → BEACON (§3.3, deep sleep between ticks when BLE is ignored or disconnected).
- The case keeps BLE alive in DISASTER mode. In BEACON-forced-dead mode it shuts BLE down to save power.
- LED:

| Pattern | Meaning |
|---|---|
| Slow blue blink (1 Hz) | Sending / waiting for ACK |
| Red blink | Retrying / no ACK for the last packet |
| Solid green for 3 s, then a green flash every 5 s | RECEIVED |
| Green double-flash | RESCUE_ACK |
| Off | IDLE |

### 6.4 Seq and NVS

The seq counter, cached last SOS body, cached PROFILE, last fix and baro reference are stored in NVS. The seq counter is written at most every 16 increments, and on boot it skips forward by 16. That limits flash wear and never reuses a seq.

### 6.5 Barometer (BMP390): stretch, gated

- floor = round((P_ref − P) / 0.37 hPa per floor), using ~3.2 m per floor.
- It is used only if the reading is stable (std dev below 0.05 hPa over 10 s).
- **Bench gate at T+20:** if drift over 30 min on a desk exceeds ±1 floor, the barometer code is removed and floor falls back to spoken / unknown.

### 6.6 Knock detector (INMP441 over I2S): D23

- 16 kHz mono, 10 ms frames. A rolling 1 s noise floor is computed in dB.
- A **knock** is a frame ≥15 dB above the floor with a rise time of 1 frame or less, followed by a decay of at least 6 dB within 50 ms.
- A **pattern** is ≥3 knocks within 4 s, with each gap between 150 ms and 1000 ms.
- Listening:
  - Fast tier: continuous.
  - Medium and Slow tiers: a 3 s window right before each beacon.
- `signs_of_life` stays at 1 for the next 2 beacons after a pattern, then returns to 0.
- On stage, the presenter knocks 3× on the table next to the case at ~22 s.

---

## 7. Base station (`base/`)

- **Process:** one Python 3.11 FastAPI app.
  - A serial thread (pyserial, port from the CLI / env, the sim pty accepted) parses lines and decodes with `packet/python`.
  - Each packet is written to SQLite, the victim state is updated, and a WebSocket broadcast goes to dashboards.
- **SQLite:**
  - `packets(id, rx_at, raw_hex, rssi, snr, board_t, crc_ok, version, type, device_id, seq, dup)`: every RX line, including invalid ones.
  - `victims(device_id PK, first_seen, last_seen, lat, lon, loc_first_seen_at, crisis, urgency, headcount, injured, floor, med_bits, phone_alive, signs_of_life, confirmed, last_type, profile_json, rescue_ack_level, eta, instr, operator_status)`
  - `acks(id, at, device_id, seq, level)` from `TXOK` lines.
- **Victim status line:**

| Last packet | Status shown |
|---|---|
| SOS / SOS_CONFIRMED | "Phone active" |
| BEACON with `phone_alive=1` | "Phone active · case following" |
| BEACON with `phone_alive=0` | **"Phone offline – case beacon active"** |

  No packet for more than 10 min shows "Signal lost (last heard Xm ago)". This is UI-only escalation and never touches the wire.
- **Location:** a pin at lat/lon. A sentinel fix shows a pin at the base location with a "Location unknown" badge. The card shows the location age, measured from `loc_first_seen_at` for the current coordinate.
- **Dashboard:** a single page, vanilla JS + Leaflet.
  - Tiles: an MBTiles file of Bengaluru (zoom 10–17), served locally.
  - The urgency-sorted queue shows critical first, then most recent.
  - Cards show: crisis label, "3 people · 1 injured · Floor 3", medical line from PROFILE (e.g. "Diabetic – needs insulin · O+"), ✓ "victim confirmed" badge, phone/beacon status, a 🫀 signs-of-life indicator, RSSI/SNR, and last-heard time.
  - An EN/HI label toggle.
  - An ACK panel per card: ETA field, instruction dropdown, and a "Send rescue ACK" button that sends `ACK <dev> 2 <eta> <instr>`. It shows the delivery state once `TXOK` level 2 is seen for that device.
- **Speech (D26):**
  - Piper speaks English (Hindi if the toggle is on and a Piper `hi_IN` voice works offline, to be verified at T+8).
  - Triggers: a new device's first SOS, an urgency increase, phone → forced beacon, signs of life 0→1, and confirmation arriving.
  - It does not speak on duplicates, ticks or unchanged updates. Utterances are queued one at a time, with a mute button.
  - Example: *"New SOS. Building collapse. Three people, one injured, floor three. Diabetic, needs insulin. Critical."* / *"Victim four-A-two-F: phone offline. Case beacon active. Signs of life detected."*

## 8. Simulator (`sim/`)

- A Python tool that creates a pty, prints its path and speaks the board side of §6.2 exactly. It reacts to `ACK`/`PING` the way the board does, emitting `TXOK` on the next simulated RX for that device.
- Scenarios are YAML or Python:

| Scenario | What it simulates |
|---|---|
| `demo30` | The exact 30 s stage sequence, using the §2.8 vectors with live timing |
| `crowd20` | 20 victims across the city |
| `retries` | Duplicate seqs |
| `badcrc` | Corrupted packets |
| `version2` | Unsupported version |
| `beacon_gap` | Silence longer than 10 min to trigger "signal lost" |
| `no_fix` | Sentinel location |

- Flags: `--speed`, `--loop`.
- **Stage fallback:** the base starts with `--port $(sim demo30)`. The dashboard shows a small "SIM" tag only when `TRATA_DEV=1`. *(Decision for presenters: say aloud that it's a replay if we fall back to it.)*

## 9. Stage plan and failure modes

| Risk | Mitigation |
|---|---|
| Hall noise breaks ASR | A lavalier/close-talk mic into the phone's USB-C/3.5 mm. VAD end-of-speech tuned at the venue. |
| ASR misrecognises | A hidden gesture (volume-down ×3 on the mirror screen) feeds a **golden clip** (a pre-recorded demo utterance) through the *same* pipeline. |
| No GPS fix indoors | Pre-demo, open the app near a window in airplane mode to get a fix (GPS works in airplane mode). The last-known fix is persisted (D1). The checklist confirms the pin shows. |
| 2.4 GHz crowding breaks BLE | Keep the phone and case within 30 cm. Auto-reconnect. A STATUS read on reconnect resyncs state. |
| LoRa interference or a dead board | Spare Heltec pre-flashed. If it's still dead, switch the base to sim `demo30`. |
| Phone still alive at the "phone dead" beat | Long-press (D15) plus force-stop of the app. |
| Signs-of-life false positive or negative | The knock pattern is deliberate. The presenter knocks visibly. |
| Base TTS too slow or stuck | Speech runs on its own queue thread and never blocks the UI. Mute button. |
| Total failure | Backup video recorded by T+30. |

Pre-demo checklist:
- Airplane mode is ON on the phone and the laptop.
- Offline Google TTS voices for Hindi and Tamil are installed on the phone (Settings → Text-to-speech → Google → Install voice data), and read-back works in airplane mode.
- Battery optimisation is OFF for Trata on the phone (Settings → Apps → Trata → Battery → Unrestricted). Nothing OS can otherwise kill the armed foreground service.
- The case LiPo is charged and the spare board is flashed.
- The base `HELLO` line shows sf=9.
- `demo30` sim run once.
- Last-known fix present.
- Profile loaded (diabetic + insulin, O+).
- Volume levels checked.
- Lavalier mic attached.
- The base DB is reset (`base/reset_db.py`).

Every fallback is rehearsed at least 3×.

---

## 10. Test plan

| Layer | Test |
|---|---|
| packet | Python (pytest), Kotlin (JUnit on the JVM) and C (host gcc + a tiny runner) all load `packet/vectors/v1.json`. C gets it through a generated `vectors.h` (made by `packet/tools/gen_c_vectors.py`, committed). Round-trip, every invalid case, every encode clamp, and the CRC check value. `make -C packet test` runs all three. A GitHub Actions workflow runs it on every PR. |
| extraction | JVM tests: ≥30 transcripts per language, including the two demo utterances, negations, digits, code-mixed words and observed ASR errors. |
| app pipeline | An instrumented test feeds the 20 recorded WAVs and asserts the fields and the latency ≤3 s on the demo phone. The log is saved. |
| BLE | Manual script: write each §2.8 SOS vector with `device_id=0`, then check that STATUS notifies arrive and the stamped bytes come out over LoRa (watch the base `RX` lines). |
| firmware | Host-compiled unit tests for the knock detector (fed recorded PCM fixtures) and the beacon scheduler (fake clock). Bench: 100 SOS sends at 3 m, count ACKs (expect ≥98). Battery current measured in each tier. |
| base | pytest against sim scenarios. Checks dedup, a duplicate still ACKed, the victim state machine, speech triggers fired once each, the sentinel location rendering, and that bad CRCs are stored but not shown. |
| end-to-end | The `demo30` live run in airplane mode, **20 consecutive runs logged** (pass/fail + reason) in `.plans/reliability-log.md`. The gate is ≥19/20 before the feature freeze. |

---

## 11. Workstream plans and integration checkpoints

### Model assignments

| Workstream | Model | Setting |
|---|---|---|
| 1. Packet + protocol (build first) | Claude Opus 5.5 | Effort: high |
| 2. Phone app (Android) | Gemini 4 Carbon | Thinking: highest |
| 3. Case firmware (ESP32 + LoRa) | Gemini 4 Hydrogen | Thinking: high |
| 4. Base station (dashboard + serial, incl. sim) | Gemini 4 Hydrogen | Thinking: high |
| Cross-review of Claude's code, before every merge | Gemini 4 Hydrogen | Medium |
| Cross-review of Gemini's code, before every merge | Claude Sonnet 5.5 | Medium |
| Interview / spec (done) | Claude Opus 5.5 | High |

The merge order is **packet → sim+base → app → firmware → full airplane-mode demo**, with a cross-model review before every merge.

### 11.1 packet (Claude Opus 5.5, high effort, this branch, first): T+0 → T+3

1. Commit this spec.
2. `packet/vectors/v1.json`: every §2.8 vector, plus the invalid and encode-only cases. Generated by `packet/tools/make_vectors.py` (the reference encoder) and then frozen.
3. `packet/python/trata_packet/`: dataclasses for `VictimPacket`, `ProfilePacket` and `AckPacket`, plus `encode()`, `decode() → (packet | DecodeError{LENGTH, CRC, VERSION, TYPE, FIELD})`, `crc8()` and enums for type, crisis, urgency, blood group, age band, med flags and instruction. Packaged so `base/` and `sim/` can install it with `pip install -e packet/python`.
4. `packet/c/trata_packet.{h,c}`: C99, no malloc, explicit shifts. Builds on the host and the ESP32. `packet/c/test/` runner.
5. `packet/kotlin/src/…/TrataPacket.kt`: a single file with no dependencies. The app consumes it through a Gradle `srcDir`. JUnit tests read `v1.json` from the repo path.
6. `packet/Makefile` (`test` target) and `.github/workflows/packet.yml`.
7. **Checkpoint CP0 (T+3), "packet locked":** all three languages pass all the vectors. Merge to `main`.

### 11.2 base + sim (Gemini 4 Hydrogen, high thinking): T+3 → T+14

| Window | Work |
|---|---|
| T+3–6 | `sim/` pty + `demo30`, `retries`, `badcrc`. |
| T+3–8 | Serial reader → SQLite → victim state machine → WebSocket. pytest against sim. |
| T+8–12 | Dashboard (Leaflet + MBTiles of Bengaluru, cards, queue, EN/HI toggle, ACK panel). |
| T+10–13 | Piper speech queue. Verify an offline `hi_IN` voice. |

**CP1 (T+14):** `sim demo30` → dashboard shows the exact demo card, speaks both lines, ACK button emits a correct `ACK` line. Merge.

### 11.3 app (Gemini 4 Carbon, highest thinking): T+3 → T+18

| Window | Work |
|---|---|
| T+3–5 | Project skeleton, armed foreground service, setup flow (language, profile recording UI, GPS fix, case pairing), mirror screen. |
| T+3–7 | **ASR spike:** IndicConformer hi/ta → ONNX int8 → sherpa-onnx on the demo phone. **Go/no-go at T+7** (§5.3). |
| T+3–8 | Extraction + urgency in pure Kotlin with JVM tests (in parallel with the spike). |
| T+6–10 | Record ~70 clips per language. Clip-concatenation player. |
| T+8–12 | Full voice flow (§5.2) with a **loopback transport**, which shows the packet hex on the mirror screen when no case is present. |
| T+12–16 | BLE client against the case GATT (§4), heartbeat, STATUS → voice feedback (§5.8). |
| T+14 | **CP2:** in airplane mode, a spoken demo sentence produces the correct packet hex on the mirror screen in ≤3 s, in both languages. |
| T+16–18 | Golden-clip gesture, power ×3 trigger (best effort). |

Merge after CP3.

### 11.4 firmware (Gemini 4 Hydrogen, high thinking + human at the bench): T+3 → T+24

| Window | Work |
|---|---|
| T+3–6 | `env:base`: RX → `RX` lines, auto-ACK, `ACK`/`ACKCLR`/`PING`. `env:case`: TX of a fixed vector + RX window. |
| T+6 | **Radio checkpoint:** the case's fixed packet shows up on the base laptop as an `RX` line and the case logs an ACK. Bench: 100 sends. |
| T+6–12 | Case BLE GATT (§4), stamping ID and seq, retries (§3.2), LED. |
| T+12–18 | Beacon scheduler (§3.3), button gestures, NVS (§6.4), deep sleep, PROFILE caching. |
| T+14–20 | Knock detector (§6.6), with host tests on recorded PCM. |
| T+18–20 | Barometer, **gated** (§6.5). Cut if it fails. |

**CP3 (T+20):** phone → BLE → case → LoRa → base → auto-ACK → LED green + phone speaks "received". Long-press → "Phone offline – case beacon active". Knock → signs of life. Merge.

### 11.5 Integration and stage: T+20 → T+36

| Time | Milestone |
|---|---|
| T+20–24 | **CP4:** the full 30 s demo in airplane mode, 5 runs in a row. |
| T+24 | **Feature freeze.** Stretch items (wake word, fall detection, rescuer finder) are cut unless CP4 passed by T+22. |
| T+24–30 | 20-run reliability log. Fix the top failure causes. Rehearse every fallback 3×. |
| T+30 | Record the backup video. Pitch deck (roadmap slide carries the out-of-scope list from the brief, plus the CANCEL type). |
| T+30–36 | Buffer, sleep, venue tuning (VAD threshold, knock threshold, TX power). |

---

## 12. Open items (need an owner before T+3)

1. ~~Demo phone~~ **Resolved: CMF Phone 2 Pro** (MediaTek Dimensity 7300 Pro, 8 GB RAM; the "+2 GB" is virtual RAM on storage and is not counted). Upper-mid-range, so the T+7 ASR gate is a real check, not a formality. Keep Whisper via sherpa-onnx ready as fallback A.
2. ~~LiPo capacity~~ **Resolved: 500 mAh** (see §3.3 for the battery target).
3. ~~Demo city~~ **Resolved: Bengaluru.** §2.8 vectors use 12.9716 N, 77.5946 E. Swap in the exact venue coordinate if needed and regenerate the vectors before CP0.
4. ~~Tamil speaker~~ **Resolved: a native Tamil speaker is available** to record the Tamil clips (§5.4) and check the Tamil vocabulary (§5.5) and the T-sentences. **A native Hindi speaker is also available** for the Hindi clips and the Hindi vocabulary and H-sentence check.
5. Whether to implement CANCEL (type 6) or leave it reserved. Default: reserved.
6. Who presents and who operates the base during the demo (the operator clicks the rescue ACK).
