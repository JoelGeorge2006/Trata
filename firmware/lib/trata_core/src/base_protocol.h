#pragma once

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

#include "trata_config.h"
#include "trata_packet.h"

namespace trata {

struct RescueAckEntry {
    uint16_t device_id;
    uint8_t eta_min;
    uint8_t instruction;
    uint32_t updated_ms;
    bool active;
};

/**
 * Sticky RESCUE_ACK lookup table (up to 32 devices, spec §6.1).
 * Evicts the oldest entry if full.
 */
class RescueAckTable {
public:
    void clear_all();
    bool set(uint16_t device_id, uint8_t eta_min, uint8_t instruction, uint32_t now_ms);
    bool clear(uint16_t device_id);
    const RescueAckEntry *find(uint16_t device_id) const;
    size_t count() const;

private:
    RescueAckEntry entries_[kBaseRescueAckCapacity] = {};
};

struct BaseRxDecision {
    bool should_ack;
    uint8_t ack_bytes[TRATA_PACKET_LEN];
    uint16_t ack_device_id;
    uint8_t ack_seq;
    uint8_t ack_level;
};

/**
 * Base board serial line parser and LoRa auto-ACK engine (spec §3.1, §6.1, §6.2).
 */
class BaseProtocol {
public:
    void reset();

    /** Format HELLO line into out (returns bytes written, excluding NUL). */
    static int format_hello(const char *fw_ver, char *out, size_t cap);

    /** Format RX line into out for any received byte buffer. */
    static int format_rx(const uint8_t *bytes, size_t len, int rssi, float snr, uint32_t t_ms, char *out,
                         size_t cap);

    /** Format TXOK line into out. */
    static int format_txok(uint16_t device_id, uint8_t seq, uint8_t level, char *out, size_t cap);

    /**
     * Process an incoming LoRa packet: formats the RX line and determines if an auto-ACK
     * should be transmitted (valid v1 packet whose type is not ACK).
     */
    void handle_rx(const uint8_t *bytes, size_t len, int rssi, float snr, uint32_t t_ms, char *rx_line,
                   size_t rx_line_cap, BaseRxDecision *decision) const;

    /**
     * Parse one '\n'-terminated host->board command line.
     * Returns true if a response line (PONG / LOG / ERR) was written to reply_line.
     */
    bool handle_serial_line(const char *line, uint32_t now_ms, char *reply_line, size_t reply_cap);

    const RescueAckTable &ack_table() const { return ack_table_; }

private:
    RescueAckTable ack_table_;
};

} // namespace trata
