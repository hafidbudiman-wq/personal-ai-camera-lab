#!/usr/bin/env bash
# Jalankan server.  bash bin/start.sh        -> di depan (lihat log langsung, Ctrl+C untuk stop)
#                   bash bin/start.sh --bg   -> di background (log di logs/camlab.log)
set -euo pipefail
source "$(dirname "$0")/_common.sh"
cd "$ROOT"
if is_running; then echo "Server sudah jalan (PID $(cat "$PIDFILE")). Stop dulu: bash bin/stop.sh"; exit 0; fi
"$PY" -m camlab --check
if is_termux && command -v termux-wake-lock >/dev/null; then
  termux-wake-lock && echo "termux-wake-lock aktif (CPU tidak tidur saat layar mati)"
fi
mkdir -p logs
if [[ "${1:-}" == "--bg" ]]; then
  # setsid (kalau ada): server lepas dari sesi terminal, jadi tidak ikut mati saat
  # jendela Termux / tombol Termux:Widget ditutup
  SETSID=""; command -v setsid >/dev/null && SETSID=setsid
  $SETSID nohup "$PY" -m camlab >>logs/stdout.log 2>&1 &
  echo $! >"$PIDFILE"
  sleep 1
  is_running && echo "Server jalan di background (PID $(cat "$PIDFILE"))." || { echo "Gagal start, cek logs/stdout.log"; exit 1; }
  bash "$ROOT/bin/url.sh"
else
  bash "$ROOT/bin/url.sh"
  echo "Server jalan di depan. Ctrl+C untuk stop."
  echo $$ >"$PIDFILE"
  exec "$PY" -m camlab
fi
