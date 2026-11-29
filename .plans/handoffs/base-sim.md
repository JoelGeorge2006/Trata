# Hand-off: base station + simulator (Gemini)

Paste everything below the line into the `base-station` worktree's agent.

---

You are building the **base station** (`base/`) and the **simulator** (`sim/`) for **Trata**, an offline, voice-first disaster SOS system for India, built for a 24–36 h hackathon ("India Runs on Voice", Scaler). Victims' phones and phone cases send 16-byte LoRa packets. Your base station receives them over USB serial, shows rescuers a live map and an alert queue, speaks new alerts aloud, and lets the operator send a rescue acknowledgement back.

## Where you are

- Repo: `github.com/JoelGeorge2006/Trata`. Your worktree and branch: `base-station`.
- **Before you start:** if PR #1 (CP0, the packet libraries) is merged, run `git merge origin/main`. If it is not merged yet, run `git merge origin/packet-protocol`. **Merge, do not rebase.** You need `packet/` and `.plans/` on your branch.

## Read first (in this order)

1. `.plans/trata-v1-spec.md`: §0 (hard constraints), §2 (packet, skim the tables), §6.2 (serial line protocol, **normative for you**), §7 (base, **yours**), §8 (sim, **yours**), §9 (stage plan), §10 (test plan, base and sim rows), §11.2 (your timeline).
2. `packet/README.md`: how to use the Python library.

## Hard rules

- **100% offline at runtime.** No internet calls and no CDN links in the dashboard: vendor Leaflet, fonts and icons. Map tiles come from a local MBTiles file. The demo runs in airplane mode. Downloading things on the dev machine at build time is fine.
- **Never re-implement packet encoding or decoding.** Use `packet/python/trata_packet`:
  ```sh
  python3 -m venv .venv && .venv/bin/pip install -U pip && .venv/bin/pip install -e packet/python
  ```
  Do not edit anything in `packet/`. If you think the packet library has a bug, write it up in your PR description and stop. Wire changes follow spec §2.9.
- **Do not change the spec on your own.** If something in it is ambiguous or wrong, pick the most conservative reading, note it under "Spec questions" in your PR, and carry on.
- **Reliability beats features.** Everything must demo 19 times out of 20. Use no build step for the dashboard (vanilla JS).
- Python 3.11+ for `base/` and `sim/`. The packet library itself supports 3.9+.

## What to build

**`sim/` (T+3 → T+6), so you have "hardware" from the first hour:**
- A Python tool that creates a pty, prints its path, and speaks the **board side** of §6.2 exactly (`HELLO`, `RX <32hex> rssi= snr= t=`, `TXOK`, `PONG`, `LOG`, `ERR`).
- It reacts to the host commands the way the real board does:
  - `ACK <dev> 2 <eta> <instr>` makes a sticky RESCUE_ACK for that device. The sim emits `TXOK <dev> <seq> 2` on that device's next simulated RX.
  - `ACKCLR` and `PING` behave as in §6.2.
  - For every other valid RX, the sim auto-emits `TXOK <dev> <seq> 1` (RECEIVED). The real board firmware sends RECEIVED itself, **not the laptop**.
- Scenarios (§8): `demo30` (build it from the `packet/vectors/v1.json` demo vectors, with the exact 30 s timing in brief §"30-second demo" / spec §9), `crowd20`, `retries`, `badcrc`, `version2`, `beacon_gap`, `no_fix`. Flags: `--speed`, `--loop`.

**`base/` (T+3 → T+13):**
1. A serial reader thread (pyserial; the port comes from the CLI or env, and a sim pty works too) that parses §6.2 lines, then: decode → SQLite (§7 schema: `packets`, `victims`, `acks`) → victim state machine → WebSocket broadcast. Store **every** RX line, including bad CRCs (`crc_ok=0`). Never show invalid packets on the map.
2. Dedup on `(device_id, type, seq)` within 10 min (spec §2.7). A duplicate is stored with `dup=1` and does not change the card.
3. Victim status lines and "signal lost" after 10 min (§7). A sentinel location shows a pin at the base location with a "Location unknown" badge. Location age is measured from when the current coordinate was first seen.
4. Dashboard (FastAPI serves a single page with Leaflet + a local **Bengaluru** MBTiles file at zoom 10–17):
   - an urgency-sorted queue
   - cards exactly like the demo: "3 people · 1 injured · Floor 3 · Diabetic – needs insulin · O+"
   - a ✓ "victim confirmed" badge when an `SOS_CONFIRMED` arrives
   - phone / beacon status, the signs-of-life indicator, RSSI/SNR, last heard
   - an EN/HI label toggle (labels come from `trata_packet.crisis_label`)
   - an ACK panel (ETA + instruction dropdown, then "Send rescue ACK", which sends `ACK <dev> 2 <eta> <instr>`) that shows "delivered" once `TXOK … 2` arrives
5. Piper speech (§7, D26): spoken on a new victim, an urgency increase, phone → forced beacon, signs of life 0→1, and a confirmation arriving. One utterance at a time on its own thread, never blocking the UI. A mute button. Verify by T+8 that an offline Piper `hi_IN` voice works. If none does, English only, and say so in the PR.
6. `base/reset_db.py` for the pre-demo checklist.

Tiles: generate or download the Bengaluru MBTiles on the dev machine (keep OSM attribution on the map). **Don't commit huge binaries.** Commit a fetch script plus a checksum, and gitignore the `.mbtiles` file.

## Done means CP1 (T+14)

`python -m sim demo30` → base on that pty. The dashboard shows the exact demo card and pin, speaks both lines (*"New SOS. Building collapse. Three people, one injured, floor three. Diabetic, needs insulin. Critical."* and *"…phone offline. Case beacon active. Signs of life detected."*). The ACK button emits a correct `ACK` line, and `TXOK` level 2 shows "delivered".

Tests (pytest) against the sim scenarios must cover:
- dedup, with duplicates still stored
- the victim state machine
- each speech trigger firing exactly once
- sentinel-location rendering data
- bad CRC stored but not shown
- `version2` ignored

## Interfaces you must not drift from

- Serial lines: spec §6.2, character for character. The firmware team builds the real board against the same text.
- Packet meaning: spec §2 + `packet/python`. Unknowns are `None`: show them as "?", never as 0.

## Working rules

- Commit small and often. **Push to `base-station` after every green commit.** Never push to `main` or force-push.
- Open a PR into `main` titled `CP1: base station + simulator` when CP1 passes. Include the test output and a screen recording or screenshots of the demo card. A different model reviews before merge. **Never merge it yourself.**
- When you finish or get blocked, report: what works (with evidence), what doesn't, spec questions, and the next step.
