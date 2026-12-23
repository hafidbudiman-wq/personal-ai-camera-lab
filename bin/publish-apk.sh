#!/usr/bin/env bash
# Terbitkan APK rilis ke branch `apk` (CamLab.apk + version.json). Aplikasi membaca version.json untuk tombol Update.
#   bash bin/publish-apk.sh "Catatan versi"
set -euo pipefail
cd "$(dirname "$0")/.."
NOTES="${1:?Tulis catatan versi}"
OUT="$PWD/android/app/build/outputs/apk/release"
[[ -f "$OUT/app-release.apk" ]] || { echo "APK rilis bertanda tangan belum ada (lihat android/README.md)"; exit 1; }
git fetch -q origin apk
TREE="$(mktemp -d)"
trap 'git worktree remove --force "$TREE"' EXIT
git worktree add -q --detach "$TREE" origin/apk
cp "$OUT/app-release.apk" "$TREE/CamLab.apk"
VERSION="$(python3 - "$OUT/output-metadata.json" "$TREE" "$NOTES" <<'PY'
import hashlib, json, pathlib, re, sys
meta, tree, notes = json.load(open(sys.argv[1])), pathlib.Path(sys.argv[2]), sys.argv[3]
e = meta["elements"][0]
old = tree / "version.json"
if old.exists() and json.loads(old.read_text())["versionCode"] >= e["versionCode"]:
    sys.exit("versionCode belum dinaikkan")
sha = hashlib.sha256((tree / "CamLab.apk").read_bytes()).hexdigest()
old.write_text(json.dumps({"versionCode": e["versionCode"], "versionName": e["versionName"], "sha256": sha, "notes": notes},
                          ensure_ascii=False, indent=2) + "\n")
readme = tree / "README.md"
text = re.sub(r"# CamLab APK \S+", "# CamLab APK " + e["versionName"], readme.read_text())
readme.write_text(re.sub(r"SHA-256: `\w+`", f"SHA-256: `{sha}`", text))
print(e["versionName"])
PY
)"
git -C "$TREE" add CamLab.apk version.json README.md
git -C "$TREE" commit -q -m "CamLab APK $VERSION" ${APK_COMMIT_TRAILER:+-m "$APK_COMMIT_TRAILER"}
git -C "$TREE" push -q origin HEAD:apk
echo "CamLab $VERSION terbit."
