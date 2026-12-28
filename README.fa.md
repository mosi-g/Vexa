<div dir="rtl">

<p align="center"><img src="docs/assets/icon.png" width="112" alt="Vexa"></p>
<h1 align="center">Vexa</h1>
<p align="center">همهٔ راه‌های عبور، در یک برنامه — شیشهٔ نئونی تیره.</p>
<p align="center"><a href="https://github.com/mosi-g/Vexa">مخزن Vexa</a> · <a href="https://github.com/CluvexStudio/ZedSecure">اپ بیس: ZedSecure</a> · <a href="LICENSE">لایسنس AGPL-3.0</a> · <a href="NOTICE">اطلاعیه‌های شخص ثالث</a> · <a href="README.md">English</a></p>

## Vexa چیست؟
Vexa کلاینت VPN و پروکسی چندموتورهٔ اندروید با نگهداری **mosi** است، بر پایهٔ اپ متن‌باز [ZedSecure](https://github.com/CluvexStudio/ZedSecure) از CluvexStudio — اعتبار اپ اصلی و یکپارچه‌سازی موتورهایش با نویسندگان ZedSecure است — با یک طراحی (Vexa Liquid Glass نئونی تیره)، اسم و آیکن خودش و موتورهای اکانت رایگان اضافه. وقتی یک مسیر بسته شود، مسیر بعدی از قبل نصب است؛ موتورها از داخل هم عبور می‌کنند (از جمله روی Aether/WARP) و انتخاب خودکار اتصال را روی سریع‌ترین سرور نگه می‌دارد. کشور مبدأ نقشه به‌صورت آفلاین از شبکهٔ موبایل یا سیم‌کارت خوانده می‌شود و شهر ذخیره نمی‌شود؛ این رفتار مکان‌یابی نسخهٔ ۹ است و با گزینهٔ «مکان‌یابی خودکار» در تنظیمات (به‌صورت پیش‌فرض روشن) می‌توان آن را کاملاً خاموش کرد: بدون خواندن کشور مبدأ، بدون حدس منطقه در راه‌اندازی، بدون جستجوی خودکار موقعیت خروجی روی نقشه و بدون جستجوی کشور سرورها، و کشور مبدأ ذخیره‌شده هم فراموش می‌شود. تازه‌کردن دستی نقشه همچنان ممکن است.

## موتورها (Engines)

Every engine below ships in the app. The **Reference** column links to the
upstream project each engine comes from; exact pinned commits, forks and
licences are listed in [NOTICE](NOTICE) and `tools/cores.txt`.

| Engine | Carries | Reference |
|---|---|---|
| Xray | VLESS with Reality, Vision and XHTTP, VMess, Trojan, Shadowsocks, Hysteria2, WireGuard, AmneziaWG, SOCKS, HTTP, MASQUE | [XTLS/Xray-core](https://github.com/XTLS/Xray-core) · [AndroidLibXrayLite](https://github.com/2dust/AndroidLibXrayLite) |
| sing-box | TUIC, Naive, AnyTLS, ShadowTLS, OpenVPN `.ovpn` files, and plain sing-box JSON | [SagerNet/sing-box](https://github.com/SagerNet/sing-box) · [sing-openvpn](https://github.com/SagerNet/sing-openvpn) |
| Extra protocols | mieru, Sudoku, TrustTunnel, ShadowQUIC, Juicity (sing-box outbounds inside the Xray core) | [enfein/mieru](https://github.com/enfein/mieru) · [sing-box-extended](https://github.com/shtorm-7/sing-box-extended) · [MetaCubeX/mihomo](https://github.com/MetaCubeX/mihomo) |
| WireGuard / AmneziaWG | WireGuard and AmneziaWG (junk-packet obfuscation) profiles | [wireguard.com](https://www.wireguard.com) · [amneziawg-go](https://github.com/amnezia-vpn/amneziawg-go) |
| Aether | MASQUE / WireGuard over Cloudflare WARP, also usable as a carrier ("Over Aether"), with exit-country choice | [CluvexStudio/Aether](https://github.com/CluvexStudio/Aether) · [patterniha/PattNG](https://github.com/patterniha/PattNG) |
| Psiphon | Psiphon's own network (incl. CDN auto mode); no server of yours needed | [Psiphon-Labs/psiphon-tunnel-core](https://github.com/Psiphon-Labs/psiphon-tunnel-core) · [psiphon.ca](https://psiphon.ca) |
| Lantern | Lantern's own network (radiance core), server list fetched by the core | [getlantern/radiance](https://github.com/getlantern/radiance) · [lantern.io](https://lantern.io) |
| Geph | Geph's own network (geph5 core), free account created in-app, direct only | [geph-official/geph5](https://github.com/geph-official/geph5) · [geph.io](https://geph.io) |
| Tor | Tor with obfs4, Snowflake and Conjure bridges, exit-country choice | [torproject.org](https://www.torproject.org) · [Tor source](https://gitlab.torproject.org/tpo/core/tor) |
| DNS tunnels | DNSTT, MasterDNS, CottenDNS and DoH, over UDP, TCP, DoT or DoH (zeddns engine) | [dnstt](https://www.bamsoftware.com/software/dnstt/) · [masterking32/MasterDnsVPN](https://github.com/masterking32/MasterDnsVPN) · [WhiteDNS/CottenDNS](https://github.com/WhiteDNS/CottenDNS) |
| WhiteDNS | WhiteDNS panel subscriptions install MasterDNS and CottenDNS profiles | [github.com/WhiteDNS](https://github.com/WhiteDNS) |
| Rakhsh | the Rakhsh tunnel (wss, quicv2, kcp, tcp routes); server-side guide in [docs/rakhsh-server.md](docs/rakhsh-server.md) | [CluvexStudio/rakhsh](https://github.com/CluvexStudio/rakhsh) |
| wstunnel | WebSocket tunnel transport (Windscribe Stealth for OpenVPN TCP, and generic wstunnel profiles) | [Windscribe/wstunnel](https://github.com/Windscribe/wstunnel) |
| OpenConnect | Cisco AnyConnect and compatible gateways | [openconnect](https://gitlab.com/openconnect/openconnect) · [infradead.org/openconnect](https://www.infradead.org/openconnect/) |
| IKEv2 | IKEv2/IPsec through the IPsec client built into Android | [strongSwan](https://www.strongswan.org) (protocol reference) |
| SSH | SSH tunnel on its own, or through any of the above | [JSch](https://github.com/mwiede/jsch) |
| TUN layer | device-wide tunnel plumbing under every engine | [Noisemux/zeptun](https://github.com/Noisemux/zeptun) · [heiher/hev-socks5-tunnel](https://github.com/heiher/hev-socks5-tunnel) |

## اکانت‌ها (Accounts)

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
| hide.me | Free plan over WireGuard. Continue as a guest with no account, or sign in with your own username/password (exchanged for a token in memory, never stored). Free locations as a subscription, direct only; server fetch can bootstrap over Aether | [hide.me](https://hide.me) · [eventure/hide.client.linux](https://github.com/eventure/hide.client.linux) |
| Windscribe | One login installs every server the account allows | [windscribe.com](https://windscribe.com) |
| Proton VPN | One login — or one tap for a guest account — installs every server the account allows, over WireGuard | [protonvpn.com](https://protonvpn.com) |
| Amnezia (WARP) | Free Cloudflare WARP identity created on-device (private key never leaves the phone), endpoints scanned with real-delay tests, fastest installed as AmneziaWG profiles | [amnezia.org](https://amnezia.org) · [Cloudflare WARP](https://one.one.one.one) |
| Geph | Free account created in-app (proof-of-work), Geph network servers as profiles | [geph.io](https://geph.io) · [geph-official/geph5](https://github.com/geph-official/geph5) |
| Lantern | Lantern network with no sign-up; core fetches its own server list | [lantern.io](https://lantern.io) · [getlantern/radiance](https://github.com/getlantern/radiance) |
| WhiteDNS | Panel subscription link installs MasterDNS and CottenDNS profiles | [github.com/WhiteDNS](https://github.com/WhiteDNS) |
| Rakhsh | Paste a Rakhsh entry config (TOML); one profile per route. Server-side setup: [docs/rakhsh-server.md](docs/rakhsh-server.md) | [CluvexStudio/rakhsh](https://github.com/CluvexStudio/rakhsh) |

## قابلیت‌ها (Features)

- Imports share links, subscriptions, Xray and sing-box JSON, `.ovpn`,
  Amnezia `vpn://` links and QR codes
- Auto-select keeps the tunnel on the fastest server and fails over on its own
- Chains in both directions, for example Xray over Tor or Tor over Xray,
  plus internal "Over Aether" carrying per account/tunnel
- Ping follows the real route (through the carrier when there is one);
  Firefox servers support TCP ping and real-delay tests too
  devices
- Speed test, MTU finder, DNS resolver scanner and a live log
- English, Persian, Russian and Chinese

## حریم خصوصی، پشتیبان و مجوزها

- **پشتیبان/خروجی همیشه رمزنگاری‌شده است.** پشتیبان کامل و خروجی تنظیمات رمز عبور می‌خواهند (دست‌کم ۸ نویسه)؛ فایل (`.zsx` با Argon2id و AES-256-GCM) هرگز کلید یا رمز سرور را به‌صورت متن ساده ندارد و خروجی بدون رمز وجود ندارد. هنگام بازگردانی، فایل اول رمزگشایی و بررسی می‌شود، پس رمز اشتباه یا فایل آسیب‌دیده چیزی را تغییر نمی‌دهد. پشتیبان‌های قدیمی بدون رمز فقط پس از یک هشدار روشن بازگردانی می‌شوند.
- **گزارش خطا** (در تنظیمات) خلاصه‌ای کوتاه و قابل‌فهم به‌همراه لاگ اخیر می‌سازد که رمزها، توکن‌ها، کلیدها، آدرس سرورها و آی‌پی‌ها از آن حذف شده‌اند؛ فقط وقتی خودتان کپی یا اشتراک بگذارید جابه‌جا می‌شود و چیزی آپلود نمی‌شود. لاگ کپی/اشتراک‌شده هم همین‌طور پاک‌سازی می‌شود.
- مجوز **`QUERY_ALL_PACKAGES`** برای پروکسی هر اپ (split tunnel) نگه داشته شده است: انتخاب‌گر باید همهٔ اپ‌های نصب‌شده، از جمله اپ‌های سیستمی/پس‌زمینهٔ غیرقابل‌اجرا، را نشان دهد تا هر کدام قابل مسیریابی یا مستثنا شدن باشند؛ اعلام محدودتر `<queries>` آن اپ‌ها را پنهان می‌کند. این فهرست فقط در انتخاب‌گر دیده می‌شود و از دستگاه بیرون نمی‌رود.
- **بیلد اندروید فقط ARM64 است** (اسپلیت `arm64-v8a`)؛ APK برای `armeabi-v7a` و `x86` و `x86_64` ساخته نمی‌شود.

## بیلد (Building)

```sh
./tools/get-cores.sh android     # fetch/build every engine core at its pinned commit
./gradlew :app:assembleDebug     # debug APK (ARM64 only: arm64-v8a split)
```

`tools/get-cores.sh` fetches/builds every engine at its pinned commit —
including Lantern (radiance), wstunnel, the DNS cores, Geph and Rakhsh —
before Gradle runs. Debug builds use a fixed debug signing key, so each
build installs over the previous one without losing logins. The desktop
codebase inherited from the base app is kept in tree
(`./gradlew :desktop:packageDeb`, or `packageRpm` / `packageMsi` /
`packageDmg`).

GitHub Actions workflows in this repository: **check** (compile check with
all cores), **debug-apk** (full debug build with every core) and
**release-android** (manual, or on a `v*` tag).

## هر بخش از کجا آمده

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

## لایسنس

[AGPL-3.0](LICENSE), same as the base app ZedSecure. The core also links
sing-box, Psiphon and sing-openvpn, which are GPL-3.0; section 13 of
GPL-3.0 allows combining them with AGPL-3.0 code, and each keeps its own
licence. See [NOTICE](NOTICE) for every third-party component.

</div>
