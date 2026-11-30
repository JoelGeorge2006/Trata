#pragma once

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

namespace trata {

/**
 * 3-Axis Accelerometer Triple-Tap Detector with false-alarm filtering.
 *
 * Accepts 3-axis acceleration samples in milli-g (mg) with sample timestamp (ms).
 * Filters out:
 *   - Accidental drops (spike duration > kMaxSpikeDurationMs or sustained high-g)
 *   - Walking / running / continuous vibration (fails quiet-gap or rhythm check)
 *   - Isolated table knocks (single/double knocks or > 1500 ms total span)
 */
class TapDetector {
public:
    static constexpr float kGravityAlpha = 0.05f;
    static constexpr float kTapThresholdMg = 1200.0f;    // Dynamic |a - g| >= 1.2 g
    static constexpr float kTapReleaseMg = 450.0f;       // Spike ends below 0.45 g
    static constexpr float kQuietThresholdMg = 380.0f;   // Quiet floor between taps
    static constexpr uint32_t kMinSpikeDurationMs = 5;   // Reject <5 ms electrical glitches
    static constexpr uint32_t kMaxSpikeDurationMs = 65;  // Reject >65 ms drops/impacts
    static constexpr uint32_t kMinQuietMs = 60;          // Must settle between taps
    static constexpr uint32_t kMinInterTapGapMs = 120;   // Reject double-bounce
    static constexpr uint32_t kMaxInterTapGapMs = 750;   // Max gap between consecutive taps
    static constexpr uint32_t kTripleTapWindowMs = 1500; // 3 taps within 1.5 seconds
    static constexpr float kMaxRhythmRatio = 2.5f;       // max(gap12, gap23) / min(gap12, gap23)

    void reset();

    /**
     * Feed one 3-axis accelerometer sample (in milli-g) at timestamp t_ms.
     * Returns true if a valid 3-tap emergency trigger was confirmed on this sample.
     */
    bool process_sample(float ax_mg, float ay_mg, float az_mg, uint32_t t_ms);

    uint32_t valid_tap_count() const { return valid_taps_; }
    uint32_t rejected_spike_count() const { return rejected_spikes_; }
    uint32_t trigger_count() const { return triggers_; }

private:
    void reset_sequence();
    bool try_record_tap(uint32_t peak_ms);

    bool initialized_ = false;
    float gx_ = 0.0f;
    float gy_ = 0.0f;
    float gz_ = 1000.0f;

    bool in_spike_ = false;
    uint32_t spike_start_ms_ = 0;
    uint32_t spike_peak_ms_ = 0;
    float spike_peak_mg_ = 0.0f;
    bool spike_disqualified_ = false;

    uint32_t quiet_since_ms_ = 0;
    bool is_quiet_ = true;
    uint32_t quiet_ms_before_spike_ = 0;

    uint32_t tap_times_[3] = {};
    uint8_t tap_count_ = 0;

    uint32_t valid_taps_ = 0;
    uint32_t rejected_spikes_ = 0;
    uint32_t triggers_ = 0;
};

} // namespace trata
