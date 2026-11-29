# Trata implementation plan v2: internet path + case for the extreme case

Replaces spec §11 from now on. Source of truth for behaviour: `.plans/trata-v1-spec.md` (with PR #6: §0, D29–D32, §4.5).

## Where we are

| Workstream | Owner | State |
|---|---|---|
| packet | Claude Opus | ✅ Done, merged (PR #1). The wire format is unchanged by v2. |
| base + sim | Gemini | 🟡 PR #4 open |
| app | Claude Sonnet | 🟡 PR #5 open |
| firmware | Gemini 4 Hydrogen (PR #3) | ⬜ Not started |
| spec v2 (internet path) | Claude Opus | 🟡 PR #6 open |

## The two demo paths

```
Part 1, network ON:   speak → phone ASR/extract → HTTP POST /api/packet → base card + ACK in the HTTP reply → phone speaks "received"
                      (phone also writes the SOS to the case over BLE with NET_MODE=1: cache only, no LoRa)
Part 2, phone "dead": long-press the case → case beacons over LoRa with the cached SOS → base: "Phone offline – case beacon active"
                      → knock → signs of life → LED green
```

New 30 s demo script:

| Time | What happens |
|---|---|
| 0–8 s | Speak (network on) |
| 8–13 s | Read-back, then "Haan" |
| 13–18 s | Card + spoken alert on the base, delivered **over the internet** (the dashboard shows the "via internet" badge) |
| 18–24 s | Phone out of the case ("dead") + long-press |
| 24–30 s | "Phone offline – case beacon active – signs of life"; the LED turns green |

## Order of work

**Step 0: Merge PR #6** (the user). It unblocks everyone.

**Step 1: Base (Gemini, PR #4), first to merge.**
1. Finish and review PR #4 as it is (serial + sim). Merge it.
2. Follow-up PR `base: internet ingest`:
   - `POST /api/packet {hex}` → decode with `packet/python` → the same pipeline as serial → reply `{ack: <hex>}`. The ACK is RECEIVED, or a queued RESCUE_ACK.
   - `GET /api/ack/<dev>` → the latest ACK hex, or 204.
   - Store `source=net` (no RSSI). Dedup key is `(device_id, type, seq, source)`.
   - On the card: a "via internet" or "via LoRa" badge. A card showing net first and then a LoRa beacon is the demo moment.
   - Bind to `0.0.0.0` and show the LAN URL on the dashboard, so it's easy to type into the phone.
   - Add a `sim` scenario `net_then_dead` (an HTTP SOS, then serial beacons for the same device).
   - **Done when:** `curl -X POST …/api/packet -d '{"hex":"114A2F…"}'` puts the demo card up and returns the ACK hex; `sim net_then_dead` shows the full demo on the dashboard.

**Step 2: App (Sonnet, PR #5).**
1. Finish and review PR #5 as it is (voice pipeline, CP2). Merge after the base.
2. Follow-up PR `app: internet path`:
   - Base URL field at setup, with a "test connection" button.
   - `NetSender`: `ConnectivityManager` reports a validated network → POST, 3 s timeout, decode the ACK, speak it.
   - On failure, fall back to `BleSender`.
   - Poll `/api/ack` every 15 s while in disaster mode.
   - Send `NET_MODE` to the case (`0x05`) on every path switch, and always write SOS/PROFILE to the case over BLE.
   - `device_id` comes from pairing (D31). A seq counter is persisted on the phone.
   - Mirror screen shows the current path (Internet or Case).
   - **Done when:** network on → the demo card on the base in ≤ 5 s from end of speech; Wi-Fi off mid-flow → the same message goes through BLE (logged).

**Step 3: Firmware (Gemini 4 Hydrogen + a human at the bench).** Unchanged from `.plans/handoffs/firmware.md`, plus:
- CONTROL `0x05 NET_MODE`: when it's 1, TX writes are cached only and not sent over LoRa. A lost heartbeat or a long-press clears it.
- Host test: SOS in NET_MODE=1 → no TX; long-press → a beacon carries the cached SOS body.
- **Priority for the demo:** the base board RX/ACK + the case's beacon mode + long-press + knock. The phone → BLE → LoRa relay is now only the fallback path, so it is second priority.

**Step 4: Integration (everyone).**
1. Part 1 alone: phone + base on one hotspot. 10 runs.
2. Part 2 alone: case + base board. 10 runs.
3. The full 30 s script, **20 runs logged** in `.plans/reliability-log.md`. Gate: ≥ 19/20.

## Stage setup (new)

- Bring a **dedicated phone hotspot or travel router**. Never rely on venue Wi-Fi. The base laptop and the demo phone join it.
- Fallbacks, in order:
  1. The internet send fails → the app falls back to LoRa automatically. The demo continues; say so aloud.
  2. Base problems → `sim net_then_dead`.
  3. Backup video.
- Pre-demo checklist additions:
  - Hotspot on.
  - Base URL tested from the phone ("test connection" turns green).
  - Battery optimisation off.
  - Offline TTS voices installed.

## Roadmap slide (not built)

- A public relay server, so the internet path works without a shared LAN.
- HMAC per device on the internet path.
- SMS fallback.
- Mesh relays.
