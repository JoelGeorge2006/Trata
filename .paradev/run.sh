#!/usr/bin/env bash
# Launches the dev server on a free port so parallel workspaces don't collide.
set -euo pipefail
mkdir -p .paradev/.state

# Start at 3000 and walk up to the first port nothing is listening on.
port=${PORT:-3000}
while lsof -nP -iTCP:"$port" -sTCP:LISTEN >/dev/null 2>&1; do port=$((port+1)); done
export PORT=$port
echo "Dev server port: $PORT"

echo $$ > .paradev/.state/run.pid   # exec keeps this PID
if [ -f package.json ]; then
  if   [ -f bun.lockb ] || [ -f bun.lock ]; then exec bun run dev
  elif [ -f pnpm-lock.yaml ]; then exec pnpm run dev
  elif [ -f yarn.lock ]; then exec yarn dev
  else exec npm run dev; fi
elif [ -f manage.py ]; then exec python3 manage.py runserver "$PORT"
else echo "No dev server detected; edit .paradev/run.sh"; exit 1; fi
