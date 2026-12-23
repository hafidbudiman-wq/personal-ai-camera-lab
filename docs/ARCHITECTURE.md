# Arsitektur CamLab (V0.1 Termux + V0.3 APK)

HP kamera jadi server sendiri. Gambar cuma bisa keluar lewat **127.0.0.1** (HP itu sendiri) dan **Tailscale**, dan semua akses wajib **token**.

Isi:
1. [Gambaran besar](#1-gambaran-besar)
2. [Alur data satu frame](#2-alur-data-satu-frame)
3. [Keamanan akses](#3-keamanan-akses)
4. [Deteksi frame beku & putus](#4-deteksi-frame-beku--putus)
5. [Analisa gerakan (bodyweight)](#5-analisa-gerakan-bodyweight)
6. [Log & data](#6-log--data)
7. [Instal ke banyak HP & tombol home screen](#7-instal-ke-banyak-hp--tombol-home-screen)
8. [Batasan & langkah berikutnya](#8-batasan--langkah-berikutnya)
9. [APK: tiap HP kamera bisa analisa sendiri](#9-apk-tiap-hp-kamera-bisa-analisa-sendiri)

> Diagram di bawah memakai Mermaid, langsung tampil sebagai gambar di GitHub.

---

## 1. Gambaran besar

Satu HP = satu server kamera. Chrome mengambil gambar, server Python di Termux menyimpan frame terbaru, lalu device lain menonton atau menganalisa lewat Tailscale.

```mermaid
flowchart LR
  subgraph CAM["📱 HP kamera (Termux + Chrome)"]
    direction TB
    C["Chrome /camera<br/>getUserMedia"] -- "POST /api/frame<br/>127.0.0.1" --> S["Server camlab<br/>Python stdlib"]
    S --- F["Frame terbaru<br/>(di memori)"]
    S --- L["logs/<br/>events.jsonl · metrics.csv"]
    K["config/secret.env<br/>token (chmod 600)"] -.-> S
  end
  subgraph LAIN["📱💻 Device lain (akun Tailscale sama)"]
    V["Viewer /viewer"]
    A["Analisa /analisa<br/>AI pose di browser"]
  end
  S == "Tailscale 100.x:8080<br/>(WireGuard, terenkripsi)" ==> V
  S == "Tailscale" ==> A
  X["🌐 Internet / Wi-Fi LAN"] -. "DITOLAK<br/>tidak bind 0.0.0.0" .-x S
```

| Komponen | Tugas |
|---|---|
| **Chrome `/camera`** | Ambil kamera, beri tiap frame nomor urut + jam, kirim ke server. Wajib lewat `127.0.0.1` (Chrome hanya izinkan kamera di localhost/HTTPS). |
| **Server `camlab`** | Python standard library saja (tanpa pip). Simpan frame terbaru di memori, layani viewer & analisa, catat log. |
| **Viewer `/viewer`** | Tampilkan gambar + umur frame, FPS, baterai, suhu, RAM, event. |
| **Analisa `/analisa`** | Deteksi pose (MediaPipe) di browser HP analis, hitung repetisi, koreksi form. |
| **Tailscale** | Jaringan pribadi antar-device di satu akun. Tidak perlu buka port router. |

---

## 2. Alur data satu frame

Tiap ±100 ms (10 FPS) langkah 1–5 berulang. Viewer menarik frame dengan **long-poll**, jadi tidak boros.

```mermaid
sequenceDiagram
  participant Cam as Kamera HP
  participant Chr as Chrome /camera
  participant Srv as Server camlab
  participant Vw as Viewer / Analisa (Tailscale)
  Cam->>Chr: 1. frame video (requestVideoFrameCallback, hitung X-Video-Frames)
  Chr->>Chr: 2. gambar ke canvas, cetak "#seq jam", hitung X-Hash, JPEG
  Chr->>Srv: 3. POST /api/frame + X-Seq, X-Client-Ts, X-Video-Frames, X-Hash, X-Visibility
  Srv->>Srv: 4. simpan frame terbaru, server_seq++, cek beku/putus
  Vw->>Srv: 5. GET /api/frame?after=N&wait=2 (long-poll)
  Srv-->>Vw: JPEG + X-Server-Seq, X-Age-Ms, X-Stalled, X-Static
```

Umur frame dihitung dari jam **server**, jadi jam HP viewer yang beda tidak bikin angka salah.

| Data | Dibuat oleh | Gunanya |
|---|---|---|
| `X-Seq` | Chrome | Nomor urut. Mundur/dobel → event `seq_regression`. |
| `X-Client-Ts` | Chrome | Jam saat frame diambil, juga dicetak di gambar. |
| `X-Video-Frames` | Chrome | Jumlah frame asli dari kamera. Tidak naik 3× → kamera beku. |
| `X-Hash` | Chrome | Sidik isi gambar 16×9. Sama 30× → mungkin beku (atau memang diam). |
| `X-Visibility` | Chrome | Halaman terlihat, atau di background/layar mati. |
| `server_seq` | Server | Nomor urut server, dipakai viewer untuk minta frame berikutnya. |
| `X-Age-Ms` | Server | Umur frame saat dikirim ke viewer. |

---

## 3. Keamanan akses

Dua lapis: server **hanya mendengarkan** di 127.0.0.1 dan IP Tailscale, lalu **setiap request wajib token**.

```mermaid
flowchart TD
  R["Request masuk"] --> B{"Alamat tujuan<br/>127.0.0.1 atau 100.64.0.0/10?"}
  B -- "lain (Wi-Fi, 0.0.0.0)" --> X1["Tidak ada yang mendengarkan"]
  B -- ya --> LK{"IP sedang diblokir?<br/>(10 gagal / 10 menit)"}
  LK -- ya --> X2["429 + dicatat"]
  LK -- tidak --> T{"Token valid?<br/>Bearer / cookie / ?token="}
  T -- tidak --> X3["401 + auth_rejected di log"]
  T -- "?token= di URL" --> CK["303: token dipindah ke cookie HttpOnly<br/>(hilang dari address bar)"]
  T -- ya --> OK["Dilayani"]
```

- Kalau Tailscale belum nyala, server tetap jalan di 127.0.0.1 dan mencoba lagi tiap 15 detik.
- Pengecekan ke resolver `100.100.100.100` mencegah server salah bind ke IP operator (CGNAT seperti Telkomsel juga diawali `100.`). IP Tailscale juga bisa diisi manual di `config/camera-lab.env` (`CAMLAB_TAILSCALE_IP`).
- Token dibuat acak waktu `install.sh`, disimpan di `config/secret.env` (izin 600) dan **di-ignore git**. Tiap HP punya token sendiri. Ganti: `bash bin/rotate-token.sh`.
- Header keamanan: CSP ketat (`'wasm-unsafe-eval'` hanya untuk model AI), `X-Frame-Options: DENY`, `no-store`, `nosniff`.
- Tailscale harus satu akun (satu *tailnet*). Device dari akun lain tidak bisa menjangkau server walau tahu IP-nya. Nanti bisa pakai *share device* atau *invite user*.

---

## 4. Deteksi frame beku & putus

Inti uji V0.1: tahu persis kapan kamera berhenti, bukan tertipu gambar lama yang masih tampil.

```mermaid
flowchart LR
  subgraph Sinyal
    G["Frame tidak datang > 3 dtk"]
    ST["X-Video-Frames tidak naik 3×"]
    SA["X-Hash sama 30×"]
    VI["Chrome: visibility hidden,<br/>track mute/ended"]
  end
  G --> E1["gap_start / gap_end (durasi putus)"]
  ST --> E2["stalled: kamera beku"]
  SA --> E3["static: mungkin beku / memang diam"]
  VI --> E4["client_visibility, client_track_mute"]
  E1 & E2 & E3 & E4 --> LOG["events.jsonl + banner FRAME BASI di viewer"]
```

Pemulihan otomatis di halaman kamera: watchdog kirim macet > 6 dtk di-reset, kamera dinyalakan ulang saat halaman terlihat lagi, dan hanya **satu tab** yang boleh mengirim (tab baru menghentikan tab lama lewat BroadcastChannel).

Hasil uji di Galaxy A54: Chrome di background → kamera berhenti ±3 dtk kemudian, lalu pulih ±1 dtk setelah halaman terlihat lagi. Ini bukti untuk pindah ke APK native di V0.2.

---

## 5. Analisa gerakan (bodyweight)

Satu HP jadi **kamera**, HP lain jadi **analis**. AI-nya **MediaPipe Pose Landmarker lite** (Google, Apache-2.0). Model jalan **di browser HP analis** (WebAssembly + WebGL), lokal, gratis, tanpa API.

```mermaid
flowchart LR
  subgraph CAM["📱 HP kamera"]
    CC["Chrome /camera"] --> SS["Server camlab"]
    MD["static/vendor/mediapipe<br/>model ±20 MB (sekali unduh,<br/>cek sha256)"] --- SS
  end
  subgraph AN["📱 HP analis (cukup Chrome)"]
    P1["/analisa: tarik frame terbaru"] --> P2["Pose Landmarker<br/>33 titik badan"]
    P2 --> P3["exercises.js<br/>sudut sendi → fase → repetisi"]
    P3 --> P4["Layar: kerangka + hitungan<br/>Suara: angka & koreksi"]
  end
  SS == "Tailscale: frame + file model" ==> P1
  P4 -- "POST /api/client-event<br/>train_rep / train_set" --> SS
```

| Latihan | Yang diukur | Repetisi dihitung | Koreksi |
|---|---|---|---|
| Squat | sudut lutut (pinggul–lutut–pergelangan kaki) | < 120° lalu > 160° | kurang dalam (> 100°), badan terlalu membungkuk (> 50°) |
| Push-up | sudut siku (bahu–siku–pergelangan) | < 110° lalu > 150° | kurang turun (> 95°), pinggul turun / terlalu naik |
| Sit-up | sudut pinggul (bahu–pinggul–lutut) | < 75° lalu > 110° | kurang naik |
| Plank | garis bahu–pinggul–kaki | (tahan, detik) | pinggul turun / terlalu naik |

Aturan tambahan: sisi badan yang paling jelas dipilih otomatis, titik harus terlihat (visibility ≥ 0,5), sudut dihaluskan, dan gerakan < 0,5 dtk dianggap noise. Kamera paling baik di **samping** badan, seluruh badan kelihatan.

---

## 6. Log & data

Gambar **tidak disimpan** ke disk di V0.1. Yang disimpan adalah catatan kejadian dan angka kesehatan HP. Semua ada di `logs/` di HP itu sendiri dan **tidak pernah masuk GitHub**.

| File | Isi |
|---|---|
| `logs/events.jsonl` | Event penting: start, gap, stalled, auth_rejected, visibility, set latihan, dll. |
| `logs/metrics.csv` | Tiap 10 dtk: FPS, umur frame, baterai, suhu, RAM, CPU. |
| `logs/camlab.log` | Log teks server. |

Ringkasan: `bash bin/report.sh --last 10m` (FPS, putus, baterai, suhu, RAM, akses ditolak, set latihan).

---

## 7. Instal ke banyak HP & tombol home screen

Develop sekali, pasang di mana saja. Kode turun dari GitHub; token dan config dibuat di masing-masing HP dan tidak pernah naik balik.

```mermaid
flowchart LR
  GH["GitHub repo<br/>(kode saja)"] -- "git clone + install.sh" --> H1["HP kamera A72"]
  GH -- "update.sh (git pull)" --> H2["HP lain"]
  H1 --- S1["config/*.env + token<br/>logs/ · model AI"]
  S1 -. "tidak pernah di-push" .-x GH
```

| Repo | Perintah di Termux |
|---|---|
| Public | `pkg install -y git && git clone https://github.com/hafidbudiman-wq/personal-ai-camera-lab.git ~/personal-ai-camera-lab && cd ~/personal-ai-camera-lab && bash install.sh` |
| Private | `pkg install -y gh git && gh auth login` (sekali), lalu `gh repo clone hafidbudiman-wq/personal-ai-camera-lab ~/personal-ai-camera-lab && cd ~/personal-ai-camera-lab && bash install.sh` |
| Update | `cd ~/personal-ai-camera-lab && bash update.sh` |

**Tombol home screen (Termux:Widget):** `install.sh` memasang tombol *CamLab Kamera, Analisa, QR Analisa, Stop, Update, Laporan* di `~/.shortcuts`, jadi tidak perlu mengetik perintah. Tombol tidak berisi token. HP analis tidak butuh Termux: buka link Analisa sekali lalu *Add to Home screen* di Chrome.

**Agar Termux tidak dimatikan Android:** Developer options → *Disable child process restrictions* ON, Termux di *Never auto sleeping apps*, baterai *Unrestricted*, kunci Termux di Recent apps.

---

## 8. Batasan & langkah berikutnya

- Kamera Chrome berhenti saat background / layar mati (terbukti di A54). Arsitektur A = prototipe.
- Setelah reboot, server bisa auto-start (Termux:Boot), tapi halaman kamera tetap harus dibuka (tombol *CamLab Kamera*).
- Termografi (ukur suhu) tidak bisa dengan kamera HP biasa; butuh sensor panas terpisah.

| Versi | Rencana |
|---|---|
| V0.2 | APK native (Kotlin, CameraX, foreground service) supaya kamera tetap jalan saat layar mati |
| V0.3 (prototipe) | Deteksi benda + analisa langsung di HP kamera, lihat [bagian 9](#9-apk-tiap-hp-kamera-bisa-analisa-sendiri) |
| V0.4 | Optimasi GPU; eksplor NPU |
| V0.5 | Rekaman & deteksi event |
| V2.0 | **Edge AI Robotics**: A72 jadi "mata" robot. A72 = kamera + AI + keputusan; roda dikontrol ESP32/Arduino + driver motor lewat USB-OTG serial atau Bluetooth; wajib tombol darurat + berhenti otomatis kalau sinyal putus |

---

## 9. APK: tiap HP kamera bisa analisa sendiri

Di APK, kamera + server jalan di *foreground service* (port **8090**). Halaman AI yang sama bisa dibuka di **HP kamera itu sendiri** atau di **HP lain**. AI selalu jalan di HP yang membuka halamannya.

```mermaid
flowchart LR
  subgraph CAM["📱 HP kamera mana saja (APK CamLab)"]
    direction TB
    X["CameraX<br/>foreground service"] --> S["Server APK :8090<br/>frame terbaru + file model"]
    S == "127.0.0.1" ==> W["Layar utama aplikasi<br/>Kamera · Gerakan · Benda"]
  end
  subgraph LAIN["📱💻 HP lain (Chrome, scan QR)"]
    A["🏋️ /analisa"]
    D["📦 /deteksi"]
    V["🛰️ /viewer"]
  end
  S == "Tailscale + token" ==> A
  S == "Tailscale + token" ==> D
  S == "Tailscale + token" ==> V
```

| Halaman | Model (lokal, gratis) | Hasil |
|---|---|---|
| `/analisa` | MediaPipe Pose Landmarker lite | repetisi + koreksi form ([bagian 5](#5-analisa-gerakan-bodyweight)) |
| `/deteksi` | EfficientDet-Lite0 int8 (320×320, CPU) | kotak + nama + jumlah, 80 jenis benda umum |

Benda dicatat **muncul** setelah terlihat di 3 frame berturut-turut, dan **hilang** setelah 3 detik tidak terlihat, supaya hasil yang berkedip tidak membanjiri log (`client_detect_on` / `client_detect_off`).

Layar AI di HP kamera butuh layar menyala. Dengan layar mati, kamera + server tetap jalan, dan analisanya dilakukan dari HP lain.

**Update aplikasi:** saat dibuka, aplikasi membaca `version.json` di branch `apk`. Kalau ada versi baru muncul tombol **Update**.

```mermaid
flowchart LR
  G["GitHub branch apk<br/>version.json + CamLab.apk"] --> C{"versi lebih baru?"}
  C -- "tidak" --> N["Sudah terbaru"]
  C -- "ya" --> U["Tombol Update"] --> H["Unduh + cek SHA-256"] --> I["Android cek tanda tangan<br/>dan minta konfirmasi"]
```

**Rekam:** frame yang sama dengan yang dilihat viewer (10 FPS, ada jam di gambar) di-encode ke MP4 H.264 + suara AAC, lalu disimpan di Galeri HP kamera (`Movies/CamLab`). File dibagi per 10 menit, dan berhenti sendiri kalau memori HP tersisa < 1 GB. Perkiraan ±700 MB per jam. Bisa dinyalakan dari aplikasi atau dari `/viewer`.

```mermaid
flowchart LR
  F["Frame 10 FPS"] --> E["Encoder H.264"]
  M["Mikrofon<br/>(bisa dimatikan)"] --> A["Encoder AAC"]
  E --> W["MP4 per 10 menit"]
  A --> W
  W --> G["Galeri HP kamera"]
  G -- "Tailscale + token" --> V["Viewer: tonton / simpan"]
  V -- "tombol Rekam / Stop" --> E
```

**Satu aplikasi, dua peran (0.5.0):** menu bawah **Jadi kamera** atau **Lihat kamera**. QR di-scan sekali, lalu kamera tersimpan di HP itu (alamat Tailscale + token, penyimpanan privat aplikasi).

```mermaid
flowchart LR
  subgraph CAM["📱 Jadi kamera"]
    S["Server APK :8090"]
    M["Mikrofon"] --> S
    S --> P["Speaker"]
  end
  subgraph VIEW["📱 Lihat kamera"]
    L["Gambar + rekaman"]
    E["Dengar suara"]
    T["Tahan untuk bicara"]
  end
  S == "GET /api/frame, /rec/…" ==> L
  S == "GET /api/audio<br/>PCM 22 kHz" ==> E
  T == "POST /api/talk<br/>PCM 16 kHz" ==> S
  L -- "POST /api/record" --> S
```

Mikrofon hanya aktif selama ada yang merekam atau mendengarkan, dan bisa dimatikan di *Pengaturan → Mikrofon*. Bicara hanya bisa dari aplikasi, karena browser hanya mengizinkan mikrofon di HTTPS. HTTP polos hanya dipakai ke `127.0.0.1` dan alamat Tailscale (`100.64.0.0/10`), yang lalu lintasnya sudah dienkripsi WireGuard.
