# CCTV (IP camera / RTSP) — V0.6 preview

Status: **preview, belum lolos uji fisik.** Pilot: EZVIZ TY1. Baseline tetap 0.5.0 sampai disetujui.

## Cara kerja

```mermaid
flowchart LR
  P[PhoneCamera<br>CameraX] --> S[VideoSource]
  C[CCTV] -- RTSP lewat Wi-Fi rumah --> I[IpCamera<br>Media3] --> S
  S --> O[onPicture<br>jam + JPEG] --> V[Server 127.0.0.1 + Tailscale<br>Viewer, Gerakan, Benda]
  O --> R[Perekam<br>mati kecuali ditekan]
```

- `VideoSource` punya dua isi: `PhoneCamera` (kode CameraX dari 0.5.0, dipindahkan) dan `IpCamera`. Sesudahnya semua sama.
- `IpPlayer`: Media3 1.11.2, RTP di dalam TCP, login Basic/Digest MD5, trek suara tidak diminta sama sekali.
- `RtspProbe` (Tes koneksi): hanya `DESCRIBE`, tidak mengubah apa pun di kamera. Password salah dicoba satu kali.
- Sambung ulang: 1, 2, 4, 8, lalu tiap 15 detik. Gambar yang berhenti > 6 detik dianggap putus walau TCP masih terbuka. Login ditolak: berhenti, tidak diulang terus.
- Hanya menerima IP lokal (10.x, 172.16–31.x, 192.168.x). Port CCTV tidak pernah dibuka; HP lain hanya melihat server CamLab yang butuh token.
- Password dienkripsi dengan kunci di Android Keystore. Tidak ditulis ke log, status, atau pesan error.
- Mode CCTV memakai layanan bertipe `connectedDevice`: tanpa kamera dan tanpa mikrofon HP.

## Sudah dites (bukan dengan CCTV asli)

Emulator Android 14 tanpa akselerasi + server RTSP tiruan (640×360, H.264, login Digest).

| Tes | Hasil |
|---|---|
| Unit test: 14 server/kamera lama, 14 CCTV, 2 update | Lolos |
| Tes koneksi; path salah diganti otomatis ke yang benar | Jalan |
| Lihat langsung, trek suara tidak diminta | Jalan |
| Server dibekukan, lalu siaran hilang dan kembali | Tersambung lagi sendiri |
| Jaringan diblokir ±25 dtk (live) dan ±14 dtk (penerus, layar mati) | Tersambung lagi sendiri |
| Penerus: frame lewat API; tanpa token 401; suara 503 | Jalan |
| Password salah | 1 sambungan, lalu berhenti dengan penjelasan |
| Password dicari di log dan data aplikasi | Tidak ditemukan |
| Kamera HP setelah kode dipindah | Frame masuk, orientasi benar |

## Belum dites

EZVIZ TY1 asli, live 10 menit, Wi-Fi rumah diputus sungguhan, kelancaran dan jeda di HP asli, Tailscale dan Telkomsel, rekaman dari CCTV, H.265, kamera HP di A54/A72 dengan versi ini.

## Lembar uji fisik

| # | Tes | Lolos kalau | Hasil |
|---|---|---|---|
| 1 | Catat model dan firmware di aplikasi EZVIZ | Tercatat | |
| 2 | Tes koneksi | "Login diterima", codec tercatat | |
| 3 | Lihat langsung 10 menit | Lama tes ≥ 10:00, Putus 0 | |
| 4 | Matikan Wi-Fi HP 30 dtk, nyalakan lagi | Gambar kembali sendiri | |
| 5 | Penerus di A72, layar mati 10 menit | Frame terus masuk | |
| 6 | Lihat dari A54 lewat Tailscale, Wi-Fi lain | Gambar tampil | |
| 7 | Sama, lewat data Telkomsel | Gambar tampil | |
| 8 | Kembali ke kamera HP | Sama seperti 0.5.0 | |

## Known issues

- Path EZVIZ (`/ch1/main` dan cadangannya) berasal dari panduan pihak ketiga, bukan dokumen resmi EZVIZ. Menu RTSP bisa berbeda per firmware.
- Image Encryption di EZVIZ mungkin membuat video tidak terbaca. Aplikasi hanya memberi petunjuk, tidak mengubahnya.
- Digest SHA-256 belum didukung.
- Jam pada gambar adalah waktu diterima HP, bukan waktu di CCTV.
- Lihat langsung berhenti kalau layarnya ditutup. Untuk layar mati, pakai mode penerus.
- Satu CCTV saja. IP yang berubah dari router harus diisi ulang.
- APK naik dari ±19 MB ke ±25 MB karena Media3.
- Preview memakai port 8091, jadi HP penonton juga harus memakai CamLab Preview atau browser. Kalau dipindai dari CamLab biasa, entri kamera HP yang sama akan tertimpa.
