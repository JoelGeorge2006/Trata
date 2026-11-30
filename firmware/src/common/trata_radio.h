#pragma once

#if defined(ARDUINO) && !defined(TRATA_NATIVE)

#include <Arduino.h>
#include <RadioLib.h>
#include <SPI.h>

#include "trata_config.h"

namespace trata {

/**
 * Initialize esp32dev + LoRa-02 (SX1278 @ 433.0 MHz) with locked Trata v1 parameters (spec §3).
 * Caller constructs `SX1278` with `new Module(kPinLoraNss, kPinLoraDio0, kPinLoraRst, RADIOLIB_NC, spi)`.
 * Returns RADIOLIB_ERR_NONE (0) on success.
 */
inline int16_t init_sx1278(SX1278 &radio, SPIClass &spi) {
    spi.begin(kPinLoraSck, kPinLoraMiso, kPinLoraMosi, kPinLoraNss);

    int16_t state = radio.begin(
        kLoraFreqMHz,
        kLoraBwKHz,
        kLoraSf,
        kLoraCr,
        kLoraSyncWord,
        kLoraTxPowerDbm,
        kLoraPreamble,
        0 // AGC auto gain
    );
    if (state != RADIOLIB_ERR_NONE) {
        return state;
    }

    state = radio.setCurrentLimit(140);
    if (state != RADIOLIB_ERR_NONE) {
        return state;
    }

    state = radio.explicitHeader();
    if (state != RADIOLIB_ERR_NONE) {
        return state;
    }

    state = radio.setCRC(kLoraCrcOn);
    if (state != RADIOLIB_ERR_NONE) {
        return state;
    }

    state = radio.forceLDRO(false);
    return state;
}

/**
 * Initialize SX127x on IN865 band (865-868 MHz) with SF10/SF11 for 3-Tap Case & Gateway.
 */
inline int16_t init_sx1278_in865(SX1278 &radio, SPIClass &spi, uint8_t ch_idx, uint8_t sf) {
    spi.begin(kPinLoraSck, kPinLoraMiso, kPinLoraMosi, kPinLoraNss);
    float freq = kIn865ChannelsMHz[ch_idx % kIn865NumChannels];
    int16_t state = radio.begin(
        freq,
        kCaseLoraBwKHz,
        sf,
        kCaseLoraCr,
        kCaseLoraSyncWord,
        kCaseLoraTxPowerDbm,
        kLoraPreamble,
        0
    );
    if (state != RADIOLIB_ERR_NONE) {
        return state;
    }
    state = radio.setCurrentLimit(140);
    if (state != RADIOLIB_ERR_NONE) {
        return state;
    }
    state = radio.explicitHeader();
    if (state != RADIOLIB_ERR_NONE) {
        return state;
    }
    state = radio.setCRC(true);
    if (state != RADIOLIB_ERR_NONE) {
        return state;
    }
    return radio.forceLDRO(sf >= 11);
}

inline int16_t tune_sx1278_in865(SX1278 &radio, uint8_t ch_idx, uint8_t sf) {
    float freq = kIn865ChannelsMHz[ch_idx % kIn865NumChannels];
    int16_t st = radio.setFrequency(freq);
    if (st != RADIOLIB_ERR_NONE) {
        return st;
    }
    st = radio.setSpreadingFactor(sf);
    if (st != RADIOLIB_ERR_NONE) {
        return st;
    }
    return radio.forceLDRO(sf >= 11);
}

} // namespace trata

#endif // defined(ARDUINO) && !defined(TRATA_NATIVE)
