#!/usr/bin/env bash
# Runs in each new workspace. Keep it fast; dev servers belong in run.sh.
set -euo pipefail

# Copy untracked local files (env/secrets) from the root checkout.
if [ -n "${SUPERSET_ROOT_PATH:-}" ] && [ "$SUPERSET_ROOT_PATH" != "$PWD" ]; then
  for f in .env .env.local .env.development .env.development.local; do
    if [ -f "$SUPERSET_ROOT_PATH/$f" ] && [ ! -e "$f" ]; then
      cp "$SUPERSET_ROOT_PATH/$f" "$f"
      echo "copied $f"
    fi
  done
fi

# Install dependencies for whichever ecosystem is present.
if [ -f package.json ]; then
  if   [ -f bun.lockb ] || [ -f bun.lock ]; then bun install
  elif [ -f pnpm-lock.yaml ]; then pnpm install
  elif [ -f yarn.lock ]; then yarn install
  else npm install; fi
fi
if [ -f requirements.txt ]; then
  [ -d .venv ] || python3 -m venv .venv
  .venv/bin/pip install -r requirements.txt
elif [ -f uv.lock ]; then uv sync
fi
[ -f Gemfile ] && bundle install
[ -f go.mod ] && go mod download
exit 0
