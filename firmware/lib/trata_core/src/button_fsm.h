#pragma once

#include <stdbool.h>
#include <stdint.h>

namespace trata {

enum class ButtonEvent : uint8_t {
    NONE = 0,
    SHORT_PRESS = 1,
    LONG_PRESS = 2,      // >= 2 s
    VERY_LONG_PRESS = 3  // >= 8 s
};

/**
 * Debounced push-button state machine with short (<2s), long (>=2s), and very-long (>=8s) gestures.
 * Long and very-long events fire immediately when the hold threshold is crossed.
 */
struct ButtonFsm {
    bool raw_state;
    bool stable_state;
    uint64_t raw_changed_ms;
    uint64_t press_start_ms;
    bool long_fired;
    bool very_long_fired;

    void init(bool initial_pressed = false, uint64_t now_ms = 0);
    ButtonEvent update(bool raw_pressed, uint64_t now_ms);
};

} // namespace trata
