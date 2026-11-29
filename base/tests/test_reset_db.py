from base import reset_db
from base.db import Database


def test_reset_db_empties_every_table(tmp_path, capsys):
    path = tmp_path / "t.db"
    db = Database(path)
    db.insert_packet({"rx_at": 1.0, "raw_hex": "00", "crc_ok": 0, "dup": 0})
    db.insert_ack(1.0, 1, 2, 1)
    db.upsert_victim({"device_id": 1, "first_seen": 1.0, "last_seen": 1.0})
    db.close()
    assert reset_db.main(["--db", str(path)]) == 0
    assert "removed 1 packets, 1 victims, 1 acks" in capsys.readouterr().out
    db = Database(path)
    assert db.packets() == [] and db.victims() == [] and db.acks() == []
