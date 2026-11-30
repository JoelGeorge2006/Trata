# Contributing to Trata

Thank you for your interest in contributing to Trata! Please follow these guidelines to keep the firmware, packet libraries, and gateway tools reliable.

## Getting Started

1. Fork the repository and create a feature branch from `main`.
2. Keep changes focused and well-tested.
3. Follow existing code style (`-Wall -Wextra` clean C++17 / C99, Python 3.9+ with type hints).

## Running Tests Before Submitting a PR

```sh
# 1. Packet v1 C99 and Python tests
make -C packet test-c
python3 -m unittest discover -s packet/python/tests

# 2. Firmware native unit tests
g++ -std=gnu++17 -Wall -Wextra -DTRATA_NATIVE -Ipacket/c -Ifirmware/lib/trata_core/src \
  -Ifirmware/.pio/libdeps/native/Unity/src packet/c/trata_packet.c \
  firmware/lib/trata_core/src/*.cpp firmware/test/test_trata_core/test_main.cpp \
  firmware/.pio/libdeps/native/Unity/src/unity.c -o /tmp/test_trata_core && /tmp/test_trata_core

# 3. End-to-end simulation -> Gateway Decoder
g++ -std=gnu++17 -Wall -Wextra -DTRATA_NATIVE -Ifirmware/lib/trata_core/src \
  firmware/lib/trata_core/src/tap_detector.cpp firmware/lib/trata_core/src/nmea_parser.cpp \
  firmware/lib/trata_core/src/case_packet.cpp firmware/lib/trata_core/src/edge_audio_ai.cpp \
  firmware/lib/trata_core/src/lora_hopper.cpp firmware/test/e2e_case_sim.cpp -o /tmp/e2e_case_sim && \
  /tmp/e2e_case_sim | python3 gateway/trata_gateway.py --stdin
```

## Pull Request Process

1. Ensure all unit and integration tests pass with zero warnings.
2. Fill out the pull request template with a clear summary and test results.
3. Request review from a maintainer.
