#pragma once

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

#include "case_packet.h"
#include "trata_config.h"

namespace trata {

enum class CaseFlowState : uint8_t {
    DEEP_SLEEP = 0,
    CAPTURING_10S = 1,
    AI_PROCESSING = 2,
    LORA_TX_WAIT_ACK = 3,
    HOP_RETRY_WAIT = 4,
    ACK_CONFIRMED_BEACON = 5
};

enum class BuzzerCue : uint8_t {
    NONE = 0,
    DOUBLE_BEEP = 1,     // Capture started (immediately on 3 valid taps)
    SINGLE_LONG_BEEP = 2,// Capture stopped (at 10-second mark)
    TRIPLE_BEEP = 3      // LoRa ACK received
};

struct LoraHopperState {
    CaseFlowState state;
    uint16_t device_id;
    uint8_t seq;
    uint8_t channel_idx;
    uint8_t sf;
    uint8_t attempt;
    bool ack_received;
    uint64_t capture_start_ms;
    uint64_t next_tx_ms;
    uint64_t rx_deadline_ms;
    uint64_t channel_ready_ms[kIn865NumChannels];
    uint64_t last_beacon_ms;
};

struct HopperStepOut {
    BuzzerCue buzzer;
    bool start_lora_tx;
    uint8_t channel_idx;
    float freq_mhz;
    uint8_t sf;
    bool enter_beacon_sleep;
};

/**
 * Compute approximate LoRa Time-on-Air in milliseconds for explicit header, CR 4/5, BW 125 kHz.
 */
uint32_t lora_toa_ms(size_t payload_bytes, uint8_t sf);

/**
 * IN865 Frequency-Hopping, Duty-Cycle, Retry & ACK Controller.
 */
class LoraHopper {
public:
    void init(LoraHopperState *st, uint16_t device_id);

    /** Call when 3-tap trigger is confirmed: returns DOUBLE_BEEP cue and starts 10s capture. */
    HopperStepOut on_triple_tap(LoraHopperState *st, uint64_t now_ms);

    /** Call at 10s mark when capture finishes: returns SINGLE_LONG_BEEP cue. */
    HopperStepOut on_capture_complete(LoraHopperState *st, uint64_t now_ms);

    /** Call when <=85B packet is ready for LoRa TX. Picks duty-cycle-ready IN865 channel. */
    HopperStepOut start_sos_tx(LoraHopperState *st, size_t pkt_len, uint64_t now_ms);

    /** Call when a LoRa TX finishes on air; updates per-channel 1% duty-cycle cooldown. */
    void on_tx_done(LoraHopperState *st, size_t pkt_len, uint64_t now_ms);

    /** Call when a valid CaseAckPacket arrives for this device & seq. Returns TRIPLE_BEEP. */
    HopperStepOut on_ack_received(LoraHopperState *st, const CaseAckPacket &ack, uint64_t now_ms);

    /** Periodic tick to handle RX timeout -> channel hop -> duty-cycle-aware retry or beacon. */
    HopperStepOut tick(LoraHopperState *st, size_t pkt_len, uint64_t now_ms);
};

} // namespace trata
