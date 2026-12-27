# CamLab APK (V0.6, prototipe)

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

CCTV (IP camera): di layar utama tekan **CCTV (IP camera)**, isi IP, username, dan password, lalu **Tes koneksi** dan **Lihat langsung**. Kalau stabil, **Jadikan CCTV sumber gambar** membuat HP ini meneruskan CCTV ke Viewer, Gerakan, dan Benda seperti kamera biasa. Detail, hasil QA, dan lembar uji: [docs/CCTV-V0.6.md](../docs/CCTV-V0.6.md).

## Build

Butuh JDK 17+, Gradle 8.14, dan Android SDK 36 (`android/local.properties` berisi `sdk.dir=...`).

```bash
bash bin/fetch-models.sh                      # sekali, model AI ikut masuk ke APK
cd android && gradle testDebugUnitTest assembleDebug
```

APK rilis ditandatangani dengan kunci di luar repo: `CAMLAB_SIGNING=/path/signing.properties gradle assembleRelease`.

Versi percobaan yang terpasang berdampingan dengan CamLab biasa (nama paket, port 8091, dan data terpisah, tanpa tombol Update): `gradle assemblePreview` dengan env yang sama. Jangan diterbitkan ke branch `apk`.

Terbitkan versi baru (naikkan `versionCode` dulu, build, lalu):

```bash
bash bin/publish-apk.sh "Catatan singkat versi ini"
```
