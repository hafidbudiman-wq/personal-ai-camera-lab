#!/usr/bin/env bash
# Tampilkan link kamera & viewer (berisi token RAHASIA — jangan dibagikan ke orang lain).
set -euo pipefail
source "$(dirname "$0")/_common.sh"
cd "$ROOT"
PORT="$(conf_get CAMLAB_PORT 8080)"
TOKEN="$(conf_get CAMLAB_TOKEN "")"
[[ -n "$TOKEN" ]] || { echo "Token belum ada. Jalankan: bash install.sh"; exit 1; }
TS_IP="$(conf_get CAMLAB_TAILSCALE_IP "")"
[[ -n "$TS_IP" ]] || TS_IP="$("$PY" -m camlab.netdetect 2>/dev/null || true)"
echo
echo "=== Link CamLab (RAHASIA, berisi token) ==="
echo "Kamera (buka di Chrome HP INI):  http://127.0.0.1:$PORT/camera?token=$TOKEN"
echo "Viewer di HP ini:                http://127.0.0.1:$PORT/viewer?token=$TOKEN"
echo "Analisa gerakan di HP ini:       http://127.0.0.1:$PORT/analisa?token=$TOKEN"
if [[ -n "$TS_IP" ]]; then
  echo "Viewer dari device lain (Tailscale): http://$TS_IP:$PORT/viewer?token=$TOKEN"
  echo "Analisa gerakan dari HP lain (Tailscale): http://$TS_IP:$PORT/analisa?token=$TOKEN"
else
  echo "Viewer via Tailscale: (IP Tailscale belum terdeteksi — nyalakan aplikasi Tailscale)"
fi
echo
if [[ "${1:-}" == --qr* ]] && command -v qrencode >/dev/null && [[ -n "$TS_IP" ]]; then
  PAGE=viewer
  [[ "$1" == "--qr-analisa" ]] && PAGE=analisa
  echo "QR halaman $PAGE (scan dari HP lain yang Tailscale-nya Connected):"
  qrencode -t ANSIUTF8 "http://$TS_IP:$PORT/$PAGE?token=$TOKEN"
fi
if [[ "${1:-}" == "--open" ]] && command -v termux-open-url >/dev/null; then
  termux-open-url "http://127.0.0.1:$PORT/camera?token=$TOKEN"
fi
