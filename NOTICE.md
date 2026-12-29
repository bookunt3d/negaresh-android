# Third-party notices

Negaresh is licensed under the GNU General Public License, version 3 or later.

- **TinyASR**, the `en-fa` model and **TinyLID** are from Telegram Messenger and the TinyASR contributors. They are licensed under GPL-3.0-or-later with the TinyASR app-store exception. The engine source revision is `8bdecc4d2bdd3eb53f3c7961372f8b102ea86dd0`. The model revision is `fd84d0d9d53869464859e521b7e783ddae89f056`. [Engine source](https://github.com/dkaraush/tinyasr/tree/8bdecc4d2bdd3eb53f3c7961372f8b102ea86dd0) · [Model files and training attribution](https://huggingface.co/TelegramMessenger/TinyASR/tree/fd84d0d9d53869464859e521b7e783ddae89f056)
- **Silero VAD** is from the Silero team and is licensed under MIT. [Source and license](https://github.com/snakers4/silero-vad)
- **FFmpeg 7.1.4** is from the FFmpeg developers. This build includes the LGPL libraries libavformat, libavcodec, libavutil and libswresample. The source bundle includes the release archive and Android build scripts for rebuilding and relinking the APK with a modified FFmpeg. [FFmpeg source](https://ffmpeg.org/releases/ffmpeg-7.1.4.tar.xz)

- **Vazirmatn 33.003** is from Saber Rastikerdar and the Vazirmatn project, licensed under the SIL Open Font License 1.1. The unmodified font files and their license are in `assets/fonts/`. [Vazirmatn source](https://github.com/rastikerdar/vazirmatn/tree/v33.003)


## Offline OCR dependencies

- **Khatkhan v1.0.0**, including the browser reader, the Khatkhan K8 recognizer, the PP-OCRv6 Small detector and the number recognition model, is distributed under Apache 2.0. The browser reader files are unmodified. Negaresh provides the Android and worker integration. [Khatkhan source and attribution](https://github.com/RezaRoustaei/khatkhan/tree/v1.0.0) · [Apache 2.0 license](licenses/Khatkhan-Apache-2.0.txt) · [Khatkhan notice](licenses/Khatkhan-NOTICE.txt)
- **Khatkhan's lexicon and word counts** are derived from [Persian Wikipedia](https://fa.wikipedia.org/) and are included as provided under [CC BY-SA 4.0](https://creativecommons.org/licenses/by-sa/4.0/). [Distribution details](https://github.com/RezaRoustaei/khatkhan/releases/tag/v1.0.0)
- **ONNX Runtime Web 1.31.1** is distributed under MIT with its third-party notices, and **bidi-js 1.0.3** under MIT. License and notice files are included in the APK's OCR assets. [ONNX Runtime](https://github.com/microsoft/onnxruntime/tree/v1.31.1) · [bidi-js](https://github.com/lojjic/bidi-js)

## Video and translation dependencies

- AndroidX Media3 1.5.1 provides the MP4 video transformation and overlay pipeline under Apache 2.0. [AndroidX Media3](https://github.com/androidx/media/tree/1.5.1)
- Google ML Kit Translate 17.0.3 provides on-device text translation. The model downloads are managed by Google's SDK. [Google ML Kit Terms](https://developers.google.com/ml-kit/terms)
