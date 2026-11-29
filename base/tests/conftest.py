"""Replay simulator scenarios through the board logic and the base engine with a fake clock."""
from __future__ import annotations

from dataclasses import dataclass, field
from typing import Callable, List, Optional

import pytest

from base.db import Database
from base.engine import Engine, RxResult
from base.render import Announcement
from sim import scenarios
from sim.board import HELLO_LINE, BoardLogic
from sim.scenarios import Step

T0 = 1_800_000_000.0
BASE = (12.9784, 77.6408)


@dataclass
class Harness:
    db: Database
    engine: Engine
    board: BoardLogic
    now: List[float]
    spoken: List[Announcement] = field(default_factory=list)
    results: List[RxResult] = field(default_factory=list)

    def at(self, t: float) -> None:
        self.now[0] = T0 + t

    def play(self, steps: List[Step], until: Optional[float] = None,
             between: Optional[Callable[["Harness", Step], None]] = None) -> "Harness":
        for s in steps:
            if until is not None and s.t > until:
                break
            if between:
                between(self, s)
            self.at(s.t)
            rx, txok = self.board.receive(s, int(s.t * 1000))
            res = self.engine.handle_line(rx)
            self.results.append(res)
            if txok:
                self.at(s.t + 0.21)
                self.engine.handle_line(txok)
        return self

    def host(self, line: str) -> List[str]:
        """Send a host command to the simulated board and feed its reply back to the engine."""
        out = self.board.handle_host_line(line)
        for o in out:
            self.engine.handle_line(o)
        return out

    def snapshot(self, t: Optional[float] = None):
        if t is not None:
            self.at(t)
        return self.engine.snapshot(*BASE)

    def victim(self, dev: int, t: Optional[float] = None):
        return next(v for v in self.snapshot(t) if v["device_id"] == dev)

    def triggers(self) -> List[str]:
        return [tr for a in self.spoken for tr in a.triggers]


@pytest.fixture
def harness():
    def make(scenario: Optional[str] = None, until: Optional[float] = None) -> Harness:
        now = [T0]
        db = Database(":memory:")
        h = Harness(db=db, engine=None, board=BoardLogic(), now=now)  # type: ignore[arg-type]
        h.engine = Engine(db, clock=lambda: now[0], announce=h.spoken.append)
        h.engine.handle_line(HELLO_LINE)
        if scenario:
            h.play(scenarios.get(scenario), until=until)
        return h
    return make
