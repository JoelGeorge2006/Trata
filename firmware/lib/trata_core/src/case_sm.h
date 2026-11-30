#pragma once

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

#include "button_fsm.h"
#include "led_pattern.h"
#include "seq_store.h"
#include "trata_config.h"
#include "trata_packet.h"

namespace trata {

enum class CaseMode : uint8_t {
    IDLE = 0,
    DISASTER_TX = 1,
    BEACON = 2
};

enum class BeaconTier : uint8_t {
    FAST = 0,   // 5 s
    MEDIUM = 1, // 30 s
    SLOW = 2    // 120 s
};

enum class StatusState : uint8_t {
    IDLE = 0,
    SENDING = 1,
    RETRYING = 2,
    DELIVERED = 3,
    RESCUE_ACK = 4,
    BEACON_FORCED_DEAD = 5,
    BEACON_RETRIES_EXHAUSTED = 6
};

enum class StatusEvent : uint8_t {
    NONE = 0,
    BTN_SHORT = 1,
    BTN_LONG = 2,
    LOW_BATTERY = 3
};

enum class BuzzerEvent : uint8_t {
    NONE = 0,
    SHORT_CHIRP = 1, // Transition into RECEIVED (level 1 ACK)
    DOUBLE_BEEP = 2  // Transition or upgrade into RESCUE_ACK (level 2 ACK)
};

/** Short display label for OLED rendering (R3). */
const char *status_state_label(StatusState s);

enum class ControlOpcode : uint8_t {
    PING = 0x01,
    ENTER_DISASTER = 0x02,
    STAND_DOWN = 0x03,
    SET_BARO_REF = 0x04,
    NET_MODE = 0x05
};

/**
 * Plain POD state so the entire case state can reside in ESP32 RTC_DATA_ATTR
 * memory across deep sleep cycles.
 */
struct CaseRtcState {
    uint32_t magic;
    uint16_t device_id;

    CaseMode mode;
    BeaconTier beacon_tier;
    StatusState status_state;

    uint8_t last_seq;
    uint8_t last_ack_level;
    uint8_t eta_min;
    uint8_t instruction;
    uint8_t battery_pct;

    bool disaster_armed;
    bool phone_alive;
    bool forced_dead;
    bool ble_connected;
    bool net_mode;

    uint64_t last_ping_ms;
    uint64_t mode_entered_ms;
    uint64_t forced_dead_entered_ms;

    // Active LoRa TX / retry state
    bool tx_active;
    uint8_t tx_buf[TRATA_PACKET_LEN];
    uint8_t tx_seq;
    uint8_t tx_type;
    uint8_t retry_attempt; // 0 = initial, 1..4 = retries
    uint64_t next_tx_at_ms;

    // Pending PROFILE queued behind an active SOS/SOS_CONFIRMED
    bool queued_profile_tx;

    // Beacon scheduling
    uint64_t next_beacon_at_ms;
    bool first_beacon_sent;
    bool profile_after_beacon_pending;
    bool profile_after_beacon_sent;

    // Cached victim info (persisted in NVS as well)
    bool has_fix;
    int32_t last_lat_e7;
    int32_t last_lon_e7;

    bool has_sos;
    uint8_t crisis;
    uint8_t urgency;
    uint8_t headcount;
    uint8_t injured;
    int8_t spoken_floor;
    bool med_insulin;
    bool med_cannot_walk;
    bool med_severe_allergy;

    bool has_profile;
    uint8_t profile_raw[TRATA_PACKET_LEN];

    bool has_baro_floor;
    int8_t baro_floor;

    uint8_t signs_of_life_beacons_left;

    SeqStoreState seq_state;
    LedPattern led_pattern;
    uint64_t led_pattern_since_ms;
};

struct CaseStepActions {
    bool send_lora;
    uint8_t lora_bytes[TRATA_PACKET_LEN];
    uint8_t lora_seq;
    uint8_t lora_type;

    bool notify_status;
    StatusEvent notify_event;
    BuzzerEvent buzzer_event;

    bool request_ble_disable;
    bool request_ble_enable;
    bool request_set_baro_ref;
    bool nvs_save_dirty;
};

/** Deterministic RNG callback returning a value in [-max_abs, +max_abs]. */
using JitterFn = int32_t (*)(int32_t max_abs, void *ctx);

class CaseSm {
public:
    static constexpr uint32_t kRtcMagic = 0x54524154u; // "TRAT"

    /** Initialize state on cold boot (not woken from deep sleep). */
    void init_cold(CaseRtcState *st, uint16_t device_id, bool has_saved_seq, uint8_t saved_seq,
                   uint64_t now_ms, JitterFn jitter_fn = nullptr, void *jitter_ctx = nullptr);

    /** Attach jitter source after RTC warm wake. */
    void set_jitter(JitterFn jitter_fn, void *jitter_ctx);

    /** Restore cached fix / SOS / PROFILE from NVS on cold boot. */
    void restore_cached_fix(CaseRtcState *st, int32_t lat_e7, int32_t lon_e7);
    void restore_cached_profile(CaseRtcState *st, const uint8_t profile_raw[TRATA_PACKET_LEN]);
    void restore_cached_sos(CaseRtcState *st, const trata_victim_t &v);

    /** Serialize 9-byte STATUS characteristic payload (spec §4). */
    static void encode_status(const CaseRtcState &st, StatusEvent ev, uint8_t out[9]);

    /** Handle BLE connection state change. */
    void on_ble_connect(CaseRtcState *st, bool connected, uint64_t now_ms, CaseStepActions *act);

    /**
     * Handle BLE TX write-with-response (spec §4).
     * Returns true to accept (0x00), false to reject with ATT error 0x80.
     */
    bool on_ble_tx_write(CaseRtcState *st, const uint8_t *data, size_t len, uint64_t now_ms,
                         CaseStepActions *act);

    /** Handle BLE CONTROL characteristic write (spec §4). */
    bool on_ble_control_write(CaseRtcState *st, const uint8_t *data, size_t len, uint64_t now_ms,
                              CaseStepActions *act);

    /** Handle button gesture event. */
    void on_button_event(CaseRtcState *st, ButtonEvent ev, uint64_t now_ms, CaseStepActions *act);

    /** Handle confirmed 3-knock pattern from KnockDetector. */
    void on_knock_pattern(CaseRtcState *st);

    /** Update barometer floor estimate (TRATA_FLOOR_UNKNOWN if unstable/disabled). */
    void on_baro_floor(CaseRtcState *st, int8_t floor);

    /** Update battery percentage (triggers LOW_BATTERY notify once when crossing below threshold). */
    void on_battery_pct(CaseRtcState *st, uint8_t pct, CaseStepActions *act);

    /** Handle LoRa RX packet during the 600 ms RX window. Returns true if matching ACK consumed. */
    bool on_lora_rx(CaseRtcState *st, const uint8_t *bytes, size_t len, uint64_t now_ms,
                    CaseStepActions *act);

    /** Called when the 600 ms RX window expires without a matching ACK. */
    void on_rx_window_timeout(CaseRtcState *st, uint64_t now_ms, CaseStepActions *act);

    /** Periodic tick (checks heartbeat timeout, tier aging, scheduled TX/beacons). */
    void tick(CaseRtcState *st, uint64_t now_ms, CaseStepActions *act);

    /** True if case may enter deep sleep between beacons. */
    static bool can_deep_sleep(const CaseRtcState &st);

    /** True if continuous knock listening is required right now (Fast tier). */
    static bool needs_continuous_knock_listen(const CaseRtcState &st);

    /** Next timestamp when the case must wake (takes Medium/Slow 3 s pre-beacon knock window into account). */
    static uint64_t next_wakeup_ms(const CaseRtcState &st);

private:
    int32_t sample_jitter(int32_t max_abs) const;
    uint32_t beacon_interval_with_jitter(BeaconTier tier) const;
    void set_led(CaseRtcState *st, LedPattern pat, uint64_t now_ms);
    void enter_beacon_mode(CaseRtcState *st, StatusState status, LedPattern led, bool send_immediately,
                           bool reset_fast, uint64_t now_ms);
    void start_tx_packet(CaseRtcState *st, const uint8_t bytes[TRATA_PACKET_LEN], uint8_t seq, uint8_t type,
                         uint64_t now_ms, CaseStepActions *act);
    void start_profile_tx(CaseRtcState *st, uint64_t now_ms, CaseStepActions *act);
    void build_and_start_beacon(CaseRtcState *st, uint64_t now_ms, CaseStepActions *act);
    void update_tier_aging(CaseRtcState *st, uint64_t now_ms);

    JitterFn jitter_fn_ = nullptr;
    void *jitter_ctx_ = nullptr;
};

} // namespace trata
