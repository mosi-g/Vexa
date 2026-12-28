# Building and testing Vexa

## Clean build (no caches)

CI runs this weekly and on demand in `.github/workflows/clean-build.yml`
(setup-gradle caching disabled, fresh `GRADLE_USER_HOME`, `--no-build-cache
--no-configuration-cache`). Local equivalent, from a fresh checkout:

```sh
bash tools/get-cores.sh android   # engine binaries + app/libs/zedcore.aar
GRADLE_USER_HOME="$(mktemp -d)" ./gradlew --no-daemon --no-build-cache \
  --no-configuration-cache clean :app:assembleDebug \
  :app:compileDebugAndroidTestKotlin :desktop:compileKotlin :shared:desktopTest
```

The throwaway `GRADLE_USER_HOME` is what makes it truly clean: the wrapper
distribution, dependency cache, daemon state and build cache all start
empty, so nothing can be silently reused from a previous build. The debug
APK lands at `app/build/outputs/apk/debug/app-arm64-v8a-debug.apk`
(arm64-v8a only, as always). Without a local `app/debug.keystore`, AGP's
default debug signing applies; CI generates an ephemeral keystore per run
instead of keeping one in the repo.

## Instrumentation tests and the arm64 APK

Tests live in `app/src/androidTest/` (launch smoke, onboarding-skip flow,
package/manifest contract). They need no network, account, server config or
VPN consent, and deliberately never tap Connect.

The problem: Vexa ships an **arm64-v8a split APK only**, while GitHub-hosted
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
| `org.junit.platform:junit-platform-launcher` (shared/desktop tests) | *unversioned* | Resolved transitively; pin it in the version catalog for reproducibility | High |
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
  `:app:dependencies --configuration releaseRuntimeClasspath` (and the
  shared desktop equivalent) weekly as the `Vexa-dependency-report`
  artifact. Locally: `./gradlew :app:dependencies --configuration releaseRuntimeClasspath`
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
  :app:assembleDebug :desktop:compileKotlin :shared:desktopTest
#    commits gradle/verification-metadata.xml; expect to add trusted
#    artifacts for plugin-portal / JetBrains compose-dev artifacts that
#    cannot be checksum-verified the same way
```
