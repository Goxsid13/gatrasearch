# MediaForge

Browser Android (Kotlin + Compose) dengan ad-block dan pengunduh video (file langsung, HLS, DASH).

## Build
- Android Studio: buka folder ini, tunggu sync, Build > Build APK(s).
- GitHub Actions: push ke `main`, ambil artifact `MediaForge-APK` (satu file: MediaForge-release.apk).
  Release ditandatangani dengan kunci debug: cukup untuk sideload, bukan untuk Play Store.

## Catatan teknis
- **WebView vs GeckoView:** WebView dipakai (ringan, APK kecil). GeckoView relevan bila butuh codec/MSE yang lebih luas atau
  perilaku sama di semua perangkat, tetapi menambah puluhan MB dan API-nya berbeda.
- **Muxing:** `MediaMuxer` bawaan Android (tanpa dependensi, APK kecil, tanpa re-encode). Terbatas pada codec yang didukung
  perangkat; FFmpeg lebih fleksibel tetapi menambah puluhan MB.
- **DRM:** stream Widevine/PlayReady/FairPlay/SAMPLE-AES ditandai "Terproteksi" dan tidak diproses.
- **Batas lain:** iklan yang disisipkan server ke dalam stream, video `blob:` tanpa manifest, token kedaluwarsa di URL,
  dan DASH multi-Period (hanya Period pertama).
- Unduhan disimpan di `Movies/MediaForge`.
