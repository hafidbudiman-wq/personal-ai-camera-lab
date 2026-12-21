#!/usr/bin/env bash
# Pasang tombol home screen untuk app Termux:Widget (tanpa ketik perintah di Termux).
# Butuh app Termux:Widget dari sumber yang SAMA dengan Termux (GitHub releases / F-Droid).
# Skrip tombol tidak berisi token: token tetap dibaca dari config/ saat dijalankan.
set -euo pipefail
source "$(dirname "$0")/_common.sh"
DIR="$HOME/.shortcuts"
mkdir -p "$DIR"
chmod 700 "$DIR"

make() { # make "Nama Tombol" "isi perintah"
  local f="$DIR/$1"
  cat >"$f" <<SH
#!/data/data/com.termux/files/usr/bin/bash
# Dibuat oleh personal-ai-camera-lab/bin/install-shortcuts.sh
cd "$ROOT" || exit 1
$2
SH
  chmod 700 "$f"
  echo "  + $1"
}
# hapus versi lama supaya nama tombol yang sudah tidak dipakai ikut hilang
rm -f "$DIR"/CamLab\ *

echo "Tombol Termux:Widget di $DIR:"
make "CamLab Kamera" 'bash bin/start.sh --bg >/dev/null 2>&1; sleep 2
bash bin/url.sh --open >/dev/null
echo "Server jalan, kamera dibuka di Chrome. Jangan tutup Chrome."; sleep 2'
make "CamLab Analisa" 'bash bin/start.sh --bg >/dev/null 2>&1; sleep 2
bash bin/url.sh --open-analisa >/dev/null; sleep 1'
make "CamLab QR Analisa" 'bash bin/start.sh --bg >/dev/null 2>&1; sleep 1
bash bin/url.sh --qr-analisa | tail -n +2 | grep -v token=
echo; read -r -p "Scan dari HP analis, lalu tekan Enter untuk tutup… " _'
make "CamLab Stop" 'bash bin/stop.sh; sleep 2'
make "CamLab Update" 'bash update.sh; echo; read -r -p "Selesai. Tekan Enter untuk tutup… " _'
make "CamLab Laporan" 'bash bin/report.sh --last 1h; echo; read -r -p "Tekan Enter untuk tutup… " _'
