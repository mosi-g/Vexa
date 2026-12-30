# Vexa

Vexa は、mosi が保守する Android 向けマルチエンジン VPN / プロキシ
クライアントです。エンジンコアは APK に同梱されず、設定 › コアから
このリポジトリの `cores` リリースよりダウンロードします。各コアは
`tools/build-cores.sh` により上流ソースから CI でビルドされ、
SHA-256 で検証されます。

Vexa は CluvexStudio のオープンソースアプリ
[ZedSecure](https://github.com/CluvexStudio/ZedSecure)（AGPL-3.0）を
基盤としています。詳しくは [README.md](README.md)（英語）と
[NOTICE](NOTICE) を参照してください。
