<p align="center">
  <img src="docs/assets/icon.png" width="112" alt="Vexa">
</p>

<h1 align="center">Vexa</h1>

<p align="center">Every way through, in one app — modular cores, downloaded on demand.</p>

<p align="center">
  <a href="https://github.com/mosi-g/Vexa">Vexa repository</a> ·
  <a href="https://github.com/CluvexStudio/ZedSecure">Base app: ZedSecure</a> ·
  <a href="LICENSE">Licence (AGPL-3.0)</a> ·
  <a href="NOTICE">Third-party notices</a> ·
  <a href="README.fa.md">فارسی</a>
</p>

## What is Vexa?

Vexa is a multi-engine VPN and proxy client for Android,
maintained by **mosi**. Version 2.0.0 replaces the previous Vexa
entirely (`com.vexa.vpn`): **uninstall the old version before
installing** (different signature and data format; export a `.vexa`
backup from the old app first if you want your profiles, then
restore it here). In this version **no engine core is bundled in
the APK**: cores are downloaded on demand
from this repository's `cores` release (the Cores page at the top of Settings), each one
built in CI from its own upstream source by `tools/build-cores.sh`,
verified by SHA-256 against `cores-manifest.json`, and installed with
the previous version kept for rollback. A profile whose core is not
installed fails closed — traffic stays blocked, nothing leaks direct.
It is built on the open-source
[ZedSecure](https://github.com/CluvexStudio/ZedSecure) app by CluvexStudio —
all credit for the original app and its engine integration goes to the
ZedSecure authors — and reshaped into its own product: one design, its own
name and icon, and extra free-account engines on top. Vexa keeps the same
[AGPL-3.0](LICENSE) licence as its base.

The idea is simple: when one route is blocked, the next one is already
installed. Xray and sing-box carry the usual protocols, Psiphon, Tor, Geph
and Lantern connect with no server of your own, DNS tunnels work on networks
that let little more than DNS through, and WireGuard, AmneziaWG, OpenConnect
and IKEv2 connect to servers you already run. Free-account providers install
their servers as subscriptions automatically, engines can be chained through
each other (including over Aether/WARP), and one tap tests every server and
moves the connection to the fastest one.

## Screenshots

| Connected (Psiphon over Aether) | Accounts | Tunnels |
|---|---|---|
| ![Connected](docs/screenshots/connected.jpg) | ![Accounts](docs/screenshots/accounts.jpg) | ![Tunnels](docs/screenshots/tunnels.jpg) |

| Cores | Over Aether | Privacy |
|---|---|---|
| ![Cores](docs/screenshots/cores.jpg) | ![Over Aether](docs/screenshots/over-aether.jpg) | ![Privacy](docs/screenshots/privacy.jpg) |

![Architecture](docs/screenshots/architecture.jpg)

*Architecture diagram by GitDiagram.*

## Install

1. Download the **arm64** APK from
   [Releases](https://github.com/mosi-g/Vexa/releases) (Android ARM64 only).
2. **Uninstall the previous Vexa first** — 2.0.0 has a different signature
   and data format and does not install over it. Export a `.vexa` backup
   from the old app first if you want your profiles, then restore it here.
3. On first run the app sends you to **Settings → Cores**: download the
   mandatory cores first (**zeptun, Xray, sing-box, hev-socks5-tunnel**,
   tagged "Required"), then any other core you plan to use. No core is
   bundled in the APK; a profile whose core is missing fails closed.
4. If core downloads fail on a filtered network, set up DNS-over-HTTPS at
   the top of the Cores page — it is used **only** for core downloads and
   updates and affects nothing else in the app.

## Over Aether

Aether (MASQUE/WireGuard over Cloudflare WARP) can carry other sections
inside itself, so a filtered line only ever sees Aether. In
**Settings → Over Aether** each section has its own switch: subscription
links, Windscribe, Proton, Firefox, Psiphon and Tor. A switched-on section
fetches and runs its configs inside the Aether tunnel; if the carrier
cannot come up, the connection **fails closed** instead of leaking direct.
UDP passes through, so carried WireGuard stays suitable for gaming.

- Only turn a section on if its configs do not work directly.
- Ping tests for a switched-on section also go through Aether and read
  higher than the real value — they only prove the config can connect.
  Connect first for the real ping.
- With Psiphon over Aether on, do not set Psiphon to CDN auto mode.
- Tor bridge transports that cannot dial through a proxy stay blocked
  instead of going direct.
- Changing a switch applies to the next connection; reconnect to move a
  live tunnel.

## Design — Vexa Minimal

- **One design only:** Vexa Minimal, a light, flat interface with no
  background artwork or glass effects, so the app stays fast and the
  settings list stays readable.
- **Home** is built around the route map (your remembered home location to
  the current exit), a rectangular connect button, the connection card
  (IP, location, ping) and live download/upload speed cards.
- **The home country** on the map is read offline from the mobile network or
  SIM; no request is sent and no city is stored. The **Automatic
  geolocation** setting (Settings, on by default) can turn it all off: no
  home-country read, no setup region guess, no automatic exit-location
  lookup on the map and no server-country lookups, and the remembered
  home country is forgotten. A manual map refresh still works when you
  ask for it.

## Setup: cores, privacy and DNS-over-HTTPS

Right under the app name at the top of Settings there is one setup group:
**DNS-over-HTTPS setup**, **Cores** and **Privacy**.

- **Cores** lists every downloadable core with its installed and available
  version and size, and downloads, updates or removes it. The Add-server
  menu shows the same state per core (not installed / update available /
  installed) next to every account or tunnel that needs one, and tapping an
  entry whose core is missing opens the Cores page.
- **DNS-over-HTTPS setup** is for networks where forged DNS answers or
  filtering break downloads. The app resolves the real server address
  through a built-in list of DNS-over-HTTPS providers (Cloudflare, Google,
  Quad9, AdGuard, Mullvad, OpenDNS and more, including no-SNI direct-IP
  variants), tests them itself, pins the address it got,
  and still verifies the TLS certificate against the original host name.
  Forged answers (private, loopback or CGNAT addresses) are never pinned.
  The setup page shows which provider last connected and can test them all.
  One switch controls this path, and it is for core downloads only (on by
  default). Subscription links and account traffic — sign-in, config
  fetches and account creation, including Proton guest accounts — always
  connect directly.
- After the first-run setup, a one-time dialog asks you to set up
  DNS-over-HTTPS, because downloading cores needs it on filtered
  networks. If every provider fails on your line,
  there is a clear way out so the app never locks you out.

Core downloads themselves are incremental: the weekly `cores-update`
workflow compares each core's latest upstream version with the published
`cores` release manifest and rebuilds and republishes only the cores that
changed (a manual run can force a full rebuild). In the app, only the core
you tap is downloaded, its SHA-256 is checked against the manifest before
install, and the previous version is kept for rollback. The manifest
itself is signed with Ed25519 (`cores-manifest.json.sig` in the `cores`
release): the app verifies it against the public key pinned in the app
and refuses an unsigned or wrongly signed manifest, so no core is ever
downloaded from an unauthenticated list. The signing private key exists
only as the `CORES_MANIFEST_SIGNING_KEY` GitHub Actions secret — the
maintainer puts it in **Settings → Secrets and variables → Actions**
(PEM form) and runs `cores-update` once with `force`; without the
secret the workflow stops and publishes nothing. Generating/rotating
the key pair is documented in
[docs/BUILD.md](docs/BUILD.md#signing-the-cores-manifest-ed25519).
Downloadable geo data (`geoip.dat`/`geosite.dat`) is likewise checked
against SHA-256 pins in the app source and fetched only from the exact
pinned release, never `latest`; a hash mismatch is refused and the
geo files already on the device stay in use.

## Engines

No engine below ships in the APK. Each downloadable core is built from
its own upstream source (the **Reference** column) by
`tools/build-cores.sh` and published to the `cores` release; licences
are listed in [NOTICE](NOTICE). The DNS resolver scanner is the one
exception: it is built into the app itself (real DNS queries over UDP and
TCP, with fake-response detection), so it needs no downloadable core and
no third-party prebuilt.

| Engine | Carries | Reference |
|---|---|---|
| Xray | VLESS with Reality, Vision and XHTTP, VMess, Trojan, Shadowsocks, Hysteria2, WireGuard, AmneziaWG, SOCKS, HTTP, MASQUE | [XTLS/Xray-core](https://github.com/XTLS/Xray-core) · [AndroidLibXrayLite](https://github.com/2dust/AndroidLibXrayLite) |
| sing-box | TUIC, AnyTLS, ShadowTLS, OpenVPN `.ovpn` files, and plain sing-box JSON (types the official core does not ship, such as Naive, fail closed with a clear message) | [SagerNet/sing-box](https://github.com/SagerNet/sing-box) · [sing-openvpn](https://github.com/SagerNet/sing-openvpn) |
| Extra protocols | mieru, Sudoku, TrustTunnel, ShadowQUIC, Juicity profiles are recognised on import; ones the downloaded official core cannot run fail closed instead of crashing it | [enfein/mieru](https://github.com/enfein/mieru) · [sing-box-extended](https://github.com/shtorm-7/sing-box-extended) · [MetaCubeX/mihomo](https://github.com/MetaCubeX/mihomo) |
| WireGuard / AmneziaWG | WireGuard and AmneziaWG (junk-packet obfuscation) profiles | [wireguard.com](https://www.wireguard.com) · [amneziawg-go](https://github.com/amnezia-vpn/amneziawg-go) |
| Aether | MASQUE / WireGuard over Cloudflare WARP, also usable as a carrier ("Over Aether"), with exit-country choice | [CluvexStudio/Aether](https://github.com/CluvexStudio/Aether) · [patterniha/PattNG](https://github.com/patterniha/PattNG) |
| Psiphon | Psiphon's own network over its official fronted-meek transports; no server of yours needed | [Psiphon-Labs/psiphon-tunnel-core](https://github.com/Psiphon-Labs/psiphon-tunnel-core) · [psiphon.ca](https://psiphon.ca) |
| Lantern | Lantern's own network (radiance core), server list fetched by the core | [getlantern/radiance](https://github.com/getlantern/radiance) · [lantern.io](https://lantern.io) |
| Geph | Geph's own network (geph5 core), free account created in-app, direct only | [geph-official/geph5](https://github.com/geph-official/geph5) · [geph.io](https://geph.io) |
| Tor | Tor with obfs4, Snowflake and Conjure bridges, exit-country choice | [torproject.org](https://www.torproject.org) · [Tor source](https://gitlab.torproject.org/tpo/core/tor) |
| DNS tunnels | DNSTT, MasterDNS, CottenDNS and DoH, over UDP, DoT or DoH | [dnstt](https://www.bamsoftware.com/software/dnstt/) · [masterking32/MasterDnsVPN](https://github.com/masterking32/MasterDnsVPN) · [WhiteDNS/CottenDNS](https://github.com/WhiteDNS/CottenDNS) |
| WhiteDNS | WhiteDNS panel subscriptions install MasterDNS and CottenDNS profiles | [github.com/WhiteDNS](https://github.com/WhiteDNS) |
| Rakhsh | the Rakhsh tunnel (wss, quicv2, kcp, tcp routes); server-side guide in [docs/rakhsh-server.md](docs/rakhsh-server.md) | [CluvexStudio/rakhsh](https://github.com/CluvexStudio/rakhsh) |
| OpenConnect | Cisco AnyConnect and compatible gateways | [openconnect](https://gitlab.com/openconnect/openconnect) · [infradead.org/openconnect](https://www.infradead.org/openconnect/) |
| IKEv2 | IKEv2/IPsec through the IPsec client built into Android | [strongSwan](https://www.strongswan.org) (protocol reference) |
| SSH | SSH tunnel on its own, or through any of the above | [JSch](https://github.com/mwiede/jsch) |
| TUN layer | device-wide tunnel plumbing under every engine | [Noisemux/zeptun](https://github.com/Noisemux/zeptun) · [heiher/hev-socks5-tunnel](https://github.com/heiher/hev-socks5-tunnel) |

## Accounts

Free-account providers live in the **Accounts** section. Each one installs
its servers as a subscription, keeps its session sealed on-device so
refreshing needs no re-login, and has a "Check account" sheet with the
account details and its own "fetch servers again" action. No provider code
is shipped for these integrations unless [NOTICE](NOTICE) says so; they are
original code written from each service's public protocol behaviour, using
your own account/session on your device.

| Account | What it does | Reference |
|---|---|---|
| Firefox VPN | Mozilla's free built-in VPN. Browser sign-in on Mozilla's own page (the password never reaches the app), servers as a subscription with ping, TCP only (ports 80/443/8080/8443), direct only | [mozilla.org](https://www.mozilla.org) · [firefox.com](https://www.firefox.com) |
| Windscribe | One login installs every server the account allows | [windscribe.com](https://windscribe.com) |
| Proton VPN | One login — or one tap for a guest account — installs every server the account allows, over WireGuard | [protonvpn.com](https://protonvpn.com) |
| Amnezia (WARP) | Free Cloudflare WARP identity created on-device (private key never leaves the phone), endpoints scanned with real-delay tests, fastest installed as AmneziaWG profiles | [amnezia.org](https://amnezia.org) · [Cloudflare WARP](https://one.one.one.one) |
| Geph | Free account created in-app (proof-of-work), Geph network servers as profiles | [geph.io](https://geph.io) · [geph-official/geph5](https://github.com/geph-official/geph5) |
| Lantern | Lantern network with no sign-up; core fetches its own server list | [lantern.io](https://lantern.io) · [getlantern/radiance](https://github.com/getlantern/radiance) |
| WhiteDNS | Panel subscription link installs MasterDNS and CottenDNS profiles | [github.com/WhiteDNS](https://github.com/WhiteDNS) |
| Rakhsh | Paste a Rakhsh entry config (TOML); one profile per route. Server-side setup: [docs/rakhsh-server.md](docs/rakhsh-server.md) | [CluvexStudio/rakhsh](https://github.com/CluvexStudio/rakhsh) |

## Features

- Imports share links, subscriptions, Xray and sing-box JSON, `.ovpn`,
  Amnezia `vpn://` links and QR codes
- Auto-select keeps the tunnel on the fastest server and fails over on its own
- Chains in both directions, for example Xray over Tor or Tor over Xray,
  plus internal "Over Aether" carrying per account/tunnel
- Ping follows the real route (through the carrier when there is one);
  Firefox servers support TCP ping and real-delay tests too
- Speed test, MTU finder, the built-in DNS resolver scanner and a live log
- Xray configs are generated in the current flat outbound format, and
  legacy Xray/sing-box configs are migrated on import
- English, Persian, Russian and Chinese

## Privacy, backup and permissions

- **No account, no backend of ours, no analytics.** The privacy page
  (Settings) holds the kill switch (block all traffic if the VPN drops,
  then reconnect), screenshot blocking in sensitive sections only
  (account sheets, sign-in, passwords, export/import), a password on the
  local SOCKS/HTTP proxy, LAN sharing restricted to Wi-Fi/hotspot with a
  clear "not encrypted" warning, IPv6 and local-DNS toggles and strict
  route. Defaults are the safe ones.
- **Backup/export is always encrypted.** Backing up everything or
  exporting settings requires a password (at least 8 characters); the
  file (`.vexa`, Argon2id + AES-256-GCM) never contains plaintext server
  keys or passwords, and there is no unencrypted export. Restoring
  decrypts and validates the file before applying anything, so a wrong
  password or a damaged file changes nothing. Old backups (including
  legacy `.zsx` files, with or without a password) can still be restored;
  unencrypted ones only after a clear warning.
- **Error report** (Settings) builds a short, understandable summary
  plus recent log lines with passwords, tokens, keys, server addresses
  and IP addresses removed. It is only copied or shared when you choose
  to; nothing is uploaded. Copied/shared logs are redacted the same way.
- **`QUERY_ALL_PACKAGES`** is kept for per-app proxy (split tunnel): the
  picker must list every installed app, including non-launchable
  system/background apps, so any of them can be routed or excluded. A
  narrower `<queries>` declaration would hide those apps. The list is
  shown only in the picker and never leaves the device.
- **Android builds are ARM64 only** (`arm64-v8a` split); there are no
  `armeabi-v7a`, `x86` or `x86_64` Android APKs.

## Honest limits

- **ARM64 only.** No armeabi-v7a, x86 or x86_64 APKs.
- Tor, hev-socks5-tunnel and OpenConnect are built from their official
  upstreams without the old fork patches, so Tor fake-SNI, hev flowCheck
  and OpenConnect SSO may not work.
- Real-delay ping sweeps over Aether read inflated compared with the
  connected ping; use them for ranking/connectivity, not as true latency.
- sing-box configs using outbound types the official core does not ship
  (for example Naive) fail closed with a clear message.
- Manual chains and routing-rule outbounds do not yet pass through the
  Over Aether section switches.

## Building

```sh
./tools/get-cores.sh android     # bundled geo data only (hash-pinned)
./gradlew :app:assembleDebug     # debug APK (ARM64 only: arm64-v8a split)
./tools/build-cores.sh --list    # downloadable cores
./tools/build-cores.sh xray tor  # build cores from upstream source
```

The APK bundles only the hash-pinned geo data; every engine core is
downloadable (see above). Debug builds in CI are signed from the
stable `DEBUG_KEYSTORE_BASE64` repository secret when it exists, so
each debug build installs over the previous one (package
`com.vexa.vpn.debug`); without the secret CI falls back to an
ephemeral per-run key. This is an Android-only fork; the desktop and iOS
sources of the base app are not included here.

GitHub Actions workflows in this repository: **check** (compile check and
unit tests), **debug-apk**, **clean-build** (weekly, no cache),
**cores-update** (weekly or manual: rebuild only the cores whose upstream
moved and publish them to the `cores` release; `force` rebuilds all),
**instrumentation**, **pin-cores** and **release-android** (manual, or
on a `v*` tag).

## Where each part comes from

Vexa is based on [ZedSecure by CluvexStudio](https://github.com/CluvexStudio/ZedSecure)
(AGPL-3.0); the app code here is that codebase plus Vexa's own changes,
under the same licence, with copyright notices kept. Third-party cores are
not copied into the app code and not bundled in the APK: each is fetched
from its own upstream repository, built in CI as a separate
executable/library, and downloaded by the app from the `cores` release,
exactly as [NOTICE](NOTICE) describes. Where a feature was only *modelled* on another
app, the mechanism was studied and the code written here; that is stated in
[NOTICE](NOTICE) and in the account sections above. Trademarks and service
names (Firefox, Mozilla, Windscribe, Proton VPN, Lantern, Psiphon,
Tor, Geph, Amnezia, …) belong to their owners; this project is not
affiliated with or endorsed by them, and account features use your own
account/session on your device.

## Cleartext (http://) policy

On Android the platform HTTP stack and WebViews are https-only
(Network Security Config, `usesCleartextTraffic=false`), with two
narrow exceptions that carry no credentials: the
`www.gstatic.com` generate_204 delay probe and loopback
(`localhost`/`127.0.0.1`) for local engine endpoints. Account APIs,
update checks, geo/IP lookups and sign-in pages therefore fail
closed instead of ever downgrading to cleartext.

One deliberate exception remains: a subscription link you add
yourself with `http://` still works. Arbitrary subscription hosts
cannot be allowlisted in the static Network Security Config, so
that fetch uses the app's raw HTTP client instead of the platform
stack. The link and server list then travel unencrypted and can be
read or changed on the way — prefer the `https://` version from
your provider when one exists. Other user-entered addresses (DoH
servers, IP-lookup and delay-test URLs) need `https://`, apart
from the generate_204 probe above. Traffic inside a tunnel config
(native cores, your `http://` proxy/server endpoints) is not
affected by this policy.

## License

[AGPL-3.0](LICENSE), same as the base app ZedSecure. The core also links
sing-box, Psiphon and sing-openvpn, which are GPL-3.0; section 13 of
GPL-3.0 allows combining them with AGPL-3.0 code, and each keeps its own
licence. See [NOTICE](NOTICE) for every third-party component.
