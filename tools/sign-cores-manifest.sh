#!/usr/bin/env bash
# Signs cores-manifest.json with Ed25519 and writes the detached
# signature (one line of standard base64, raw 64-byte signature) that
# the app verifies against the public key pinned in
# app/src/main/java/dev/vexa/vpn/core/store/CoreManifestSignature.kt
# (PINNED_PUBLIC_KEY_BASE64).
#
# Usage:
#   CORES_MANIFEST_SIGNING_KEY=<PEM private key> \
#     bash tools/sign-cores-manifest.sh <cores-manifest.json> <out.sig>
#
# The private key comes only from the environment -- in CI, the
# CORES_MANIFEST_SIGNING_KEY GitHub Actions secret (see docs/BUILD.md,
# "Signing the cores manifest"). It is never read from, or written to,
# a file in this repository. Fail closed: no key, a malformed key, a
# non-Ed25519 key, or a key whose public half is not the pinned one
# all exit non-zero before anything is signed or published.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
MANIFEST="${1:-}"
OUT="${2:-}"
[ -n "$MANIFEST" ] && [ -n "$OUT" ] || {
  echo "usage: CORES_MANIFEST_SIGNING_KEY=<PEM> bash tools/sign-cores-manifest.sh <cores-manifest.json> <out.sig>" >&2
  exit 1
}
[ -s "$MANIFEST" ] || { echo "sign-cores-manifest: $MANIFEST is missing or empty" >&2; exit 1; }
command -v openssl >/dev/null 2>&1 || { echo "sign-cores-manifest: openssl is required" >&2; exit 1; }

if [ -z "${CORES_MANIFEST_SIGNING_KEY:-}" ]; then
  echo "::error::CORES_MANIFEST_SIGNING_KEY secret is not set, so cores-manifest.json cannot be signed and nothing will be published. Add it in GitHub: Settings > Secrets and variables > Actions > New repository secret, name CORES_MANIFEST_SIGNING_KEY, value the Ed25519 private key in PEM form. How to generate the key pair and rotate it: docs/BUILD.md (\"Signing the cores manifest\")." >&2
  exit 1
fi

# The pinned public key is read from the app source so the two can
# never silently drift: a secret that does not match it would publish
# a manifest every app rejects.
PINNED_SRC="$ROOT/app/src/main/java/dev/vexa/vpn/core/store/CoreManifestSignature.kt"
pinned=$(sed -n 's/.*PINNED_PUBLIC_KEY_BASE64 = "\([A-Za-z0-9+/=]*\)".*/\1/p' "$PINNED_SRC" | head -n 1)
[ -n "$pinned" ] || { echo "sign-cores-manifest: PINNED_PUBLIC_KEY_BASE64 not found in $PINNED_SRC" >&2; exit 1; }

tmp=$(mktemp -d)
chmod 700 "$tmp"
trap 'rm -rf "$tmp"' EXIT
# Secret may arrive with literal \n escapes (some secret stores flatten
# newlines); normalise to real PEM lines. The key itself is never
# printed.
printf '%s\n' "$CORES_MANIFEST_SIGNING_KEY" | sed 's/\\n/\n/g' > "$tmp/key.pem"
chmod 600 "$tmp/key.pem"
grep -q -- '-----BEGIN PRIVATE KEY-----' "$tmp/key.pem" || {
  echo "::error::CORES_MANIFEST_SIGNING_KEY is not a PEM private key (expected a '-----BEGIN PRIVATE KEY-----' block). See docs/BUILD.md (\"Signing the cores manifest\")." >&2
  exit 1
}
openssl pkey -in "$tmp/key.pem" -noout 2>/dev/null || {
  echo "::error::CORES_MANIFEST_SIGNING_KEY could not be parsed as a private key. See docs/BUILD.md (\"Signing the cores manifest\")." >&2
  exit 1
}
openssl pkey -in "$tmp/key.pem" -text -noout 2>/dev/null | grep -qi 'ED25519' || {
  echo "::error::CORES_MANIFEST_SIGNING_KEY is not an Ed25519 key. Generate one with: openssl genpkey -algorithm ED25519 (docs/BUILD.md)." >&2
  exit 1
}

# Public half of the secret, raw 32 bytes base64 -- the same form the
# app pins. SubjectPublicKeyInfo DER for Ed25519 is a fixed 12-byte
# prefix plus the raw key.
openssl pkey -in "$tmp/key.pem" -pubout -outform DER -out "$tmp/pub.der" 2>/dev/null
actual=$(tail -c 32 "$tmp/pub.der" | openssl base64 -A)
if [ "$actual" != "$pinned" ]; then
  echo "::error::CORES_MANIFEST_SIGNING_KEY does not match the public key pinned in the app (PINNED_PUBLIC_KEY_BASE64 in CoreManifestSignature.kt), so the app would reject this manifest. Either put the matching private key in the secret, or rotate both together (docs/BUILD.md, \"Signing the cores manifest\"). Refusing to sign." >&2
  exit 1
fi

# Sign the exact manifest bytes; the app verifies the same bytes.
openssl pkeyutl -sign -rawin -inkey "$tmp/key.pem" -in "$MANIFEST" -out "$tmp/sig.bin"
[ "$(wc -c < "$tmp/sig.bin" | tr -d ' ')" = "64" ] || {
  echo "sign-cores-manifest: unexpected signature size, refusing to publish" >&2; exit 1; }

# Self-verify before writing anything out.
openssl pkey -in "$tmp/key.pem" -pubout -out "$tmp/pub.pem" 2>/dev/null
openssl pkeyutl -verify -rawin -pubin -inkey "$tmp/pub.pem" \
  -sigfile "$tmp/sig.bin" -in "$MANIFEST" >/dev/null || {
  echo "sign-cores-manifest: signature did not self-verify, refusing to publish" >&2; exit 1; }

{ openssl base64 -A -in "$tmp/sig.bin"; echo; } > "$OUT"
echo "sign-cores-manifest: signed $MANIFEST -> $OUT (Ed25519, pinned key verified)"
