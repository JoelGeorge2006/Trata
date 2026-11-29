"""Speech queue: never blocks, honours mute, picks a backend. No audio is played here."""
import time

from base import speech as sp
from base.render import Announcement


def ann(n=0):
    return Announcement(device_id=n, triggers=["new_victim"], en=f"hello {n}", hi=f"नमस्ते {n}")


def test_none_backend_records_and_never_blocks():
    q = sp.SpeechQueue("none")
    assert q.backend == "none"
    t0 = time.time()
    for i in range(50):  # more than MAX_QUEUE: extra ones are dropped, not blocked on
        q.say(ann(i))
    assert time.time() - t0 < 0.5
    deadline = time.time() + 2
    while q.pending() and time.time() < deadline:
        time.sleep(0.01)
    assert q.spoken and q.spoken[0]["text"] == "hello 0"
    q.close()


def test_mute_drops_utterances():
    q = sp.SpeechQueue("none")
    q.set_muted(True)
    q.say(ann(1))
    time.sleep(0.1)
    assert q.spoken == []
    q.close()


def test_hindi_needs_a_hindi_voice():
    q = sp.SpeechQueue("none")
    q.hindi_available = False
    q.set_lang("hi")
    assert q.lang == "en"
    q.hindi_available = True
    q.set_lang("hi")
    assert q.lang == "hi"
    q.say(ann(2))
    deadline = time.time() + 2
    while not q.spoken and time.time() < deadline:
        time.sleep(0.01)
    assert q.spoken[-1] == {"lang": "hi", "text": "नमस्ते 2"}
    q.close()
