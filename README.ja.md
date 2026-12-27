<p align="center">
  <img src="docs/assets/icon.png" width="112" alt="Vexa">
</p>

<h1 align="center">Vexa</h1>

<p align="center">あらゆる抜け道を、ひとつのアプリに。ダークネオンガラス。</p>

<p align="center">
  <a href="https://github.com/mosi-g/Vexa">Vexa リポジトリ</a> ·
  <a href="https://github.com/CluvexStudio/ZedSecure">ベースアプリ：ZedSecure</a> ·
  <a href="LICENSE">ライセンス（AGPL-3.0）</a> ·
  <a href="NOTICE">サードパーティ表記</a> ·
  <a href="README.md">English</a> ·
  <a href="README.fa.md">فارسی</a>
</p>

## Vexa とは？

Vexa は **mosi** がメンテナンスする、Android 向けの複数エンジン VPN・プロキシクライアントです。CluvexStudio のオープンソースアプリ [ZedSecure](https://github.com/CluvexStudio/ZedSecure) をベースにしており、元のアプリとエンジン統合の功績はすべて ZedSecure の作者にあります。独自のデザイン・名前・アイコンと、無料アカウント系エンジンを追加しています。ライセンスはベースと同じ [AGPL-3.0](LICENSE) です。

あるルートがブロックされても、次のルートがすでに入っています。エンジンは連結（チェーン）でき、ワンタップで全サーバーをテストして最速のサーバーに切り替えます。

## デザイン：Vexa Liquid Glass

- デザインは Liquid Glass のみで、常にダークネオン表示です。
- ホームはルートマップ、接続ボタン、接続カード（IP・場所・ping）、速度カードで構成されます。
- VPN 未接続でアプリを開くたびに現在地を確認して記憶します。

## エンジン

| エンジン | 対応内容 | 参照 |
|---|---|---|
| Xray | Reality・Vision・XHTTP 付き VLESS、VMess、Trojan、Shadowsocks、Hysteria2、WireGuard、AmneziaWG、SOCKS、HTTP、MASQUE | [XTLS/Xray-core](https://github.com/XTLS/Xray-core) · [AndroidLibXrayLite](https://github.com/2dust/AndroidLibXrayLite) |
| sing-box | TUIC、Naive、AnyTLS、ShadowTLS、OpenVPN の `.ovpn`、素の sing-box JSON | [SagerNet/sing-box](https://github.com/SagerNet/sing-box) · [sing-openvpn](https://github.com/SagerNet/sing-openvpn) |
| 追加プロトコル | mieru、Sudoku、TrustTunnel、ShadowQUIC、Juicity（Xray コア内の sing-box アウトバウンド） | [enfein/mieru](https://github.com/enfein/mieru) · [sing-box-extended](https://github.com/shtorm-7/sing-box-extended) · [MetaCubeX/mihomo](https://github.com/MetaCubeX/mihomo) |
| WireGuard / AmneziaWG | WireGuard と AmneziaWG（ジャンクパケット難読化） | [wireguard.com](https://www.wireguard.com) · [amneziawg-go](https://github.com/amnezia-vpn/amneziawg-go) |
| Aether | Cloudflare WARP 上の MASQUE / WireGuard。経由用（Over Aether）にも使え、出口の国を選択可能 | [CluvexStudio/Aether](https://github.com/CluvexStudio/Aether) · [patterniha/PattNG](https://github.com/patterniha/PattNG) |
| Psiphon | Psiphon 独自のネットワーク（CDN 自動モードを含む）。自前サーバー不要 | [Psiphon-Labs/psiphon-tunnel-core](https://github.com/Psiphon-Labs/psiphon-tunnel-core) · [psiphon.ca](https://psiphon.ca) |
| Lantern | Lantern 独自のネットワーク（radiance コア）。サーバー一覧はコアが取得 | [getlantern/radiance](https://github.com/getlantern/radiance) · [lantern.io](https://lantern.io) |
| Geph | Geph ネットワーク（geph5 コア）。無料アカウントをアプリ内で作成、直接接続のみ | [geph-official/geph5](https://github.com/geph-official/geph5) · [geph.io](https://geph.io) |
| Tor | obfs4・Snowflake・Conjure ブリッジ、出口の国を選択可能 | [torproject.org](https://www.torproject.org) · [Tor source](https://gitlab.torproject.org/tpo/core/tor) |
| DNS トンネル | DNSTT、MasterDNS、CottenDNS、DoH（UDP・TCP・DoT・DoH、zeddns エンジン） | [dnstt](https://www.bamsoftware.com/software/dnstt/) · [masterking32/MasterDnsVPN](https://github.com/masterking32/MasterDnsVPN) · [WhiteDNS/CottenDNS](https://github.com/WhiteDNS/CottenDNS) |
| WhiteDNS | WhiteDNS パネルの購読から MasterDNS / CottenDNS プロファイルを追加 | [github.com/WhiteDNS](https://github.com/WhiteDNS) |
| Rakhsh | Rakhsh トンネル（wss、quicv2、kcp、tcp）。サーバー側は [docs/rakhsh-server.md](docs/rakhsh-server.md) | [CluvexStudio/rakhsh](https://github.com/CluvexStudio/rakhsh) |
| wstunnel | WebSocket トンネル（OpenVPN TCP 向け Windscribe Stealth と汎用プロファイル） | [Windscribe/wstunnel](https://github.com/Windscribe/wstunnel) |
| OpenConnect | Cisco AnyConnect と互換ゲートウェイ | [openconnect](https://gitlab.com/openconnect/openconnect) · [infradead.org/openconnect](https://www.infradead.org/openconnect/) |
| IKEv2 | Android 内蔵の IPsec クライアントによる IKEv2/IPsec | [strongSwan](https://www.strongswan.org) （プロトコル参考） |
| SSH | 単体、または上記のいずれかを経由する SSH トンネル | [JSch](https://github.com/mwiede/jsch) |
| TUN 層 | 全エンジンの下で動く端末全体のトンネル層 | [Noisemux/zeptun](https://github.com/Noisemux/zeptun) · [heiher/hev-socks5-tunnel](https://github.com/heiher/hev-socks5-tunnel) |

正確なコミット、フォーク、ライセンスは [NOTICE](NOTICE) と `tools/cores.txt` にあります。

## アカウント

無料アカウントの提供元は **Accounts** にあります。サーバーは購読として追加され、セッションは端末内に暗号化して保存されます。[NOTICE](NOTICE) に記載がない限り、提供元のコードは同梱していません。ご自身のアカウントを使います。

| アカウント | 内容 | 参照 |
|---|---|---|
| Firefox VPN | Mozilla の無料 VPN。Mozilla のページでサインイン（パスワードはアプリに渡りません）。TCP のみ（ポート 80/443/8080/8443）、直接接続のみ | [mozilla.org](https://www.mozilla.org) · [firefox.com](https://www.firefox.com) |
| hide.me | WireGuard の無料プラン。ゲスト、またはユーザー名とパスワード（メモリ上でトークンに交換し保存しません）。直接接続のみ、サーバー取得は Aether 経由も可 | [hide.me](https://hide.me) · [eventure/hide.client.linux](https://github.com/eventure/hide.client.linux) |
| Windscribe | 1 回のログインでアカウントが利用できる全サーバーを追加 | [windscribe.com](https://windscribe.com) |
| Proton VPN | ログインまたはゲストアカウントで、利用可能な全サーバーを WireGuard で追加 | [protonvpn.com](https://protonvpn.com) |
| Amnezia (WARP) | 端末上で作成する無料の Cloudflare WARP ID（秘密鍵は端末外に出ません）。実遅延テストで最速のエンドポイントを AmneziaWG プロファイルにします | [amnezia.org](https://amnezia.org) · [Cloudflare WARP](https://one.one.one.one) |
| Geph | アプリ内で作成する無料アカウント（proof-of-work） | [geph.io](https://geph.io) · [geph-official/geph5](https://github.com/geph-official/geph5) |
| Lantern | 登録不要。サーバー一覧はコアが取得 | [lantern.io](https://lantern.io) · [getlantern/radiance](https://github.com/getlantern/radiance) |
| WhiteDNS | パネルの購読リンクから MasterDNS / CottenDNS プロファイルを追加 | [github.com/WhiteDNS](https://github.com/WhiteDNS) |
| Rakhsh | Rakhsh の設定（TOML）を貼り付けると、ルートごとにプロファイルを作成 | [CluvexStudio/rakhsh](https://github.com/CluvexStudio/rakhsh) |
| Residential VPN | 120 か国の住宅回線出口。帯域共有への同意（初期値はオフ、いつでも撤回可）で無料。公式 SDK コアは共有側のみのため、国別プロファイルはまだ接続できません。共有が自動で始まることはありません | [residentialvpn.io](https://residentialvpn.io) |

## 機能

- 共有リンク、購読、Xray / sing-box JSON、`.ovpn`、Amnezia `vpn://`、QR コードのインポート
- 自動選択と自動フェイルオーバー
- 双方向のチェーン（Xray over Tor、Tor over Xray など）と Over Aether
- 実際の経路に沿った ping（Firefox サーバーは TCP ping と実遅延テストにも対応）
- スピードテスト、MTU ファインダー、DNS リゾルバースキャナー、ライブログ
- 英語・ペルシア語・ロシア語・中国語

## ビルド

```sh
./tools/get-cores.sh android     # 各コアを固定コミットで取得・ビルド
./gradlew :app:assembleDebug     # ABI ごとのデバッグ APK
```

## ライセンス

[AGPL-3.0](LICENSE)。GPL-3.0 の sing-box、Psiphon、sing-openvpn ともリンクしています（GPL-3.0 第 13 条で結合が認められています）。各コンポーネントは [NOTICE](NOTICE) を参照してください。商標は各所有者に帰属し、本プロジェクトは各サービスと提携していません。
