# Vexa cores

Downloadable engine cores for Vexa (android/arm64-v8a and
armeabi-v7a; Aether is arm64-only) are
**not** kept in this source tree and are never bundled in the APK.
Each core is built in CI from its own upstream source by
`tools/build-cores.sh` and published by the `cores-update` workflow
as assets of the `cores` GitHub release, together with one signed
manifest per ABI (`cores-manifest.json` for arm64-v8a,
`cores-manifest-armeabi-v7a.json` for armeabi-v7a, each with a
detached Ed25519 `<manifest>.sig`). The app fetches only its own
ABI's manifest. Only the latest build of each core is kept.

The app downloads the manifest, its signature, and the cores it needs
from that release. It verifies the manifest signature against the
public key pinned in the app (an unsigned or wrongly signed manifest
is refused, and no core is downloaded from it), then verifies each
core's SHA-256 and size from the manifest before installing. The
signing private key exists only as the `CORES_MANIFEST_SIGNING_KEY`
GitHub Actions secret; without it the workflow stops and publishes
nothing. See `docs/BUILD.md` ("Signing the cores manifest") for
putting the secret in place and for key generation/rotation. The
repository must be public for the app to download without
authentication.

Based on ZedSecure by CluvexStudio (AGPL-3.0); see README and NOTICE.
