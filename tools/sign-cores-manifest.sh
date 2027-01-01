#!/usr/bin/env bash
# Signs cores-manifest.json with Ed25519 and writes the detached
# signature file the app verifies against the public keys pinned in
# app/src/main/java/dev/vexa/vpn/core/store/CoreManifestSignature.kt
# (PINNED_PUBLIC_KEY_BASE64 / PINNED_PUBLIC_KEY_2_BASE64).
#
# Two-key overlap: CORES_MANIFEST_SIGNING_KEY (keyId vexa-cores-1)
# and/or CORES_MANIFEST_SIGNING_KEY_2 (keyId vexa-cores-2) may be set.
#   - key 1 only: legacy form, one base64 line (older apps read it).
#   - key 2 present (alone or with key 1): envelope form, one
#     "keyId=<id> sig=<base64>" line per key. Only apps that pin both
#     keys read this, so add the second secret only after such an app
#     has shipped (docs/BUILD.md, "Signing the cores manifest").
#
# Usage:
#   CORES_MANIFEST_SIGNING_KEY=<PEM> [CORES_MANIFEST_SIGNING_KEY_2=<PEM>] \
#     bash tools/sign-cores-manifest.sh <cores-manifest.json> <out.sig>
#
# Private keys come only from the environment -- in CI, the GitHub
# Actions secrets. Never read from, or written to, a file in this
# repository. Fail closed: no key, a malformed key, a non-Ed25519
# key, or a key whose public half is not its pinned one all exit
# non-zero before anything is signed or published.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
MANIFEST="${1:-}"
OUT="${2:-}"
[ -n "$MANIFEST" ] && [ -n "$OUT" ] || {
  echo "usage: CORES_MANIFEST_SIGNING_KEY=<PEM> [CORES_MANIFEST_SIGNING_KEY_2=<PEM>] bash tools/sign-cores-manifest.sh <cores-manifest.json> <out.sig>" >&2
  exit 1
}
[ -s "$MANIFEST" ] || { echo "sign-cores-manifest: $MANIFEST is missing or empty" >&2; exit 1; }
command -v openssl >/dev/null 2>&1 || { echo "sign-cores-manifest: openssl is required" >&2; exit 1; }

if [ -z "${CORES_MANIFEST_SIGNING_KEY:-}" ] && [ -z "${CORES_MANIFEST_SIGNING_KEY_2:-}" ]; then
  echo "::error::Neither CORES_MANIFEST_SIGNING_KEY nor CORES_MANIFEST_SIGNING_KEY_2 is set, so cores-manifest.json cannot be signed and nothing will be published. Add one in GitHub: Settings > Secrets and variables > Actions > New repository secret, value the Ed25519 private key in PEM form. How to generate the key pair and rotate it: docs/BUILD.md (\"Signing the cores manifest\")." >&2
  exit 1
fi

# The pinned public keys are read from the app source so the two can
# never silently drift: a secret that does not match its pin would
# publish a manifest every app rejects.
PINNED_SRC="$ROOT/app/src/main/java/dev/vexa/vpn/core/store/CoreManifestSignature.kt"
pinned1=$(sed -n 's/.*PINNED_PUBLIC_KEY_BASE64 = "\([A-Za-z0-9+/=]*\)".*/\1/p' "$PINNED_SRC" | head -n 1)
pinned2=$(sed -n 's/.*PINNED_PUBLIC_KEY_2_BASE64 = "\([A-Za-z0-9+/=]*\)".*/\1/p' "$PINNED_SRC" | head -n 1)
[ -n "$pinned1" ] && [ -n "$pinned2" ] || { echo "sign-cores-manifest: pinned public keys not found in $PINNED_SRC" >&2; exit 1; }

tmp=$(mktemp -d)
chmod 700 "$tmp"
trap 'rm -rf "$tmp"' EXIT

# sign_one <env-value> <pinned-public-base64> <label> ; prints the
# base64 signature on stdout. The key itself is never printed.
sign_one() {
  local value="$1" pinned="$2" label="$3"
  # Secret may arrive with literal \n escapes; normalise to PEM.
  printf '%s\n' "$value" | sed 's/\\n/\n/g' > "$tmp/key.pem"
  chmod 600 "$tmp/key.pem"
  grep -q -- '-----BEGIN PRIVATE KEY-----' "$tmp/key.pem" || {
    echo "::error::$label is not a PEM private key (expected a '-----BEGIN PRIVATE KEY-----' block). See docs/BUILD.md (\"Signing the cores manifest\")." >&2
    exit 1
  }
  openssl pkey -in "$tmp/key.pem" -noout 2>/dev/null || {
    echo "::error::$label could not be parsed as a private key. See docs/BUILD.md (\"Signing the cores manifest\")." >&2
    exit 1
  }
  openssl pkey -in "$tmp/key.pem" -text -noout 2>/dev/null | grep -qi 'ED25519' || {
    echo "::error::$label is not an Ed25519 key. Generate one with: openssl genpkey -algorithm ED25519 (docs/BUILD.md)." >&2
    exit 1
  }
  # Public half, raw 32 bytes base64 -- the form the app pins.
  openssl pkey -in "$tmp/key.pem" -pubout -outform DER -out "$tmp/pub.der" 2>/dev/null
  local actual
  actual=$(tail -c 32 "$tmp/pub.der" | openssl base64 -A)
  if [ "$actual" != "$pinned" ]; then
    echo "::error::$label does not match its public key pinned in the app (CoreManifestSignature.kt), so the app would reject this manifest. Either put the matching private key in the secret, or rotate both together (docs/BUILD.md, \"Signing the cores manifest\"). Refusing to sign." >&2
    exit 1
  fi
  openssl pkeyutl -sign -rawin -inkey "$tmp/key.pem" -in "$MANIFEST" -out "$tmp/sig.bin"
  [ "$(wc -c < "$tmp/sig.bin" | tr -d ' ')" = "64" ] || {
    echo "sign-cores-manifest: unexpected signature size, refusing to publish" >&2; exit 1; }
  openssl pkey -in "$tmp/key.pem" -pubout -out "$tmp/pub.pem" 2>/dev/null
  openssl pkeyutl -verify -rawin -pubin -inkey "$tmp/pub.pem" \
    -sigfile "$tmp/sig.bin" -in "$MANIFEST" >/dev/null || {
    echo "sign-cores-manifest: signature did not self-verify, refusing to publish" >&2; exit 1; }
  openssl base64 -A -in "$tmp/sig.bin"
  echo
}

: > "$tmp/out.sig"
if [ -n "${CORES_MANIFEST_SIGNING_KEY_2:-}" ]; then
  # Envelope form (key 2 present): one labelled line per key.
  if [ -n "${CORES_MANIFEST_SIGNING_KEY:-}" ]; then
    sig1=$(sign_one "$CORES_MANIFEST_SIGNING_KEY" "$pinned1" "CORES_MANIFEST_SIGNING_KEY")
    printf 'keyId=vexa-cores-1 sig=%s\n' "$sig1" >> "$tmp/out.sig"
  fi
  sig2=$(sign_one "$CORES_MANIFEST_SIGNING_KEY_2" "$pinned2" "CORES_MANIFEST_SIGNING_KEY_2")
  printf 'keyId=vexa-cores-2 sig=%s\n' "$sig2" >> "$tmp/out.sig"
else
  # Legacy form: exactly one base64 line, readable by older apps.
  sign_one "$CORES_MANIFEST_SIGNING_KEY" "$pinned1" "CORES_MANIFEST_SIGNING_KEY" > "$tmp/out.sig"
fi
cp "$tmp/out.sig" "$OUT"
echo "sign-cores-manifest: signed $MANIFEST -> $OUT (Ed25519, pinned key(s) verified)"
