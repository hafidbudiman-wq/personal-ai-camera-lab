#!/usr/bin/env bash
# Unduh model AI pose (MediaPipe Tasks Vision, lisensi Apache-2.0) SEKALI ke HP kamera.
# Setelah itu halaman Analisa jalan tanpa internet. File diverifikasi sha256.
#   bash bin/fetch-models.sh          # unduh kalau belum ada
#   bash bin/fetch-models.sh --force  # unduh ulang
set -euo pipefail
source "$(dirname "$0")/_common.sh"
cd "$ROOT"
VER="1.5.0"
TGZ_URL="https://registry.npmjs.org/@mediapipe/tasks-vision/-/tasks-vision-$VER.tgz"
TGZ_SHA="a7c5ae711487d0d68b30d8d725d8fd468f89b3573a80d37d22879cab57db1350"
MODEL_URL="https://storage.googleapis.com/mediapipe-models/pose_landmarker/pose_landmarker_lite/float16/1/pose_landmarker_lite.task"
MODEL_SHA="59929e1d1ee95287735ddd833b19cf4ac46d29bc7afddbbf6753c459690d574a"
DEST="camlab/static/vendor/mediapipe"
STAMP="$DEST/.version"
WANT="$VER $MODEL_SHA"

if [[ "${1:-}" != "--force" && -f "$STAMP" && "$(cat "$STAMP")" == "$WANT" ]]; then
  echo "Model pose sudah ada (MediaPipe $VER) — dilewati."
  exit 0
fi
command -v curl >/dev/null || { echo "curl belum ada (pkg install curl)"; exit 1; }
check() { # check FILE SHA
  local got; got="$(sha256sum "$1" | cut -d' ' -f1)"
  [[ "$got" == "$2" ]] || { echo "GAGAL: checksum $1 tidak cocok (unduhan rusak?)"; return 1; }
}
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
echo "Mengunduh MediaPipe Tasks Vision $VER (~19 MB)…"
curl -fL --retry 3 -o "$TMP/tv.tgz" "$TGZ_URL"
check "$TMP/tv.tgz" "$TGZ_SHA"
tar -xzf "$TMP/tv.tgz" -C "$TMP" package/vision_bundle.mjs package/wasm/vision_wasm_internal.js \
  package/wasm/vision_wasm_internal.wasm package/LICENSE
echo "Mengunduh model pose_landmarker_lite (~6 MB)…"
curl -fL --retry 3 -o "$TMP/pose_landmarker_lite.task" "$MODEL_URL"
check "$TMP/pose_landmarker_lite.task" "$MODEL_SHA"
mkdir -p "$DEST"
cp "$TMP/package/vision_bundle.mjs" "$TMP/package/wasm/vision_wasm_internal.js" \
   "$TMP/package/wasm/vision_wasm_internal.wasm" "$TMP/pose_landmarker_lite.task" "$DEST/"
cp "$TMP/package/LICENSE" "$DEST/LICENSE-mediapipe.txt"
echo "$WANT" >"$STAMP"
echo "Model pose siap di $DEST ($(du -sh "$DEST" | cut -f1))."
