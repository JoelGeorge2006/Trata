#include "lora_hopper.h"

#include <string.h>

namespace trata {

uint32_t lora_toa_ms(size_t payload_bytes, uint8_t sf) {
    // Semtech SX127x LoRa symbol time Ts = (2^SF) / BW_Hz. For BW = 125 kHz:
    // SF10: Ts = 8.192 ms, SF11: Ts = 16.384 ms
    float ts_ms = static_cast<float>(1u << sf) / 125.0f;
    float t_preamble = (8.0f + 4.25f) * ts_ms;
    int de = (sf >= 11) ? 1 : 0; // LowDataRateOptimize at SF11+ BW125
    int num = 8 * static_cast<int>(payload_bytes) - 4 * static_cast<int>(sf) + 28 + 16;
    int denom = 4 * (static_cast<int>(sf) - 2 * de);
    int n_payload_sym = 8;
    if (num > 0 && denom > 0) {
        int ceil_div = (num + denom - 1) / denom;
        n_payload_sym += ceil_div * 5; // CR 4/5 -> 5
    }
    return static_cast<uint32_t>(t_preamble + static_cast<float>(n_payload_sym) * ts_ms + 0.5f);
}

void LoraHopper::init(LoraHopperState *st, uint16_t device_id) {
    memset(st, 0, sizeof(*st));
    st->state = CaseFlowState::DEEP_SLEEP;
    st->device_id = device_id;
    st->seq = 1;
    st->channel_idx = 0;
    st->sf = kCaseLoraSfPrimary;
}

HopperStepOut LoraHopper::on_triple_tap(LoraHopperState *st, uint64_t now_ms) {
    HopperStepOut out = {};
    st->state = CaseFlowState::CAPTURING_10S;
    st->capture_start_ms = now_ms;
    st->ack_received = false;
    st->attempt = 0;
    st->sf = kCaseLoraSfPrimary;
    out.buzzer = BuzzerCue::DOUBLE_BEEP;
    return out;
}

HopperStepOut LoraHopper::on_capture_complete(LoraHopperState *st, uint64_t now_ms) {
    (void)now_ms;
    HopperStepOut out = {};
    st->state = CaseFlowState::AI_PROCESSING;
    out.buzzer = BuzzerCue::SINGLE_LONG_BEEP;
    return out;
}

static uint8_t pick_ready_channel(const LoraHopperState *st, uint8_t preferred, uint64_t now_ms) {
    for (size_t i = 0; i < kIn865NumChannels; ++i) {
        uint8_t idx = static_cast<uint8_t>((preferred + i) % kIn865NumChannels);
        if (now_ms >= st->channel_ready_ms[idx]) {
            return idx;
        }
    }
    return preferred;
}

HopperStepOut LoraHopper::start_sos_tx(LoraHopperState *st, size_t pkt_len, uint64_t now_ms) {
    HopperStepOut out = {};
    st->channel_idx = pick_ready_channel(st, st->channel_idx, now_ms);
    st->sf = (st->attempt >= 2) ? kCaseLoraSfFallback : kCaseLoraSfPrimary;
    st->state = CaseFlowState::LORA_TX_WAIT_ACK;
    st->rx_deadline_ms = now_ms + lora_toa_ms(pkt_len, st->sf) + kCaseAckRxWindowMs;

    out.start_lora_tx = true;
    out.channel_idx = st->channel_idx;
    out.freq_mhz = kIn865ChannelsMHz[st->channel_idx];
    out.sf = st->sf;
    return out;
}

void LoraHopper::on_tx_done(LoraHopperState *st, size_t pkt_len, uint64_t now_ms) {
    uint32_t toa = lora_toa_ms(pkt_len, st->sf);
    uint64_t quiet = static_cast<uint64_t>(toa) * (kDutyCycleDenominator - 1);
    st->channel_ready_ms[st->channel_idx] = now_ms + quiet;
}

HopperStepOut LoraHopper::on_ack_received(LoraHopperState *st, const CaseAckPacket &ack, uint64_t now_ms) {
    HopperStepOut out = {};
    if (ack.device_id != st->device_id || ack.seq != st->seq) {
        return out;
    }
    st->ack_received = true;
    st->state = CaseFlowState::ACK_CONFIRMED_BEACON;
    st->last_beacon_ms = now_ms;
    st->seq = static_cast<uint8_t>(st->seq + 1);
    out.buzzer = BuzzerCue::TRIPLE_BEEP;
    out.enter_beacon_sleep = true;
    return out;
}

HopperStepOut LoraHopper::tick(LoraHopperState *st, size_t pkt_len, uint64_t now_ms) {
    HopperStepOut out = {};
    if (st->state == CaseFlowState::LORA_TX_WAIT_ACK) {
        if (now_ms >= st->rx_deadline_ms) {
            st->attempt++;
            if (st->attempt >= kMaxTxAttempts) {
                // Retries exhausted: enter low-power GPS beacon loop on next seq
                st->state = CaseFlowState::ACK_CONFIRMED_BEACON;
                st->last_beacon_ms = now_ms;
                st->seq = static_cast<uint8_t>(st->seq + 1);
                out.enter_beacon_sleep = true;
                return out;
            }
            // Hop to next IN865 channel
            st->channel_idx = static_cast<uint8_t>((st->channel_idx + 1) % kIn865NumChannels);
            uint8_t ready_ch = pick_ready_channel(st, st->channel_idx, now_ms);
            st->channel_idx = ready_ch;
            uint64_t ch_ready = st->channel_ready_ms[ready_ch];
            st->next_tx_ms = (ch_ready > now_ms) ? ch_ready : (now_ms + 200);
            st->state = CaseFlowState::HOP_RETRY_WAIT;
        }
    } else if (st->state == CaseFlowState::HOP_RETRY_WAIT) {
        if (now_ms >= st->next_tx_ms) {
            return start_sos_tx(st, pkt_len, now_ms);
        }
    }
    return out;
}

} // namespace trata
