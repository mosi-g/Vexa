<p align="center">
  <img src="docs/assets/icon.png" width="104" alt="ZedSecure">
</p>

<h1 align="center">ZedSecure</h1>

<p align="center">あらゆる抜け道を、ひとつのアプリに。</p>

<p align="center">
  <a href="https://github.com/CluvexStudio/ZedSecure/releases/latest"><img src="https://img.shields.io/github/v/release/CluvexStudio/ZedSecure?style=flat-square&color=C7F24E&labelColor=15170B&label=release" alt="最新リリース"></a>
  <a href="https://play.google.com/store/apps/details?id=com.zedsecure.vpn"><img src="https://img.shields.io/badge/Google%20Play-install-C7F24E?style=flat-square&labelColor=15170B" alt="Google Play"></a>
  <img src="https://img.shields.io/badge/Android%20%C2%B7%20ARM64-C7F24E?style=flat-square&labelColor=15170B" alt="Android ARM64">
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-AGPL--3.0-C7F24E?style=flat-square&labelColor=15170B" alt="AGPL-3.0"></a>
</p>

<p align="center"><a href="README.md">English</a> · <a href="README.fa.md">فارسی</a> · <b>日本語</b></p>

## ZedSecure とは？

ZedSecure は Android、Linux、Windows、macOS 向けの VPN・プロキシクライアントで、複数のエンジンを搭載しています。あるルートがブロックされても、次のルートがすでにインストールされています。一般的なプロトコルには Xray と sing-box、ほかに何もつながらないときには Psiphon と Tor、DNS 以外ほとんど通さないネットワークには DNS トンネル、すでに運用しているサーバーには WireGuard、AmneziaWG、OpenConnect、IKEv2 を使えます。エンジン同士を連結（チェーン）でき、ワンタップですべてのサーバーをテストして、最も速いサーバーに接続を切り替えます。

<p align="center">
  <img src="docs/assets/showcase.png" width="100%" alt="ZedSecure：ホーム、サーバー、設定">
</p>

## エンジン

| エンジン | 対応内容 |
|---|---|
| Xray | Reality、Vision、XHTTP 付きの VLESS、VMess、Trojan、Shadowsocks、Hysteria2、WireGuard、AmneziaWG |
| sing-box | TUIC、Naive、AnyTLS、ShadowTLS、OpenVPN の `.ovpn` ファイル、素の sing-box JSON |
| Psiphon | Psiphon 独自のネットワーク。自前のサーバーは不要です |
| Tor | obfs4、Snowflake、Conjure ブリッジ |
| DNS トンネル | DNSTT、MasterDNS（UDP、TCP、DoT、DoH 経由） |
| OpenConnect | Cisco AnyConnect および互換ゲートウェイ |
| IKEv2 | Android 組み込みの IPsec クライアント |
| SSH | 単体で、または上記いずれかを経由して |

Android ではすべてのエンジンを使えます。このリポジトリは Android 専用で、デスクトップ版と iOS 版のソースは含まれていません。

## 機能

- 共有リンク、サブスクリプション、Xray および sing-box の JSON、`.ovpn`、Amnezia の `vpn://`、QR コードをインポートできます
- Amnezia（WARP）アカウント：ID はデバイス上で作成され、エンドポイントは BPB 方式のスキャナーで Xray トンネル越しの実遅延プローブにより測定され、最速のものが AmneziaWG プロファイルとしてインストールされます。実装は本プロジェクトのオリジナルコードで、AGPL-3.0-or-later の下でライセンスされています
- 自動選択により、トンネルを最も速いサーバーに保ち、障害時には自動でフェイルオーバーします
- 双方向のチェーンに対応しています（例：Xray over Tor、Tor over Xray）
- アプリごとのルーティング、geoip/geosite ルールエディター、root 化デバイスでの SNI スプーフィング
- Vault：設定を中身を見せずに接続できる `.zsx` ファイルとして共有できます。パスワードと有効期限も任意で設定できます
- スピードテスト、MTU ファインダー、DNS リゾルバースキャナー、ライブログ
- Material 3 Expressive、ライト・ダークテーマ、英語・ペルシア語・ロシア語・中国語に対応

## ダウンロード

**Android:** Vexa の APK は ARM64（`arm64-v8a`）専用です。`armeabi-v7a`、`x86`、`x86_64` 向けの Android APK はありません。

## ビルド

```sh
./tools/get-cores.sh android     # Android (default)
./gradlew :app:assembleRelease   # ARM64 only (arm64-v8a split)
```

各エンジンは [ZedSecure-Cores](https://github.com/CluvexStudio/ZedSecure-Cores) で、エンジンごとに 1 つのワークフローを使い、その `pins.txt` に記載されたフォークと正確なコミットからビルドされます。[`tools/cores.txt`](tools/cores.txt) には、各リリースが使うビルドが記載されています。`v*` タグをプッシュすると、CI で Android 向けにビルドされリリースが作られます。

## クレジット

ZedSecure は [Xray-core](https://github.com/XTLS/Xray-core)、[sing-box](https://github.com/SagerNet/sing-box)、[Psiphon](https://github.com/Psiphon-Labs/psiphon-tunnel-core)、[Tor](https://www.torproject.org/)、[MasterDnsVPN](https://github.com/masterking32/MasterDnsVPN)、[AmneziaWG](https://github.com/amnezia-vpn/amneziawg-go)、[OpenConnect](https://www.infradead.org/openconnect/)、[hev-socks5-tunnel](https://github.com/heiher/hev-socks5-tunnel)、[zeptun](https://github.com/Noisemux/zeptun) の上にも成り立っています。それぞれのライセンスは [NOTICE](NOTICE) にあります。

## ライセンス

[AGPL-3.0](LICENSE)。コアは GPL-3.0 である sing-box、Psiphon、sing-openvpn ともリンクしています。GPL-3.0 の第 13 条により AGPL-3.0 のコードとの結合が認められており、それぞれが独自のライセンスを維持します。
