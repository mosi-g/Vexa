<div dir="rtl">

<p align="center"><img src="docs/assets/icon.png" width="112" alt="Vexa"></p>
<h1 align="center">Vexa</h1>
<p align="center">همهٔ راه‌های عبور، در یک برنامه — هسته‌های ماژولار، دانلود هنگام نیاز.</p>
<p align="center"><a href="https://github.com/mosi-g/Vexa">مخزن Vexa</a> · <a href="https://github.com/CluvexStudio/ZedSecure">اپ بیس: ZedSecure</a> · <a href="LICENSE">لایسنس AGPL-3.0</a> · <a href="NOTICE">اطلاعیه‌های شخص ثالث</a> · <a href="README.md">English</a></p>

## Vexa چیست؟
Vexa کلاینت VPN و پروکسی چندموتورهٔ اندروید با نگهداری **mosi** است، بر پایهٔ اپ متن‌باز [ZedSecure](https://github.com/CluvexStudio/ZedSecure) از CluvexStudio — اعتبار اپ اصلی و یکپارچه‌سازی موتورهایش با نویسندگان ZedSecure است — نسخه‌ی 2.0.0 جایگزین کامل Vexa قبلی است (`com.vexa.vpn`): **قبل از نصب، نسخه‌ی قبلی را حذف کنید** (امضا و قالب داده فرق می‌کند؛ اگر پروفایل‌ها را می‌خواهید اول از اپ قبلی بکاپ `.vexa` بگیرید و اینجا برگردانید). با طراحی سبک و تخت و موتورهای اکانت رایگان اضافه. وقتی یک مسیر بسته شود، مسیر بعدی از قبل نصب است؛ موتورها از داخل هم عبور می‌کنند (از جمله روی Aether/WARP) و انتخاب خودکار اتصال را روی سریع‌ترین سرور نگه می‌دارد. کشور مبدأ نقشه به‌صورت آفلاین از شبکهٔ موبایل یا سیم‌کارت خوانده می‌شود و شهر ذخیره نمی‌شود؛ این رفتار مکان‌یابی نسخهٔ ۹ است و با گزینهٔ «مکان‌یابی خودکار» در تنظیمات (به‌صورت پیش‌فرض روشن) می‌توان آن را کاملاً خاموش کرد: بدون خواندن کشور مبدأ، بدون حدس منطقه در راه‌اندازی، بدون جستجوی خودکار موقعیت خروجی روی نقشه و بدون جستجوی کشور سرورها، و کشور مبدأ ذخیره‌شده هم فراموش می‌شود. تازه‌کردن دستی نقشه همچنان ممکن است.

## اسکرین‌شات‌ها

| متصل (Psiphon روی Aether) | اکانت‌ها | تونل‌ها |
|---|---|---|
| ![متصل](docs/screenshots/connected.jpg) | ![اکانت‌ها](docs/screenshots/accounts.jpg) | ![تونل‌ها](docs/screenshots/tunnels.jpg) |

| هسته‌ها | روی Aether | حریم خصوصی |
|---|---|---|
| ![هسته‌ها](docs/screenshots/cores.jpg) | ![روی Aether](docs/screenshots/over-aether.jpg) | ![حریم خصوصی](docs/screenshots/privacy.jpg) |

![معماری](docs/screenshots/architecture.jpg)

*نمودار معماری از GitDiagram.*

## نصب

۱. APK نسخه‌ی **arm64** را از [Releases](https://github.com/mosi-g/Vexa/releases) بگیرید (فقط ARM64).
۲. **اول Vexa قبلی را حذف کنید** — نسخه‌ی 2.0.0 امضا و قالب داده‌ی متفاوت دارد و روی قبلی نصب نمی‌شود. اگر پروفایل‌ها را می‌خواهید، اول بکاپ `.vexa` بگیرید و اینجا برگردانید.
۳. در اولین اجرا اپ شما را به **تنظیمات ← هسته‌ها** می‌فرستد: اول هسته‌های الزامی (**zeptun، Xray، sing-box، hev-socks5-tunnel**) و بعد هر هسته‌ی دیگری که لازم دارید دانلود کنید. هیچ هسته‌ای داخل APK نیست و پروفایلی که هسته‌اش نباشد fail-closed می‌ماند.
۴. اگر دانلود هسته روی شبکه‌ی فیلترشده نمی‌آید، DNS-over-HTTPS بالای صفحه‌ی هسته‌ها را ست کنید؛ فقط برای دانلود و به‌روزرسانی هسته‌هاست و روی هیچ بخش دیگری اثر ندارد.

## روی Aether ‏(Over Aether)

Aether ‏(MASQUE/WireGuard روی Cloudflare WARP) می‌تواند بخش‌های دیگر را داخل خودش حمل کند تا خط فیلترشده فقط Aether را ببیند. در **تنظیمات ← Over Aether** هر بخش کلید خودش را دارد: لینک‌های سابسکریپشن، Windscribe، Proton، Firefox، Psiphon و Tor. بخش روشن کانفیگ‌هایش را داخل تونل Aether می‌گیرد و اجرا می‌کند؛ اگر حامل بالا نیاید اتصال **fail-closed** می‌ماند و مستقیم نشت نمی‌کند. UDP عبور می‌کند، پس WireGuard حمل‌شده برای بازی مناسب می‌ماند.

- فقط بخشی را روشن کنید که کانفیگ‌هایش مستقیم کار نمی‌کنند.
- تست پینگ بخش روشن هم از Aether می‌گذرد و بالاتر از مقدار واقعی نشان می‌دهد؛ فقط وصل‌شدن را ثابت می‌کند. برای پینگ واقعی اول وصل شوید.
- وقتی Psiphon روی Aether روشن است، Psiphon را روی حالت CDN auto نگذارید.
- ترنزپورت‌های بریج Tor که از پروکسی شماره نمی‌گیرند مسدود می‌مانند و مستقیم نمی‌روند.
- تغییر کلید از اتصال بعدی اعمال می‌شود؛ برای جابه‌جایی تونل زنده دوباره وصل شوید.

## ستاپ: هسته‌ها، حریم خصوصی و DNS روی HTTPS

درست زیر اسم اپ در بالای تنظیمات یک گروه ستاپ هست: **ستاپ DNS روی HTTPS**، **هسته‌ها** و **حریم خصوصی**. صفحه‌ی هسته‌ها نسخه‌ی نصب‌شده و موجود و حجم هر هسته را نشان می‌دهد و دانلود، به‌روزرسانی و حذف دارد؛ منوی اضافه‌کردن سرور هم وضعیت هر هسته (نصب‌نشده / به‌روزرسانی موجود / نصب‌شده) را کنار هر حساب یا تونلی که به آن نیاز دارد می‌نویسد.

در شبکه‌هایی که پاسخ جعلی DNS یا فیلترینگ دانلود را خراب می‌کند، اپ آدرس واقعی سرور را از فهرست داخلی ارائه‌دهنده‌های DNS-over-HTTPS (Cloudflare، Google، Quad9، AdGuard، Mullvad، OpenDNS و بیشتر، از جمله variantهای مستقیم بدون SNI) می‌گیرد، خودش آن‌ها را تست می‌کند، آدرس را پین می‌کند و گواهی TLS را همچنان با نام دامنه‌ی اصلی بررسی می‌کند؛ پاسخ جعلی هرگز پین نمی‌شود. صفحه‌ی ستاپ نشان می‌دهد آخرین اتصال با کدام ارائه‌دهنده بوده و دکمه‌ی تست دارد. یک کلید این مسیر را کنترل می‌کند و فقط برای دانلود هسته‌هاست (پیش‌فرض روشن). لینک‌های سابسکریپشن و ترافیک حساب‌ها — ورود، گرفتن کانفیگ و ساخت حساب، از جمله حساب مهمان Proton — همیشه مستقیم وصل می‌شوند. بعد از ستاپ اولیه‌ی اولین اجرا هم یک پاپ‌آپ یک‌باره برای ست‌کردن DNS می‌آید، چون دانلود هسته‌ها روی شبکه‌ی فیلترشده به آن نیاز دارد.

به‌روزرسانی هسته‌ها افزایشی است: ورک‌فلوی هفتگی `cores-update` نسخه‌ی تازه‌ی هر هسته را با مانیفست ریلیز `cores` مقایسه می‌کند و فقط هسته‌ی تغییریافته را بیلد و منتشر می‌کند. در اپ هم فقط همان هسته‌ای که می‌زنید دانلود می‌شود، SHA-256 آن قبل از نصب با مانیفست بررسی می‌شود و نسخه‌ی قبلی برای برگشت نگه داشته می‌شود. خود مانیفست هم با Ed25519 امضا می‌شود (`cores-manifest.json.sig` در ریلیز `cores`): اپ امضا را با کلید عمومی پین‌شده در خودش بررسی می‌کند و مانیفست بی‌امضا یا با امضای غلط را رد می‌کند، پس هیچ هسته‌ای از فهرست تأییدنشده دانلود نمی‌شود. کلید خصوصی امضا فقط به‌صورت سکرت `CORES_MANIFEST_SIGNING_KEY` در GitHub Actions است؛ نگهدارنده آن را در **Settings → Secrets and variables → Actions** (با فرمت PEM) می‌گذارد و یک بار `cores-update` را با `force` اجرا می‌کند؛ بدون این سکرت ورک‌فلو متوقف می‌شود و چیزی منتشر نمی‌کند. ساخت و چرخش جفت‌کلید در [docs/BUILD.md](docs/BUILD.md#signing-the-cores-manifest-ed25519) آمده است. داده‌ی geo دانلودی (`geoip.dat` و `geosite.dat`) هم با هش SHA-256 پین‌شده در سورس اپ بررسی و فقط از همان ریلیز دقیق پین‌شده گرفته می‌شود، نه `latest`؛ هش غلط رد می‌شود و فایل‌های geo موجود روی گوشی سر جایشان می‌مانند. اسکنر DNS داخل خود اپ ساخته شده و هسته‌ی دانلودی لازم ندارد. کانفیگ‌های Xray با فرمت تخت فعلی ساخته می‌شوند و کانفیگ‌های قدیمی Xray و sing-box هنگام واردکردن مهاجرت می‌کنند.

## موتورها (Engines)

هیچ موتوری داخل APK نیست؛ هر هسته از منبع اصلی خودش با `tools/build-cores.sh` بیلد و در ریلیز `cores` منتشر می‌شود و اپ آن را از تنظیمات › هسته‌ها دانلود می‌کند. لایسنس‌ها در [NOTICE](NOTICE) آمده‌اند.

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
| DNS tunnels | DNSTT, MasterDNS, CottenDNS and DoH, over UDP, TCP, DoT or DoH | [dnstt](https://www.bamsoftware.com/software/dnstt/) · [masterking32/MasterDnsVPN](https://github.com/masterking32/MasterDnsVPN) · [WhiteDNS/CottenDNS](https://github.com/WhiteDNS/CottenDNS) |
| WhiteDNS | WhiteDNS panel subscriptions install MasterDNS and CottenDNS profiles | [github.com/WhiteDNS](https://github.com/WhiteDNS) |
| Rakhsh | the Rakhsh tunnel (wss, quicv2, kcp, tcp routes); server-side guide in [docs/rakhsh-server.md](docs/rakhsh-server.md) | [CluvexStudio/rakhsh](https://github.com/CluvexStudio/rakhsh) |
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
- Speed test, MTU finder, the built-in DNS resolver scanner and a live log
- English, Persian, Russian and Chinese

## حریم خصوصی، پشتیبان و مجوزها

- **بدون اکانت، بدون بک‌اند ما، بدون آنالیتیکس.** صفحه‌ی حریم خصوصی (تنظیمات) کیل‌سوییچ (بستن همه‌ی ترافیک هنگام قطع VPN و وصل‌شدن دوباره)، مسدودکردن اسکرین‌شات فقط در بخش‌های حساس (شیت اکانت، ورود، رمزها، خروجی/ورودی)، رمز روی پروکسی محلی SOCKS/HTTP، اشتراک LAN فقط روی Wi-Fi/هات‌اسپات با هشدار روشن «رمزنگاری‌نشده»، کلیدهای IPv6 و DNS محلی و strict route را دارد. پیش‌فرض‌ها امن‌اند.
- **پشتیبان/خروجی همیشه رمزنگاری‌شده است.** پشتیبان کامل و خروجی تنظیمات رمز عبور می‌خواهند (دست‌کم ۸ نویسه)؛ فایل (`.vexa` با Argon2id و AES-256-GCM) هرگز کلید یا رمز سرور را به‌صورت متن ساده ندارد و خروجی بدون رمز وجود ندارد. هنگام بازگردانی، فایل اول رمزگشایی و بررسی می‌شود، پس رمز اشتباه یا فایل آسیب‌دیده چیزی را تغییر نمی‌دهد. پشتیبان‌های قدیمی (از جمله فایل‌های `.zsx` با رمز یا بدون رمز) هنوز بازگردانی می‌شوند؛ بدون رمزها فقط پس از یک هشدار روشن.
- **گزارش خطا** (در تنظیمات) خلاصه‌ای کوتاه و قابل‌فهم به‌همراه لاگ اخیر می‌سازد که رمزها، توکن‌ها، کلیدها، آدرس سرورها و آی‌پی‌ها از آن حذف شده‌اند؛ فقط وقتی خودتان کپی یا اشتراک بگذارید جابه‌جا می‌شود و چیزی آپلود نمی‌شود. لاگ کپی/اشتراک‌شده هم همین‌طور پاک‌سازی می‌شود.
- مجوز **`QUERY_ALL_PACKAGES`** برای پروکسی هر اپ (split tunnel) نگه داشته شده است: انتخاب‌گر باید همهٔ اپ‌های نصب‌شده، از جمله اپ‌های سیستمی/پس‌زمینهٔ غیرقابل‌اجرا، را نشان دهد تا هر کدام قابل مسیریابی یا مستثنا شدن باشند؛ اعلام محدودتر `<queries>` آن اپ‌ها را پنهان می‌کند. این فهرست فقط در انتخاب‌گر دیده می‌شود و از دستگاه بیرون نمی‌رود.
- **بیلد اندروید فقط ARM64 است** (اسپلیت `arm64-v8a`)؛ APK برای `armeabi-v7a` و `x86` و `x86_64` ساخته نمی‌شود.

## محدودیت‌های صادقانه

- **فقط ARM64**؛ APK برای armeabi-v7a و x86 و x86_64 نیست.
- Tor و hev-socks5-tunnel و OpenConnect از منبع رسمی خودشان و بدون پچ‌های قدیمی فورک بیلد می‌شوند، پس fake-SNI تور، flowCheck هِو و SSO اوپن‌کانکت ممکن است کار نکنند.
- پینگ Real Delay روی Aether بالاتر از پینگ واقعیِ وصل‌شده خوانده می‌شود؛ برای رتبه‌بندی و وصل‌شدن است، نه تأخیر واقعی.
- کانفیگ sing-box با outboundهایی که هسته‌ی رسمی ندارد (مثل Naive) با پیام روشن fail-closed می‌شود.
- چین دستی و outbound قانون مسیریابی هنوز از کلیدهای Over Aether عبور نمی‌کنند.

## بیلد (Building)

```sh
./tools/get-cores.sh android     # bundled geo data only (hash-pinned)
./gradlew :app:assembleDebug     # debug APK (ARM64 only: arm64-v8a split)
./tools/build-cores.sh --list    # downloadable cores
./tools/build-cores.sh xray tor  # build cores from upstream source
```

APK فقط داده‌ی جغرافیایی هش‌پین‌شده را دارد و هر هسته دانلودشونده است. بیلد دیباگ در CI از سکرت ثابت `DEBUG_KEYSTORE_BASE64` امضا می‌شود تا هر نسخه روی قبلی نصب شود (پکیج `com.vexa.vpn.debug`)؛ بدون سکرت، کلید موقت هر اجرا ساخته می‌شود. این فورک فقط اندروید است و سورس دسکتاپ و iOS اپ بیس در آن نیست.

ورک‌فلوهای گیت‌هاب: **check** (بررسی کامپایل و تست واحد)، **debug-apk**، **clean-build** (هفتگی، بدون کش)، **cores-update** (هفتگی یا دستی: فقط هسته‌ی تغییریافته بیلد و در ریلیز `cores` منتشر می‌شود؛ `force` همه را بیلد می‌کند)، **instrumentation**، **pin-cores** و **release-android** (دستی یا با تگ `v*`).

## هر بخش از کجا آمده

Vexa is based on [ZedSecure by CluvexStudio](https://github.com/CluvexStudio/ZedSecure)
(AGPL-3.0); the app code here is that codebase plus Vexa's own changes,
under the same licence, with copyright notices kept. Third-party cores are
not copied into the app code and not bundled in the APK: each is fetched
from its own upstream repository, built in CI as a separate
executable/library, and downloaded by the app from the `cores` release,
exactly as [NOTICE](NOTICE) describes. Where a feature was only *modelled* on another
app, the mechanism was studied and the code written here; that is stated in
[NOTICE](NOTICE) and in the account sections above. Trademarks and service
names (Firefox, Mozilla, Windscribe, Proton VPN, Lantern, Psiphon,
Tor, Geph, Amnezia, …) belong to their owners; this project is not
affiliated with or endorsed by them, and account features use your own
account/session on your device.

## لایسنس

[AGPL-3.0](LICENSE), same as the base app ZedSecure. The core also links
sing-box, Psiphon and sing-openvpn, which are GPL-3.0; section 13 of
GPL-3.0 allows combining them with AGPL-3.0 code, and each keeps its own
licence. See [NOTICE](NOTICE) for every third-party component.

</div>
