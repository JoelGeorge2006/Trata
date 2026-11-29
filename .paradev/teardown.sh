#!/usr/bin/env bash
# Stop the dev server started by run.sh, if still running.
pidfile=.paradev/.state/run.pid
if [ -f "$pidfile" ]; then
  pid=$(cat "$pidfile")
  kill "$pid" 2>/dev/null || true
  pkill -P "$pid" 2>/dev/null || true
  rm -f "$pidfile"
fi
exit 0
