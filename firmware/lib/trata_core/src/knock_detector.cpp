#include "knock_detector.h"

#include <algorithm>
#include <math.h>
#include <string.h>

namespace trata {

void KnockDetector::reset() {
    memset(ring_, 0, sizeof(ring_));
    ring_count_ = 0;
    ring_idx_ = 0;
    frame_idx_ = 0;
    prev_db_ = 0.0f;
    prev2_db_ = 0.0f;
    prev_floor_db_ = 0.0f;
    prev2_floor_db_ = 0.0f;
    last_db_ = 0.0f;
    floor_db_ = 0.0f;
    candidate_active_ = false;
    candidate_peak_db_ = 0.0f;
    candidate_peak_ms_ = 0;
    candidate_frames_left_ = 0;
    last_knock_ms_ = 0;
    has_last_knock_ = false;
    memset(knock_times_, 0, sizeof(knock_times_));
    knock_hist_count_ = 0;
    total_knocks_ = 0;
    total_patterns_ = 0;
}

float KnockDetector::frame_db(const int16_t *samples, size_t len) {
    if (!samples || len == 0) {
        return 0.0f;
    }
    double sum_sq = 0.0;
    for (size_t i = 0; i < len; ++i) {
        double s = static_cast<double>(samples[i]);
        sum_sq += s * s;
    }
    double mean_sq = sum_sq / static_cast<double>(len);
    return static_cast<float>(10.0 * log10(mean_sq + 1.0));
}

float KnockDetector::update_floor(float db) {
    ring_[ring_idx_] = db;
    ring_idx_ = (ring_idx_ + 1) % kFloorWindowFrames;
    if (ring_count_ < kFloorWindowFrames) {
        ++ring_count_;
    }

    float sorted[kFloorWindowFrames];
    for (size_t i = 0; i < ring_count_; ++i) {
        sorted[i] = ring_[i];
    }
    // 40th percentile tracks steady background noise without being skewed by brief knocks.
    size_t kth = (ring_count_ * 2) / 5;
    if (kth >= ring_count_) {
        kth = ring_count_ - 1;
    }
    std::nth_element(sorted, sorted + kth, sorted + ring_count_);
    return sorted[kth];
}

bool KnockDetector::confirm_knock(uint64_t t_ms) {
    ++total_knocks_;
    last_knock_ms_ = t_ms;
    has_last_knock_ = true;

    if (knock_hist_count_ < kKnockHistory) {
        knock_times_[knock_hist_count_++] = t_ms;
    } else {
        for (size_t i = 1; i < kKnockHistory; ++i) {
            knock_times_[i - 1] = knock_times_[i];
        }
        knock_times_[kKnockHistory - 1] = t_ms;
    }

    if (knock_hist_count_ >= 3) {
        uint64_t k2 = knock_times_[knock_hist_count_ - 1];
        uint64_t k1 = knock_times_[knock_hist_count_ - 2];
        uint64_t k0 = knock_times_[knock_hist_count_ - 3];
        uint64_t g1 = k1 - k0;
        uint64_t g2 = k2 - k1;
        uint64_t span = k2 - k0;
        if (g1 >= kMinGapMs && g1 <= kMaxGapMs && g2 >= kMinGapMs && g2 <= kMaxGapMs &&
            span <= kMaxPatternSpanMs) {
            ++total_patterns_;
            return true;
        }
    }
    return false;
}

bool KnockDetector::process_frame(const int16_t *samples, size_t len) {
    float db = frame_db(samples, len);
    uint64_t t_ms = frame_idx_ * 10ULL;
    bool pattern_detected = false;

    // Evaluate pending candidate decay before updating the floor with this frame.
    if (candidate_active_) {
        if (db <= candidate_peak_db_ - kDecayDropDb) {
            candidate_active_ = false;
            pattern_detected = confirm_knock(candidate_peak_ms_);
        } else {
            // Allow 1-frame peak adjustment only on the frame immediately following onset
            // (prev2_db_ was below threshold; after a shift, prev2_db_ is the onset frame >= threshold).
            if (candidate_frames_left_ == kDecayWindowFrames &&
                prev2_db_ < (prev2_floor_db_ + kThresholdDb) &&
                db > candidate_peak_db_) {
                candidate_peak_db_ = db;
                candidate_peak_ms_ = t_ms;
                candidate_frames_left_ = kDecayWindowFrames + 1;
            }
            if (candidate_frames_left_ <= 1) {
                candidate_active_ = false;
            } else {
                --candidate_frames_left_;
            }
        }
    }

    // Use the pre-spike floor for onset detection so the spike doesn't raise its own floor.
    float baseline_floor = (ring_count_ >= kWarmupFrames) ? floor_db_ : 0.0f;

    if (!candidate_active_ && frame_idx_ >= kWarmupFrames) {
        bool refractory_ok = !has_last_knock_ || (t_ms - last_knock_ms_) >= kRefractoryMs;
        bool over_thresh = db >= baseline_floor + kThresholdDb;
        // Rise time <= 1 frame: either previous frame was quiet, or knock straddled boundary
        // from a quiet frame two frames back (and wasn't already triggering on prev_db).
        bool prev_below = prev_db_ < (prev_floor_db_ + kThresholdDb);
        bool fast_rise = (prev_db_ < baseline_floor + 8.0f) ||
                         (prev_below && (db - prev_db_) >= 10.0f && prev2_db_ < (prev2_floor_db_ + 5.0f));
        if (refractory_ok && over_thresh && fast_rise) {
            candidate_active_ = true;
            candidate_peak_db_ = db;
            candidate_peak_ms_ = t_ms;
            candidate_frames_left_ = kDecayWindowFrames;
        }
    }

    prev2_floor_db_ = prev_floor_db_;
    prev_floor_db_ = floor_db_;
    prev2_db_ = prev_db_;
    prev_db_ = db;
    last_db_ = db;
    floor_db_ = update_floor(db);
    ++frame_idx_;

    return pattern_detected;
}

} // namespace trata
