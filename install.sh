#!/usr/bin/env bash
# Personal AI Camera Lab V0.1 — installer untuk HP Android (Termux dari F-Droid).
# Aman dijalankan berulang. Tidak butuh root. Tidak membuka port ke publik.
#
#   bash install.sh            # instal / perbaiki (interaktif)
#   bash install.sh --yes      # tanpa pertanyaan (pakai nilai default/deteksi)
#   bash install.sh --boot     # + auto-start server saat HP nyala (butuh app Termux:Boot)
#   bash install.sh --rotate-token   # paksa buat token akses baru
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$ROOT"
source bin/_common.sh

YES=0; BOOT=0; ROTATE=0
for a in "$@"; do
  case "$a" in
    --yes|-y) YES=1 ;;
    --boot) BOOT=1 ;;
    --rotate-token) ROTATE=1 ;;
    *) echo "Opsi tidak dikenal: $a"; exit 2 ;;
  esac
done
ask() { # ask "Pertanyaan" default -> echo jawaban
  local ans=""
  if [[ $YES -eq 1 || ! -t 0 ]]; then echo "$2"; return; fi
  read -r -p "$1 [$2]: " ans </dev/tty || true
  echo "${ans:-$2}"
}

echo "== 1/5 Paket sistem =="
if is_termux; then
  # upgrade penuh dulu: paket setengah-upgrade bikin error "libcrypto.so... not found"
  export DEBIAN_FRONTEND=noninteractive
  APT_OPTS=(-o Dpkg::Options::=--force-confdef -o Dpkg::Options::=--force-confold)
  # mirror yang lagi sinkron bisa bikin "pkg update" gagal sebagian: jangan langsung berhenti
  apt-get update || echo "PERINGATAN: sebagian index gagal diunduh (mirror sedang sinkron?) — lanjut."
  apt-get -y "${APT_OPTS[@]}" upgrade
  # --no-install-recommends: tanpa ini python ikut menarik clang/llvm/X11 (~660 MB)
  apt-get install -y --no-install-recommends "${APT_OPTS[@]}" python git curl termux-api termux-tools
  # libqrencode = perintah qrencode (opsional, untuk QR link viewer)
  apt-get install -y --no-install-recommends libqrencode || true
else
  echo "Bukan Termux — lewati pkg install (mode uji di PC/Linux)."
fi
PY="$(command -v python3 || command -v python)"
"$PY" - <<'PYEOF'
import sys
if sys.version_info < (3, 8):
    sys.exit("Butuh Python >= 3.8")
print("Python", sys.version.split()[0], "OK — tidak perlu pip/venv (hanya standard library)")
PYEOF

echo "== 2/5 Folder & token akses =="
mkdir -p config logs
chmod 700 config logs
if [[ $ROTATE -eq 1 || ! -s config/secret.env ]] || ! grep -q '^CAMLAB_TOKEN=.\{24,\}' config/secret.env; then
  bash bin/rotate-token.sh
else
  echo "Token sudah ada (config/secret.env) — tidak diubah."
fi

echo "== 3/5 Konfigurasi =="
if [[ ! -f config/camera-lab.env ]]; then
  cp config/camera-lab.example.env config/camera-lab.env
  DEFAULT_NAME="$(getprop ro.product.model 2>/dev/null | tr ' ' '-' || true)"
  NAME="$(ask "Nama HP ini (untuk log/viewer)" "${DEFAULT_NAME:-hp-kamera}")"
  sed -i "s|^CAMLAB_DEVICE_NAME=.*|CAMLAB_DEVICE_NAME=${NAME//|/-}|" config/camera-lab.env
fi
chmod 600 config/camera-lab.env
CUR_TS="$(conf_get CAMLAB_TAILSCALE_IP "")"
DET_TS="$("$PY" -m camlab.netdetect 2>/dev/null || true)"
if [[ -z "$CUR_TS" ]]; then
  if [[ -n "$DET_TS" ]]; then echo "Tailscale terdeteksi: $DET_TS"; else
    echo "Tailscale belum terdeteksi (app Tailscale belum Connected?). Boleh dikosongkan, server akan coba deteksi tiap 15 dtk."; fi
  TS="$(ask "IP Tailscale HP ini (100.x.y.z, kosong = deteksi otomatis)" "$DET_TS")"
  if [[ -n "$TS" ]]; then
    if ! "$PY" -c "import sys; from camlab.netdetect import is_tailscale_range as t; sys.exit(0 if t(sys.argv[1]) else 1)" "$TS"; then
      echo "PERINGATAN: $TS bukan IP Tailscale (100.64.0.0/10). Tidak disimpan."; TS=""
    fi
  fi
  sed -i "s|^CAMLAB_TAILSCALE_IP=.*|CAMLAB_TAILSCALE_IP=$TS|" config/camera-lab.env
fi
"$PY" -m camlab --check
# Model AI pose untuk halaman Analisa (~20 MB, sekali saja). Gagal = fitur lain tetap jalan.
bash bin/fetch-models.sh || echo "PERINGATAN: model pose gagal diunduh. Coba lagi nanti: bash bin/fetch-models.sh"

# Tombol home screen (app Termux:Widget): tanpa ketik perintah
if is_termux; then bash bin/install-shortcuts.sh || echo "PERINGATAN: tombol Termux:Widget gagal dipasang."; fi

echo "== 4/5 Auto-start saat boot (opsional) =="
if [[ $BOOT -eq 1 ]] && is_termux; then
  mkdir -p ~/.termux/boot
  cat >~/.termux/boot/10-camera-lab.sh <<BOOTEOF
#!/data/data/com.termux/files/usr/bin/sh
# Dibuat oleh personal-ai-camera-lab/install.sh --boot
termux-wake-lock
cd "$ROOT" && bash bin/start.sh --bg >>logs/boot.log 2>&1
BOOTEOF
  chmod 700 ~/.termux/boot/10-camera-lab.sh
  echo "Boot script dipasang: ~/.termux/boot/10-camera-lab.sh"
  echo "Catatan: halaman kamera Chrome TETAP harus dibuka manual setelah reboot (batasan arsitektur A)."
else
  echo "Dilewati (pakai --boot jika mau; butuh app Termux:Boot dari F-Droid & dibuka sekali)."
fi

echo "== 5/5 Selesai =="
echo "Mulai server:  bash bin/start.sh        (atau --bg untuk background)"
echo "Lihat link:    bash bin/url.sh"
echo "Analisa gerak: bash bin/url.sh --qr-analisa   (scan dari HP analis)"
echo "Update kode:   bash update.sh"
echo "Ringkasan uji: bash bin/report.sh --last 10m"
