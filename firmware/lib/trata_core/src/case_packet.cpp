#include "case_packet.h"

#include <string.h>

namespace trata {

static void put_be16(uint8_t *p, uint16_t v) {
    p[0] = static_cast<uint8_t>((v >> 8) & 0xFFu);
    p[1] = static_cast<uint8_t>(v & 0xFFu);
}

static void put_be32(uint8_t *p, uint32_t v) {
    p[0] = static_cast<uint8_t>((v >> 24) & 0xFFu);
    p[1] = static_cast<uint8_t>((v >> 16) & 0xFFu);
    p[2] = static_cast<uint8_t>((v >> 8) & 0xFFu);
    p[3] = static_cast<uint8_t>(v & 0xFFu);
}

static uint16_t get_be16(const uint8_t *p) {
    return static_cast<uint16_t>((static_cast<uint16_t>(p[0]) << 8) | p[1]);
}

static uint32_t get_be32(const uint8_t *p) {
    return (static_cast<uint32_t>(p[0]) << 24) |
           (static_cast<uint32_t>(p[1]) << 16) |
           (static_cast<uint32_t>(p[2]) << 8) |
           static_cast<uint32_t>(p[3]);
}

uint16_t case_crc16(const uint8_t *data, size_t len) {
    uint16_t crc = 0xFFFFu;
    for (size_t i = 0; i < len; ++i) {
        crc ^= static_cast<uint16_t>(data[i]) << 8;
        for (int b = 0; b < 8; ++b) {
            if (crc & 0x8000u) {
                crc = static_cast<uint16_t>((crc << 1) ^ 0x1021u);
            } else {
                crc = static_cast<uint16_t>(crc << 1);
            }
        }
    }
    return crc;
}

size_t encode_case_alert(const CaseAlertPacket &pkt, uint8_t *out_buf, size_t out_cap) {
    if (!out_buf || (pkt.type != CasePktType::SOS_ALERT && pkt.type != CasePktType::GPS_BEACON)) {
        return 0;
    }

    size_t tlen = pkt.text_len;
    if (tlen == 0 && pkt.text[0] != '\0') {
        tlen = strnlen(pkt.text, kMaxCaseSummaryBytes);
    }
    if (tlen > kMaxCaseSummaryBytes) {
        tlen = kMaxCaseSummaryBytes;
    }

    size_t total = 17 + tlen;
    if (total > kMaxCaseLoraPacketBytes || out_cap < total) {
        return 0;
    }

    uint8_t flags = 0;
    if (pkt.ble_assisted) {
        flags |= 0x01u;
    }
    if (pkt.gps_live) {
        flags |= 0x02u;
    }
    flags |= static_cast<uint8_t>((static_cast<uint8_t>(pkt.urgency) & 0x03u) << 2);
    flags |= static_cast<uint8_t>((static_cast<uint8_t>(pkt.intent) & 0x03u) << 4);
    if (pkt.has_fix) {
        flags |= 0x40u;
    }

    int32_t lat = pkt.has_fix ? pkt.lat_e7 : 0x7FFFFFFF;
    int32_t lon = pkt.has_fix ? pkt.lon_e7 : 0x7FFFFFFF;
    uint8_t batt = (pkt.battery_pct > 100) ? 100 : pkt.battery_pct;

    out_buf[0] = static_cast<uint8_t>(pkt.type);
    out_buf[1] = flags;
    put_be16(out_buf + 2, pkt.device_id);
    out_buf[4] = pkt.seq;
    put_be32(out_buf + 5, static_cast<uint32_t>(lat));
    put_be32(out_buf + 9, static_cast<uint32_t>(lon));
    out_buf[13] = batt;
    out_buf[14] = static_cast<uint8_t>(tlen);
    if (tlen > 0) {
        memcpy(out_buf + 15, pkt.text, tlen);
    }
    uint16_t crc = case_crc16(out_buf, 15 + tlen);
    put_be16(out_buf + 15 + tlen, crc);
    return total;
}

bool decode_case_alert(const uint8_t *buf, size_t len, CaseAlertPacket *out_pkt) {
    if (!buf || !out_pkt || len < 17 || len > kMaxCaseLoraPacketBytes) {
        return false;
    }
    uint8_t type_b = buf[0];
    if (type_b != static_cast<uint8_t>(CasePktType::SOS_ALERT) &&
        type_b != static_cast<uint8_t>(CasePktType::GPS_BEACON)) {
        return false;
    }
    uint8_t tlen = buf[14];
    if (tlen > kMaxCaseSummaryBytes || len != static_cast<size_t>(17 + tlen)) {
        return false;
    }
    uint16_t rx_crc = get_be16(buf + 15 + tlen);
    uint16_t calc_crc = case_crc16(buf, 15 + tlen);
    if (rx_crc != calc_crc) {
        return false;
    }

    memset(out_pkt, 0, sizeof(*out_pkt));
    uint8_t flags = buf[1];
    out_pkt->type = static_cast<CasePktType>(type_b);
    out_pkt->ble_assisted = (flags & 0x01u) != 0;
    out_pkt->gps_live = (flags & 0x02u) != 0;
    out_pkt->urgency = static_cast<CaseUrgency>((flags >> 2) & 0x03u);
    out_pkt->intent = static_cast<CaseIntent>((flags >> 4) & 0x03u);
    out_pkt->has_fix = (flags & 0x40u) != 0;
    out_pkt->device_id = get_be16(buf + 2);
    out_pkt->seq = buf[4];
    out_pkt->lat_e7 = static_cast<int32_t>(get_be32(buf + 5));
    out_pkt->lon_e7 = static_cast<int32_t>(get_be32(buf + 9));
    out_pkt->battery_pct = buf[13];
    out_pkt->text_len = tlen;
    if (tlen > 0) {
        memcpy(out_pkt->text, buf + 15, tlen);
    }
    out_pkt->text[tlen] = '\0';
    return true;
}

size_t encode_case_ack(const CaseAckPacket &ack, uint8_t *out_buf, size_t out_cap) {
    if (!out_buf || out_cap < 8) {
        return 0;
    }
    uint8_t flags = 0;
    if (ack.is_relay) {
        flags |= 0x01u;
    }
    flags |= static_cast<uint8_t>((ack.ack_level & 0x03u) << 1);

    out_buf[0] = static_cast<uint8_t>(CasePktType::CASE_ACK);
    out_buf[1] = flags;
    put_be16(out_buf + 2, ack.device_id);
    out_buf[4] = ack.seq;
    out_buf[5] = ack.channel_idx;
    uint16_t crc = case_crc16(out_buf, 6);
    put_be16(out_buf + 6, crc);
    return 8;
}

bool decode_case_ack(const uint8_t *buf, size_t len, CaseAckPacket *out_ack) {
    if (!buf || !out_ack || len != 8) {
        return false;
    }
    if (buf[0] != static_cast<uint8_t>(CasePktType::CASE_ACK)) {
        return false;
    }
    if (get_be16(buf + 6) != case_crc16(buf, 6)) {
        return false;
    }
    uint8_t flags = buf[1];
    out_ack->is_relay = (flags & 0x01u) != 0;
    out_ack->ack_level = static_cast<uint8_t>((flags >> 1) & 0x03u);
    out_ack->device_id = get_be16(buf + 2);
    out_ack->seq = buf[4];
    out_ack->channel_idx = buf[5];
    return true;
}

} // namespace trata
