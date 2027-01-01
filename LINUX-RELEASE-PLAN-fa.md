# انتشار Vexa برای لینوکس — چه لازم است

## خبر خوب
رابط کاربری و منطق اصلی در ماژول مشترک Kotlin Multiplatform (shared) است و
Compose Multiplatform دارد؛ یعنی اسکلت دسکتاپ از قبل نیمه‌آماده است.

## کارهای لازم
1. **تارگت دسکتاپ**: افزودن jvm/desktop target به shared + یک ماژول desktop
   با پنجره Compose (Main.kt). بیشتر UI فعلی دوباره استفاده می‌شود.
2. **TUN لینوکس**: به‌جای VpnService اندروید، ساخت tun device با
   /dev/net/tun (نیاز به root یا CAP_NET_ADMIN / polkit)، ست‌کردن
   route و DNS (systemd-resolved یا resolv.conf) و برگرداندن آن‌ها هنگام قطع.
   kill-switch با nftables/iptables (fail-closed مثل اندروید).
3. **هسته‌ها برای x86_64/arm64 لینوکس**: بیلد لینوکسی هر ۱۴ هسته از آپ‌استریم
   اصلی (Xray, sing-box, hev, zeptun, Tor, Psiphon...) در CI، مانیفست امضاشده
   و دانلود درون‌برنامه‌ای با SHA-256 — همان مدل اندروید، فقط باینری لینوکس.
   بعضی هسته‌ها نسخه لینوکس ندارند و باید حذف یا جایگزین شوند.
4. **ذخیره‌سازی امن**: به‌جای Android Keystore، از libsecret (GNOME Keyring /
   KWallet) یا فایل رمزنگاری‌شده با رمز کاربر.
5. **بسته‌بندی**: AppImage (ساده‌ترین، یک فایل)، بعد .deb/.rpm و Flatpak.
   Flatpak برای TUN محدودیت دارد؛ AppImage + polkit واقع‌بینانه‌تر است.
6. **CI**: ورک‌فلو جدا برای بیلد لینوکس (x86_64 اول)، تست روی اوبونتو/دبیان.
7. **مجوزها**: اجرای TUN با helper کوچک root (polkit) جدا از UI کاربر.

## برآورد
MVP (UI + Xray/sing-box + TUN + AppImage): چند هفته کار متمرکز.
همه هسته‌ها و برابری کامل با اندروید: بیشتر، و به موجود بودن بیلد لینوکسی
هر هسته بستگی دارد.
