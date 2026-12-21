# shellcheck shell=bash
# Dipakai oleh skrip lain di bin/. Jangan dijalankan langsung.
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
CONF="$ROOT/config/camera-lab.env"
SECRET="$ROOT/config/secret.env"
PIDFILE="$ROOT/logs/server.pid"
PY="${PYTHON:-python3}"
command -v "$PY" >/dev/null 2>&1 || PY=python
is_termux() { [[ "${PREFIX:-}" == *com.termux* ]]; }
conf_get() { # conf_get KEY DEFAULT
  local v=""
  for f in "$CONF" "$SECRET"; do
    [[ -f "$f" ]] && v="$(grep -E "^$1=" "$f" | tail -n1 | cut -d= -f2- || true)" && [[ -n "$v" ]] && break
  done
  echo "${v:-$2}"
}
is_running() { [[ -f "$PIDFILE" ]] && kill -0 "$(cat "$PIDFILE")" 2>/dev/null; }
