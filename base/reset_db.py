"""Empty the base station database before a demo (spec section 9 checklist).

    .venv/bin/python base/reset_db.py [--db base/trata.db]

Stop the base first: a running base keeps its own connection open.
"""
from __future__ import annotations

import argparse
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

from base.db import DEFAULT_DB, Database  # noqa: E402


def main(argv=None) -> int:
    ap = argparse.ArgumentParser(description="Delete every packet, victim and ack from the base DB")
    ap.add_argument("--db", default=str(DEFAULT_DB))
    args = ap.parse_args(argv)
    db = Database(args.db)
    before = {t: db.conn.execute(f"SELECT COUNT(*) FROM {t}").fetchone()[0] for t in ("packets", "victims", "acks")}
    db.reset()
    db.conn.execute("VACUUM")
    db.close()
    print(f"reset {args.db}: removed " + ", ".join(f"{n} {t}" for t, n in before.items()))
    return 0


if __name__ == "__main__":
    sys.exit(main())
