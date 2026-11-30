#include <math.h>
#include <stdio.h>
#include <string.h>
#include <type_traits>
#include <unity.h>

#include "baro_floor.h"
#include "base_protocol.h"
#include "button_fsm.h"
#include "case_packet.h"
#include "case_sm.h"
#include "edge_audio_ai.h"
#include "knock_detector.h"
#include "led_pattern.h"
#include "lora_hopper.h"
#include "nmea_parser.h"
#include "seq_store.h"
#include "tap_detector.h"
#include "trata_config.h"
#include "trata_packet.h"

using namespace trata;

static_assert(std::is_trivially_copyable<BaroFloorEstimator>::value,
              "BaroFloorEstimator must remain trivially copyable POD for RTC_DATA_ATTR");
static_assert(std::is_trivially_copyable<CaseRtcState>::value,
              "CaseRtcState must remain trivially copyable POD for RTC_DATA_ATTR");

static void hex_to_bytes(const char *hex, uint8_t *out, size_t len) {
    for (size_t i = 0; i < len; ++i) {
        unsigned v = 0;
        sscanf(hex + i * 2, "%2x", &v);
        out[i] = static_cast<uint8_t>(v);
    }
}

void setUp(void) {}
void tearDown(void) {}

// --- BaseProtocol tests ---

void test_base_hello_and_txok(void) {
    char buf[128];
    BaseProtocol::format_hello("0.1.0", buf, sizeof(buf));
    TEST_ASSERT_EQUAL_STRING("HELLO trata-base fw=0.1.0 f=433000000 sf=9 bw=125", buf);

    BaseProtocol::format_txok(0x4A2F, 7, 1, buf, sizeof(buf));
    TEST_ASSERT_EQUAL_STRING("TXOK 4A2F 7 1", buf);
}

void test_base_rx_auto_ack_and_sticky_rescue(void) {
    BaseProtocol base;
    base.reset();

    // Spec §2.8 demo_sos
    uint8_t sos[16];
    hex_to_bytes("114A2F0707BB4F202E3FFF101E311C6E", sos, 16);

    char rx_line[160];
    BaseRxDecision dec;
    base.handle_rx(sos, 16, -64, 9.5f, 12345, rx_line, sizeof(rx_line), &dec);
    TEST_ASSERT_EQUAL_STRING("RX 114A2F0707BB4F202E3FFF101E311C6E rssi=-64 snr=9.5 t=12345", rx_line);
    TEST_ASSERT_TRUE(dec.should_ack);
    TEST_ASSERT_EQUAL_UINT16(0x4A2F, dec.ack_device_id);
    TEST_ASSERT_EQUAL_UINT8(7, dec.ack_seq);
    TEST_ASSERT_EQUAL_UINT8(TRATA_ACK_RECEIVED, dec.ack_level);

    // Queue sticky RESCUE_ACK matching spec §2.8 ack_rescue: ETA 15, instr 1
    char reply[128];
    TEST_ASSERT_TRUE(base.handle_serial_line("ACK 4A2F 2 15 1\n", 1000, reply, sizeof(reply)));
    TEST_ASSERT_EQUAL_STRING("LOG ack2 4A2F eta=15 instr=1", reply);

    uint8_t beacon[16];
    hex_to_bytes("124A2F0907BB4F202E3FFF101D311C24", beacon, 16);
    base.handle_rx(beacon, 16, -70, 8.0f, 20000, rx_line, sizeof(rx_line), &dec);
    TEST_ASSERT_TRUE(dec.should_ack);
    TEST_ASSERT_EQUAL_UINT8(TRATA_ACK_RESCUE, dec.ack_level);

    uint8_t expected_rescue_ack[16];
    hex_to_bytes("134A2F09020F0102000000000000008D", expected_rescue_ack, 16);
    TEST_ASSERT_EQUAL_UINT8_ARRAY(expected_rescue_ack, dec.ack_bytes, 16);

    // ACKCLR clears sticky RESCUE_ACK back to level 1
    TEST_ASSERT_TRUE(base.handle_serial_line("ACKCLR 4A2F\r\n", 2000, reply, sizeof(reply)));
    TEST_ASSERT_EQUAL_STRING("LOG ackclr 4A2F", reply);
    base.handle_rx(beacon, 16, -70, 8.0f, 21000, rx_line, sizeof(rx_line), &dec);
    TEST_ASSERT_TRUE(dec.should_ack);
    TEST_ASSERT_EQUAL_UINT8(TRATA_ACK_RECEIVED, dec.ack_level);
}

void test_base_rx_invalid_packets_logged_not_acked(void) {
    BaseProtocol base;
    base.reset();

    uint8_t bad_crc[16];
    hex_to_bytes("114A2F0707BB4F202E3FFF101E311C6F", bad_crc, 16);
    char rx_line[160];
    BaseRxDecision dec;
    base.handle_rx(bad_crc, 16, -90, -2.5f, 500, rx_line, sizeof(rx_line), &dec);
    TEST_ASSERT_EQUAL_STRING("RX 114A2F0707BB4F202E3FFF101E311C6F rssi=-90 snr=-2.5 t=500", rx_line);
    TEST_ASSERT_FALSE(dec.should_ack);

    // Wrong length (15 bytes)
    base.handle_rx(bad_crc, 15, -95, -5.0f, 510, rx_line, sizeof(rx_line), &dec);
    TEST_ASSERT_FALSE(dec.should_ack);

    // Version 2 packet logged, not ACKed
    uint8_t v2_pkt[16];
    hex_to_bytes("214A2F0707BB4F202E3FFF101E311CCD", v2_pkt, 16);
    base.handle_rx(v2_pkt, 16, -72, 6.0f, 515, rx_line, sizeof(rx_line), &dec);
    TEST_ASSERT_EQUAL_STRING("RX 214A2F0707BB4F202E3FFF101E311CCD rssi=-72 snr=6.0 t=515", rx_line);
    TEST_ASSERT_FALSE(dec.should_ack);

    // ACK packet is never ACKed
    uint8_t ack_pkt[16];
    hex_to_bytes("134A2F0801FF0005000000000000008A", ack_pkt, 16);
    base.handle_rx(ack_pkt, 16, -60, 10.0f, 520, rx_line, sizeof(rx_line), &dec);
    TEST_ASSERT_FALSE(dec.should_ack);

    // PROFILE packet auto-ACKs with acked_type=TRATA_TYPE_PROFILE (4)
    uint8_t prof_pkt[16];
    hex_to_bytes("144A2F0A73000300000000000000003E", prof_pkt, 16);
    base.handle_rx(prof_pkt, 16, -68, 7.5f, 530, rx_line, sizeof(rx_line), &dec);
    TEST_ASSERT_TRUE(dec.should_ack);
    TEST_ASSERT_EQUAL_UINT16(0x4A2F, dec.ack_device_id);
    TEST_ASSERT_EQUAL_UINT8(10, dec.ack_seq);
    TEST_ASSERT_EQUAL_UINT8(TRATA_ACK_RECEIVED, dec.ack_level);
    trata_packet_t ack_dec;
    TEST_ASSERT_EQUAL_INT(TRATA_OK, trata_decode(dec.ack_bytes, 16, &ack_dec));
    TEST_ASSERT_EQUAL_UINT8(TRATA_TYPE_PROFILE, ack_dec.u.ack.acked_type);
}

void test_base_serial_commands_and_32_table_eviction(void) {
    BaseProtocol base;
    base.reset();
    char reply[128];

    // Empty / whitespace lines return false (no reply)
    TEST_ASSERT_FALSE(base.handle_serial_line("", 0, reply, sizeof(reply)));
    TEST_ASSERT_FALSE(base.handle_serial_line("   \t\r\n", 0, reply, sizeof(reply)));

    TEST_ASSERT_TRUE(base.handle_serial_line("  PING \r\n", 0, reply, sizeof(reply)));
    TEST_ASSERT_EQUAL_STRING("PONG", reply);

    TEST_ASSERT_TRUE(base.handle_serial_line("PING extra", 0, reply, sizeof(reply)));
    TEST_ASSERT_EQUAL_INT(0, strncmp(reply, "ERR", 3));

    TEST_ASSERT_TRUE(base.handle_serial_line("FOOBAR", 0, reply, sizeof(reply)));
    TEST_ASSERT_EQUAL_INT(0, strncmp(reply, "ERR", 3));

    TEST_ASSERT_TRUE(base.handle_serial_line("ACK 4A2F 3 10 1", 0, reply, sizeof(reply)));
    TEST_ASSERT_EQUAL_INT(0, strncmp(reply, "ERR", 3));

    // Boundary validation on ACK / ACKCLR / extra tokens / oversized line
    TEST_ASSERT_TRUE(base.handle_serial_line("ACK 4A2F 2 0 0", 10, reply, sizeof(reply)));
    TEST_ASSERT_EQUAL_STRING("LOG ack2 4A2F eta=0 instr=0", reply);

    TEST_ASSERT_TRUE(base.handle_serial_line("ACK 4A2F 2 255 15", 20, reply, sizeof(reply)));
    TEST_ASSERT_EQUAL_STRING("LOG ack2 4A2F eta=255 instr=15", reply);

    // Level 1 ACK clears sticky level 2 and replies LOG ack1
    TEST_ASSERT_TRUE(base.handle_serial_line("ACK 4A2F 1 255 0", 30, reply, sizeof(reply)));
    TEST_ASSERT_EQUAL_STRING("LOG ack1 4A2F", reply);
    TEST_ASSERT_NULL(base.ack_table().find(0x4A2F));

    TEST_ASSERT_TRUE(base.handle_serial_line("ACK 4A2F 2 256 0", 40, reply, sizeof(reply)));
    TEST_ASSERT_EQUAL_INT(0, strncmp(reply, "ERR", 3));
    TEST_ASSERT_TRUE(base.handle_serial_line("ACK 4A2F 2 10 16", 40, reply, sizeof(reply)));
    TEST_ASSERT_EQUAL_INT(0, strncmp(reply, "ERR", 3));
    TEST_ASSERT_TRUE(base.handle_serial_line("ACK 4A2Z 2 10 1", 40, reply, sizeof(reply)));
    TEST_ASSERT_EQUAL_INT(0, strncmp(reply, "ERR", 3));
    TEST_ASSERT_TRUE(base.handle_serial_line("ACKCLR bad", 40, reply, sizeof(reply)));
    TEST_ASSERT_EQUAL_INT(0, strncmp(reply, "ERR", 3));
    TEST_ASSERT_TRUE(base.handle_serial_line("A B C D E F G", 40, reply, sizeof(reply)));
    TEST_ASSERT_EQUAL_INT(0, strncmp(reply, "ERR", 3));

    char long_line[200];
    memset(long_line, 'A', sizeof(long_line) - 1);
    long_line[sizeof(long_line) - 1] = '\0';
    TEST_ASSERT_TRUE(base.handle_serial_line(long_line, 40, reply, sizeof(reply)));
    TEST_ASSERT_EQUAL_INT(0, strncmp(reply, "ERR", 3));

    // Fill 32 slots
    for (uint16_t i = 1; i <= 32; ++i) {
        char cmd[64];
        snprintf(cmd, sizeof(cmd), "ACK %04X 2 10 1", static_cast<unsigned>(0x1000 + i));
        TEST_ASSERT_TRUE(base.handle_serial_line(cmd, i * 100u, reply, sizeof(reply)));
    }
    TEST_ASSERT_EQUAL_UINT32(32, static_cast<uint32_t>(base.ack_table().count()));

    // 33rd device evicts the oldest (0x1001 at t=100)
    TEST_ASSERT_TRUE(base.handle_serial_line("ACK AAAA 2 20 2", 5000, reply, sizeof(reply)));
    TEST_ASSERT_EQUAL_UINT32(32, static_cast<uint32_t>(base.ack_table().count()));
    TEST_ASSERT_NULL(base.ack_table().find(0x1001));
    TEST_ASSERT_NOT_NULL(base.ack_table().find(0xAAAA));
    TEST_ASSERT_NOT_NULL(base.ack_table().find(0x1002));
}

// --- SeqStore tests ---

void test_seq_store_wear_leveling_and_boot_skip(void) {
    SeqStoreState st;
    TEST_ASSERT_TRUE(seq_store_init(&st, false, 0));
    TEST_ASSERT_TRUE(st.persist_pending);
    seq_store_mark_persisted(&st);
    TEST_ASSERT_FALSE(st.persist_pending);

    for (int i = 0; i < 15; ++i) {
        uint8_t s = seq_store_next(&st);
        TEST_ASSERT_EQUAL_UINT8(static_cast<uint8_t>(i), s);
        TEST_ASSERT_FALSE(st.persist_pending);
    }
    uint8_t s15 = seq_store_next(&st);
    TEST_ASSERT_EQUAL_UINT8(15, s15);
    TEST_ASSERT_TRUE(st.persist_pending);
    TEST_ASSERT_EQUAL_UINT8(16, seq_store_checkpoint_value(&st));

    // Simulate reboot with saved=16 -> skips +16 to 32
    seq_store_init(&st, true, 16);
    TEST_ASSERT_EQUAL_UINT8(32, seq_store_next(&st));

    // Wraparound test: saved=250 -> skips to 10
    seq_store_init(&st, true, 250);
    TEST_ASSERT_EQUAL_UINT8(10, seq_store_next(&st));
}

// --- LedPattern & ButtonFsm tests ---

void test_led_patterns(void) {
    LedOutputs o = eval_led_pattern(LedPattern::OFF, static_cast<uint32_t>(100));
    TEST_ASSERT_FALSE(o.yellow || o.green || o.red);

    // SENDING_YELLOW: 1 Hz yellow blink
    o = eval_led_pattern(LedPattern::SENDING_YELLOW, static_cast<uint32_t>(200));
    TEST_ASSERT_TRUE(o.yellow);
    TEST_ASSERT_FALSE(o.green || o.red);
    o = eval_led_pattern(LedPattern::SENDING_YELLOW, static_cast<uint64_t>(700));
    TEST_ASSERT_FALSE(o.yellow || o.green || o.red);

    // RETRYING_RED: 2 Hz red blink
    o = eval_led_pattern(LedPattern::RETRYING_RED, 100ULL);
    TEST_ASSERT_TRUE(o.red);
    TEST_ASSERT_FALSE(o.yellow || o.green);
    o = eval_led_pattern(LedPattern::RETRYING_RED, 300ULL);
    TEST_ASSERT_FALSE(o.yellow || o.green || o.red);
    o = eval_led_pattern(LedPattern::RETRYING_RED, 600ULL);
    TEST_ASSERT_TRUE(o.red);

    // FORCED_DEAD_RED: 1 Hz red blink
    o = eval_led_pattern(LedPattern::FORCED_DEAD_RED, 200ULL);
    TEST_ASSERT_TRUE(o.red);
    TEST_ASSERT_FALSE(o.yellow || o.green);
    o = eval_led_pattern(LedPattern::FORCED_DEAD_RED, 700ULL);
    TEST_ASSERT_FALSE(o.yellow || o.green || o.red);

    // RECEIVED_GREEN: solid 3 s, then 200 ms every 5 s
    o = eval_led_pattern(LedPattern::RECEIVED_GREEN, 2500ULL);
    TEST_ASSERT_TRUE(o.green);
    TEST_ASSERT_FALSE(o.yellow || o.red);
    o = eval_led_pattern(LedPattern::RECEIVED_GREEN, 3100ULL);
    TEST_ASSERT_TRUE(o.green);
    o = eval_led_pattern(LedPattern::RECEIVED_GREEN, 3500ULL);
    TEST_ASSERT_FALSE(o.yellow || o.green || o.red);
    o = eval_led_pattern(LedPattern::RECEIVED_GREEN, 8050ULL);
    TEST_ASSERT_TRUE(o.green);

    // RESCUE_GREEN_DOUBLE: [0..150) and [300..450) in 2000 ms period
    o = eval_led_pattern(LedPattern::RESCUE_GREEN_DOUBLE, 50ULL);
    TEST_ASSERT_TRUE(o.green);
    TEST_ASSERT_FALSE(o.yellow || o.red);
    o = eval_led_pattern(LedPattern::RESCUE_GREEN_DOUBLE, 200ULL);
    TEST_ASSERT_FALSE(o.yellow || o.green || o.red);
    o = eval_led_pattern(LedPattern::RESCUE_GREEN_DOUBLE, 350ULL);
    TEST_ASSERT_TRUE(o.green);
    o = eval_led_pattern(LedPattern::RESCUE_GREEN_DOUBLE, 600ULL);
    TEST_ASSERT_FALSE(o.yellow || o.green || o.red);
}

void test_button_fsm_gestures(void) {
    TEST_ASSERT_EQUAL_UINT8(0, kPinBtn);

    ButtonFsm btn;
    btn.init(false, 0);

    // Bounce < 30 ms ignored
    TEST_ASSERT_EQUAL_INT(static_cast<int>(ButtonEvent::NONE), static_cast<int>(btn.update(true, 10)));
    TEST_ASSERT_EQUAL_INT(static_cast<int>(ButtonEvent::NONE), static_cast<int>(btn.update(false, 25)));

    // Short press (100 ms -> released at 300 ms, debounces at 330 ms)
    btn.update(true, 100);
    TEST_ASSERT_EQUAL_INT(static_cast<int>(ButtonEvent::NONE), static_cast<int>(btn.update(true, 130)));
    TEST_ASSERT_EQUAL_INT(static_cast<int>(ButtonEvent::NONE), static_cast<int>(btn.update(false, 300)));
    TEST_ASSERT_EQUAL_INT(static_cast<int>(ButtonEvent::SHORT_PRESS), static_cast<int>(btn.update(false, 330)));
    TEST_ASSERT_EQUAL_INT(static_cast<int>(ButtonEvent::NONE), static_cast<int>(btn.update(false, 360)));

    // Long press (1000 ms -> 3030 ms) and very long press (>= 9030 ms)
    btn.update(true, 1000);
    btn.update(true, 1030);
    TEST_ASSERT_EQUAL_INT(static_cast<int>(ButtonEvent::NONE), static_cast<int>(btn.update(true, 3000)));
    TEST_ASSERT_EQUAL_INT(static_cast<int>(ButtonEvent::LONG_PRESS), static_cast<int>(btn.update(true, 3030)));
    TEST_ASSERT_EQUAL_INT(static_cast<int>(ButtonEvent::VERY_LONG_PRESS), static_cast<int>(btn.update(true, 9030)));
    // Release after long press must NOT emit short press
    TEST_ASSERT_EQUAL_INT(static_cast<int>(ButtonEvent::NONE), static_cast<int>(btn.update(false, 9100)));
    TEST_ASSERT_EQUAL_INT(static_cast<int>(ButtonEvent::NONE), static_cast<int>(btn.update(false, 9150)));
}

// --- CaseSm tests ---

static int32_t fixed_jitter(int32_t max_abs, void *ctx) {
    int32_t *val = static_cast<int32_t *>(ctx);
    int32_t v = *val;
    if (v > max_abs) v = max_abs;
    if (v < -max_abs) v = -max_abs;
    return v;
}

static int32_t passthrough_jitter(int32_t /*max_abs*/, void *ctx) {
    return *static_cast<int32_t *>(ctx);
}

static void make_phone_sos(uint8_t out[16]) {
    trata_victim_t v = {};
    v.type = TRATA_TYPE_SOS;
    v.device_id = 0;
    v.seq = 0;
    v.lat_e7 = 129716000;
    v.lon_e7 = 775946000;
    v.crisis = TRATA_CRISIS_BUILDING_COLLAPSE;
    v.urgency = TRATA_URGENCY_CRITICAL;
    v.phone_alive = true;
    v.headcount = 3;
    v.injured = 1;
    v.floor = 3;
    v.med_insulin = true;
    TEST_ASSERT_EQUAL_INT(TRATA_OK, trata_encode_victim(&v, out));
}

void test_case_sm_ble_validation_and_setup_profile(void) {
    CaseRtcState st;
    CaseSm sm;
    int32_t jit = 0;
    sm.init_cold(&st, 0x4A2F, true, 0, 0, fixed_jitter, &jit);
    // Skip-forward from saved 0 -> starts at 16
    TEST_ASSERT_EQUAL_UINT8(16, st.seq_state.current_seq);
    TEST_ASSERT_EQUAL_STRING("IDLE", status_state_label(st.status_state));

    CaseStepActions act;
    uint8_t bad[16] = {0};
    TEST_ASSERT_FALSE(sm.on_ble_tx_write(&st, bad, 15, 100, &act));
    TEST_ASSERT_FALSE(sm.on_ble_tx_write(&st, bad, 16, 100, &act));

    // Valid ACK packet rejected on BLE TX
    uint8_t ack_pkt[16];
    hex_to_bytes("134A2F0801FF0005000000000000008A", ack_pkt, 16);
    TEST_ASSERT_FALSE(sm.on_ble_tx_write(&st, ack_pkt, 16, 100, &act));

    // Setup PROFILE accepted, cached, NOT transmitted
    trata_profile_t prof = {};
    prof.blood_group = 7;
    prof.age_band = 3;
    prof.med_flags = TRATA_MED_DIABETIC | TRATA_MED_INSULIN_DEPENDENT;
    uint8_t prof_bytes[16];
    TEST_ASSERT_EQUAL_INT(TRATA_OK, trata_encode_profile(&prof, prof_bytes));

    TEST_ASSERT_TRUE(sm.on_ble_tx_write(&st, prof_bytes, 16, 200, &act));
    TEST_ASSERT_FALSE(act.send_lora);
    TEST_ASSERT_TRUE(st.has_profile);
    TEST_ASSERT_TRUE(act.nvs_save_dirty);
}

void test_case_sm_sos_retries_and_exhaustion(void) {
    CaseRtcState st;
    CaseSm sm;
    int32_t jit = 250; // +250 ms jitter
    sm.init_cold(&st, 0x4A2F, false, 0, 1000, fixed_jitter, &jit);

    CaseStepActions act;
    sm.on_ble_connect(&st, true, 1000, &act);

    uint8_t phone_sos[16];
    make_phone_sos(phone_sos);
    TEST_ASSERT_TRUE(sm.on_ble_tx_write(&st, phone_sos, 16, 1000, &act));
    TEST_ASSERT_TRUE(act.send_lora);
    TEST_ASSERT_EQUAL_UINT8(0, act.lora_seq);
    TEST_ASSERT_EQUAL_INT(static_cast<int>(StatusState::SENDING), static_cast<int>(st.status_state));
    TEST_ASSERT_EQUAL_INT(static_cast<int>(LedPattern::SENDING_YELLOW), static_cast<int>(st.led_pattern));
    TEST_ASSERT_EQUAL_STRING("SENDING", status_state_label(st.status_state));

    // Verify stamped device_id = 0x4A2F and seq = 0, and SOS has signs_of_life = 0
    trata_packet_t decoded;
    TEST_ASSERT_EQUAL_INT(TRATA_OK, trata_decode(act.lora_bytes, 16, &decoded));
    TEST_ASSERT_EQUAL_UINT16(0x4A2F, decoded.u.victim.device_id);
    TEST_ASSERT_EQUAL_UINT8(0, decoded.u.victim.seq);
    TEST_ASSERT_FALSE(decoded.u.victim.signs_of_life);

    // 4 retries at +2s, +4s, +8s, +16s (+250ms jitter), keeping phone PING alive
    uint64_t t = 1600;
    const uint64_t expected_delays[4] = {2250, 4250, 8250, 16250};
    for (int i = 0; i < 4; ++i) {
        uint8_t ping_cmd = static_cast<uint8_t>(ControlOpcode::PING);
        sm.on_ble_control_write(&st, &ping_cmd, 1, t, &act);
        sm.on_rx_window_timeout(&st, t, &act);
        TEST_ASSERT_EQUAL_INT(static_cast<int>(StatusState::RETRYING), static_cast<int>(st.status_state));
        TEST_ASSERT_EQUAL_INT(static_cast<int>(LedPattern::RETRYING_RED), static_cast<int>(st.led_pattern));
        TEST_ASSERT_EQUAL_STRING("RETRY", status_state_label(st.status_state));
        if (i == 0) {
            TEST_ASSERT_TRUE(act.notify_status); // triggers phone "trying again" once
        } else {
            TEST_ASSERT_FALSE(act.notify_status);
        }
        t += expected_delays[i] - 10;
        sm.tick(&st, t, &act);
        TEST_ASSERT_FALSE(act.send_lora);
        t += 10;
        sm.tick(&st, t, &act);
        TEST_ASSERT_TRUE(act.send_lora);
        TEST_ASSERT_EQUAL_UINT8(0, act.lora_seq); // retries reuse seq
        t += 600;
    }

    // 5th attempt fails -> enters beacon mode (retries exhausted)
    sm.on_rx_window_timeout(&st, t, &act);
    TEST_ASSERT_EQUAL_INT(static_cast<int>(CaseMode::BEACON), static_cast<int>(st.mode));
    TEST_ASSERT_EQUAL_INT(static_cast<int>(StatusState::BEACON_RETRIES_EXHAUSTED),
                          static_cast<int>(st.status_state));
    TEST_ASSERT_EQUAL_STRING("BEACON", status_state_label(st.status_state));
    TEST_ASSERT_EQUAL_INT(static_cast<int>(LedPattern::RETRYING_RED), static_cast<int>(st.led_pattern));
    TEST_ASSERT_TRUE(act.notify_status);
}

void test_case_sm_forced_dead_beacon_tiers_and_profile(void) {
    CaseRtcState st;
    CaseSm sm;
    int32_t jit = 0;
    sm.init_cold(&st, 0x4A2F, false, 0, 0, fixed_jitter, &jit);

    // Cache profile at setup
    trata_profile_t prof = {};
    prof.blood_group = 7;
    prof.age_band = 3;
    prof.med_flags = TRATA_MED_DIABETIC | TRATA_MED_INSULIN_DEPENDENT;
    uint8_t prof_bytes[16];
    TEST_ASSERT_EQUAL_INT(TRATA_OK, trata_encode_profile(&prof, prof_bytes));
    CaseStepActions act;
    TEST_ASSERT_TRUE(sm.on_ble_tx_write(&st, prof_bytes, 16, 100, &act));

    // Connect phone and send SOS
    sm.on_ble_connect(&st, true, 100, &act);
    uint8_t phone_sos[16];
    make_phone_sos(phone_sos);
    TEST_ASSERT_TRUE(sm.on_ble_tx_write(&st, phone_sos, 16, 1000, &act));
    uint8_t sos_seq = act.lora_seq;

    // Base auto-ACKs RECEIVED -> follow mode, status DELIVERED, tier MEDIUM, SHORT_CHIRP buzzer
    trata_ack_t ack = {0x4A2F, sos_seq, TRATA_ACK_RECEIVED, TRATA_ETA_UNKNOWN, 0, TRATA_TYPE_SOS};
    uint8_t ack_bytes[16];
    TEST_ASSERT_EQUAL_INT(TRATA_OK, trata_encode_ack(&ack, ack_bytes));
    TEST_ASSERT_TRUE(sm.on_lora_rx(&st, ack_bytes, 16, 1210, &act));
    TEST_ASSERT_EQUAL_INT(static_cast<int>(StatusState::DELIVERED), static_cast<int>(st.status_state));
    TEST_ASSERT_EQUAL_STRING("RECEIVED", status_state_label(st.status_state));
    TEST_ASSERT_EQUAL_INT(static_cast<int>(BeaconTier::MEDIUM), static_cast<int>(st.beacon_tier));
    TEST_ASSERT_EQUAL_INT(static_cast<int>(LedPattern::RECEIVED_GREEN), static_cast<int>(st.led_pattern));
    TEST_ASSERT_EQUAL_INT(static_cast<int>(BuzzerEvent::SHORT_CHIRP), static_cast<int>(act.buzzer_event));

    // Verify STATUS notify bytes (9 bytes)
    uint8_t status_buf[9];
    CaseSm::encode_status(st, act.notify_event, status_buf);
    TEST_ASSERT_EQUAL_UINT8(3, status_buf[0]); // DELIVERED
    TEST_ASSERT_EQUAL_UINT8(sos_seq, status_buf[2]);
    TEST_ASSERT_EQUAL_UINT8(1, status_buf[3]);
    TEST_ASSERT_EQUAL_UINT8(0x4A, status_buf[6]);
    TEST_ASSERT_EQUAL_UINT8(0x2F, status_buf[7]);

    // Forced-dead long-press at t=18000 -> immediate BEACON with phone_alive=0, BLE disabled, FAST tier, FORCED_DEAD_RED
    sm.on_button_event(&st, ButtonEvent::LONG_PRESS, 18000, &act);
    TEST_ASSERT_TRUE(st.forced_dead);
    TEST_ASSERT_TRUE(act.request_ble_disable);
    TEST_ASSERT_TRUE(act.send_lora);
    TEST_ASSERT_EQUAL_UINT8(TRATA_TYPE_BEACON, act.lora_type);
    TEST_ASSERT_EQUAL_INT(static_cast<int>(BeaconTier::FAST), static_cast<int>(st.beacon_tier));
    TEST_ASSERT_EQUAL_INT(static_cast<int>(StatusState::BEACON_FORCED_DEAD), static_cast<int>(st.status_state));
    TEST_ASSERT_EQUAL_STRING("BEACON", status_state_label(st.status_state));
    TEST_ASSERT_EQUAL_INT(static_cast<int>(LedPattern::FORCED_DEAD_RED), static_cast<int>(st.led_pattern));
    uint8_t b_seq = act.lora_seq;

    trata_packet_t b_pkt;
    TEST_ASSERT_EQUAL_INT(TRATA_OK, trata_decode(act.lora_bytes, 16, &b_pkt));
    TEST_ASSERT_FALSE(b_pkt.u.victim.phone_alive);
    TEST_ASSERT_FALSE(b_pkt.u.victim.signs_of_life);

    // RECEIVED inside 60 s forced-dead grace keeps FAST tier, does NOT re-beep (already RECEIVED),
    // AND sends cached PROFILE right after first beacon!
    ack.seq = b_seq;
    ack.acked_type = TRATA_TYPE_BEACON;
    TEST_ASSERT_EQUAL_INT(TRATA_OK, trata_encode_ack(&ack, ack_bytes));
    TEST_ASSERT_TRUE(sm.on_lora_rx(&st, ack_bytes, 16, 18210, &act));
    TEST_ASSERT_EQUAL_INT(static_cast<int>(BeaconTier::FAST), static_cast<int>(st.beacon_tier));
    TEST_ASSERT_EQUAL_INT(static_cast<int>(BuzzerEvent::NONE), static_cast<int>(act.buzzer_event));
    TEST_ASSERT_TRUE(act.send_lora);
    TEST_ASSERT_EQUAL_UINT8(TRATA_TYPE_PROFILE, act.lora_type);
    uint8_t p_seq = act.lora_seq;

    // ACK the PROFILE (also RECEIVED -> no re-beep)
    ack.seq = p_seq;
    ack.acked_type = TRATA_TYPE_PROFILE;
    TEST_ASSERT_EQUAL_INT(TRATA_OK, trata_encode_ack(&ack, ack_bytes));
    TEST_ASSERT_TRUE(sm.on_lora_rx(&st, ack_bytes, 16, 18420, &act));
    TEST_ASSERT_FALSE(act.send_lora);
    TEST_ASSERT_EQUAL_INT(static_cast<int>(BuzzerEvent::NONE), static_cast<int>(act.buzzer_event));

    // Knock pattern sets signs_of_life=1 for the next 2 beacons only
    sm.on_knock_pattern(&st);
    sm.tick(&st, 23420, &act); // Fast 5 s beacon #2
    TEST_ASSERT_TRUE(act.send_lora);
    TEST_ASSERT_EQUAL_INT(TRATA_OK, trata_decode(act.lora_bytes, 16, &b_pkt));
    TEST_ASSERT_TRUE(b_pkt.u.victim.signs_of_life);

    // RESCUE_ACK inside 60 s drops straight to SLOW tier (§3.3) and upgrades buzzer -> DOUBLE_BEEP
    ack.seq = act.lora_seq;
    ack.ack_level = TRATA_ACK_RESCUE;
    ack.eta_min = 15;
    ack.instruction = 1;
    ack.acked_type = TRATA_TYPE_BEACON;
    TEST_ASSERT_EQUAL_INT(TRATA_OK, trata_encode_ack(&ack, ack_bytes));
    TEST_ASSERT_TRUE(sm.on_lora_rx(&st, ack_bytes, 16, 23630, &act));
    TEST_ASSERT_EQUAL_INT(static_cast<int>(BeaconTier::SLOW), static_cast<int>(st.beacon_tier));
    TEST_ASSERT_EQUAL_INT(static_cast<int>(StatusState::RESCUE_ACK), static_cast<int>(st.status_state));
    TEST_ASSERT_EQUAL_STRING("RESCUE ACK", status_state_label(st.status_state));
    TEST_ASSERT_EQUAL_INT(static_cast<int>(LedPattern::RESCUE_GREEN_DOUBLE), static_cast<int>(st.led_pattern));
    TEST_ASSERT_EQUAL_INT(static_cast<int>(BuzzerEvent::DOUBLE_BEEP), static_cast<int>(act.buzzer_event));
    TEST_ASSERT_TRUE(CaseSm::can_deep_sleep(st));

    // Next wakeup should be 3 s before next_beacon_at_ms (120 s - 3 s = 117 s later)
    TEST_ASSERT_EQUAL_UINT64(st.next_beacon_at_ms - 3000ULL, CaseSm::next_wakeup_ms(st));

    // Beacon #3 has signs_of_life=1; follow-mode repeated RESCUE_ACK does NOT re-beep
    sm.tick(&st, st.next_beacon_at_ms, &act);
    TEST_ASSERT_TRUE(act.send_lora);
    TEST_ASSERT_EQUAL_INT(TRATA_OK, trata_decode(act.lora_bytes, 16, &b_pkt));
    TEST_ASSERT_TRUE(b_pkt.u.victim.signs_of_life);
    ack.seq = act.lora_seq;
    TEST_ASSERT_EQUAL_INT(TRATA_OK, trata_encode_ack(&ack, ack_bytes));
    TEST_ASSERT_TRUE(sm.on_lora_rx(&st, ack_bytes, 16, st.next_beacon_at_ms + 200, &act));
    TEST_ASSERT_EQUAL_INT(static_cast<int>(BuzzerEvent::NONE), static_cast<int>(act.buzzer_event));

    // Beacon #4 returns to signs_of_life=0
    sm.tick(&st, st.next_beacon_at_ms, &act);
    TEST_ASSERT_TRUE(act.send_lora);
    TEST_ASSERT_EQUAL_INT(TRATA_OK, trata_decode(act.lora_bytes, 16, &b_pkt));
    TEST_ASSERT_FALSE(b_pkt.u.victim.signs_of_life);
    sm.on_rx_window_timeout(&st, st.next_beacon_at_ms + 600, &act);

    // Second LONG_PRESS exits forced_dead and restores RESCUE_GREEN_DOUBLE
    sm.on_button_event(&st, ButtonEvent::LONG_PRESS, st.next_beacon_at_ms + 700, &act);
    TEST_ASSERT_FALSE(st.forced_dead);
    TEST_ASSERT_TRUE(act.request_ble_enable);
    TEST_ASSERT_EQUAL_INT(static_cast<int>(StatusState::RESCUE_ACK), static_cast<int>(st.status_state));
    TEST_ASSERT_EQUAL_INT(static_cast<int>(LedPattern::RESCUE_GREEN_DOUBLE), static_cast<int>(st.led_pattern));
}

void test_case_sm_forced_dead_exit_restores_led_and_stand_down_resets_buzzer(void) {
    CaseRtcState st;
    CaseSm sm;
    int32_t jit = 0;
    sm.init_cold(&st, 0x2222, false, 0, 0, fixed_jitter, &jit);

    CaseStepActions act;
    // Enter forced-dead without any prior ACK -> FORCED_DEAD_RED
    sm.on_button_event(&st, ButtonEvent::LONG_PRESS, 100, &act);
    TEST_ASSERT_TRUE(st.forced_dead);
    TEST_ASSERT_EQUAL_INT(static_cast<int>(LedPattern::FORCED_DEAD_RED), static_cast<int>(st.led_pattern));
    sm.on_rx_window_timeout(&st, 700, &act);

    // Exit forced-dead with no ACK -> RETRYING_RED
    sm.on_button_event(&st, ButtonEvent::LONG_PRESS, 1000, &act);
    TEST_ASSERT_FALSE(st.forced_dead);
    TEST_ASSERT_EQUAL_INT(static_cast<int>(LedPattern::RETRYING_RED), static_cast<int>(st.led_pattern));

    // Re-enter forced-dead and receive level-1 ACK
    sm.on_button_event(&st, ButtonEvent::LONG_PRESS, 2000, &act);
    trata_ack_t ack = {0x2222, act.lora_seq, TRATA_ACK_RECEIVED, TRATA_ETA_UNKNOWN, 0, TRATA_TYPE_BEACON};
    uint8_t ack_bytes[16];
    TEST_ASSERT_EQUAL_INT(TRATA_OK, trata_encode_ack(&ack, ack_bytes));
    TEST_ASSERT_TRUE(sm.on_lora_rx(&st, ack_bytes, 16, 2200, &act));
    TEST_ASSERT_EQUAL_INT(static_cast<int>(BuzzerEvent::SHORT_CHIRP), static_cast<int>(act.buzzer_event));

    // Exit forced-dead with level-1 ACK -> RECEIVED_GREEN
    sm.on_button_event(&st, ButtonEvent::LONG_PRESS, 3000, &act);
    TEST_ASSERT_EQUAL_INT(static_cast<int>(StatusState::DELIVERED), static_cast<int>(st.status_state));
    TEST_ASSERT_EQUAL_INT(static_cast<int>(LedPattern::RECEIVED_GREEN), static_cast<int>(st.led_pattern));

    // STAND_DOWN resets last_ack_level so a future emergency chirps again
    uint8_t stand_down = static_cast<uint8_t>(ControlOpcode::STAND_DOWN);
    TEST_ASSERT_TRUE(sm.on_ble_control_write(&st, &stand_down, 1, 4000, &act));
    TEST_ASSERT_EQUAL_UINT8(0, st.last_ack_level);
    TEST_ASSERT_EQUAL_UINT8(TRATA_ETA_UNKNOWN, st.eta_min);

    // New disconnected SHORT_PRESS beacon directly receives RESCUE_ACK -> DOUBLE_BEEP
    sm.on_button_event(&st, ButtonEvent::SHORT_PRESS, 5000, &act);
    TEST_ASSERT_EQUAL_INT(static_cast<int>(LedPattern::SENDING_YELLOW), static_cast<int>(st.led_pattern));
    ack.seq = act.lora_seq;
    ack.ack_level = TRATA_ACK_RESCUE;
    ack.eta_min = 8;
    TEST_ASSERT_EQUAL_INT(TRATA_OK, trata_encode_ack(&ack, ack_bytes));
    TEST_ASSERT_TRUE(sm.on_lora_rx(&st, ack_bytes, 16, 5200, &act));
    TEST_ASSERT_EQUAL_INT(static_cast<int>(BuzzerEvent::DOUBLE_BEEP), static_cast<int>(act.buzzer_event));
}

void test_case_sm_stand_down_and_very_long_press_reset_beacon_and_profile_state(void) {
    // Subtest A: VERY_LONG_PRESS clears signs_of_life_beacons_left, first_beacon_sent, profile_after_beacon_sent
    {
        CaseRtcState st;
        CaseSm sm;
        int32_t jit = 0;
        sm.init_cold(&st, 0x5555, false, 0, 0, fixed_jitter, &jit);

        trata_profile_t prof = {};
        prof.blood_group = 3;
        prof.age_band = 2;
        prof.med_flags = TRATA_MED_DIABETIC;
        uint8_t prof_bytes[16];
        TEST_ASSERT_EQUAL_INT(TRATA_OK, trata_encode_profile(&prof, prof_bytes));

        CaseStepActions act;
        TEST_ASSERT_TRUE(sm.on_ble_tx_write(&st, prof_bytes, 16, 100, &act));

        // Emergency #1 via LONG_PRESS -> beacon 1, knock pattern, timeout sends PROFILE
        sm.on_button_event(&st, ButtonEvent::LONG_PRESS, 1000, &act);
        TEST_ASSERT_TRUE(act.send_lora);
        TEST_ASSERT_EQUAL_UINT8(TRATA_TYPE_BEACON, act.lora_type);
        TEST_ASSERT_TRUE(st.first_beacon_sent);

        sm.on_knock_pattern(&st);
        TEST_ASSERT_EQUAL_UINT8(2, st.signs_of_life_beacons_left);

        sm.on_rx_window_timeout(&st, 1600, &act);
        TEST_ASSERT_TRUE(act.send_lora);
        TEST_ASSERT_EQUAL_UINT8(TRATA_TYPE_PROFILE, act.lora_type);
        TEST_ASSERT_TRUE(st.profile_after_beacon_sent);

        // Stand down via VERY_LONG_PRESS
        sm.on_button_event(&st, ButtonEvent::VERY_LONG_PRESS, 10000, &act);
        TEST_ASSERT_EQUAL_INT(static_cast<int>(CaseMode::IDLE), static_cast<int>(st.mode));
        TEST_ASSERT_FALSE(st.first_beacon_sent);
        TEST_ASSERT_FALSE(st.profile_after_beacon_pending);
        TEST_ASSERT_FALSE(st.profile_after_beacon_sent);
        TEST_ASSERT_EQUAL_UINT8(0, st.signs_of_life_beacons_left);

        // Emergency #2 via disconnected SHORT_PRESS -> signs_of_life must be 0, PROFILE must re-transmit
        sm.on_button_event(&st, ButtonEvent::SHORT_PRESS, 20000, &act);
        TEST_ASSERT_TRUE(act.send_lora);
        TEST_ASSERT_EQUAL_UINT8(TRATA_TYPE_BEACON, act.lora_type);
        trata_packet_t b_pkt;
        TEST_ASSERT_EQUAL_INT(TRATA_OK, trata_decode(act.lora_bytes, 16, &b_pkt));
        TEST_ASSERT_FALSE(b_pkt.u.victim.signs_of_life);

        sm.on_rx_window_timeout(&st, 20600, &act);
        TEST_ASSERT_TRUE(act.send_lora);
        TEST_ASSERT_EQUAL_UINT8(TRATA_TYPE_PROFILE, act.lora_type);
    }

    // Subtest B: BLE STAND_DOWN clears signs_of_life_beacons_left, first_beacon_sent, profile_after_beacon_sent
    {
        CaseRtcState st;
        CaseSm sm;
        int32_t jit = 0;
        sm.init_cold(&st, 0x6666, false, 0, 0, fixed_jitter, &jit);

        trata_profile_t prof = {};
        prof.blood_group = 5;
        prof.age_band = 4;
        prof.med_flags = TRATA_MED_CARDIAC;
        uint8_t prof_bytes[16];
        TEST_ASSERT_EQUAL_INT(TRATA_OK, trata_encode_profile(&prof, prof_bytes));

        CaseStepActions act;
        TEST_ASSERT_TRUE(sm.on_ble_tx_write(&st, prof_bytes, 16, 100, &act));

        // Emergency #1 via disconnected SHORT_PRESS -> beacon 1, knock pattern, timeout sends PROFILE
        sm.on_button_event(&st, ButtonEvent::SHORT_PRESS, 1000, &act);
        TEST_ASSERT_TRUE(act.send_lora);
        sm.on_knock_pattern(&st);
        sm.on_rx_window_timeout(&st, 1600, &act);
        TEST_ASSERT_TRUE(act.send_lora);
        TEST_ASSERT_EQUAL_UINT8(TRATA_TYPE_PROFILE, act.lora_type);
        TEST_ASSERT_TRUE(st.profile_after_beacon_sent);

        // Phone reconnects and sends BLE STAND_DOWN
        sm.on_ble_connect(&st, true, 5000, &act);
        uint8_t stand_down = static_cast<uint8_t>(ControlOpcode::STAND_DOWN);
        TEST_ASSERT_TRUE(sm.on_ble_control_write(&st, &stand_down, 1, 5100, &act));
        TEST_ASSERT_EQUAL_INT(static_cast<int>(CaseMode::IDLE), static_cast<int>(st.mode));
        TEST_ASSERT_FALSE(st.first_beacon_sent);
        TEST_ASSERT_FALSE(st.profile_after_beacon_pending);
        TEST_ASSERT_FALSE(st.profile_after_beacon_sent);
        TEST_ASSERT_EQUAL_UINT8(0, st.signs_of_life_beacons_left);

        // Disconnect and trigger Emergency #2 via LONG_PRESS -> signs_of_life=0, PROFILE re-transmitted on ACK
        sm.on_ble_connect(&st, false, 9000, &act);
        sm.on_button_event(&st, ButtonEvent::LONG_PRESS, 10000, &act);
        TEST_ASSERT_TRUE(act.send_lora);
        TEST_ASSERT_EQUAL_UINT8(TRATA_TYPE_BEACON, act.lora_type);
        trata_packet_t b_pkt;
        TEST_ASSERT_EQUAL_INT(TRATA_OK, trata_decode(act.lora_bytes, 16, &b_pkt));
        TEST_ASSERT_FALSE(b_pkt.u.victim.signs_of_life);

        trata_ack_t ack = {0x6666, act.lora_seq, TRATA_ACK_RECEIVED, TRATA_ETA_UNKNOWN, 0, TRATA_TYPE_BEACON};
        uint8_t ack_bytes[16];
        TEST_ASSERT_EQUAL_INT(TRATA_OK, trata_encode_ack(&ack, ack_bytes));
        TEST_ASSERT_TRUE(sm.on_lora_rx(&st, ack_bytes, 16, 10200, &act));
        TEST_ASSERT_TRUE(act.send_lora);
        TEST_ASSERT_EQUAL_UINT8(TRATA_TYPE_PROFILE, act.lora_type);
    }
}

void test_case_sm_heartbeat_timeout(void) {
    CaseRtcState st;
    CaseSm sm;
    sm.init_cold(&st, 0x1234, false, 0, 0);

    // Idle mode: no heartbeat loss triggers beacon
    CaseStepActions act;
    sm.tick(&st, 60000, &act);
    TEST_ASSERT_EQUAL_INT(static_cast<int>(CaseMode::IDLE), static_cast<int>(st.mode));

    // Armed mode: 30 s without PING -> beacon with phone_alive=0 and FORCED_DEAD_RED
    uint8_t enter_cmd = static_cast<uint8_t>(ControlOpcode::ENTER_DISASTER);
    TEST_ASSERT_TRUE(sm.on_ble_control_write(&st, &enter_cmd, 1, 60000, &act));
    sm.tick(&st, 89999, &act);
    TEST_ASSERT_TRUE(st.phone_alive);
    sm.tick(&st, 90000, &act);
    TEST_ASSERT_FALSE(st.phone_alive);
    TEST_ASSERT_EQUAL_INT(static_cast<int>(CaseMode::BEACON), static_cast<int>(st.mode));
    TEST_ASSERT_EQUAL_INT(static_cast<int>(LedPattern::FORCED_DEAD_RED), static_cast<int>(st.led_pattern));
}

void test_spec_section_3_timing_and_tier_aging(void) {
    // Verify locked §3 constants in trata_config.h
    TEST_ASSERT_EQUAL_UINT32(600, kCaseRxWindowMs);
    TEST_ASSERT_EQUAL_UINT32(40, kBaseAckDelayMs);
    TEST_ASSERT_EQUAL_UINT8(5, kMaxTxAttempts);
    TEST_ASSERT_EQUAL_UINT32(2000, kRetryDelaysMs[0]);
    TEST_ASSERT_EQUAL_UINT32(4000, kRetryDelaysMs[1]);
    TEST_ASSERT_EQUAL_UINT32(8000, kRetryDelaysMs[2]);
    TEST_ASSERT_EQUAL_UINT32(16000, kRetryDelaysMs[3]);
    TEST_ASSERT_EQUAL_INT32(500, kRetryJitterMs);
    TEST_ASSERT_EQUAL_UINT32(5000, kBeaconFastIntervalMs);
    TEST_ASSERT_EQUAL_UINT32(30000, kBeaconMedIntervalMs);
    TEST_ASSERT_EQUAL_UINT32(120000, kBeaconSlowIntervalMs);
    TEST_ASSERT_EQUAL_UINT32(60000, kBeaconFastDurationMs);
    TEST_ASSERT_EQUAL_UINT32(600000, kBeaconMedEndMs);

    // Negative & out-of-range retry jitter clamping (-9999 clamps to -500 ms)
    CaseRtcState st;
    CaseSm sm;
    int32_t huge_neg_jit = -9999;
    sm.init_cold(&st, 0x7777, false, 0, 1000, passthrough_jitter, &huge_neg_jit);
    CaseStepActions act;
    sm.on_ble_connect(&st, true, 1000, &act);
    uint8_t phone_sos[16];
    make_phone_sos(phone_sos);
    TEST_ASSERT_TRUE(sm.on_ble_tx_write(&st, phone_sos, 16, 1000, &act));

    uint64_t t = 1600;
    const uint64_t min_delays[4] = {1500, 3500, 7500, 15500};
    for (int i = 0; i < 4; ++i) {
        uint8_t ping_cmd = static_cast<uint8_t>(ControlOpcode::PING);
        sm.on_ble_control_write(&st, &ping_cmd, 1, t, &act);
        sm.on_rx_window_timeout(&st, t, &act);
        sm.tick(&st, t + min_delays[i] - 1, &act);
        TEST_ASSERT_FALSE(act.send_lora);
        sm.tick(&st, t + min_delays[i], &act);
        TEST_ASSERT_TRUE(act.send_lora);
        t += min_delays[i] + kCaseRxWindowMs;
    }

    // Beacon tier aging: FAST -> MEDIUM at 60 s, MEDIUM -> SLOW at 600 s
    int32_t zero_jit = 0;
    sm.init_cold(&st, 0x8888, false, 0, 0, fixed_jitter, &zero_jit);
    sm.on_button_event(&st, ButtonEvent::SHORT_PRESS, 0, &act);
    TEST_ASSERT_EQUAL_INT(static_cast<int>(BeaconTier::FAST), static_cast<int>(st.beacon_tier));
    TEST_ASSERT_TRUE(CaseSm::needs_continuous_knock_listen(st));

    sm.on_rx_window_timeout(&st, 600, &act);
    TEST_ASSERT_EQUAL_UINT64(5600ULL, CaseSm::next_wakeup_ms(st));
    while (st.next_beacon_at_ms < 60000ULL) {
        uint64_t b_t = st.next_beacon_at_ms;
        sm.tick(&st, b_t, &act);
        TEST_ASSERT_TRUE(act.send_lora);
        sm.on_rx_window_timeout(&st, b_t + kCaseRxWindowMs, &act);
    }
    sm.tick(&st, 59999, &act);
    TEST_ASSERT_EQUAL_INT(static_cast<int>(BeaconTier::FAST), static_cast<int>(st.beacon_tier));

    sm.tick(&st, 60000, &act);
    TEST_ASSERT_EQUAL_INT(static_cast<int>(BeaconTier::MEDIUM), static_cast<int>(st.beacon_tier));
    TEST_ASSERT_FALSE(CaseSm::needs_continuous_knock_listen(st));
    TEST_ASSERT_EQUAL_UINT64(st.next_beacon_at_ms - 3000ULL, CaseSm::next_wakeup_ms(st));

    while (st.next_beacon_at_ms < 600000ULL) {
        uint64_t b_t = st.next_beacon_at_ms;
        sm.tick(&st, b_t, &act);
        TEST_ASSERT_TRUE(act.send_lora);
        sm.on_rx_window_timeout(&st, b_t + kCaseRxWindowMs, &act);
    }
    sm.tick(&st, 599999, &act);
    TEST_ASSERT_EQUAL_INT(static_cast<int>(BeaconTier::MEDIUM), static_cast<int>(st.beacon_tier));
    sm.tick(&st, 600000, &act);
    TEST_ASSERT_EQUAL_INT(static_cast<int>(BeaconTier::SLOW), static_cast<int>(st.beacon_tier));
    TEST_ASSERT_EQUAL_UINT64(st.next_beacon_at_ms - 3000ULL, CaseSm::next_wakeup_ms(st));

    // Forced-dead grace: RECEIVED < 60 s keeps FAST, >= 60 s transitions to MEDIUM
    sm.init_cold(&st, 0x9999, false, 0, 0, fixed_jitter, &zero_jit);
    sm.on_button_event(&st, ButtonEvent::LONG_PRESS, 1000, &act);
    trata_ack_t ack = {0x9999, act.lora_seq, TRATA_ACK_RECEIVED, TRATA_ETA_UNKNOWN, 0, TRATA_TYPE_BEACON};
    uint8_t ack_bytes[16];
    TEST_ASSERT_EQUAL_INT(TRATA_OK, trata_encode_ack(&ack, ack_bytes));
    TEST_ASSERT_TRUE(sm.on_lora_rx(&st, ack_bytes, 16, 60999, &act));
    TEST_ASSERT_EQUAL_INT(static_cast<int>(BeaconTier::FAST), static_cast<int>(st.beacon_tier));

    sm.tick(&st, st.next_beacon_at_ms, &act);
    ack.seq = act.lora_seq;
    TEST_ASSERT_EQUAL_INT(TRATA_OK, trata_encode_ack(&ack, ack_bytes));
    uint64_t after_grace = (st.forced_dead_entered_ms + kForcedDeadGraceMs + 1000ULL);
    TEST_ASSERT_TRUE(sm.on_lora_rx(&st, ack_bytes, 16, after_grace, &act));
    TEST_ASSERT_EQUAL_INT(static_cast<int>(BeaconTier::MEDIUM), static_cast<int>(st.beacon_tier));
}

// --- KnockDetector tests ---

static void make_noise_frame(int16_t *out, int amp, uint32_t *seed) {
    for (size_t i = 0; i < KnockDetector::kFrameSamples; ++i) {
        *seed = *seed * 1664525u + 1013904223u;
        int32_t r = static_cast<int32_t>((*seed >> 16) & 0x7FFFu) - 16384;
        out[i] = static_cast<int16_t>((r * amp) / 16384);
    }
}

static void make_knock_burst(KnockDetector *kd, uint32_t *seed, int bg_amp, int knock_amp) {
    int16_t frame[KnockDetector::kFrameSamples];
    // 1 sharp peak frame (+25 dB over hall noise), then exponential decay (50% amplitude/frame = -6 dB/frame)
    for (size_t i = 0; i < KnockDetector::kFrameSamples; ++i) {
        double env = (i < 60) ? 1.0 : 0.5;
        frame[i] = static_cast<int16_t>(knock_amp * env * sin(2.0 * M_PI * 450.0 * i / 16000.0));
    }
    kd->process_frame(frame, KnockDetector::kFrameSamples);

    for (int f = 0; f < 4; ++f) {
        make_noise_frame(frame, bg_amp, seed);
        kd->process_frame(frame, KnockDetector::kFrameSamples);
    }
}

static void feed_noise(KnockDetector *kd, int frames, uint32_t *seed, int bg_amp) {
    int16_t frame[KnockDetector::kFrameSamples];
    for (int f = 0; f < frames; ++f) {
        make_noise_frame(frame, bg_amp, seed);
        kd->process_frame(frame, KnockDetector::kFrameSamples);
    }
}

void test_knock_detector_3_knocks_in_hall_noise(void) {
    KnockDetector kd;
    kd.reset();

    uint32_t seed = 42;
    int16_t frame[KnockDetector::kFrameSamples];
    const int bg_amp = 150;     // ~39 dB hall noise
    const int knock_amp = 9000; // ~75 dB knock (+36 dB over noise)

    // 1 s hall noise warmup
    for (int f = 0; f < 100; ++f) {
        make_noise_frame(frame, bg_amp, &seed);
        TEST_ASSERT_FALSE(kd.process_frame(frame, KnockDetector::kFrameSamples));
    }

    // Knock 1 at t=1000 ms
    make_knock_burst(&kd, &seed, bg_amp, knock_amp);
    TEST_ASSERT_EQUAL_UINT32(1, kd.knock_count());
    TEST_ASSERT_EQUAL_UINT32(0, kd.pattern_count());

    // 300 ms hall noise (30 frames)
    for (int f = 0; f < 30; ++f) {
        make_noise_frame(frame, bg_amp, &seed);
        TEST_ASSERT_FALSE(kd.process_frame(frame, KnockDetector::kFrameSamples));
    }

    // Knock 2 at t=1350 ms
    make_knock_burst(&kd, &seed, bg_amp, knock_amp);
    TEST_ASSERT_EQUAL_UINT32(2, kd.knock_count());

    // 350 ms hall noise
    for (int f = 0; f < 35; ++f) {
        make_noise_frame(frame, bg_amp, &seed);
        TEST_ASSERT_FALSE(kd.process_frame(frame, KnockDetector::kFrameSamples));
    }

    // Knock 3 -> pattern detected on decay frame inside make_knock_burst!
    make_knock_burst(&kd, &seed, bg_amp, knock_amp);
    TEST_ASSERT_EQUAL_UINT32(3, kd.knock_count());
    TEST_ASSERT_EQUAL_UINT32(1, kd.pattern_count());
}

void test_knock_detector_rejects_speech_and_bad_gaps(void) {
    KnockDetector kd;
    kd.reset();
    uint32_t seed = 99;
    int16_t frame[KnockDetector::kFrameSamples];
    const int bg_amp = 150;

    feed_noise(&kd, 100, &seed, bg_amp);

    // Sustained loud speech for 120 ms (12 frames): fails 6 dB decay within 50 ms
    for (int f = 0; f < 12; ++f) {
        make_noise_frame(frame, 8000, &seed);
        kd.process_frame(frame, KnockDetector::kFrameSamples);
    }
    TEST_ASSERT_EQUAL_UINT32(0, kd.knock_count());

    feed_noise(&kd, 100, &seed, bg_amp);

    // Slow ramp (> 1 frame rise): +8.5 dB -> +14.5 dB -> +22.5 dB -> decay -> rejected
    make_noise_frame(frame, 400, &seed);
    kd.process_frame(frame, KnockDetector::kFrameSamples);
    make_noise_frame(frame, 800, &seed);
    kd.process_frame(frame, KnockDetector::kFrameSamples);
    make_noise_frame(frame, 2000, &seed);
    kd.process_frame(frame, KnockDetector::kFrameSamples);
    feed_noise(&kd, 20, &seed, bg_amp);
    TEST_ASSERT_EQUAL_UINT32(0, kd.knock_count());

    // Two knocks too far apart (1200 ms > 1000 ms) then 3rd knock -> no pattern
    make_knock_burst(&kd, &seed, bg_amp, 9000);
    feed_noise(&kd, 120, &seed, bg_amp);
    make_knock_burst(&kd, &seed, bg_amp, 9000);
    feed_noise(&kd, 30, &seed, bg_amp);
    make_knock_burst(&kd, &seed, bg_amp, 9000);
    TEST_ASSERT_EQUAL_UINT32(3, kd.knock_count());
    TEST_ASSERT_EQUAL_UINT32(0, kd.pattern_count());
}

void test_knock_detector_boundary_gaps_refractory_and_recovery(void) {
    const int bg_amp = 150;
    const int knock_amp = 9000;

    // 1. Exact 150 ms peak-to-peak gap (5 frames burst + 10 noise frames = 15 frames = 150 ms)
    {
        KnockDetector kd;
        kd.reset();
        uint32_t seed = 101;
        feed_noise(&kd, 100, &seed, bg_amp);
        make_knock_burst(&kd, &seed, bg_amp, knock_amp);
        feed_noise(&kd, 10, &seed, bg_amp);
        make_knock_burst(&kd, &seed, bg_amp, knock_amp);
        feed_noise(&kd, 10, &seed, bg_amp);
        make_knock_burst(&kd, &seed, bg_amp, knock_amp);
        TEST_ASSERT_EQUAL_UINT32(3, kd.knock_count());
        TEST_ASSERT_EQUAL_UINT32(1, kd.pattern_count());
    }

    // 2. Exact 1000 ms peak-to-peak gap (5 frames burst + 95 noise frames = 100 frames = 1000 ms)
    {
        KnockDetector kd;
        kd.reset();
        uint32_t seed = 102;
        feed_noise(&kd, 100, &seed, bg_amp);
        make_knock_burst(&kd, &seed, bg_amp, knock_amp);
        feed_noise(&kd, 95, &seed, bg_amp);
        make_knock_burst(&kd, &seed, bg_amp, knock_amp);
        feed_noise(&kd, 95, &seed, bg_amp);
        make_knock_burst(&kd, &seed, bg_amp, knock_amp);
        TEST_ASSERT_EQUAL_UINT32(3, kd.knock_count());
        TEST_ASSERT_EQUAL_UINT32(1, kd.pattern_count());
    }

    // 3. Reject < 150 ms gap (140 ms = 5 + 9 noise frames)
    {
        KnockDetector kd;
        kd.reset();
        uint32_t seed = 103;
        feed_noise(&kd, 100, &seed, bg_amp);
        make_knock_burst(&kd, &seed, bg_amp, knock_amp);
        feed_noise(&kd, 9, &seed, bg_amp);
        make_knock_burst(&kd, &seed, bg_amp, knock_amp);
        feed_noise(&kd, 25, &seed, bg_amp);
        make_knock_burst(&kd, &seed, bg_amp, knock_amp);
        TEST_ASSERT_EQUAL_UINT32(3, kd.knock_count());
        TEST_ASSERT_EQUAL_UINT32(0, kd.pattern_count());
    }

    // 4. Reject > 1000 ms gap (1010 ms = 5 + 96 noise frames)
    {
        KnockDetector kd;
        kd.reset();
        uint32_t seed = 104;
        feed_noise(&kd, 100, &seed, bg_amp);
        make_knock_burst(&kd, &seed, bg_amp, knock_amp);
        feed_noise(&kd, 96, &seed, bg_amp);
        make_knock_burst(&kd, &seed, bg_amp, knock_amp);
        feed_noise(&kd, 25, &seed, bg_amp);
        make_knock_burst(&kd, &seed, bg_amp, knock_amp);
        TEST_ASSERT_EQUAL_UINT32(3, kd.knock_count());
        TEST_ASSERT_EQUAL_UINT32(0, kd.pattern_count());
    }

    // 5. Reject > 4 s span (2100 ms + 2100 ms = 4200 ms)
    {
        KnockDetector kd;
        kd.reset();
        uint32_t seed = 105;
        feed_noise(&kd, 100, &seed, bg_amp);
        make_knock_burst(&kd, &seed, bg_amp, knock_amp);
        feed_noise(&kd, 205, &seed, bg_amp);
        make_knock_burst(&kd, &seed, bg_amp, knock_amp);
        feed_noise(&kd, 205, &seed, bg_amp);
        make_knock_burst(&kd, &seed, bg_amp, knock_amp);
        TEST_ASSERT_EQUAL_UINT32(3, kd.knock_count());
        TEST_ASSERT_EQUAL_UINT32(0, kd.pattern_count());
    }

    // 6. Reject < 100 ms refractory (80 ms = 5 + 3 noise frames)
    {
        KnockDetector kd;
        kd.reset();
        uint32_t seed = 106;
        feed_noise(&kd, 100, &seed, bg_amp);
        make_knock_burst(&kd, &seed, bg_amp, knock_amp);
        feed_noise(&kd, 3, &seed, bg_amp);
        make_knock_burst(&kd, &seed, bg_amp, knock_amp);
        TEST_ASSERT_EQUAL_UINT32(1, kd.knock_count());
        TEST_ASSERT_EQUAL_UINT32(0, kd.pattern_count());
    }

    // 7. Recovery: bad 140 ms gap followed by two valid 300 ms gaps -> 4th knock triggers pattern
    {
        KnockDetector kd;
        kd.reset();
        uint32_t seed = 107;
        feed_noise(&kd, 100, &seed, bg_amp);
        make_knock_burst(&kd, &seed, bg_amp, knock_amp);
        feed_noise(&kd, 9, &seed, bg_amp); // 140 ms
        make_knock_burst(&kd, &seed, bg_amp, knock_amp);
        feed_noise(&kd, 25, &seed, bg_amp); // 300 ms
        make_knock_burst(&kd, &seed, bg_amp, knock_amp);
        TEST_ASSERT_EQUAL_UINT32(0, kd.pattern_count());
        feed_noise(&kd, 25, &seed, bg_amp); // 300 ms
        make_knock_burst(&kd, &seed, bg_amp, knock_amp);
        TEST_ASSERT_EQUAL_UINT32(4, kd.knock_count());
        TEST_ASSERT_EQUAL_UINT32(1, kd.pattern_count());
    }
}

static void make_sine_frame(int16_t *out, int amp) {
    for (size_t i = 0; i < KnockDetector::kFrameSamples; ++i) {
        out[i] = static_cast<int16_t>(amp * sin(2.0 * M_PI * 450.0 * i / 16000.0));
    }
}

void test_knock_detector_straddling_50ms_decay_window(void) {
    const int bg_amp = 150;
    int16_t frame[KnockDetector::kFrameSamples];

    // 1. Straddling knock: onset at N (amp=950), peak at N+1 (amp=3000), -4 dB at N+2..N+5 (amp=1900),
    //    decay >= 6 dB at N+6 (50 ms post-peak) -> accepted (knock_count == 1).
    {
        KnockDetector kd;
        kd.reset();
        uint32_t seed = 201;
        feed_noise(&kd, 100, &seed, bg_amp);

        make_sine_frame(frame, 950);
        kd.process_frame(frame, KnockDetector::kFrameSamples); // N
        make_sine_frame(frame, 3000);
        kd.process_frame(frame, KnockDetector::kFrameSamples); // N+1 (peak)
        for (int f = 0; f < 4; ++f) {
            make_sine_frame(frame, 1900);
            kd.process_frame(frame, KnockDetector::kFrameSamples); // N+2..N+5 (10..40 ms post-peak)
        }
        make_noise_frame(frame, bg_amp, &seed);
        kd.process_frame(frame, KnockDetector::kFrameSamples); // N+6 (50 ms post-peak)
        TEST_ASSERT_EQUAL_UINT32(1, kd.knock_count());
    }

    // 2. Straddling knock decaying only at 60 ms post-peak (N+7) -> rejected (knock_count == 0).
    {
        KnockDetector kd;
        kd.reset();
        uint32_t seed = 202;
        feed_noise(&kd, 100, &seed, bg_amp);

        make_sine_frame(frame, 950);
        kd.process_frame(frame, KnockDetector::kFrameSamples); // N
        make_sine_frame(frame, 3000);
        kd.process_frame(frame, KnockDetector::kFrameSamples); // N+1 (peak)
        for (int f = 0; f < 5; ++f) {
            make_sine_frame(frame, 1900);
            kd.process_frame(frame, KnockDetector::kFrameSamples); // N+2..N+6 (10..50 ms post-peak)
        }
        make_noise_frame(frame, bg_amp, &seed);
        kd.process_frame(frame, KnockDetector::kFrameSamples); // N+7 (60 ms post-peak)
        TEST_ASSERT_EQUAL_UINT32(0, kd.knock_count());
    }

    // 3. Slow 2-frame rise must not allow a second peak shift at N+2.
    {
        KnockDetector kd;
        kd.reset();
        uint32_t seed = 203;
        feed_noise(&kd, 100, &seed, bg_amp);

        make_sine_frame(frame, 950);
        kd.process_frame(frame, KnockDetector::kFrameSamples); // N (onset)
        make_sine_frame(frame, 1200);
        kd.process_frame(frame, KnockDetector::kFrameSamples); // N+1 (1st shift allowed)
        make_sine_frame(frame, 4000);
        kd.process_frame(frame, KnockDetector::kFrameSamples); // N+2 (2nd shift must NOT happen)
        for (int f = 0; f < 4; ++f) {
            make_sine_frame(frame, 1500);
            kd.process_frame(frame, KnockDetector::kFrameSamples); // N+3..N+6 (> N+1 - 6 dB)
        }
        make_noise_frame(frame, bg_amp, &seed);
        kd.process_frame(frame, KnockDetector::kFrameSamples); // N+7
        TEST_ASSERT_EQUAL_UINT32(0, kd.knock_count());
    }
}

// --- BaroFloorEstimator tests ---

void test_baro_floor_estimator(void) {
    BaroFloorEstimator baro;
    baro.reset();
    baro.set_reference(1013.25f);

    // < 10 samples warmup -> unstable, unknown
    for (int i = 0; i < 9; ++i) {
        baro.push_sample(1013.25f);
    }
    TEST_ASSERT_FALSE(baro.is_stable());
    TEST_ASSERT_EQUAL_INT8(TRATA_FLOOR_UNKNOWN, baro.estimated_floor());

    // Unstable window -> unknown
    for (int i = 0; i < 10; ++i) {
        baro.add_sample(1013.25f + (i % 2 == 0 ? 0.2f : -0.2f));
    }
    TEST_ASSERT_FALSE(baro.is_stable());
    TEST_ASSERT_EQUAL_INT8(TRATA_FLOOR_UNKNOWN, baro.estimated_floor());

    // Std dev boundary: alternating +/-0.051 has stddev >= 0.05 -> unstable
    for (int i = 0; i < 10; ++i) {
        baro.add_sample(1013.25f + (i % 2 == 0 ? 0.051f : -0.051f));
    }
    TEST_ASSERT_FALSE(baro.is_stable());

    // Alternating +/-0.04 has stddev == 0.04 (< 0.05) -> stable floor 0
    for (int i = 0; i < 10; ++i) {
        baro.add_sample(1013.25f + (i % 2 == 0 ? 0.04f : -0.04f));
    }
    TEST_ASSERT_TRUE(baro.is_stable());
    TEST_ASSERT_EQUAL_INT8(0, baro.estimate_floor());

    // Stable 3 floors up (-3 * 0.37 = -1.11 hPa)
    for (int i = 0; i < 10; ++i) {
        baro.add_sample(1013.25f - 1.11f);
    }
    TEST_ASSERT_TRUE(baro.is_stable());
    TEST_ASSERT_EQUAL_INT8(3, baro.estimated_floor());

    // Stable basement (-2 floors)
    for (int i = 0; i < 10; ++i) {
        baro.add_sample(1013.25f + 0.74f);
    }
    TEST_ASSERT_EQUAL_INT8(-2, baro.estimated_floor());
}

void test_baro_30min_drift_gating_and_case_fallback(void) {
    // 1. Continuous 1 Hz with drift <= 0.37 hPa over 30 min -> NOT disabled
    {
        BaroFloorEstimator baro;
        baro.reset();
        baro.set_reference(1013.25f);
        // Sitting at Floor 3 (-1.11 hPa from ref) with 0.36 hPa gentle weather drift
        uint32_t t = 0;
        for (int s = 0; s <= 1800; ++s) {
            float p = (1013.25f - 1.11f) + (0.36f * static_cast<float>(s) / 1800.0f);
            baro.push_sample(p, t);
            t += 1000UL;
        }
        TEST_ASSERT_FALSE(baro.is_drift_disabled());
        TEST_ASSERT_TRUE(baro.is_stable());
        TEST_ASSERT_NOT_EQUAL_INT8(TRATA_FLOOR_UNKNOWN, baro.estimate_floor());
    }

    // 2. Exact +/-1 floor (0.37 hPa) across sparse deep-sleep wakeups -> NOT disabled
    {
        BaroFloorEstimator baro;
        baro.reset();
        baro.set_reference(1012.88f);
        for (uint32_t t = 0; t <= 1800000UL; t += 120000UL) {
            float p = (t < 900000UL) ? 1012.88f : 1012.51f; // diff = 0.37 hPa
            baro.push_sample(p, t);
        }
        TEST_ASSERT_FALSE(baro.is_drift_disabled());
    }

    // 3. Continuous 1 Hz with > 0.37 hPa drift over 30 min -> disabled, survives set_reference()
    {
        BaroFloorEstimator baro;
        baro.reset();
        baro.set_reference(1013.25f);
        for (uint32_t s = 0; s <= 1800; ++s) {
            float p = 1013.25f - (0.38f * static_cast<float>(s) / 1800.0f);
            baro.push_sample(p, s * 1000UL);
        }
        // Feed 10 identical samples right after so is_stable() is true
        for (uint32_t s = 1801; s <= 1810; ++s) {
            baro.push_sample(1012.87f, s * 1000UL);
        }
        TEST_ASSERT_TRUE(baro.is_stable());
        TEST_ASSERT_TRUE(baro.is_drift_disabled());
        TEST_ASSERT_EQUAL_INT8(TRATA_FLOOR_UNKNOWN, baro.estimated_floor());

        // Calling set_reference() on subsequent wakeups must NOT clear drift_disabled_
        baro.set_reference(1012.87f);
        TEST_ASSERT_TRUE(baro.is_drift_disabled());
        TEST_ASSERT_EQUAL_INT8(TRATA_FLOOR_UNKNOWN, baro.estimate_floor());
    }

    // 4. Deep-sleep sparse wakeups (every 2 min) with 0.45 hPa storm drop over 30 min -> disabled
    {
        BaroFloorEstimator baro;
        baro.reset();
        baro.set_reference(1013.25f);
        for (uint32_t m = 0; m <= 30; m += 2) {
            float p = 1013.25f - (0.45f * static_cast<float>(m) / 30.0f);
            baro.push_sample(p, m * 60000UL);
        }
        TEST_ASSERT_TRUE(baro.is_drift_disabled());
        TEST_ASSERT_EQUAL_INT8(TRATA_FLOOR_UNKNOWN, baro.estimated_floor());
    }

    // 5. CaseSm::on_baro_floor fallback: falls back to spoken_floor when present, else UNKNOWN
    {
        CaseRtcState st;
        CaseSm sm;
        int32_t jit = 0;
        sm.init_cold(&st, 0x3333, false, 0, 0, fixed_jitter, &jit);
        sm.on_baro_floor(&st, 4);
        TEST_ASSERT_TRUE(st.has_baro_floor);

        // Disable baro -> TRATA_FLOOR_UNKNOWN -> beacon carries UNKNOWN when no spoken floor
        sm.on_baro_floor(&st, TRATA_FLOOR_UNKNOWN);
        TEST_ASSERT_FALSE(st.has_baro_floor);

        CaseStepActions act;
        sm.on_button_event(&st, ButtonEvent::SHORT_PRESS, 100, &act);
        trata_packet_t pkt;
        TEST_ASSERT_EQUAL_INT(TRATA_OK, trata_decode(act.lora_bytes, 16, &pkt));
        TEST_ASSERT_EQUAL_INT8(TRATA_FLOOR_UNKNOWN, pkt.u.victim.floor);

        // Restore cached SOS with spoken_floor=3 -> beacon falls back to spoken_floor=3
        trata_victim_t v = {};
        v.floor = 3;
        v.lat_e7 = TRATA_LATLON_NONE;
        v.lon_e7 = TRATA_LATLON_NONE;
        sm.restore_cached_sos(&st, v);
        sm.on_rx_window_timeout(&st, 700, &act);
        sm.tick(&st, 5700, &act);
        TEST_ASSERT_TRUE(act.send_lora);
        TEST_ASSERT_EQUAL_INT(TRATA_OK, trata_decode(act.lora_bytes, 16, &pkt));
        TEST_ASSERT_EQUAL_INT8(3, pkt.u.victim.floor);
    }
}

// --- packet/c wire codec tests ---

void test_packet_c_wire_vectors_and_normalization(void) {
    // CRC-8/SMBUS check
    const uint8_t crc_in[] = {'1', '2', '3', '4', '5', '6', '7', '8', '9'};
    TEST_ASSERT_EQUAL_UINT8(0xF4, trata_crc8(crc_in, sizeof(crc_in)));

    // §2.8 demo_sos encode & decode
    uint8_t expected[16];
    hex_to_bytes("114A2F0707BB4F202E3FFF101E311C6E", expected, 16);
    trata_victim_t v = {};
    v.type = TRATA_TYPE_SOS;
    v.device_id = 0x4A2F;
    v.seq = 7;
    v.lat_e7 = 129716000;
    v.lon_e7 = 775946000;
    v.crisis = TRATA_CRISIS_BUILDING_COLLAPSE;
    v.urgency = TRATA_URGENCY_CRITICAL;
    v.phone_alive = true;
    v.signs_of_life = false;
    v.headcount = 3;
    v.injured = 1;
    v.floor = 3;
    v.med_insulin = true;
    uint8_t out[16];
    TEST_ASSERT_EQUAL_INT(TRATA_OK, trata_encode_victim(&v, out));
    TEST_ASSERT_EQUAL_UINT8_ARRAY(expected, out, 16);

    trata_packet_t pkt;
    TEST_ASSERT_EQUAL_INT(TRATA_OK, trata_decode(out, 16, &pkt));
    TEST_ASSERT_TRUE(trata_location_valid(&pkt.u.victim));

    // §2.8 demo_beacon_dead_life & beacon_no_fix_no_sos & sos_southern_basement
    uint8_t vec[16];
    hex_to_bytes("124A2F0907BB4F202E3FFF101D311C24", vec, 16);
    TEST_ASSERT_EQUAL_INT(TRATA_OK, trata_decode(vec, 16, &pkt));
    TEST_ASSERT_EQUAL_UINT8(TRATA_TYPE_BEACON, pkt.type);
    TEST_ASSERT_FALSE(pkt.u.victim.phone_alive);
    TEST_ASSERT_TRUE(pkt.u.victim.signs_of_life);

    hex_to_bytes("124A2F007FFFFFFF7FFFFFFF00FF80F4", vec, 16);
    TEST_ASSERT_EQUAL_INT(TRATA_OK, trata_decode(vec, 16, &pkt));
    TEST_ASSERT_FALSE(trata_location_valid(&pkt.u.victim));
    TEST_ASSERT_EQUAL_UINT8(TRATA_COUNT_UNKNOWN, pkt.u.victim.headcount);
    TEST_ASSERT_EQUAL_INT8(TRATA_FLOOR_UNKNOWN, pkt.u.victim.floor);

    hex_to_bytes("110001FFEBC778980AFB4B682AE0F343", vec, 16);
    TEST_ASSERT_EQUAL_INT(TRATA_OK, trata_decode(vec, 16, &pkt));
    TEST_ASSERT_EQUAL_INT32(-339249000, pkt.u.victim.lat_e7);
    TEST_ASSERT_EQUAL_INT8(-2, pkt.u.victim.floor);
    TEST_ASSERT_TRUE(pkt.u.victim.med_cannot_walk);
    TEST_ASSERT_TRUE(pkt.u.victim.med_severe_allergy);

    // §2.8 demo_profile & trata_med_bits_from_profile
    hex_to_bytes("144A2F0A73000300000000000000003E", expected, 16);
    trata_profile_t p = {0x4A2F, 10, 7, 3, TRATA_MED_DIABETIC | TRATA_MED_INSULIN_DEPENDENT, 0};
    TEST_ASSERT_EQUAL_INT(TRATA_OK, trata_encode_profile(&p, out));
    TEST_ASSERT_EQUAL_UINT8_ARRAY(expected, out, 16);
    TEST_ASSERT_EQUAL_UINT8(TRATA_SOS_MED_INSULIN, trata_med_bits_from_profile(p.med_flags));

    // §2.8 ack_rescue encode
    hex_to_bytes("134A2F09020F0102000000000000008D", expected, 16);
    trata_ack_t ack = {0x4A2F, 9, TRATA_ACK_RESCUE, 15, 1, TRATA_TYPE_BEACON};
    TEST_ASSERT_EQUAL_INT(TRATA_OK, trata_encode_ack(&ack, out));
    TEST_ASSERT_EQUAL_UINT8_ARRAY(expected, out, 16);

    // Normalization: headcount=20 -> 14, injured=5 > headcount=3 -> headcount=5, floor=30/-30 -> +/-15, half-sentinel -> both NONE
    trata_victim_t norm = v;
    norm.headcount = 20;
    norm.injured = 1;
    norm.floor = 30;
    norm.lat_e7 = TRATA_LATLON_NONE;
    TEST_ASSERT_EQUAL_INT(TRATA_OK, trata_encode_victim(&norm, out));
    TEST_ASSERT_EQUAL_INT(TRATA_OK, trata_decode(out, 16, &pkt));
    TEST_ASSERT_EQUAL_UINT8(14, pkt.u.victim.headcount);
    TEST_ASSERT_EQUAL_INT8(15, pkt.u.victim.floor);
    TEST_ASSERT_EQUAL_INT32(TRATA_LATLON_NONE, pkt.u.victim.lat_e7);
    TEST_ASSERT_EQUAL_INT32(TRATA_LATLON_NONE, pkt.u.victim.lon_e7);

    norm = v;
    norm.headcount = 3;
    norm.injured = 5;
    norm.floor = -30;
    TEST_ASSERT_EQUAL_INT(TRATA_OK, trata_encode_victim(&norm, out));
    TEST_ASSERT_EQUAL_INT(TRATA_OK, trata_decode(out, 16, &pkt));
    TEST_ASSERT_EQUAL_UINT8(5, pkt.u.victim.headcount);
    TEST_ASSERT_EQUAL_UINT8(5, pkt.u.victim.injured);
    TEST_ASSERT_EQUAL_INT8(-15, pkt.u.victim.floor);

    // trata_stamp valid & error preservation + trata_seq_is_newer wraparound
    hex_to_bytes("1100000007BB4F202E3FFF101E311C42", out, 16);
    hex_to_bytes("114A2F0707BB4F202E3FFF101E311C6E", expected, 16);
    TEST_ASSERT_EQUAL_INT(TRATA_OK, trata_stamp(out, 16, 0x4A2F, 7));
    TEST_ASSERT_EQUAL_UINT8_ARRAY(expected, out, 16);

    uint8_t bad_crc[16];
    memcpy(bad_crc, expected, 16);
    bad_crc[13] ^= 0x01;
    TEST_ASSERT_EQUAL_INT(TRATA_ERR_CRC, trata_stamp(bad_crc, 16, 0x1111, 1));
    TEST_ASSERT_EQUAL_INT(TRATA_ERR_LENGTH, trata_stamp(out, 15, 0x1111, 1));
    uint8_t bad_ver[16];
    hex_to_bytes("214A2F0707BB4F202E3FFF101E311CCD", bad_ver, 16);
    TEST_ASSERT_EQUAL_INT(TRATA_ERR_VERSION, trata_stamp(bad_ver, 16, 0x1111, 1));
    uint8_t bad_type[16];
    hex_to_bytes("174A2F0707BB4F202E3FFF101E311CD9", bad_type, 16);
    TEST_ASSERT_EQUAL_INT(TRATA_ERR_TYPE, trata_stamp(bad_type, 16, 0x1111, 1));

    TEST_ASSERT_TRUE(trata_seq_is_newer(0, 255));
    TEST_ASSERT_FALSE(trata_seq_is_newer(255, 0));
    TEST_ASSERT_TRUE(trata_seq_is_newer(71, 200));
    TEST_ASSERT_FALSE(trata_seq_is_newer(72, 200));
}

// --- Regression tests for M1 Challenger Issues #1-#4 & Feature #17 (0x05 NET_MODE) ---

void test_case_sm_queued_profile_survives_sos_confirmed_and_exhaustion(void) {
    // Subtest A: SOS -> PROFILE queued -> SOS attempt 1 times out -> SOS_CONFIRMED arrives
    // before SOS ACK -> SOS_CONFIRMED ACK triggers queued PROFILE LoRa TX + nvs_save_dirty on 16-seq boundary.
    {
        CaseRtcState st;
        CaseSm sm;
        int32_t jit = 0;
        sm.init_cold(&st, 0x4A2F, true, 0, 1000, fixed_jitter, &jit);
        seq_store_mark_persisted(&st.seq_state); // saved_seq=16, current_seq=16

        // Advance 13 sequences so SOS=29, SOS_CONFIRMED=30, PROFILE=31 (current_seq becomes 32 -> 32-16=16 -> persist_pending=true)
        for (int i = 0; i < 13; ++i) {
            seq_store_next(&st.seq_state);
        }
        TEST_ASSERT_FALSE(st.seq_state.persist_pending);

        CaseStepActions act;
        sm.on_ble_connect(&st, true, 1000, &act);

        uint8_t sos[16];
        make_phone_sos(sos);
        TEST_ASSERT_TRUE(sm.on_ble_tx_write(&st, sos, 16, 1000, &act));
        TEST_ASSERT_TRUE(act.send_lora);
        TEST_ASSERT_EQUAL_UINT8(29, act.lora_seq);

        // PROFILE arrives while SOS is active -> queued
        trata_profile_t prof = {};
        prof.blood_group = 7;
        prof.age_band = 3;
        prof.med_flags = TRATA_MED_DIABETIC | TRATA_MED_INSULIN_DEPENDENT;
        uint8_t prof_bytes[16];
        TEST_ASSERT_EQUAL_INT(TRATA_OK, trata_encode_profile(&prof, prof_bytes));
        TEST_ASSERT_TRUE(sm.on_ble_tx_write(&st, prof_bytes, 16, 1100, &act));
        TEST_ASSERT_FALSE(act.send_lora);
        TEST_ASSERT_TRUE(st.queued_profile_tx);

        // SOS attempt 1 times out -> retrying
        sm.on_rx_window_timeout(&st, 1600, &act);
        TEST_ASSERT_TRUE(st.tx_active);
        TEST_ASSERT_TRUE(st.queued_profile_tx);

        // Victim confirms ("Haan") -> SOS_CONFIRMED supersedes SOS while PROFILE is queued
        uint8_t sos_conf[16];
        memcpy(sos_conf, sos, 16);
        sos_conf[0] = (1u << 4) | TRATA_TYPE_SOS_CONFIRMED;
        sos_conf[15] = trata_crc8(sos_conf, 15);
        TEST_ASSERT_TRUE(sm.on_ble_tx_write(&st, sos_conf, 16, 3000, &act));
        TEST_ASSERT_TRUE(act.send_lora);
        TEST_ASSERT_EQUAL_UINT8(TRATA_TYPE_SOS_CONFIRMED, act.lora_type);
        TEST_ASSERT_EQUAL_UINT8(30, act.lora_seq);
        TEST_ASSERT_TRUE(st.queued_profile_tx);

        // Base ACKs SOS_CONFIRMED -> queued PROFILE must transmit immediately with nvs_save_dirty=true
        trata_ack_t ack = {0x4A2F, 30, TRATA_ACK_RECEIVED, TRATA_ETA_UNKNOWN, 0, TRATA_TYPE_SOS_CONFIRMED};
        uint8_t ack_bytes[16];
        TEST_ASSERT_EQUAL_INT(TRATA_OK, trata_encode_ack(&ack, ack_bytes));
        TEST_ASSERT_TRUE(sm.on_lora_rx(&st, ack_bytes, 16, 3210, &act));
        TEST_ASSERT_FALSE(st.queued_profile_tx);
        TEST_ASSERT_TRUE(act.send_lora);
        TEST_ASSERT_EQUAL_UINT8(TRATA_TYPE_PROFILE, act.lora_type);
        TEST_ASSERT_EQUAL_UINT8(31, act.lora_seq);
        TEST_ASSERT_TRUE(st.seq_state.persist_pending);
        TEST_ASSERT_TRUE(act.nvs_save_dirty);
    }

    // Subtest B: SOS -> PROFILE queued -> SOS_CONFIRMED -> 5 failed attempts -> BEACON sends PROFILE after 1st beacon
    {
        CaseRtcState st;
        CaseSm sm;
        int32_t jit = 0;
        sm.init_cold(&st, 0x4A2F, false, 0, 1000, fixed_jitter, &jit);
        CaseStepActions act;
        sm.on_ble_connect(&st, true, 1000, &act);

        uint8_t sos[16];
        make_phone_sos(sos);
        TEST_ASSERT_TRUE(sm.on_ble_tx_write(&st, sos, 16, 1000, &act));

        trata_profile_t prof = {};
        prof.blood_group = 1;
        prof.age_band = 3;
        uint8_t prof_bytes[16];
        TEST_ASSERT_EQUAL_INT(TRATA_OK, trata_encode_profile(&prof, prof_bytes));
        TEST_ASSERT_TRUE(sm.on_ble_tx_write(&st, prof_bytes, 16, 1100, &act));
        TEST_ASSERT_TRUE(st.queued_profile_tx);

        uint8_t sos_conf[16];
        memcpy(sos_conf, sos, 16);
        sos_conf[0] = (1u << 4) | TRATA_TYPE_SOS_CONFIRMED;
        sos_conf[15] = trata_crc8(sos_conf, 15);
        TEST_ASSERT_TRUE(sm.on_ble_tx_write(&st, sos_conf, 16, 2000, &act));
        TEST_ASSERT_TRUE(st.queued_profile_tx);

        uint64_t t = 2600;
        const uint64_t delays[4] = {2000, 4000, 8000, 16000};
        uint8_t ping_cmd = static_cast<uint8_t>(ControlOpcode::PING);
        for (int i = 0; i < 4; ++i) {
            sm.on_ble_control_write(&st, &ping_cmd, 1, t, &act);
            sm.on_rx_window_timeout(&st, t, &act);
            t += delays[i];
            sm.tick(&st, t, &act);
            t += 600;
        }
        sm.on_rx_window_timeout(&st, t, &act);
        TEST_ASSERT_EQUAL_INT(static_cast<int>(CaseMode::BEACON), static_cast<int>(st.mode));
        TEST_ASSERT_TRUE(st.profile_after_beacon_pending);

        // First beacon runs, then times out -> PROFILE transmits right after first beacon
        sm.tick(&st, st.next_beacon_at_ms, &act);
        TEST_ASSERT_TRUE(act.send_lora);
        TEST_ASSERT_EQUAL_UINT8(TRATA_TYPE_BEACON, act.lora_type);
        sm.on_rx_window_timeout(&st, st.next_beacon_at_ms + 600, &act);
        TEST_ASSERT_TRUE(act.send_lora);
        TEST_ASSERT_EQUAL_UINT8(TRATA_TYPE_PROFILE, act.lora_type);
    }

    // Subtest C: PROFILE already in flight when SOS_CONFIRMED supersedes it -> re-queued & sent after ACK
    {
        CaseRtcState st;
        CaseSm sm;
        int32_t jit = 0;
        sm.init_cold(&st, 0x4A2F, false, 0, 1000, fixed_jitter, &jit);
        CaseStepActions act;
        sm.on_ble_connect(&st, true, 1000, &act);

        uint8_t sos[16];
        make_phone_sos(sos);
        TEST_ASSERT_TRUE(sm.on_ble_tx_write(&st, sos, 16, 1000, &act));
        trata_ack_t ack = {0x4A2F, act.lora_seq, TRATA_ACK_RECEIVED, TRATA_ETA_UNKNOWN, 0, TRATA_TYPE_SOS};
        uint8_t ack_bytes[16];
        TEST_ASSERT_EQUAL_INT(TRATA_OK, trata_encode_ack(&ack, ack_bytes));
        TEST_ASSERT_TRUE(sm.on_lora_rx(&st, ack_bytes, 16, 1200, &act));

        trata_profile_t prof = {};
        prof.blood_group = 3;
        uint8_t prof_bytes[16];
        TEST_ASSERT_EQUAL_INT(TRATA_OK, trata_encode_profile(&prof, prof_bytes));
        TEST_ASSERT_TRUE(sm.on_ble_tx_write(&st, prof_bytes, 16, 1300, &act));
        TEST_ASSERT_TRUE(act.send_lora);
        TEST_ASSERT_EQUAL_UINT8(TRATA_TYPE_PROFILE, act.lora_type);

        // SOS_CONFIRMED arrives before PROFILE is ACKed -> supersedes in-flight PROFILE
        uint8_t sos_conf[16];
        memcpy(sos_conf, sos, 16);
        sos_conf[0] = (1u << 4) | TRATA_TYPE_SOS_CONFIRMED;
        sos_conf[15] = trata_crc8(sos_conf, 15);
        TEST_ASSERT_TRUE(sm.on_ble_tx_write(&st, sos_conf, 16, 1400, &act));
        TEST_ASSERT_EQUAL_UINT8(TRATA_TYPE_SOS_CONFIRMED, act.lora_type);
        TEST_ASSERT_TRUE(st.queued_profile_tx);

        ack.seq = act.lora_seq;
        ack.acked_type = TRATA_TYPE_SOS_CONFIRMED;
        TEST_ASSERT_EQUAL_INT(TRATA_OK, trata_encode_ack(&ack, ack_bytes));
        TEST_ASSERT_TRUE(sm.on_lora_rx(&st, ack_bytes, 16, 1600, &act));
        TEST_ASSERT_TRUE(act.send_lora);
        TEST_ASSERT_EQUAL_UINT8(TRATA_TYPE_PROFILE, act.lora_type);
    }
}

void test_baro_sleep_gap_and_rollover_gating(void) {
    // 1. 31-min sleep gap with +0.75 hPa drift -> must trip drift_disabled_ and return UNKNOWN
    {
        BaroFloorEstimator baro;
        baro.reset();
        baro.set_reference(1013.25f);
        for (uint32_t s = 0; s < 10; ++s) {
            baro.push_sample(1013.25f, s * 1000UL);
        }
        TEST_ASSERT_FALSE(baro.is_drift_disabled());
        TEST_ASSERT_EQUAL_INT8(0, baro.estimated_floor());

        uint32_t t_31m = 31UL * 60UL * 1000UL;
        for (uint32_t s = 0; s < 10; ++s) {
            baro.push_sample(1014.00f, t_31m + s * 1000UL);
        }
        TEST_ASSERT_TRUE(baro.is_drift_disabled());
        TEST_ASSERT_EQUAL_INT8(TRATA_FLOOR_UNKNOWN, baro.estimated_floor());
    }

    // 2. 32-min sleep gap with -0.38 hPa drift -> must trip drift_disabled_ and return UNKNOWN
    {
        BaroFloorEstimator baro;
        baro.reset();
        baro.set_reference(1013.25f);
        for (uint32_t s = 0; s < 10; ++s) {
            baro.push_sample(1013.25f, s * 1000UL);
        }
        uint32_t t_32m = 32UL * 60UL * 1000UL;
        for (uint32_t s = 0; s < 10; ++s) {
            baro.push_sample(1012.87f, t_32m + s * 1000UL);
        }
        TEST_ASSERT_TRUE(baro.is_drift_disabled());
        TEST_ASSERT_EQUAL_INT8(TRATA_FLOOR_UNKNOWN, baro.estimated_floor());
    }

    // 3. 31-min sleep gap with <= 0.37 hPa drift -> must NOT trip
    {
        BaroFloorEstimator baro;
        baro.reset();
        baro.set_reference(1013.25f);
        for (uint32_t s = 0; s < 10; ++s) {
            baro.push_sample(1013.25f, s * 1000UL);
        }
        uint32_t t_31m = 31UL * 60UL * 1000UL;
        for (uint32_t s = 0; s < 10; ++s) {
            baro.push_sample(1013.62f, t_31m + s * 1000UL);
        }
        TEST_ASSERT_FALSE(baro.is_drift_disabled());
        TEST_ASSERT_EQUAL_INT8(-1, baro.estimated_floor());
    }

    // 4. Genuine floor change within < 30 min (floor 0 -> floor 3 in 10 s), then steady across 32-min gap -> NOT disabled
    {
        BaroFloorEstimator baro;
        baro.reset();
        baro.set_reference(1013.25f);
        baro.push_sample(1013.25f, 0UL);
        for (uint32_t s = 0; s < 10; ++s) {
            baro.push_sample(1012.14f, 10000UL + s * 1000UL);
        }
        TEST_ASSERT_FALSE(baro.is_drift_disabled());
        TEST_ASSERT_EQUAL_INT8(3, baro.estimated_floor());

        uint32_t t_32m = 32UL * 60UL * 1000UL;
        for (uint32_t s = 0; s < 10; ++s) {
            baro.push_sample(1012.14f, t_32m + s * 1000UL);
        }
        TEST_ASSERT_FALSE(baro.is_drift_disabled());
        TEST_ASSERT_EQUAL_INT8(3, baro.estimated_floor());
    }

    // 5. uint32_t rollover safety: preserves latched drift_disabled_ and handles clean timestamp wrap
    {
        BaroFloorEstimator baro;
        baro.reset();
        baro.set_reference(1013.25f);
        for (uint32_t s = 0; s < 10; ++s) {
            baro.push_sample(1012.51f, 0xFFFFFC00UL + s * 100UL);
        }
        for (uint32_t s = 0; s < 10; ++s) {
            baro.push_sample(1012.51f, 1000UL + s * 1000UL);
        }
        TEST_ASSERT_FALSE(baro.is_drift_disabled());
        TEST_ASSERT_EQUAL_INT8(2, baro.estimated_floor());

        // Once latched, rollover does NOT clear drift_disabled_
        for (uint32_t s = 0; s < 10; ++s) {
            baro.push_sample(1013.30f, 32UL * 60UL * 1000UL + s * 1000UL);
        }
        TEST_ASSERT_TRUE(baro.is_drift_disabled());
        baro.push_sample(1013.30f, 500UL);
        TEST_ASSERT_TRUE(baro.is_drift_disabled());
        TEST_ASSERT_EQUAL_INT8(TRATA_FLOOR_UNKNOWN, baro.estimated_floor());
    }
}

void test_base_protocol_null_rx_safety(void) {
    BaseProtocol base;
    base.reset();

    char rx_line[160] = {};
    BaseRxDecision dec = {};
    dec.should_ack = true;

    base.handle_rx(nullptr, 16, -80, 4.5f, 123, rx_line, sizeof(rx_line), &dec);
    TEST_ASSERT_FALSE(dec.should_ack);
    TEST_ASSERT_EQUAL_STRING("RX  rssi=-80 snr=4.5 t=123", rx_line);

    // Null output buffer / decision pointer also safe
    TEST_ASSERT_EQUAL_INT(0, BaseProtocol::format_rx(nullptr, 16, -80, 4.5f, 123, nullptr, 0));
    base.handle_rx(nullptr, 16, -80, 4.5f, 123, nullptr, 0, nullptr);
}

void test_case_sm_net_mode_cache_and_fallback(void) {
    // Subtest A: CONTROL 0x05 validation + NET_MODE=1 caches SOS/PROFILE/fix without LoRa TX,
    // then LONG_PRESS clears NET_MODE=0 and beacons the cached SOS body + sends cached PROFILE.
    {
        CaseRtcState st;
        CaseSm sm;
        int32_t jit = 0;
        sm.init_cold(&st, 0x4A2F, false, 0, 0, fixed_jitter, &jit);
        CaseStepActions act;
        sm.on_ble_connect(&st, true, 100, &act);

        // Invalid NET_MODE control payloads rejected
        uint8_t bad_short[1] = {static_cast<uint8_t>(ControlOpcode::NET_MODE)};
        TEST_ASSERT_FALSE(sm.on_ble_control_write(&st, bad_short, 1, 110, &act));
        uint8_t bad_arg[2] = {static_cast<uint8_t>(ControlOpcode::NET_MODE), 2};
        TEST_ASSERT_FALSE(sm.on_ble_control_write(&st, bad_arg, 2, 120, &act));

        // Enable NET_MODE=1
        uint8_t net_on[2] = {static_cast<uint8_t>(ControlOpcode::NET_MODE), 1};
        TEST_ASSERT_TRUE(sm.on_ble_control_write(&st, net_on, 2, 200, &act));
        TEST_ASSERT_TRUE(st.net_mode);

        // Write SOS in NET_MODE=1 -> cached only, NO LoRa TX
        uint8_t sos[16];
        make_phone_sos(sos);
        TEST_ASSERT_TRUE(sm.on_ble_tx_write(&st, sos, 16, 1000, &act));
        TEST_ASSERT_FALSE(act.send_lora);
        TEST_ASSERT_FALSE(st.tx_active);
        TEST_ASSERT_TRUE(st.disaster_armed);
        TEST_ASSERT_TRUE(st.has_sos);
        TEST_ASSERT_TRUE(st.has_fix);
        TEST_ASSERT_TRUE(act.nvs_save_dirty);

        // Write PROFILE in NET_MODE=1 -> cached only, NO LoRa TX
        trata_profile_t prof = {};
        prof.blood_group = 7;
        prof.age_band = 3;
        prof.med_flags = TRATA_MED_DIABETIC | TRATA_MED_INSULIN_DEPENDENT;
        uint8_t prof_bytes[16];
        TEST_ASSERT_EQUAL_INT(TRATA_OK, trata_encode_profile(&prof, prof_bytes));
        TEST_ASSERT_TRUE(sm.on_ble_tx_write(&st, prof_bytes, 16, 1100, &act));
        TEST_ASSERT_FALSE(act.send_lora);
        TEST_ASSERT_FALSE(st.tx_active);
        TEST_ASSERT_TRUE(st.has_profile);
        TEST_ASSERT_TRUE(act.nvs_save_dirty);

        // LONG_PRESS clears NET_MODE=0 and immediately beacons the cached SOS body
        sm.on_button_event(&st, ButtonEvent::LONG_PRESS, 18000, &act);
        TEST_ASSERT_FALSE(st.net_mode);
        TEST_ASSERT_TRUE(st.forced_dead);
        TEST_ASSERT_TRUE(act.send_lora);
        TEST_ASSERT_EQUAL_UINT8(TRATA_TYPE_BEACON, act.lora_type);

        trata_packet_t pkt;
        TEST_ASSERT_EQUAL_INT(TRATA_OK, trata_decode(act.lora_bytes, 16, &pkt));
        TEST_ASSERT_EQUAL_INT32(129716000, pkt.u.victim.lat_e7);
        TEST_ASSERT_EQUAL_INT32(775946000, pkt.u.victim.lon_e7);
        TEST_ASSERT_EQUAL_UINT8(TRATA_CRISIS_BUILDING_COLLAPSE, pkt.u.victim.crisis);
        TEST_ASSERT_EQUAL_UINT8(TRATA_URGENCY_CRITICAL, pkt.u.victim.urgency);
        TEST_ASSERT_EQUAL_UINT8(3, pkt.u.victim.headcount);
        TEST_ASSERT_EQUAL_UINT8(1, pkt.u.victim.injured);
        TEST_ASSERT_EQUAL_INT8(3, pkt.u.victim.floor);
        TEST_ASSERT_TRUE(pkt.u.victim.med_insulin);
        TEST_ASSERT_FALSE(pkt.u.victim.phone_alive);

        // After first beacon RX timeout, cached PROFILE is also transmitted
        sm.on_rx_window_timeout(&st, 18600, &act);
        TEST_ASSERT_TRUE(act.send_lora);
        TEST_ASSERT_EQUAL_UINT8(TRATA_TYPE_PROFILE, act.lora_type);
    }

    // Subtest B: NET_MODE=0 restores normal LoRa relay
    {
        CaseRtcState st;
        CaseSm sm;
        int32_t jit = 0;
        sm.init_cold(&st, 0x4A2F, false, 0, 0, fixed_jitter, &jit);
        CaseStepActions act;
        sm.on_ble_connect(&st, true, 100, &act);

        uint8_t net_on[2] = {static_cast<uint8_t>(ControlOpcode::NET_MODE), 1};
        TEST_ASSERT_TRUE(sm.on_ble_control_write(&st, net_on, 2, 200, &act));

        uint8_t sos[16];
        make_phone_sos(sos);
        TEST_ASSERT_TRUE(sm.on_ble_tx_write(&st, sos, 16, 1000, &act));
        TEST_ASSERT_FALSE(act.send_lora);

        uint8_t net_off[2] = {static_cast<uint8_t>(ControlOpcode::NET_MODE), 0};
        TEST_ASSERT_TRUE(sm.on_ble_control_write(&st, net_off, 2, 1500, &act));
        TEST_ASSERT_FALSE(st.net_mode);

        uint8_t sos_conf[16];
        memcpy(sos_conf, sos, 16);
        sos_conf[0] = (1u << 4) | TRATA_TYPE_SOS_CONFIRMED;
        sos_conf[15] = trata_crc8(sos_conf, 15);
        TEST_ASSERT_TRUE(sm.on_ble_tx_write(&st, sos_conf, 16, 2000, &act));
        TEST_ASSERT_TRUE(act.send_lora);
        TEST_ASSERT_EQUAL_UINT8(TRATA_TYPE_SOS_CONFIRMED, act.lora_type);
    }

    // Subtest C: Lost heartbeat clears NET_MODE back to 0 and beacons cached SOS body
    {
        CaseRtcState st;
        CaseSm sm;
        int32_t jit = 0;
        sm.init_cold(&st, 0x4A2F, false, 0, 0, fixed_jitter, &jit);
        CaseStepActions act;
        sm.on_ble_connect(&st, true, 100, &act);

        uint8_t net_on[2] = {static_cast<uint8_t>(ControlOpcode::NET_MODE), 1};
        TEST_ASSERT_TRUE(sm.on_ble_control_write(&st, net_on, 2, 200, &act));

        uint8_t sos[16];
        make_phone_sos(sos);
        TEST_ASSERT_TRUE(sm.on_ble_tx_write(&st, sos, 16, 1000, &act));
        TEST_ASSERT_FALSE(act.send_lora);
        TEST_ASSERT_TRUE(st.net_mode);

        sm.tick(&st, 30999, &act);
        TEST_ASSERT_TRUE(st.net_mode);
        TEST_ASSERT_FALSE(act.send_lora);

        sm.tick(&st, 31000, &act);
        TEST_ASSERT_FALSE(st.net_mode);
        TEST_ASSERT_FALSE(st.phone_alive);
        TEST_ASSERT_EQUAL_INT(static_cast<int>(CaseMode::BEACON), static_cast<int>(st.mode));
        TEST_ASSERT_TRUE(act.send_lora);
        TEST_ASSERT_EQUAL_UINT8(TRATA_TYPE_BEACON, act.lora_type);

        trata_packet_t pkt;
        TEST_ASSERT_EQUAL_INT(TRATA_OK, trata_decode(act.lora_bytes, 16, &pkt));
        TEST_ASSERT_EQUAL_UINT8(TRATA_CRISIS_BUILDING_COLLAPSE, pkt.u.victim.crisis);
        TEST_ASSERT_FALSE(pkt.u.victim.phone_alive);
    }
}

void test_tap_detector_valid_3tap_and_false_alarm_rejection(void) {
    TapDetector td;
    td.reset();

    // 1. Walking vibration & accidental drop (>80 ms sustained spike) must NOT trigger
    uint32_t t = 0;
    for (int i = 0; i < 30; ++i, t += 20) {
        TEST_ASSERT_FALSE(td.process_sample(400.0f * sinf(i * 0.5f), 0.0f, 1000.0f, t));
    }
    for (int i = 0; i < 10; ++i, t += 10) {
        TEST_ASSERT_FALSE(td.process_sample(1600.0f, 500.0f, 2200.0f, t));
    }
    for (int i = 0; i < 15; ++i, t += 10) {
        TEST_ASSERT_FALSE(td.process_sample(0.0f, 0.0f, 1000.0f, t));
    }
    TEST_ASSERT_EQUAL_UINT32(0, td.trigger_count());
    TEST_ASSERT_GREATER_OR_EQUAL_UINT32(1, td.rejected_spike_count());

    // 2. Valid 3 taps within 1.5 s (20 ms spikes, 300 ms apart) -> triggers on 3rd tap
    bool triggered = false;
    const uint32_t starts[3] = {t + 50, t + 350, t + 650};
    for (int k = 0; k < 3; ++k) {
        while (t < starts[k]) {
            td.process_sample(0.0f, 0.0f, 1000.0f, t);
            t += 5;
        }
        for (int s = 0; s < 4; ++s, t += 5) {
            td.process_sample(1400.0f, 200.0f, 2100.0f, t);
        }
        for (int s = 0; s < 4; ++s, t += 5) {
            if (td.process_sample(0.0f, 0.0f, 1000.0f, t)) {
                triggered = true;
            }
        }
    }
    TEST_ASSERT_TRUE(triggered);
    TEST_ASSERT_EQUAL_UINT32(1, td.trigger_count());
}

void test_nmea_parser_gga_rmc_and_checksum(void) {
    NmeaParser p;
    p.reset();
    // Invalid checksum rejected
    TEST_ASSERT_FALSE(p.feed_line("$GPGGA,085000.00,1258.5000,N,07735.8000,E,1,08,1.0,920.0,M,0.0,M,,*FF"));
    TEST_ASSERT_FALSE(p.last_fix().valid);

    // Valid GGA
    TEST_ASSERT_TRUE(p.feed_line("$GPGGA,085000.00,1258.5000,N,07735.8000,E,1,08,1.0,920.0,M,0.0,M,,*56"));
    TEST_ASSERT_TRUE(p.last_fix().valid);
    TEST_ASSERT_INT32_WITHIN(5, 129750000, p.last_fix().lat_e7);
    TEST_ASSERT_INT32_WITHIN(5, 775966667, p.last_fix().lon_e7);
    TEST_ASSERT_EQUAL_UINT8(8, p.last_fix().satellites);
}

void test_case_packet_85_byte_limit_and_ack(void) {
    CaseAlertPacket pkt = {};
    pkt.type = CasePktType::SOS_ALERT;
    pkt.ble_assisted = true;
    pkt.gps_live = true;
    pkt.has_fix = true;
    pkt.urgency = CaseUrgency::CRITICAL;
    pkt.intent = CaseIntent::STALKING;
    pkt.device_id = 0x4A2F;
    pkt.seq = 7;
    pkt.lat_e7 = 129716000;
    pkt.lon_e7 = 775946000;
    pkt.battery_pct = 84;
    // Deliberately long text > 68 bytes to verify strict <= 85 byte cap
    snprintf(pkt.text, sizeof(pkt.text), "%s",
             "STALKING FOLLOWING NEAR MG ROAD METRO WHITE CAR KA01AB1234 URGENT");
    pkt.text_len = static_cast<uint8_t>(strlen(pkt.text));

    uint8_t wire[kMaxCaseLoraPacketBytes];
    size_t len = encode_case_alert(pkt, wire, sizeof(wire));
    TEST_ASSERT_GREATER_THAN_UINT32(17, len);
    TEST_ASSERT_LESS_OR_EQUAL_UINT32(kMaxCaseLoraPacketBytes, len);

    CaseAlertPacket dec = {};
    TEST_ASSERT_TRUE(decode_case_alert(wire, len, &dec));
    TEST_ASSERT_EQUAL_UINT16(0x4A2F, dec.device_id);
    TEST_ASSERT_EQUAL_UINT8(7, dec.seq);
    TEST_ASSERT_EQUAL_INT32(129716000, dec.lat_e7);
    TEST_ASSERT_TRUE(dec.ble_assisted);

    // Corrupt CRC -> rejected
    wire[len - 1] ^= 0x01;
    TEST_ASSERT_FALSE(decode_case_alert(wire, len, &dec));

    // 8-byte ACK round-trip
    CaseAckPacket ack = {false, 1, 0x4A2F, 7, 2};
    uint8_t ack_wire[8];
    TEST_ASSERT_EQUAL_UINT32(8, encode_case_ack(ack, ack_wire, sizeof(ack_wire)));
    CaseAckPacket ack_dec = {};
    TEST_ASSERT_TRUE(decode_case_ack(ack_wire, 8, &ack_dec));
    TEST_ASSERT_EQUAL_UINT16(0x4A2F, ack_dec.device_id);
    TEST_ASSERT_EQUAL_UINT8(2, ack_dec.channel_idx);
}

void test_edge_audio_ai_and_adpcm(void) {
    EdgeAudioAi ai;
    ai.reset();
    int16_t frame[EdgeAudioAi::kFrameSamples];
    for (int f = 0; f < 100; ++f) {
        bool burst = (f % 16) < 8;
        for (size_t i = 0; i < EdgeAudioAi::kFrameSamples; ++i) {
            float noise = 80.0f * sinf(static_cast<float>(i) * 0.05f);
            float voice = burst ? 10000.0f * sinf(static_cast<float>(i) * 0.45f) : 0.0f;
            frame[i] = static_cast<int16_t>(noise + voice);
        }
        ai.process_frame(frame, EdgeAudioAi::kFrameSamples);
    }
    TEST_ASSERT_GREATER_THAN_UINT32(10, ai.speech_frames());

    char summary[kMaxCaseSummaryBytes + 1];
    CaseIntent intent;
    CaseUrgency urgency;
    ai.finalize_summary(summary, sizeof(summary), &intent, &urgency);
    TEST_ASSERT_LESS_OR_EQUAL_UINT32(kMaxCaseSummaryBytes, strlen(summary));

    ImaAdpcmState adpcm;
    adpcm.reset();
    uint8_t out[EdgeAudioAi::kFrameSamples / 2];
    TEST_ASSERT_EQUAL_UINT32(EdgeAudioAi::kFrameSamples / 2,
                             adpcm.encode(frame, EdgeAudioAi::kFrameSamples, out, sizeof(out)));
}

void test_lora_hopper_in865_hopping_and_ack(void) {
    LoraHopper hopper;
    LoraHopperState st;
    hopper.init(&st, 0x4A2F);

    HopperStepOut c1 = hopper.on_triple_tap(&st, 1000);
    TEST_ASSERT_EQUAL_INT(static_cast<int>(BuzzerCue::DOUBLE_BEEP), static_cast<int>(c1.buzzer));

    HopperStepOut c2 = hopper.on_capture_complete(&st, 11000);
    TEST_ASSERT_EQUAL_INT(static_cast<int>(BuzzerCue::SINGLE_LONG_BEEP), static_cast<int>(c2.buzzer));

    HopperStepOut tx1 = hopper.start_sos_tx(&st, 72, 11050);
    TEST_ASSERT_TRUE(tx1.start_lora_tx);
    TEST_ASSERT_EQUAL_UINT8(0, tx1.channel_idx);
    TEST_ASSERT_EQUAL_UINT8(kCaseLoraSfPrimary, tx1.sf);
    hopper.on_tx_done(&st, 72, 11050);

    // Timeout -> hop to CH1
    uint64_t t_to = st.rx_deadline_ms + 1;
    hopper.tick(&st, 72, t_to);
    HopperStepOut tx2 = hopper.tick(&st, 72, st.next_tx_ms + 1);
    TEST_ASSERT_TRUE(tx2.start_lora_tx);
    TEST_ASSERT_EQUAL_UINT8(1, tx2.channel_idx);

    CaseAckPacket ack = {false, 1, 0x4A2F, 1, 1};
    HopperStepOut ack_out = hopper.on_ack_received(&st, ack, st.next_tx_ms + 50);
    TEST_ASSERT_EQUAL_INT(static_cast<int>(BuzzerCue::TRIPLE_BEEP), static_cast<int>(ack_out.buzzer));
    TEST_ASSERT_TRUE(ack_out.enter_beacon_sleep);
}

int main(void) {
    UNITY_BEGIN();
    RUN_TEST(test_base_hello_and_txok);
    RUN_TEST(test_base_rx_auto_ack_and_sticky_rescue);
    RUN_TEST(test_base_rx_invalid_packets_logged_not_acked);
    RUN_TEST(test_base_serial_commands_and_32_table_eviction);
    RUN_TEST(test_seq_store_wear_leveling_and_boot_skip);
    RUN_TEST(test_led_patterns);
    RUN_TEST(test_button_fsm_gestures);
    RUN_TEST(test_case_sm_ble_validation_and_setup_profile);
    RUN_TEST(test_case_sm_sos_retries_and_exhaustion);
    RUN_TEST(test_case_sm_forced_dead_beacon_tiers_and_profile);
    RUN_TEST(test_case_sm_forced_dead_exit_restores_led_and_stand_down_resets_buzzer);
    RUN_TEST(test_case_sm_stand_down_and_very_long_press_reset_beacon_and_profile_state);
    RUN_TEST(test_case_sm_heartbeat_timeout);
    RUN_TEST(test_spec_section_3_timing_and_tier_aging);
    RUN_TEST(test_knock_detector_3_knocks_in_hall_noise);
    RUN_TEST(test_knock_detector_rejects_speech_and_bad_gaps);
    RUN_TEST(test_knock_detector_boundary_gaps_refractory_and_recovery);
    RUN_TEST(test_knock_detector_straddling_50ms_decay_window);
    RUN_TEST(test_baro_floor_estimator);
    RUN_TEST(test_baro_30min_drift_gating_and_case_fallback);
    RUN_TEST(test_packet_c_wire_vectors_and_normalization);
    RUN_TEST(test_case_sm_queued_profile_survives_sos_confirmed_and_exhaustion);
    RUN_TEST(test_baro_sleep_gap_and_rollover_gating);
    RUN_TEST(test_base_protocol_null_rx_safety);
    RUN_TEST(test_case_sm_net_mode_cache_and_fallback);
    RUN_TEST(test_tap_detector_valid_3tap_and_false_alarm_rejection);
    RUN_TEST(test_nmea_parser_gga_rmc_and_checksum);
    RUN_TEST(test_case_packet_85_byte_limit_and_ack);
    RUN_TEST(test_edge_audio_ai_and_adpcm);
    RUN_TEST(test_lora_hopper_in865_hopping_and_ack);
    return UNITY_END();
}
