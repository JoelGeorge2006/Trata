#pragma once

#include <stdbool.h>
#include <stdint.h>

namespace trata {

/**
 * Wear-leveled sequence counter state (spec §6.4).
 * Written to NVS at most every 16 increments; skips forward by 16 on boot.
 */
struct SeqStoreState {
    uint8_t current_seq;
    uint8_t saved_seq;
    bool persist_pending;
};

/** Initialize on boot from NVS. Returns true if an immediate NVS write is needed. */
bool seq_store_init(SeqStoreState *s, bool has_saved, uint8_t saved_seq);

/** Allocate the next seq value. Sets persist_pending when 16 increments have elapsed since saved_seq. */
uint8_t seq_store_next(SeqStoreState *s);

/** Mark the current checkpoint as persisted to NVS. */
void seq_store_mark_persisted(SeqStoreState *s);

/** Value to write to NVS when persist_pending is true. */
uint8_t seq_store_checkpoint_value(const SeqStoreState *s);

} // namespace trata
