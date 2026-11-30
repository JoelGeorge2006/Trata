# Trata — 3-Tap LoRa Emergency Case

Trata is an ultra-low-power, off-grid emergency SOS hardware case and LoRa gateway system built on ESP32 (`esp32dev`) and Semtech SX1278/SX1276 LoRa transceivers.

## Key Capabilities

- **Ultra-Low-Power Deep Sleep & Triple-Tap Detection:** Wakes from deep sleep via `MPU6050` hardware motion interrupt and validates 3 physical taps within 1.5 seconds while filtering out accidental drops, walking/running vibrations, and isolated knocks ([tap_detector.h](firmware/lib/trata_core/src/tap_detector.h)).
- **Piezo Buzzer Feedback & 10-Second Capture:** Plays a double-beep on trigger confirmation, records 10 seconds of `INMP441` I2S audio while acquiring live GPS (`NmeaParser`) with indoor cached-GPS fallback, and plays a single long beep when capture stops.
- **AI Audio-to-Text Compression (`<=85` Bytes):**
  - *Phone-Assisted Mode (BLE):* Streams 4:1 IMA-ADPCM audio over NimBLE GATT to the companion phone for multilingual transcription/translation and receives a compressed English summary.
  - *Standalone Off-Grid Mode (Edge AI):* Strips background noise on-device and extracts emergency intent/urgency into a strict `<=85`-byte LoRa packet ([edge_audio_ai.h](firmware/lib/trata_core/src/edge_audio_ai.h), [case_packet.h](firmware/lib/trata_core/src/case_packet.h)).
- **IN865 LoRa Transmission, Frequency Hopping & ACK:** Broadcasts on 865–868 MHz (`SF10`/`SF11`) with 1% duty-cycle enforcement and automatic channel hopping until a gateway/relay ACK is received, then plays a triple-beep and enters a low-power GPS beacon loop ([lora_hopper.h](firmware/lib/trata_core/src/lora_hopper.h)).
- **Companion Gateway Receiver / Decoder:** Decodes incoming `<=85`-byte LoRa packets from USB serial or stdin into clean, punctuated English responder alerts ([gateway/trata_gateway.py](gateway/trata_gateway.py)).

## Repository Layout

| Path | Description |
|---|---|
| `firmware/` | ESP32 Case & Gateway firmware (`PlatformIO`), `trata_core` library, and native unit/E2E tests |
| `packet/` | Shared 16-byte Trata v1 packet libraries (C99, Python, Kotlin) and test vectors |
| `gateway/` | Python LoRa Gateway Receiver & Responder Alert Decoder |

## Quick Start & Tests

```sh
# Run C99 & Python packet v1 tests
make -C packet test-c
python3 -m unittest discover -s packet/python/tests

# Run firmware native C++ unit tests
g++ -std=gnu++17 -Wall -Wextra -DTRATA_NATIVE -Ipacket/c -Ifirmware/lib/trata_core/src \
  -Ifirmware/.pio/libdeps/native/Unity/src packet/c/trata_packet.c \
  firmware/lib/trata_core/src/*.cpp firmware/test/test_trata_core/test_main.cpp \
  firmware/.pio/libdeps/native/Unity/src/unity.c -o /tmp/test_trata_core && /tmp/test_trata_core

# Run end-to-end C++ simulation piped into the Gateway Decoder
g++ -std=gnu++17 -Wall -Wextra -DTRATA_NATIVE -Ifirmware/lib/trata_core/src \
  firmware/lib/trata_core/src/tap_detector.cpp firmware/lib/trata_core/src/nmea_parser.cpp \
  firmware/lib/trata_core/src/case_packet.cpp firmware/lib/trata_core/src/edge_audio_ai.cpp \
  firmware/lib/trata_core/src/lora_hopper.cpp firmware/test/e2e_case_sim.cpp -o /tmp/e2e_case_sim && \
  /tmp/e2e_case_sim | python3 gateway/trata_gateway.py --stdin
```

For hardware flashing (`pio run -e case -t upload` / `pio run -e base -t upload`), see [firmware/WIRING.md](firmware/WIRING.md).

## License

Licensed under the [MIT License](LICENSE).
