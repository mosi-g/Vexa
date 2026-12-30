# Vexa

<p align="center"><img src="docs/assets/icon.png" width="112" alt="Vexa"></p>

Vexa は、mosi が保守する Android 向けマルチエンジン VPN / プロキシ
クライアントです。バージョン 2.0.0 は旧 Vexa を完全に置き換えます
（`com.vexa.vpn`、ARM64 のみ）。**インストール前に旧バージョンを
アンインストールしてください**（プロファイルが必要なら先に `.vexa`
バックアップを書き出して、ここで復元してください）。

エンジンコアは APK に同梱されません。14 個のコア（Xray、sing-box、
Psiphon、Tor、Geph、Lantern、Aether、dnstt、CottenDNS、MasterDNS、
Rakhsh、OpenConnect、hev-socks5-tunnel、zeptun）はそれぞれの上流
ソースから CI でビルドされ、このリポジトリの `cores` リリースから
ダウンロードします。マニフェストは Ed25519 署名付きで、各コアは
SHA-256 で検証され、コアが無いプロファイルは fail-closed になります。
初回起動時は必須コア（zeptun、Xray、sing-box、hev-socks5-tunnel）を
先にダウンロードしてください。DNS-over-HTTPS 設定はコアの
ダウンロード専用で、他の部分には影響しません。

アカウント: Windscribe、Proton VPN、Firefox VPN、Geph、Amnezia (WARP)、
Rakhsh、WhiteDNS。トンネル: Aether、Lantern、Psiphon、Tor、SSH、
DNS トンネル（CottenDNS / MasterDNS / DoH）、OpenConnect、IKEv2、
チェーン。**Over Aether** はセクションごとに（購読リンク、Windscribe、
Proton、Firefox、Psiphon、Tor）Aether の中で設定を取得・実行します。
キャリアが上がらなければ直接漏れず fail-closed になります。オンの
セクションの ping は Aether 経由で高く表示されます。実 ping は接続後に
確認してください。Psiphon を Over Aether で使うときは CDN auto に
しないでください。プロキシ経由で発信できない Tor ブリッジは
ブロックされたままになります。DNS リゾルバ・スキャナも内蔵です。

プライバシー: アカウントなし、自前バックエンドなし、アナリティクス
なし。キル・スイッチ、機密セクションのみのスクリーンショット遮断、
ローカル・プロキシのパスワード、LAN 共有は Wi-Fi/ホットスポットのみ
（暗号化されない旨の警告付き）。バックアップ `.vexa` はパスワード
必須（Argon2id + AES-256-GCM）です。

正直な制限: ARM64 のみ。Tor / hev / OpenConnect は旧フォークのパッチ
なしの公式上流ビルドのため、Tor fake-SNI、hev flowCheck、OpenConnect
SSO は動かない場合があります。Aether 越しの Real Delay ping は
接続時の実 ping より高く出ます。

| Connected | Accounts | Cores |
|---|---|---|
| ![Connected](docs/screenshots/connected.jpg) | ![Accounts](docs/screenshots/accounts.jpg) | ![Cores](docs/screenshots/cores.jpg) |

| Over Aether | Privacy | Architecture |
|---|---|---|
| ![Over Aether](docs/screenshots/over-aether.jpg) | ![Privacy](docs/screenshots/privacy.jpg) | ![Architecture](docs/screenshots/architecture.jpg) |

Vexa は CluvexStudio のオープンソースアプリ
[ZedSecure](https://github.com/CluvexStudio/ZedSecure)（AGPL-3.0）を
基盤としています。詳しくは [README.md](README.md)（英語）、
[README.fa.md](README.fa.md)（ペルシア語）と [NOTICE](NOTICE) を
参照してください。ライセンスは [AGPL-3.0](LICENSE) です。
