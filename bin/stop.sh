#!/usr/bin/env bash
set -euo pipefail
source "$(dirname "$0")/_common.sh"
if is_running; then
  kill "$(cat "$PIDFILE")" && echo "Server dihentikan."
else
  echo "Server tidak sedang jalan."
fi
rm -f "$PIDFILE"
if is_termux && command -v termux-wake-unlock >/dev/null; then termux-wake-unlock; fi
