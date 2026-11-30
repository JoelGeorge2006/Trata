#pragma once

#include <stdbool.h>
#include <stdint.h>

namespace trata {

enum class LedPattern : uint8_t {
    OFF = 0,
    SENDING_YELLOW = 1,      // Slow yellow blink (1 Hz)
    RETRYING_RED = 2,        // Fast red blink (2 Hz)
    FORCED_DEAD_RED = 3,     // Slow red blink (1 Hz) for forced-dead / heartbeat-lost beacon
    RECEIVED_GREEN = 4,      // Solid green 3 s, then 200 ms green flash every 5 s
    RESCUE_GREEN_DOUBLE = 5  // Green double-flash every 2 s
};

/** Discrete active-HIGH LED outputs matching GPIO 25 (yellow), 26 (green), 27 (red). */
struct LedOutputs {
    bool yellow;
    bool green;
    bool red;
};

/** Evaluate discrete active-HIGH LED outputs at elapsed_ms since entering pattern. */
LedOutputs eval_led_pattern(LedPattern pattern, uint64_t elapsed_ms);

} // namespace trata
