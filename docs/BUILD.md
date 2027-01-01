# Building and testing Vexa

## Clean build (no caches)

CI runs this weekly and on demand in `.github/workflows/clean-build.yml`
(setup-gradle caching disabled, fresh `GRADLE_USER_HOME`, `--no-build-cache
--no-configuration-cache`). Local equivalent, from a fresh checkout:

```sh
bash tools/get-cores.sh android   # geo data only; cores are downloadable
GRADLE_USER_HOME="$(mktemp -d)" ./gradlew --no-daemon --no-build-cache \
  --no-configuration-cache clean :app:assembleDebug \
  :app:compileDebugAndroidTestKotlin :shared:testAndroidHostTest
```

The throwaway `GRADLE_USER_HOME` is what makes it truly clean: the wrapper
distribution, dependency cache, daemon state and build cache all start
empty, so nothing can be silently reused from a previous build. The debug
APKs land at `app/build/outputs/apk/debug/app-arm64-v8a-debug.apk`
and `app-armeabi-v7a-debug.apk` (both ABI splits, as always). Without a local `app/debug.keystore`, AGP's
default debug signing applies; CI generates an ephemeral keystore per run
instead of keeping one in the repo.

## Cores (downloadable, built from upstream source)

No engine core is bundled in the APK; only the geo routing data is
(`tools/get-cores.sh android`, hash-pinned). Every core -- Xray
(XTLS/Xray-core), sing-box (SagerNet/sing-box), Tor (torproject.org),
Geph, Lantern/radiance, Aether, OpenConnect, hev-socks5-tunnel,
zeptun, Rakhsh (vendored `native/`), dnscore/CottenDNS and the geo
data -- is built for android/arm64-v8a AND armeabi-v7a
(`CORES_ABI=armeabi-v7a`; Aether is arm64-only and excluded from
the 32-bit set) from its own upstream source
by `tools/build-cores.sh` and published as one zip per core per ABI
plus one signed manifest per ABI (`cores-manifest.json` /
`cores-manifest-armeabi-v7a.json`, each with a detached Ed25519
`<manifest>.sig`; the app fetches only its own ABI's manifest) to the
`cores` release by `.github/workflows/cores.yml`. That workflow runs
weekly and on demand, compares the latest upstream version of each
core with the published manifest, and publishes nothing when nothing
is newer (`force` input rebuilds anyway).

```sh
bash tools/build-cores.sh --list          # core ids (arm64-v8a)
CORES_ABI=armeabi-v7a bash tools/build-cores.sh --list   # 32-bit set (no aether)
bash tools/build-cores.sh --resolve       # latest upstream versions, no build
bash tools/build-cores.sh xray geo        # build a subset into build/cores-dist/
```

## Signing the cores manifest (Ed25519)

`cores-manifest.json` carries the SHA-256 of every core zip, so the
manifest itself is signed: the `cores-update` workflow publishes a
detached Ed25519 signature of the exact manifest bytes next to it as
`cores-manifest.json.sig` (one line of standard base64, the raw
64-byte signature), made by `tools/sign-cores-manifest.sh` in the
publish job. The app verifies it against the public key pinned in
`app/src/main/java/dev/vexa/vpn/core/store/CoreManifestSignature.kt`
(`PINNED_PUBLIC_KEY_BASE64`, currently
`0VMSR9jsjOw299uNJdy6M4GtqpfZjCX500IY5dh+XC8=`) before parsing,
caching, or downloading anything from the manifest, and it applies
the same check to its cached copy (`catalog.json` +
`catalog.json.sig`). An unsigned or wrongly signed manifest is
refused and no core is downloaded from it — there is no fallback.
Cores already installed keep working; only new downloads/updates
need a signed manifest.

Two keys are pinned during the rotation overlap
(`PINNED_PUBLIC_KEY_BASE64` = `vexa-cores-1`,
`PINNED_PUBLIC_KEY_2_BASE64` = `vexa-cores-2`, currently
`dAfc2E7eInh9evlf+HI428Mdht3BeJhqjEpd40pNxJ0=`): a manifest signed by either key, or by both, verifies.
The private keys exist **only** as the GitHub Actions secrets
`CORES_MANIFEST_SIGNING_KEY` and `CORES_MANIFEST_SIGNING_KEY_2`.
They are never committed, never in the APK, and never in a release.
With neither secret the workflow stops in its first job and
publishes nothing; with a secret whose public half is not its
pinned key, the sign step fails before anything is uploaded. Only
the publish job (and the presence-only first job) ever see the
secrets — the check/build jobs that run upstream build code do not.

Signature file forms: key 1 alone writes the legacy one-line
base64 `.sig` (older apps read it). Once the second secret is
present the file becomes an envelope, one
`keyId=<id> sig=<base64>` line per key — only apps pinning both
keys read that, so the order matters: **ship the two-key app
first, then add `CORES_MANIFEST_SIGNING_KEY_2`**, let dual-signed
manifests publish for an overlap window, and only then retire
key 1 (remove its secret; a later app release drops its pin).
Retiring a key before the overlap ships bricks core downloads
for every app that only trusts that key.

Inside the signed manifest, `sequence` (monotonic, stamped by
build-cores.sh) refuses rolled-back manifests once a newer one
was accepted, and `minSecureVersion` (lowest allowed app
versionCode, 0 = any; stamp via
`CORES_MANIFEST_MIN_SECURE_VERSION`) can force an app upgrade
before new cores download. Both are covered by the signature.

### Putting the secrets in place (maintainer, once each)

1. Open the repository on GitHub → **Settings → Secrets and
   variables → Actions → New repository secret**.
2. Name: `CORES_MANIFEST_SIGNING_KEY` (and, after the two-key app
   ships, `CORES_MANIFEST_SIGNING_KEY_2`).
3. Value: the whole Ed25519 private key in PEM form, including the
   `-----BEGIN PRIVATE KEY-----` and `-----END PRIVATE KEY-----`
   lines.
4. Run **Actions → cores-update → Run workflow** with `force`
   checked once, so the current cores are republished with a signed
   manifest. Until that run succeeds, the app refuses core downloads
   (by design); already-installed cores are unaffected.

### Generating a key pair (first setup or rotation)

```sh
openssl genpkey -algorithm ED25519 -out cores-manifest-signing-key.pem
chmod 600 cores-manifest-signing-key.pem
# Public half, raw 32 bytes base64 -- the form the app pins:
openssl pkey -in cores-manifest-signing-key.pem -pubout -outform DER \
  | tail -c 32 | openssl base64 -A; echo
```

Keep the `.pem` file out of the repository (it is the secret value;
delete the local copy once the secret is stored, or keep it in a
password manager). To rotate beyond the current overlap: generate
a new pair into the *other* slot, ship an app pinning it alongside
the live key, add its secret, dual-sign for a window, then retire
the old slot as above. If a private key is ever exposed, treat it
as compromised and rotate exactly this way; there is no revocation
list, the pins in the shipped app are the trust anchor.

## Geo data pins (SHA-256)

Downloadable geo data (`geoip.dat` / `geosite.dat`, Settings ›
Assets and the automatic refresh) is verified against SHA-256 pins
in the app source (`app/src/main/java/dev/vexa/vpn/data/assets/GeoPins.kt`),
never against a checksum fetched from the same release as the data.
A download is made only for a pinned (source, file) pair, from the
exact pinned release tag (never `latest`), and the bytes are
accepted only when their SHA-256 equals the pin; a mismatch deletes
the download and keeps the file already on the device. The bundled
copy in the APK is held to the same pin when it is seeded. Sources
without a reviewed pin (currently Loyalsoldier and Runetfreedom)
are refused before any network request; the bundled FDeghy data and
hand-imported files keep working. Geo files inside a core zip (for
example Tor's `geoip`/`geoip6`) are covered by that zip's SHA-256 in
the signed cores manifest instead.

Updating the geo data is one reviewed change: bump the geo tag in
`tools/cores.txt`, run `tools/pin-cores.sh`, review the hash diff in
`tools/cores.sha256`, copy the new tag and hashes into `GeoPins.kt`,
and refresh `app/geo/` with `tools/get-cores.sh android`.
`tools/check-geo.sh` (run by the release workflow) fails if
`GeoPins.kt`, `tools/cores.txt`/`tools/cores.sha256`, and the
packaged `app/geo/` files disagree. Adding a pin for another source
is the same review: choose an exact release tag, hash its
`geoip.dat`/`geosite.dat` from a copy you trust, and add both
entries to `GeoPins.kt` — never copy a hash from an unverified
download. The trade-off is deliberate: new geo data reaches users
with an app update that carries the new pin, not silently from
`latest`.

## Instrumentation tests and the arm64 APK

Tests live in `app/src/androidTest/` (launch smoke, onboarding-skip flow,
package/manifest contract). They need no network, account, server config or
VPN consent, and deliberately never tap Connect.

The problem: Vexa ships **ARM split APKs only** (arm64-v8a + armeabi-v7a), while GitHub-hosted
CI runners are x86_64 and their Android emulator needs an x86_64 system
image. An x86_64 emulator cannot install the arm64 APK
(`INSTALL_FAILED_NO_MATCHING_ABIS`), and there is no GitHub-hosted arm64
Android emulator with guaranteed KVM to run it on instead. (x86_64 images
with ARM binary translation exist, but relying on translated native VPN
cores in CI would be slow and flaky, and is not what these tests check.)

The workable approach, wired in `.github/workflows/instrumentation.yml`:

```sh
./gradlew -Pvexa.emulatorTest=true :app:connectedDebugAndroidTest
```

`-Pvexa.emulatorTest=true` (see `app/build.gradle.kts`) builds a test-only
universal APK: ABI splits off and **no native `.so` packaged at all**. That
installs and runs on the x86_64 emulator because the app loads every engine
library lazily on connect, never at launch — so the real Compose UI,
onboarding and manifest are exercised, just without VPN cores. The workflow
verifies the APK contains no `.so` before booting the emulator (driven
directly with `sdkmanager`/`avdmanager`/`emulator`/`adb`, no third-party
action), then `connectedDebugAndroidTest` installs app + test APKs and runs
the suite. `check.yml` additionally compiles the tests
(`:app:compileDebugAndroidTestKotlin`) on every PR.

Limits, honestly:

- This proves launch/UI/manifest health, **not** native or VPN behaviour.
  For that, attach a real arm64 device and run without the property:
  `./gradlew :app:connectedDebugAndroidTest`
- Never ship or sideload an `emulatorTest` build: it has no VPN cores.
- Test assertions use the English strings; the CI emulator is en-US.

## Dependency audit

Scope: `gradle/libs.versions.toml` plus the module build files, reviewed
against known-vulnerable ranges from maintainer knowledge (no network scan
was run for this note; confidence is labelled per row). Several pins
(AGP 9.3.2, Kotlin 2.4.21, Compose BOM 2026.09.00, Gradle 9.7.1) are newer
than what this audit can independently verify — CI resolving and building
them is the evidence they exist; their vulnerability status is "none known"
at low confidence rather than confirmed clean.

| Dependency | Pinned | Finding | Confidence |
|---|---|---|---|
| BouncyCastle `bcprov-jdk18on` | 1.85.2 | Well past the 1.7x releases with published CVEs; no action | High |
| JUnit 4 | 4.13.2 | Latest 4.x; the known TemporaryFolder CVE (CVE-2020-15250) affects < 4.13.1. Test-only | High |
| SnakeYAML Engine / KMP | 2.10 / 4.0.1 | Not the `org.yaml:snakeyaml` artifact hit by CVE-2022-1471 (< 2.0); no known CVE for the engine line | Medium |
| ZXing core | 3.5.3 | No known CVE, but the newest release this audit knows of is old; watch for a maintained successor | Medium |
| JSch (mwiede fork) | 2.27.7 | Maintained fork, recent; the abandoned jcraft original is not used | Medium |
| JNA | 5.19.1 | Recent; no known CVE | Medium |
| Coil, coroutines, serialization | 3.6.0 / 1.11.0 / 1.11.0 | Recent; no known CVE | Medium |
| AndroidX (core-ktx, activity, lifecycle, camera, datastore, navigation3, splashscreen) | 1.19.0 / 1.13.0 / 2.11.0 / 1.5.3 / 1.2.1 / 1.1.7 / 1.2.0 | Current-or-newer; no known CVE | Medium |
| Material3 (Android + multiplatform) | 1.5.0-beta01 / 1.12.0-alpha03 | **Pre-release versions in production builds** — API/behaviour churn risk, not a known CVE; move to stable when available | High |
| Small third-party (backdrop, reorderable, material-kolor, compose-native-tray) | 2.0.1 / 3.1.0 / 5.0.1 / 1.3.3 | No known CVEs; thin audit history is itself the risk | Low |
| Test stack (espresso, runner/rules, androidx-junit, Robolectric) | 3.7.0 / 1.7.0 / 1.3.0 / 4.16.1 | Current; test-only exposure | Medium |
| Gradle wrapper | 9.7.1 | `gradle-wrapper.properties` has **no `distributionSha256Sum`** — add one (below) | High |
| Transitive dependencies | — | Not audited here and not locked: no `gradle.lockfile`, no `gradle/verification-metadata.xml` | High |

No version bumps were made from this audit: everything pinned is already at
or ahead of the newest release this audit can vouch for, and bumping
matched sets (AGP/Kotlin/Compose) blind would risk the build for no known
security gain.

Ongoing coverage instead of a one-off scan:

- **Dependabot** (`.github/dependabot.yml`) proposes Gradle and
  GitHub-Actions updates weekly, including security updates; it also keeps
  the SHA-pinned action revisions current. Review proposals — do not
  auto-merge matched-set bumps.
- **Dependency report**: `clean-build.yml` uploads
  `:app:dependencies --configuration releaseRuntimeClasspath` weekly as the
  `Vexa-dependency-report` artifact. Locally:
  `./gradlew :app:dependencies --configuration releaseRuntimeClasspath`
- **OWASP dependency-check** was considered and not added: it needs an NVD
  API key and downloads a multi-GB vulnerability database per run, which is
  heavy for what Dependabot's alerts already cover. Revisit if a compliance
  requirement appears.

Remaining hardening steps (need a machine that can run Gradle; review the
resulting diff before committing):

```sh
# 1. Pin the Gradle distribution checksum in gradle-wrapper.properties
./gradlew wrapper --gradle-version 9.7.1 --distribution-type bin
#    (verify distributionSha256Sum was written; if not, add it from the
#     official checksum for the 9.7.1 bin distribution)

# 2. Generate dependency verification metadata, then review every entry
./gradlew --write-verification-metadata sha256 \
  :app:assembleDebug :shared:testAndroidHostTest
#    commits gradle/verification-metadata.xml; expect to add trusted
#    artifacts for plugin-portal / JetBrains compose-dev artifacts that
#    cannot be checksum-verified the same way
```

## Release signing-certificate pin

The app warns when it was signed with an unexpected certificate
(DeviceIntegrity). The pin is **mandatory for release packaging**:
`assembleRelease` / `bundleRelease` / `packageRelease` /
`installRelease` fail in `app/build.gradle.kts` when
`-Pvexa.releaseCertSha256` is missing, empty, or malformed, so a
release can no longer silently ship with the check inert. Debug
builds and release compile/test/lint tasks are unaffected. The
fingerprint is a public value supplied at build time (comma-
separated for rotation), not committed:

```sh
keytool -list -v -keystore release.keystore -alias <alias>   # SHA256 line
./gradlew :app:assembleRelease \
  -Pvexa.releaseCertSha256=AA:BB:...   # colons optional
```

CI: `release-android.yml` reads the `VEXA_RELEASE_CERT_SHA256`
repository **variable** (Settings → Secrets and variables →
Actions → Variables; it is not a secret) and fails before building
when it is unset. The maintainer must set it once from the real
release certificate; until then release packaging refuses, by
design. Debug builds are never flagged.

## SPKI pins

Wiring is live, pins are **not yet active**: `SpkiPins.PINS` is
empty because no pin has been verified against the live services
from a trusted network yet, and an unverified pin bricks the
connection on key rotation. (Pins taken behind a TLS-intercepting
proxy are the proxy's, not the service's — never record those.)
Consumers already enforce `SpkiPins.verify` after the handshake
on the raw TLS paths the Network Security Config cannot see
(DoH pinned download, SOCKS raw HTTP, DNS-over-TLS; see
`SpkiPinCheck`), so activation is only recording values:

1. From a trusted network, for api.github.com /
   cloudflare-dns.com / dns.google, take the leaf SPKI as primary
   and the issuing-CA SPKI as backup (commands in SpkiPins.kt).
2. Add both per host to `SpkiPins.PINS`, set `SpkiPins.EXPIRY`
   (≤ 12 months), and mirror the identical pins into a
   `<pin-set expiration="yyyy-MM-dd">` per host in
   `network_security_config.xml` (platform-stack mirror).
3. Rotate before expiry; the CA backup pin covers leaf renewals.
   Never pin user-entered hosts.

## Cores manifest freshness (anti-replay)

build-cores.sh stamps `generatedAt` and `expiresAt`
(generatedAt + 45 days) into cores-manifest.json. On download the
app refuses a stale/future/unparseable manifest
(ManifestFreshness); the cached catalog and installed cores keep
working, so an expired manifest never bricks an install — run
the cores workflow (force if needed) to publish a fresh one.
The publish job that holds CORES_MANIFEST_SIGNING_KEY runs no
repository code (no checkout; inline openssl + gh only); merging
runs in a separate read-only, secret-less job.
