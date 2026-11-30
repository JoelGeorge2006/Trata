#pragma once

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

#include "trata_config.h"

namespace trata {

enum class CasePktType : uint8_t {
    SOS_ALERT = 0x21,
    GPS_BEACON = 0x22,
    CASE_ACK = 0x23
};

enum class CaseIntent : uint8_t {
    GENERAL = 0,
    STALKING = 1,
    MEDICAL = 2,
    ACCIDENT = 3
};

enum class CaseUrgency : uint8_t {
    MEDIUM = 0,
    HIGH = 1,
    CRITICAL = 2
};

struct CaseAlertPacket {
    CasePktType type;
    bool ble_assisted;
    bool gps_live;
    bool has_fix;
    CaseUrgency urgency;
    CaseIntent intent;
    uint16_t device_id;
    uint8_t seq;
    int32_t lat_e7;
    int32_t lon_e7;
    uint8_t battery_pct;
    uint8_t text_len;
    char text[kMaxCaseSummaryBytes + 1]; // Null-terminated in struct; wire omits NUL
};

struct CaseAckPacket {
    bool is_relay;
    uint8_t ack_level; // 1 = RECEIVED, 2 = RESCUE_DISPATCHED
    uint16_t device_id;
    uint8_t seq;
    uint8_t channel_idx;
};

/** CRC-16/CCITT-FALSE (poly 0x1021, init 0xFFFF). */
uint16_t case_crc16(const uint8_t *data, size_t len);

/**
 * Encode CaseAlertPacket into out_buf (must be >= kMaxCaseLoraPacketBytes).
 * Automatically truncates text to kMaxCaseSummaryBytes (68) so total <= 85 bytes.
 * Returns encoded byte length (17..85), or 0 on invalid arguments.
 */
size_t encode_case_alert(const CaseAlertPacket &pkt, uint8_t *out_buf, size_t out_cap);

/** Decode CaseAlertPacket from wire bytes; verifies length <= 85 and CRC-16. */
bool decode_case_alert(const uint8_t *buf, size_t len, CaseAlertPacket *out_pkt);

/** Encode 8-byte CaseAckPacket. Returns 8 on success, 0 on error. */
size_t encode_case_ack(const CaseAckPacket &ack, uint8_t *out_buf, size_t out_cap);

/** Decode 8-byte CaseAckPacket; verifies length == 8, type == 0x23, and CRC-16. */
bool decode_case_ack(const uint8_t *buf, size_t len, CaseAckPacket *out_ack);

} // namespace trata
