# Personal AI Camera Lab — V0.1

**[⬇️ Download APK CamLab](https://github.com/hafidbudiman-wq/personal-ai-camera-lab/raw/apk/CamLab.apk)** (Android 9+, tanpa Termux; prototipe V0.5: satu aplikasi untuk HP kamera dan HP penonton, dengan rekaman, suara dua arah, analisa gerakan, dan deteksi benda). Cara pakai: [android/README.md](android/README.md).

**Phone as Server + Browser Camera Test** (Arsitektur A, prototipe).

HP Android bekas jadi server kamera: Chrome di HP mengambil gambar kamera → dikirim ke server Python lokal (Termux) → dilihat dari browser mana pun lewat **Tailscale**. Belum ada AI di V0.1; tujuan versi ini adalah **mengukur** apakah arsitektur browser kuat jalan di background / layar mati, sebelum memutuskan pindah ke APK native (V0.2).

Prinsip: server di HP, tanpa root, tanpa API berbayar, tidak pernah di-expose ke publik, token akses dibuat saat instalasi (tidak ada di kode / GitHub).

---

## Cara kerja singkat

```
 HP kamera (A72)                                    Device lain (HP/laptop)
 ┌──────────────────────────────────────┐           ┌──────────────────────┐
 │ Chrome: /camera  ──JPEG + seq + ts──▶│           │ Browser: /viewer     │
 │          (127.0.0.1)                 │           │                      │
 │ Termux: python -m camlab             │◀─Tailscale─┤ http://100.x.y.z:8080│
 │   bind 127.0.0.1 + IP Tailscale saja │  (WireGuard)                     │
 │   token wajib, log & metrics         │           └──────────────────────┘
 └──────────────────────────────────────┘
```

- Tiap frame membawa **nomor urut (seq)**, **timestamp**, jumlah frame kamera asli, dan hash isi gambar → frame beku / kamera berhenti langsung kelihatan (banner merah/kuning di viewer + event di log).
- Server **hanya** mau bind ke `127.0.0.1` dan IP Tailscale (`100.64.0.0/10`, dicek juga bahwa Tailscale benar-benar aktif). `0.0.0.0`, IP Wi-Fi, dan IP operator ditolak oleh kode.
- Semua akses butuh token. Salah token 10× dalam 10 menit → IP diblokir 10 menit. Semua penolakan tercatat.
- Hanya Python standard library: **tidak perlu pip / venv**.

---

## A. Persiapan HP (sekali per HP)

1. **Termux dari F-Droid** (bukan Play Store): <https://f-droid.org/packages/com.termux/>
   Opsional dari F-Droid juga (sumber harus sama dengan Termux): **Termux:API** (baca baterai/suhu) dan **Termux:Boot** (auto-start).
2. **Tailscale** dari Play Store → login → status *Connected*. Login akun yang sama di device viewer (laptop/HP lain).
3. **Matikan optimasi baterai** untuk Termux, Chrome, dan Tailscale
   (Samsung: *Settings → Apps → [app] → Battery → Unrestricted*; juga keluarkan dari *Sleeping apps* di *Battery → Background usage limits*).
4. **Lindungi baterai** (Samsung: *Settings → Battery → More battery settings → Protect battery*, maks 85% — di One UI 6.1+ pilih *Maximum* = 80%). HP akan dicolok terus.
5. Cek fisik baterai dulu (tidak menggembung, tidak panas berlebih) sebelum uji lama.
6. Android 12+: kalau Termux tiba-tiba mati dengan `[Process completed (signal 9)]`, aktifkan *Developer options → Disable child process restrictions* (Android 14+). Ini opsi resmi Android, bukan bypass keamanan.

## B. Instal di HP pertama (Samsung A72)

Buka Termux, lalu:

```bash
pkg update -y && pkg upgrade -y && pkg install -y git
git clone https://github.com/hafidbudiman-wq/personal-ai-camera-lab.git ~/personal-ai-camera-lab
cd ~/personal-ai-camera-lab
bash install.sh
```

> Repo **private**? Pakai `gh` (login sekali per HP lewat kode di browser, tanpa mengetik password):
> ```bash
> pkg update -y && pkg upgrade -y && pkg install -y gh git
> gh auth login            # pilih GitHub.com → HTTPS → Login with a web browser
> gh repo clone hafidbudiman-wq/personal-ai-camera-lab ~/personal-ai-camera-lab
> cd ~/personal-ai-camera-lab && bash install.sh
> ```

`install.sh` akan: memasang `python git curl termux-api`, membuat token acak di `config/secret.env` (chmod 600, tidak ikut git), bertanya nama HP, dan mendeteksi IP Tailscale.

## C. Menjalankan

```bash
bash bin/start.sh --bg     # server jalan di background + termux-wake-lock
bash bin/url.sh            # tampilkan link (RAHASIA, berisi token)
bash bin/url.sh --qr       # + QR code link viewer Tailscale
bash bin/url.sh --qr-analisa   # QR halaman Analisa gerakan
```

1. Di **Chrome HP kamera**, buka link **Kamera** (`http://127.0.0.1:8080/camera?token=...`) → izinkan kamera → **▶ Mulai**.
   Wajib lewat `127.0.0.1`, karena Chrome hanya mengizinkan kamera di localhost/HTTPS.
2. Di device lain (terhubung Tailscale), buka link **Viewer via Tailscale** (`http://100.x.y.z:8080/viewer?token=...`).
   Setelah dibuka sekali, token dipindah ke cookie dan hilang dari address bar.

Perintah lain:

| Perintah | Fungsi |
|---|---|
| `bash bin/status.sh` | status server (JSON) |
| `bash bin/stop.sh` | hentikan server + lepas wake lock |
| `bash bin/report.sh --last 10m` | ringkasan uji dari log (FPS, gap, baterai, suhu, RAM, akses ditolak) |
| `bash bin/report.sh --from "2026-12-21 19:00" --to "2026-12-21 19:10"` | ringkasan jendela waktu tertentu |
| `bash bin/rotate-token.sh` | ganti token (link lama tidak berlaku setelah restart) |
| `bash update.sh` | tarik versi terbaru dari GitHub (config & token tetap) |
| `bash install.sh --boot` | pasang auto-start server saat HP nyala (Termux:Boot) |

Log ada di `logs/`: `camlab.log` (teks), `events.jsonl` (event penting), `metrics.csv` (tiap 10 dtk: FPS, umur frame, baterai, suhu, RAM, CPU).

## C1. Tombol di home screen (tanpa ketik perintah)

`install.sh` / `update.sh` otomatis memasang tombol untuk app **Termux:Widget**:

| Tombol | Fungsi |
|---|---|
| CamLab Kamera | nyalakan server + buka halaman Kamera di Chrome, kamera langsung mulai |
| CamLab Analisa | buka halaman Analisa gerakan di HP ini |
| CamLab QR Analisa | tampilkan QR Analisa untuk di-scan HP analis |
| CamLab Stop | matikan server |
| CamLab Update | tarik versi terbaru dari GitHub |
| CamLab Laporan | ringkasan log 1 jam terakhir |

Sekali pasang:
1. Install **Termux:Widget** dari sumber yang sama dengan Termux (GitHub releases `termux/termux-widget`, file `...github-debug.apk`; versi Play Store jangan).
2. Android Settings → Apps → Termux → izinkan **Appear on top / Draw over other apps** (supaya tombol bisa membuka Chrome).
3. Tahan layar home → **Widgets** → **Termux:Widget** → taruh di home screen. Tombol CamLab muncul di situ.
   Kalau tombol belum ada: `bash bin/install-shortcuts.sh`, lalu refresh widget.

HP analis tidak perlu Termux: buka link Analisa sekali (QR), lalu di Chrome menu ⋮ → **Add to Home screen**.

## C2. Analisa gerakan (bodyweight training)

Satu HP jadi **kamera**, HP lain jadi **analis** yang melihat gerakan, menghitung repetisi, dan mengoreksi form.
AI-nya **MediaPipe Pose Landmarker lite** (Google, lisensi Apache-2.0): jalan di browser HP analis, lokal, gratis, tanpa API.

1. HP kamera: model diunduh sekali saat `install.sh` (~20 MB, cek sha256). Manual: `bash bin/fetch-models.sh`.
2. HP kamera: buka halaman **Kamera** → ▶ Mulai. Taruh HP di **samping** badan, seluruh badan kelihatan.
3. HP analis (Tailscale Connected, akun sama): di Termux HP kamera jalankan `bash bin/url.sh --qr-analisa`, scan QR-nya.
   Atau dari Viewer tekan menu **🏋️ Analisa gerakan**.
4. Pilih latihan: **Squat, Push-up, Sit-up, Plank**. Hitungan & koreksi juga diucapkan (suara bisa dimatikan).
5. **✓ Simpan set** → tercatat di log; lihat lagi dengan `bash bin/report.sh --last 1h`.

| Latihan | Yang diukur | Koreksi |
|---|---|---|
| Squat | sudut lutut (rep: < 120° lalu > 160°) | kurang dalam (> 100°), badan terlalu membungkuk |
| Push-up | sudut siku (rep: < 110° lalu > 150°) | kurang turun (> 95°), pinggul turun / terlalu naik |
| Sit-up | sudut pinggul (rep: < 75° lalu > 110°) | kurang naik |
| Plank | garis bahu–pinggul–kaki | pinggul turun / terlalu naik; hitung detik form bagus |

Ini alat bantu latihan, bukan penilaian medis. Hasil paling akurat kalau kamera di samping, setinggi pinggul (squat) atau lantai (push-up/plank), cahaya cukup.

## D. HP lain: ambil dari GitHub

Ulangi **A** dan **B** di HP itu. Tiap HP otomatis dapat token sendiri dan config sendiri — tidak ada yang perlu disalin antar HP. Untuk update semua HP ke versi terbaru: `cd ~/personal-ai-camera-lab && bash update.sh`.

## E. Uji fisik V0.1

Arsitektur lengkap (diagram): **[docs/ARCHITECTURE.md](docs/ARCHITECTURE.md)**.

Isi lembar uji: **[docs/TEST-SHEET-V0.1.md](docs/TEST-SHEET-V0.1.md)**. Hasilnya jadi dasar keputusan V0.2 (tetap browser vs pindah ke APK native).

## Batasan yang sudah diketahui (Arsitektur A)

- Chrome kemungkinan besar **menghentikan kamera** saat di-background atau layar mati. Itu justru yang diukur V0.1; viewer akan menunjukkan banner **FRAME BASI** dan log mencatat `gap_start`/`gap_end`, `visibility`, `track_mute`.
- Setelah reboot, server bisa auto-start (Termux:Boot), tapi halaman kamera Chrome harus dibuka manual (bisa pakai link + `&autostart=1`).
- Koneksi viewer pakai HTTP biasa di dalam Tailscale (sudah terenkripsi WireGuard). Jangan pernah buka port ini ke internet / port-forward router.

## Struktur

```
android/           aplikasi Android V0.2 (prototipe), lihat android/README.md
camlab/            server (Python stdlib) + halaman web (static/)
bin/               start/stop/url/status/report/rotate-token
install.sh         instalasi per HP (aman diulang)
update.sh          git pull + restart
config/            *.env lokal (tidak di-commit), contoh: camera-lab.example.env
docs/              lembar uji V0.1
tests/             python -m unittest  +  node tests/test_exercises.mjs
```

Tes otomatis: `python -m unittest -v` dan `node tests/test_exercises.mjs` (logika hitung repetisi).
