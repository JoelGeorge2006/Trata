#include <Arduino.h>
#include <NimBLEDevice.h>
#include <Preferences.h>
#include <RadioLib.h>
#include <SPI.h>
#include <Wire.h>
#include <driver/adc.h>
#include <driver/i2s.h>
#include <esp_bt.h>
#include <esp_mac.h>
#include <esp_sleep.h>
#include <esp_wifi.h>
#include <math.h>
#include <sys/time.h>

#include "../common/trata_radio.h"

#include "case_packet.h"
#include "edge_audio_ai.h"
#include "lora_hopper.h"
#include "nmea_parser.h"
#include "tap_detector.h"
#include "trata_config.h"

using namespace trata;

// --- RTC state persisted across deep sleep (<20 uA) ---
RTC_DATA_ATTR static LoraHopperState g_hopper_state;
RTC_DATA_ATTR static bool g_rtc_initialized = false;
RTC_DATA_ATTR static bool g_has_cached_gps = false;
RTC_DATA_ATTR static int32_t g_cached_lat_e7 = 0x7FFFFFFF;
RTC_DATA_ATTR static int32_t g_cached_lon_e7 = 0x7FFFFFFF;
RTC_DATA_ATTR static uint64_t g_boot_rtc_us = 0;

// --- Radio (VSPI + SX1278 on IN865 865-868 MHz) ---
static SPIClass g_lora_spi(VSPI);
static Module g_lora_mod(kPinLoraNss, kPinLoraDio0, kPinLoraRst, RADIOLIB_NC, g_lora_spi);
static SX1278 g_radio(&g_lora_mod);
static volatile bool g_dio0_flag = false;

// --- Core engines ---
static TapDetector g_tap;
static NmeaParser g_nmea;
static EdgeAudioAi g_edge_ai;
static ImaAdpcmState g_adpcm;
static LoraHopper g_hopper;
static Preferences g_nvs;
static HardwareSerial g_gps_serial(2);

// --- BLE state (Phone-Assisted Mode) ---
static NimBLEServer *g_ble_server = nullptr;
static NimBLECharacteristic *g_audio_tx_char = nullptr;
static NimBLECharacteristic *g_summary_rx_char = nullptr;
static volatile bool g_ble_connected = false;
static volatile bool g_ble_summary_ready = false;
static char g_ble_summary_buf[kMaxCaseSummaryBytes + 1] = {};
static CaseIntent g_ble_intent = CaseIntent::GENERAL;
static CaseUrgency g_ble_urgency = CaseUrgency::HIGH;

static void IRAM_ATTR on_dio0_isr() {
    g_dio0_flag = true;
}

static uint64_t rtc_time_us() {
    struct timeval tv;
    gettimeofday(&tv, nullptr);
    return static_cast<uint64_t>(tv.tv_sec) * 1000000ULL + static_cast<uint64_t>(tv.tv_usec);
}

static uint64_t now_ms() {
    uint64_t cur = rtc_time_us();
    return (cur >= g_boot_rtc_us) ? ((cur - g_boot_rtc_us) / 1000ULL) : 0ULL;
}

static uint16_t read_device_id() {
    uint8_t mac[6] = {};
    esp_efuse_mac_get_default(mac);
    return static_cast<uint16_t>((static_cast<uint16_t>(mac[4]) << 8) | mac[5]);
}

static uint8_t read_battery_pct() {
    uint32_t mv = analogReadMilliVolts(kPinBattAdc) * 2; // 1:1 voltage divider
    if (mv <= 3300) return 0;
    if (mv >= 4200) return 100;
    return static_cast<uint8_t>(((mv - 3300) * 100) / 900);
}

// --- Piezo Buzzer Feedback ---
static void play_buzzer(BuzzerCue cue) {
    auto beep = [](uint32_t on_ms, uint32_t off_ms, int count) {
        for (int i = 0; i < count; ++i) {
            digitalWrite(kPinBuzzer, HIGH);
            delay(on_ms);
            digitalWrite(kPinBuzzer, LOW);
            if (i + 1 < count && off_ms > 0) {
                delay(off_ms);
            }
        }
    };
    switch (cue) {
        case BuzzerCue::DOUBLE_BEEP:
            beep(100, 80, 2);
            break;
        case BuzzerCue::SINGLE_LONG_BEEP:
            beep(600, 0, 1);
            break;
        case BuzzerCue::TRIPLE_BEEP:
            beep(100, 80, 3);
            break;
        case BuzzerCue::NONE:
        default:
            break;
    }
}

// --- MPU6050 I2C Register Helpers & Ultra-Low-Power Motion Wake ---
static void mpu_write(uint8_t reg, uint8_t val) {
    Wire.beginTransmission(kI2cAddrMpu6050);
    Wire.write(reg);
    Wire.write(val);
    Wire.endTransmission();
}

static bool mpu_read_accel_mg(float *ax, float *ay, float *az) {
    Wire.beginTransmission(kI2cAddrMpu6050);
    Wire.write(0x3B); // ACCEL_XOUT_H
    if (Wire.endTransmission(false) != 0) {
        return false;
    }
    if (Wire.requestFrom(kI2cAddrMpu6050, static_cast<uint8_t>(6)) != 6) {
        return false;
    }
    int16_t rx = static_cast<int16_t>((Wire.read() << 8) | Wire.read());
    int16_t ry = static_cast<int16_t>((Wire.read() << 8) | Wire.read());
    int16_t rz = static_cast<int16_t>((Wire.read() << 8) | Wire.read());
    // Configured for +/- 8g -> 4096 LSB/g -> 1000/4096 mg per LSB
    constexpr float kScale = 1000.0f / 4096.0f;
    *ax = static_cast<float>(rx) * kScale;
    *ay = static_cast<float>(ry) * kScale;
    *az = static_cast<float>(rz) * kScale;
    return true;
}

static void mpu_init_active_tap() {
    mpu_write(0x6B, 0x00); // PWR_MGMT_1: wake up, internal 8 MHz osc
    delay(10);
    mpu_write(0x6C, 0x07); // PWR_MGMT_2: disable gyro X/Y/Z to save power
    mpu_write(0x1C, 0x10); // ACCEL_CONFIG: +/- 8g
    mpu_write(0x1A, 0x01); // CONFIG: 184 Hz DLPF
    mpu_write(0x19, 0x04); // SMPLRT_DIV: 200 Hz
    mpu_write(0x38, 0x00); // INT_ENABLE: disable interrupts during polling
}

static void mpu_enter_ulp_motion_wake() {
    // Configure MPU6050 Low-Power Accel-Only Cycle Mode (~20 Hz, <10 uA) + Motion Interrupt
    mpu_write(0x6B, 0x00);
    mpu_write(0x6C, 0x07); // Disable gyro
    mpu_write(0x1C, 0x10); // +/- 8g
    mpu_write(0x1F, 24);   // MOT_THR: ~768 mg threshold
    mpu_write(0x20, 1);    // MOT_DUR: 1 ms
    mpu_write(0x37, 0x20); // INT_PIN_CFG: active HIGH, latch until cleared
    mpu_write(0x38, 0x40); // INT_ENABLE: MOT_EN
    mpu_write(0x6C, 0xC7); // LP_WAKE_CTRL = 20 Hz + gyro standby
    mpu_write(0x6B, 0x28); // CYCLE = 1, TEMP_DIS = 1
}

// --- BLE GATT Callbacks ---
class CaseBleServerCb : public NimBLEServerCallbacks {
    void onConnect(NimBLEServer *) override { g_ble_connected = true; }
    void onDisconnect(NimBLEServer *srv) override {
        g_ble_connected = false;
        srv->startAdvertising();
    }
};

class SummaryRxCb : public NimBLECharacteristicCallbacks {
    void onWrite(NimBLECharacteristic *chr) override {
        std::string val = chr->getValue();
        if (val.empty()) return;
        EdgeAudioAi::compress_transcript(val.c_str(),
                                         g_ble_summary_buf,
                                         sizeof(g_ble_summary_buf),
                                         &g_ble_intent,
                                         &g_ble_urgency);
        g_ble_summary_ready = true;
    }
};

static void init_ble(uint16_t dev_id) {
    char name[24];
    snprintf(name, sizeof(name), "TRATA-%04X", dev_id);
    NimBLEDevice::init(name);
    NimBLEDevice::setMTU(247);
    g_ble_server = NimBLEDevice::createServer();
    g_ble_server->setCallbacks(new CaseBleServerCb());

    NimBLEService *svc = g_ble_server->createService(kBleServiceUuid);
    g_audio_tx_char = svc->createCharacteristic(kBleCharAudioTxUuid, NIMBLE_PROPERTY::NOTIFY);
    g_summary_rx_char = svc->createCharacteristic(kBleCharSummaryRxUuid, NIMBLE_PROPERTY::WRITE);
    g_summary_rx_char->setCallbacks(new SummaryRxCb());
    svc->start();

    NimBLEAdvertising *adv = NimBLEDevice::getAdvertising();
    adv->addServiceUUID(kBleServiceUuid);
    adv->start();
}

// --- I2S MEMS Microphone (INMP441) ---
static void start_i2s_mic() {
    i2s_config_t cfg = {};
    cfg.mode = static_cast<i2s_mode_t>(I2S_MODE_MASTER | I2S_MODE_RX);
    cfg.sample_rate = 16000;
    cfg.bits_per_sample = I2S_BITS_PER_SAMPLE_32BIT;
    cfg.channel_format = I2S_CHANNEL_FMT_ONLY_LEFT;
    cfg.communication_format = I2S_COMM_FORMAT_STAND_I2S;
    cfg.intr_alloc_flags = ESP_INTR_FLAG_LEVEL1;
    cfg.dma_buf_count = 4;
    cfg.dma_buf_len = EdgeAudioAi::kFrameSamples;

    i2s_pin_config_t pins = {};
    pins.bck_io_num = kPinI2sSck;
    pins.ws_io_num = kPinI2sWs;
    pins.data_out_num = I2S_PIN_NO_CHANGE;
    pins.data_in_num = kPinI2sSd;

    i2s_driver_install(I2S_NUM_0, &cfg, 0, nullptr);
    i2s_set_pin(I2S_NUM_0, &pins);
    i2s_zero_dma_buffer(I2S_NUM_0);
}

static void stop_i2s_mic() {
    i2s_driver_uninstall(I2S_NUM_0);
}

// --- Deep Sleep (<20 uA) ---
static void enter_deep_sleep(uint64_t timer_us) {
    g_radio.sleep();
    digitalWrite(kPinPeriphPwr, LOW);
    digitalWrite(kPinLedYellow, LOW);
    digitalWrite(kPinLedGreen, LOW);
    digitalWrite(kPinLedRed, LOW);
    digitalWrite(kPinBuzzer, LOW);

    if (g_ble_server) {
        NimBLEDevice::deinit(true);
    }
    esp_wifi_stop();
    esp_bt_controller_disable();
    adc_power_release();

    mpu_enter_ulp_motion_wake();
    esp_sleep_enable_ext0_wakeup(static_cast<gpio_num_t>(kPinImuInt), 1);
    if (timer_us > 0) {
        esp_sleep_enable_timer_wakeup(timer_us);
    }
    esp_deep_sleep_start();
}

// --- 10-Second Voice + GPS Capture + AI Compression ---
static void run_capture_and_alert() {
    HopperStepOut cue = g_hopper.on_triple_tap(&g_hopper_state, now_ms());
    play_buzzer(cue.buzzer); // DOUBLE_BEEP immediately
    digitalWrite(kPinLedYellow, HIGH);

    // Power on MEMS mic + GPS module simultaneously
    digitalWrite(kPinPeriphPwr, HIGH);
    delay(20);
    start_i2s_mic();
    g_gps_serial.begin(9600, SERIAL_8N1, kPinGpsRx, kPinGpsTx);
    g_nmea.reset();
    g_edge_ai.reset();
    g_adpcm.reset();
    g_ble_summary_ready = false;

    int32_t raw32[EdgeAudioAi::kFrameSamples];
    int16_t pcm16[EdgeAudioAi::kFrameSamples];
    uint8_t adpcm_buf[EdgeAudioAi::kFrameSamples / 2];

    uint64_t t_start = millis();
    bool got_live_gps = false;

    while ((millis() - t_start) < kVoiceCaptureDurationMs) {
        // 1. Poll GPS NMEA stream
        while (g_gps_serial.available() > 0) {
            if (g_nmea.feed_char(static_cast<char>(g_gps_serial.read()))) {
                const GpsFix &fix = g_nmea.last_fix();
                if (fix.valid) {
                    got_live_gps = true;
                    g_has_cached_gps = true;
                    g_cached_lat_e7 = fix.lat_e7;
                    g_cached_lon_e7 = fix.lon_e7;
                }
            }
        }

        // 2. Read 20 ms I2S audio frame (320 samples @ 16 kHz)
        size_t bytes_read = 0;
        if (i2s_read(I2S_NUM_0, raw32, sizeof(raw32), &bytes_read, 30) == ESP_OK && bytes_read > 0) {
            size_t samples = bytes_read / sizeof(int32_t);
            for (size_t i = 0; i < samples; ++i) {
                pcm16[i] = static_cast<int16_t>(raw32[i] >> 16);
            }
            // Feed standalone Edge AI DSP pipeline
            g_edge_ai.process_frame(pcm16, samples);

            // If Phone BLE is connected, stream 4:1 ADPCM audio in real time
            if (g_ble_connected && g_audio_tx_char) {
                size_t enc_len = g_adpcm.encode(pcm16, samples, adpcm_buf, sizeof(adpcm_buf));
                if (enc_len > 0) {
                    g_audio_tx_char->setValue(adpcm_buf, enc_len);
                    g_audio_tx_char->notify();
                }
            }
        }
    }

    stop_i2s_mic();
    g_gps_serial.end();
    digitalWrite(kPinPeriphPwr, LOW);

    // Confirm 10-second capture stopped
    cue = g_hopper.on_capture_complete(&g_hopper_state, now_ms());
    play_buzzer(cue.buzzer); // SINGLE_LONG_BEEP

    // Persist updated GPS fix to NVS if live fix acquired
    if (got_live_gps) {
        g_nvs.begin("trata", false);
        g_nvs.putBool("has_gps", true);
        g_nvs.putInt("lat_e7", g_cached_lat_e7);
        g_nvs.putInt("lon_e7", g_cached_lon_e7);
        g_nvs.end();
    }

    // Wait briefly for Phone-Assisted BLE summary if BLE is connected
    if (g_ble_connected && !g_ble_summary_ready) {
        uint64_t wait_start = millis();
        while (g_ble_connected && !g_ble_summary_ready &&
               (millis() - wait_start) < kBleSummaryWaitTimeoutMs) {
            delay(20);
        }
    }

    // Build <=85-byte LoRa Emergency Packet
    CaseAlertPacket pkt = {};
    pkt.type = CasePktType::SOS_ALERT;
    pkt.device_id = g_hopper_state.device_id;
    pkt.seq = g_hopper_state.seq;
    pkt.has_fix = g_has_cached_gps;
    pkt.gps_live = got_live_gps;
    pkt.lat_e7 = g_cached_lat_e7;
    pkt.lon_e7 = g_cached_lon_e7;
    pkt.battery_pct = read_battery_pct();

    if (g_ble_summary_ready) {
        pkt.ble_assisted = true;
        pkt.intent = g_ble_intent;
        pkt.urgency = g_ble_urgency;
        snprintf(pkt.text, sizeof(pkt.text), "%s", g_ble_summary_buf);
    } else {
        pkt.ble_assisted = false;
        g_edge_ai.finalize_summary(pkt.text, sizeof(pkt.text), &pkt.intent, &pkt.urgency);
    }
    pkt.text_len = static_cast<uint8_t>(strlen(pkt.text));

    uint8_t wire[kMaxCaseLoraPacketBytes];
    size_t wire_len = encode_case_alert(pkt, wire, sizeof(wire));

    // LoRa TX + Frequency Hopping + ACK Loop
    HopperStepOut tx_step = g_hopper.start_sos_tx(&g_hopper_state, wire_len, now_ms());
    while (g_hopper_state.state == CaseFlowState::LORA_TX_WAIT_ACK ||
           g_hopper_state.state == CaseFlowState::HOP_RETRY_WAIT) {
        if (tx_step.start_lora_tx) {
            tune_sx1278_in865(g_radio, tx_step.channel_idx, tx_step.sf);
            digitalWrite(kPinLedYellow, HIGH);
            g_radio.transmit(wire, wire_len);
            g_hopper.on_tx_done(&g_hopper_state, wire_len, now_ms());
            digitalWrite(kPinLedYellow, LOW);

            // Open RX window for Gateway / Peer-Relay ACK
            g_dio0_flag = false;
            g_radio.startReceive();
        }

        if (g_dio0_flag) {
            g_dio0_flag = false;
            uint8_t rx[32];
            size_t rlen = g_radio.getPacketLength();
            if (rlen > 0 && rlen <= sizeof(rx) && g_radio.readData(rx, rlen) == RADIOLIB_ERR_NONE) {
                CaseAckPacket ack;
                if (decode_case_ack(rx, rlen, &ack)) {
                    HopperStepOut ack_out = g_hopper.on_ack_received(&g_hopper_state, ack, now_ms());
                    if (ack_out.buzzer == BuzzerCue::TRIPLE_BEEP) {
                        digitalWrite(kPinLedGreen, HIGH);
                        play_buzzer(BuzzerCue::TRIPLE_BEEP);
                        break;
                    }
                }
            }
            g_radio.startReceive();
        }

        tx_step = g_hopper.tick(&g_hopper_state, wire_len, now_ms());
        if (tx_step.enter_beacon_sleep) {
            break;
        }
        delay(10);
    }

    // Enter low-power GPS beacon loop (wake every 30 s)
    enter_deep_sleep(30ULL * 1000000ULL);
}

static void send_gps_beacon_and_sleep() {
    digitalWrite(kPinPeriphPwr, HIGH);
    g_gps_serial.begin(9600, SERIAL_8N1, kPinGpsRx, kPinGpsTx);
    g_nmea.reset();
    bool live = false;
    uint64_t t0 = millis();
    while ((millis() - t0) < 2000) {
        while (g_gps_serial.available() > 0) {
            if (g_nmea.feed_char(static_cast<char>(g_gps_serial.read()))) {
                const GpsFix &fix = g_nmea.last_fix();
                if (fix.valid) {
                    live = true;
                    g_has_cached_gps = true;
                    g_cached_lat_e7 = fix.lat_e7;
                    g_cached_lon_e7 = fix.lon_e7;
                }
            }
        }
        delay(10);
    }
    g_gps_serial.end();
    digitalWrite(kPinPeriphPwr, LOW);

    CaseAlertPacket beacon = {};
    beacon.type = CasePktType::GPS_BEACON;
    beacon.device_id = g_hopper_state.device_id;
    beacon.seq = g_hopper_state.seq++;
    beacon.has_fix = g_has_cached_gps;
    beacon.gps_live = live;
    beacon.lat_e7 = g_cached_lat_e7;
    beacon.lon_e7 = g_cached_lon_e7;
    beacon.battery_pct = read_battery_pct();
    snprintf(beacon.text, sizeof(beacon.text), "GPS BEACON");
    beacon.text_len = static_cast<uint8_t>(strlen(beacon.text));

    uint8_t wire[kMaxCaseLoraPacketBytes];
    size_t len = encode_case_alert(beacon, wire, sizeof(wire));
    tune_sx1278_in865(g_radio, g_hopper_state.channel_idx, kCaseLoraSfPrimary);
    g_radio.transmit(wire, len);
    g_hopper_state.channel_idx = static_cast<uint8_t>((g_hopper_state.channel_idx + 1) % kIn865NumChannels);

    enter_deep_sleep(30ULL * 1000000ULL);
}

void setup() {
    Serial.begin(115200);
    pinMode(kPinBuzzer, OUTPUT);
    digitalWrite(kPinBuzzer, LOW);
    pinMode(kPinPeriphPwr, OUTPUT);
    digitalWrite(kPinPeriphPwr, LOW);
    pinMode(kPinLedYellow, OUTPUT);
    pinMode(kPinLedGreen, OUTPUT);
    pinMode(kPinLedRed, OUTPUT);
    pinMode(kPinImuInt, INPUT);

    Wire.begin(kPinI2cSda, kPinI2cScl);
    init_sx1278_in865(g_radio, g_lora_spi, 0, kCaseLoraSfPrimary);
    g_radio.setDio0Action(on_dio0_isr, RISING);

    if (!g_rtc_initialized) {
        g_rtc_initialized = true;
        g_boot_rtc_us = rtc_time_us();
        g_hopper.init(&g_hopper_state, read_device_id());
        g_nvs.begin("trata", true);
        g_has_cached_gps = g_nvs.getBool("has_gps", false);
        g_cached_lat_e7 = g_nvs.getInt("lat_e7", 0x7FFFFFFF);
        g_cached_lon_e7 = g_nvs.getInt("lon_e7", 0x7FFFFFFF);
        g_nvs.end();
    }

    esp_sleep_wakeup_cause_t cause = esp_sleep_get_wakeup_cause();
    if (g_hopper_state.state == CaseFlowState::ACK_CONFIRMED_BEACON &&
        cause == ESP_SLEEP_WAKEUP_TIMER) {
        send_gps_beacon_and_sleep();
        return;
    }

    init_ble(g_hopper_state.device_id);
    mpu_init_active_tap();
    g_tap.reset();

    if (cause == ESP_SLEEP_WAKEUP_EXT0) {
        // Woke from MPU6050 motion interrupt: monitor 1.5s window for 3 valid taps
        uint64_t t0 = millis();
        bool triggered = false;
        while ((millis() - t0) <= TapDetector::kTripleTapWindowMs + 200) {
            float ax, ay, az;
            if (mpu_read_accel_mg(&ax, &ay, &az)) {
                if (g_tap.process_sample(ax, ay, az, static_cast<uint32_t>(millis()))) {
                    triggered = true;
                    break;
                }
            }
            delay(5); // 200 Hz sampling
        }
        if (triggered) {
            run_capture_and_alert();
        }
    }

    // No valid 3-tap trigger -> return to <20 uA deep sleep
    enter_deep_sleep(0);
}

void loop() {
    // All active flows execute in setup() and return to deep sleep
    enter_deep_sleep(0);
}
