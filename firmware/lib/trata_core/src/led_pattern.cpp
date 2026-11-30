#include "led_pattern.h"

namespace trata {

LedOutputs eval_led_pattern(LedPattern pattern, uint64_t elapsed_ms) {
    switch (pattern) {
    case LedPattern::OFF:
        return {false, false, false};

    case LedPattern::SENDING_YELLOW: {
        // 1 Hz yellow blink: 500 ms ON, 500 ms OFF
        bool on = (elapsed_ms % 1000ULL) < 500ULL;
        return {on, false, false};
    }

    case LedPattern::RETRYING_RED: {
        // 2 Hz red blink: 250 ms ON, 250 ms OFF
        bool on = (elapsed_ms % 500ULL) < 250ULL;
        return {false, false, on};
    }

    case LedPattern::FORCED_DEAD_RED: {
        // 1 Hz red blink: 500 ms ON, 500 ms OFF
        bool on = (elapsed_ms % 1000ULL) < 500ULL;
        return {false, false, on};
    }

    case LedPattern::RECEIVED_GREEN: {
        // Solid green for 3 s, then a 200 ms green flash every 5 s
        if (elapsed_ms < 3000ULL) {
            return {false, true, false};
        }
        uint64_t phase = (elapsed_ms - 3000ULL) % 5000ULL;
        bool on = phase < 200ULL;
        return {false, on, false};
    }

    case LedPattern::RESCUE_GREEN_DOUBLE: {
        // Double-flash every 2000 ms: [0..150) ON, [150..300) OFF, [300..450) ON, [450..2000) OFF
        uint64_t phase = elapsed_ms % 2000ULL;
        bool on = (phase < 150ULL) || (phase >= 300ULL && phase < 450ULL);
        return {false, on, false};
    }
    }
    return {false, false, false};
}

} // namespace trata
