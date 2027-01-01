# امنیت — Security

امنیت اتصال و خود برنامه در Vexa اولویت است، بالاتر از سرعت و راحتی.
Connection and app security come first in Vexa, ahead of speed and convenience.

## کنترل‌ها — Controls

- **Fail-closed و kill-switch:** از لحظه‌ی قصد اتصال، ترافیک بیرون از تونل
  نمی‌رود؛ خرابی موتور، زنجیره یا برنامه‌ریزی اتصال، ترافیک را نگه می‌دارد
  تا کاربر خودش قطع کند. Traffic never leaves outside the tunnel from the
  moment connection is intended; engine, chain or planning failure holds
  traffic until the user disconnects.
- **خروجی بررسی‌شده — Verified exit:** اتصال فقط وقتی «متصل» اعلام می‌شود که
  خروجی واقعی از داخل خود تونل بررسی شده باشد، قابل دسترس باشد و با IP
  مستقیم یکی نباشد. کشور پین‌شده الزام‌آور است و مغایرت یا نامشخص‌بودنش
  اتصال را نگه می‌دارد؛ کشور فهرست‌شده‌ی سرور فقط راهنماست و مغایرت یا
  نامشخص‌بودنش در لاگ و هشدار Home گزارش می‌شود، بدون قطع اتصال. Connected
  is announced only after the real exit is verified through the tunnel,
  is reachable, and differs from the direct IP. A pinned exit country is
  enforced (mismatch or unknown holds traffic); a server's listed country
  is only a hint, and a mismatch or unknown country is reported in the log
  and a Home warning without disconnecting.
- **اسپلیت‌تونل بدون نشت — Split tunnel, no leak:** انتخاب اسپلیت هرگز در
  خرابی مسیر به خروجی مستقیم برنمی‌گردد؛ برنامه‌ی affected بسته می‌ماند.
  فقط bypass صریحی که خود کاربر تنظیم کرده مستقیم می‌رود. Split selections
  never fall back to direct on route failure; only bypass rules the user
  explicitly configured go direct.
- **رمزگذاری داده‌ی حساس — Encrypted secrets:** نشست‌ها، کلیدها و اعتبارنامه‌ها
  با کلید Android Keystore مهر می‌شوند؛ رمز حساب ذخیره نمی‌شود. Sessions,
  keys and credentials are sealed with an Android Keystore key; account
  passwords are not stored.
- **بکاپ و اشتراک — Backup and sharing:** خروجی و بکاپ همیشه رمزدار است و رمز
  می‌خواهد؛ اشتراک محلی پیش‌فرض خاموش و با احراز هویت است. Export and
  backup are always encrypted and password-protected; local sharing is off
  by default and authenticated.
- **اسکرین‌شات بخش‌های حساس — Sensitive-section screenshots:** شیت‌های حساب و
  ورود و دیالوگ‌های رمز/بکاپ/ورودی-خروجی به‌صورت پیش‌فرض از اسکرین‌شات
  محافظت می‌شوند (قابل خاموش‌کردن در تنظیمات ← حریم خصوصی)؛ صفحه‌های عادی
  آزادند. Account/sign-in sheets and password/backup/import-export dialogs
  are screenshot-protected by default (toggle in Settings → Privacy);
  normal screens are not.
- **توکن سوکت داخلی و رمز پروکسی محلی — Internal socket token and local
  proxy password:** همه‌ی اتصال‌های داخلی (Firefox، SSH، Tor از راه
  سوکت یونیکس خصوصی و پل احرازشده، carrier زنجیره، sidecar و probe)
  همیشه توکن داخلی می‌خواهند و پورت‌هایشان تصادفی است؛ در حالت VPN
  پروکسی محلی همیشه رمز موقت دارد و گزینه‌ی تنظیمات فقط جلوی حالت
  فقط‌پروکسی را کنترل می‌کند. هسته‌هایی که احراز محلی ندارند
  (Psiphon، Geph، Lantern، Aether، dnstt، CottenDNS، MasterDNS،
  Rakhsh) صادقانه در جدول فاز B سند زیر آمده‌اند و هیچ کلید
  پشتیبانی‌نشده‌ای به آن‌ها تزریق نمی‌شود. Every internal hop
  (Firefox, SSH, Tor via a private unix socket behind an authenticated
  bridge, chain carrier, sidecar, probe) always demands the internal
  token on a random port; in VPN mode the local proxy always has an
  ephemeral password and the Settings toggle controls only the
  proxy-only front. Cores with no local-auth surface (Psiphon, Geph,
  Lantern, Aether, dnstt, CottenDNS, MasterDNS, Rakhsh) are listed
  honestly in the phase-B table in the doc below, and no unsupported
  key is ever injected into them. Detail:
  [docs/LOCAL_PROXY_AUTH.md](docs/LOCAL_PROXY_AUTH.md).
- **RoutePlan یکپارچه — Unified RoutePlan:** اتصال، پینگ و رابط کاربری
  یک تصمیم مسیریابی می‌خوانند؛ هر hop مستقیم، از راه carrier یا مسدود
  با دلیلش برچسب می‌خورد، قانون مستقیم صریح برچسب دارد و hop مسدود
  در اتصال و پینگ هر دو fail-closed است. Connect, ping and the UI
  read one routing decision; each hop is labeled Direct, Carrier or
  Blocked with its reason, an explicit direct rule is labeled, and a
  Blocked hop fails closed in connect and ping alike.
- **هشدار یکپارچگی دستگاه — Device integrity warning:** روت یا دستکاری
  دستگاه به‌صورت غیرمسدودکننده هشدار داده می‌شود. Rooted or tampered
  devices get a non-blocking warning.
- **شبکه — Network:** ترافیک رمزگذاری‌نشده‌ی برنامه بسته است (جز استثناهای
  مستند در README)، DNS و IPv6 داخل تونل نگه داشته می‌شوند، و گزارش خطا و
  لاگ اشتراکی پاک‌سازی می‌شوند. App cleartext is blocked (documented
  exceptions in the README), DNS and IPv6 stay inside the tunnel, and
  error reports and shared logs are redacted.

## تست و حدود صادقانه — Testing and honest limits

تست‌های واحد منطق اتصال، خروجی بررسی‌شده و اسپلیت fail-closed در CI اجرا
می‌شوند. نشت صفر مطلق ادعا نمی‌شود؛ سند نهایی هر نسخه تست روی گوشی واقعی
است: اتصال هر موتور، بررسی IP خروجی، قطع موتور وسط کار، و اسپلیت با
برنامه‌ی انتخابی. Unit tests for connection logic, verified exit and
split fail-closed run in CI. Absolute zero leak is not claimed; the final
evidence for each release is on-device testing.

## گزارش آسیب‌پذیری — Reporting

آسیب‌پذیری را از راه Issues مخزن گزارش دهید و جزئیات قابل سوءاستفاده را
عمومی منتشر نکنید تا اصلاح شود:
https://github.com/mosi-g/Vexa/issues
Report vulnerabilities via the repository Issues and do not publish
exploitable details until fixed.

## Pinning status

The release signing-certificate pin is enforced at build time:
release packaging fails without a valid
`-Pvexa.releaseCertSha256`, so a shipped release always carries
the maintainer-supplied fingerprint (docs/BUILD.md). SPKI pins
are wired into the raw TLS paths but **not yet active**: no
verified pin values are recorded yet, so do not rely on SPKI
pinning until a release notes entry says the real values shipped
(docs/BUILD.md, "SPKI pins"). The cores manifest is verified
against two pinned Ed25519 keys during rotation overlap; either
key's signature is accepted until the old slot is retired.
