#pragma once

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

namespace trata {

/**
 * Gated barometer floor estimator (spec §6.5).
 * floor = round((P_ref - P) / 0.37 hPa), valid only when:
 *   1. 10 s std dev < 0.05 hPa, AND
 *   2. 30-min pressure drift has not exceeded +/-1 floor (> 0.37 hPa).
 *
 * Plain POD layout so instances can live in ESP32 RTC_DATA_ATTR across deep sleep.
 */
class BaroFloorEstimator {
public:
    static constexpr size_t kWindowSamples = 10; // 10 s at 1 Hz
    static constexpr float kHpaPerFloor = 0.37f;
    static constexpr float kMaxStdDevHpa = 0.05f;
    static constexpr uint32_t kBaroDriftWindowMs = 30UL * 60UL * 1000UL; // 1,800,000 ms
    static constexpr float kBaroDriftMaxDeltaHpa = 0.37f;                // +/-1 floor
    static constexpr uint32_t kDriftBucketMs = 60UL * 1000UL;           // 1-min bucket
    static constexpr size_t kDriftBuckets = 31; // Covers [now_ms - 30 min, now_ms] inclusive

    struct DriftBucket {
        bool valid;
        uint32_t bucket_idx;
        float min_hpa;
        float max_hpa;
    };

    void reset();
    void set_reference(float ref_hpa);

    /** Push a sample with explicit monotonic timestamp (ms) for 30-min drift gating. */
    void push_sample(float pressure_hpa, uint32_t now_ms);

    /** Convenience overload advancing synthetic timestamp by 1000 ms per sample. */
    void push_sample(float pressure_hpa);

    /** Backward-compatible alias for push_sample(float). */
    void add_sample(float pressure_hpa) { push_sample(pressure_hpa); }

    bool has_reference() const { return has_ref_; }
    float reference_hpa() const { return ref_hpa_; }
    bool is_stable() const;
    bool is_drift_disabled() const { return drift_disabled_; }

    /**
     * Returns computed floor in [-15, 15], or TRATA_FLOOR_UNKNOWN if unstable,
     * no reference, or disabled by 30-min drift > +/-1 floor.
     */
    int8_t estimated_floor() const;

    /** Alias matching interface contract naming. */
    int8_t estimate_floor() const { return estimated_floor(); }

private:
    bool has_ref_ = false;
    float ref_hpa_ = 1013.25f;
    float samples_[kWindowSamples] = {};
    size_t count_ = 0;
    size_t idx_ = 0;

    bool has_samples_ = false;
    uint32_t first_sample_ms_ = 0;
    uint32_t last_sample_ms_ = 0;
    float last_sample_hpa_ = 0.0f;
    bool drift_disabled_ = false;
    DriftBucket drift_buckets_[kDriftBuckets] = {};
};

} // namespace trata
