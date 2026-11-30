#include "edge_audio_ai.h"

#include <ctype.h>
#include <math.h>
#include <stdio.h>
#include <string.h>

namespace trata {

// Standard IMA-ADPCM step size and index tables
static const int16_t kImaStepTable[89] = {
    7, 8, 9, 10, 11, 12, 13, 14, 16, 17, 19, 21, 23, 25, 28, 31, 34, 37, 41, 45,
    50, 55, 60, 66, 73, 80, 88, 97, 107, 118, 130, 143, 157, 173, 190, 209, 230,
    253, 279, 307, 337, 371, 408, 449, 494, 544, 598, 658, 724, 796, 876, 963,
    1060, 1166, 1282, 1411, 1552, 1707, 1878, 2066, 2272, 2499, 2749, 3024, 3327,
    3660, 4026, 4428, 4871, 5358, 5894, 6484, 7132, 7845, 8630, 9493, 10442,
    11487, 12635, 13899, 15289, 16818, 18500, 20350, 22385, 24623, 27086, 29794,
    32767
};

static const int8_t kImaIndexTable[16] = {
    -1, -1, -1, -1, 2, 4, 6, 8,
    -1, -1, -1, -1, 2, 4, 6, 8
};

static uint8_t adpcm_encode_nibble(int16_t sample, int16_t &prev, int8_t &idx) {
    int32_t diff = static_cast<int32_t>(sample) - static_cast<int32_t>(prev);
    uint8_t nibble = 0;
    if (diff < 0) {
        nibble = 8;
        diff = -diff;
    }
    int32_t step = kImaStepTable[idx];
    int32_t delta = step >> 3;

    if (diff >= step) {
        nibble |= 4;
        diff -= step;
        delta += step;
    }
    step >>= 1;
    if (diff >= step) {
        nibble |= 2;
        diff -= step;
        delta += step;
    }
    step >>= 1;
    if (diff >= step) {
        nibble |= 1;
        delta += step;
    }

    int32_t pred = static_cast<int32_t>(prev) + ((nibble & 8) ? -delta : delta);
    if (pred > 32767) {
        pred = 32767;
    } else if (pred < -32768) {
        pred = -32768;
    }
    prev = static_cast<int16_t>(pred);

    int32_t next_idx = static_cast<int32_t>(idx) + kImaIndexTable[nibble];
    if (next_idx < 0) {
        next_idx = 0;
    } else if (next_idx > 88) {
        next_idx = 88;
    }
    idx = static_cast<int8_t>(next_idx);
    return nibble;
}

size_t ImaAdpcmState::encode(const int16_t *pcm, size_t num_samples, uint8_t *out_bytes, size_t out_cap) {
    if (!pcm || !out_bytes || num_samples == 0) {
        return 0;
    }
    size_t needed = (num_samples + 1) / 2;
    if (out_cap < needed) {
        return 0;
    }
    for (size_t i = 0; i < num_samples; i += 2) {
        uint8_t n0 = adpcm_encode_nibble(pcm[i], prev_sample, step_index);
        uint8_t n1 = (i + 1 < num_samples) ? adpcm_encode_nibble(pcm[i + 1], prev_sample, step_index) : 0;
        out_bytes[i / 2] = static_cast<uint8_t>((n1 << 4) | (n0 & 0x0Fu));
    }
    return needed;
}

void EdgeAudioAi::reset() {
    hp_prev_x_ = 0.0f;
    hp_prev_y_ = 0.0f;
    lp_prev_y_ = 0.0f;
    mid_prev_y_ = 0.0f;
    noise_floor_ = 120.0f;
    total_frames_ = 0;
    speech_frames_ = 0;
    burst_count_ = 0;
    in_speech_burst_ = false;
    sum_low_e_ = 0.0f;
    sum_mid_e_ = 0.0f;
    sum_high_e_ = 0.0f;
    sum_zcr_ = 0.0f;
    peak_db_ = -96.0f;
}

void EdgeAudioAi::process_frame(const int16_t *pcm, size_t len) {
    if (!pcm || len == 0) {
        return;
    }
    total_frames_++;

    // Pass 1: DC blocker + 3.4 kHz low-pass + 3-band decomposition
    float e_total = 0.0f;
    float e_low = 0.0f;
    float e_mid = 0.0f;
    float e_high = 0.0f;
    uint32_t zcr = 0;
    float prev_clean = 0.0f;

    for (size_t i = 0; i < len; ++i) {
        float x = static_cast<float>(pcm[i]);
        // High-pass ~150 Hz
        float hp = x - hp_prev_x_ + 0.94f * hp_prev_y_;
        hp_prev_x_ = x;
        hp_prev_y_ = hp;

        // Low-pass ~3.4 kHz (alpha ~0.58 at 16 kHz)
        float lp = lp_prev_y_ + 0.58f * (hp - lp_prev_y_);
        lp_prev_y_ = lp;

        // Sub-band split (~900 Hz)
        float low = mid_prev_y_ + 0.28f * (lp - mid_prev_y_);
        mid_prev_y_ = low;
        float high = hp - lp;
        float mid = lp - low;

        e_total += lp * lp;
        e_low += low * low;
        e_mid += mid * mid;
        e_high += high * high;

        if (i > 0 && ((lp >= 0.0f) != (prev_clean >= 0.0f))) {
            zcr++;
        }
        prev_clean = lp;
    }

    float n = static_cast<float>(len);
    float rms = sqrtf(e_total / n);
    float db = 20.0f * log10f((rms + 1.0f) / 32768.0f);

    // Adaptive noise-floor tracking (fast decay on quiet frames, slow rise)
    if (total_frames_ <= 5) {
        noise_floor_ = (noise_floor_ * 0.5f) + (rms * 0.5f);
    } else if (rms < noise_floor_ * 1.25f) {
        noise_floor_ = (noise_floor_ * 0.90f) + (rms * 0.10f);
    } else {
        noise_floor_ = (noise_floor_ * 0.995f) + (rms * 0.005f);
    }

    // Spectral subtraction / noise gate: strip background noise
    float clean_rms = rms - (noise_floor_ * 1.35f);
    if (clean_rms < 0.0f) {
        clean_rms = 0.0f;
    }

    float zcr_rate = static_cast<float>(zcr) / n;
    // Voice Activity Detection: clean energy above floor + speech-like ZCR
    bool is_speech = (clean_rms > 180.0f) && (rms > noise_floor_ * 1.8f) &&
                     (zcr_rate >= 0.02f && zcr_rate <= 0.45f);

    if (is_speech) {
        speech_frames_++;
        if (!in_speech_burst_) {
            in_speech_burst_ = true;
            burst_count_++;
        }
        if (db > peak_db_) {
            peak_db_ = db;
        }
        sum_low_e_ += (e_low / n);
        sum_mid_e_ += (e_mid / n);
        sum_high_e_ += (e_high / n);
        sum_zcr_ += zcr_rate;
    } else {
        in_speech_burst_ = false;
    }
}

void EdgeAudioAi::finalize_summary(char *out_text,
                                   size_t out_cap,
                                   CaseIntent *out_intent,
                                   CaseUrgency *out_urgency) const {
    if (!out_text || out_cap == 0) {
        return;
    }

    CaseIntent intent = CaseIntent::GENERAL;
    CaseUrgency urgency = CaseUrgency::HIGH;

    if (speech_frames_ == 0) {
        intent = CaseIntent::GENERAL;
        urgency = CaseUrgency::HIGH;
        snprintf(out_text, out_cap, "SOS 3-TAP SILENT EMERGENCY NO_VOICE_DETECTED");
    } else {
        float avg_zcr = sum_zcr_ / static_cast<float>(speech_frames_);
        float total_band = sum_low_e_ + sum_mid_e_ + sum_high_e_ + 1.0f;
        float high_ratio = sum_high_e_ / total_band;
        float mid_ratio = sum_mid_e_ / total_band;

        // Classify acoustic distress profile
        if (peak_db_ > -12.0f && burst_count_ >= 4 && high_ratio > 0.22f) {
            urgency = CaseUrgency::CRITICAL;
            intent = CaseIntent::STALKING;
            snprintf(out_text, out_cap, "CRIT SOS DISTRESS_VOICE RAPID_SPEECH POSSIBLE_THREAT");
        } else if (peak_db_ > -16.0f && mid_ratio > 0.45f) {
            urgency = CaseUrgency::CRITICAL;
            intent = CaseIntent::ACCIDENT;
            snprintf(out_text, out_cap, "CRIT SOS LOUD_DISTRESS IMPACT_NOISE NEED_ASSISTANCE");
        } else if (avg_zcr < 0.12f && burst_count_ <= 3) {
            urgency = CaseUrgency::HIGH;
            intent = CaseIntent::MEDICAL;
            snprintf(out_text, out_cap, "HIGH SOS LOW_VOICE MEDICAL_OR_INJURY_SUSPECTED");
        } else {
            urgency = CaseUrgency::HIGH;
            intent = CaseIntent::GENERAL;
            snprintf(out_text, out_cap, "HIGH SOS VOICE_CAPTURED OFFGRID_EDGE_ALERT");
        }
    }

    // Enforce strict <=68 byte summary cap
    if (strlen(out_text) > kMaxCaseSummaryBytes) {
        out_text[kMaxCaseSummaryBytes] = '\0';
    }
    if (out_intent) {
        *out_intent = intent;
    }
    if (out_urgency) {
        *out_urgency = urgency;
    }
}

static bool contains_ci(const char *haystack, const char *needle) {
    if (!haystack || !needle) {
        return false;
    }
    size_t nlen = strlen(needle);
    for (const char *p = haystack; *p != '\0'; ++p) {
        size_t i = 0;
        while (i < nlen && p[i] != '\0' &&
               tolower(static_cast<unsigned char>(p[i])) ==
               tolower(static_cast<unsigned char>(needle[i]))) {
            ++i;
        }
        if (i == nlen) {
            return true;
        }
    }
    return false;
}

void EdgeAudioAi::compress_transcript(const char *transcript,
                                      char *out_text,
                                      size_t out_cap,
                                      CaseIntent *out_intent,
                                      CaseUrgency *out_urgency) {
    if (!out_text || out_cap == 0) {
        return;
    }
    if (!transcript || transcript[0] == '\0') {
        snprintf(out_text, out_cap, "SOS EMERGENCY");
        if (out_intent) *out_intent = CaseIntent::GENERAL;
        if (out_urgency) *out_urgency = CaseUrgency::HIGH;
        return;
    }

    CaseIntent intent = CaseIntent::GENERAL;
    CaseUrgency urgency = CaseUrgency::HIGH;

    if (contains_ci(transcript, "stalk") || contains_ci(transcript, "follow") ||
        contains_ci(transcript, "chasing") || contains_ci(transcript, "harass")) {
        intent = CaseIntent::STALKING;
        urgency = CaseUrgency::CRITICAL;
    } else if (contains_ci(transcript, "bleed") || contains_ci(transcript, "chest") ||
               contains_ci(transcript, "medical") || contains_ci(transcript, "asthma") ||
               contains_ci(transcript, "heart") || contains_ci(transcript, "unconscious")) {
        intent = CaseIntent::MEDICAL;
        urgency = CaseUrgency::CRITICAL;
    } else if (contains_ci(transcript, "accident") || contains_ci(transcript, "crash") ||
               contains_ci(transcript, "hit") || contains_ci(transcript, "trapped") ||
               contains_ci(transcript, "fire")) {
        intent = CaseIntent::ACCIDENT;
        urgency = CaseUrgency::CRITICAL;
    }

    // Strip common filler words and collapse whitespace into <=68 bytes
    static const char *const kStopWords[] = {
        "please", "help", "me", "i", "am", "im", "is", "are", "the", "a", "an",
        "at", "in", "on", "to", "someone", "there", "very", "right", "now", "uh", "um"
    };

    char buf[kMaxCaseSummaryBytes + 1];
    size_t out_len = 0;

    const char *p = transcript;
    while (*p != '\0' && out_len < kMaxCaseSummaryBytes) {
        while (*p != '\0' && !isalnum(static_cast<unsigned char>(*p))) {
            ++p;
        }
        if (*p == '\0') {
            break;
        }
        char tok[32];
        size_t tlen = 0;
        while (*p != '\0' && (isalnum(static_cast<unsigned char>(*p)) || *p == '-') && tlen + 1 < sizeof(tok)) {
            tok[tlen++] = *p++;
        }
        tok[tlen] = '\0';

        bool is_stop = false;
        for (size_t s = 0; s < sizeof(kStopWords) / sizeof(kStopWords[0]); ++s) {
            if (strlen(tok) == strlen(kStopWords[s]) && contains_ci(tok, kStopWords[s])) {
                is_stop = true;
                break;
            }
        }
        if (is_stop) {
            continue;
        }

        size_t needed = tlen + (out_len > 0 ? 1 : 0);
        if (out_len + needed > kMaxCaseSummaryBytes) {
            break;
        }
        if (out_len > 0) {
            buf[out_len++] = ' ';
        }
        memcpy(buf + out_len, tok, tlen);
        out_len += tlen;
    }

    if (out_len == 0) {
        snprintf(buf, sizeof(buf), "SOS EMERGENCY");
    } else {
        buf[out_len] = '\0';
    }

    snprintf(out_text, out_cap, "%s", buf);
    if (strlen(out_text) > kMaxCaseSummaryBytes) {
        out_text[kMaxCaseSummaryBytes] = '\0';
    }
    if (out_intent) *out_intent = intent;
    if (out_urgency) *out_urgency = urgency;
}

} // namespace trata
