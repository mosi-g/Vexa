# تغییرات امنیتی — Security changelog

فقط تغییرات کلی امنیتی هر نسخه اینجا نوشته می‌شود.
Only the headline security changes of each version are listed here.

## Unreleased

- توکن سوکت داخلی همیشه فعال است: Firefox/SSH احراز می‌شوند، Tor فقط
  روی سوکت یونیکس خصوصی پشت پل احرازشده است، carrier و sidecar و
  probe توکن می‌خواهند، پورت‌های قابل‌پیش‌بینی تصادفی شدند و
  secure* روی همه‌ی inboundهای loopback fail-closed است. RoutePlan
  یکپارچه برای اتصال/پینگ/UI با برچسب قانون مستقیم. Internal socket
  token always on: Firefox/SSH authenticate, Tor is unix-socket-only
  behind an authenticated bridge, carrier/sidecar/probe demand the
  token, predictable ports randomized, secure* fail-closed on every
  loopback inbound. Unified RoutePlan for connect/ping/UI with
  direct-rule labeling. Per-core phase-B skips are documented in
  docs/LOCAL_PROXY_AUTH.md; no unsupported key is injected.

- پروکسی محلی در حالت فقط پروکسی هم رمز می‌خواهد (پیش‌فرض روشن، رمز در
  تنظیمات قابل دیدن و بازسازی)؛ شنونده‌های پشتی Tor/Geph/Lantern/Psiphon/
  Aether فقط loopback و با پورت موقت‌اند و رمز SOCKS اشتراک محلی با
  Keystore مهر می‌شود. Proxy-only local proxy now requires the viewable
  password (on by default); engine backends are loopback/ephemeral and
  the LAN SOCKS password is Keystore-sealed.
- پروکسی HTTP محلی هم رمز می‌گیرد؛ هشدار برای خاموش‌بودن بررسی گواهی،
  اشتراک http و پروکسی‌های باز؛ سخت‌ترشدن زنجیره‌ی تأمین. Local HTTP proxy
  now requires auth; warnings for disabled certificate checks, http
  subscriptions and open proxies; stricter core fetching.

## 1.1.2

- اتصال فقط با خروجی بررسی‌شده اعلام می‌شود؛ خروجی اشتباه یا بررسی‌نشده
  ترافیک را نگه می‌دارد و خطا نشان می‌دهد. Connected is announced only
  with a verified exit; a wrong or unverifiable exit holds traffic.
- اسپلیت‌تونل در خرابی مسیر به مستقیم برنمی‌گردد؛ برنامه‌ی affected بسته
  می‌ماند و فقط bypass صریح کاربر مستقیم است. Split tunnel never falls
  back to direct on failure; only explicit user bypass goes direct.
- مسدودکردن اسکرین‌شات فقط برای بخش‌های حساس (حساب، ورود، رمز، بکاپ)،
  با پیش‌فرض امن و تاگِل در تنظیمات. Screenshot blocking for sensitive
  sections only, secure by default, with a settings toggle.
- هشدار غیرمسدودکننده‌ی روت/دستکاری دستگاه. Non-blocking root/tamper
  warning.
- سند امنیت و همین changelog اضافه شد. SECURITY.md and this changelog
  added.

## 1.1.1 و قبل‌تر — and earlier

- kill-switch از لحظه‌ی قصد اتصال و رفتار fail-closed در همه‌ی انتقال‌ها.
- رمزگذاری داده‌ی حساس با Android Keystore، بکاپ خروجی رمزدار و اشتراک
  محلی با احراز هویت.
- بستن ترافیک رمزگذاری‌نشده‌ی برنامه و نگه‌داشتن DNS و IPv6 داخل تونل.
- پاک‌سازی لاگ و گزارش خطا، هشدار ایمپورت کانفیگ خام.
- حذف WStunnel و hide.me.

نشت صفر مطلق ادعا نمی‌شود؛ سند نهایی هر نسخه تست روی گوشی واقعی است.
Absolute zero leak is not claimed; on-device testing is the final evidence.
