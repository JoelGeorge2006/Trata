#include "nmea_parser.h"

#include <stdlib.h>
#include <string.h>

namespace trata {

void NmeaParser::reset() {
    len_ = 0;
    buf_[0] = '\0';
    fix_ = {false, 0x7FFFFFFF, 0x7FFFFFFF, 0};
}

bool NmeaParser::feed_char(char c) {
    if (c == '$') {
        len_ = 0;
        buf_[len_++] = c;
        return false;
    }
    if (len_ == 0) {
        return false;
    }
    if (c == '\r' || c == '\n') {
        buf_[len_] = '\0';
        bool ok = parse_sentence(buf_);
        len_ = 0;
        return ok;
    }
    if (len_ + 1 < sizeof(buf_)) {
        buf_[len_++] = c;
    } else {
        len_ = 0;
    }
    return false;
}

bool NmeaParser::feed_line(const char *line) {
    if (!line) {
        return false;
    }
    return parse_sentence(line);
}

bool NmeaParser::verify_checksum(const char *line) {
    if (!line || line[0] != '$') {
        return false;
    }
    const char *star = strchr(line, '*');
    if (!star || star[1] == '\0' || star[2] == '\0') {
        return false;
    }
    uint8_t calc = 0;
    for (const char *p = line + 1; p < star; ++p) {
        calc ^= static_cast<uint8_t>(*p);
    }
    char hex[3] = {star[1], star[2], '\0'};
    char *endp = nullptr;
    unsigned long expected = strtoul(hex, &endp, 16);
    if (endp != hex + 2) {
        return false;
    }
    return calc == static_cast<uint8_t>(expected);
}

bool NmeaParser::parse_coord_e7(const char *ddmm, char hemi, bool is_lon, int32_t *out_e7) {
    if (!ddmm || ddmm[0] == '\0' || !out_e7) {
        return false;
    }
    const char *dot = strchr(ddmm, '.');
    if (!dot) {
        return false;
    }
    size_t deg_digits = is_lon ? 3 : 2;
    size_t int_len = static_cast<size_t>(dot - ddmm);
    if (int_len < deg_digits + 2) {
        return false;
    }

    char deg_buf[4] = {};
    memcpy(deg_buf, ddmm, deg_digits);
    int32_t deg = atoi(deg_buf);
    double mins = atof(ddmm + deg_digits);
    double val = static_cast<double>(deg) + (mins / 60.0);

    if (hemi == 'S' || hemi == 'W') {
        val = -val;
    } else if (hemi != 'N' && hemi != 'E') {
        return false;
    }

    int32_t e7 = static_cast<int32_t>(val * 10000000.0 + (val >= 0.0 ? 0.5 : -0.5));
    *out_e7 = e7;
    return true;
}

static size_t split_csv(char *s, char *fields[], size_t max_fields) {
    size_t count = 0;
    fields[count++] = s;
    for (char *p = s; *p != '\0'; ++p) {
        if (*p == '*' ) {
            *p = '\0';
            break;
        }
        if (*p == ',' && count < max_fields) {
            *p = '\0';
            fields[count++] = p + 1;
        }
    }
    return count;
}

bool NmeaParser::parse_sentence(const char *line) {
    if (!verify_checksum(line)) {
        return false;
    }
    char copy[128];
    size_t n = strlen(line);
    if (n >= sizeof(copy)) {
        return false;
    }
    memcpy(copy, line, n + 1);

    char *fields[20] = {};
    size_t nf = split_csv(copy, fields, 20);
    if (nf < 6) {
        return false;
    }

    // $GPGGA / $GNGGA
    if (strlen(fields[0]) == 6 && strcmp(fields[0] + 3, "GGA") == 0 && nf >= 8) {
        int quality = atoi(fields[6]);
        if (quality <= 0) {
            return false;
        }
        int32_t lat_e7 = 0, lon_e7 = 0;
        if (!parse_coord_e7(fields[2], fields[3][0], false, &lat_e7) ||
            !parse_coord_e7(fields[4], fields[5][0], true, &lon_e7)) {
            return false;
        }
        fix_.valid = true;
        fix_.lat_e7 = lat_e7;
        fix_.lon_e7 = lon_e7;
        fix_.satellites = static_cast<uint8_t>(atoi(fields[7]));
        return true;
    }

    // $GPRMC / $GNRMC
    if (strlen(fields[0]) == 6 && strcmp(fields[0] + 3, "RMC") == 0 && nf >= 7) {
        if (fields[2][0] != 'A') {
            return false;
        }
        int32_t lat_e7 = 0, lon_e7 = 0;
        if (!parse_coord_e7(fields[3], fields[4][0], false, &lat_e7) ||
            !parse_coord_e7(fields[5], fields[6][0], true, &lon_e7)) {
            return false;
        }
        fix_.valid = true;
        fix_.lat_e7 = lat_e7;
        fix_.lon_e7 = lon_e7;
        return true;
    }

    return false;
}

} // namespace trata
