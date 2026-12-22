# CamLab APK (V0.2, prototipe)

Aplikasi Android pengganti Termux + Chrome di **HP kamera**. HP lain tetap cukup pakai browser.

- Kamera (CameraX) dan server jalan di *foreground service*, dirancang tetap jalan saat layar mati.
- Halaman Viewer dan Analisa gerakan + model AI sudah ada di dalam APK (diambil dari `../camlab/static`).
- Hanya mendengarkan di `127.0.0.1` dan IP Tailscale, port **8090** (versi Termux memakai 8080). Semua akses wajib token.
- Token dibuat di HP itu sendiri. QR berisi token tidak bisa di-screenshot.
- Log ada di penyimpanan privat aplikasi, tidak keluar dari HP.

Cara pakai: pasang APK → **▶ Mulai** → izinkan kamera → nyalakan Tailscale → **QR Analisa gerakan** → scan dari HP lain.

Tes layar mati: tekan ▶ Mulai, matikan layar 10 menit, buka lagi. Aplikasi menampilkan lama layar mati, jumlah frame, dan jeda terlama.

## Build

Butuh JDK 17+, Gradle 8.14, dan Android SDK 35 (`android/local.properties` berisi `sdk.dir=...`).

```bash
bash bin/fetch-models.sh                      # sekali, model AI ikut masuk ke APK
cd android && gradle testDebugUnitTest assembleDebug
```

APK rilis ditandatangani dengan kunci di luar repo: `CAMLAB_SIGNING=/path/signing.properties gradle assembleRelease`.
