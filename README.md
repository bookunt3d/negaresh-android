<div align="center">

# نگارش

**تبدیل آفلاین گفتار فارسی و انگلیسی به متن در اندروید**

[دانلود APK امضاشده](https://github.com/bookunt3d/negaresh-android/releases/latest/download/Negaresh.apk) · [آخرین نسخه](https://github.com/bookunt3d/negaresh-android/releases/latest) · [English README](README.en.md)

اندروید ۷٫۰ به بالا · ARM64 و x86_64 · حدود ۴۵ مگابایت

</div>

<div dir="rtl">

## معرفی

نگارش فایل صوتی را با مدل رسمی فارسی–انگلیسی `en-fa` از TinyASR روی خود دستگاه به متن تبدیل می‌کند. مدل داخل APK است و از همان اولین اجرا آفلاین کار می‌کند. می‌توانی متن را کپی کنی یا در یک فایل TXT با کدگذاری UTF-8 ذخیره کنی.

## نمای برنامه

<p align="center">
  <img src="docs/screenshots/negaresh-android.png" alt="رابط فارسی برنامهٔ نگارش در اندروید" width="360">
</p>

تصویر از اجرای نسخهٔ منتشرشدهٔ نگارش در شبیه‌ساز اندروید ۷٫۰ گرفته شده است.

## شروع سریع

1. [APK را از گیت‌هاب دانلود و نصب کن.](https://github.com/bookunt3d/negaresh-android/releases/latest/download/Negaresh.apk)
2. در برنامه روی **انتخاب فایل** بزن و فایل صوتی‌ات را باز کن.
3. حالت **خودکار**، **فارسی** یا **English** را انتخاب کن و روی **تبدیل به متن** بزن.
4. پس از پایان پردازش، **کپی متن** یا **ذخیرهٔ TXT** را انتخاب کن.

## زبان‌ها و فرمت‌ها

| گزینه | رفتار |
| ---: | ---: |
| **خودکار** | TinyLID زبان را در بخش‌های گفتار تشخیص می‌دهد و برای فایل‌های فارسی، انگلیسی و دوزبانه کاربرد دارد |
| **فارسی** و **English** | زبان کل فایل را دستی تعیین می‌کنند |
| **فرمت‌ها** | MP3، WAV، AAC/M4A، FLAC، Ogg Vorbis/Opus، WebM و WMA |

در حالت خودکار، تغییر زبان وسط یک عبارت کوتاه و پیوسته ممکن است از دست برود. اگر زبان کل فایل را می‌دانی، می‌توانی آن را دستی انتخاب کنی. در فایل‌های چندمسیره، برنامه یک مسیر صوتی را خودکار انتخاب می‌کند.

## پردازش و حریم خصوصی

برنامه فایل را با انتخاب‌گر اندروید باز می‌کند، برای رمزگشایی یک کپی در حافظهٔ موقت خصوصی می‌سازد و پس از پردازش آن را پاک می‌کند. نگارش مجوز اینترنت، میکروفون یا دسترسی عمومی به حافظه را درخواست نمی‌کند.

## ساخت از سورس

[بستهٔ کامل سورس را از Release بگیر.](https://github.com/bookunt3d/negaresh-android/releases/latest/download/Negaresh-source.tar.gz) این بسته شامل کد برنامه، مدل‌ها و سورس وابستگی‌های لازم است.

برای ساخت به لینوکس x86_64، ‏JDK 17 یا جدیدتر، Rust، ‏GNU Make، ‏Zip، ‏Android SDK Platform 35، ‏Build Tools 35.0.0 و ‏NDK 28.2.13676358 نیاز داری. متغیرهای `JAVA_HOME` و `ANDROID_SDK_ROOT` را به مسیر ابزارهای نصب‌شده تنظیم کن.

</div>

```bash
rustup target add aarch64-linux-android x86_64-linux-android
mkdir -p vendor/ffmpeg
tar -xf vendor/ffmpeg-7.1.4.tar.xz -C vendor/ffmpeg --strip-components=1

export TINYASR_DIR="$PWD/vendor/tinyasr"
export FFMPEG_DIR="$PWD/vendor/ffmpeg"
export MODELS_DIR="$PWD/vendor/models"

./build-apk.sh
```

<div dir="rtl">

خروجی در مسیر `build/Negaresh.apk` قرار می‌گیرد. اسکریپت به‌طور پیش‌فرض یک کلید محلی برای امضا می‌سازد. برای استفاده از کلید خودت، `APK_KEYSTORE`، `APK_KEY_ALIAS` و `APK_STOREPASS_FILE` را تنظیم کن. برای انتشار به‌روزرسانی‌های بعدی از همان کلید امضا استفاده کن.

## مجوز و وابستگی‌ها

نگارش تحت مجوز GPL-3.0-or-later منتشر شده است. جزئیات مجوزها و نسخه‌های TinyASR، TinyLID، Silero VAD و FFmpeg در فایل اعلان‌های پروژه آمده است. [مجوز پروژه](LICENSE) · [اعلان وابستگی‌ها](NOTICE.md) · [مخزن TinyASR](https://github.com/dkaraush/tinyasr)

</div>
