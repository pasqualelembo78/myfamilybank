#!/usr/bin/env bash
# Avvia il backend MyFamilyBank in sessione separata (detached).
set -u
cd "$(dirname "$0")"

PORT="${BANK_BACKEND_PORT:-5110}"
HOST="${BANK_BACKEND_HOST:-0.0.0.0}"
LOG="${BANK_LOG:-/tmp/myfamilybank_backend.log}"
PY="${BANK_BACKEND_PYTHON:-python3}"

if [ -x "./venv/bin/python3" ]; then
    PY="$PWD/venv/bin/python3"
fi

exec setsid "$PY" -m uvicorn app:app \
    --host "$HOST" --port "$PORT" \
    --log-level info \
    >"$LOG" 2>&1 </dev/null
