# Vexa v2.1.1 (211) — DoH Easy Connect (debug test build, NOT pushed)

Based on v2.1.0 tree (main-v2-4). Hold on pushing still applies.

## Change
- Add Profile → DoH now has a big **Easy connect / اتصال آسان** button at the top,
  like the core-download DoH setup in Cores.
- One tap probes all 29 presets (plus any custom test URLs entered), bounded
  concurrency, picks the fastest that answers, fills name+URL, saves the profile
  and activates it (same onSave path as manual Save). Progress shows tested/total.
- If none answer: clear failure message, nothing saved.
- Manual picker / custom URL / Presets / Custom test buttons unchanged.
- Strings added EN + FA; other locales fall back to EN.
- Version bumped 2.1.0/210 -> 2.1.1/211 so the debug APK installs over 2.1.0.

## Verification (honest)
- No Java/Gradle in this environment, so NO debug APK was built here and the
  Kotlin was not compiled. Brace balance + XML parse checked only.
- Build debug APK via CI: push this tree to a branch (only when mosi lifts the
  hold) and run .github/workflows/debug-apk.yml, or build locally:
  ./gradlew :app:assembleDebug  (JDK 17+, Android SDK)
- Phone test: Add → DoH → Easy connect; expect progress, then sheet closes and
  the fastest profile is active. Also test with VPN already on (probe goes
  through tunnel SOCKS, fail-closed) and airplane mode (failure message).
