<p align="center">
  <img src="docs/assets/icon.png" width="112" alt="Vexa">
</p>

<h1 align="center">Vexa</h1>

<p align="center">Every way through, in one app — dark neon glass.</p>

<p align="center">
  <a href="https://github.com/mosi-g/Vexa">Vexa repository</a> ·
  <a href="https://github.com/CluvexStudio/ZedSecure">Base app: ZedSecure</a> ·
  <a href="LICENSE">Licence (AGPL-3.0)</a> ·
  <a href="NOTICE">Third-party notices</a>
</p>

## What is Vexa?

Vexa is a multi-engine VPN and proxy client for Android, maintained by
**mosi**. It is built on the open-source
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

## Design — Vexa Liquid Glass

- **One design only:** Liquid Glass, always in its dark neon appearance —
  near-black navy with teal-green and violet aurora glows, translucent dark
  glass cards with glowing teal-to-violet gradient rims, and the cut-glass
  facet seams and diagonal gloss streaks of the Vexa icon across cards,
  buttons and the bottom navigation bar.
- **Home** is built around the route map (your remembered home location to
  the current exit), a rectangular connect button, the connection card
  (IP, location, ping) and live download/upload speed cards.
- **The map checks your home location automatically** every time the app
  opens while no VPN is up, and remembers it — so the origin side of the
  route stays correct even while connected through an exit elsewhere.
- Glowing status dots, bright green ping values, pill glass buttons
  ("Check account", "Update") and a glass tab bar with a circular search
  button, consistently across Home, Servers, Settings and account sheets.

## Engines

| Engine | Carries |
|---|---|
| Xray | VLESS with Reality, Vision and XHTTP, VMess, Trojan, Shadowsocks, Hysteria2, WireGuard, AmneziaWG |
| sing-box | TUIC, Naive, AnyTLS, ShadowTLS, OpenVPN `.ovpn` files, and plain sing-box JSON |
| Aether | MASQUE / WireGuard over Cloudflare WARP, also usable as a carrier ("Over Aether") |
| Psiphon | Psiphon's own network (incl. CDN auto mode); no server of yours needed |
| Lantern | Lantern's own network (radiance core), server list fetched by the core |
| Geph | Geph's own network (geph5 core), free account created in-app, direct only |
| Tor | obfs4, Snowflake and Conjure bridges |
| DNS tunnels | DNSTT, MasterDNS, CottenDNS and DoH, over UDP, TCP, DoT or DoH |
| Rakhsh | the Rakhsh tunnel (wss, quicv2, kcp, tcp routes) |
| OpenConnect | Cisco AnyConnect and compatible gateways |
| IKEv2 | the IPsec client built into Android |
| SSH | on its own, or through any of the above |

## Accounts

Free-account providers live in the **Accounts** section. Each one installs
its servers as a subscription, keeps its session sealed on-device so
refreshing needs no re-login, and has a "Check account" sheet with the
account details and its own "fetch servers again" action:

- **Firefox VPN** — Mozilla's free built-in VPN. Browser sign-in on
  Mozilla's own page (the password never reaches the app), servers as a
  subscription, TCP only (ports 80/443/8080/8443), direct only.
- **hide.me** — free plan over WireGuard. Continue as a guest with no
  account, or sign in with your own username/password (exchanged for a
  token in memory, never stored). Free locations as a subscription,
  direct only.
- **Windscribe** and **Proton VPN** — one login (or one tap for a Proton
  guest account) installs every server the account allows.
- **Geph**, **Lantern** and **Amnezia** (WARP identity created on-device,
  endpoints scanned with real-delay tests) — no sign-up, no server of yours.
- **WhiteDNS** panel subscriptions and the **Rakhsh** tunnel account.
- **Residential VPN** — residential exits in 120 countries, free with an
  explicit, default-off bandwidth-sharing consent that can be withdrawn
  in-app. Note: the official SDK core is only the sharing side, so country
  profiles cannot connect yet; sharing is never started on its own.

## Features

- Imports share links, subscriptions, Xray and sing-box JSON, `.ovpn`,
  Amnezia `vpn://` links and QR codes
- Auto-select keeps the tunnel on the fastest server and fails over on its own
- Chains in both directions, for example Xray over Tor or Tor over Xray,
  plus internal "Over Aether" carrying per account/tunnel
- Ping follows the real route (through the carrier when there is one)
- Per-app routing, a geoip/geosite rule editor, and SNI spoofing on rooted
  devices
- Speed test, MTU finder, DNS resolver scanner and a live log
- English, Persian, Russian and Chinese

## Building

```sh
./tools/get-cores.sh android     # fetch/build every engine core at its pinned commit
./gradlew :app:assembleDebug     # debug APKs (per-ABI splits: arm64-v8a, armeabi-v7a, x86, x86_64)
```

`tools/get-cores.sh` fetches/builds every engine at its pinned commit —
including Lantern (radiance), wstunnel, the DNS cores, Geph and Rakhsh —
before Gradle runs. Debug builds use a fixed debug signing key, so each
build installs over the previous one without losing logins. The desktop
codebase inherited from the base app is kept in tree
(`./gradlew :desktop:packageDeb`, or `packageRpm` / `packageMsi` /
`packageDmg`).

## Where each part comes from

Vexa is based on [ZedSecure by CluvexStudio](https://github.com/CluvexStudio/ZedSecure)
(AGPL-3.0); the app code here is that codebase plus Vexa's own changes,
under the same licence, with copyright notices kept. Third-party cores are
not copied into the app code: they are fetched from their own repositories
at pinned commits and built as separate executables/libraries, exactly as
[NOTICE](NOTICE) describes. Where a feature was only *modelled* on another
app, the mechanism was studied and the code written here; that is stated in
[NOTICE](NOTICE) and in the account sections above. Trademarks and service
names (Firefox, Mozilla, hide.me, Windscribe, Proton VPN, Lantern, Psiphon,
Tor, Geph, Amnezia, …) belong to their owners; this project is not
affiliated with or endorsed by them, and account features use your own
account/session on your device.

## License

[AGPL-3.0](LICENSE), same as the base app ZedSecure. The core also links
sing-box, Psiphon and sing-openvpn, which are GPL-3.0; section 13 of
GPL-3.0 allows combining them with AGPL-3.0 code, and each keeps its own
licence. See [NOTICE](NOTICE) for every third-party component.
