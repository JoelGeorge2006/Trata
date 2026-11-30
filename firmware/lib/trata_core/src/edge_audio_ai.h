#pragma once

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

#include "case_packet.h"
#include "trata_config.h"

namespace trata {

/**
 * 4:1 IMA-ADPCM encoder for streaming 16-bit mono PCM over BLE to the phone.
 */
struct ImaAdpcmState {
    int16_t prev_sample;
    int8_t step_index;

    void reset() {
        prev_sample = 0;
        step_index = 0;
    }

    /** Encode `num_samples` (must be even) into `out_bytes` (num_samples / 2 bytes). */
    size_t encode(const int16_t *pcm, size_t num_samples, uint8_t *out_bytes, size_t out_cap);
};

/**
 * Standalone Off-Grid Edge AI Audio Processor & Keyword/Intent Extractor.
 *
 * Processes 16 kHz mono PCM in 20 ms frames (320 samples) over the 10-second
 * capture window:
 *   1. DC removal + voice-band filtering + adaptive noise-floor stripping.
 *   2. 3-band spectral energy + ZCR + VAD + syllable burst cadence analysis.
 *   3. Extracts critical emergency intent, urgency, and compact <=68-byte summary.
 */
class EdgeAudioAi {
public:
    static constexpr size_t kFrameSamples = 320; // 20 ms at 16 kHz

    void reset();

    /** Process one 20 ms frame (320 samples) of raw 16 kHz PCM. */
    void process_frame(const int16_t *pcm, size_t len);

    /**
     * Finalize 10-second analysis and format a strict <=68-byte English summary
     * for standalone off-grid LoRa transmission.
     */
    void finalize_summary(char *out_text,
                          size_t out_cap,
                          CaseIntent *out_intent,
                          CaseUrgency *out_urgency) const;

    /**
     * Compress a full multilingual-translated English transcript from the phone
     * (or local ASR) into <=68 bytes while preserving intent, landmarks, and
     * vehicle details.
     */
    static void compress_transcript(const char *transcript,
                                    char *out_text,
                                    size_t out_cap,
                                    CaseIntent *out_intent,
                                    CaseUrgency *out_urgency);

    uint32_t speech_frames() const { return speech_frames_; }
    float noise_floor_rms() const { return noise_floor_; }
    float peak_speech_db() const { return peak_db_; }

private:
    float hp_prev_x_ = 0.0f;
    float hp_prev_y_ = 0.0f;
    float lp_prev_y_ = 0.0f;
    float mid_prev_y_ = 0.0f;

    float noise_floor_ = 120.0f;
    uint32_t total_frames_ = 0;
    uint32_t speech_frames_ = 0;
    uint32_t burst_count_ = 0;
    bool in_speech_burst_ = false;

    float sum_low_e_ = 0.0f;
    float sum_mid_e_ = 0.0f;
    float sum_high_e_ = 0.0f;
    float sum_zcr_ = 0.0f;
    float peak_db_ = -96.0f;
};

} // namespace trata
