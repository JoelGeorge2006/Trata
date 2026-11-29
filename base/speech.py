"""Spoken alerts (spec section 7, D26): one utterance at a time, on its own thread.

Backends, in order of preference:
- ``piper``: Piper TTS in-process (offline ONNX voices in ``base/voices/``)
- ``say``:   macOS ``say`` (offline), used only if Piper or its voice is missing
- ``none``:  log only

``SpeechQueue.say()`` never blocks: it drops the utterance into a bounded queue.
"""
from __future__ import annotations

import logging
import os
import queue
import shutil
import subprocess
import sys
import tempfile
import threading
import wave
from pathlib import Path
from typing import Dict, List, Optional

from .render import Announcement

log = logging.getLogger("trata.speech")

VOICES_DIR = Path(os.environ.get("TRATA_VOICES", Path(__file__).resolve().parent / "voices"))
VOICE_FILES = {
    "en": os.environ.get("TRATA_VOICE_EN", "en_US-lessac-medium.onnx"),
    "hi": os.environ.get("TRATA_VOICE_HI", "hi_IN-priyamvada-medium.onnx"),
}
MAX_QUEUE = 20


def _player() -> Optional[List[str]]:
    for cmd in (["afplay"], ["aplay", "-q"], ["paplay"]):
        if shutil.which(cmd[0]):
            return cmd
    return None


class SpeechQueue:
    def __init__(self, backend: str = "auto") -> None:
        self.muted = False
        self.lang = "en"
        self.spoken: List[Dict[str, str]] = []  # history, newest last (for the dashboard + tests)
        self._q: "queue.Queue[Optional[Announcement]]" = queue.Queue(maxsize=MAX_QUEUE)
        self._voices: Dict[str, object] = {}
        self._proc: Optional[subprocess.Popen] = None
        self._lock = threading.Lock()
        self.backend = self._pick_backend(backend)
        self.hindi_available = self.backend == "piper" and (VOICES_DIR / VOICE_FILES["hi"]).exists()
        self._thread = threading.Thread(target=self._run, name="speech", daemon=True)
        self._thread.start()
        log.info("speech backend: %s (hindi voice: %s)", self.backend, self.hindi_available)

    @staticmethod
    def _pick_backend(want: str) -> str:
        if want in ("none", "off"):
            return "none"
        piper_ok = False
        if want in ("auto", "piper"):
            try:
                import piper  # noqa: F401
                piper_ok = (VOICES_DIR / VOICE_FILES["en"]).exists()
            except ImportError:
                piper_ok = False
            if piper_ok and _player():
                return "piper"
            if want == "piper":
                log.error("piper requested but piper-tts, the voice or an audio player is missing")
        if want in ("auto", "say") and sys.platform == "darwin" and shutil.which("say"):
            return "say"
        return "none"

    # -- public API ----------------------------------------------------------
    def say(self, ann: Announcement) -> None:
        if self.muted:
            log.info("muted, not speaking: %s", ann.en)
            return
        try:
            self._q.put_nowait(ann)
        except queue.Full:
            log.warning("speech queue full, dropped: %s", ann.en)

    def set_muted(self, muted: bool) -> None:
        self.muted = muted
        if muted:
            try:
                while True:
                    self._q.get_nowait()
            except queue.Empty:
                pass
            self._stop_playback()

    def set_lang(self, lang: str) -> None:
        self.lang = "hi" if lang == "hi" and self.hindi_available else "en"

    def pending(self) -> int:
        return self._q.qsize()

    def close(self) -> None:
        self._stop_playback()
        try:
            self._q.put_nowait(None)
        except queue.Full:
            pass

    # -- worker ----------------------------------------------------------------
    def _stop_playback(self) -> None:
        with self._lock:
            if self._proc and self._proc.poll() is None:
                self._proc.terminate()

    def _run(self) -> None:
        if self.backend == "piper":  # load the voices up front so the first alert is not late
            for lang in ("en", "hi") if self.hindi_available else ("en",):
                try:
                    self._voice(lang)
                except Exception:
                    log.exception("could not load the %s voice", lang)
        while True:
            ann = self._q.get()
            if ann is None:
                return
            if self.muted:
                continue
            lang = self.lang
            text = ann.text(lang)
            self.spoken.append({"lang": lang, "text": text})
            del self.spoken[:-50]
            log.info("speak [%s/%s]: %s", self.backend, lang, text)
            try:
                if self.backend == "piper":
                    self._speak_piper(text, lang)
                elif self.backend == "say":
                    self._play(["say", text])
            except Exception:  # speech must never take the base down
                log.exception("speech failed")

    def _voice(self, lang: str):
        if lang not in self._voices:
            from piper import PiperVoice
            self._voices[lang] = PiperVoice.load(str(VOICES_DIR / VOICE_FILES[lang]))
        return self._voices[lang]

    def _speak_piper(self, text: str, lang: str) -> None:
        voice = self._voice(lang)
        fd, path = tempfile.mkstemp(prefix="trata-say-", suffix=".wav")
        os.close(fd)
        try:
            with wave.open(path, "wb") as wf:
                voice.synthesize_wav(text, wf)
            if not self.muted:
                self._play([*_player(), path])
        finally:
            try:
                os.unlink(path)
            except OSError:
                pass

    def _play(self, cmd: List[str]) -> None:
        with self._lock:
            self._proc = subprocess.Popen(cmd, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        try:
            self._proc.wait(timeout=60)
        except subprocess.TimeoutExpired:
            self._proc.kill()
