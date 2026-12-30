#!/usr/bin/env bash
# Records the SHA-256 of the bundled geo data into tools/cores.sha256.
# Run only after changing the geo tag in tools/cores.txt, then review
# the diff before committing. Engine cores are not pinned here any
# more: they are built from upstream source by tools/build-cores.sh
# and their hashes live in the published cores-manifest.json.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
tmp=$(mktemp -d); trap 'rm -rf "$tmp"' EXIT
read -r repo tag < <(awk '$1 == "geo" { print $2, $3 }' "$ROOT/tools/cores.txt")
[ -n "${tag:-}" ] || { echo "geo is not in tools/cores.txt" >&2; exit 1; }
: > "$tmp/pins"
for dat in geoip.dat geosite.dat; do
  curl -fsSL --retry 3 -o "$tmp/$dat" \
    "https://github.com/$repo/releases/download/$tag/$dat"
  printf '%s  %s\n' "$(sha256sum "$tmp/$dat" | awk '{print $1}')" \
    "$repo/$tag/$dat" >> "$tmp/pins"
done
mv "$tmp/pins" "$ROOT/tools/cores.sha256"
cat "$ROOT/tools/cores.sha256"
