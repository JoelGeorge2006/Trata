# Cross-model review: PR #1 (CP0, packet v1)

Paste everything below the line into a **different model** from the one that wrote the PR (Claude Opus 5.5 wrote it). For example, use Gemini, or Claude Sonnet in a fresh session.

---

Review PR #1 in `github.com/JoelGeorge2006/Trata` (public): https://github.com/JoelGeorge2006/Trata/pull/1. Branch `packet-protocol` → `main`.

**What it is.** Trata is an offline disaster-SOS system: phone → BLE → phone case → LoRa → base station. The PR adds:
- the locked system spec, `.plans/trata-v1-spec.md`
- the 16-byte packet v1 in Python, C and Kotlin (`packet/`)
- shared test vectors, `packet/vectors/v1.json`

Merging this **locks the wire format**. Every other workstream (app, firmware, base station) builds against it, so a mistake here is expensive later.

**Run it yourself:**
```sh
git clone https://github.com/JoelGeorge2006/Trata && cd Trata && git checkout packet-protocol
make -C packet test          # needs python3, a C compiler, JDK 17
```

**Look for, in priority order:**
1. **Spec §2 ambiguity.** Is anything in the packet tables unclear enough that two careful implementers could produce different bytes? Check bit order, signedness, the sentinels, the clamping order, the reserved-bit handling, and the error-check order (LENGTH → CRC → VERSION → TYPE → FIELD).
2. **Disagreement between the three libraries,** or between any library and the spec. That includes a case the vectors don't cover where the libraries would behave differently. In particular: lat/lon sentinel handling when only one coordinate is the sentinel, floor −16 vs unknown, headcount 15 vs unknown, and ETA 255.
3. **The test vectors.** `tools/make_vectors.py` has its own encoder, independent of the libraries. Is it actually independent? Are any of its expected values wrong? What important cases are missing?
4. **C on the ESP32** (32-bit, little-endian): undefined or implementation-defined behaviour, integer promotion, `int32_t` sign conversion in `get_i32`, struct padding.
5. **Protocol logic in spec §3–§4:**
   - Does the ACK RX-window timing work at SF9, about 165 ms airtime?
   - Can the sticky RESCUE_ACK ever fail to reach a case?
   - Is dedup on `(device_id, type, seq)` safe across seq wrap and reboot (the NVS skip-forward of 16)?
   - Can the base board's auto-ACK be confused by two cases transmitting at once?

**Not in scope:** style nits, the app, firmware or base code (it doesn't exist yet), and the out-of-scope features listed in the spec.

**Output:** a list of findings. Each one gets a severity (**blocker**: must fix before the lock / **should-fix** / **nit**), the file and line or spec section, a concrete failing input or scenario, and a suggested fix. End with an explicit verdict: **"OK to lock"** or **"Not OK to lock"**. If you find nothing serious, say so plainly. Don't invent issues.
