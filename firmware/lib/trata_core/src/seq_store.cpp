#include "seq_store.h"

namespace trata {

bool seq_store_init(SeqStoreState *s, bool has_saved, uint8_t saved_seq) {
    if (!has_saved) {
        s->current_seq = 0;
        s->saved_seq = 0;
    } else {
        // Skip forward by 16 on boot so any unsaved increments from prior boot are never reused.
        s->current_seq = static_cast<uint8_t>(saved_seq + 16u);
        s->saved_seq = s->current_seq;
    }
    s->persist_pending = true;
    return true;
}

uint8_t seq_store_next(SeqStoreState *s) {
    uint8_t out = s->current_seq;
    s->current_seq = static_cast<uint8_t>(s->current_seq + 1u);
    uint8_t delta = static_cast<uint8_t>(s->current_seq - s->saved_seq);
    if (delta >= 16u) {
        s->persist_pending = true;
    }
    return out;
}

void seq_store_mark_persisted(SeqStoreState *s) {
    s->saved_seq = s->current_seq;
    s->persist_pending = false;
}

uint8_t seq_store_checkpoint_value(const SeqStoreState *s) {
    return s->current_seq;
}

} // namespace trata
