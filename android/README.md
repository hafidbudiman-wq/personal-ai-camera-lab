# CamLab APK (V0.5, prototipe)

Satu aplikasi, dua peran: **Jadi kamera** dan **Lihat kamera** (gambar, suara, bicara, rekam). HP lain juga bisa menonton lewat browser.

- Kamera (CameraX) dan server jalan di *foreground service*, dirancang tetap jalan saat layar mati.
- Halaman Viewer, Analisa gerakan, Deteksi benda + model AI sudah ada di dalam APK (diambil dari `../camlab/static`).
- Hanya mendengarkan di `127.0.0.1` dan IP Tailscale, port **8090** (versi Termux memakai 8080). Semua akses wajib token.
- Token dibuat di HP itu sendiri. QR berisi token tidak bisa di-screenshot.
- Log ada di penyimpanan privat aplikasi, tidak keluar dari HP.

Cara pakai: pasang APK → **Nyalakan kamera** → izinkan kamera → nyalakan Tailscale → **QR** → scan dari HP lain. Tanpa HP kedua: pilih **Gerakan** atau **Benda** di atas gambar.

Tes layar mati: tekan Nyalakan kamera, matikan layar 10 menit, buka lagi. Aplikasi menampilkan lama layar mati, jumlah frame, dan jeda terlama.

Update: aplikasi mengecek `version.json` di branch `apk` saat dibuka (paling sering tiap 30 menit), atau lewat *Pengaturan → Cek update*. Kalau ada versi baru muncul kartu **Update**: APK diunduh, dicek SHA-256-nya, lalu Android minta konfirmasi pasang. Android hanya menerima APK dengan kunci yang sama. Kamera berhenti saat update, jadi harus dinyalakan lagi.

Rekam: tekan **Rekam** di aplikasi atau di Viewer. Video masuk Galeri (`Movies/CamLab`), dibagi per 10 menit, ±700 MB per jam. Suara bisa dimatikan di *Pengaturan → Mikrofon*.

## Build

Butuh JDK 17+, Gradle 8.14, dan Android SDK 35 (`android/local.properties` berisi `sdk.dir=...`).

```bash
bash bin/fetch-models.sh                      # sekali, model AI ikut masuk ke APK
cd android && gradle testDebugUnitTest assembleDebug
```

APK rilis ditandatangani dengan kunci di luar repo: `CAMLAB_SIGNING=/path/signing.properties gradle assembleRelease`.

Terbitkan versi baru (naikkan `versionCode` dulu, build, lalu):

```bash
bash bin/publish-apk.sh "Catatan singkat versi ini"
```
