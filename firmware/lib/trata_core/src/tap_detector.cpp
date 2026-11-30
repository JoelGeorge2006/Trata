#include "tap_detector.h"

#include <math.h>

namespace trata {

void TapDetector::reset() {
    initialized_ = false;
    gx_ = 0.0f;
    gy_ = 0.0f;
    gz_ = 1000.0f;
    in_spike_ = false;
    spike_start_ms_ = 0;
    spike_peak_ms_ = 0;
    spike_peak_mg_ = 0.0f;
    spike_disqualified_ = false;
    quiet_since_ms_ = 0;
    is_quiet_ = true;
    quiet_ms_before_spike_ = 0;
    reset_sequence();
    valid_taps_ = 0;
    rejected_spikes_ = 0;
    triggers_ = 0;
}

void TapDetector::reset_sequence() {
    tap_count_ = 0;
    tap_times_[0] = 0;
    tap_times_[1] = 0;
    tap_times_[2] = 0;
}

bool TapDetector::try_record_tap(uint32_t peak_ms) {
    if (tap_count_ > 0) {
        uint32_t prev_ms = tap_times_[tap_count_ - 1];
        uint32_t gap = (peak_ms >= prev_ms) ? (peak_ms - prev_ms) : 0;
        if (gap < kMinInterTapGapMs) {
            // Double-bounce on the same tap; ignore without wiping valid tap 1
            return false;
        }
        if (gap > kMaxInterTapGapMs) {
            // Too slow; restart sequence with this tap as tap 1
            tap_times_[0] = peak_ms;
            tap_count_ = 1;
            return false;
        }
    }

    tap_times_[tap_count_++] = peak_ms;
    valid_taps_++;

    if (tap_count_ < 3) {
        return false;
    }

    uint32_t span = tap_times_[2] - tap_times_[0];
    uint32_t gap12 = tap_times_[1] - tap_times_[0];
    uint32_t gap23 = tap_times_[2] - tap_times_[1];
    uint32_t min_gap = (gap12 < gap23) ? gap12 : gap23;
    uint32_t max_gap = (gap12 > gap23) ? gap12 : gap23;

    bool rhythm_ok = (min_gap > 0) &&
                     (static_cast<float>(max_gap) / static_cast<float>(min_gap) <= kMaxRhythmRatio);
    bool span_ok = (span <= kTripleTapWindowMs);

    if (span_ok && rhythm_ok) {
        triggers_++;
        reset_sequence();
        return true;
    }

    // Slide window so taps 2 & 3 become taps 1 & 2 if they are within max gap
    tap_times_[0] = tap_times_[1];
    tap_times_[1] = tap_times_[2];
    tap_count_ = 2;
    return false;
}

bool TapDetector::process_sample(float ax_mg, float ay_mg, float az_mg, uint32_t t_ms) {
    if (!initialized_) {
        gx_ = ax_mg;
        gy_ = ay_mg;
        gz_ = az_mg;
        quiet_since_ms_ = t_ms;
        initialized_ = true;
        return false;
    }

    // Dynamic acceleration magnitude after gravity baseline removal
    float dx = ax_mg - gx_;
    float dy = ay_mg - gy_;
    float dz = az_mg - gz_;
    float dyn_mg = sqrtf(dx * dx + dy * dy + dz * dz);

    // Update gravity EMA only when not in a sharp tap spike so taps don't skew baseline
    if (!in_spike_ && dyn_mg < kQuietThresholdMg) {
        gx_ += kGravityAlpha * (ax_mg - gx_);
        gy_ += kGravityAlpha * (ay_mg - gy_);
        gz_ += kGravityAlpha * (az_mg - gz_);
    }

    if (!in_spike_) {
        if (dyn_mg >= kTapThresholdMg) {
            in_spike_ = true;
            spike_start_ms_ = t_ms;
            spike_peak_ms_ = t_ms;
            spike_peak_mg_ = dyn_mg;
            quiet_ms_before_spike_ = is_quiet_ ? (t_ms - quiet_since_ms_) : 0;
            // Require quiet settling before tap 2 or 3 (tap 1 can wake from sleep)
            spike_disqualified_ = (tap_count_ > 0) && (quiet_ms_before_spike_ < kMinQuietMs);
            is_quiet_ = false;
        } else if (dyn_mg <= kQuietThresholdMg) {
            if (!is_quiet_) {
                is_quiet_ = true;
                quiet_since_ms_ = t_ms;
            }
        } else {
            // Continuous mid-level vibration (walking/shaking)
            is_quiet_ = false;
        }
        return false;
    }

    // Currently inside a spike
    if (dyn_mg > spike_peak_mg_) {
        spike_peak_mg_ = dyn_mg;
        spike_peak_ms_ = t_ms;
    }

    uint32_t dur_ms = (t_ms >= spike_start_ms_) ? (t_ms - spike_start_ms_) : 0;
    if (dur_ms > kMaxSpikeDurationMs) {
        // Long-duration event (accidental drop / sustained impact): disqualify
        spike_disqualified_ = true;
    }

    if (dyn_mg <= kTapReleaseMg) {
        in_spike_ = false;
        if (dyn_mg <= kQuietThresholdMg) {
            is_quiet_ = true;
            quiet_since_ms_ = t_ms;
        }

        if (spike_disqualified_ || dur_ms < kMinSpikeDurationMs || dur_ms > kMaxSpikeDurationMs) {
            rejected_spikes_++;
            if (dur_ms > kMaxSpikeDurationMs) {
                // Drop or heavy impact resets any partial tap sequence
                reset_sequence();
            }
            return false;
        }

        return try_record_tap(spike_peak_ms_);
    }

    return false;
}

} // namespace trata
