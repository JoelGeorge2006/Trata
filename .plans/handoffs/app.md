# Hand-off: phone app (Claude Sonnet): answers to `app/PLAN.md` §9

Paste everything below the line into the `phone-app` worktree's agent. It continues the plan the agent already wrote in `app/PLAN.md` (commit `2ae8c7b`).

---

Your `app/PLAN.md` is **approved, with the changes below**. The user answered your §9 questions, and some answers bring the plan back in line with the locked spec. Update `app/PLAN.md` to match (mark §9 as resolved), then start building. **Do not stop and wait after each milestone.** Report at each milestone and keep going. Stop only for a decision that is genuinely the user's, or a blocker.

## First: get the packet library and spec onto your branch

If PR #1 (CP0) is merged, run `git merge origin/main`. Otherwise run `git merge origin/packet-protocol`. **Merge, do not rebase.** Then re-read `.plans/trata-v1-spec.md` §1 (decisions D13, D18, D19 and D21 were amended today) and §5.

## Answers to your §9

| # | Question | Decision |
|---|---|---|
| 1 | Headcount when nothing is said | **Spec D21, not the brief.** Explicit number → that number (including the speaker). Otherwise 1 + distinct family words. A bare "Bachao" → **1**. A voice SOS therefore never has headcount `null`. |
| 2 | Send vs confirm order | **Send first, correct after (D19), with no follow-up questions.** One silence timeout, **5 s** everywhere (the spec is now amended from 8 s). "Haan" → `SOS_CONFIRMED`. "Nahin" → "phir se boliye" → re-extract → new SOS → read-back (max 1 loop). Silence → keep what was sent. Remove the follow-up step from §1.3 and §5. |
| 3 | Whisper runtime | **sherpa-onnx only. No whisper.cpp/JNI.** Whisper is fallback A only, and only if the gate fails (see 5 below). |
| 4 | Read-back voice | **Android offline TTS is the demo read-back** (D18 amended again: clip recording, Session B, is deferred). Build it behind a `Speaker` interface and make it solid: an explicitly offline hi-IN / ta-IN voice, verified at setup, working in airplane mode. **Don't build a `ClipSpeaker` now.** Keep the interface so one can be added if Session B is recorded later (file names and wording are in `.plans/voice/recording-script.md`). **Session A recordings are coming:** H0–H5 / T0–T5 (2 quiet + 1 noisy take each), yes/no × 3, and 5 golden-clip takes, all on the CMF Phone 2 Pro. Use them for the T+7 gate, the M3 tests and the golden-clip fallback. |
| 5 | Crisis set | **The full spec set** (all 10 codes + other), mapping 1:1 to the wire. Agreed. |
| 6 | Urgency speech signal | **Dropped.** Use the spec §5.6 rule only: transcript + profile, deterministic. Delete the loudness / speech-rate part of §6. Every voice SOS gets at least LOW. `UNKNOWN` exists only for beacons. |
| 7 | Demo phone | **CMF Phone 2 Pro** (Dimensity 7300 Pro, 8 GB RAM; ignore the "+2 GB" virtual RAM). Upper-mid-range, so the T+7 gate is a real check: keep Whisper via sherpa-onnx ready as the fallback. Nothing OS: setup must ask for an **unrestricted battery** exemption, or the armed foreground service may be killed. **Native Tamil and Hindi speakers are both available**: book them for the clip recording (target T+16), and have each check their language's vocabulary and test sentences (T0–T5, H0–H5) before the M3 tests are final. They can also be the voices for the M2 gate recordings. |
| 8 | Volume trigger | **Not an SOS trigger.** Volume-down ×3 on the mirror screen is reserved for the **golden-clip fallback** (spec §9: feeds a pre-recorded demo utterance through the same pipeline). Triggers are: the case button (primary in a demonstration, via BLE STATUS `event=1`), power ×3 (best effort), and the on-screen SOS button (testing). |
| 9 | Manual location | Coordinate entry at setup only, stored as the last-known fix. Low priority, after M4. No osmdroid map in this phase. |

## Changes to your milestones

- **M2 is a slim gate, not a bake-off.** IndicConformer hi + ta via sherpa-onnx.
  - **One speaker** records your 12 sentences once. Measure field accuracy, decode time and end-of-speech → read-back latency.
  - **Gate at T+7:** an 8 s Hindi clip decodes in ≤ 1.5 s on the demo phone. Only if it fails, try Whisper through sherpa-onnx.
  - Write `BENCHMARK.md` short.
- **BLE comes back into scope** after M4 (spec §11.3, T+12–16). It's a `BleSender` against spec §4 exactly:
  - service `54524154-4100-4000-8000-000000000000`; TX `…0001`, STATUS `…0002`, CONTROL `…0003`
  - PING every 10 s
  - the phone writes packets with `deviceId = 0, seq = 0`; the case stamps them
  - map STATUS states to the §5.8 voice feedback
  - add `connectedDevice` to the armed foreground service
- **The `TrataAlert → packet` mapper** uses `packet/kotlin` via `srcDir` (see `packet/README.md`). Never write byte-packing code in `app/`. Run the round-trip in a JVM test against the demo vector: the demo alert must encode to `114A2F…` once stamped with device `0x4A2F` and seq 7. Use `TrataPacket.stamp` in the test.
- **CP2 (T+14):** in airplane mode, the spoken demo sentence (H0 and T0) produces the correct packet hex on the mirror screen in ≤ 3 s, in both languages.
- **CP3 (T+20):** phone → BLE → the real case → LoRa → base. This is integrated with the firmware track.
- **M6 styling waits on design assets.** The `design/` folders are still empty. Keep the mirror screen plain and legible until the user adds them. Don't block on it.

## Unchanged rules

- No `INTERNET` permission (keep the manifest removal). Models stay out of git (fetch and push scripts). arm64-v8a only.
- Don't edit `packet/` or the spec. Put spec questions in your PR description.
- Commit small. **Push to `phone-app` after every green commit.** Never push to `main` or force-push.
- When CP2 passes, open a PR into `main` titled `CP2: phone app voice pipeline`, with JVM test output, `BENCHMARK.md` and a short screen recording. A different model reviews it. **Never merge it yourself.** Merge order: base → app → firmware.
