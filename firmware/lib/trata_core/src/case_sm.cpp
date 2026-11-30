#include "case_sm.h"

#include <string.h>

namespace trata {

const char *status_state_label(StatusState s) {
    switch (s) {
    case StatusState::IDLE:
        return "IDLE";
    case StatusState::SENDING:
        return "SENDING";
    case StatusState::RETRYING:
        return "RETRY";
    case StatusState::DELIVERED:
        return "RECEIVED";
    case StatusState::RESCUE_ACK:
        return "RESCUE ACK";
    case StatusState::BEACON_FORCED_DEAD:
    case StatusState::BEACON_RETRIES_EXHAUSTED:
        return "BEACON";
    }
    return "IDLE";
}

void CaseSm::set_jitter(JitterFn jitter_fn, void *jitter_ctx) {
    jitter_fn_ = jitter_fn;
    jitter_ctx_ = jitter_ctx;
}

int32_t CaseSm::sample_jitter(int32_t max_abs) const {
    if (!jitter_fn_ || max_abs <= 0) {
        return 0;
    }
    int32_t j = jitter_fn_(max_abs, jitter_ctx_);
    if (j < -max_abs) {
        j = -max_abs;
    } else if (j > max_abs) {
        j = max_abs;
    }
    return j;
}

uint32_t CaseSm::beacon_interval_with_jitter(BeaconTier tier) const {
    int32_t base = 0;
    int32_t jit = 0;
    switch (tier) {
    case BeaconTier::FAST:
        base = static_cast<int32_t>(kBeaconFastIntervalMs);
        jit = sample_jitter(kBeaconFastJitterMs);
        break;
    case BeaconTier::MEDIUM:
        base = static_cast<int32_t>(kBeaconMedIntervalMs);
        jit = sample_jitter(kBeaconMedJitterMs);
        break;
    case BeaconTier::SLOW:
        base = static_cast<int32_t>(kBeaconSlowIntervalMs);
        jit = sample_jitter(kBeaconSlowJitterMs);
        break;
    }
    int32_t total = base + jit;
    return total > 100 ? static_cast<uint32_t>(total) : 100U;
}

void CaseSm::set_led(CaseRtcState *st, LedPattern pat, uint64_t now_ms) {
    if (st->led_pattern != pat) {
        st->led_pattern = pat;
        st->led_pattern_since_ms = now_ms;
    }
}

void CaseSm::init_cold(CaseRtcState *st, uint16_t device_id, bool has_saved_seq, uint8_t saved_seq,
                       uint64_t now_ms, JitterFn jitter_fn, void *jitter_ctx) {
    memset(st, 0, sizeof(*st));
    set_jitter(jitter_fn, jitter_ctx);
    st->magic = kRtcMagic;
    st->device_id = device_id;
    st->mode = CaseMode::IDLE;
    st->beacon_tier = BeaconTier::FAST;
    st->status_state = StatusState::IDLE;
    st->eta_min = TRATA_ETA_UNKNOWN;
    st->battery_pct = 100;
    st->spoken_floor = TRATA_FLOOR_UNKNOWN;
    st->baro_floor = TRATA_FLOOR_UNKNOWN;
    st->last_lat_e7 = TRATA_LATLON_NONE;
    st->last_lon_e7 = TRATA_LATLON_NONE;
    st->last_ping_ms = now_ms;
    seq_store_init(&st->seq_state, has_saved_seq, saved_seq);
    st->led_pattern = LedPattern::OFF;
    st->led_pattern_since_ms = now_ms;
}

void CaseSm::restore_cached_fix(CaseRtcState *st, int32_t lat_e7, int32_t lon_e7) {
    if (lat_e7 != TRATA_LATLON_NONE && lon_e7 != TRATA_LATLON_NONE) {
        st->has_fix = true;
        st->last_lat_e7 = lat_e7;
        st->last_lon_e7 = lon_e7;
    }
}

void CaseSm::restore_cached_profile(CaseRtcState *st, const uint8_t profile_raw[TRATA_PACKET_LEN]) {
    trata_packet_t pkt;
    if (trata_decode(profile_raw, TRATA_PACKET_LEN, &pkt) == TRATA_OK && pkt.type == TRATA_TYPE_PROFILE) {
        st->has_profile = true;
        memcpy(st->profile_raw, profile_raw, TRATA_PACKET_LEN);
    }
}

void CaseSm::restore_cached_sos(CaseRtcState *st, const trata_victim_t &v) {
    st->has_sos = true;
    st->crisis = v.crisis;
    st->urgency = v.urgency;
    st->headcount = v.headcount;
    st->injured = v.injured;
    st->spoken_floor = v.floor;
    st->med_insulin = v.med_insulin;
    st->med_cannot_walk = v.med_cannot_walk;
    st->med_severe_allergy = v.med_severe_allergy;
    if (v.lat_e7 != TRATA_LATLON_NONE && v.lon_e7 != TRATA_LATLON_NONE) {
        st->has_fix = true;
        st->last_lat_e7 = v.lat_e7;
        st->last_lon_e7 = v.lon_e7;
    }
}

void CaseSm::encode_status(const CaseRtcState &st, StatusEvent ev, uint8_t out[9]) {
    out[0] = static_cast<uint8_t>(st.status_state);
    out[1] = static_cast<uint8_t>(ev);
    out[2] = st.last_seq;
    out[3] = st.last_ack_level;
    out[4] = st.eta_min;
    out[5] = st.instruction;
    out[6] = static_cast<uint8_t>((st.device_id >> 8) & 0xFFu);
    out[7] = static_cast<uint8_t>(st.device_id & 0xFFu);
    out[8] = st.battery_pct;
}

void CaseSm::on_ble_connect(CaseRtcState *st, bool connected, uint64_t now_ms, CaseStepActions *act) {
    memset(act, 0, sizeof(*act));
    st->ble_connected = connected;
    if (connected && !st->forced_dead) {
        st->phone_alive = true;
        st->last_ping_ms = now_ms;
    }
}

void CaseSm::start_tx_packet(CaseRtcState *st, const uint8_t bytes[TRATA_PACKET_LEN], uint8_t seq, uint8_t type,
                             uint64_t now_ms, CaseStepActions *act) {
    st->tx_active = true;
    memcpy(st->tx_buf, bytes, TRATA_PACKET_LEN);
    st->tx_seq = seq;
    st->tx_type = type;
    st->retry_attempt = 0;
    st->next_tx_at_ms = now_ms;
    st->last_seq = seq;

    act->send_lora = true;
    memcpy(act->lora_bytes, bytes, TRATA_PACKET_LEN);
    act->lora_seq = seq;
    act->lora_type = type;
}

void CaseSm::start_profile_tx(CaseRtcState *st, uint64_t now_ms, CaseStepActions *act) {
    if (!st->has_profile) {
        return;
    }
    uint8_t buf[TRATA_PACKET_LEN];
    memcpy(buf, st->profile_raw, TRATA_PACKET_LEN);
    uint8_t seq = seq_store_next(&st->seq_state);
    act->nvs_save_dirty = act->nvs_save_dirty || st->seq_state.persist_pending;
    if (trata_stamp(buf, TRATA_PACKET_LEN, st->device_id, seq) == TRATA_OK) {
        start_tx_packet(st, buf, seq, TRATA_TYPE_PROFILE, now_ms, act);
    }
}

void CaseSm::enter_beacon_mode(CaseRtcState *st, StatusState status, LedPattern led, bool send_immediately,
                               bool reset_fast, uint64_t now_ms) {
    bool newly_entering = (st->mode != CaseMode::BEACON);
    st->mode = CaseMode::BEACON;
    st->status_state = status;
    set_led(st, led, now_ms);

    if (newly_entering || reset_fast) {
        st->mode_entered_ms = now_ms;
        st->beacon_tier = BeaconTier::FAST;
        st->first_beacon_sent = false;
        if (st->has_profile && !st->profile_after_beacon_sent) {
            st->profile_after_beacon_pending = true;
        }
    }

    if (send_immediately) {
        st->next_beacon_at_ms = now_ms;
    } else {
        st->next_beacon_at_ms = now_ms + beacon_interval_with_jitter(st->beacon_tier);
    }
}

bool CaseSm::on_ble_tx_write(CaseRtcState *st, const uint8_t *data, size_t len, uint64_t now_ms,
                             CaseStepActions *act) {
    memset(act, 0, sizeof(*act));
    if (st->forced_dead) {
        return false;
    }
    if (!data || len != TRATA_PACKET_LEN) {
        return false;
    }

    trata_packet_t pkt;
    if (trata_decode(data, len, &pkt) != TRATA_OK) {
        return false;
    }
    if (pkt.type != TRATA_TYPE_SOS && pkt.type != TRATA_TYPE_SOS_CONFIRMED && pkt.type != TRATA_TYPE_PROFILE) {
        return false;
    }

    st->phone_alive = true;
    st->last_ping_ms = now_ms;

    if (pkt.type == TRATA_TYPE_PROFILE) {
        uint8_t stamped[TRATA_PACKET_LEN];
        memcpy(stamped, data, TRATA_PACKET_LEN);
        // Stamp with device_id immediately for NVS caching; seq updated when transmitted.
        if (trata_stamp(stamped, TRATA_PACKET_LEN, st->device_id, 0) != TRATA_OK) {
            return false;
        }
        st->has_profile = true;
        memcpy(st->profile_raw, stamped, TRATA_PACKET_LEN);
        st->profile_after_beacon_sent = false;
        act->nvs_save_dirty = true;

        // Setup PROFILE or NET_MODE=1 PROFILE is cached only and NOT transmitted over LoRa (§5.7, §4 D32).
        if (!st->disaster_armed || st->net_mode) {
            return true;
        }

        // During active emergency, transmit after active SOS finishes (or immediately if idle).
        if (st->tx_active) {
            st->queued_profile_tx = true;
        } else {
            start_profile_tx(st, now_ms, act);
        }
        return true;
    }

    // SOS or SOS_CONFIRMED (§4, §3.2, §3.3, D32)
    st->disaster_armed = true;
    st->has_sos = true;
    st->crisis = pkt.u.victim.crisis;
    st->urgency = pkt.u.victim.urgency;
    st->headcount = pkt.u.victim.headcount;
    st->injured = pkt.u.victim.injured;
    st->spoken_floor = pkt.u.victim.floor;
    st->med_insulin = pkt.u.victim.med_insulin;
    st->med_cannot_walk = pkt.u.victim.med_cannot_walk;
    st->med_severe_allergy = pkt.u.victim.med_severe_allergy;

    if (pkt.u.victim.lat_e7 != TRATA_LATLON_NONE && pkt.u.victim.lon_e7 != TRATA_LATLON_NONE) {
        st->has_fix = true;
        st->last_lat_e7 = pkt.u.victim.lat_e7;
        st->last_lon_e7 = pkt.u.victim.lon_e7;
    }

    st->profile_after_beacon_sent = false;

    // In NET_MODE=1, phone is delivering over the internet; cache only and do NOT send over LoRa (§4, D32).
    if (st->net_mode) {
        act->nvs_save_dirty = true;
        return true;
    }

    uint8_t seq = seq_store_next(&st->seq_state);
    uint8_t stamped[TRATA_PACKET_LEN];
    memcpy(stamped, data, TRATA_PACKET_LEN);
    if (trata_stamp(stamped, TRATA_PACKET_LEN, st->device_id, seq) != TRATA_OK) {
        return false;
    }

    // If a PROFILE frame was actively in flight when SOS/SOS_CONFIRMED supersedes it, re-queue it.
    if (st->tx_active && st->tx_type == TRATA_TYPE_PROFILE) {
        st->queued_profile_tx = true;
    }

    st->mode = CaseMode::DISASTER_TX;
    st->beacon_tier = BeaconTier::FAST;
    st->mode_entered_ms = now_ms;
    st->status_state = StatusState::SENDING;
    set_led(st, LedPattern::SENDING_YELLOW, now_ms);

    start_tx_packet(st, stamped, seq, pkt.type, now_ms, act);
    act->notify_status = true;
    act->notify_event = StatusEvent::NONE;
    act->nvs_save_dirty = true;
    return true;
}

bool CaseSm::on_ble_control_write(CaseRtcState *st, const uint8_t *data, size_t len, uint64_t now_ms,
                                  CaseStepActions *act) {
    memset(act, 0, sizeof(*act));
    if (st->forced_dead || !data || len < 1) {
        return false;
    }

    switch (static_cast<ControlOpcode>(data[0])) {
    case ControlOpcode::PING:
        st->phone_alive = true;
        st->last_ping_ms = now_ms;
        return true;

    case ControlOpcode::ENTER_DISASTER:
        st->disaster_armed = true;
        st->phone_alive = true;
        st->last_ping_ms = now_ms;
        return true;

    case ControlOpcode::STAND_DOWN:
        st->mode = CaseMode::IDLE;
        st->beacon_tier = BeaconTier::FAST;
        st->disaster_armed = false;
        st->forced_dead = false;
        st->net_mode = false;
        st->phone_alive = st->ble_connected;
        st->last_ping_ms = now_ms;
        st->mode_entered_ms = now_ms;
        st->forced_dead_entered_ms = 0;
        st->tx_active = false;
        st->tx_seq = 0;
        st->tx_type = 0;
        st->retry_attempt = 0;
        st->next_tx_at_ms = 0;
        st->queued_profile_tx = false;
        st->next_beacon_at_ms = 0;
        st->first_beacon_sent = false;
        st->profile_after_beacon_pending = false;
        st->profile_after_beacon_sent = false;
        st->signs_of_life_beacons_left = 0;
        st->last_ack_level = 0;
        st->eta_min = TRATA_ETA_UNKNOWN;
        st->instruction = 0;
        st->status_state = StatusState::IDLE;
        set_led(st, LedPattern::OFF, now_ms);
        act->notify_status = true;
        act->notify_event = StatusEvent::NONE;
        return true;

    case ControlOpcode::SET_BARO_REF:
        act->request_set_baro_ref = true;
        return true;

    case ControlOpcode::NET_MODE:
        if (len != 2 || (data[1] != 0 && data[1] != 1)) {
            return false;
        }
        st->net_mode = (data[1] == 1);
        st->phone_alive = true;
        st->last_ping_ms = now_ms;
        return true;
    }
    return false;
}

void CaseSm::on_button_event(CaseRtcState *st, ButtonEvent ev, uint64_t now_ms, CaseStepActions *act) {
    memset(act, 0, sizeof(*act));
    switch (ev) {
    case ButtonEvent::NONE:
        return;

    case ButtonEvent::SHORT_PRESS:
        if (st->forced_dead) {
            return;
        }
        if (st->ble_connected) {
            act->notify_status = true;
            act->notify_event = StatusEvent::BTN_SHORT;
        } else {
            st->disaster_armed = true;
            st->phone_alive = false;
            st->net_mode = false;
            enter_beacon_mode(st, StatusState::BEACON_RETRIES_EXHAUSTED, LedPattern::SENDING_YELLOW,
                              /*send_immediately=*/true, /*reset_fast=*/true, now_ms);
            build_and_start_beacon(st, now_ms, act);
        }
        return;

    case ButtonEvent::LONG_PRESS:
        if (!st->forced_dead) {
            st->forced_dead = true;
            st->disaster_armed = true;
            st->phone_alive = false;
            st->net_mode = false;
            st->forced_dead_entered_ms = now_ms;
            st->tx_active = false;
            st->queued_profile_tx = false;
            enter_beacon_mode(st, StatusState::BEACON_FORCED_DEAD, LedPattern::FORCED_DEAD_RED,
                              /*send_immediately=*/true, /*reset_fast=*/true, now_ms);
            act->notify_status = true;
            act->notify_event = StatusEvent::BTN_LONG;
            act->request_ble_disable = true;
            build_and_start_beacon(st, now_ms, act);
        } else {
            // Second long-press clears forced-dead override and re-enables BLE (§4).
            st->forced_dead = false;
            st->phone_alive = st->ble_connected;
            st->last_ping_ms = now_ms;
            if (st->last_ack_level == TRATA_ACK_RESCUE) {
                st->status_state = StatusState::RESCUE_ACK;
                set_led(st, LedPattern::RESCUE_GREEN_DOUBLE, now_ms);
            } else if (st->last_ack_level == TRATA_ACK_RECEIVED) {
                st->status_state = StatusState::DELIVERED;
                set_led(st, LedPattern::RECEIVED_GREEN, now_ms);
            } else {
                st->status_state = StatusState::BEACON_RETRIES_EXHAUSTED;
                set_led(st, LedPattern::RETRYING_RED, now_ms);
            }
            act->request_ble_enable = true;
            if (st->ble_connected) {
                act->notify_status = true;
                act->notify_event = StatusEvent::BTN_LONG;
            }
        }
        return;

    case ButtonEvent::VERY_LONG_PRESS:
        // Local stand down (§4)
        st->mode = CaseMode::IDLE;
        st->beacon_tier = BeaconTier::FAST;
        st->disaster_armed = false;
        st->forced_dead = false;
        st->net_mode = false;
        st->phone_alive = st->ble_connected;
        st->last_ping_ms = now_ms;
        st->mode_entered_ms = now_ms;
        st->forced_dead_entered_ms = 0;
        st->tx_active = false;
        st->tx_seq = 0;
        st->tx_type = 0;
        st->retry_attempt = 0;
        st->next_tx_at_ms = 0;
        st->queued_profile_tx = false;
        st->next_beacon_at_ms = 0;
        st->first_beacon_sent = false;
        st->profile_after_beacon_pending = false;
        st->profile_after_beacon_sent = false;
        st->signs_of_life_beacons_left = 0;
        st->last_ack_level = 0;
        st->eta_min = TRATA_ETA_UNKNOWN;
        st->instruction = 0;
        st->status_state = StatusState::IDLE;
        set_led(st, LedPattern::OFF, now_ms);
        act->request_ble_enable = true;
        act->notify_status = true;
        act->notify_event = StatusEvent::NONE;
        return;
    }
}

void CaseSm::on_knock_pattern(CaseRtcState *st) {
    // Sticky for the next 2 beacons (§6.6).
    st->signs_of_life_beacons_left = 2;
}

void CaseSm::on_baro_floor(CaseRtcState *st, int8_t floor) {
    if (floor == TRATA_FLOOR_UNKNOWN) {
        st->has_baro_floor = false;
        st->baro_floor = TRATA_FLOOR_UNKNOWN;
    } else {
        st->has_baro_floor = true;
        st->baro_floor = floor;
    }
}

void CaseSm::on_battery_pct(CaseRtcState *st, uint8_t pct, CaseStepActions *act) {
    memset(act, 0, sizeof(*act));
    uint8_t prev = st->battery_pct;
    st->battery_pct = pct > 100 ? 100 : pct;
    if (prev > 15 && st->battery_pct <= 15 && st->ble_connected && !st->forced_dead) {
        act->notify_status = true;
        act->notify_event = StatusEvent::LOW_BATTERY;
    }
}

void CaseSm::build_and_start_beacon(CaseRtcState *st, uint64_t now_ms, CaseStepActions *act) {
    trata_victim_t v = {};
    v.type = TRATA_TYPE_BEACON;
    v.device_id = st->device_id;
    v.seq = seq_store_next(&st->seq_state);

    if (st->has_fix) {
        v.lat_e7 = st->last_lat_e7;
        v.lon_e7 = st->last_lon_e7;
    } else {
        v.lat_e7 = TRATA_LATLON_NONE;
        v.lon_e7 = TRATA_LATLON_NONE;
    }

    if (st->has_sos) {
        v.crisis = st->crisis;
        v.urgency = st->urgency;
        v.headcount = st->headcount;
        v.injured = st->injured;
        v.med_insulin = st->med_insulin;
        v.med_cannot_walk = st->med_cannot_walk;
        v.med_severe_allergy = st->med_severe_allergy;
    } else {
        v.crisis = TRATA_CRISIS_UNSPECIFIED;
        v.urgency = TRATA_URGENCY_UNKNOWN;
        v.headcount = TRATA_COUNT_UNKNOWN;
        v.injured = TRATA_COUNT_UNKNOWN;
        if (st->has_profile) {
            trata_packet_t prof;
            if (trata_decode(st->profile_raw, TRATA_PACKET_LEN, &prof) == TRATA_OK &&
                prof.type == TRATA_TYPE_PROFILE) {
                uint8_t bits = trata_med_bits_from_profile(prof.u.profile.med_flags);
                v.med_insulin = (bits & TRATA_SOS_MED_INSULIN) != 0;
                v.med_cannot_walk = (bits & TRATA_SOS_MED_CANNOT_WALK) != 0;
                v.med_severe_allergy = (bits & TRATA_SOS_MED_SEVERE_ALLERGY) != 0;
            }
        }
    }

    if (st->has_sos && st->spoken_floor != TRATA_FLOOR_UNKNOWN) {
        v.floor = st->spoken_floor;
    } else if (st->has_baro_floor) {
        v.floor = st->baro_floor;
    } else {
        v.floor = TRATA_FLOOR_UNKNOWN;
    }

    v.phone_alive = st->phone_alive && !st->forced_dead;
    v.signs_of_life = (st->signs_of_life_beacons_left > 0);
    if (st->signs_of_life_beacons_left > 0) {
        --st->signs_of_life_beacons_left;
    }

    uint8_t bytes[TRATA_PACKET_LEN];
    if (trata_encode_victim(&v, bytes) == TRATA_OK) {
        st->first_beacon_sent = true;
        start_tx_packet(st, bytes, v.seq, TRATA_TYPE_BEACON, now_ms, act);
        act->nvs_save_dirty = st->seq_state.persist_pending;
    }
}

bool CaseSm::on_lora_rx(CaseRtcState *st, const uint8_t *bytes, size_t len, uint64_t now_ms,
                        CaseStepActions *act) {
    memset(act, 0, sizeof(*act));
    if (!st->tx_active || !bytes || len != TRATA_PACKET_LEN) {
        return false;
    }

    trata_packet_t pkt;
    if (trata_decode(bytes, len, &pkt) != TRATA_OK || pkt.type != TRATA_TYPE_ACK) {
        return false;
    }
    const trata_ack_t &ack = pkt.u.ack;
    if (ack.device_id != st->device_id || ack.seq != st->tx_seq) {
        return false;
    }

    uint8_t prev_ack_level = st->last_ack_level;
    st->tx_active = false;
    st->last_ack_level = ack.ack_level;
    st->eta_min = ack.eta_min;
    st->instruction = ack.instruction;
    st->last_seq = ack.seq;

    if (ack.ack_level == TRATA_ACK_RESCUE) {
        st->status_state = StatusState::RESCUE_ACK;
        set_led(st, LedPattern::RESCUE_GREEN_DOUBLE, now_ms);
        st->beacon_tier = BeaconTier::SLOW;
        if (prev_ack_level < TRATA_ACK_RESCUE) {
            act->buzzer_event = BuzzerEvent::DOUBLE_BEEP;
        }
    } else {
        if (!st->forced_dead) {
            st->status_state = StatusState::DELIVERED;
        }
        set_led(st, LedPattern::RECEIVED_GREEN, now_ms);
        if (prev_ack_level == 0) {
            act->buzzer_event = BuzzerEvent::SHORT_CHIRP;
        }
        bool in_forced_dead_grace =
            st->forced_dead && (now_ms - st->forced_dead_entered_ms) < kForcedDeadGraceMs;
        if (!in_forced_dead_grace && st->beacon_tier < BeaconTier::MEDIUM) {
            st->beacon_tier = BeaconTier::MEDIUM;
        }
    }

    act->notify_status = true;
    act->notify_event = StatusEvent::NONE;

    if (st->mode == CaseMode::DISASTER_TX) {
        // Enter follow mode (§3.3) now that the SOS/SOS_CONFIRMED is ACKed.
        st->mode = CaseMode::BEACON;
        st->mode_entered_ms = now_ms;
        st->first_beacon_sent = false;
        st->profile_after_beacon_pending = false;
        if (st->queued_profile_tx) {
            st->queued_profile_tx = false;
            start_profile_tx(st, now_ms, act);
        } else {
            st->next_beacon_at_ms = now_ms + beacon_interval_with_jitter(st->beacon_tier);
        }
        return true;
    }

    if (st->mode == CaseMode::BEACON) {
        if (st->tx_type == TRATA_TYPE_PROFILE) {
            st->profile_after_beacon_sent = true;
        }
        if (st->queued_profile_tx) {
            st->queued_profile_tx = false;
            st->profile_after_beacon_pending = false;
            start_profile_tx(st, now_ms, act);
            return true;
        }
        if (st->tx_type == TRATA_TYPE_BEACON && st->profile_after_beacon_pending &&
            !st->profile_after_beacon_sent && st->has_profile) {
            st->profile_after_beacon_pending = false;
            st->profile_after_beacon_sent = true;
            start_profile_tx(st, now_ms, act);
            return true;
        }
        st->next_beacon_at_ms = now_ms + beacon_interval_with_jitter(st->beacon_tier);
    }

    return true;
}

void CaseSm::on_rx_window_timeout(CaseRtcState *st, uint64_t now_ms, CaseStepActions *act) {
    memset(act, 0, sizeof(*act));
    if (!st->tx_active) {
        return;
    }

    if (st->tx_type == TRATA_TYPE_BEACON) {
        st->tx_active = false;
        if (st->queued_profile_tx) {
            st->queued_profile_tx = false;
            st->profile_after_beacon_pending = false;
            start_profile_tx(st, now_ms, act);
            return;
        }
        if (st->profile_after_beacon_pending && !st->profile_after_beacon_sent && st->has_profile) {
            st->profile_after_beacon_pending = false;
            st->profile_after_beacon_sent = true;
            start_profile_tx(st, now_ms, act);
            return;
        }
        st->next_beacon_at_ms = now_ms + beacon_interval_with_jitter(st->beacon_tier);
        return;
    }

    // Retries for SOS / SOS_CONFIRMED / PROFILE (§3.2)
    ++st->retry_attempt;
    if (st->retry_attempt < kMaxTxAttempts) {
        uint32_t delay = kRetryDelaysMs[st->retry_attempt - 1];
        int32_t jit = sample_jitter(kRetryJitterMs);
        int32_t total = static_cast<int32_t>(delay) + jit;
        st->next_tx_at_ms = now_ms + static_cast<uint64_t>(total > 100 ? total : 100);

        if (st->mode == CaseMode::DISASTER_TX && st->status_state != StatusState::RETRYING) {
            st->status_state = StatusState::RETRYING;
            set_led(st, LedPattern::RETRYING_RED, now_ms);
            act->notify_status = true;
            act->notify_event = StatusEvent::NONE;
        }
        return;
    }

    // 5 failed attempts -> retries exhausted
    st->tx_active = false;
    if (st->mode == CaseMode::DISASTER_TX) {
        st->queued_profile_tx = false;
        enter_beacon_mode(st, StatusState::BEACON_RETRIES_EXHAUSTED, LedPattern::RETRYING_RED,
                          /*send_immediately=*/false, /*reset_fast=*/true, now_ms);
        act->notify_status = true;
        act->notify_event = StatusEvent::NONE;
    } else if (st->mode == CaseMode::BEACON) {
        if (st->queued_profile_tx) {
            st->queued_profile_tx = false;
            st->profile_after_beacon_pending = false;
            start_profile_tx(st, now_ms, act);
            return;
        }
        st->next_beacon_at_ms = now_ms + beacon_interval_with_jitter(st->beacon_tier);
    }
}

void CaseSm::update_tier_aging(CaseRtcState *st, uint64_t now_ms) {
    if (st->mode != CaseMode::BEACON) {
        return;
    }
    uint64_t elapsed = now_ms - st->mode_entered_ms;
    if (elapsed >= kBeaconMedEndMs) {
        st->beacon_tier = BeaconTier::SLOW;
    } else if (elapsed >= kBeaconFastDurationMs && st->beacon_tier < BeaconTier::MEDIUM) {
        st->beacon_tier = BeaconTier::MEDIUM;
    }
}

void CaseSm::tick(CaseRtcState *st, uint64_t now_ms, CaseStepActions *act) {
    memset(act, 0, sizeof(*act));

    // Phone heartbeat liveness (§4): 30 s timeout only while disaster mode is active.
    if (st->disaster_armed && !st->forced_dead && st->phone_alive &&
        (now_ms - st->last_ping_ms) >= kPhoneHeartbeatTimeoutMs) {
        st->phone_alive = false;
        st->net_mode = false;
        if (st->mode != CaseMode::BEACON) {
            st->tx_active = false;
            enter_beacon_mode(st, StatusState::BEACON_RETRIES_EXHAUSTED, LedPattern::FORCED_DEAD_RED,
                              /*send_immediately=*/true, /*reset_fast=*/true, now_ms);
            act->notify_status = true;
            act->notify_event = StatusEvent::NONE;
        }
    }

    if (st->tx_active) {
        if (st->retry_attempt > 0 && now_ms >= st->next_tx_at_ms) {
            st->last_seq = st->tx_seq;
            act->send_lora = true;
            memcpy(act->lora_bytes, st->tx_buf, TRATA_PACKET_LEN);
            act->lora_seq = st->tx_seq;
            act->lora_type = st->tx_type;
        }
        return;
    }

    if (st->mode == CaseMode::BEACON) {
        update_tier_aging(st, now_ms);
        if (now_ms >= st->next_beacon_at_ms) {
            build_and_start_beacon(st, now_ms, act);
        }
    }
}

bool CaseSm::can_deep_sleep(const CaseRtcState &st) {
    return st.mode == CaseMode::BEACON && !st.tx_active && (st.forced_dead || !st.ble_connected);
}

bool CaseSm::needs_continuous_knock_listen(const CaseRtcState &st) {
    return st.mode == CaseMode::BEACON && st.beacon_tier == BeaconTier::FAST;
}

uint64_t CaseSm::next_wakeup_ms(const CaseRtcState &st) {
    if (st.mode != CaseMode::BEACON) {
        return 0;
    }
    if (st.beacon_tier == BeaconTier::FAST) {
        return st.next_beacon_at_ms;
    }
    // Medium and Slow tiers wake 3 s before the beacon to listen for knocks (§6.6).
    if (st.next_beacon_at_ms > kKnockListenWindowMs) {
        return st.next_beacon_at_ms - kKnockListenWindowMs;
    }
    return 0;
}

} // namespace trata
