#!/usr/bin/env bash
# Ringkasan hasil uji dari log.  Contoh: bash bin/report.sh --last 10m
set -euo pipefail
source "$(dirname "$0")/_common.sh"
cd "$ROOT"
exec "$PY" -m camlab.report "$@"
