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
- **رمز پروکسی محلی — Local proxy password:** پروکسی محلی SOCKS/HTTP
  به‌صورت پیش‌فرض رمز می‌خواهد؛ در حالت فقط پروکسی رمز در تنظیمات قابل
  دیدن و بازسازی است و شنونده‌های پشتی موتورها (Tor، Geph، Lantern،
  Psiphon، Aether) فقط روی loopback و با پورت موقت‌اند. The local
  SOCKS/HTTP proxy requires a password by default; in proxy-only mode it
  is viewable/regeneratable in Settings, and engine backend listeners
  are loopback-only on ephemeral ports. Detail:
  [docs/LOCAL_PROXY_AUTH.md](docs/LOCAL_PROXY_AUTH.md).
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

The release signing-certificate pin and SPKI pins are frameworks
only and are **not yet active** in shipped builds: no verified
fingerprint/pin values are baked in yet (see docs/BUILD.md,
"Release signing-certificate pin" and "SPKI pins"). Do not rely
on certificate pinning until a release notes entry says the real
values shipped.
