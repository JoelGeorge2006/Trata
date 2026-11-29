# packet/: Trata packet v1

The 16-byte, language-free SOS packet shared by the app, the firmware, the base and the simulator. The packet carries **codes, not words**, so the base can render it in any language with no translation model.

- **Spec (normative):** [`../.plans/trata-v1-spec.md`](../.plans/trata-v1-spec.md), section 2
- **Vectors (source of truth for all libraries):** [`vectors/v1.json`](vectors/v1.json)

The format is **LOCKED** once this merges to `main` (CP0). Any wire change follows spec §2.9: sign-off from all workstreams, a version bump, and the vectors plus all three libraries updated in the same PR.

## Layout

| Path | What it is |
|---|---|
| `vectors/v1.json` | Cross-language test vectors: round-trip, decode-only, invalid, clamping, stamp, seq, medical bits |
| `tools/make_vectors.py` | Generates `v1.json` with its **own** reference encoder (shares no code with the libraries). It asserts the spec §2.8 hex. |
| `tools/gen_c_vectors.py` | Compiles `v1.json` into `c/test/vectors.h` (committed) |
| `python/trata_packet/` | Python 3.9+, stdlib only. Used by `base/` and `sim/`. |
| `c/trata_packet.{h,c}` | C99, no malloc, explicit shifts. Used by `firmware/` (case + base board). |
| `kotlin/src/main/kotlin/trata/packet/TrataPacket.kt` | Kotlin, stdlib only, one file. Used by `app/`. |

## Run the tests

```sh
make -C packet test        # vectors up to date + Python + C (ASan/UBSan, -Wconversion -Werror) + Kotlin (JUnit)
make -C packet test-c32    # 32-bit C build (ESP32 word size); needs gcc-multilib on Linux
```

## Using it from each workstream

**base / sim (Python):**
```sh
python3 -m venv .venv && .venv/bin/pip install -U pip   # pip >= 21.3 is needed for editable installs
.venv/bin/pip install -e packet/python
```
```python
import trata_packet as tp
pkt = tp.decode("114A2F0707BB4F202E3FFF101E311C6E")    # or 16 bytes
pkt.headcount, pkt.floor, pkt.location_valid, tp.crisis_label(pkt.crisis, "hi")
ack = tp.encode(tp.AckPacket(device_id=pkt.device_id, seq=pkt.seq, ack_level=tp.AckLevel.RECEIVED,
                             acked_type=pkt.type))
```
Errors raise `tp.PacketError` with `.kind` set to one of `LENGTH`, `CRC`, `VERSION`, `TYPE` or `FIELD`. These are checked in that order.

**firmware (C, PlatformIO):** add `lib_extra_dirs = ../packet` (or symlink `packet/c` into `lib/trata_packet`), then:
```c
#include "trata_packet.h"
trata_packet_t p;
if (trata_decode(rx, rx_len, &p) == TRATA_OK && trata_is_victim_type(p.type)) { /* ... */ }
trata_stamp(ble_buf, 16, my_device_id, next_seq);   /* phone packet -> case-stamped */
```

**app (Kotlin, Android):** in the app module's `build.gradle.kts`:
```kotlin
android { sourceSets["main"].kotlin.srcDir("../../packet/kotlin/src/main/kotlin") }
```
```kotlin
val bytes = TrataPacket.encode(VictimPacket(type = PacketType.SOS, deviceId = 0, seq = 0,
    latE7 = 129716000, lonE7 = 775946000, crisis = Crisis.BUILDING_COLLAPSE, urgency = Urgency.CRITICAL,
    phoneAlive = true, headcount = 3, injured = 1, floor = 3, medInsulin = true))
```
The phone always sends `deviceId = 0, seq = 0`. The case stamps both (spec §2.7).

## "Unknown" at the API vs on the wire

| Field | Python / Kotlin | C | Wire |
|---|---|---|---|
| lat/lon no fix | `None` / `null` | `TRATA_LATLON_NONE` | `0x7FFFFFFF` (both) |
| headcount / injured unknown | `None` / `null` | `TRATA_COUNT_UNKNOWN` (0xFF) | `0xF` |
| floor unknown | `None` / `null` | `TRATA_FLOOR_UNKNOWN` (INT8_MIN) | `-16` |
| ETA unknown | `None` / `null` | `TRATA_ETA_UNKNOWN` (0xFF) | `0xFF` |

At the API, any integer is a **number**: headcount 15 clamps to 14, and floor −16 clamps to −15. That is why the C sentinels sit outside the valid range instead of reusing the wire codes.

Encoders apply the spec §2.4 rules in every language:
- counts are clamped to 14
- floor is clamped to [−15, 15]
- if both headcount and injured are known and `injured > headcount`, headcount is raised to injured
- a missing lat or lon sends both as no fix

Decoders never reject a packet because of a bad coordinate. They report `location_valid = false` instead.
