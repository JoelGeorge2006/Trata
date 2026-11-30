#include "baro_floor.h"

#include <math.h>
#include <string.h>

#include "trata_packet.h"

namespace trata {

void BaroFloorEstimator::reset() {
    has_ref_ = false;
    ref_hpa_ = 1013.25f;
    memset(samples_, 0, sizeof(samples_));
    count_ = 0;
    idx_ = 0;
    has_samples_ = false;
    first_sample_ms_ = 0;
    last_sample_ms_ = 0;
    last_sample_hpa_ = 0.0f;
    drift_disabled_ = false;
    memset(drift_buckets_, 0, sizeof(drift_buckets_));
}

void BaroFloorEstimator::set_reference(float ref_hpa) {
    ref_hpa_ = ref_hpa;
    has_ref_ = true;
}

void BaroFloorEstimator::push_sample(float pressure_hpa) {
    uint32_t next_ms = has_samples_ ? (last_sample_ms_ + 1000UL) : 0UL;
    push_sample(pressure_hpa, next_ms);
}

void BaroFloorEstimator::push_sample(float pressure_hpa, uint32_t now_ms) {
    samples_[idx_] = pressure_hpa;
    idx_ = (idx_ + 1) % kWindowSamples;
    if (count_ < kWindowSamples) {
        ++count_;
    }

    if (!has_samples_) {
        has_samples_ = true;
        first_sample_ms_ = now_ms;
        last_sample_ms_ = now_ms;
        last_sample_hpa_ = pressure_hpa;
    } else if (now_ms < last_sample_ms_) {
        // Non-monotonic timestamp (e.g. 49.7-day uint32_t counter wrap): restart drift
        // history safely while preserving any already-latched drift_disabled_ state.
        first_sample_ms_ = now_ms;
        last_sample_ms_ = now_ms;
        last_sample_hpa_ = pressure_hpa;
        memset(drift_buckets_, 0, sizeof(drift_buckets_));
    } else {
        // Catch >=30 min sleep/idle gaps where ring buckets aged out or wrapped (>=31 min).
        if (!drift_disabled_ && (now_ms - last_sample_ms_) >= kBaroDriftWindowMs &&
            fabsf(pressure_hpa - last_sample_hpa_) > (kBaroDriftMaxDeltaHpa + 0.0005f)) {
            drift_disabled_ = true;
        }
        last_sample_ms_ = now_ms;
        last_sample_hpa_ = pressure_hpa;
    }

    uint32_t b_idx = now_ms / kDriftBucketMs;
    size_t slot = static_cast<size_t>(b_idx % kDriftBuckets);
    DriftBucket &bucket = drift_buckets_[slot];
    if (!bucket.valid || bucket.bucket_idx != b_idx) {
        bucket.valid = true;
        bucket.bucket_idx = b_idx;
        bucket.min_hpa = pressure_hpa;
        bucket.max_hpa = pressure_hpa;
    } else {
        if (pressure_hpa < bucket.min_hpa) {
            bucket.min_hpa = pressure_hpa;
        }
        if (pressure_hpa > bucket.max_hpa) {
            bucket.max_hpa = pressure_hpa;
        }
    }

    if (!drift_disabled_ && (now_ms - first_sample_ms_) >= kBaroDriftWindowMs) {
        bool any = false;
        float w_min = 0.0f;
        float w_max = 0.0f;
        for (size_t i = 0; i < kDriftBuckets; ++i) {
            const DriftBucket &b = drift_buckets_[i];
            if (!b.valid || b_idx < b.bucket_idx || (b_idx - b.bucket_idx) > 30UL) {
                continue;
            }
            if (!any) {
                any = true;
                w_min = b.min_hpa;
                w_max = b.max_hpa;
            } else {
                if (b.min_hpa < w_min) {
                    w_min = b.min_hpa;
                }
                if (b.max_hpa > w_max) {
                    w_max = b.max_hpa;
                }
            }
        }
        // Small epsilon avoids float32 quantization false-trips at exact +/-1 floor (0.37 hPa).
        if (any && (w_max - w_min) > (kBaroDriftMaxDeltaHpa + 0.0005f)) {
            drift_disabled_ = true;
        }
    }
}

bool BaroFloorEstimator::is_stable() const {
    if (count_ < kWindowSamples) {
        return false;
    }
    double sum = 0.0;
    for (size_t i = 0; i < count_; ++i) {
        sum += samples_[i];
    }
    double mean = sum / static_cast<double>(count_);
    double var = 0.0;
    for (size_t i = 0; i < count_; ++i) {
        double d = samples_[i] - mean;
        var += d * d;
    }
    double stddev = sqrt(var / static_cast<double>(count_));
    return stddev < static_cast<double>(kMaxStdDevHpa);
}

int8_t BaroFloorEstimator::estimated_floor() const {
    if (!has_ref_ || drift_disabled_ || !is_stable()) {
        return TRATA_FLOOR_UNKNOWN;
    }
    double sum = 0.0;
    for (size_t i = 0; i < count_; ++i) {
        sum += samples_[i];
    }
    double mean_p = sum / static_cast<double>(count_);
    long f = lround((static_cast<double>(ref_hpa_) - mean_p) / static_cast<double>(kHpaPerFloor));
    if (f < -15) {
        f = -15;
    } else if (f > 15) {
        f = 15;
    }
    return static_cast<int8_t>(f);
}

} // namespace trata
