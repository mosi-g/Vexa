# Native DNS-tunnel core wrapper (CottenDNS)

The `cottendns` engine runs as a downloadable child-process core
(`libcottedns.so` in the `cottendns` zip of the `cores` release),
built by `tools/build-cores.sh` from
[WhiteDNS/CottenDNS](https://github.com/WhiteDNS/CottenDNS) (MIT) with
the wrapper in `cotten/main.go` copied to `cmd/vexacotten/` in that
checkout. The `dnstt` engine is the official dnstt-client, built the
same way; neither is bundled in the APK. ARM64 only; a missing core
is reported as "core not installed", never a direct fallback.

## Contract with `DnsTunnelController.kt`

Every core takes the same arguments and then serves SOCKS5 on
`--listen` until SIGTERM:

```
--domain <zone> --resolvers <addr,addr,...> --listen 127.0.0.1:<port>
--pubkey <engine key> --workdir <filesDir>/dnscore/<engine>
```

The controller passes the pool-picked resolvers when a DNS pool is
configured, otherwise the profile resolvers (with their transport
scheme, e.g. `tls://…`); each wrapper normalizes them to what its
engine speaks and drops entries it cannot use, failing loudly if none
remain. The controller waits for the SOCKS port to accept (up to
90 s — CottenDNS only opens it after its resolver scan and MTU tests)
and treats an early exit, with the core's last log lines, as the
start error. A missing core (other ABI) is reported as "engine unavailable", not a crash.

Per-engine key and semantics — these differ, and the profile's single
public-key field carries whichever the engine needs:

- **cottendns**: `--pubkey` is the shared `ENCRYPTION_KEY`, not a
  public key. The wrapper generates `client_config.toml` and
  `client_resolvers.txt` in the workdir (mode 0600; the key is in
  the TOML) and drives the upstream internal client; its SOCKS5 is
  the real thing, UDP included. Plain-UDP resolvers only in the
  generated config.
Process cores cannot chain through an upstream SOCKS5, so they refuse
to start as a cross-chain inner.

## Build notes

- CottenDNS is Go: `CGO_ENABLED=1 GOOS=android GOARCH=arm64` with
  external linking via the
  `go_build` helper in `tools/build-cores.sh` (Go ≥ 1.27, pinned
  tarball fallback). A wrapper change folds into the core version, so
  it counts as an update in the manifest.
