#!/usr/bin/env bash
# Verifies the geo data that will be packaged (app/geo/geoip.dat and
# app/geo/geosite.dat) against the SHA-256 pins committed in
# tools/cores.sha256 for the geo release named in tools/cores.txt.
#
# tools/get-cores.sh already verifies both files against these pins when
# it fetches them; this check covers a build that packages whatever is
# already sitting in app/geo/ (which is gitignored), and runs in the
# release workflow before Gradle. It also checks that the pins the app
# itself enforces at download time (GeoPins.kt) still agree with
# tools/cores.txt + tools/cores.sha256, so a geo bump that updates one
# copy and not the other fails here instead of on a user's phone.
# Fail closed: a missing file, a missing pin, or a hash mismatch all
# exit non-zero.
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

# The app pins the same tag+hashes in GeoPins.kt and refuses any geo
# download (or bundled copy) that does not match them. The bundled
# source is FDeghy/Iran-v2ray-rules; if tools/cores.txt ever names a
# different geo repo, GeoPins must gain that source's pins first.
GEOPINS="$ROOT/app/src/main/java/dev/vexa/vpn/data/assets/GeoPins.kt"
[ -f "$GEOPINS" ] || { echo "check-geo: $GEOPINS is missing" >&2; exit 1; }
[ "$repo" = "FDeghy/Iran-v2ray-rules" ] || {
  echo "check-geo: geo repo in tools/cores.txt is $repo, but GeoPins.kt only pins FDeghy/Iran-v2ray-rules; add reviewed pins there first" >&2
  exit 1
}
python3 - "$GEOPINS" "$tag" "$ROOT/tools/cores.sha256" "$repo" <<'PYEOF'
import re, sys
geopins, tag, sums, repo = sys.argv[1:5]
text = open(geopins).read()
pins = {}
for name, pin_tag, sha in re.findall(
    r"GeoAssets\.(GEOIP|GEOSITE)\) to Pin\(\s*tag = \"([^\"]+)\",\s*sha256 = \"([0-9a-f]{64})\"",
    text,
):
    pins[{"GEOIP": "geoip.dat", "GEOSITE": "geosite.dat"}[name]] = (pin_tag, sha)
want = {}
for line in open(sums):
    parts = line.split()
    if len(parts) == 2:
        want[parts[1].rsplit("/", 1)[-1]] = parts[0]
for dat in ("geoip.dat", "geosite.dat"):
    if pins.get(dat) != (tag, want.get(dat)):
        sys.exit(
            f"check-geo: GeoPins.kt pins {dat} as {pins.get(dat)}, but "
            f"tools/cores.txt + tools/cores.sha256 say {(tag, want.get(dat))} "
            f"for {repo}; update GeoPins.kt in the same change"
        )
PYEOF
echo "check-geo: GeoPins.kt agrees with tools/cores.txt + tools/cores.sha256 ($repo $tag)"
