<a id="top"></a>

<div align="center">

<img src="docs/readme/banner_id.svg" alt="Lajur" width="100%">

[English](README.md) · **Bahasa Indonesia**

[Fitur](#-fitur) · [Demo](#-demo) · [Mulai cepat](#-mulai-cepat) · [Arsitektur](#%EF%B8%8F-arsitektur) · [Rencana](#%EF%B8%8F-rencana) · [Tanya jawab](#-tanya-jawab)

![Versi](https://img.shields.io/badge/versi-1.10.0-2f7bff?style=flat-square)
![Android](https://img.shields.io/badge/Android-12-3ddc84?style=flat-square&logo=android&logoColor=white)
![ABI](https://img.shields.io/badge/ABI-armeabi--v7a-555?style=flat-square)
![Kotlin](https://img.shields.io/badge/Kotlin-Jetpack%20Compose-7f52ff?style=flat-square&logo=kotlin&logoColor=white)
![OpenGL ES](https://img.shields.io/badge/OpenGL%20ES-3.0-5586a4?style=flat-square&logo=opengl&logoColor=white)
![TFLite](https://img.shields.io/badge/YOLOv8n-INT8%20GPU-ff6f00?style=flat-square&logo=tensorflow&logoColor=white)
![Test](https://img.shields.io/badge/unit%20test-262%20lulus-success?style=flat-square)
![License](https://img.shields.io/badge/lisensi-AGPL--3.0-blue?style=flat-square)

**Ubah dashcam biasa dan head unit Android menjadi asisten mengemudi 3D —<br>
deteksi objek, peringatan tabrakan & keluar lajur, navigasi, dan asisten yang berbicara bahasa Inggris atau Indonesia.**

</div>

<br>

<div align="center">
  <img src="docs/readme/demo.gif" alt="Demo Lajur: navigasi, peringatan tabrakan dan lajur, batas kecepatan, hujan, badai, kabut, mode kartu" width="800">
  <br><sub>Render pratinjau PC pada resolusi head unit 2000×1200 — bukan rekaman perangkat.</sub>
</div>

## 🧭 Mulai dari sini

| Anda punya | Ke mana |
|---|---|
| **Agent AI coding** (Claude Code, Codex, Gemini CLI, Cursor…) dan head unit Android | [Pasang dengan agent AI](#-pasang-dengan-agent-ai): tempel [`PROMPT.id.md`](PROMPT.id.md). Agent memeriksa head unit dan dashcam Anda, memilih tingkat, lalu memasang Lajur — selalu bertanya sebelum mengubah apa pun. |
| **Topway TS10s + dashcam F-Vision**, tanpa agent | [Cara manual](#cara-manual), lalu [Kamera & ADAS langsung](#kamera--adas-langsung-dashcam-kompatibel-f-vision). |
| **Head unit atau dashcam lain** | Lihat [Perangkat yang didukung](#perangkat-yang-didukung), jalankan `python -I scripts/probe.py`, lalu kirim [laporan perangkat](https://github.com/malikabdl/Lajur/issues/new?template=device_report.yml). |
| **Sekadar ingin lihat** | [Demo](#-demo) di bawah. |

## 📑 Daftar isi

- [Mulai dari sini](#-mulai-dari-sini)
- [Kenapa Lajur?](#-kenapa-lajur)
- [Fitur](#-fitur)
- [Demo](#-demo)
- [Perangkat keras](#-perangkat-keras)
- [Mulai cepat](#-mulai-cepat)
- [Arsitektur](#%EF%B8%8F-arsitektur)
- [Alat bantu](#-alat-bantu)
- [Privasi](#-privasi)
- [Rencana](#%EF%B8%8F-rencana)
- [Tanya jawab](#-tanya-jawab)
- [Terima kasih](#-terima-kasih)
- [Lisensi](#-lisensi)

## 💡 Kenapa Lajur?

Head unit Android aftermarket ada di mana-mana di Indonesia, dan banyak yang dijual bersama dashcam USB berlisensi
**ADAS** — tapi app bawaannya hanya menggambar beberapa garis di atas gambar kamera. Lajur memakai kamera yang sama
untuk membangun **gambaran jalan 3D** utuh: siapa di depan, seberapa cepat Anda mendekat, di mana lajur Anda, ke mana
tujuan Anda, dan bagaimana cuacanya — semuanya diproses di perangkat, disetel untuk chip 32-bit yang sederhana.

## ✨ Fitur

| | | |
|:---:|---|---|
| 🚗 | **Tampilan jalan 3D** | Mobil, truk, bus, motor, orang, dan lampu lalu lintas di jalan OpenStreetMap asli. Kamera tampak belakang atau atas, model sudut tumpul dengan LOD jarak. |
| 🎯 | **Deteksi di perangkat** | YOLOv8n INT8 di GPU Mali-G52, tracking Kalman, jarak & kecepatan relatif dari satu kamera. |
| 📐 | **Kalibrasi yang terlihat** | Gambar dashcam langsung di Pengaturan dengan horizon dan garis 5–30 m dari nilai yang sedang diatur. Ukur satu objek pakai meteran, Lajur menghitung sudut pandang dan horizon sendiri. |
| ⚠️ | **Peringatan tabrakan & lajur** | FCW dan LDW dengan suara, tepi layar merah/oranye, dan banner besar "REM!". |
| 🧭 | **Navigasi** | Cari alamat, rute, kartu belokan dengan "lalu …", suara petunjuk; bisa mengikuti Google Maps / Waze. |
| 🚦 | **Asisten pintar** | Batas kecepatan OSM, "mobil depan sudah jalan", lampu lalu lintas ("lampu sudah hijau", merah lama), kamera kecepatan & gerbang tol di depan, pengingat istirahat, rekam kejadian, ringkasan perjalanan. |
| 🌧️ | **Cuaca & lampu langsung** | Hujan, gerimis, kabut, mendung, badai petir, dan salju di layar; lampu menyala saat malam atau di terowongan. |
| 🌓 | **Siang / malam** | Tema berganti halus mengikuti posisi matahari. |
| 🪟 | **Kartu & widget** | Tampil di kartu peta homescreen head unit, plus widget 4×2. |
| 🌡️ | **Sadar suhu** | FPS, laju deteksi, dan detail 3D turun otomatis saat head unit panas. |
| 🎞️ | **Rekam & putar ulang** | Rekam sesi atau dataset, putar ulang di app, ekspor MP4 beranotasi di PC. |

<p align="right"><a href="#top">kembali ke atas ↑</a></p>

## 🎬 Demo

<table>
<tr>
<td width="50%"><img src="docs/preview/v131_fcw_kritis_malam.png" alt="Peringatan tabrakan"><br><sub><b>Peringatan tabrakan depan</b> — tepi menyala, banner, ekor jarak putus-putus</sub></td>
<td width="50%"><img src="docs/preview/v131_ldw_kiri_siang_label.png" alt="Keluar lajur"><br><sub><b>Keluar lajur</b> — garis yang dilewati berkedip merah</sub></td>
</tr>
<tr>
<td><img src="docs/preview/v17_hujan_malam.png" alt="Hujan malam"><br><sub><b>Hujan lebat malam</b> — sorot lampu depan, lampu belakang menyala</sub></td>
<td><img src="docs/preview/v12_night_over.png" alt="Batas kecepatan"><br><sub><b>Lewat batas</b> — rambu dari OpenStreetMap, angka kecepatan merah</sub></td>
</tr>
<tr>
<td><img src="docs/preview/v110_tol_siang.png" alt="Gerbang tol"><br><sub><b>Gerbang tol di depan</b> — dari OpenStreetMap, digambar melintang jalan, diumumkan 500 m sebelumnya</sub></td>
<td><img src="docs/preview/v19_green_light_night.png" alt="Lampu hijau"><br><sub><b>"Lampu sudah hijau"</b> — saat berhenti dan lampu di depan berganti hijau</sub></td>
</tr>
<tr>
<td colspan="2"><img src="docs/preview/v110_kalibrasi.png" alt="Pratinjau kalibrasi"><br><sub><b>Kalibrasi kamera yang terlihat</b> — nilai bawaan membaca mobil 8 m sebagai 22 m; setelah diukur, 8,1 m (ilustrasi, jalan sintetis)</sub></td>
</tr>
</table>

<details>
<summary><b>Gambar lainnya</b> (cuaca, pengaturan, mode kartu, model 3D)</summary>
<br>

| | |
|---|---|
| <img src="docs/preview/v17_cuaca_semua.png" alt="Semua cuaca"> | <img src="docs/preview/v14_pengaturan_siang.png" alt="Pengaturan"> |
| Semua efek cuaca | Pengaturan — 8 grup + pencarian |
| <img src="docs/preview/v13_card_night.png" alt="Mode kartu"> | <img src="docs/preview/v16_ego_siang.png" alt="Model 3D"> |
| Mode kartu homescreen | Model 3D: kotak vs sudut tumpul |
| <img src="docs/preview/v15_g1_daftar_belokan_malam.png" alt="Daftar belokan"> | <img src="docs/preview/v11_widget.png" alt="Widget"> |
| Daftar belokan berikutnya | Widget homescreen |
| <img src="docs/preview/v19_speed_camera_rain.png" alt="Kamera kecepatan"> | <img src="docs/preview/v19_check_engine_night.png" alt="Periksa mesin"> |
| Kamera kecepatan di depan, saat hujan | Peringatan kode kerusakan OBD |
| <img src="docs/preview/v110_tol_malam.png" alt="Gerbang tol malam"> | <img src="docs/preview/v19_settings_obd_night.png" alt="Pengaturan OBD"> |
| Gerbang tol malam hari | Data mesin OBD di Pengaturan |

Galeri lengkap: [`docs/preview/galeri_ui.html`](docs/preview/galeri_ui.html) (buka di browser).

</details>

## 🔧 Perangkat keras

| Komponen | Yang dipakai |
|---|---|
| Head unit | Topway TS10s · Unisoc UIS7862 · Android 12 · 2000×1200 · **hanya 32-bit** |
| Kamera | Dashcam USB F-Vision, 1280×720, dengan lisensi ADAS sendiri |
| Opsional | Adaptor OBD-II ELM327 Bluetooth untuk kecepatan yang lebih tepat |

### Perangkat yang didukung

Lajur butuh Android 8.0+ yang bisa menjalankan app ARM 32-bit (`armeabi-v7a`). Fitur yang jalan tergantung kameranya:

| Tingkat | Yang dibutuhkan | Yang didapat |
|---|---|---|
| **0 · coba** | Head unit atau HP apa pun yang kompatibel | DEMO, replay sesi, tampilan 3D, navigasi, cuaca |
| **1 · kamera** | Kamera USB umum atau kamera HP | *Belum ada — masuk [rencana](#%EF%B8%8F-rencana)* |
| **2 · penuh** | Dashcam USB F-Vision, file vendornya, dan lisensi ADAS dashcam itu sendiri | Kamera langsung, peringatan lajur & tabrakan, YOLO, semua fitur |

Head unit yang sudah dicoba (dari [`devices/`](devices/)):

<!-- devices:start -->
| Head unit | Android · SoC | Dashcam | Tingkat | Status | Diuji |
|---|---|---|---|---|---|
| [Topway TS10s](devices/topway-ts10s/) | 12 · Unisoc UIS7862 | F-Vision USB (1902:3241) | 2 · penuh | ✅ jalan | 1.2.1 · 2026-12-06 |
<!-- devices:end -->

Sudah mencoba di perangkat lain? Kirim [laporan perangkat](https://github.com/malikabdl/Lajur/issues/new?template=device_report.yml) — nanti jadi baris baru di sini.

## 🚀 Mulai cepat

### 🤖 Pasang dengan agent AI

Clone repo ini, buka agent coding Anda (yang bisa menjalankan perintah shell) di folder itu, di komputer yang
terhubung ke head unit lewat ADB, lalu tempel prompt dari [`PROMPT.id.md`](PROMPT.id.md) dengan nama head unit dan
dashcam Anda. Agent akan:

1. tersambung lewat ADB dan menjalankan pemeriksaan baca-saja [`scripts/probe.py`](scripts/probe.py);
2. mencadangkan daftar paket dan pengaturan, serta mencatat cara membatalkan setiap perubahan;
3. memilih tingkat yang didukung perangkat Anda; untuk dashcam F-Vision, file vendor ditarik dari head unit
   **milik Anda sendiri** (`setup_vendor.py --from-device`);
4. build, pasang, dan memeriksa Lajur lewat screenshot dan log, lalu menutup ADB lagi.

Agent bertanya sebelum mengubah apa pun di head unit. Lisensi ADAS Anda disalin dari app dashcam bawaan head unit oleh skrip
yang tidak pernah menampilkannya — tidak kepada Anda, tidak juga kepada agent.

> [!WARNING]
> Lakukan semua ini saat mobil **parkir**.

### Cara manual

```powershell
# 1. Toolchain: JDK 17, Android SDK, NDK
powershell -ExecutionPolicy Bypass -File scripts\setup_toolchain.ps1

# 2. Model YOLO (file .tflite tidak disimpan di Git)
python scripts\export_yolo.py --sizes 416

# 3. Uji + build — tanpa file vendor di bawah, app jalan dalam mode DEMO / replay
.\gradlew.bat testHeadunitDebugUnitTest assembleHeadunitDebug

# 4. Pasang lewat ADB wireless
powershell -File scripts\install.ps1 -Device 192.168.1.10:44867
```

### Kamera & ADAS langsung (dashcam kompatibel F-Vision)

Pustaka native dan model F-Vision / adasplus **tidak disertakan** — milik pemegang haknya. Lajur mengambilnya, beserta
lisensi ADAS dashcam Anda, dari app dashcam yang sudah ada di head unit **Anda**. Di perangkat acuan app itu F-Vision;
head unit lain membawa app sendiri, jadi cari dulu nama paketnya: buka app itu di head unit lalu jalankan
`python -I scripts/probe.py` (lihat `foreground_app`).

```powershell
python -I scripts\setup_vendor.py --from-device --package <app dashcam> --dry-run   # apakah file-nya bisa dipakai?
python -I scripts\setup_vendor.py --from-device --package <app dashcam>             # pasang
python -I scripts\license_from_device.py --package <app dashcam> --launch           # lisensi -> license.properties, tanpa ditampilkan
```

`setup_vendor.py` juga bisa membaca APK, zip, atau folder yang sudah Anda punya (`--source <path>`). Setiap file
dicocokkan SHA-256-nya dengan versi yang sudah diuji; tanpa file ini app menampilkan "Pustaka F-Vision tidak terpasang"
dan berjalan dalam mode DEMO / replay. `license_from_device.py` bisa bekerja karena SDK ADAS menulis lisensinya ke log
setelah ADAS diaktifkan di app dashcam; bila app Anda tidak begitu, isi `license.properties` sendiri dari
`license.properties.example`. Lisensi itu milik dashcam Anda: jangan dibagikan.

> [!NOTE]
> App dashcam selain F-Vision hanya bisa dipakai bila membawa pustaka yang sama (kelima file "cocok") dan dashcam-nya
> memakai ID USB `1902:3241` atau `1902:3333`. Selain itu perlu perubahan kode — kirim laporan perangkat.

> [!TIP]
> Tutup paksa app dashcam bawaan dulu — dua app yang membaca dashcam bersamaan membuat kamera macet.

<details>
<summary><b>Log yang diharapkan saat pertama jalan</b></summary>

```
AdasEngine  : verifyResult = 1
AdasPipeline: ADAS init=true state=READY
AdasPipeline: YOLO init=true backend=GPU
BirdEyeRenderer: Renderer siap: Mali-G52 ...
CustomAdas  : STATS render=20.0 pipe=15.0 ...
```

Langkah uji lengkap di perangkat: [`docs/STATUS.md`](docs/STATUS.md).
</details>

<p align="right"><a href="#top">kembali ke atas ↑</a></p>

## 🏗️ Arsitektur

```mermaid
flowchart LR
    CAM[Dashcam F-Vision<br/>USB · I420 1280×720] --> RB[(Ring buffer<br/>3 slot · tanpa alokasi)]
    RB --> ADAS[libAdasLib<br/>lajur + FCW]
    RB --> YOLO[YOLOv8n INT8<br/>GPU delegate]
    ADAS --> FUS[PerceptionFusion<br/>homografi + Kalman]
    YOLO --> FUS
    GPS[GPS / OBD-II] --> FUS
    FUS --> WS{{WorldState<br/>immutable}}
    WS --> R3D[BirdEyeRenderer<br/>OpenGL ES 3.0]
    WS --> HUD[HUD Compose]
    WS --> AST[AssistCenter<br/>suara · batas · kejadian]
    NET[OSM · OSRM · Open-Meteo] --> R3D
    NET --> HUD
```

<details>
<summary><b>Peta paket</b></summary>

| Paket | Tugas |
|---|---|
| `camera/` | Sumber frame (dashcam ENDPOINT/NOR, replay sesi), ring buffer |
| `adas/` | Pembungkus JNI libAdasLib, penyiapan lisensi lokal |
| `yolo/` | Mesin TFLite, preprocess NEON, penjadwal adaptif |
| `fusion/` | Proyeksi ke tanah, tracking Kalman, horizon otomatis |
| `render/` | Renderer 3D, shader GLSL, bentuk objek, palet |
| `ui/` | HUD, panel peta, kartu belokan, Pengaturan |
| `nav/` | Cari alamat, rute, pencocokan posisi, suara |
| `assist/` | Batas kecepatan, mobil depan jalan, istirahat, perjalanan, lampu |
| `weather/` | Open-Meteo → efek layar |
| `map/` | Jalan + batas kecepatan dari Overpass (dengan cache) |

</details>

**Aturan desain:** hanya 32-bit · tanpa alokasi di jalur frame dan gambar · `WorldState` immutable antara persepsi
dan render. Kontrak dan catatan teknis per versi ada di [`AGENTS.md`](AGENTS.md).

## 🧰 Alat bantu

| Skrip | Fungsi |
|---|---|
| `install` · `logcat_jni` · `benchmark` · `thermal_monitor` (`.ps1` / `.sh`) | Pasang, pantau log, ukur FPS/CPU, catat suhu |
| `export_yolo.py` · `compare_models.py` | Ekspor YOLOv8 → TFLite INT8, A/B model (P/R/F1, latensi) |
| `autolabel.py` · `dataset_report.py` · `finetune_yolo.py` · `colab_finetune.ipynb` | Dataset jalan Indonesia → fine-tune |
| `session_view.py` | Rekaman sesi → MP4 beranotasi |
| `verify_jni_contract.py` | Cek tanda tangan JNI terhadap pustaka native |
| `probe.py` · `setup_vendor.py` · `license_from_device.py` | Pemeriksaan perangkat baca-saja dan tingkat dukungan · pasang file vendor dari perangkat atau APK Anda · salin lisensi ADAS dari app bawaan tanpa menampilkannya |
| `gen_device_table.py` | Bangun ulang tabel perangkat dari `devices/*/device.json` |

## 🔒 Privasi

Gambar kamera tidak pernah keluar dari head unit. Permintaan keluar hanya:

| Layanan | Yang dikirim | Kapan | Cara mematikan |
|---|---|---|---|
| Tile OpenStreetMap / Overpass | Area peta di sekitar mobil | Saat mengambil peta | Pengaturan → Peta OSM |
| Nominatim / OSRM | Teks pencarian, posisi awal, tujuan | Saat mencari / membuat rute | Tidak memakai navigasi |
| Open-Meteo | Koordinat dibulatkan ±11 km | Paling sering tiap 10 menit | Pengaturan → Cuaca internet |

Tanpa akun, User-Agent generik. Perjalanan, kejadian, dan rekaman hanya disimpan di perangkat.

<p align="right"><a href="#top">kembali ke atas ↑</a></p>

## 🗺️ Rencana

- [x] Tampilan 3D bird's-eye, fusi YOLO + Kalman, FCW / LDW
- [x] Navigasi OSM, mengikuti Google Maps / Waze
- [x] Asisten pintar: batas kecepatan, mobil depan jalan, istirahat, kejadian, perjalanan
- [x] UI modern, kartu homescreen & widget
- [x] Model 3D sudut tumpul, efek cuaca, lampu otomatis
- [x] Lampu lalu lintas ("lampu sudah hijau"), kamera kecepatan OSM, data mesin OBD (suhu, RPM, aki, kode kerusakan)
- [x] Setup dipandu agent ([`PROMPT.id.md`](PROMPT.id.md)), pemeriksaan perangkat, dan daftar perangkat
- [x] Gerbang tol dari OSM, kalibrasi kamera dengan pratinjau dashcam langsung
- [ ] Uji jalan v1.2.2 – v1.10.0 di TS10s
- [ ] YOLO di-fine-tune untuk jalan Indonesia (motor padat, angkot)
- [x] Kamera Android apa pun (Camera2) bila tidak ada dashcam F-Vision: deteksi objek saja
- [ ] Versi umum: deteksi lajur sendiri, 64-bit
- [x] Pilihan tampilan bahasa Inggris (bawaan; bahasa Indonesia di Pengaturan → Tampilan)

## ❓ Tanya jawab

<details>
<summary><b>Apakah bisa dipakai dengan dashcam / head unit saya?</b></summary>

Belum, kecuali dashcam F-Vision di head unit Android 32-bit. Versi umum ada di rencana. Semua fitur tetap bisa dicoba
lewat mode DEMO.
</details>

<details>
<summary><b>Perlu akun untuk peta atau cuaca?</b></summary>

Tidak. OpenStreetMap, OSRM, Nominatim, dan Open-Meteo dipakai tanpa akun atau kunci API (pemakaian non-komersial).
</details>

<details>
<summary><b>Seberapa cepat di TS10s?</b></summary>

Diukur saat parkir (v1.2.1): kamera 15 fps, ADAS 10 fps, YOLO 7–8 fps (65–122 ms di GPU), render 3D 18–20 fps,
55–59 °C.
</details>

<details>
<summary><b>Jarak ke mobil depan salah. Harus bagaimana?</b></summary>

Kalibrasi kamera sekali saat parkir: Pengaturan → Kalibrasi kamera. Isi tinggi kamera, lalu di langkah 3 taruh mobil
atau motor di jalan depan pada dua jarak yang diukur pakai meteran (misalnya 5 m dan 15 m) dan tekan Hitung. Gambar
dashcam menampilkan horizon dan garis 5–30 m selama mengatur. Tanpa kalibrasi, satu TS10s membaca motor 8 m sebagai 21 m.
</details>

<details>
<summary><b>Apakah ini sistem keselamatan?</b></summary>

Bukan — lihat peringatan di bawah.
</details>

## 🙏 Terima kasih

[Ultralytics YOLOv8](https://github.com/ultralytics/ultralytics) (AGPL-3.0) ·
[TensorFlow Lite](https://www.tensorflow.org/lite) ·
[OpenCV](https://opencv.org/) ·
[osmdroid](https://github.com/osmdroid/osmdroid) ·
peta © [kontributor OpenStreetMap](https://www.openstreetmap.org/copyright) ·
rute [OSRM / FOSSGIS](https://routing.openstreetmap.de/) ·
pencarian [Nominatim](https://nominatim.org/) ·
cuaca dari [Open-Meteo.com](https://open-meteo.com/) (CC BY 4.0)

Struktur README terinspirasi dari [awesome-readme](https://github.com/matiassingers/awesome-readme).

## 📄 Lisensi

Hak cipta (C) 2026 malikabdl. Lajur berlisensi [GNU AGPL-3.0](LICENSE). Komponen dan data pihak ketiga tercantum di
[`THIRD_PARTY.md`](THIRD_PARTY.md). Pustaka native F-Vision / adasplus **bukan** bagian dari proyek ini.

> [!WARNING]
> Lajur adalah proyek pribadi dan **bukan sistem keselamatan bersertifikat**. Tetap fokus ke jalan —
> peringatan bisa terlambat, keliru, atau tidak muncul.

---

