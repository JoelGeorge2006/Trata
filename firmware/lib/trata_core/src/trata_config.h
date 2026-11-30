#pragma once

#include <stddef.h>
#include <stdint.h>

#ifndef TRATA_FW_VERSION
#define TRATA_FW_VERSION "0.1.0"
#endif

namespace trata {

// --- Radio parameters (spec §3, locked on both boards: LoRa-02 SX1278 @ 433.0 MHz) ---
constexpr float kLoraFreqMHz = 433.0f;
constexpr uint32_t kLoraFreqHz = 433000000UL;
constexpr float kLoraBwKHz = 125.0f;
constexpr uint32_t kLoraBwHz = 125;
constexpr uint8_t kLoraSf = 9;
constexpr uint8_t kLoraCr = 5;          // 4/5
constexpr uint8_t kLoraSyncWord = 0x12; // Private
constexpr uint16_t kLoraPreamble = 8;
constexpr int8_t kLoraTxPowerDbm = 14;
constexpr bool kLoraCrcOn = true;

// --- Timing (spec §3.1, §3.2, §3.3, §4, §6.6) ---
constexpr uint32_t kCaseRxWindowMs = 600;
constexpr uint32_t kBaseAckDelayMs = 40;

constexpr uint8_t kMaxTxAttempts = 5; // 1 immediate + 4 retries
constexpr uint32_t kRetryDelaysMs[4] = {2000, 4000, 8000, 16000};
constexpr int32_t kRetryJitterMs = 500;

constexpr uint32_t kBeaconFastIntervalMs = 5000;
constexpr int32_t kBeaconFastJitterMs = 300;
constexpr uint32_t kBeaconFastDurationMs = 60000;

constexpr uint32_t kBeaconMedIntervalMs = 30000;
constexpr int32_t kBeaconMedJitterMs = 2000;
constexpr uint32_t kBeaconMedEndMs = 600000; // 10 minutes from entering beacon/follow mode

constexpr uint32_t kBeaconSlowIntervalMs = 120000;
constexpr int32_t kBeaconSlowJitterMs = 5000;

constexpr uint32_t kForcedDeadGraceMs = 60000;
constexpr uint32_t kPhoneHeartbeatTimeoutMs = 30000;

constexpr uint32_t kBtnDebounceMs = 30;
constexpr uint32_t kBtnLongPressMs = 2000;
constexpr uint32_t kBtnVeryLongPressMs = 8000;

constexpr uint32_t kKnockListenWindowMs = 3000;

// --- Base station sticky RESCUE_ACK table capacity (spec §6.1) ---
constexpr size_t kBaseRescueAckCapacity = 32;

// --- BLE GATT UUIDs (spec §4) ---
constexpr const char *kBleServiceUuid = "54524154-4100-4000-8000-000000000000";
constexpr const char *kBleCharTxUuid = "54524154-4100-4000-8000-000000000001";
constexpr const char *kBleCharStatusUuid = "54524154-4100-4000-8000-000000000002";
constexpr const char *kBleCharControlUuid = "54524154-4100-4000-8000-000000000003";

// --- esp32dev + LoRa-02 (SX1278) pins (matching WIRING.md) ---
constexpr uint8_t kPinLoraNss = 5;
constexpr uint8_t kPinLoraSck = 18;
constexpr uint8_t kPinLoraMosi = 23;
constexpr uint8_t kPinLoraMiso = 19;
constexpr uint8_t kPinLoraRst = 14;
constexpr uint8_t kPinLoraDio0 = 4;

// --- Base board pins ---
constexpr uint8_t kPinBaseLed = 2; // On-board LED, active HIGH

// --- Case shared I2C bus & device addresses (WIRING.md) ---
constexpr uint8_t kPinI2cSda = 21;
constexpr uint8_t kPinI2cScl = 22;
constexpr uint8_t kI2cAddrOled = 0x3C;
constexpr uint8_t kI2cAddrBmp280 = 0x76;
constexpr uint8_t kI2cAddrMpu6050 = 0x68;

// --- Case INMP441 I2S microphone (WIRING.md) ---
constexpr uint8_t kPinI2sSck = 16;
constexpr uint8_t kPinI2sWs = 17;
constexpr uint8_t kPinI2sSd = 34; // Input-only GPIO

// --- Case discrete active-HIGH LEDs, onboard BOOT button, and buzzer driver (WIRING.md) ---
constexpr uint8_t kPinLedYellow = 25;
constexpr uint8_t kPinLedGreen = 26;
constexpr uint8_t kPinLedRed = 27;
constexpr uint8_t kPinBtn = 0;     // Onboard ESP32 BOOT button (RTC_GPIO11, strapping pin), INPUT_PULLUP, active LOW (ext0 wake; zero external wiring)
constexpr uint8_t kPinBuzzer = 33; // Low-side NPN/N-MOSFET driver for 5 V buzzer

// --- IN865 Band (865-868 MHz) & High-SF LoRa Parameters for 3-Tap Case ---
constexpr size_t kIn865NumChannels = 6;
constexpr float kIn865ChannelsMHz[kIn865NumChannels] = {
    865.0625f,
    865.4025f,
    865.9850f,
    866.5500f,
    867.1000f,
    867.7000f
};
constexpr uint8_t kCaseLoraSfPrimary = 10;   // SF10 primary for range + building penetration
constexpr uint8_t kCaseLoraSfFallback = 11;  // SF11 fallback on retries
constexpr float kCaseLoraBwKHz = 125.0f;
constexpr uint8_t kCaseLoraCr = 5;           // 4/5
constexpr uint8_t kCaseLoraSyncWord = 0x12;
constexpr int8_t kCaseLoraTxPowerDbm = 14;
constexpr uint32_t kCaseAckRxWindowMs = 1500;
constexpr uint32_t kDutyCycleDenominator = 100; // 1% duty cycle limit (quiet = ToA * 99)

// --- 3-Tap Case Capture & BLE Audio Streaming ---
constexpr uint32_t kVoiceCaptureDurationMs = 10000;
constexpr uint32_t kBleSummaryWaitTimeoutMs = 2500;
constexpr size_t kMaxCaseLoraPacketBytes = 85;
constexpr size_t kMaxCaseSummaryBytes = 68; // 85 - 17 byte header/CRC

// --- Case BLE GATT UUIDs for Audio Stream & Summary ---
constexpr const char *kBleCharAudioTxUuid = "54524154-4100-4000-8000-000000000004";
constexpr const char *kBleCharSummaryRxUuid = "54524154-4100-4000-8000-000000000005";

// --- Case GPS UART (NEO-6M / ATGM336H) & Peripheral Power ---
constexpr uint8_t kPinGpsRx = 13;      // ESP32 RX2 <- GPS TX
constexpr uint8_t kPinGpsTx = 15;      // ESP32 TX2 -> GPS RX (or NC)
constexpr uint8_t kPinPeriphPwr = 32;  // High-side / load-switch enable for Mic + GPS (active HIGH)
constexpr uint8_t kPinImuInt = 35;     // MPU6050 INT -> RTC_GPIO5 (input-only, ext0/ext1 wake)
constexpr uint8_t kPinBattAdc = 36;    // Battery voltage divider ADC1_CH0

} // namespace trata
