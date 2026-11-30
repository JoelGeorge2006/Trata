#pragma once

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

namespace trata {

/**
 * Percussive knock-pattern detector (spec §6.6, D23).
 * Input: 16 kHz mono PCM in 10 ms frames (160 int16_t samples per frame).
 */
class KnockDetector {
public:
    static constexpr size_t kFrameSamples = 160;    // 10 ms at 16 kHz
    static constexpr size_t kFloorWindowFrames = 100; // 1 s rolling window
    static constexpr size_t kWarmupFrames = 10;     // 100 ms initial floor warmup
    static constexpr float kThresholdDb = 15.0f;    // >= 15 dB above noise floor
    static constexpr float kDecayDropDb = 6.0f;     // >= 6 dB decay within 50 ms
    static constexpr uint32_t kDecayWindowFrames = 5; // 50 ms
    static constexpr uint32_t kRefractoryMs = 100;
    static constexpr uint32_t kMinGapMs = 150;
    static constexpr uint32_t kMaxGapMs = 1000;
    static constexpr uint32_t kMaxPatternSpanMs = 4000;

    void reset();

    /**
     * Feed one 10 ms PCM frame (160 samples).
     * Returns true if a >=3-knock pattern was just completed on this frame.
     */
    bool process_frame(const int16_t *samples, size_t len);

    /** Current rolling noise floor in dB. */
    float noise_floor_db() const { return floor_db_; }

    /** Most recent frame level in dB. */
    float last_frame_db() const { return last_db_; }

    /** Total confirmed single knocks since reset. */
    uint32_t knock_count() const { return total_knocks_; }

    /** Total confirmed 3-knock patterns since reset. */
    uint32_t pattern_count() const { return total_patterns_; }

    /** Compute frame energy in dB: 10 * log10(mean(x^2) + 1). */
    static float frame_db(const int16_t *samples, size_t len);

private:
    float update_floor(float db);
    bool confirm_knock(uint64_t t_ms);

    float ring_[kFloorWindowFrames] = {};
    size_t ring_count_ = 0;
    size_t ring_idx_ = 0;

    uint64_t frame_idx_ = 0;
    float prev_db_ = 0.0f;
    float prev2_db_ = 0.0f;
    float prev_floor_db_ = 0.0f;
    float prev2_floor_db_ = 0.0f;
    float last_db_ = 0.0f;
    float floor_db_ = 0.0f;

    bool candidate_active_ = false;
    float candidate_peak_db_ = 0.0f;
    uint64_t candidate_peak_ms_ = 0;
    uint32_t candidate_frames_left_ = 0;
    uint64_t last_knock_ms_ = 0;
    bool has_last_knock_ = false;

    static constexpr size_t kKnockHistory = 8;
    uint64_t knock_times_[kKnockHistory] = {};
    size_t knock_hist_count_ = 0;

    uint32_t total_knocks_ = 0;
    uint32_t total_patterns_ = 0;
};

} // namespace trata
