# Vexa v2.2.0 (220) — ARMv7 / armeabi-v7a support (NOT pushed)

Based on v2.1.1 tree (main-v2-5), so the DoH Easy Connect button
(Add Profile → DoH → اتصال آسان) is included. Hold on pushing still
applies; workflow files are in the zip for mosi to paste manually.

Goal: Huawei Y7 Prime 2019 (32-bit userspace, armeabi-v7a,
Android 8.1 / API 27). App minSdk is 24, so the OS version is fine;
the blocker was ABI only.

## App
- ABI splits now build BOTH `arm64-v8a` and `armeabi-v7a` APKs.
- Core store is per-ABI: the app picks its ABI from
  `Build.SUPPORTED_ABIS` (arm64 first, then armeabi-v7a) and fetches
  only that ABI's signed manifest from the same `cores` release:
  `cores-manifest.json` (arm64, historical name — installed apps
  keep working) or `cores-manifest-armeabi-v7a.json`, each with its
  own `.sig`. Wrong-ABI manifest parses to an empty catalog
  (fail closed). Anti-rollback sequence watermark is per-ABI.
- EXEC cores launch through `/system/bin/linker` on armeabi-v7a
  (`linker64` on arm64), incl. Tor transport lines.
- Aether does not exist on armeabi-v7a (upstream is aarch64/API 29+):
  it is absent from the v7 manifest and from the Cores list there,
  and every Aether / Over-Aether path fails closed. zeptun is
  already gated to API 29+ in VexaVpnService, so on the Y7 the TUN
  bridge is hev, as designed.
- Version 2.1.1/211 -> 2.2.0/220 so it installs over previous builds.
- Unit tests added: v7 manifest parses only for v7, device ABI
  selection, per-ABI manifest asset names, Aether availability.

## Cores (tools/build-cores.sh)
- One script, `CORES_ABI=arm64-v8a|armeabi-v7a` (default arm64).
  Go cores: GOARCH=arm GOARM=7 + NDK armv7a clang, CGO/external
  linking unchanged (argv contract). Rust (Geph/Rakhsh):
  armv7-linux-androideabi via cargo-ndk. Tor: OpenSSL android-arm,
  libevent/tor --host=armv7a-linux-androideabi. OpenConnect:
  upstream Makefile ARCH=arm API_LEVEL=24. hev: APP_ABI=armeabi-v7a.
  zeptun: upstream script with ABIS=armeabi-v7a (its build.zig
  already carries arm-linux-androideabi — checked upstream
  2027-01-01). Aether: excluded from the v7 set, build dies loudly
  if asked.
- Packaging verifies every staged ELF: DT_NEEDED satisfiable
  (32-bit and 64-bit ELF parsing) AND e_machine matches the target
  ABI (183 aarch64 / 40 ARM), so a wrong-ABI core cannot publish.
- Per-ABI manifest + sums names; merge is per-ABI and ignores the
  other ABI's fragments. RECIPE_REV unchanged (arm64 payloads are
  byte-recipe-identical, so no forced arm64 rebuild; the first v7
  publish builds everything because its manifest does not exist yet).

## Workflows (paste manually — no workflow permission)
- `cores.yml`: build matrix abi x core (aether x armeabi-v7a
  excluded), check compares BOTH published manifests and rebuilds
  the union, merge runs per ABI into one dist, publish signs BOTH
  manifests, SBOM per ABI, uploads everything, prunes stale assets.
- `release-android.yml`: stages, signs and publishes BOTH
  `Vexa-<v>-arm64-v8a.apk` and `Vexa-<v>-armeabi-v7a.apk`
  (same cert, verified; update checker already names assets per ABI).
- `debug-apk.yml` / `clean-build.yml`: verify + upload both splits.

## Verification (honest)
- Here: `bash -n`, YAML parse of all workflows, `--list` for both
  ABIs, and a synthetic armeabi-v7a `--merge` producing
  `cores-manifest-armeabi-v7a.json` + `SHA256SUMS-armeabi-v7a.txt`.
- NOT done here: no Gradle/Android build, no core cross-build, no
  phone test. CI must prove: both APK splits assemble (native deps
  such as CameraX/Coil ship armeabi-v7a libs), all 13 v7 cores
  build from upstream (riskiest: OpenConnect ARCH=arm, Tor/OpenSSL
  android-arm, Geph/Rakhsh Rust armv7, zeptun ABIS=armeabi-v7a),
  then Y7 test: install armeabi-v7a APK, download cores (mandatory
  zeptun/Xray/hev/sing-box first), connect Xray + hev, DoH easy
  connect, one Psiphon/Tor profile. Aether/Over-Aether must show
  unavailable, never crash.
- First cores run after pasting workflows: run cores-update once
  (force not needed; missing v7 manifest triggers the v7 build,
  arm64 cores stay untouched unless upstream moved).
