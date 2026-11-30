# base/: Trata base station (and `sim/`)

The rescuer's laptop. It reads the base board's serial lines (spec §6.2), stores every packet in SQLite, keeps one card per victim, speaks new alerts aloud and sends the operator's rescue ACK back to the board. It is **100% offline at runtime**: the map tiles, Leaflet, the map renderer and the Piper voices are all local files.

Spec: [`../.plans/trata-v1-spec.md`](../.plans/trata-v1-spec.md) §6.2, §7, §8.

## Setup (dev machine, with internet, once)

Python 3.11+ (tested on 3.14 locally and on 3.11 and 3.13 in CI).

```sh
python3 -m venv .venv && .venv/bin/pip install -U pip
.venv/bin/pip install -e packet/python -r base/requirements-dev.txt
brew install pmtiles                 # only for the tile fetch
base/tiles/fetch_tiles.sh            # ~36 MB Bengaluru MBTiles, checksum verified
base/voices/fetch_voices.sh          # Piper en_US + hi_IN voices (~63 MB each)
```

Neither the `.mbtiles` nor the `.onnx` voices are committed (see `.gitignore`).

## Run

```sh
# against the simulator (it prints its pty path and detaches when captured like this)
.venv/bin/python -m base --port "$(.venv/bin/python -m sim demo30)" --open

# against the real Heltec base board
.venv/bin/python -m base --port /dev/cu.usbserial-0001 --open
```

The dashboard is at <http://127.0.0.1:8000/>. The board is at 115200 8N1. The base sends `PING` on connect and every 10 s. The simulator waits for that first line before it starts the scenario, so the 30 s demo always starts when the base is ready.

| Option / env | Meaning |
|---|---|
| `--port` / `TRATA_SERIAL` | Serial device or sim pty. Reconnects every second if it goes away. |
| `--http` / `TRATA_HTTP_PORT` | Dashboard port (default 8000). |
| `--db` / `TRATA_DB` | SQLite file (default `base/trata.db`). |
| `--speech` / `TRATA_SPEECH` | `auto` (Piper, else macOS `say`, else silent), `piper`, `say` or `none`. |
| `--base-lat --base-lon` / `TRATA_BASE_LAT/LON` | Where "Location unknown" pins are drawn (default 12.9784, 77.6408). |
| `TRATA_DEV=1` | Shows the small **SIM** tag when the board's HELLO says `fw=sim-…`. |

Stop a detached simulator with `pkill -if "python -m sim"` (`-i`: on macOS the process is called `Python`). Its log is `$TMPDIR/trata-sim.log`.

## SMS path: mobile network, no internet

When the victim's phone has signal but no data, the app sends the SOS as one SMS to the responder number (`app/API.md`, "SMS fallback"). The base turns it into a card marked **✉ via SMS** and speaks *"New SOS by SMS. Building collapse. Three people, …"*. It then replies by SMS, and the phone speaks each reply:

| Base sends | When |
|---|---|
| `TRATA RCVD <id6> …` | Automatically, on the first copy of an SOS (a retried copy is silent) |
| `TRATA ACK <id6> ETA15 I1 …` | Operator presses **Send rescue ACK by SMS** |
| `TRATA CLOSED <id6> resolved` | Operator presses **Close SOS** |

How SMS reaches the laptop (all offline):
1. **A GSM modem** (SIM800 / SIM7600 / USB dongle) holding the responder SIM: `--sms-port /dev/cu.usbserial-XXXX`. It uses AT text mode, receives with `+CMT` plus a `CMGL` poll every 10 s, and sends with `CMGS`. The header shows the modem signal.
2. **An SMS-forwarder Android phone** holding the responder SIM, on the same hotspot. Run the base with `--host 0.0.0.0 --sms-token <secret>` and point the forwarder's webhook at `POST http://<laptop-ip>:8000/api/sms/inbound?token=<secret>`. It takes JSON or form fields `text|message|msg|body` and `sender|from|phone|number`.
3. **By hand:** paste the SMS into the dashboard's SMS box. Without a modem, each reply is shown with a **Copy** button, to send from the responder phone.

Try it without hardware: `python -m base --port "$(python -m sim demo30)" --sms-port "$(python -m sim.modem)"`.

## Simulator

```sh
.venv/bin/python -m sim --list
.venv/bin/python -m sim demo30 [--speed 4] [--loop] [--no-wait] [--foreground]
```

| Scenario | What it plays |
|---|---|
| `demo30` | SOS at 6 s, SOS_CONFIRMED at 12 s, forced-dead beacon with signs of life at 22 s, PROFILE at 22.6 s, then fast-tier beacons every 5 s for 60 s and 30 s beacons to 10 min. These are the exact `v1.json` demo vectors; the later beacons are encoded from them with `trata_packet`. |
| `crowd20` | 20 victims across Bengaluru (one with no fix), some confirmations, profiles and dead-phone beacons |
| `retries` | Byte-identical SOS / SOS_CONFIRMED / PROFILE retries at +2, +4, +8, +16 s |
| `badcrc` | Bit flips, 15- and 17-byte frames, a reserved type, and one valid SOS |
| `version2` | Version 2 and version 0 packets |
| `beacon_gap` | A beacon device goes quiet for 10.5 min, then comes back (try `--speed 60`) |
| `no_fix` | Sentinel locations |

The simulated board does what §3.1 and §6.1 say the real one does: it auto-ACKs every valid, version-1, non-ACK packet (duplicates included) with `TXOK <dev> <seq> 1`. After `ACK <dev> 2 <eta> <instr>` it answers `TXOK <dev> <seq> 2` for that device until `ACKCLR`. `PING` → `PONG`, anything else → `ERR …`. With `--loop`, each repeat shifts the seqs by 32 so the base does not drop the replay as duplicates.

## How it works

```
serial thread ─ line ─▶ Engine.handle_line ─▶ SQLite (packets, victims, acks)
                                   │                  │
                                   ├─▶ SpeechQueue (own thread, Piper → afplay)
                                   └─▶ WebSocket push of the full queue ─▶ dashboard (vanilla JS + Leaflet)
dashboard "Send rescue ACK" ─▶ POST /api/ack ─▶ "ACK 4A2F 2 15 1" on the serial port
```

| File | Role |
|---|---|
| `engine.py` | §6.2 parser. Decodes with `trata_packet`, applies dedup (§2.7) and the victim state machine, and fires the speech triggers. |
| `render.py` | Card text (EN/HI), status line, sentinel location, spoken phrases |
| `db.py` | §7 schema |
| `speech.py` | Utterance queue, one at a time, mute |
| `serial_link.py` | pyserial thread, reconnect, PING |
| `server.py` | FastAPI: `/`, `/ws`, `/api/state`, `/api/ack`, `/api/ackclr`, `/api/mute`, `/api/lang`, `/tiles/z/x/y` |
| `tiles.py` | MBTiles reader |
| `reset_db.py` | Pre-demo reset |

State rules worth knowing:
- **Every** RX line is stored, including bad CRCs, wrong lengths, other versions and reserved types. Only packets that decode cleanly change a card. Device IDs `0000` and `FFFF` never make a card.
- Dedup key `(device_id, type, seq)`: a repeat within 10 min of the first accepted copy is stored with `dup=1` and changes nothing.
- A BEACON never erases a known value with "unknown" (for example after an NVS wipe on the case). An SOS / SOS_CONFIRMED replaces the content.
- A new SOS clears ✓ "victim confirmed" (the corrected content has not been read back yet). SOS packets do not touch signs of life, which is a case-only observation.
- A sentinel or out-of-range coordinate keeps the last good coordinate. With no good coordinate ever, the pin sits at the base with a "Location unknown" badge. The location age counts from when the current coordinate was first seen.
- "Signal lost (last heard Xm ago)" after 10 min of silence. It is computed at render time and refreshed every 5 s.

Speech triggers, at most one utterance per packet:
- a new device's first SOS / SOS_CONFIRMED / BEACON
- the first SOS from a device known only from beacons so far (the whole SOS is read out)
- an urgency increase
- phone → forced beacon
- signs of life 0→1
- confirmation arriving

Duplicates, profiles and unchanged beacons are silent. English by default. When the EN/HI toggle is on HI and the Piper `hi_IN` voice is present, alerts are spoken in Hindi. There is one speech queue, so the language comes from whichever dashboard set it last (each page sends its choice when it connects). `?lang=hi` in the URL selects Hindi.

## Tests

```sh
.venv/bin/pytest            # base + sim, ~7 s, includes a real pty end-to-end run
```

## Pre-demo checklist (base part of spec §9)

1. Stop the base, then `.venv/bin/python base/reset_db.py`.
2. Start the base on the board. The header shows `board: connected · fw … · sf 9`.
3. Run `demo30` against the sim once: you should see the card, hear both lines, and see the ACK show "delivered".
4. Check the volume, and that the mute button is **off**.
5. Turn on airplane mode, then reload the page. The map tiles still load.
