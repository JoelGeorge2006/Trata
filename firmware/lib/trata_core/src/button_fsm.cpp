#include "button_fsm.h"
#include "trata_config.h"

namespace trata {

void ButtonFsm::init(bool initial_pressed, uint64_t now_ms) {
    raw_state = initial_pressed;
    stable_state = initial_pressed;
    raw_changed_ms = now_ms;
    press_start_ms = initial_pressed ? now_ms : 0;
    long_fired = false;
    very_long_fired = false;
}

ButtonEvent ButtonFsm::update(bool raw_pressed, uint64_t now_ms) {
    if (raw_pressed != raw_state) {
        raw_state = raw_pressed;
        raw_changed_ms = now_ms;
    }

    if (raw_state != stable_state && (now_ms - raw_changed_ms) >= kBtnDebounceMs) {
        stable_state = raw_state;
        if (stable_state) {
            press_start_ms = now_ms;
            long_fired = false;
            very_long_fired = false;
        } else {
            if (!long_fired && !very_long_fired) {
                return ButtonEvent::SHORT_PRESS;
            }
            return ButtonEvent::NONE;
        }
    }

    if (stable_state) {
        uint64_t held_ms = now_ms - press_start_ms;
        if (!very_long_fired && held_ms >= kBtnVeryLongPressMs) {
            very_long_fired = true;
            long_fired = true;
            return ButtonEvent::VERY_LONG_PRESS;
        }
        if (!long_fired && held_ms >= kBtnLongPressMs) {
            long_fired = true;
            return ButtonEvent::LONG_PRESS;
        }
    }

    return ButtonEvent::NONE;
}

} // namespace trata
