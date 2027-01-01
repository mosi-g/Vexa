#!/usr/bin/env bash
# Builds every downloadable Vexa core for one Android ABI
# (CORES_ABI=arm64-v8a default, or armeabi-v7a) from its own
# upstream source and writes one zip per core plus cores-manifest.json.
#
# Provenance rule (mosi, 2026-12-29): no core may come from a third-party
# prebuilt bundle. Every core below is cloned from the project that owns
# it -- Xray from XTLS/Xray-core, sing-box from SagerNet/sing-box, Tor
# from torproject.org, and so on -- and compiled here. The one honest
# exception in naming only: Aether's upstream *is* CluvexStudio/Aether
# (that is the original project, not a repackaging of someone else's
# core), so it is built from that repository's source like the rest.
# If a core cannot be built from its upstream, this script fails loudly
# for that core; it never substitutes a prebuilt from elsewhere.
#
# Usage:
#   tools/build-cores.sh [core ...]     build cores (default: all)
#   tools/build-cores.sh --list         list core ids
#   tools/build-cores.sh --resolve [core ...]
#                                       print latest upstream version of
#                                       each core as JSON, build nothing
#   tools/build-cores.sh --compare <resolved.json> <existing-manifest.json>
#                                       print "true" if any version
#                                       differs from the manifest
#   tools/build-cores.sh --changed <resolved.json> <existing-manifest.json>
#                                       print a JSON array of the core
#                                       ids whose upstream version
#                                       differs from the manifest (all
#                                       of them if there is no usable
#                                       manifest yet)
#   tools/build-cores.sh --merge <parts-dir> <out-dir> [existing-cores-dir]
#                                       merge per-core artifacts (each a
#                                       zip + cores-manifest.json) into
#                                       one dist dir + final manifest;
#                                       with existing-cores-dir, cores
#                                       that were not rebuilt keep
#                                       their committed zip + manifest
#                                       entry untouched
#
# Environment:
#   CORES_ABI    arm64-v8a (default) or armeabi-v7a. Aether is
#                arm64-only and is excluded from the armeabi-v7a set.
#   CORES_OUT    output dir   (default: build/cores-dist)
#   CORES_WORK   scratch dir  (default: build/cores-work)
#   <CORE>_REF   pin one core to an exact tag/commit instead of latest
#                (e.g. XRAY_REF=v26.1.1 SING_BOX_REF=v1.14.0 TOR_REF=tor-0.4.9.18)
#
# "Latest stable" means the highest version-sorted upstream tag that is
# a plain release (no -alpha/-beta/-rc suffix). Cores whose upstream
# publishes no release tags (radiance, geph5, CottenDNS at the time of
# writing) track the upstream default-branch HEAD instead, and their
# version is git-<short-sha> so an update is still detectable. Local
# wrappers (Lantern, dnscore) and the vendored Rakhsh sources fold a
# hash of the local files into the version, so a wrapper-only change
# also counts as an update, and every version carries +r<RECIPE_REV>
# so a build-recipe fix republishes even without an upstream release.
#
# Output layout (per core): <id>-<version>-android-<abi>.zip with the
# payload files at the zip root, plus the per-ABI manifest
# (cores-manifest.json for arm64-v8a -- the historical name installed
# apps already fetch -- and cores-manifest-armeabi-v7a.json) in the
# ONE unified schema the app parses (shared domain/cores/CoreModels.kt):
#   {"schema":1,"abi":"arm64-v8a","generatedAt":"...",
#    "items":[{"id","displayName","version","kind","entry","asset",
#              "sha256","sizeBytes","files":[...],"sourceUrl","sourceRef"}]}
# kind is "exec" (child process via linker64), "jni" (System.load) or
# "data". entry is the file inside the zip that runs/loads; files are
# the required siblings (Tor transports, JNI dependency libraries).
# sha256/sizeBytes describe the zip itself.
#
# The dnsscan core is deliberately absent: its native source is not in
# this repo and no upstream publishes it, so there is nothing honest to
# build. The app marks it unavailable; never substitute a prebuilt.
# Geo data is also absent: it ships bundled (hash-pinned, get-cores.sh)
# and updates through the app's own Assets flow, not the core store.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
OUT="${CORES_OUT:-$ROOT/build/cores-dist}"
WORK="${CORES_WORK:-$ROOT/build/cores-work}"
case "$OUT" in /*) ;; *) OUT="$PWD/$OUT" ;; esac
case "$WORK" in /*) ;; *) WORK="$PWD/$WORK" ;; esac
API=24
ABI="${CORES_ABI:-arm64-v8a}"
# Per-ABI toolchain facts. Everything below that used to hard-code
# aarch64/arm64 reads these instead, so one script builds both sets.
case "$ABI" in
  arm64-v8a)
    GOARCH=arm64 GOARM="" RUST_TARGET=aarch64-linux-android
    CLANG_TRIPLE=aarch64-linux-android HOST_TRIPLE=aarch64-linux-android
    LIBCPP_DIR=aarch64-linux-android OPENSSL_TARGET=android-arm64
    OC_ARCH=arm64 OC_API=26 ELF_MACHINE=183
    MANIFEST_NAME=cores-manifest.json SUMS_NAME=SHA256SUMS.txt
    ALL_CORES="xray singbox psiphon tor geph lantern aether dnstt cottendns masterdns rakhsh openconnect hev zeptun"
    ;;
  armeabi-v7a)
    # 32-bit ARM (Huawei Y7 Prime 2019 class, Android 8.1/API 27;
    # app minSdk is 24). Aether has no 32-bit build (upstream
    # targets API 29+/aarch64), so it is not in this set at all and
    # the app fails closed on every Aether path there.
    GOARCH=arm GOARM=7 RUST_TARGET=armv7-linux-androideabi
    CLANG_TRIPLE=armv7a-linux-androideabi HOST_TRIPLE=armv7a-linux-androideabi
    LIBCPP_DIR=arm-linux-androideabi OPENSSL_TARGET=android-arm
    OC_ARCH=arm OC_API=24 ELF_MACHINE=40
    MANIFEST_NAME=cores-manifest-armeabi-v7a.json
    SUMS_NAME=SHA256SUMS-armeabi-v7a.txt
    ALL_CORES="xray singbox psiphon tor geph lantern dnstt cottendns masterdns rakhsh openconnect hev zeptun"
    ;;
  *) echo "build-cores: CORES_ABI must be arm64-v8a or armeabi-v7a (got '$ABI')" >&2; exit 1 ;;
esac
# Build-recipe revision, folded into every core's version as +r<N>.
# The cores workflow is incremental (it rebuilds only cores whose
# version changed), so a recipe/packaging fix that changes the zip
# without an upstream release -- r2: stage libc++_shared.so beside
# Aether and verify every core's DT_NEEDED before packaging -- must
# bump this or the fix never reaches the published release or the
# phone. Bump it whenever a change here alters any core's payload.
# r3: Go cores build with CGO + external linking (see go_build) so
# their argv survives the linker64 launch; pure-Go builds saw their
# own path as argv[1] and died ("unknown command .../libsing-box.so").
RECIPE_REV=3

# Same compiler-environment hygiene as the old get-cores.sh: inherited
# CC/CFLAGS & friends leak between host builds (cargo-ndk install, Go
# toolchains, build scripts) and arm64 cross builds. Every cross build
# below sets exactly what it needs inline.
unset CC CXX CFLAGS CXXFLAGS CPPFLAGS LDFLAGS AR RANLIB STRIP LD \
  TARGET_CC TARGET_CXX TARGET_AR TARGET_RANLIB HOST_CC HOST_CXX \
  RUSTFLAGS CARGO_BUILD_TARGET \
  CC_aarch64_linux_android CXX_aarch64_linux_android \
  CFLAGS_aarch64_linux_android CXXFLAGS_aarch64_linux_android \
  AR_aarch64_linux_android RANLIB_aarch64_linux_android \
  CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER \
  CARGO_TARGET_ARMV7_LINUX_ANDROIDEABI_LINKER \
  CC_armv7_linux_androideabi CXX_armv7_linux_androideabi \
  CFLAGS_armv7_linux_androideabi CXXFLAGS_armv7_linux_androideabi \
  AR_armv7_linux_androideabi RANLIB_armv7_linux_androideabi \
  RUST_ANDROID_GRADLE_CC RUST_ANDROID_GRADLE_AR ANDROID_ABI ANDROID_PLATFORM

log() { printf '== %s\n' "$*" >&2; }
die() { printf 'build-cores: %s\n' "$*" >&2; exit 1; }

digest() {
  if command -v sha256sum >/dev/null 2>&1; then sha256sum "$1"; else shasum -a 256 "$1"; fi | awk '{print $1}'
}

# Short content hash of the given files (wrapper-change detection).
files_hash() {
  cat "$@" | if command -v sha256sum >/dev/null 2>&1; then sha256sum; else shasum -a 256; fi \
    | awk '{print substr($1,1,8)}'
}

# ---------------------------------------------------------------------------
# Version resolution
# ---------------------------------------------------------------------------

export GIT_TERMINAL_PROMPT=0
git_timed() { # git_timed <seconds> <git args...>: never hang CI forever
  local secs=$1; shift
  if command -v timeout >/dev/null 2>&1; then timeout "$secs" git "$@"; else git "$@"; fi
}

# Highest version-sorted tag of $1 matching extended regex $2, or empty.
latest_tag() {
  git_timed 180 ls-remote --tags "$1" 2>/dev/null \
    | awk '{print $2}' | sed 's#^refs/tags/##; s#\^{}$##' \
    | grep -E "$2" | sort -uV | tail -1 || true
}

head_sha() {
  git_timed 180 ls-remote "$1" HEAD 2>/dev/null | awk '{print $1}' | head -1
}

# resolve_core <id>: sets R_VERSION R_REF R_SOURCE R_KIND.
# R_REF is what to fetch (tag or full commit sha); R_VERSION is what the
# manifest/app sees.
resolve_core() {
  local id=$1 url tag sha override
  R_VERSION="" R_REF="" R_SOURCE="" R_KIND="exec" R_ENTRY="" R_DISPLAY="$id"
  override=$(printf '%s' "$id" | tr 'a-z-' 'A-Z_')_REF
  override=${!override:-}
  # id -> upstream, entry file inside the zip, display name. Entry
  # names are the app contract (CoreId.defaultEntry in shared code).
  case "$id" in
    xray)        url=https://github.com/XTLS/Xray-core.git
                 R_ENTRY=libxray.so R_DISPLAY=Xray ;;
    singbox)     url=https://github.com/SagerNet/sing-box.git
                 R_ENTRY=libsing-box.so R_DISPLAY=sing-box ;;
    psiphon)     url=https://github.com/Psiphon-Labs/psiphon-tunnel-core.git
                 R_ENTRY=libpsiphon.so R_DISPLAY=Psiphon ;;
    tor)         url=https://gitlab.torproject.org/tpo/core/tor.git
                 R_ENTRY=libtor.so R_DISPLAY=Tor ;;
    geph)        url=https://github.com/geph-official/geph5.git
                 R_ENTRY=libgeph.so R_DISPLAY=Geph ;;
    lantern)     url=https://github.com/getlantern/radiance.git
                 R_ENTRY=liblantern.so R_DISPLAY=Lantern ;;
    aether)      url=https://github.com/CluvexStudio/Aether.git
                 R_ENTRY=libaether.so R_DISPLAY=Aether ;;
    dnstt)       url=https://www.bamsoftware.com/git/dnstt.git
                 R_ENTRY=libdnstt.so R_DISPLAY=dnstt ;;
    cottendns)   url=https://github.com/WhiteDNS/CottenDNS.git
                 R_ENTRY=libcottedns.so R_DISPLAY=CottenDNS ;;
    masterdns)   url=https://github.com/masterking32/MasterDnsVPN.git
                 R_ENTRY=libmasterdns.so R_DISPLAY=MasterDNS ;;
    openconnect) url=https://gitlab.com/openconnect/openconnect.git
                 R_ENTRY=libopenconnect.so R_DISPLAY=OpenConnect ;;
    hev)         url=https://github.com/heiher/hev-socks5-tunnel.git
                 R_ENTRY=libhev-socks5-tunnel.so R_DISPLAY=hev-socks5-tunnel ;;
    zeptun)      url=https://github.com/Noisemux/zeptun.git
                 R_ENTRY=libzeptun-jni.so R_DISPLAY=zeptun ;;
    rakhsh)
      R_ENTRY=librakhsh_jni.so R_DISPLAY=Rakhsh
      R_SOURCE="native/rakhsh + native/rakhsh-jni + native/shabdiz (vendored in this repo)"
      R_KIND=jni
      local v h
      v=$(awk -F'"' '/^version[[:space:]]*=/{print $2; exit}' "$ROOT/native/rakhsh/Cargo.toml")
      h=$(find "$ROOT/native/rakhsh" "$ROOT/native/rakhsh-jni" "$ROOT/native/shabdiz" \
            \( -name '*.rs' -o -name 'Cargo.toml' -o -name 'Cargo.lock' \) -type f \
          | sort | xargs cat | if command -v sha256sum >/dev/null 2>&1; then sha256sum; else shasum -a 256; fi \
          | awk '{print substr($1,1,8)}')
      R_VERSION="${v:-0.0.0}+$h+r$RECIPE_REV"
      R_REF="local-$h"
      [ -n "$override" ] && R_VERSION="$override+r$RECIPE_REV"
      return 0 ;;
    *) die "unknown core '$id' (known: $ALL_CORES)" ;;
  esac
  R_SOURCE=${url%.git}
  case "$id" in openconnect|hev|zeptun) R_KIND=jni ;; esac
  if [ -n "$override" ]; then
    R_REF=$override
    R_VERSION=${override#v}
    R_VERSION=${R_VERSION#tor-}
    R_VERSION="$R_VERSION+r$RECIPE_REV"
    return 0
  fi
  case "$id" in
    xray|singbox|aether|zeptun|psiphon)
      tag=$(latest_tag "$url" '^v[0-9]+\.[0-9]+\.[0-9]+$') ;;
    tor)
      tag=$(latest_tag "$url" '^tor-[0-9]+\.[0-9]+\.[0-9]+\.[0-9]+$') ;;
    dnstt)
      tag=$(latest_tag "$url" '^v1\.[0-9]+\.[0-9]+$') ;;
    masterdns)
      tag=$(latest_tag "$url" '^v[0-9]+\.[0-9]+\.[0-9]+\.[0-9]+-[0-9a-f]+$') ;;
    openconnect)
      tag=$(latest_tag "$url" '^v[0-9]+\.[0-9]+(\.[0-9]+)?$') ;;
    hev|geph|lantern|cottendns)
      tag=$(latest_tag "$url" '^v?[0-9]+\.[0-9]+\.[0-9]+$') ;;
  esac
  if [ -n "${tag:-}" ]; then
    R_REF=$tag
    R_VERSION=${tag#v}
    R_VERSION=${R_VERSION#tor-}
  else
    # No stable release tags upstream: track default-branch HEAD.
    sha=$(head_sha "$url")
    [ -n "$sha" ] || die "$id: cannot resolve latest version from $url"
    R_REF=$sha
    R_VERSION="git-$(printf '%s' "$sha" | cut -c1-12)"
    log "$id: no stable release tags upstream; tracking HEAD $sha"
  fi
  # Local wrapper changes must count as updates too.
  case "$id" in
    lantern)
      R_VERSION="$R_VERSION+w$(files_hash "$ROOT/native/lantern/main.go" "$ROOT/native/lantern/netlink.patch")" ;;
    cottendns)
      R_VERSION="$R_VERSION+w$(files_hash "$ROOT/native/dnscore/cotten/main.go")" ;;
  esac
  R_VERSION="$R_VERSION+r$RECIPE_REV"
}

# ---------------------------------------------------------------------------
# Fetch / toolchain helpers
# ---------------------------------------------------------------------------

# clone_at <url> <ref> <dest>: shallow fetch of one tag/commit, with
# submodules. Echoes the checked-out commit sha.
clone_at() {
  local url=$1 ref=$2 dest=$3
  rm -rf "$dest"
  mkdir -p "$dest"
  git -C "$dest" init -q
  git -C "$dest" remote add origin "$url"
  if ! git_timed 900 -C "$dest" fetch -q --depth 1 origin "$ref"; then
    # Dumb-HTTP remotes (dnstt at bamsoftware.com) reject shallow
    # fetches; fall back to a full fetch of the same ref.
    log "shallow fetch failed for $url; retrying full fetch"
    git_timed 900 -C "$dest" fetch -q origin "$ref" \
      || die "fetch $url @ $ref failed"
  fi
  git -C "$dest" checkout -q --detach FETCH_HEAD
  if [ -f "$dest/.gitmodules" ]; then
    git -C "$dest" submodule update -q --init --recursive --depth 1 \
      || die "submodule fetch for $url @ $ref failed"
  fi
  git -C "$dest" rev-parse HEAD
}

find_ndk() {
  local c sdk
  for c in "${ANDROID_NDK_HOME:-}" "${ANDROID_NDK_ROOT:-}"; do
    if [ -n "$c" ] && [ -d "$c/toolchains/llvm/prebuilt" ]; then
      printf '%s\n' "$c"; return 0
    fi
  done
  for sdk in "${ANDROID_HOME:-}" "${ANDROID_SDK_ROOT:-}" "$HOME/Android/Sdk" /usr/local/lib/android/sdk; do
    [ -n "$sdk" ] && [ -d "$sdk/ndk" ] || continue
    c=$(ls -d "$sdk"/ndk/* 2>/dev/null | sort -V | tail -1 || true)
    if [ -n "$c" ] && [ -d "$c/toolchains/llvm/prebuilt" ]; then
      printf '%s\n' "$c"; return 0
    fi
  done
  return 1
}

NDK=""
ndk() {
  if [ -z "$NDK" ]; then
    NDK=$(find_ndk) || die "an Android NDK is required (set ANDROID_NDK_HOME)"
    log "using NDK $NDK"
  fi
  printf '%s\n' "$NDK"
}

ndk_bin() { ls -d "$(ndk)"/toolchains/llvm/prebuilt/*/bin | head -1; }
# ndk_clang [api] -> path of <triple><api>-clang for $ABI
ndk_clang() { printf '%s/%s%s-clang\n' "$(ndk_bin)" "$CLANG_TRIPLE" "${1:-$API}"; }

strip_so() {
  local strip
  strip="$(ndk_bin)/llvm-strip"
  [ -x "$strip" ] && "$strip" --strip-all "$@" 2>/dev/null || true
}

# stage_libcpp <stage> <id>: ship the NDK's libc++_shared.so beside a
# core whose DT_NEEDED names it. Android has no system copy apps may
# link against, so without the sibling the core dies at exec/load
# time ("CANNOT LINK EXECUTABLE ...: library libc++_shared.so not
# found" -- Aether on a real phone, 2026-12-30). The app finds the
# sibling via LD_LIBRARY_PATH (exec cores, CoreLauncher) or by
# pre-loading siblings (JNI cores, CoreStore.loadJni), and
# package_core lists it in the manifest's files automatically.
stage_libcpp() {
  local stage=$1 id=$2 libcpp
  libcpp="$(ndk)/toolchains/llvm/prebuilt/$(ls "$(ndk)/toolchains/llvm/prebuilt" | head -1)/sysroot/usr/lib/$LIBCPP_DIR/libc++_shared.so"
  [ -s "$libcpp" ] || die "$id: $libcpp is missing"
  cp "$libcpp" "$stage/libc++_shared.so"
  chmod 755 "$stage/libc++_shared.so"
  log "$id: staged libc++_shared.so beside the core"
}

# verify_runtime_libs <id> <stage>: every DT_NEEDED of every staged
# ELF must be an Android system library or a sibling in the same zip,
# or the core cannot start on the phone. A missing libc++_shared.so
# is staged from the NDK (the one runtime lib we can supply) and the
# check re-runs; anything else missing fails the build loudly rather
# than shipping a core that dies in the linker. This is what keeps
# the Aether bug from recurring in any other core (Geph/Rakhsh are
# Rust like Aether, Lantern/Xray are CGO, zeptun/hev/openconnect are
# native): whichever of them gains a C++ dependency gets the sibling
# automatically, and a genuinely missing library stops the publish.
verify_runtime_libs() {
  local id=$1 stage=$2 missing lib
  missing=$(ELF_MACHINE="$ELF_MACHINE" python3 - "$stage" <<'PYEOF'
import os, struct, sys
stage = sys.argv[1]
# Android system libraries an app process / linker64 child may link
# against (bionic + the public NDK set). Anything else must ship in
# the zip beside the core.
SYSTEM = {
    "ld-android.so", "libc.so", "libm.so", "libdl.so", "liblog.so",
    "libandroid.so", "libz.so", "libstdc++.so", "libnativewindow.so",
    "libEGL.so", "libGLESv1_CM.so", "libGLESv2.so", "libGLESv3.so",
    "libvulkan.so", "libmediandk.so", "libOpenSLES.so", "libaaudio.so",
    "libjnigraphics.so", "libcamera2ndk.so",
    "libneuralnetworks.so", "libsync.so", "libbinder_ndk.so",
    "libamidi.so", "libOpenMAXAL.so", "libwilhelm.so",
}
present = set(os.listdir(stage))

def needed(path):
    """(DT_NEEDED entries, e_machine) of a little-endian ELF."""
    with open(path, "rb") as fh:
        data = fh.read()
    if len(data) < 52 or data[:4] != b"\x7fELF" or data[5] != 1:
        return [], None
    is64 = data[4] == 2
    machine, = struct.unpack_from("<H", data, 18)
    if is64:
        phoff, = struct.unpack_from("<Q", data, 32)
        phentsize, phnum = struct.unpack_from("<HH", data, 54)
    else:
        phoff, = struct.unpack_from("<I", data, 28)
        phentsize, phnum = struct.unpack_from("<HH", data, 42)
    loads, dynamic = [], None
    for i in range(phnum):
        if is64:
            p_type, _f, p_off, p_vaddr, _p, p_filesz = \
                struct.unpack_from("<IIQQQQ", data, phoff + i * phentsize)
        else:
            p_type, p_off, p_vaddr, _p, p_filesz = \
                struct.unpack_from("<IIIII", data, phoff + i * phentsize)
        if p_type == 1:  # PT_LOAD
            loads.append((p_vaddr, p_off, p_filesz))
        elif p_type == 2:  # PT_DYNAMIC
            dynamic = (p_off, p_filesz)
    if dynamic is None:
        return [], machine
    def to_off(vaddr):
        for base, off, size in loads:
            if base <= vaddr < base + size:
                return off + (vaddr - base)
        return vaddr
    strtab, strsz, entries = None, 0, []
    off, size = dynamic
    step = 16 if is64 else 8
    for j in range(size // step):
        if is64:
            tag, val = struct.unpack_from("<qQ", data, off + j * step)
        else:
            tag, val = struct.unpack_from("<iI", data, off + j * step)
        if tag == 0:
            break
        if tag == 5:
            strtab = to_off(val)
        elif tag == 10:
            strsz = val
        elif tag == 1:
            entries.append(val)
    if strtab is None:
        return [], machine
    out = []
    for rel in entries:
        end = data.find(b"\0", strtab + rel, strtab + strsz)
        out.append(data[strtab + rel:end].decode("utf-8", "replace"))
    return out, machine

missing = []
want_machine = int(os.environ.get("ELF_MACHINE", "0") or 0)
for name in sorted(present):
    path = os.path.join(stage, name)
    if not os.path.isfile(path):
        continue
    libs, machine = needed(path)
    # Wrong-ABI payload must never publish: an arm64 ELF in the
    # armeabi-v7a manifest (or the reverse) dies on the phone.
    if machine is not None and want_machine and machine != want_machine:
        missing.append(f"{name}:ELF-MACHINE-{machine}-WANT-{want_machine}")
    for lib in libs:
        if lib not in SYSTEM and lib not in present:
            missing.append(f"{name}:{lib}")
print("\n".join(missing))
PYEOF
)
  if [ -n "$missing" ]; then
    # The one missing library we can supply ourselves.
    if printf '%s\n' "$missing" | grep -q ':libc++_shared\.so$' \
        && [ ! -s "$stage/libc++_shared.so" ]; then
      stage_libcpp "$stage" "$id"
      verify_runtime_libs "$id" "$stage"
      return 0
    fi
    die "$id: staged core needs libraries that are neither Android system libraries nor shipped beside it: $(printf '%s' "$missing" | tr '\n' ' ')"
  fi
}

# Go >= 1.27 (radiance's floor; sing-box/Xray need less but one toolchain
# for all). System go when new enough, else the pinned official tarball,
# checksum-verified. GOTOOLCHAIN=auto lets a core whose go.mod asks for
# something newer fetch that toolchain through the module proxy.
GO_PINNED_VERSION=1.27.5
GO_BIN=""
go_bin() {
  if [ -n "$GO_BIN" ]; then printf '%s\n' "$GO_BIN"; return 0; fi
  if command -v go >/dev/null 2>&1; then
    local v major rest minor
    v=$(go version | awk '{print $3}'); v=${v#go}
    major=${v%%.*}; rest=${v#*.}; minor=${rest%%.*}
    minor=$(printf '%s' "$minor" | tr -cd '0-9')
    if [ "${major:-0}" -gt 1 ] || { [ "${major:-0}" -eq 1 ] && [ "${minor:-0}" -ge 27 ]; }; then
      GO_BIN=$(command -v go); printf '%s\n' "$GO_BIN"; return 0
    fi
    log "system go $v is too old (need >= 1.27); using pinned Go $GO_PINNED_VERSION"
  fi
  local os arch sha dir tarball
  case "$(uname -s)" in Linux) os=linux ;; Darwin) os=darwin ;; *) die "unsupported build host $(uname -s)" ;; esac
  case "$(uname -m)" in x86_64|amd64) arch=amd64 ;; arm64|aarch64) arch=arm64 ;; *) die "unsupported build arch $(uname -m)" ;; esac
  case "$os-$arch" in
    linux-amd64)  sha=174b28eaedab04ef98bf14ee72d24122d14f66fcde618c76028b61d9f88fff91 ;;
    linux-arm64)  sha=6646f0fca41f88090aef3ebbfc2b93a80b33c329f16f8a140302809eea0ebbdb ;;
    darwin-amd64) sha=bbb08a92a0f2be55a7223c6bd6856f2ef08943259fbb3544220d8087c974d636 ;;
    darwin-arm64) sha=fc3e42ad253316ca380b8c79650e5949a2070035240bcba14020400eef19d2b0 ;;
  esac
  dir="$WORK/go$GO_PINNED_VERSION-$os-$arch"
  if [ ! -x "$dir/go/bin/go" ]; then
    tarball="$WORK/go$GO_PINNED_VERSION.$os-$arch.tar.gz"
    mkdir -p "$WORK"
    if [ ! -s "$tarball" ] || [ "$(digest "$tarball")" != "$sha" ]; then
      curl -fsSL --retry 3 -o "$tarball" "https://go.dev/dl/go$GO_PINNED_VERSION.$os-$arch.tar.gz"
    fi
    [ "$(digest "$tarball")" = "$sha" ] || die "Go tarball checksum mismatch"
    rm -rf "$dir"; mkdir -p "$dir"; tar -xzf "$tarball" -C "$dir"
  fi
  GO_BIN="$dir/go/bin/go"
  printf '%s\n' "$GO_BIN"
}

# go_build <srcdir> <pkg> <out> [tags] [extra-ldflags]
# Go android/$ABI build WITH CGO and external linking through the
# NDK clang -- never CGO_ENABLED=0. Why: cores run as
# `linker64 <path> <args...>`, and bionic only strips that leading
# linker argument in __libc_init (initial_linker_arg_count), which a
# pure-Go binary's entry point bypasses. A CGO-off core therefore
# sees argv = [linker64, <its own .so path>, <args...>] and takes its
# own path as the first argument: sing-box died with
# `unknown command "/data/.../libsing-box.so"`, and flag.Parse cores
# (psiphon, dnstt, cotten) silently ignored every flag after the
# path. External linking puts crtbegin/__libc_init in front of main,
# exactly like the C/Rust cores and Xray's own CGO build, so argv
# arrives as [<path>, <args...>] for every EXEC core.
go_build() {
  local src=$1 pkg=$2 out=$3 tags=${4:-} ld=${5:-}
  local go; go=$(go_bin)
  log "go build $pkg -> $(basename "$out") (tags: ${tags:-none})"
  # env(1) is load-bearing: a bare ${GOARM:+GOARM=...} expansion in
  # assignment-prefix position is NOT parsed as an assignment by
  # bash -- it (or the next CC=... word when GOARM is empty) becomes
  # the command name and every Go core dies with exit 127
  # ("GOARM=7: command not found" / "CC=...: command not found").
  (cd "$src" && env CGO_ENABLED=1 GOOS=android GOARCH="$GOARCH" \
    ${GOARM:+GOARM="$GOARM"} \
    CC="$(ndk_clang)" CXX="$(ndk_clang)++" \
    GOTOOLCHAIN=auto GOFLAGS=-mod=mod \
    GOPROXY="${GOPROXY:-https://proxy.golang.org,direct}" \
    GOSUMDB="${GOSUMDB:-sum.golang.org}" \
    "$go" build -trimpath -buildvcs=false \
      ${tags:+-tags "$tags"} \
      -ldflags="-s -w -buildid= -linkmode=external -extldflags=-Wl,--pack-dyn-relocs=android $ld" \
      -o "$out" "$pkg")
  [ -s "$out" ] || die "go build produced no $out"
  chmod 755 "$out"
}

ensure_rust() {
  command -v cargo >/dev/null 2>&1 || die "cargo is required (install Rust via rustup)"
  if command -v rustup >/dev/null 2>&1; then
    rustup target add "$RUST_TARGET" >/dev/null 2>&1 || true
  fi
}

ensure_cargo_ndk() {
  ensure_rust
  if ! cargo ndk --version >/dev/null 2>&1; then
    log "installing cargo-ndk 3.5.4 (host tool, clean environment)"
    env -u CC -u CXX -u CFLAGS -u CXXFLAGS -u CPPFLAGS -u LDFLAGS \
      -u AR -u RANLIB -u TARGET_CC -u TARGET_CXX -u RUSTFLAGS \
      -u CARGO_BUILD_TARGET -u CC_aarch64_linux_android \
      -u CXX_aarch64_linux_android -u CFLAGS_aarch64_linux_android \
      -u CXXFLAGS_aarch64_linux_android -u AR_aarch64_linux_android \
      -u RANLIB_aarch64_linux_android \
      -u CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER \
      -u CC_armv7_linux_androideabi -u CXX_armv7_linux_androideabi \
      -u CFLAGS_armv7_linux_androideabi -u CXXFLAGS_armv7_linux_androideabi \
      -u AR_armv7_linux_androideabi -u RANLIB_armv7_linux_androideabi \
      -u CARGO_TARGET_ARMV7_LINUX_ANDROIDEABI_LINKER \
      HOST_CC=cc HOST_CXX=c++ \
      cargo install cargo-ndk --version 3.5.4 --locked
  fi
}

# cargo_ndk_build <dir> [extra cargo args...]
cargo_ndk_build() {
  local dir=$1; shift
  ensure_cargo_ndk
  (cd "$dir" && env -u CC -u CXX -u CFLAGS -u CXXFLAGS -u CPPFLAGS \
      -u LDFLAGS -u AR -u RANLIB -u TARGET_CC -u TARGET_CXX \
      HOST_CC=cc HOST_CXX=c++ \
    ANDROID_NDK_HOME="$(ndk)" CARGO_TARGET_DIR="$WORK/cargo-target" \
    cargo ndk -t "$ABI" --platform "$API" build --release "$@")
}

stage_dir() {
  local d="$WORK/stage/$1"
  rm -rf "$d"; mkdir -p "$d"
  printf '%s\n' "$d"
}

# ---------------------------------------------------------------------------
# Per-core builders. Each fills a staging dir; package_core zips it.
# ---------------------------------------------------------------------------

build_xray() {
  local stage=$1 src="$WORK/src/xray" sha go
  sha=$(clone_at https://github.com/XTLS/Xray-core.git "$R_REF" "$src")
  go=$(go_bin)
  # Upstream's documented Android recipe (README, "For Android"):
  # CGO on with the NDK clang, pack-dyn-relocs for old Android loaders.
  log "xray $R_VERSION ($sha): CGO build with $(ndk_clang)"
  # env(1) for the same GOARM-expansion reason as go_build above.
  (cd "$src" && env CGO_ENABLED=1 GOOS=android GOARCH="$GOARCH" \
    ${GOARM:+GOARM="$GOARM"} CC="$(ndk_clang)" \
    GOTOOLCHAIN=auto GOFLAGS=-mod=mod \
    GOPROXY="${GOPROXY:-https://proxy.golang.org,direct}" \
    GOSUMDB="${GOSUMDB:-sum.golang.org}" \
    "$go" build -trimpath -buildvcs=false -gcflags="all=-l=4" \
      -ldflags="-X github.com/xtls/xray-core/core.build=$(printf '%s' "$sha" | cut -c1-7) -s -w -buildid= -checklinkname=0 -extldflags=-Wl,--pack-dyn-relocs=android" \
      -o "$stage/libxray.so" ./main)
  chmod 755 "$stage/libxray.so"
}

build_singbox() {
  local stage=$1 src="$WORK/src/singbox" tags t
  clone_at https://github.com/SagerNet/sing-box.git "$R_REF" "$src" >/dev/null
  # Upstream maintains the official tag list for downstream packagers;
  # use it, then make sure the features Vexa's configs can ask for are
  # in even if upstream's default list drops one.
  if [ -f "$src/release/DEFAULT_BUILD_TAGS" ]; then
    tags=$(tr ' \n' ',,' < "$src/release/DEFAULT_BUILD_TAGS" | sed 's/,,*/,/g; s/^,//; s/,$//')
  else
    tags="with_quic,with_dhcp,with_wireguard,with_utls,with_acme,with_clash_api,badlinkname,tfogo_checklinkname0"
  fi
  # with_naive_outbound pulls cronet-go's prebuilt android library,
  # which this recipe does not stage; drop it (naive configs fail
  # closed with a clear message instead of a dead core).
  tags=$(printf '%s' "$tags" | tr ',' '\n' | grep -v '^with_naive_outbound$' | paste -sd, -)
  for t in with_quic with_grpc with_dhcp with_wireguard with_utls \
           with_acme with_clash_api with_gvisor with_v2ray_api; do
    case ",$tags," in *",$t,"*) ;; *) tags="$tags,$t" ;; esac
  done
  go_build "$src" ./cmd/sing-box "$stage/libsing-box.so" "$tags" \
    "-checklinkname=0 -X github.com/sagernet/sing-box/constant.Version=$R_VERSION"
}

# --- Tor + pluggable transports, all from torproject.org -------------------
# tor itself is C: zlib, OpenSSL and libevent are cross-built static
# from their own upstreams first. lyrebird (obfs4/webtunnel/snowflake)
# and conjure are Go. NOTE: this is unpatched upstream tor -- the
# fake-SNI bridge option the old bundle carried is NOT in here.
build_tor() {
  local stage=$1 prefix="$WORK/tor/prefix" src="$WORK/src/tor"
  local cc bin tag
  cc=$(ndk_clang); bin=$(ndk_bin)
  rm -rf "$prefix"; mkdir -p "$prefix"

  tag=$(latest_tag https://github.com/madler/zlib.git '^v[0-9]+\.[0-9]+\.[0-9]+$')
  [ -n "$tag" ] || die "tor: cannot resolve zlib version"
  log "tor dep: zlib $tag"
  clone_at https://github.com/madler/zlib.git "$tag" "$WORK/src/zlib" >/dev/null
  (cd "$WORK/src/zlib" && CC="$cc" AR="$bin/llvm-ar" RANLIB="$bin/llvm-ranlib" \
    ./configure --static --prefix="$prefix" >/dev/null && make -j"$(nproc)" >/dev/null \
    && make install >/dev/null)

  tag=$(latest_tag https://github.com/openssl/openssl.git '^openssl-3\.[0-9]+\.[0-9]+$')
  [ -n "$tag" ] || die "tor: cannot resolve OpenSSL version"
  log "tor dep: $tag"
  clone_at https://github.com/openssl/openssl.git "$tag" "$WORK/src/openssl" >/dev/null
  (cd "$WORK/src/openssl" && \
    export ANDROID_NDK_ROOT="$(ndk)" PATH="$bin:$PATH" && \
    ./Configure "$OPENSSL_TARGET" "-D__ANDROID_API__=$API" \
      --prefix="$prefix" --openssldir="$prefix/ssl" \
      no-shared no-tests no-docs >/dev/null \
    && make -j"$(nproc)" build_libs >/dev/null \
    && make install_sw >/dev/null)

  tag=$(latest_tag https://github.com/libevent/libevent.git '^release-2\.[0-9]+\.[0-9]+-stable$')
  [ -n "$tag" ] || die "tor: cannot resolve libevent version"
  log "tor dep: libevent $tag"
  clone_at https://github.com/libevent/libevent.git "$tag" "$WORK/src/libevent" >/dev/null
  (cd "$WORK/src/libevent" && \
    { [ -x ./configure ] || ./autogen.sh >/dev/null; } && \
    CC="$cc" AR="$bin/llvm-ar" RANLIB="$bin/llvm-ranlib" \
    CPPFLAGS="-I$prefix/include" LDFLAGS="-L$prefix/lib" \
    PKG_CONFIG_PATH="$prefix/lib/pkgconfig" \
    ./configure --host=$HOST_TRIPLE --prefix="$prefix" \
      --disable-shared --enable-static --disable-samples \
      --disable-libevent-regress >/dev/null \
    && make -j"$(nproc)" >/dev/null && make install >/dev/null)

  log "tor $R_VERSION ($R_REF)"
  clone_at https://gitlab.torproject.org/tpo/core/tor.git "$R_REF" "$src" >/dev/null
  (cd "$src" && \
    { [ -x ./configure ] || ./autogen.sh >/dev/null; } && \
    CC="$cc" AR="$bin/llvm-ar" RANLIB="$bin/llvm-ranlib" \
    CPPFLAGS="-I$prefix/include" LDFLAGS="-L$prefix/lib" \
    PKG_CONFIG_PATH="$prefix/lib/pkgconfig" \
    ./configure --host=$HOST_TRIPLE --prefix=/usr --disable-tool-name-check \
      --disable-asciidoc --disable-unittests --disable-systemd \
      --disable-lzma --disable-zstd --disable-seccomp \
      --enable-static-libevent --enable-static-openssl --enable-static-zlib \
      --with-libevent-dir="$prefix" --with-openssl-dir="$prefix" \
      --with-zlib-dir="$prefix" >/dev/null \
    && make -j"$(nproc)" >/dev/null)
  [ -s "$src/src/app/tor" ] || die "tor: build produced no src/app/tor"
  cp "$src/src/app/tor" "$stage/libtor.so"
  chmod 755 "$stage/libtor.so"
  strip_so "$stage/libtor.so"
  # GeoIP databases tor reads next to its data dir.
  for f in geoip geoip6; do
    [ -f "$src/src/config/$f" ] && cp "$src/src/config/$f" "$stage/$f"
  done

  # lyrebird provides obfs4/obfs3/scramblesuit/meek_lite/webtunnel and
  # snowflake; the app execs it under two names (one per
  # ClientTransportPlugin line), so ship both copies.
  local pt_url pt_ref pt_src pkg
  pt_url=https://gitlab.torproject.org/tpo/anti-censorship/pluggable-transports/lyrebird.git
  pt_ref=$(latest_tag "$pt_url" '^v?[0-9]+\.[0-9]+\.[0-9]+$')
  [ -n "$pt_ref" ] || pt_ref=$(head_sha "$pt_url")
  log "tor pt: lyrebird $pt_ref"
  pt_src="$WORK/src/lyrebird"
  clone_at "$pt_url" "$pt_ref" "$pt_src" >/dev/null
  pkg=.
  [ -d "$pt_src/cmd/lyrebird" ] && pkg=./cmd/lyrebird
  go_build "$pt_src" "$pkg" "$stage/libobfs4proxy.so" "" "-checklinkname=0"
  cp "$stage/libobfs4proxy.so" "$stage/libsnowflake.so"

  pt_url=https://gitlab.torproject.org/tpo/anti-censorship/pluggable-transports/conjure.git
  pt_ref=$(latest_tag "$pt_url" '^v?[0-9]+\.[0-9]+\.[0-9]+$')
  [ -n "$pt_ref" ] || pt_ref=$(head_sha "$pt_url")
  log "tor pt: conjure $pt_ref"
  pt_src="$WORK/src/conjure"
  clone_at "$pt_url" "$pt_ref" "$pt_src" >/dev/null
  pkg=./client
  [ -d "$pt_src/cmd/conjure-client" ] && pkg=./cmd/conjure-client
  [ -d "$pt_src/client" ] || pkg=.
  go_build "$pt_src" "$pkg" "$stage/libconjure.so" "" "-checklinkname=0"


}

build_geph() {
  local stage=$1 src="$WORK/src/geph5" out
  clone_at https://github.com/geph-official/geph5.git "$R_REF" "$src" >/dev/null
  # aws_lambda is one of the broker transports in the shipped config.
  cargo_ndk_build "$src/binaries/geph5-client" --locked --features aws_lambda
  out="$WORK/cargo-target/$RUST_TARGET/release/geph5-client"
  [ -s "$out" ] || die "geph: cargo produced no geph5-client binary"
  cp "$out" "$stage/libgeph.so"
  chmod 755 "$stage/libgeph.so"
  strip_so "$stage/libgeph.so"
}

build_lantern() {
  local stage=$1 src="$WORK/src/radiance" tags
  tags=novpn,with_gvisor,with_quic,with_dhcp,with_wireguard,with_utls,with_acme
  clone_at https://github.com/getlantern/radiance.git "$R_REF" "$src" >/dev/null
  # The netlink patch is ours (native/lantern/README.md explains why).
  # If upstream moved and it no longer applies, fail -- never ship a
  # lantern that dies on Android's AF_NETLINK denial.
  git -C "$src" apply "$ROOT/native/lantern/netlink.patch" \
    || die "lantern: native/lantern/netlink.patch no longer applies to radiance $R_REF; refresh the patch"
  mkdir -p "$src/cmd/vexalantern"
  cp "$ROOT/native/lantern/main.go" "$src/cmd/vexalantern/main.go"
  # CGO + external linking via go_build, like every Go core: the old
  # CGO_ENABLED=0-first recipe produced a binary that saw its own
  # path as argv[1] under linker64 and ignored its flags (see
  # go_build). No pure-Go fallback -- a core that cannot parse its
  # arguments must fail the build, not publish broken.
  log "lantern: radiance $R_VERSION, CGO build"
  go_build "$src" ./cmd/vexalantern "$stage/liblantern.so" "$tags" "-checklinkname=0"
  stage_libcpp "$stage" lantern
  chmod 755 "$stage/liblantern.so"
}

build_aether() {
  local stage=$1 src="$WORK/src/aether" bin out
  [ "$ABI" = "arm64-v8a" ] || die "aether is arm64-only; it is excluded from the $ABI core set"
  # Aether's upstream is CluvexStudio/Aether itself (Rust; quiche +
  # boring/BoringSSL as a sibling path dependency inside the repo).
  # Upstream's Android builds target API 29+ since 2.3.0, so this core
  # needs Android 10+ even though the app's minSdk is 24.
  clone_at https://github.com/CluvexStudio/Aether.git "$R_REF" "$src" >/dev/null
  ensure_cargo_ndk
  local api=29
  log "aether $R_VERSION: cargo-ndk build for $RUST_TARGET (API $api)"
  # cargo-ndk sets the full NDK toolchain env (linker, CC/CXX, cmake
  # toolchain) that boring-sys/BoringSSL needs; hand-rolled env left
  # cmake mixing host and target compilers and its benchmark regex
  # probe failed. Benchmark/testing off for the same reason.
  (cd "$src/aether" && env \
      CMAKE_ARGS="-DBUILD_TESTING=OFF -DBENCHMARK_ENABLE_TESTING=OFF" \
      CARGO_TARGET_DIR="$WORK/cargo-target" \
      cargo ndk -t "$ABI" --platform "$api" build --release \
        $([ -f Cargo.lock ] && echo --locked))
  out="$WORK/cargo-target/$RUST_TARGET/release/aether"
  [ -s "$out" ] || die "aether: cargo produced no aether binary"
  cp "$out" "$stage/libaether.so"
  chmod 755 "$stage/libaether.so"
  strip_so "$stage/libaether.so"
  # boring/BoringSSL is C++, so libaether.so carries a DT_NEEDED on
  # libc++_shared.so; shipping it alone died on the phone with
  # "CANNOT LINK EXECUTABLE ... library libc++_shared.so not found"
  # (2026-12-30). Ship the NDK copy beside it like Lantern's CGO
  # fallback does; CoreLauncher puts the item dir on
  # LD_LIBRARY_PATH so linker64 finds it.
  stage_libcpp "$stage" aether
}

build_openconnect() {
  local stage=$1 src="$WORK/src/openconnect" so
  # Upstream's own android/Makefile cross-builds GnuTLS & friends and
  # the JNI libopenconnect.so (jni.c). Unpatched upstream: the SSO
  # webview callback the old bundle added in jni.c is NOT in here.
  # Upstream's arm64 default is API 26 (Android 8+); the armeabi-v7a
  # build uses API 24 to match the app minSdk.
  clone_at https://gitlab.com/openconnect/openconnect.git "$R_REF" "$src" >/dev/null
  # Upstream's lz4 rule sets LIBDIR/INCLUDEDIR but not BINDIR, so lz4's
  # install also tries /usr/local/bin and dies on the runner
  # ("install: cannot change permissions of '/usr/local/bin/'").
  # Point BINDIR into the same sysroot.
  sed -i 's|INCLUDEDIR=$(OC_SYSROOT)/include \\|INCLUDEDIR=$(OC_SYSROOT)/include BINDIR=$(OC_SYSROOT)/bin \\|' \
    "$src/android/Makefile"
  grep -q 'BINDIR=$(OC_SYSROOT)/bin' "$src/android/Makefile" \
    || die "openconnect: lz4 BINDIR patch did not apply"
  log "openconnect $R_VERSION: upstream android/Makefile (ARCH=$OC_ARCH)"
  # Upstream's Makefile symlinks the sysroot from a hard-coded
  # /opt/android-sdk-linux_x86/android-ndk-r27c path; point it at the
  # real NDK or the sysroot patch step fails on broken symlinks.
  if [ ! -d /opt/android-sdk-linux_x86/android-ndk-r27c/toolchains ]; then
    sudo mkdir -p /opt/android-sdk-linux_x86 2>/dev/null || true
    sudo ln -sfn "$(ndk)" /opt/android-sdk-linux_x86/android-ndk-r27c 2>/dev/null \
      || log "openconnect: cannot create NDK symlink under /opt (continuing)" 
  fi
  (cd "$src/android" && \
    ANDROID_NDK_HOME="$(ndk)" ANDROID_NDK="$(ndk)" NDK="$(ndk)" \
    make -j"$(nproc)" ARCH="$OC_ARCH" API_LEVEL="$OC_API")
  so=$(find "$src/android" -name 'libopenconnect.so' -type f | head -1)
  [ -n "$so" ] || die "openconnect: android build produced no libopenconnect.so"
  # Ship the shared libraries it was built beside (GnuTLS etc. when the
  # upstream Makefile leaves them dynamic) so the loader finds them.
  find "$(dirname "$so")" -maxdepth 1 -name '*.so' -type f \
    -exec cp {} "$stage/" \;
  [ -s "$stage/libopenconnect.so" ] || die "openconnect: staging lost libopenconnect.so"
  strip_so "$stage"/*.so
}

build_hev() {
  local stage=$1 src="$WORK/src/hev" proj="$WORK/hev-proj" out
  # Unpatched upstream hev-socks5-tunnel via its own Android.mk.
  # NOTE: the per-flow callback (TProxyAllowFlow) the old bundle
  # patched in is NOT in here; flowCheck is simply never called.
  clone_at https://github.com/heiher/hev-socks5-tunnel.git "$R_REF" "$src" >/dev/null
  rm -rf "$proj"; mkdir -p "$proj"
  ln -s "$src" "$proj/jni"
  log "hev $R_VERSION: ndk-build (PKGNAME=hev/htproxy)"
  (cd "$proj" && "$(ndk)/ndk-build" \
      NDK_PROJECT_PATH=. APP_BUILD_SCRIPT=jni/Android.mk \
      APP_ABI="$ABI" APP_PLATFORM="android-$API" \
      APP_CFLAGS="-O3 -DPKGNAME=hev/htproxy" \
      APP_LDFLAGS="-Wl,--build-id=none -Wl,--hash-style=gnu" \
      NDK_LIBS_OUT="$proj/libs" NDK_OUT="$proj/obj" -j"$(nproc)")
  out="$proj/libs/$ABI/libhev-socks5-tunnel.so"
  [ -s "$out" ] || die "hev: ndk-build produced no libhev-socks5-tunnel.so"
  cp "$out" "$stage/libhev-socks5-tunnel.so"
  strip_so "$stage/libhev-socks5-tunnel.so"
}

# Zig version the checked-out zeptun asks for (build.zig.zon), so the
# toolchain follows upstream instead of a pin here going stale.
ensure_zig() {
  local want=$1 dir tarball name
  if command -v zig >/dev/null 2>&1 && [ "$(zig version)" = "$want" ]; then
    command -v zig; return 0
  fi
  dir="$WORK/zig-$want"
  if [ ! -x "$dir/zig" ]; then
    mkdir -p "$WORK"
    # Tarball naming changed at 0.15: zig-x86_64-linux-<v> (new) vs
    # zig-linux-x86_64-<v> (old). Try both on ziglang.org.
    for name in "zig-x86_64-linux-$want" "zig-linux-x86_64-$want"; do
      tarball="$WORK/$name.tar.xz"
      if curl -fsSL --retry 3 -o "$tarball" \
           "https://ziglang.org/download/$want/$name.tar.xz"; then
        rm -rf "$dir" "$WORK/$name"
        tar -xJf "$tarball" -C "$WORK"
        mv "$WORK/$name" "$dir"
        break
      fi
    done
  fi
  [ -x "$dir/zig" ] || die "zeptun: could not obtain Zig $want from ziglang.org"
  printf '%s\n' "$dir/zig"
}

build_zeptun() {
  local stage=$1 src="$WORK/src/zeptun" want zig jni lib
  clone_at https://github.com/Noisemux/zeptun.git "$R_REF" "$src" >/dev/null
  want=$(sed -n 's/.*minimum_zig_version[[:space:]]*=[[:space:]]*"\([^"]*\)".*/\1/p' \
           "$src/build.zig.zon" | head -1)
  [ -n "$want" ] || want=0.16.0
  zig=$(ensure_zig "$want")
  log "zeptun $R_VERSION: upstream scripts/build_android.sh with Zig $want"
  # Upstream defaults ABIS to all four; build only ours. Its
  # build.zig already carries arm-linux-androideabi/armeabi-v7a.
  (cd "$src" && PATH="$(dirname "$zig"):$PATH" ABIS="$ABI" \
    ANDROID_NDK_HOME="$(ndk)" sh scripts/build_android.sh)
  jni=$(find "$src" \( -path "*$ABI*" -o -path '*aarch64*' \) \
          -name 'libzeptun-jni.so' -type f | head -1)
  [ -n "$jni" ] || die "zeptun: build_android.sh produced no $ABI libzeptun-jni.so"
  cp "$jni" "$stage/libzeptun-jni.so"
  lib=$(find "$src" \( -path "*$ABI*" -o -path '*aarch64*' \) \
          -name 'libzeptun.so' -type f | head -1)
  [ -n "$lib" ] && cp "$lib" "$stage/libzeptun.so"
  strip_so "$stage"/*.so
}

build_rakhsh() {
  local stage=$1 out
  # Vendored in this repo (native/rakhsh*); no download at all.
  cargo_ndk_build "$ROOT/native/rakhsh-jni" --locked
  out="$WORK/cargo-target/$RUST_TARGET/release/librakhsh_jni.so"
  [ -s "$out" ] || die "rakhsh: cargo produced no librakhsh_jni.so"
  cp "$out" "$stage/librakhsh_jni.so"
  strip_so "$stage/librakhsh_jni.so"
}

build_cottendns() {
  local stage=$1 src="$WORK/src/cottendns"
  clone_at https://github.com/WhiteDNS/CottenDNS.git "$R_REF" "$src" >/dev/null
  mkdir -p "$src/cmd/vexacotten"
  cp "$ROOT/native/dnscore/cotten/main.go" "$src/cmd/vexacotten/main.go"
  # File name keeps the app's existing contract (libcottedns.so).
  go_build "$src" ./cmd/vexacotten "$stage/libcottedns.so"
}


build_psiphon() {
  local stage=$1 src="$WORK/src/psiphon"
  # Upstream ConsoleClient from Psiphon-Labs/psiphon-tunnel-core, run
  # as a child process with -config/-dataRootDirectory. Pure Go.
  clone_at https://github.com/Psiphon-Labs/psiphon-tunnel-core.git "$R_REF" "$src" >/dev/null
  go_build "$src" ./ConsoleClient "$stage/libpsiphon.so" "" "-checklinkname=0"
}

build_dnstt() {
  local stage=$1 src="$WORK/src/dnstt"
  # Official dnstt-client (David Fifield, bamsoftware). The app passes
  # -udp/-dot/-doh + -pubkey + domain + listen address.
  clone_at https://www.bamsoftware.com/git/dnstt.git "$R_REF" "$src" >/dev/null
  go_build "$src" ./dnstt-client "$stage/libdnstt.so"
}

build_masterdns() {
  local stage=$1 src="$WORK/src/masterdns"
  # Upstream MasterDnsVPN client (masterking32/MasterDnsVPN, cmd/client).
  # It discovers client_config.toml / client_resolvers.txt / client.log
  # in its working directory, which the app prepares.
  clone_at https://github.com/masterking32/MasterDnsVPN.git "$R_REF" "$src" >/dev/null
  go_build "$src" ./cmd/client "$stage/libmasterdns.so"
}

# ---------------------------------------------------------------------------
# Packaging + manifest (python3: deterministic zip, JSON)
# ---------------------------------------------------------------------------

ENTRIES="$WORK/entries.tsv"

package_core() {
  local id=$1 stage=$2
  mkdir -p "$OUT"
  python3 - "$id" "$R_VERSION" "$R_KIND" "$R_SOURCE" "$R_REF" \
            "$stage" "$OUT" "$ABI" "$R_ENTRY" "$R_DISPLAY" >> "$ENTRIES" <<'PYEOF'
import hashlib, os, sys, zipfile
cid, version, kind, source, ref, stage, out, abi, entry, display = sys.argv[1:11]
files = sorted(f for f in os.listdir(stage)
               if os.path.isfile(os.path.join(stage, f)))
if not files:
    sys.exit(f"build-cores: {cid}: staging dir is empty")
if entry not in files:
    sys.exit(f"build-cores: {cid}: entry {entry} missing from staging {files}")
siblings = [f for f in files if f != entry]
safe = version.replace("/", "-").replace("+", "_")
name = f"{cid}-{safe}-android-{abi}.zip"
path = os.path.join(out, name)
with zipfile.ZipFile(path, "w", zipfile.ZIP_DEFLATED, compresslevel=9) as z:
    for f in files:
        info = zipfile.ZipInfo(f, date_time=(1980, 1, 1, 0, 0, 0))
        info.compress_type = zipfile.ZIP_DEFLATED
        info.external_attr = (0o755 if f.endswith(".so") else 0o644) << 16
        with open(os.path.join(stage, f), "rb") as fh:
            z.writestr(info, fh.read())
data = open(path, "rb").read()
print("\t".join([cid, version, kind, source, ref, name,
                 hashlib.sha256(data).hexdigest(), str(len(data)),
                 ",".join(siblings), entry, display]))
PYEOF
  log "$id $R_VERSION packaged"
}

write_manifest() {
  python3 - "$ENTRIES" "$OUT/$MANIFEST_NAME" "$ABI" <<'PYEOF'
import datetime, json, os, sys
entries, path, abi = sys.argv[1:4]
cores = []
for line in open(entries):
    cid, version, kind, source, ref, name, sha, size, files, entry, display = \
        line.rstrip("\n").split("\t")
    cores.append({
        "id": cid, "displayName": display, "version": version,
        "kind": kind, "entry": entry, "asset": name,
        "sha256": sha, "sizeBytes": int(size),
        "files": files.split(",") if files else [],
        "sourceUrl": source, "sourceRef": ref,
    })
now = datetime.datetime.now(datetime.timezone.utc)
# Trust fields inside the signed bytes: monotonic sequence
# (anti-rollback) and minSecureVersion (forced app upgrade).
# Env overrides exist for reproducible/repair publishes; a
# malformed override fails the build instead of stamping junk.
sequence = int(os.environ.get("CORES_MANIFEST_SEQUENCE") or now.timestamp())
min_secure = int(os.environ.get("CORES_MANIFEST_MIN_SECURE_VERSION") or 0)
assert sequence > 0 and min_secure >= 0, "bad sequence/minSecureVersion"
manifest = {
    "schema": 1,
    "abi": abi,
    "sequence": sequence,
    "minSecureVersion": min_secure,
    "generatedAt": now.strftime("%Y-%m-%dT%H:%M:%SZ"),
    # Anti-replay expiry; the app refuses a downloaded manifest
    # past this (weekly workflow republishes well before it).
    "expiresAt": (now + datetime.timedelta(days=45))
        .strftime("%Y-%m-%dT%H:%M:%SZ"),
    "items": cores,
}
with open(path, "w") as fh:
    json.dump(manifest, fh, indent=2)
    fh.write("\n")
print(f"manifest: {len(cores)} core(s) -> {path}", file=sys.stderr)
PYEOF
}

build_one() {
  local id=$1 stage
  resolve_core "$id"
  log "=== $id $R_VERSION (ref $R_REF, from $R_SOURCE)"
  stage=$(stage_dir "$id")
  case "$id" in
    xray) build_xray "$stage" ;;
    singbox) build_singbox "$stage" ;;
    psiphon) build_psiphon "$stage" ;;
    tor) build_tor "$stage" ;;
    geph) build_geph "$stage" ;;
    lantern) build_lantern "$stage" ;;
    aether) build_aether "$stage" ;;
    dnstt) build_dnstt "$stage" ;;
    cottendns) build_cottendns "$stage" ;;
    masterdns) build_masterdns "$stage" ;;
    openconnect) build_openconnect "$stage" ;;
    hev) build_hev "$stage" ;;
    zeptun) build_zeptun "$stage" ;;
    rakhsh) build_rakhsh "$stage" ;;
  esac
  # No core ships with an unsatisfiable DT_NEEDED (see
  # verify_runtime_libs); a missing libc++_shared.so is staged here
  # even if a builder forgot it.
  verify_runtime_libs "$id" "$stage"
  package_core "$id" "$stage"
}

# ---------------------------------------------------------------------------
# Modes
# ---------------------------------------------------------------------------

cmd_resolve() {
  local ids=${*:-$ALL_CORES} id first=1
  printf '{"items":['
  for id in $ids; do
    resolve_core "$id"
    [ $first -eq 1 ] || printf ','
    first=0
    printf '{"id":"%s","displayName":"%s","version":"%s","kind":"%s","entry":"%s","sourceUrl":"%s","sourceRef":"%s"}' \
      "$id" "$R_DISPLAY" "$R_VERSION" "$R_KIND" "$R_ENTRY" "$R_SOURCE" "$R_REF"
  done
  printf ']}\n'
}

cmd_compare() {
  # $1 resolved.json  $2 existing cores-manifest.json
  # Prints "true"/"false" on stdout; details on stderr.
  python3 - "$1" "$2" <<'PYEOF'
import json, sys
resolved = {c["id"]: c["version"]
            for c in json.load(open(sys.argv[1]))["items"]}
try:
    existing = {c["id"]: c["version"]
                for c in json.load(open(sys.argv[2]))["items"]}
except Exception as e:
    print(f"no usable existing manifest ({e}); treating as changed",
          file=sys.stderr)
    print("true"); sys.exit(0)
changed = False
for cid, version in sorted(resolved.items()):
    old = existing.get(cid)
    if old != version:
        changed = True
        print(f"{cid}: {old or '(none)'} -> {version}", file=sys.stderr)
print("true" if changed else "false")
PYEOF
}

cmd_changed() {
  # $1 resolved.json  $2 existing cores-manifest.json
  # Prints a JSON array of changed core ids on stdout; details stderr.
  python3 - "$1" "$2" <<'PYEOF'
import json, sys
resolved = {c["id"]: c["version"]
            for c in json.load(open(sys.argv[1]))["items"]}
order = "xray singbox psiphon tor geph lantern aether dnstt cottendns masterdns rakhsh openconnect hev zeptun".split()
try:
    existing = {c["id"]: c["version"]
                for c in json.load(open(sys.argv[2]))["items"]}
except Exception as e:
    print(f"no usable existing manifest ({e}); every core is changed",
          file=sys.stderr)
    print(json.dumps([c for c in order if c in resolved]
                     + [c for c in resolved if c not in order]))
    sys.exit(0)
changed = []
for cid in order + [c for c in resolved if c not in order]:
    if cid not in resolved:
        continue
    old = existing.get(cid)
    if old != resolved[cid]:
        changed.append(cid)
        print(f"{cid}: {old or '(none)'} -> {resolved[cid]}",
              file=sys.stderr)
print(json.dumps(changed))
PYEOF
}

cmd_merge() {
  # $1 parts dir (per-core artifact dirs, each with a zip + the
  # per-ABI manifest named $MANIFEST_NAME)
  # $2 out dir. $3 optional existing cores dir: cores with no fresh
  # artifact keep their committed zip + manifest entry, so an
  # incremental update touches only the cores that were rebuilt.
  # Verifies every zip against its manifest entry.
  local parts=$1 out=$2 existing=${3:-}
  mkdir -p "$out"
  python3 - "$parts" "$out" "$ABI" "$existing" "$MANIFEST_NAME" "$SUMS_NAME" <<'PYEOF'
import datetime, hashlib, json, os, shutil, sys
parts, out, abi, existing, manifest_name, sums_name = sys.argv[1:7]
cores, seen = [], set()
for root, _dirs, files in os.walk(parts):
    if manifest_name not in files:
        continue
    frag = json.load(open(os.path.join(root, manifest_name)))
    if frag.get("abi") not in (None, "", abi):
        continue
    for core in frag["items"]:
        if core["id"] in seen:
            sys.exit(f"merge: duplicate core {core['id']}")
        seen.add(core["id"])
        src = os.path.join(root, core["asset"])
        if not os.path.isfile(src):
            sys.exit(f"merge: {core['id']}: {core['asset']} missing")
        data = open(src, "rb").read()
        if hashlib.sha256(data).hexdigest() != core["sha256"] \
                or len(data) != core["sizeBytes"]:
            sys.exit(f"merge: {core['id']}: zip does not match its manifest")
        shutil.copyfile(src, os.path.join(out, core["asset"]))
        cores.append(core)
if not cores:
    sys.exit("merge: no core artifacts found")
if existing and os.path.isfile(os.path.join(existing, manifest_name)):
    # Incremental publish: keep every committed core that was not
    # rebuilt in this run exactly as it is (same zip bytes, same
    # manifest entry). A rebuilt core replaces its old entry; a core
    # whose rebuild failed keeps its previous published version
    # instead of vanishing from the manifest.
    old = json.load(open(os.path.join(existing, manifest_name)))
    for core in old["items"]:
        if core["id"] in seen:
            continue
        src = os.path.join(existing, core["asset"])
        if not os.path.isfile(src):
            print(f"merge: keeping {core['id']} skipped, "
                  f"{core['asset']} not in {existing}", file=sys.stderr)
            continue
        data = open(src, "rb").read()
        if hashlib.sha256(data).hexdigest() != core["sha256"] \
                or len(data) != core["sizeBytes"]:
            sys.exit(f"merge: committed {core['id']} zip does not "
                     "match its manifest; refusing to republish it")
        shutil.copyfile(src, os.path.join(out, core["asset"]))
        cores.append(core)
        print(f"merge: {core['id']} unchanged, kept as published",
              file=sys.stderr)
order = "xray singbox psiphon tor geph lantern aether dnstt cottendns masterdns rakhsh openconnect hev zeptun".split()
cores.sort(key=lambda c: order.index(c["id"]) if c["id"] in order else 99)
now = datetime.datetime.now(datetime.timezone.utc)
sequence = int(os.environ.get("CORES_MANIFEST_SEQUENCE") or now.timestamp())
min_secure = int(os.environ.get("CORES_MANIFEST_MIN_SECURE_VERSION") or 0)
assert sequence > 0 and min_secure >= 0, "bad sequence/minSecureVersion"
manifest = {
    "schema": 1, "abi": abi,
    "sequence": sequence,
    "minSecureVersion": min_secure,
    "generatedAt": now.strftime("%Y-%m-%dT%H:%M:%SZ"),
    "expiresAt": (now + datetime.timedelta(days=45))
        .strftime("%Y-%m-%dT%H:%M:%SZ"),
    "items": cores,
}
with open(os.path.join(out, manifest_name), "w") as fh:
    json.dump(manifest, fh, indent=2); fh.write("\n")
with open(os.path.join(out, sums_name), "w") as fh:
    for c in cores:
        fh.write(f"{c['sha256']}  {c['asset']}\n")
print(f"merged {len(cores)} core(s) into {out}", file=sys.stderr)
PYEOF
}

main() {
  command -v python3 >/dev/null 2>&1 || die "python3 is required"
  case "${1:-}" in
    --list) echo "$ALL_CORES" | tr ' ' '\n' ;;
    --resolve) shift; cmd_resolve "$@" ;;
    --compare) shift; [ $# -eq 2 ] || die "usage: --compare <resolved.json> <manifest.json>"
               cmd_compare "$1" "$2" ;;
    --changed) shift; [ $# -eq 2 ] || die "usage: --changed <resolved.json> <manifest.json>"
               cmd_changed "$1" "$2" ;;
    --merge) shift; { [ $# -eq 2 ] || [ $# -eq 3 ]; } || die "usage: --merge <parts-dir> <out-dir> [existing-cores-dir]"
             cmd_merge "$@" ;;
    --help|-h) sed -n '2,45p' "$0" ;;
    *)
      local ids=${*:-$ALL_CORES} id
      mkdir -p "$OUT" "$WORK"
      : > "$ENTRIES"
      for id in $ids; do build_one "$id"; done
      write_manifest
      ls -lh "$OUT" >&2
      ;;
  esac
}

main "$@"
