# Local proxy authentication and engine listeners

Audit and design for the loopback listeners Vexa opens on the
device. The threat is other apps on the same phone: Android
does not isolate loopback ports per app, so any app can connect
to any `127.0.0.1` listener and use it as a proxy (revealing
that a VPN/proxy is running, and spending its traffic).

## The user-facing proxy

One inbound is user-facing: the Xray front at the local proxy
port (SOCKS5, plus HTTP at port+1 when "append HTTP proxy" is
on), or the sing-box local inbound. Every engine below sits
behind that front (`StartPlanner.engineFront` /
`bridgeEngine`), in TUN mode and in proxy-only mode alike, so
authenticating the front authenticates the proxy for all of
them (`LocalProxyAuth.secureXray` / `secureSingBox`).

- Toggle: Settings → VPN (and Settings → Mode in proxy-only
  mode), **on by default** (`AppSettings.localProxyAuth`).
- TUN mode: ephemeral per-session credentials, never shown.
  The TUN bridge and internal probes present them; no other
  app can use the port.
- Proxy-only mode: the persistent username/password from
  settings, viewable and regeneratable in the same place
  (generated and persisted on first use when blank). The user
  enters it in the apps pointed at the port. This is a
  deliberate break for existing proxy-only setups, which
  previously ran open: those apps now need the password once,
  or the toggle turned off. Internal probes (exit
  verification, readiness, speed test, ping) present the same
  credentials, so verification keeps working.
- The pair is separate from the LAN-sharing credentials
  (`socksUsername`/`socksPassword`, listener on `0.0.0.0`,
  off by default, authenticated by default): giving a LAN
  device the sharing password must not hand out the on-device
  proxy, and vice versa. `secureXray` only touches the
  loopback inbounds, never the LAN ones.
- Both passwords are sealed at rest with `AtRestSecret`
  (Android Keystore AES-GCM, `ks1:`) in `SettingsRepository`;
  plain-text values from older builds are migrated on read.
  Backups carry them in the portable legacy form (`zsx:`,
  obfuscation), never in clear text and
  never device-bound. On desktop/iOS, where there is no
  platform key yet, `AtRestSecret` falls back to that same
  legacy form; see its doc comment.

## Per-engine backend listeners

None of these config surfaces takes a SOCKS/HTTP
username/password, so backend auth is not possible without
replacing the core or fronting it with another proxy process
(which would still leave the backend reachable). What is
done instead: loopback-only binds, ephemeral (kernel-assigned)
backend ports instead of predictable well-known ones, and no
listener that is not needed. An ephemeral port is defence in
depth, not authentication: a determined app can scan loopback
and use a backend directly, bypassing the front password.
That residual risk is inherent to running these cores on
Android; it is reduced, not eliminated.

| Engine | Listeners | Bind | Auth | Notes |
| --- | --- | --- | --- | --- |
| Tor | SOCKS (`SocksPort`), DNS only if a port is passed | `127.0.0.1`, ephemeral port | Not possible: Tor SOCKS credentials are stream-isolation labels, not authentication | `ControlPort`, `HTTPTunnelPort`, `TransPort`, `NATDPort` explicitly `0` in `TorConfigBuilder` |
| Geph | SOCKS only | `127.0.0.1`, ephemeral port | Not possible: config is `deny_unknown_fields`, no auth key exists | HTTP listener disabled (front dials SOCKS only); PAC and TCP control are `null`, control is a unix socket in app-private storage; dry-run query engine binds no proxy listener |
| Lantern | SOCKS + HTTP (`-socks`, `-http`) | `127.0.0.1`, ephemeral ports | Not possible: wrapper flags take addresses only | HTTP kept because the wrapper requires the flag; the temporary server-list fetch core also uses ephemeral ports |
| Psiphon | SOCKS + HTTP (`LocalSocksProxyPort`, `LocalHttpProxyPort`) | Port numbers only in config; bind address is the tunnel core's decision (no bind-address field in this config surface) | Not possible: no local-auth field in this config surface | Ephemeral ports; callers seed the port from the config (`PsiphonConfigBuilder.socksPortOf`), not a well-known constant |
| Aether | SOCKS (`--bind`) | `127.0.0.1`, ephemeral port; user-supplied command lines have `--bind`/`--config`/`--log-level` stripped and re-imposed | Not possible: no auth flag in the command surface used | The Xray egress inbound Aether dials back through is loopback, ephemeral, and password-authenticated with per-session random credentials |

Other internal listeners (SSH, DNS tunnel, MasterDNS,
Firefox, Rakhsh, chain carriers) follow the same pattern —
loopback backend behind the authenticated front — but keep
their existing port allocation; they were outside this audit's
engine list.

## What turning the toggle off means

The front proxy runs open on loopback in both modes (the
pre-existing behaviour). Backend listeners are unchanged.
LAN sharing has its own separate auth toggle and is not
affected either way.
