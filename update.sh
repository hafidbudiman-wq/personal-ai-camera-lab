#!/usr/bin/env bash
# Tarik versi terbaru dari GitHub. Config & token lokal (config/*.env) dan logs/ tidak tersentuh.
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$ROOT"
source bin/_common.sh
WAS_RUNNING=0
is_running && WAS_RUNNING=1
OLD="$(git rev-parse --short HEAD)"
git pull --ff-only
NEW="$(git rev-parse --short HEAD)"
if [[ "$OLD" == "$NEW" ]]; then echo "Sudah versi terbaru ($NEW)."; exit 0; fi
echo "Update $OLD -> $NEW"
git --no-pager log --oneline "$OLD..$NEW"
bash install.sh --yes >/dev/null && echo "install.sh --yes OK"
if [[ $WAS_RUNNING -eq 1 ]]; then
  bash bin/stop.sh && sleep 1 && bash bin/start.sh --bg
fi
