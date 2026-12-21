#!/usr/bin/env bash
# Buat token akses baru (link lama langsung tidak berlaku setelah server di-restart).
set -euo pipefail
source "$(dirname "$0")/_common.sh"
mkdir -p "$ROOT/config"
umask 077
TOKEN="$("$PY" -c 'import secrets; print(secrets.token_urlsafe(32))')"
printf '# Dibuat %s oleh bin/rotate-token.sh. JANGAN di-commit / dibagikan.\nCAMLAB_TOKEN=%s\n' "$(date '+%F %T')" "$TOKEN" >"$SECRET"
chmod 600 "$SECRET"
echo "Token baru tersimpan di config/secret.env."
is_running && echo "Server sedang jalan: restart dulu (bash bin/stop.sh && bash bin/start.sh --bg)." || true
