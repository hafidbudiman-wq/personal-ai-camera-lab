# Lembar Uji V0.1 — Phone as Server + Browser Camera Test

Salin file ini per HP (mis. `TEST-A72-2026-12-21.md`), isi kolom **Hasil** dengan PASS / FAIL / SEBAGIAN, lalu tempel output `bash bin/report.sh` untuk tiap uji.

**HP kamera:** ____________ (model, Android/One UI ver.) **Tanggal:** ____________
**Device viewer:** ____________ **Versi CamLab:** `git rev-parse --short HEAD` = ______
**Setting:** resolusi ______ FPS kirim ______ kualitas JPEG ______ **Baterai awal:** ____% **Suhu awal:** ____°C

Tip: catat jam mulai & selesai tiap uji (waktu HP), lalu `bash bin/report.sh --from "YYYY-MM-DD HH:MM" --to "YYYY-MM-DD HH:MM"`.

| # | Uji | Langkah | Lulus jika | Hasil | Catatan / angka |
|---|-----|---------|-----------|-------|-----------------|
| 1 | Server lokal | `bash bin/start.sh --bg`, buka link Kamera + Viewer di HP yang sama | Viewer tampil, umur frame < 1,5 dtk, seq naik terus | | FPS: |
| 2 | Remote, Wi-Fi beda jaringan | HP kamera di Wi-Fi A, viewer (laptop/HP) di Wi-Fi B, buka link Tailscale | Gambar tampil, umur frame < 2 dtk | | FPS viewer: |
| 3 | Remote, HP kamera pakai Telkomsel 4G | Matikan Wi-Fi HP kamera (data seluler saja), viewer dari jaringan lain | Gambar tampil lewat Tailscale | | FPS / umur frame: |
| 4 | Kamera foreground 10 mnt | Halaman kamera tetap di depan, layar nyala | Tidak ada `gap_start`, FPS stabil | | FPS min/maks: |
| 5 | Background 10 mnt | Tekan Home (Chrome ke background), layar tetap nyala | Catat: kamera tetap kirim? kapan berhenti? | | gap pertama setelah __ dtk |
| 6 | Layar mati 10 mnt | Matikan "Layar tetap nyala", tekan tombol power | Catat: kamera tetap kirim? (perkiraan: berhenti → bukti perlu APK) | | |
| 7 | Pemulihan jaringan | Saat streaming, matikan Wi-Fi/data HP viewer 1 mnt, nyalakan lagi; lalu ulangi untuk HP kamera | Viewer otomatis tersambung lagi tanpa reload; server tetap jalan | | waktu pulih: |
| 8 | Operasi offline | Mode pesawat di HP kamera (Wi-Fi & data mati), viewer di HP yang sama (127.0.0.1) | Streaming lokal tetap jalan | | |
| 9 | Tolak akses tidak sah | Dari device lain buka `http://100.x.y.z:8080/viewer` tanpa token / token salah; coba juga IP Wi-Fi HP (192.168.x.x:8080) | 401 / 429, IP Wi-Fi tidak bisa dibuka sama sekali; `auth_rejected` tercatat | | |
| 10 | Baseline termal / RAM / baterai | Streaming 30 mnt dicolok charger | Catat suhu maks, RAM min, baterai, CPU server | | suhu maks __°C, RAM min __ MB |

## Ringkasan

- Uji yang FAIL: ______________________
- Uji 5 & 6 (background / layar mati) → rekomendasi untuk V0.2: [ ] tetap Arsitektur A  [ ] pindah ke APK native (Arsitektur B)
- Masalah lain (panas, kamera error, Termux dimatikan sistem, dll): ______________________

## Lampiran: output `bin/report.sh`

```
(tempel di sini)
```

## Tambahan: Analisa gerakan (bodyweight)

| # | Uji | Cara | Hasil |
|---|---|---|---|
| A1 | Model termuat | HP analis buka `/analisa`, "Mesin AI" hijau (GPU/CPU) | ☐ |
| A2 | FPS analisa & waktu deteksi | catat angka "FPS analisa" & "Waktu deteksi pose" | ___ FPS / ___ ms |
| A3 | Squat 10x | hitungan di layar = 10? | ___ / 10 |
| A4 | Push-up 10x | hitungan di layar = 10? | ___ / 10 |
| A5 | Koreksi form | sengaja squat dangkal / pinggul turun saat push-up, muncul koreksi? | ☐ |
| A6 | Log set | ✓ Simpan set, lalu `bash bin/report.sh --last 30m` ada baris "Latihan" | ☐ |
