<p align="center">
  <img src="docs/assets/icon.png" width="112" alt="Vexa">
</p>

<h1 align="center">Vexa</h1>

<p align="center"><b>Every way through, in one app.</b><br>
A multi-engine VPN and proxy client for Android, with engine cores downloaded on demand.</p>

<p align="center">
  <a href="https://github.com/mosi-g/Vexa/releases"><b>Download</b></a> ·
  <a href="#quick-start">Quick start</a> ·
  <a href="#engines">Engines</a> ·
  <a href="docs/BUILD.md">Build</a> ·
  <a href="README.fa.md">فارسی</a> ·
  <a href="README.ja.md">日本語</a>
</p>


<p align="center">
  <a href="docs/Vexa-diagram-explainer.mp4">
    <img src="docs/screenshots/explainer-poster.jpg" width="720" alt="Watch the one-minute Vexa explainer video">
  </a>
  <br>
  <b><a href="docs/Vexa-diagram-explainer.mp4">▶ Watch the one-minute explainer</a></b> — how Vexa works, narrated by Pari.
</p>

---

When one route is blocked, the next one is already installed. Vexa is maintained by **mosi** and built on [ZedSecure](https://github.com/CluvexStudio/ZedSecure) by CluvexStudio.

- **Many engines:** Xray, sing-box, Psiphon, Tor, Geph, Lantern, DNS tunnels, WireGuard, OpenConnect, IKEv2, SSH and more.
- **Free accounts:** Firefox VPN, Windscribe, Proton VPN, WARP and others, installed as subscriptions.
- **Over Aether:** carry other connections inside a Cloudflare WARP tunnel.
- **Auto-select:** test all servers, move to the fastest and fail over on its own.
- **Private by design:** no Vexa account, no backend, no analytics.
- **Small APK:** you download only the cores you use.

## Screenshots

| Connected (Psiphon over Aether) | Accounts | Tunnels |
|---|---|---|
| ![Connected](docs/screenshots/connected.jpg) | ![Accounts](docs/screenshots/accounts.jpg) | ![Tunnels](docs/screenshots/tunnels.jpg) |

| Cores | Over Aether | Privacy |
|---|---|---|
| ![Cores](docs/screenshots/cores.jpg) | ![Over Aether](docs/screenshots/over-aether.jpg) | ![Privacy](docs/screenshots/privacy.jpg) |

## Quick start

> [!IMPORTANT]
> **Upgrading from an older Vexa?** Version 2.0.0 has a different signature and data format, so it does not install over the old app. First export a `.vexa` backup, then uninstall the old version, install 2.0.0 and restore the backup.

1. Download the APK from [Releases](https://github.com/mosi-g/Vexa/releases) and install it. **ARM64 (`arm64-v8a`) only**, Android 7.0 or newer.
2. Open **Settings → Cores** and download the cores tagged **Required**: zeptun, Xray, sing-box and hev-socks5-tunnel.
3. Download any other core you plan to use.
4. Add a server (link, subscription, QR code, file or account) and connect.

**Core downloads failing?** On filtered networks, set up **DNS-over-HTTPS** at the top of Settings. It is used only for core downloads and updates.

If a profile's core is missing, the connection **fails closed**: traffic stays blocked instead of going direct.

## Over Aether

Aether (MASQUE/WireGuard over Cloudflare WARP) can carry other sections inside itself, so a filtered line only sees Aether. In **Settings → Over Aether**, switch it on separately for subscription links, Windscribe, Proton, Firefox, Psiphon or Tor. If Aether cannot come up, the connection fails closed.

<details>
<summary><b>Tips and caveats</b></summary>

- Only turn a section on if its configs do not work directly.
- Ping tests for a switched-on section also go through Aether and read
  higher than the real value — they only prove the config can connect.
  Connect first for the real ping.
- With Psiphon over Aether on, do not set Psiphon to CDN auto mode.
- Tor bridge transports that cannot dial through a proxy stay blocked
  instead of going direct.
- Changing a switch applies to the next connection; reconnect to move a
  live tunnel.
- Manual chains and routing-rule outbounds do not yet follow these switches.

</details>

## Features

- **Import:** share links, subscriptions, Xray and sing-box JSON, `.ovpn`, Amnezia `vpn://` links and QR codes. Legacy configs are migrated.
- **Chaining:** in both directions, for example Xray over Tor or Tor over Xray.
- **Tools:** real-route ping, speed test, MTU finder, DNS resolver scanner and live log.
- **Route map:** shows the path from your home country (read offline from the SIM or network) to the exit. Turn off **Automatic geolocation** to disable location lookups.
- **Design:** one light, flat interface (Vexa Minimal), made to stay fast and readable.
- **Languages:** English, فارسی, Español, Русский and 中文.

## Engines

No engine ships inside the APK. Each core is built from its upstream source by `tools/build-cores.sh`. The DNS resolver scanner is the exception and is built into the app.

<details>
<summary><b>All engines and their sources</b></summary>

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

</details>

## Accounts

Find them in the **Accounts** section. Sessions are sealed on your device, so refreshing needs no new login.

<details>
<summary><b>All account providers</b></summary>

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

</details>

## Privacy and security

- **Nothing is collected.** See [PRIVACY.md](PRIVACY.md) and [SECURITY.md](SECURITY.md).
- **Protection:** kill switch, screenshot blocking on sensitive screens, password on the local proxy, IPv6/DNS toggles and strict route.
- **Encrypted backups only:** `.vexa` files use Argon2id + AES-256-GCM and need a password of 8+ characters.
- **Redacted logs:** passwords, keys and addresses are removed before you copy or share. Nothing is uploaded.
- **Verified cores:** the core list is signed with Ed25519, and every download is checked by SHA-256.

<details>
<summary><b>How core updates are verified</b></summary>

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

</details>

<details>
<summary><b>Permissions and backup details</b></summary>

- **Backup/export is always encrypted.** Backing up everything or
  exporting settings requires a password (at least 12 characters); the
  file (`.vexa`, Argon2id + AES-256-GCM) never contains plaintext server
  keys or passwords, and there is no unencrypted export. Restoring
  decrypts and validates the file before applying anything, so a wrong
  password or a damaged file changes nothing. Old backups (including
  legacy `.zsx` files, with or without a password) can still be restored;
  unencrypted ones only after a clear warning.
- **`QUERY_ALL_PACKAGES`** is kept for per-app proxy (split tunnel): the
  picker must list every installed app, including non-launchable
  system/background apps, so any of them can be routed or excluded. A
  narrower `<queries>` declaration would hide those apps. The list is
  shown only in the picker and never leaves the device.

</details>

<details>
<summary><b>Cleartext (http://) policy</b></summary>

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

</details>

## Known limits

- ARM64 only: no `armeabi-v7a`, `x86` or `x86_64` APKs.
- Ping over Aether reads higher than the real latency. Use it to rank servers, then connect to see the true value.
- Tor, hev-socks5-tunnel and OpenConnect are built without the old fork patches, so Tor fake-SNI, hev flowCheck and OpenConnect SSO may not work.
- sing-box outbound types missing from the official core (such as Naive) fail closed with a message.

## Building

```sh
./tools/get-cores.sh android     # bundled geo data only (hash-pinned)
./gradlew :app:assembleDebug     # debug APK (arm64-v8a)
./tools/build-cores.sh --list    # list downloadable cores
./tools/build-cores.sh xray tor  # build selected cores
```

Signing, CI and clean builds are covered in [docs/BUILD.md](docs/BUILD.md). This is an Android-only fork: the base app's desktop and iOS sources are not included.

## Credits and license

Vexa is based on [ZedSecure](https://github.com/CluvexStudio/ZedSecure), and all credit for the original app and its engine integration goes to its authors. Vexa is licensed under [AGPL-3.0](LICENSE). sing-box, Psiphon and sing-openvpn are GPL-3.0 and keep their own licence. Every third-party component is listed in [NOTICE](NOTICE).

Service names and trademarks belong to their owners. Vexa is not affiliated with or endorsed by them.
