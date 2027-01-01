# Local proxy authentication and engine listeners

Audit and design for the loopback listeners Vexa opens on the
device. The threat is other apps on the same phone: Android
does not isolate loopback ports per app, so any app can connect
to any `127.0.0.1` listener and use it as a proxy (revealing
that a VPN/proxy is running, and spending its traffic).

## The internal socket token (always on)

Every internal hop demands a per-session internal token
(`InternalSocketAuth`), independent of any user toggle:

- Firefox and SSH in-process SOCKS bridges authenticate their
  dialer (RFC 1929 username/password, no no-auth downgrade)
  and present the token when dialing an authenticated carrier.
- Tor listens only on a unix domain socket in app-private
  storage (`SocksPort unix:...`); an app bridge
  (`TorSocksProxy`) on a random loopback port demands the
  token and forwards to that socket. Tor has no TCP listener.
  As a chain inner, Tor presents the token to an authenticated
  carrier via `Socks5ProxyUsername`/`Socks5ProxyPassword`.
- The cross-chain Xray carrier binds a random port with the
  token on every loopback inbound; inner hops present it
  (Xray chain-out, sing-box detour, Aether/Psiphon upstream
  URL userinfo, SSH proxy credentials, Firefox edge dial,
  Tor upstream proxy).
- Xray transform inbounds — probe, sing-box sidecar, sidecar
  detour — each demand a fresh per-process token, and the
  matching outbounds present it.
- `secureXray`/`secureSingBox` are fail-closed: every loopback
  or listen-less socks/mixed/http inbound is authenticated
  (listen-less is forced to `127.0.0.1`), already-authenticated
  inbounds (Aether egress) and deliberate LAN inbounds are
  preserved, imported Xray `api`/`metrics` sections are
  stripped, blank sing-box clash/api secrets are filled, and
  anything unsecurable returns null — the caller must not
  start the core. The Xray transform re-checks every inbound
  as the last gate before the core starts.
- Remaining predictable ports were randomized: Firefox, SSH,
  Rakhsh, chain carrier, DNS tunnel, MasterDNS, SSH-over-DNS,
  Aether egress, and the Firefox/Rakhsh ping probes all bind
  random/ephemeral ports. The old `LocalPorts` slots remain
  only as reserved ranges for user-port validation.

## The user-facing proxy

One inbound is user-facing: the Xray front at the local proxy
port (SOCKS5, plus HTTP at port+1 when "append HTTP proxy" is
on), or the sing-box local inbound.

- TUN mode: ephemeral per-session credentials, always, never
  shown. No external app is meant to dial that front, so the
  toggle does not apply.
- Proxy-only mode: the toggle controls this front alone. On
  (default): the persistent username/password from settings,
  viewable and regeneratable there (generated and persisted on
  first use when blank); the user enters it in the apps
  pointed at the port. Off: that front and its HTTP twin stay
  open — the one deliberate exception. Every other loopback
  inbound still demands the internal token either way.
- The pair is separate from the LAN-sharing credentials
  (`socksUsername`/`socksPassword`, off by default,
  authenticated by default): giving a LAN device the sharing
  password must not hand out the on-device proxy, and vice
  versa. `secureXray` never touches LAN inbounds.
- Both passwords are sealed at rest with `AtRestSecret`
  (Android Keystore AES-GCM, `ks1:`) in `SettingsRepository`;
  plain-text values from older builds are migrated on read.
  Backups carry them in the portable legacy form (`zsx:`,
  obfuscation), never in clear text and never device-bound.

## Per-core auth (phase B): authenticated vs honest skips

Auth is enabled only where the core actually supports it. No
unsupported env var or config key is ever injected — several
cores refuse to start on unknown fields.

Authenticated:

| Core | Mechanism |
| --- | --- |
| Xray | socks/mixed/http inbound accounts (front, carrier, probe, detour) |
| sing-box | mixed/socks/http `users`, clash `secret`, api service secret (main + sidecar) |
| Firefox bridge | in-process SOCKS5 server auth (app code) |
| SSH bridge | in-process SOCKS5 server auth (app code) |
| Tor | unix socket in app-private storage + authenticated bridge; upstream proxy username/password when inner |
| hev / zeptun | TUN bridges presenting the front pair to the authenticated front |

Skipped — the core has no local-auth surface; mitigation is
loopback-only bind, random/ephemeral port, behind the
authenticated front, and no unneeded listener. Residual risk:
a determined app can scan loopback and use such a backend
directly, bypassing the front password. That is reduced, not
eliminated, and absolute zero leak is not claimed.

| Core | Why skipped | Mitigation |
| --- | --- | --- |
| Psiphon | No local-auth field in its config surface | Ephemeral SOCKS+HTTP ports, behind front; presents token userinfo upstream when inner |
| Geph | Config is `deny_unknown_fields`, no auth key exists | SOCKS only (HTTP/PAC disabled), ephemeral port, control is a unix socket |
| Lantern | Wrapper flags take addresses only (`-socks`, `-http`) | Ephemeral SOCKS+HTTP ports, behind front |
| Aether | No auth flag in the command surface used | Loopback ephemeral `--bind` (user `--bind` stripped); egress inbound back into Xray is password-authenticated; presents token userinfo upstream when inner |
| dnstt | No exit SOCKS auth, no upstream-proxy chaining | Ephemeral port; chaining requests fail closed |
| CottenDNS | No local SOCKS auth surface in its config | Ephemeral port, behind front |
| MasterDNS | No local SOCKS auth surface in its config | Ephemeral port, behind front |
| Rakhsh | No auth surface in the entry TOML inbound | Random port (connect and ping), behind front |
| OpenConnect | No loopback SOCKS listener; it owns its TUN path | Nothing to authenticate; exit probe is a plain socket through its tunnel |
| Xray Stats API | dokodemo-door gRPC inbound has no auth | Random port, stats-only service, imported `api`/`metrics` stripped; residual risk noted |

## RoutePlan

Connect, ping and the servers UI read one `RoutePlan`
(`ConfigRepository.routePlan`): each hop Direct / Carrier /
Blocked with its reason. Manual chains label their first hop
direct (section switches do not wrap them), global Auto rides
Aether only when an account section is on (Psiphon/Tor-only
switches do not drag it), an explicit direct routing rule is
labeled and stays direct even inside a carrier, and a Blocked
hop (cannot dial through carrier, missing member, UDP
unsupported, invalid chain) fails closed in connect and ping
alike — never a direct fallback.
