#pragma once

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

namespace trata {

struct GpsFix {
    bool valid;
    int32_t lat_e7;
    int32_t lon_e7;
    uint8_t satellites;
};

/**
 * Streaming NMEA-0183 parser ($GPGGA/$GNGGA and $GPRMC/$GNRMC) with checksum verification.
 */
class NmeaParser {
public:
    void reset();

    /** Feed a single byte from GPS UART. Returns true when a valid fix update is parsed. */
    bool feed_char(char c);

    /** Feed a complete NMEA line (with or without CR/LF). */
    bool feed_line(const char *line);

    const GpsFix &last_fix() const { return fix_; }

private:
    bool parse_sentence(const char *line);
    static bool verify_checksum(const char *line);
    static bool parse_coord_e7(const char *ddmm, char hemi, bool is_lon, int32_t *out_e7);

    char buf_[128] = {};
    size_t len_ = 0;
    GpsFix fix_ = {false, 0x7FFFFFFF, 0x7FFFFFFF, 0};
};

} // namespace trata
