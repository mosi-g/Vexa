#!/usr/bin/env bash
# Prepares the one thing the APK still bundles: the geo routing data
# (app/geo/geoip.dat + geosite.dat, hash-pinned in tools/cores.sha256).
#
# Every engine core is downloadable now and is built from its own
# upstream source by tools/build-cores.sh, published to the `cores`
# release by .github/workflows/cores.yml. Nothing else is fetched or
# built here, and no core binary may be added back to the APK.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
TARGET="${1:-android}"
if [ "$TARGET" != "android" ]; then
  echo "get-cores.sh: unsupported target '$TARGET' (Android-only fork; only 'android' is supported)" >&2
  exit 1
fi
CACHE="${CORES_CACHE:-$ROOT/build/cores}"

# AAPT2 (Android SDK build-tools) links libicui18n.so.74; newer runner
# images no longer preinstall libicu74, so install it before Gradle runs.
if [ "$(uname -s)" = Linux ] && command -v apt-get >/dev/null 2>&1; then
  if ! ldconfig -p 2>/dev/null | grep -q 'libicui18n\.so\.74'; then
    SUDO=""; [ "$(id -u)" -ne 0 ] && SUDO=sudo
    $SUDO apt-get update -qq
    $SUDO apt-get install -y -qq libicu74 || $SUDO apt-get install -y -qq libicu-dev
  fi
fi

digest() {
  if command -v sha256sum >/dev/null 2>&1; then sha256sum "$1"; else shasum -a 256 "$1"; fi | awk '{print $1}'
}

# Geo data is hash-pinned in this repository (tools/cores.sha256),
# never trusted from a checksum file in the same release as the data.
# Fail closed on a missing pin or mismatch. To update the bundled geo
# data, bump the geo tag in tools/cores.txt, re-run tools/pin-cores.sh,
# and review the hash diff. (The downloadable `geo` core in the cores
# release tracks the latest upstream release separately.)
read -r repo tag < <(awk '$1 == "geo" { print $2, $3 }' "$ROOT/tools/cores.txt")
[ -n "${tag:-}" ] || { echo "geo is not in tools/cores.txt" >&2; exit 1; }

mkdir -p "$ROOT/app/geo" "$CACHE/geo/$tag"
for dat in geoip.dat geosite.dat; do
  want=$(awk -v k="$repo/$tag/$dat" '$2 == k { print $1 }' "$ROOT/tools/cores.sha256" 2>/dev/null) || want=""
  [ -n "$want" ] || { echo "no pinned hash for $repo/$tag/$dat: run tools/pin-cores.sh" >&2; exit 1; }
  # The committed copy is already hash-pinned; use it when it matches
  # instead of re-downloading (upstream assets can change under a tag).
  if [ -f "$ROOT/app/geo/$dat" ] && [ "$(digest "$ROOT/app/geo/$dat")" = "$want" ]; then
    echo "geo: using committed $dat (matches pin)"
    continue
  fi
  src="$CACHE/geo/$tag/$dat"
  if [ ! -s "$src" ] || [ "$(digest "$src")" != "$want" ]; then
    curl -fsSL --retry 3 -o "$src" \
      "https://github.com/$repo/releases/download/$tag/$dat"
  fi
  [ "$(digest "$src")" = "$want" ] || {
    echo "$dat from $repo $tag does not match its pinned checksum" >&2; exit 1; }
  cp "$src" "$ROOT/app/geo/$dat"
  echo "geo: $dat from $repo $tag (pin verified)"
done
printf '%s\n' "$repo" > "$ROOT/app/geo/geo.source"
echo "geo data for $TARGET is in place (cores are downloaded separately; see tools/build-cores.sh)"
