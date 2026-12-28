#!/usr/bin/env bash
# Records the SHA-256 of every prebuilt Android engine into tools/cores.sha256.
# Run only after changing tools/cores.txt, then review the diff before committing.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
tmp=$(mktemp -d); trap 'rm -rf "$tmp"' EXIT
: > "$tmp/pins"
pin() {
  local name=$1 asset=$2 repo tag
  read -r repo tag < <(awk -v n="$name" '$1 == n { print $2, $3 }' "$ROOT/tools/cores.txt")
  curl -fsSL --retry 3 -o "$tmp/$asset" "https://github.com/$repo/releases/download/$tag/$asset"
  printf '%s  %s\n' "$(sha256sum "$tmp/$asset" | awk '{print $1}')" "$repo/$tag/$asset" >> "$tmp/pins"
  rm "$tmp/$asset"
}
pin zedcore zedcore.aar
for core in tor hev zedscan openconnect; do pin "$core" "$core-android-arm64-v8a.zip"; done
pin aether aether-android-arm64.tar.gz
pin zeptun zeptun-android-jniLibs.zip
pin geo geoip.dat
pin geo geosite.dat
mv "$tmp/pins" "$ROOT/tools/cores.sha256"
cat "$ROOT/tools/cores.sha256"
