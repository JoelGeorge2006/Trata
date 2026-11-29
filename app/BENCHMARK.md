# ASR gate and pipeline benchmark

**Status: on-phone gate NOT RUN YET** (CMF Phone 2 Pro not connected). The laptop proxy below shows that the models and extraction work end to end. It says nothing about phone latency.

## Setup

| | |
|---|---|
| ASR | AI4Bharat IndicConformer large, CTC head, int8, via sherpa-onnx 2.0.3 (`OfflineNemoEncDecCtcModelConfig`, greedy) |
| VAD | Silero v5. End of speech = 700 ms of silence, cap 12 s |
| Extraction | `core/extract`: rules and keywords, no LLM |
| Sentences | H0–H5 / T0–T5 (`core/.../bench/Bench.kt`, `PLAN.md` §7) |
| Gate (spec §5.3) | An 8 s Hindi clip decodes in ≤ 1.5 s on the demo phone. If it fails, fall back to Whisper via sherpa-onnx (fallback A). |

## 1. Laptop proxy (2026-11-29)

- **Audio:** macOS TTS voices Lekha (hi-IN) and Vani (ta-IN), 16 kHz.
- **Decoding:** sherpa-onnx Python 2.0.3, 4 threads, Apple M4.
- **Caveat:** synthetic voices are not real speakers. Treat these numbers as a smoke test.

| ID | Audio | Decode | Word acc. | Fields | Transcript |
|---|---:|---:|---:|---:|---|
| H0 | 5.0 s | 453 ms | 100% | 4/4 | बचाओ बिल्डिंग गिर गई हम तीन लोग हैं मांँ घायल है तीसरी मंजिल |
| H1 | 5.5 s | 342 ms | 100% | 4/4 | बचाओ घर में पानी भर गया हम पांच लोग हैं कोई घायल नहीं ग्राउंड फ्लोर |
| H2 | 5.3 s | 342 ms | 100% | 4/4 | मदद करो आग लगी है दो लोग हैं पापा को चोट लगी है दूसरी मंजिल |
| H3 | 4.7 s | 290 ms | 85% | 3/4 | बहार गिर गया लैगसलाइव हुआ हम चार लोग हैं दो लोग घायल हैं *(crisis read as collapse)* |
| H4 | 5.4 s | 356 ms | 81% | 4/4 | बिल्डिंग कोलैटस हो गय मैं और मेरी बेटी बेसमेंट में फसे हैं बेटी को चोट लगी |
| H5 | 3.1 s | 205 ms | 78% | 4/4 | हेल थर्ड फ्लोर पे आग लगी छः लोग हैं |
| T0 | 6.3 s | 429 ms | 82% | 4/4 | காப்பாத்துங்க பில்டிங் இடி இடிச்சு நாங்க மூணு பேரு இருக்கோம் அம்மாக்கு காயம் மூணாவது மாடி |
| T1 | 6.7 s | 514 ms | 58% | 1/4 | …நாங்க அந்தயூ பெரு … கிரகுளோர் *(5 → lost; ground floor lost)* |
| T2 | 6.0 s | 466 ms | 60% | 3/4 | உதவித்தீ பிடிச்சிடுச்சு … *(fire word glued to the previous word)* |
| T3 | 4.3 s | 302 ms | 100% | 4/4 | மண் சரிவு ஆயிடுச்சு நாங்க நாலு பேரு ரெண்டு பேருக்கு காயம் |
| T4 | 5.3 s | 362 ms | 78% | 4/4 | பில்டிங் விழுந்துடுச்சு நானும் என் மகளும் பேசமெண்ட்ல மாட்டிக்கிட்டோம் மகளளுக்கு காயம் |
| T5 | 3.1 s | 211 ms | 29% | 3/4 | ஹெலல உள்ள நெருப்பு ஆறு பேர் இருக்கும் *(floor lost)* |

**Field accuracy:** Hindi 23/24 (96%), Tamil 19/24 (79%). **Both demo utterances (H0, T0) are exact.**

**Yes/no (single words, synthetic voice):**

| Word | Transcribed as | Result |
|---|---|---|
| नहीं | नहीं | ✓ |
| ஆமா | ஆமாம் | ✓ |
| இல்லை | இல்லை | ✓ |
| हाँ | क्या | ✗ |

Very short words are the weak spot. Re-measure with real speakers before tuning anything.

The real-ASR transcripts above are pinned as a regression test (`AsrObservedTest`, floor ≥ 40/48 fields).

## 2. On the demo phone (TO RUN)

**How to run:** Bench tab. The native speaker reads H0–H5 (or T0–T5) once each, then taps **Run 8 s decode gate**. Pull the results:

```sh
adb pull /sdcard/Android/data/app.trata/files/bench.csv
```

**Fill in:**

| Language | Model load | 8 s decode (median of 3) | Gate | Word acc. | Fields | End of speech → read-back (p50 / max) |
|---|---|---|---|---|---|---|
| Hindi | | | | | /24 | |
| Tamil | | | | | /24 | |

- "End of speech → read-back" comes from `latency.csv`, after 5+ real SOS runs from the Mirror tab. Budget: ≤ 3000 ms hard, ~1500 ms target.
- "End of speech" is the moment the VAD decides speech has ended, i.e. after the 700 ms of trailing silence.
