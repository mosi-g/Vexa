#!/usr/bin/env bash
# Verifies the geo data that will be packaged (app/geo/geoip.dat and
# app/geo/geosite.dat) against the SHA-256 pins committed in
# tools/cores.sha256 for the geo release named in tools/cores.txt.
#
# tools/get-cores.sh already verifies both files against these pins when
# it fetches them; this check covers a build that packages whatever is
# already sitting in app/geo/ (which is gitignored), and runs in the
# release workflow before Gradle. Fail closed: a missing file, a missing
# pin, or a hash mismatch all exit non-zero.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"

digest() {
  if command -v sha256sum >/dev/null 2>&1; then sha256sum "$1"; else shasum -a 256 "$1"; fi | awk '{print $1}'
}

read -r repo tag < <(awk '$1 == "geo" { print $2, $3 }' "$ROOT/tools/cores.txt")
[ -n "${tag:-}" ] || { echo "check-geo: geo is not in tools/cores.txt" >&2; exit 1; }

for dat in geoip.dat geosite.dat; do
  want=$(awk -v k="$repo/$tag/$dat" '$2 == k { print $1 }' "$ROOT/tools/cores.sha256" 2>/dev/null) || want=""
  [ -n "$want" ] || { echo "check-geo: no pinned hash for $repo/$tag/$dat: run tools/pin-cores.sh" >&2; exit 1; }
  file="$ROOT/app/geo/$dat"
  [ -s "$file" ] || { echo "check-geo: $file is missing or empty: run tools/get-cores.sh android" >&2; exit 1; }
  got=$(digest "$file")
  [ "$got" = "$want" ] || {
    echo "check-geo: app/geo/$dat does not match its pinned hash" >&2
    echo "  pinned: $want  ($repo/$tag/$dat)" >&2
    echo "  actual: $got" >&2
    exit 1
  }
  echo "check-geo: app/geo/$dat OK ($got)"
done
