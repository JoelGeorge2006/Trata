#include <Arduino.h>
#include <RadioLib.h>
#include <SPI.h>
#include <math.h>

#include "../common/trata_radio.h"
#include "base_protocol.h"
#include "case_packet.h"
#include "trata_config.h"

using namespace trata;

static SPIClass g_lora_spi(VSPI);
static Module g_lora_mod(kPinLoraNss, kPinLoraDio0, kPinLoraRst, RADIOLIB_NC, g_lora_spi);
static SX1278 g_radio(&g_lora_mod);

static BaseProtocol g_proto;
static volatile bool g_dio0_flag = false;

static uint8_t g_scan_ch = 0;
static uint32_t g_last_hop_ms = 0;
static constexpr uint32_t kGatewayHopDwellMs = 350;

static bool g_ack_pending = false;
static uint32_t g_ack_send_at_ms = 0;
static uint8_t g_ack_bytes[16] = {};
static size_t g_ack_len = 0;
static uint16_t g_ack_dev = 0;
static uint8_t g_ack_seq = 0;
static uint8_t g_ack_ch = 0;

static char g_serial_buf[192];
static size_t g_serial_len = 0;

static void IRAM_ATTR on_dio0_isr() {
    g_dio0_flag = true;
}

static void start_rx_on_channel(uint8_t ch_idx) {
    g_dio0_flag = false;
    tune_sx1278_in865(g_radio, ch_idx, kCaseLoraSfPrimary);
    int16_t st = g_radio.startReceive();
    if (st != RADIOLIB_ERR_NONE) {
        Serial.printf("ERR startReceive rc=%d\n", st);
    }
}

static void process_serial() {
    while (Serial.available() > 0) {
        int ch = Serial.read();
        if (ch < 0) break;
        if (ch == '\n') {
            g_serial_buf[g_serial_len] = '\0';
            char reply[160];
            if (g_proto.handle_serial_line(g_serial_buf, millis(), reply, sizeof(reply))) {
                Serial.println(reply);
            }
            g_serial_len = 0;
        } else if (ch != '\r') {
            if (g_serial_len + 1 < sizeof(g_serial_buf)) {
                g_serial_buf[g_serial_len++] = static_cast<char>(ch);
            } else {
                g_serial_len = 0;
                Serial.println("ERR line too long");
            }
        }
    }
}

void setup() {
    Serial.begin(115200);
    delay(200);

    pinMode(kPinBaseLed, OUTPUT);
    digitalWrite(kPinBaseLed, LOW);

    g_proto.reset();

    int16_t st = init_sx1278_in865(g_radio, g_lora_spi, 0, kCaseLoraSfPrimary);
    if (st != RADIOLIB_ERR_NONE) {
        Serial.printf("ERR radio init rc=%d\n", st);
    } else {
        g_radio.setDio0Action(on_dio0_isr, RISING);
        start_rx_on_channel(g_scan_ch);
    }

    Serial.printf("HELLO trata-gateway fw=%s band=IN865 sf=%u bw=125\n",
                  TRATA_FW_VERSION,
                  static_cast<unsigned>(kCaseLoraSfPrimary));
}

void loop() {
    process_serial();
    uint32_t now = millis();

    if (g_ack_pending && static_cast<int32_t>(now - g_ack_send_at_ms) >= 0) {
        g_ack_pending = false;
        digitalWrite(kPinBaseLed, HIGH);
        int16_t tx_st = g_radio.transmit(g_ack_bytes, g_ack_len);
        digitalWrite(kPinBaseLed, LOW);

        if (tx_st == RADIOLIB_ERR_NONE) {
            Serial.printf("TXOK %04X %u ch=%u\n",
                          static_cast<unsigned>(g_ack_dev),
                          static_cast<unsigned>(g_ack_seq),
                          static_cast<unsigned>(g_ack_ch));
        } else {
            Serial.printf("ERR ack tx rc=%d\n", tx_st);
        }
        start_rx_on_channel(g_scan_ch);
        g_last_hop_ms = millis();
        return;
    }

    if (g_dio0_flag && !g_ack_pending) {
        g_dio0_flag = false;
        uint8_t buf[128];
        size_t len = g_radio.getPacketLength();
        if (len == 0 || len > sizeof(buf)) {
            len = sizeof(buf);
        }
        int16_t rx_st = g_radio.readData(buf, len);
        if (rx_st == RADIOLIB_ERR_NONE) {
            int rssi = static_cast<int>(lroundf(g_radio.getRSSI()));
            float snr = g_radio.getSNR();
            uint32_t rx_ms = millis();

            CaseAlertPacket pkt;
            if (decode_case_alert(buf, len, &pkt)) {
                Serial.print("RX_CASE ");
                for (size_t i = 0; i < len; ++i) {
                    Serial.printf("%02X", buf[i]);
                }
                Serial.printf(" rssi=%d snr=%.1f ch=%u freq=%.4f t=%lu\n",
                              rssi,
                              static_cast<double>(snr),
                              static_cast<unsigned>(g_scan_ch),
                              static_cast<double>(kIn865ChannelsMHz[g_scan_ch]),
                              static_cast<unsigned long>(rx_ms));

                CaseAckPacket ack = {};
                ack.is_relay = false;
                ack.ack_level = 1;
                ack.device_id = pkt.device_id;
                ack.seq = pkt.seq;
                ack.channel_idx = g_scan_ch;
                g_ack_len = encode_case_ack(ack, g_ack_bytes, sizeof(g_ack_bytes));
                g_ack_dev = pkt.device_id;
                g_ack_seq = pkt.seq;
                g_ack_ch = g_scan_ch;
                g_ack_pending = true;
                g_ack_send_at_ms = rx_ms + kBaseAckDelayMs;
                return;
            }
        }
        start_rx_on_channel(g_scan_ch);
    }

    // Channel-hop scan across IN865 channels when idle
    if (!g_ack_pending && (now - g_last_hop_ms) >= kGatewayHopDwellMs) {
        g_last_hop_ms = now;
        g_scan_ch = static_cast<uint8_t>((g_scan_ch + 1) % kIn865NumChannels);
        start_rx_on_channel(g_scan_ch);
    }
}
