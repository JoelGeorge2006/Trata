# Hand-off: firmware (Claude Opus 5.5, high effort, plus a human at the bench)

Paste everything below the line into the `case-firmware` worktree's agent. Run it on **Opus 5.5 at high effort** (`/model`, `/effort high`).

---

You are writing the firmware for **Trata**, an offline, voice-first disaster SOS system for India, built for a 24–36 h hackathon. There are two boards, both **Heltec WiFi LoRa 32 V3** (ESP32-S3 + SX1262):

- **The case**, which is clipped to the victim's phone. It relays the phone's SOS over LoRa. When the phone is dead, it keeps beaconing on its own and listens for knocks as a signs-of-life signal.
- **The base board**, connected to the rescuers' laptop over USB. It receives packets, auto-acknowledges them inside the case's RX window, and forwards everything to the laptop as text lines.

A human works the bench with you: wiring, flashing, holding the radio, reading the serial monitor. Ask them for anything physical, and say exactly what to wire or measure.

## Where you are

- Repo: `github.com/JoelGeorge2006/Trata`. Your worktree and branch: `case-firmware`.
- **Before you start:** if PR #1 (CP0) is merged, run `git merge origin/main`. Otherwise run `git merge origin/packet-protocol`. **Merge, do not rebase.**

## Read first

1. `.plans/trata-v1-spec.md`:
   - §0 (constraints) and §2 (packet: you send and receive it)
   - **§3 (LoRa, ACK timing, retries, beacon tiers)**
   - **§4 (BLE GATT, buttons, liveness)**
   - **§6 (firmware, yours)**
   - §9 (stage plan), §10 (firmware test row), §11.4 (your timeline)
2. `packet/README.md` and `packet/c/trata_packet.h`. **Use this library for every byte you send or parse.**

## Hard rules

- **Use `packet/c` and never hand-pack bytes.** Link it with PlatformIO `lib_extra_dirs = ../packet` (or a symlink into `lib/`). Do not edit `packet/`. Library bugs go in your PR description, and wire changes follow spec §2.9.
- The radio parameters are locked (spec §3) and must match on both boards: **866.0 MHz, SF9, BW125, CR 4/5, sync word 0x12 (private), preamble 8, explicit header, CRC on, 14 dBm**. Print them in the base board's `HELLO` line.
- The serial protocol is spec §6.2, **character for character**. The base laptop (Gemini) and `sim/` are built against the same text. If the board and sim disagree, the spec wins.
- Timing is the product: RX window 600 ms after TX; the base board waits 40 ms after RX, then sends the ACK; retries at +2, +4, +8 and +16 s with jitter; beacon tiers 5 s → 30 s → 120 s, plus the ACK tier rules in §3.3. Write the scheduler as **plain C/C++ with an injected clock** so it can be unit-tested on the host (`pio test -e native`).
- Don't change the spec on your own. Note questions in the PR and pick the conservative reading.

## Project layout

`firmware/` is a PlatformIO project with envs `base`, `case` and `native` (host unit tests), using RadioLib.

Heltec V3 SX1262 pins (verify against the board's pinout before relying on them): NSS 8, SCK 9, MOSI 10, MISO 11, RST 12, BUSY 13, DIO1 14. `Vext` (GPIO 36) powers the OLED and external rail.

Choose free GPIOs for the button, RGB LED, BMP390 (I2C) and INMP441 (I2S). Write a wiring table in `firmware/WIRING.md` **before** the human wires anything.

## Order of work (spec §11.4)

| Time | Work |
|---|---|
| T+3–6 | `env:base`: RX → `RX` lines for every packet (including bad CRCs), auto-ACK per §3.1, `ACK` / `ACKCLR` / `PING` handling, a sticky RESCUE_ACK table. `env:case`: TX of the `demo_sos` vector + the 600 ms RX window. |
| **T+6** | **Radio checkpoint.** The case's packet appears on the laptop as an `RX` line, the case logs the ACK, and 100 sends at 3 m give ≥ 98 ACKs. Log the result in the PR. |
| T+6–12 | Case BLE GATT (§4: UUIDs, TX write-with-response with ATT error `0x80` on an invalid frame, STATUS notify (9 bytes), CONTROL opcodes), `trata_stamp` of phone packets, the retry policy, the LED patterns (§6.3). |
| T+12–18 | Beacon scheduler (§3.3), button gestures (short / 2 s long / 8 s very long, §4), NVS (§6.4: seq skip-forward by 16 on boot), deep sleep, PROFILE caching and sending it after the first beacon, the last fix cached from phone packets. |
| T+14–20 | Knock detector (§6.6: ≥ 3 knocks in 4 s, gaps 150–1000 ms, each ≥ 15 dB over the rolling floor; sticky for 2 beacons), with **host tests on recorded PCM fixtures**. Ask the human to record knocks plus hall noise. |
| T+18–20 | Barometer **only if the gate passes** (§6.5: more than ±1 floor of drift in 30 min → delete it). |
| **T+20** | **CP3**, integrated with the app: phone → BLE → case → LoRa → base → auto-ACK → LED green + the phone says "received". A long-press shows "Phone offline – case beacon active" on the dashboard. Knocks set signs of life. |

## Bench measurements to record (in `firmware/BENCH.md`)

- ACK success over 100 sends
- the time from case TX done to ACK received
- current in each beacon tier, including deep-sleep current, to turn into days on the **500 mAh** demo LiPo (spec §3.3 target: at least 5 days in the Slow tier)
- barometer drift over 30 min
- knock detector true and false positives, with hall noise playing

Measure, don't estimate. The pitch only makes claims we measured.

## Working rules

- Commit small. **Push to `case-firmware` after every green commit** (host tests passing, and the build passes for both envs). Never push to `main` or force-push.
- When CP3 passes, open a PR into `main` titled `CP3: case + base board firmware` with `BENCH.md`, the host test output and a short video of the LED going green. It merges **last** (base → app → firmware), after review by a different model. **Never merge it yourself.**
- When you finish or get blocked, report: what works (with bench evidence), what doesn't, spec questions, and the next step.
