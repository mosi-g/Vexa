# تغییرات امنیتی — Security changelog

فقط تغییرات کلی امنیتی هر نسخه اینجا نوشته می‌شود.
Only the headline security changes of each version are listed here.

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
