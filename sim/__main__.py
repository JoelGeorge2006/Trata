"""python -m sim <scenario> [--speed X] [--loop] [--no-wait] [--detach | --foreground]

Creates a pty, prints its path on stdout, and plays the scenario as the base
board would print it (spec section 6.2).

When stdout is not a terminal (for example ``--port $(python -m sim demo30)``),
the simulator detaches: the parent prints the path and exits, and the child
keeps serving the pty in the background, logging to ``$TMPDIR/trata-sim.log``.
"""
from __future__ import annotations

import argparse
import os
import signal
import sys
import tempfile

from . import scenarios
from .board import PtyBoard


def main(argv=None) -> int:
    ap = argparse.ArgumentParser(prog="python -m sim", description="Trata base-board simulator (pty)")
    ap.add_argument("scenario", nargs="?", default="demo30", choices=sorted(scenarios.SCENARIOS))
    ap.add_argument("--speed", type=float, default=1.0, help="time multiplier, e.g. 60 = one minute per second")
    ap.add_argument("--loop", action="store_true", help="repeat the scenario (seqs shift by 32 per loop)")
    ap.add_argument("--no-wait", action="store_true",
                    help="start at once instead of waiting for the host's first line (the base sends PING)")
    mode = ap.add_mutually_exclusive_group()
    mode.add_argument("--detach", action="store_true", help="print the path, then run in the background")
    mode.add_argument("--foreground", action="store_true", help="never detach")
    ap.add_argument("--list", action="store_true", help="list scenarios and exit")
    ap.add_argument("--quiet", action="store_true", help="do not log traffic to stderr")
    args = ap.parse_args(argv)

    if args.list:
        print(scenarios.describe())
        return 0
    if args.speed <= 0:
        ap.error("--speed must be > 0")

    steps = scenarios.get(args.scenario)
    log = (lambda s: None) if args.quiet else (lambda s: print(s, file=sys.stderr, flush=True))
    board = PtyBoard(steps, speed=args.speed, loop=args.loop, wait_for_host=not args.no_wait, log=log)

    detach = args.detach or (not args.foreground and not sys.stdout.isatty())
    if detach:
        pid = os.fork()
        if pid > 0:
            print(board.path, flush=True)
            os._exit(0)
        os.setsid()
        logpath = os.path.join(tempfile.gettempdir(), "trata-sim.log")
        fd = os.open(logpath, os.O_WRONLY | os.O_CREAT | os.O_APPEND, 0o644)
        devnull = os.open(os.devnull, os.O_RDWR)
        os.dup2(devnull, 0)
        os.dup2(fd, 1)
        os.dup2(fd, 2)
        sys.stdout = os.fdopen(1, "w", buffering=1)
        sys.stderr = os.fdopen(2, "w", buffering=1)
        print(f"sim: pid {os.getpid()} scenario {args.scenario} on {board.path}", file=sys.stderr, flush=True)
    else:
        print(board.path, flush=True)
        print(f"sim: scenario {args.scenario} x{args.speed:g}{' (loop)' if args.loop else ''} on {board.path}"
              f"{'' if args.no_wait else '; waiting for the host to send a line (the base sends PING)'}",
              file=sys.stderr, flush=True)

    signal.signal(signal.SIGTERM, lambda *_: board.stop())
    try:
        board.run()
    except KeyboardInterrupt:
        pass
    finally:
        board.close()
    return 0


if __name__ == "__main__":
    sys.exit(main())
