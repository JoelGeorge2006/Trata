#include "base_protocol.h"

#include <ctype.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

namespace trata {

void RescueAckTable::clear_all() {
    memset(entries_, 0, sizeof(entries_));
}

bool RescueAckTable::set(uint16_t device_id, uint8_t eta_min, uint8_t instruction, uint32_t now_ms) {
    int free_idx = -1;
    int oldest_idx = 0;

    for (size_t i = 0; i < kBaseRescueAckCapacity; ++i) {
        if (entries_[i].active && entries_[i].device_id == device_id) {
            entries_[i].eta_min = eta_min;
            entries_[i].instruction = instruction;
            entries_[i].updated_ms = now_ms;
            return true;
        }
        if (!entries_[i].active && free_idx < 0) {
            free_idx = static_cast<int>(i);
        }
        if (entries_[i].active && entries_[i].updated_ms < entries_[oldest_idx].updated_ms) {
            oldest_idx = static_cast<int>(i);
        }
    }

    int target = (free_idx >= 0) ? free_idx : oldest_idx;
    entries_[target].device_id = device_id;
    entries_[target].eta_min = eta_min;
    entries_[target].instruction = instruction;
    entries_[target].updated_ms = now_ms;
    entries_[target].active = true;
    return true;
}

bool RescueAckTable::clear(uint16_t device_id) {
    for (size_t i = 0; i < kBaseRescueAckCapacity; ++i) {
        if (entries_[i].active && entries_[i].device_id == device_id) {
            entries_[i].active = false;
            return true;
        }
    }
    return false;
}

const RescueAckEntry *RescueAckTable::find(uint16_t device_id) const {
    for (size_t i = 0; i < kBaseRescueAckCapacity; ++i) {
        if (entries_[i].active && entries_[i].device_id == device_id) {
            return &entries_[i];
        }
    }
    return nullptr;
}

size_t RescueAckTable::count() const {
    size_t n = 0;
    for (size_t i = 0; i < kBaseRescueAckCapacity; ++i) {
        if (entries_[i].active) {
            ++n;
        }
    }
    return n;
}

void BaseProtocol::reset() {
    ack_table_.clear_all();
}

int BaseProtocol::format_hello(const char *fw_ver, char *out, size_t cap) {
    if (!out || cap == 0) {
        return 0;
    }
    return snprintf(out, cap, "HELLO trata-base fw=%s f=%lu sf=%u bw=%lu",
                    fw_ver ? fw_ver : "0.0.0",
                    static_cast<unsigned long>(kLoraFreqHz),
                    static_cast<unsigned>(kLoraSf),
                    static_cast<unsigned long>(kLoraBwHz));
}

int BaseProtocol::format_rx(const uint8_t *bytes, size_t len, int rssi, float snr, uint32_t t_ms, char *out,
                            size_t cap) {
    if (!out || cap == 0) {
        return 0;
    }
    char hex_buf[512];
    size_t max_bytes = (sizeof(hex_buf) - 1) / 2;
    size_t n = (!bytes) ? 0 : (len < max_bytes ? len : max_bytes);
    static const char kHex[] = "0123456789ABCDEF";
    for (size_t i = 0; i < n; ++i) {
        hex_buf[i * 2] = kHex[(bytes[i] >> 4) & 0x0Fu];
        hex_buf[i * 2 + 1] = kHex[bytes[i] & 0x0Fu];
    }
    hex_buf[n * 2] = '\0';
    return snprintf(out, cap, "RX %s rssi=%d snr=%.1f t=%lu",
                    hex_buf, rssi, static_cast<double>(snr), static_cast<unsigned long>(t_ms));
}

int BaseProtocol::format_txok(uint16_t device_id, uint8_t seq, uint8_t level, char *out, size_t cap) {
    if (!out || cap == 0) {
        return 0;
    }
    return snprintf(out, cap, "TXOK %04X %u %u",
                    static_cast<unsigned>(device_id),
                    static_cast<unsigned>(seq),
                    static_cast<unsigned>(level));
}

void BaseProtocol::handle_rx(const uint8_t *bytes, size_t len, int rssi, float snr, uint32_t t_ms, char *rx_line,
                             size_t rx_line_cap, BaseRxDecision *decision) const {
    if (rx_line && rx_line_cap > 0) {
        format_rx(bytes, bytes ? len : 0, rssi, snr, t_ms, rx_line, rx_line_cap);
    }
    if (!decision) {
        return;
    }
    memset(decision, 0, sizeof(*decision));

    if (!bytes || len != TRATA_PACKET_LEN) {
        return;
    }

    trata_packet_t pkt;
    if (trata_decode(bytes, len, &pkt) != TRATA_OK) {
        return;
    }
    if (pkt.type == TRATA_TYPE_ACK) {
        return;
    }

    uint16_t dev_id = 0;
    uint8_t seq = 0;
    if (trata_is_victim_type(pkt.type)) {
        dev_id = pkt.u.victim.device_id;
        seq = pkt.u.victim.seq;
    } else if (pkt.type == TRATA_TYPE_PROFILE) {
        dev_id = pkt.u.profile.device_id;
        seq = pkt.u.profile.seq;
    } else {
        return;
    }

    trata_ack_t ack = {};
    ack.device_id = dev_id;
    ack.seq = seq;
    ack.acked_type = pkt.type;

    const RescueAckEntry *sticky = ack_table_.find(dev_id);
    if (sticky != nullptr) {
        ack.ack_level = TRATA_ACK_RESCUE;
        ack.eta_min = sticky->eta_min;
        ack.instruction = sticky->instruction;
    } else {
        ack.ack_level = TRATA_ACK_RECEIVED;
        ack.eta_min = TRATA_ETA_UNKNOWN;
        ack.instruction = 0;
    }

    if (trata_encode_ack(&ack, decision->ack_bytes) == TRATA_OK) {
        decision->should_ack = true;
        decision->ack_device_id = dev_id;
        decision->ack_seq = seq;
        decision->ack_level = ack.ack_level;
    }
}

namespace {

bool parse_hex4(const char *tok, uint16_t *out) {
    if (!tok || strlen(tok) != 4) {
        return false;
    }
    uint16_t val = 0;
    for (int i = 0; i < 4; ++i) {
        char c = tok[i];
        if (!isxdigit(static_cast<unsigned char>(c))) {
            return false;
        }
        val = static_cast<uint16_t>(val << 4);
        if (c >= '0' && c <= '9') {
            val |= static_cast<uint16_t>(c - '0');
        } else if (c >= 'a' && c <= 'f') {
            val |= static_cast<uint16_t>(c - 'a' + 10);
        } else {
            val |= static_cast<uint16_t>(c - 'A' + 10);
        }
    }
    *out = val;
    return true;
}

bool parse_u32_range(const char *tok, uint32_t min_v, uint32_t max_v, uint32_t *out) {
    if (!tok || *tok == '\0') {
        return false;
    }
    for (const char *p = tok; *p; ++p) {
        if (!isdigit(static_cast<unsigned char>(*p))) {
            return false;
        }
    }
    char *end = nullptr;
    unsigned long v = strtoul(tok, &end, 10);
    if (*end != '\0' || v < min_v || v > max_v) {
        return false;
    }
    *out = static_cast<uint32_t>(v);
    return true;
}

} // namespace

bool BaseProtocol::handle_serial_line(const char *line, uint32_t now_ms, char *reply_line, size_t reply_cap) {
    if (!line || !reply_line || reply_cap == 0) {
        return false;
    }

    char buf[192];
    size_t len = strlen(line);
    if (len >= sizeof(buf)) {
        snprintf(reply_line, reply_cap, "ERR line too long");
        return true;
    }
    memcpy(buf, line, len + 1);

    // Strip leading/trailing whitespace and CR/LF
    while (len > 0 && (buf[len - 1] == '\n' || buf[len - 1] == '\r' || buf[len - 1] == ' ' || buf[len - 1] == '\t')) {
        buf[--len] = '\0';
    }
    char *start = buf;
    while (*start == ' ' || *start == '\t') {
        ++start;
    }
    if (*start == '\0') {
        return false;
    }

    // Tokenize up to 6 whitespace-separated tokens
    char *toks[6] = {};
    int ntoks = 0;
    char *saveptr = nullptr;
    for (char *p = strtok_r(start, " \t", &saveptr); p != nullptr; p = strtok_r(nullptr, " \t", &saveptr)) {
        if (ntoks < 6) {
            toks[ntoks++] = p;
        } else {
            snprintf(reply_line, reply_cap, "ERR extra arguments");
            return true;
        }
    }

    if (strcmp(toks[0], "PING") == 0) {
        if (ntoks != 1) {
            snprintf(reply_line, reply_cap, "ERR usage: PING");
            return true;
        }
        snprintf(reply_line, reply_cap, "PONG");
        return true;
    }

    if (strcmp(toks[0], "ACKCLR") == 0) {
        uint16_t dev = 0;
        if (ntoks != 2 || !parse_hex4(toks[1], &dev)) {
            snprintf(reply_line, reply_cap, "ERR usage: ACKCLR <dev 4hex>");
            return true;
        }
        ack_table_.clear(dev);
        snprintf(reply_line, reply_cap, "LOG ackclr %04X", static_cast<unsigned>(dev));
        return true;
    }

    if (strcmp(toks[0], "ACK") == 0) {
        uint16_t dev = 0;
        uint32_t level = 0, eta = 0, instr = 0;
        if (ntoks != 5 || !parse_hex4(toks[1], &dev) || !parse_u32_range(toks[2], 1, 2, &level) ||
            !parse_u32_range(toks[3], 0, 255, &eta) || !parse_u32_range(toks[4], 0, 15, &instr)) {
            snprintf(reply_line, reply_cap, "ERR usage: ACK <dev 4hex> <1|2> <0-255> <0-15>");
            return true;
        }
        if (level == 2) {
            ack_table_.set(dev, static_cast<uint8_t>(eta), static_cast<uint8_t>(instr), now_ms);
            snprintf(reply_line, reply_cap, "LOG ack2 %04X eta=%u instr=%u",
                     static_cast<unsigned>(dev), static_cast<unsigned>(eta), static_cast<unsigned>(instr));
        } else {
            // Level 1 (RECEIVED) is sent automatically; clear any sticky level 2 for this device.
            ack_table_.clear(dev);
            snprintf(reply_line, reply_cap, "LOG ack1 %04X", static_cast<unsigned>(dev));
        }
        return true;
    }

    snprintf(reply_line, reply_cap, "ERR unknown command");
    return true;
}

} // namespace trata
