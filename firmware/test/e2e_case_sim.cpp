#include <math.h>
#include <stdio.h>
#include <string.h>

#include "case_packet.h"
#include "edge_audio_ai.h"
#include "lora_hopper.h"
#include "nmea_parser.h"
#include "tap_detector.h"
#include "trata_config.h"

using namespace trata;

static const char *cue_name(BuzzerCue c) {
    switch (c) {
        case BuzzerCue::DOUBLE_BEEP: return "DOUBLE_BEEP";
        case BuzzerCue::SINGLE_LONG_BEEP: return "SINGLE_LONG_BEEP";
        case BuzzerCue::TRIPLE_BEEP: return "TRIPLE_BEEP";
        default: return "NONE";
    }
}

static void print_hex(const uint8_t *buf, size_t len) {
    for (size_t i = 0; i < len; ++i) {
        printf("%02X", buf[i]);
    }
}

static void run_scenario(bool ble_phone_alive, bool gps_outdoor) {
    TapDetector tap;
    NmeaParser nmea;
    EdgeAudioAi ai;
    LoraHopper hopper;
    LoraHopperState st;

    tap.reset();
    nmea.reset();
    ai.reset();
    hopper.init(&st, ble_phone_alive ? 0x4A2F : 0x7B19);

    // Cached indoor fallback GPS
    bool has_cached = true;
    int32_t cached_lat = 129716000; // 12.9716000 N
    int32_t cached_lon = 775946000; // 77.5946000 E

    fprintf(stderr, "\n=== SCENARIO: %s | %s ===\n",
            ble_phone_alive ? "Phone-Assisted BLE" : "Standalone Off-Grid Edge AI",
            gps_outdoor ? "Outdoor Live GPS" : "Indoor Cached GPS Fallback");

    // 1. Simulate walking vibrations (rejected) + accidental drop (rejected)
    uint32_t t = 0;
    bool triggered = false;
    for (int i = 0; i < 40; ++i, t += 20) {
        float walk = 420.0f * sinf(static_cast<float>(i) * 0.5f);
        triggered |= tap.process_sample(walk, 0.0f, 1000.0f + walk * 0.3f, t);
    }
    // Accidental drop (>80 ms sustained high-g)
    for (int i = 0; i < 10; ++i, t += 10) {
        triggered |= tap.process_sample(1600.0f, 800.0f, 2200.0f, t);
    }
    for (int i = 0; i < 20; ++i, t += 10) {
        triggered |= tap.process_sample(0.0f, 0.0f, 1000.0f, t);
    }
    fprintf(stderr, "[1] False-alarm filter: triggered=%s (rejected_spikes=%u)\n",
            triggered ? "YES" : "NO", tap.rejected_spike_count());

    // 2. Simulate 3 valid physical taps within 1.5 s (gaps ~320 ms, spike ~20 ms)
    const uint32_t tap_starts[3] = {t + 50, t + 370, t + 690};
    for (int k = 0; k < 3; ++k) {
        while (t < tap_starts[k]) {
            tap.process_sample(0.0f, 0.0f, 1000.0f, t);
            t += 5;
        }
        for (int s = 0; s < 4; ++s, t += 5) { // 20 ms tap spike
            tap.process_sample(1400.0f, 300.0f, 2100.0f, t);
        }
        for (int s = 0; s < 4; ++s, t += 5) { // settle
            if (tap.process_sample(0.0f, 0.0f, 1000.0f, t)) {
                triggered = true;
            }
        }
    }
    fprintf(stderr, "[2] 3-Tap confirmed: triggered=%s\n", triggered ? "YES" : "NO");

    HopperStepOut cue = hopper.on_triple_tap(&st, t);
    fprintf(stderr, "[3] Buzzer: %s -> 10s capture started (MEMS Mic + GPS)\n", cue_name(cue.buzzer));

    // 3. Simulate 10 seconds of 16 kHz audio (500 x 20ms frames) + GPS NMEA
    bool live_fix = false;
    if (gps_outdoor) {
        live_fix = nmea.feed_line("$GPGGA,085000.00,1258.5000,N,07735.8000,E,1,08,1.0,920.0,M,0.0,M,,*56");
    }
    int16_t frame[EdgeAudioAi::kFrameSamples];
    for (int f = 0; f < 500; ++f) {
        bool speech_burst = ((f / 12) % 2 == 0) && (f > 20 && f < 460);
        for (size_t i = 0; i < EdgeAudioAi::kFrameSamples; ++i) {
            float noise = 90.0f * sinf(static_cast<float>(i) * 0.07f);
            float voice = speech_burst ? (11000.0f * sinf(static_cast<float>(i) * 0.45f)) : 0.0f;
            frame[i] = static_cast<int16_t>(noise + voice);
        }
        ai.process_frame(frame, EdgeAudioAi::kFrameSamples);
    }
    t += 10000;
    cue = hopper.on_capture_complete(&st, t);
    fprintf(stderr, "[4] Buzzer: %s -> 10s capture stopped (speech_frames=%u)\n",
            cue_name(cue.buzzer), ai.speech_frames());

    // 4. AI Audio-to-Text Compression (<=85 bytes)
    CaseAlertPacket pkt = {};
    pkt.type = CasePktType::SOS_ALERT;
    pkt.device_id = st.device_id;
    pkt.seq = st.seq;
    pkt.has_fix = live_fix || has_cached;
    pkt.gps_live = live_fix;
    pkt.lat_e7 = live_fix ? nmea.last_fix().lat_e7 : cached_lat;
    pkt.lon_e7 = live_fix ? nmea.last_fix().lon_e7 : cached_lon;
    pkt.battery_pct = ble_phone_alive ? 84 : 61;

    if (ble_phone_alive) {
        pkt.ble_assisted = true;
        const char *phone_transcript =
            "Please help me someone is stalking and following me near MG Road metro in a white car KA01AB1234";
        EdgeAudioAi::compress_transcript(phone_transcript, pkt.text, sizeof(pkt.text), &pkt.intent, &pkt.urgency);
    } else {
        pkt.ble_assisted = false;
        ai.finalize_summary(pkt.text, sizeof(pkt.text), &pkt.intent, &pkt.urgency);
    }
    pkt.text_len = static_cast<uint8_t>(strlen(pkt.text));

    uint8_t wire[kMaxCaseLoraPacketBytes];
    size_t wire_len = encode_case_alert(pkt, wire, sizeof(wire));
    fprintf(stderr, "[5] Encoded LoRa packet: %zu bytes (<=85B limit) | text=\"%s\"\n",
            wire_len, pkt.text);

    // 5. LoRa IN865 Transmission + Frequency Hopping + ACK
    HopperStepOut tx = hopper.start_sos_tx(&st, wire_len, t);
    fprintf(stderr, "[6] LoRa TX #1 on CH%u (%.4f MHz, SF%u) -> no ACK, hopping...\n",
            tx.channel_idx, tx.freq_mhz, tx.sf);
    hopper.on_tx_done(&st, wire_len, t);

    // Simulate timeout -> hop -> retry on next channel
    t = st.rx_deadline_ms + 1;
    hopper.tick(&st, wire_len, t);
    t = st.next_tx_ms + 1;
    tx = hopper.tick(&st, wire_len, t);
    fprintf(stderr, "[7] LoRa TX #2 on CH%u (%.4f MHz, SF%u) -> Gateway RX!\n",
            tx.channel_idx, tx.freq_mhz, tx.sf);

    // Emit RX_CASE line on stdout for gateway/trata_gateway.py
    printf("RX_CASE ");
    print_hex(wire, wire_len);
    printf(" rssi=-78 snr=6.5 ch=%u freq=%.4f\n", tx.channel_idx, tx.freq_mhz);

    // Gateway sends ACK -> Case plays TRIPLE_BEEP
    CaseAckPacket ack = {false, 1, st.device_id, st.seq, tx.channel_idx};
    HopperStepOut ack_out = hopper.on_ack_received(&st, ack, t + 50);
    fprintf(stderr, "[8] ACK received -> Buzzer: %s -> Entering low-power GPS beacon loop\n",
            cue_name(ack_out.buzzer));
}

int main() {
    run_scenario(true, true);
    run_scenario(false, false);
    return 0;
}
