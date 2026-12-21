#!/usr/bin/env bash
# Status singkat server (pakai token dari config, tanpa menampilkannya).
set -euo pipefail
source "$(dirname "$0")/_common.sh"
PORT="$(conf_get CAMLAB_PORT 8080)"
TOKEN="$(conf_get CAMLAB_TOKEN "")"
if is_running; then echo "Proses: jalan (PID $(cat "$PIDFILE"))"; else echo "Proses: tidak jalan"; fi
curl -fsS -H "Authorization: Bearer $TOKEN" "http://127.0.0.1:$PORT/api/status" | "$PY" -m json.tool || echo "Server tidak menjawab di 127.0.0.1:$PORT"
